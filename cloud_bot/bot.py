#!/usr/bin/env python3
"""
24/7 Bulutli Server uchun Telegram AI Bot (Webhook + Polling + /health).

Qo'llab-quvvatlaydi:
  * 24/7 uzluksiz ishlash: avto-qayta ulanish (exponential backoff) + HTTP /health server
  * Render, Railway, Google Cloud Run, Fly.io, Koyeb va Ubuntu VPS uchun tayyor
  * Webhook rejimi (WEBHOOK_URL berilsa) yoki 24/7 Long-Polling rejimi
  * Shaxsiy chatlar, Guruhlar va Telegram Business (business_message)
  * Tezkor jonli yozish (SSE streaming + xabarni real vaqtda tahrirlash)
  * Rasmlar va ovozli xabarlarni (voice/audio/video_note) tahlil qilish
  * Har bir chat uchun diskda saqlanadigan suhbat tarixi (data/history.json)
"""

from __future__ import annotations

import asyncio
import base64
import html as html_lib
import json
import logging
import os
import re
import signal
import sys
import time
from collections import defaultdict, deque
from datetime import date
from pathlib import Path
from typing import Any
from urllib.parse import parse_qs, quote_plus, unquote, urlparse

import aiohttp
from aiohttp import web
from dotenv import load_dotenv
from openai import AsyncOpenAI
from telegram import Message, Update
from telegram.constants import ChatAction
from telegram.error import RetryAfter, TelegramError
from telegram.ext import (
    Application,
    CommandHandler,
    ContextTypes,
    MessageHandler,
    filters,
)

# --------------------------------------------------------------------------
# Sozlamalar (.env yoki bulutli server Environment Variables)
# --------------------------------------------------------------------------
load_dotenv()

TELEGRAM_BOT_TOKEN = os.getenv("TELEGRAM_BOT_TOKEN", "").strip()
AI_API_KEY = os.getenv("AI_API_KEY", "").strip()
AI_BASE_URL = os.getenv("AI_BASE_URL", "https://api.openai.com/v1").strip()
AI_MODEL = os.getenv("AI_MODEL", "gpt-4o-mini").strip()

SYSTEM_PROMPT = os.getenv(
    "SYSTEM_PROMPT",
    (
        "Siz foydalanuvchilarga yordam beradigan tezkor, aqlli va xushmuomala "
        "assistentsiz. Foydalanuvchi qaysi tilda yozsa, o'sha tilda javob bering. "
        "Javoblaringiz aniq, foydali va batafsil bo'lsin. Bilmasangiz, to'g'ridan-to'g'ri "
        "ayting — hech qachon ma'lumotni o'ylab topmang."
    ),
).strip()

REPLY_MODE = os.getenv("REPLY_MODE", "all").strip().lower()  # all | private_only | group_only | business_only
GROUP_REPLY_ALL = os.getenv("GROUP_REPLY_ALL", "true").strip().lower() in ("1", "true", "yes")
MAX_HISTORY_MESSAGES = int(os.getenv("MAX_HISTORY_MESSAGES", "20"))
MAX_TOKENS = int(os.getenv("MAX_TOKENS", "1500"))
TEMPERATURE = float(os.getenv("TEMPERATURE", "0.25"))
ENABLE_WEB_SEARCH = os.getenv("ENABLE_WEB_SEARCH", "true").strip().lower() in ("1", "true", "yes")
HISTORY_FILE = Path(os.getenv("HISTORY_FILE", "data/history.json"))

# Bulutli server parametrlari
HOST = os.getenv("HOST", "0.0.0.0").strip()
PORT = int(os.getenv("PORT", "8080"))
WEBHOOK_URL = os.getenv("WEBHOOK_URL", "").strip().rstrip("/")
WEBHOOK_PATH = os.getenv("WEBHOOK_PATH", "/webhook").strip() or "/webhook"
if not WEBHOOK_PATH.startswith("/"):
    WEBHOOK_PATH = "/" + WEBHOOK_PATH
WEBHOOK_SECRET = os.getenv("WEBHOOK_SECRET", "").strip()

TELEGRAM_MSG_LIMIT = 4000
STREAM_EDIT_INTERVAL_SEC = 1.35
MIN_FIRST_STREAM_CHARS = 24
MIN_STREAM_EDIT_DELTA_CHARS = 32
MAX_EXCERPT_CHARS = 5000

logging.basicConfig(
    format="%(asctime)s | %(levelname)-8s | %(name)s | %(message)s",
    level=logging.INFO,
)
logging.getLogger("httpx").setLevel(logging.WARNING)
logging.getLogger("aiohttp.access").setLevel(logging.WARNING)
logger = logging.getLogger("telegram-cloud-bot")

START_TIME = time.monotonic()


# --------------------------------------------------------------------------
# Suhbat tarixini diskda saqlash
# --------------------------------------------------------------------------
class HistoryStore:
    """Har bir chat uchun xabarlar tarixini xotirada + diskda atomar saqlaydi."""

    def __init__(self, path: Path, max_messages: int) -> None:
        self.path = path
        self.max_messages = max_messages
        self._data: dict[str, deque[dict[str, str]]] = {}
        self._load()

    def _load(self) -> None:
        if not self.path.exists():
            return
        try:
            raw = json.loads(self.path.read_text(encoding="utf-8"))
            for chat_key, messages in raw.items():
                self._data[str(chat_key)] = deque(messages)
            logger.info("Suhbat tarixi yuklandi: %s chat", len(self._data))
        except Exception as exc:
            logger.warning("Tarix faylini o'qib bo'lmadi (%s), yangidan boshlanadi", exc)

    def _save(self) -> None:
        try:
            self.path.parent.mkdir(parents=True, exist_ok=True)
            tmp = self.path.with_suffix(".tmp")
            payload = {k: list(v) for k, v in self._data.items()}
            tmp.write_text(
                json.dumps(payload, ensure_ascii=False, indent=2),
                encoding="utf-8",
            )
            tmp.replace(self.path)
        except Exception as exc:
            logger.warning("Tarixni saqlab bo'lmadi: %s", exc)

    def get(self, chat_key: str) -> list[dict[str, str]]:
        return list(self._data.get(chat_key, []))

    def append(self, chat_key: str, role: str, content: str) -> None:
        dq = self._data.setdefault(chat_key, deque())
        dq.append({"role": role, "content": content})
        while len(dq) > self.max_messages or (dq and dq[0]["role"] != "user"):
            dq.popleft()
        self._save()

    def clear(self, chat_key: str) -> None:
        self._data.pop(chat_key, None)
        self._save()


history = HistoryStore(HISTORY_FILE, MAX_HISTORY_MESSAGES)
chat_locks: dict[str, asyncio.Lock] = defaultdict(asyncio.Lock)
ai_client = AsyncOpenAI(api_key=AI_API_KEY or "missing", base_url=AI_BASE_URL, timeout=60.0)


# --------------------------------------------------------------------------
# Yordamchi funksiyalar
# --------------------------------------------------------------------------
def chat_key_for(message: Message) -> str:
    biz = getattr(message, "business_connection_id", None)
    if biz:
        return f"biz_{biz}_{message.chat_id}"
    return str(message.chat_id)


def split_message(text: str, limit: int = TELEGRAM_MSG_LIMIT) -> list[str]:
    if len(text) <= limit:
        return [text]
    parts: list[str] = []
    remaining = text
    while len(remaining) > limit:
        cut = remaining.rfind("\n", 0, limit)
        if cut < limit // 2:
            cut = remaining.rfind(" ", 0, limit)
        if cut < limit // 2:
            cut = limit
        parts.append(remaining[:cut].rstrip())
        remaining = remaining[cut:].lstrip()
    if remaining:
        parts.append(remaining)
    return parts


def should_process_message(message: Message, bot_username: str) -> bool:
    is_business = bool(getattr(message, "business_connection_id", None))
    chat_type = getattr(message.chat, "type", "private")
    is_group = chat_type in ("group", "supergroup")

    if REPLY_MODE == "private_only" and (is_group or is_business):
        return False
    if REPLY_MODE == "group_only" and not is_group:
        return False
    if REPLY_MODE == "business_only" and not is_business:
        return False

    if is_group and not GROUP_REPLY_ALL:
        text = (message.text or message.caption or "").lower()
        uname = bot_username.lower().lstrip("@")
        mentioned = bool(uname and f"@{uname}" in text)
        replied_to_bot = bool(
            message.reply_to_message
            and message.reply_to_message.from_user
            and message.reply_to_message.from_user.is_bot
        )
        return mentioned or replied_to_bot

    return True


async def send_reply(
    context: ContextTypes.DEFAULT_TYPE,
    message: Message,
    text: str,
) -> Message:
    biz_id = getattr(message, "business_connection_id", None)
    thread_id = getattr(message, "message_thread_id", None)
    kwargs: dict[str, Any] = {
        "chat_id": message.chat_id,
        "text": text,
    }
    if biz_id:
        kwargs["business_connection_id"] = biz_id
    else:
        kwargs["reply_to_message_id"] = message.message_id
    if thread_id:
        kwargs["message_thread_id"] = thread_id
    return await context.bot.send_message(**kwargs)


async def edit_reply(
    context: ContextTypes.DEFAULT_TYPE,
    message: Message,
    sent_msg: Message,
    text: str,
) -> None:
    biz_id = getattr(message, "business_connection_id", None)
    kwargs: dict[str, Any] = {
        "chat_id": sent_msg.chat_id,
        "message_id": sent_msg.message_id,
        "text": text,
    }
    if biz_id:
        kwargs["business_connection_id"] = biz_id
    await context.bot.edit_message_text(**kwargs)


async def send_photo_reply(
    context: ContextTypes.DEFAULT_TYPE,
    message: Message,
    photo_bytes: bytes,
    caption: str = "",
) -> Message:
    biz_id = getattr(message, "business_connection_id", None)
    thread_id = getattr(message, "message_thread_id", None)
    kwargs: dict[str, Any] = {
        "chat_id": message.chat_id,
        "photo": photo_bytes,
    }
    if caption:
        kwargs["caption"] = caption[:1000]
    if biz_id:
        kwargs["business_connection_id"] = biz_id
    else:
        kwargs["reply_to_message_id"] = message.message_id
    if thread_id:
        kwargs["message_thread_id"] = thread_id
    return await context.bot.send_photo(**kwargs)


GREETING_ONLY_RE = re.compile(
    r"^(salom|assalomu\s+alaykum|va\s+alaykum\s+assalom|qalaysiz|qandaysiz|yaxshimisiz|"
    r"rahmat|raxmat|ok|xo'p|xop|tushundim|ha|yo'q|yoq|hello|hi|hey|thanks|"
    r"привет|здравствуйте|спасибо|ок)[!?. \t]*$",
    re.IGNORECASE,
)
BOT_SELF_QUERY_RE = re.compile(
    r"(sen\s+kim|siz\s+kim|kim\s+yarat|qanday\s+yaratil|qanaqa\s+yaratil|"
    r"nima\s+qila\s+olasan|o'zing\s+haqing|ozing\s+haqing|isming\s+nima|"
    r"who\s+are\s+you|who\s+made\s+you|кто\s+ты)",
    re.IGNORECASE,
)
SOURCE_REQUEST_CUES = (
    "manba", "manbalar", "manbasi", "manbasini", "havola", "link", "ssilka", "url",
    "sayt", "sayti", "saytini", "rasmiy sayt", "qayerdan olding", "qayerdan",
    "источник", "ссылк", "сайт", "source", "sources", "reference", "website",
)
FACTUAL_CUE_WORDS = (
    "nechta", "qancha", "qaysi", "qachon", "qayerda", "kim",
    "ball", "ballar", "kirish", "kvota", "yo'nalish", "yonalish", "fakultet",
    "universitet", "institut", "oliygoh", "ta'lim", "talim", "kontrakt", "stipendiya",
    "narx", "kurs", "dollar", "evro", "rubl", "valyuta", "ob-havo", "harorat",
    "yangilik", "xabar", "bugun", "kecha", "ertaga", "qonun", "modda", "qaror", "farmon", "kodeks",
    "statistika", "manzil", "telefon", "jadval", "reys", "poezd", "samolyot",
    "chempion", "natija", "futbol", "o'yin", "prezident", "vazirlik", "hokim", "hokimiyat",
    "aholi", "poytaxt", "reyting", "soliq", "pensiya", "maosh", "2025", "2026", "2027",
    "сколько", "какой", "какие", "когда", "где", "университет",
    "проходной", "балл", "курс", "доллар", "цена", "закон", "новости",
    "how many", "which", "score", "admission", "university", "price", "news", "rate",
)
CURRENCY_QUERY_CUES = (
    "dollar", "evro", "euro", "rubl", "valyuta", "kurs", "kursi",
    "usd", "eur", "rub", "funt", "gbp", "tenge", "kzt", "yuan", "cny",
    "markaziy bank", "cbu", "доллар", "евро", "рубль", "валюта", "курс",
    "exchange rate", "currency",
)
WATERMARK_STOCK_DOMAINS = {
    "shutterstock.com", "istockphoto.com", "alamy.com", "dreamstime.com",
    "123rf.com", "depositphotos.com", "gettyimages.com", "vecteezy.com",
    "freepik.com", "stock.adobe.com", "pond5.com", "plus.unsplash.com",
}
JUNK_DOMAINS = {
    "youtube.com", "m.youtube.com", "youtu.be",
    "instagram.com", "www.instagram.com",
    "tiktok.com", "www.tiktok.com",
    "facebook.com", "m.facebook.com", "fb.com",
    "ebay.com", "www.ebay.com",
    "aliexpress.com", "www.aliexpress.com",
    "amazon.com", "www.amazon.com",
    "pinterest.com", "ok.ru", "vk.com", "rutube.ru",
}
HIGH_AUTHORITY_DOMAINS = (
    "gov.uz", "lex.uz", "uzbmb.uz", "dtm.uz", "bilim.uz", "edu.uz",
    "my.gov.uz", "stat.uz", "cbu.uz", "prezident.uz", "soliq.uz", "norma.uz",
    "oliygoh.uz", "infoedu.uz", "abituriyent.info", "abt.uz", "mandat.uzbmb.uz",
    "testmakon.uz", "otm.uz", "akadem.uz", "ilmlar.uz",
    "univ-silkroad.uz", "tuit.uz", "nuu.uz", "tsul.uz", "tdiu.uz", "samdu.uz",
    "kun.uz", "gazeta.uz", "uza.uz", "daryo.uz", "spot.uz", "xabar.uz", "qalampir.uz",
)
UZ_EDU_QUERY_CUES = (
    "universitet", "institut", "oliygoh", "otm", "kirish ball", "o'tish ball", "otish ball",
    "ballar", "ballari", "yo'nalish", "yonalish", "kvota", "qabul", "bakalavr", "magistratura",
    "контракт", "грант", "проходной балл", "университет", "институт", "направлен",
)
STOP_WORDS = {
    "va", "ham", "bilan", "uchun", "qancha", "nechta", "qanday", "qaysi",
    "mavjud", "nima", "bor", "bu", "ushbu", "haqida", "dan", "ning",
    "shahridagi", "tumanidagi", "viloyatidagi", "ularning",
}
SEARCH_HEADERS = {
    "User-Agent": "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Safari/537.36",
    "Accept-Language": "uz-UZ,uz;q=0.9,ru;q=0.8,en;q=0.7",
}


def user_requested_sources(prompt: str) -> bool:
    lower = prompt.lower()
    for cue in SOURCE_REQUEST_CUES:
        if cue in ("url", "link", "sayt"):
            if re.search(rf"\b{re.escape(cue)}\b", lower):
                return True
        elif cue in lower:
            return True
    return False


def _is_currency_query(prompt: str) -> bool:
    lower = _normalize_uzbek_query(prompt).lower()
    for cue in CURRENCY_QUERY_CUES:
        if len(cue) <= 3:
            if re.search(rf"\b{re.escape(cue)}\b", lower):
                return True
        elif cue in lower:
            return True
    return False


def needs_web_search(prompt: str) -> bool:
    clean = prompt.strip()
    if len(clean) < 8 or GREETING_ONLY_RE.match(clean):
        return False
    if BOT_SELF_QUERY_RE.search(clean):
        return False
    lower = clean.lower()
    if any(cue in lower for cue in FACTUAL_CUE_WORDS) or _is_currency_query(clean):
        return True
    if "?" in clean:
        return len(clean.split()) >= 4
    return False


def _normalize_uzbek_query(raw: str) -> str:
    return re.sub(
        r"\s+",
        " ",
        raw.replace("ʻ", "'").replace("ʼ", "'").replace("’", "'").replace("‘", "'").replace("`", "'"),
    ).strip()


def _extract_domain(url: str) -> str:
    try:
        host = urlparse(url).hostname or ""
        return host.lower().removeprefix("www.")
    except Exception:
        return ""


def _is_junk_domain(domain: str) -> bool:
    lower = domain.lower()
    return any(lower == junk or lower.endswith(f".{junk}") for junk in JUNK_DOMAINS)


def _extract_query_tokens(query: str) -> list[str]:
    parts = re.split(r"[^a-z0-9а-яё'ўқғҳ]+", query.lower())
    seen: list[str] = []
    for part in parts:
        if len(part) >= 3 and part not in STOP_WORDS and part not in seen:
            seen.append(part)
    return seen


def _compute_authority_and_relevance_score(
    item: dict[str, Any], domain: str, query_tokens: list[str]
) -> int:
    lower_domain = domain.lower()
    combined = f"{item.get('title', '')} {item.get('snippet', '')} {lower_domain}".lower()

    if lower_domain in ("gov.uz", "edu.uz") or lower_domain.endswith((".gov.uz", ".edu.uz")):
        score = 60
    elif any(lower_domain == d or lower_domain.endswith(f".{d}") for d in HIGH_AUTHORITY_DOMAINS):
        score = 50
    elif lower_domain.endswith(".uz"):
        score = 35
    elif lower_domain.endswith((".gov", ".edu")):
        score = 30
    elif "wikipedia.org" in lower_domain:
        score = 20
    else:
        score = 5

    hits = 0
    for tok in query_tokens:
        if tok in combined:
            hits += 1
            score += 12
    if query_tokens and hits == 0:
        return 0
    return score


def _deduplicate_and_rank(
    items: list[dict[str, Any]], query_tokens: list[str], allow_social_links: bool = False
) -> list[dict[str, Any]]:
    seen_urls: set[str] = set()
    scored: list[dict[str, Any]] = []
    for item in items:
        norm = str(item.get("url", "")).rstrip("/")
        if not norm or norm in seen_urls:
            continue
        seen_urls.add(norm)
        domain = _extract_domain(norm)
        if not domain:
            continue
        if not allow_social_links and _is_junk_domain(domain):
            continue
        score = _compute_authority_and_relevance_score(item, domain, query_tokens)
        if score <= 0:
            continue
        scored.append({**item, "url": norm, "domain": domain, "authority_score": score})
    scored.sort(key=lambda x: x["authority_score"], reverse=True)
    return scored


def _strip_html(raw: str) -> str:
    text = re.sub(r"<[^>]+>", " ", raw)
    return re.sub(r"\s+", " ", html_lib.unescape(text)).strip()


def _extract_readable_excerpt(html: str) -> str:
    if not html:
        return ""
    main_m = re.search(r"<main[^>]*>(.*?)</main>", html, flags=re.IGNORECASE | re.DOTALL)
    src_slice = main_m.group(1) if main_m and len(main_m.group(1)) >= 300 else html
    without_noise = re.sub(
        r"<(script|style|noscript|nav|header|footer|svg)[^>]*>.*?</\1>",
        " ",
        src_slice,
        flags=re.IGNORECASE | re.DOTALL,
    )
    without_noise = re.sub(
        r"<(br|p|div|li|tr|h[1-6])[^>]*>",
        "\n",
        without_noise,
        flags=re.IGNORECASE,
    )
    text = re.sub(r"<[^>]+>", " ", without_noise)
    text = html_lib.unescape(text)
    text = re.sub(r"[ \t\r]+", " ", text)
    text = re.sub(r"\n[ \t]*", "\n", text)
    text = re.sub(r"\n{2,}", "\n", text).strip()
    if len(text) <= MAX_EXCERPT_CHARS:
        return text
    cut = text[:MAX_EXCERPT_CHARS]
    if "\n" in cut:
        cut = cut.rsplit("\n", 1)[0]
    return cut.strip()


def _is_uz_edu_query(query: str) -> bool:
    lower = _normalize_uzbek_query(query).lower()
    return any(cue in lower for cue in UZ_EDU_QUERY_CUES)


def _build_search_query(normalized_query: str) -> str:
    cleaned = re.sub(
        r"\b(shahridagi|tumanidagi|viloyatidagi|nechta|qanday|qancha|qaysi|mavjud|ushbu|haqida|ma'lumot|malumot|ber|ayting|topib|iltimos|va|ham|bor)\b",
        " ",
        normalized_query.replace('"', " ").replace("?", " ").replace("!", " "),
        flags=re.IGNORECASE,
    )
    deduped: list[str] = []
    seen: set[str] = set()
    for w in cleaned.split():
        low = w.lower()
        if low not in seen:
            seen.add(low)
            deduped.append(w)
    compact = " ".join(deduped).strip()
    if sum(1 for w in deduped if len(w) >= 2) >= 2:
        return compact[:140].strip()
    return normalized_query[:140].strip()


def _match_portal_slugs(
    html: str, href_regex: str, base_url: str, source_name: str, tokens: list[str]
) -> list[dict[str, Any]]:
    if not html:
        return []
    seen: set[str] = set()
    candidates: list[dict[str, Any]] = []
    for path, slug, raw_anchor in re.findall(href_regex, html, flags=re.IGNORECASE | re.DOTALL):
        low_slug = slug.lower()
        if low_slug.isdigit() or len(low_slug) < 5:
            continue
        full_url = f"{base_url}{path}"
        if full_url in seen:
            continue
        seen.add(full_url)
        slug_norm = low_slug.replace("-", " ")
        anchor_text = _strip_html(raw_anchor)
        haystack = f"{slug_norm} {anchor_text}".lower()
        hit_score = sum(
            20 for tok in tokens
            if len(tok.replace("'", "")[:6]) >= 3 and tok.replace("'", "")[:6] in haystack
        )
        if hit_score >= 20:
            title = anchor_text if len(anchor_text) >= 6 else f"{source_name}: {slug_norm}"
            candidates.append(
                {
                    "title": title,
                    "snippet": f"{source_name} kirish ballari va ta'lim yo'nalishlari jadvali",
                    "url": full_url,
                    "authority_score": hit_score + 25,
                }
            )
    candidates.sort(key=lambda x: x["authority_score"], reverse=True)
    return candidates[:2]


async def _fetch_uz_edu_candidates(session: aiohttp.ClientSession, query: str) -> list[dict[str, Any]]:
    all_tokens = _extract_query_tokens(query)
    skip = {"ta'lim", "talim", "yo'nalish", "yo'nalishlari", "yonalish", "yonalishlari", "kirish", "ball", "ballari", "ballar", "kvota", "kvotalar"}
    tokens = [t for t in all_tokens if t not in skip] or all_tokens
    search_term = next(
        (t for t in tokens if len(t) >= 4 and t not in {"xalqaro", "universiteti", "universitetida", "instituti"}),
        tokens[0] if tokens else "",
    )

    async def get_infoedu() -> list[dict[str, Any]]:
        try:
            async with session.get("https://infoedu.uz/oliygohlar", headers=SEARCH_HEADERS) as resp:
                if resp.status != 200:
                    return []
                raw = (await resp.content.read(450_000)).decode("utf-8", errors="ignore")
                return _match_portal_slugs(
                    raw,
                    r'href="(/oliygoh/([a-z0-9-]+))"[^>]*>(.*?)</a>',
                    "https://infoedu.uz",
                    "Infoedu",
                    tokens,
                )
        except Exception:
            return []

    async def get_oliygoh() -> list[dict[str, Any]]:
        try:
            u = f"https://oliygoh.uz/oliygohlar?search={quote_plus(search_term)}"
            async with session.get(u, headers=SEARCH_HEADERS) as resp:
                if resp.status != 200:
                    return []
                raw = (await resp.content.read(240_000)).decode("utf-8", errors="ignore")
                return _match_portal_slugs(
                    raw,
                    r'href="(/oliygohlar/([a-z0-9-]+))"[^>]*>(.*?)</a>',
                    "https://oliygoh.uz",
                    "Oliygoh",
                    tokens,
                )
        except Exception:
            return []

    res1, res2 = await asyncio.gather(get_infoedu(), get_oliygoh(), return_exceptions=True)
    out: list[dict[str, Any]] = []
    if isinstance(res1, list):
        out.extend(res1)
    if isinstance(res2, list):
        out.extend(res2)
    return out


async def _fetch_clean_page_excerpt(session: aiohttp.ClientSession, url: str) -> str:
    try:
        async with session.get(url, headers=SEARCH_HEADERS, allow_redirects=True) as resp:
            if resp.status != 200:
                return ""
            ctype = resp.headers.get("Content-Type", "").lower()
            if ctype and "text/html" not in ctype and "text/plain" not in ctype:
                return ""
            raw_bytes = await resp.content.read(360_000)
            html = raw_bytes.decode("utf-8", errors="ignore")
            return _extract_readable_excerpt(html)
    except Exception:
        return ""


async def _fetch_ddg_results(session: aiohttp.ClientSession, query: str, limit: int = 8) -> list[dict[str, str]]:
    url = f"https://html.duckduckgo.com/html/?q={quote_plus(query)}"
    try:
        async with session.get(url, headers=SEARCH_HEADERS) as resp:
            if resp.status != 200:
                return []
            html = await resp.text()
    except Exception:
        return []

    anchors = re.findall(
        r'<a[^>]*class="[^"]*result__a[^"]*"[^>]*href="([^"]+)"[^>]*>(.*?)</a>',
        html,
        flags=re.IGNORECASE | re.DOTALL,
    )
    snippets = re.findall(
        r'class="[^"]*result__snippet[^"]*"[^>]*>(.*?)</(?:a|div|span)>',
        html,
        flags=re.IGNORECASE | re.DOTALL,
    )
    out: list[dict[str, str]] = []
    for idx, (raw_href, raw_title) in enumerate(anchors):
        if len(out) >= limit:
            break
        href = html_lib.unescape(raw_href)
        parsed = urlparse(href)
        qs = parse_qs(parsed.query)
        resolved = unquote(qs["uddg"][0]) if "uddg" in qs and qs["uddg"] else href
        if resolved.startswith("//"):
            resolved = f"https:{resolved}"
        if not resolved.startswith(("http://", "https://")):
            continue
        title = _strip_html(raw_title)
        if not title:
            continue
        snippet = _strip_html(snippets[idx]) if idx < len(snippets) else ""
        out.append({"title": title, "snippet": snippet, "url": resolved})
    return out


async def _fetch_wiki_results(
    session: aiohttp.ClientSession, lang: str, query: str, limit: int = 2
) -> list[dict[str, Any]]:
    url = (
        f"https://{lang}.wikipedia.org/w/api.php?action=query&generator=search"
        f"&gsrsearch={quote_plus(query)}&gsrlimit={limit}&prop=extracts&exintro=1"
        f"&explaintext=1&exchars=750&utf8=1&format=json"
    )
    try:
        async with session.get(url, headers={"User-Agent": "ShaftoliCloudBot/1.0"}) as resp:
            if resp.status != 200:
                return []
            payload = await resp.json()
    except Exception:
        return []
    pages = (payload.get("query") or {}).get("pages") or {}
    ordered: list[tuple[int, dict[str, Any]]] = []
    for page in pages.values():
        title = str(page.get("title", "")).strip()
        if not title:
            continue
        extract = re.sub(r"\s+", " ", str(page.get("extract", ""))).strip()
        slug = quote_plus(title.replace(" ", "_"))
        order = int(page.get("index", 99))
        ordered.append(
            (
                order,
                {
                    "title": f"{title} (Wikipedia)",
                    "snippet": extract[:240],
                    "url": f"https://{lang}.wikipedia.org/wiki/{slug}",
                    "page_excerpt": extract,
                    "authority_score": 15,
                    "skip_page_fetch": len(extract) >= 180,
                },
            )
        )
    ordered.sort(key=lambda pair: pair[0])
    return [item for _, item in ordered]


def _parse_cbu_rates_json(json_body: str, query: str) -> list[dict[str, Any]]:
    if not json_body:
        return []
    try:
        arr = json.loads(json_body)
    except Exception:
        return []
    if not isinstance(arr, list) or not arr:
        return []
    lower_q = query.lower()
    major = ("USD", "EUR", "RUB", "GBP", "KZT", "CNY", "TRY")
    date_str = str((arr[0] or {}).get("Date", "")).strip()
    lines: list[str] = []
    for obj in arr:
        if not isinstance(obj, dict):
            continue
        ccy = str(obj.get("Ccy", "")).upper()
        name_uz = str(obj.get("CcyNm_UZ") or obj.get("CcyNm_EN") or "")
        nominal = str(obj.get("Nominal") or "1")
        rate = str(obj.get("Rate") or "")
        diff = str(obj.get("Diff") or "")
        if not ccy or not rate:
            continue
        req_explicit = ccy.lower() in lower_q or (len(name_uz) >= 4 and name_uz.lower()[:5] in lower_q)
        if ccy in major or req_explicit:
            diff_lbl = diff if diff.startswith("-") else f"+{diff}"
            lines.append(f"{nominal} {name_uz} ({ccy}) = {rate} so'm ({diff_lbl})")
    if not lines:
        return []
    header = "O'zbekiston Markaziy banki (cbu.uz) rasmiy valyuta kurslari"
    if date_str:
        header = f"{header} (Sana: {date_str})"
    excerpt = "\n".join([f"{header}:"] + [f"• {line}" for line in lines])
    return [
        {
            "title": f"Markaziy bank rasmiy valyuta kurslari ({date_str})",
            "snippet": " | ".join(lines[:3]),
            "url": "https://cbu.uz/uz/",
            "page_excerpt": excerpt,
            "authority_score": 120,
            "skip_page_fetch": True,
        }
    ]


async def _fetch_cbu_exchange_rates(session: aiohttp.ClientSession, query: str) -> list[dict[str, Any]]:
    try:
        async with session.get("https://cbu.uz/uz/arkhiv-kursov-valyut/json/", headers=SEARCH_HEADERS) as resp:
            if resp.status != 200:
                return []
            body = (await resp.content.read(120_000)).decode("utf-8", errors="ignore")
            return _parse_cbu_rates_json(body, query)
    except Exception:
        return []


def _parse_rss_news_items(xml: str, limit: int = 5, unwrap_bing_url: bool = False) -> list[dict[str, Any]]:
    if not xml:
        return []
    out: list[dict[str, Any]] = []
    for block in re.findall(r"<item>(.*?)</item>", xml, flags=re.IGNORECASE | re.DOTALL):
        if len(out) >= limit:
            break
        t_m = re.search(r"<title>(?:<!\[CDATA\[)?(.*?)(?:\]\]>)?</title>", block, flags=re.IGNORECASE | re.DOTALL)
        l_m = re.search(r"<link>(?:<!\[CDATA\[)?(.*?)(?:\]\]>)?</link>", block, flags=re.IGNORECASE | re.DOTALL)
        d_m = re.search(r"<description>(?:<!\[CDATA\[)?(.*?)(?:\]\]>)?</description>", block, flags=re.IGNORECASE | re.DOTALL)
        p_m = re.search(r"<pubDate>(.*?)</pubDate>", block, flags=re.IGNORECASE | re.DOTALL)
        title = _strip_html(t_m.group(1)) if t_m else ""
        link = _strip_html(l_m.group(1)) if l_m else ""
        if not title or not link.startswith("http"):
            continue
        if unwrap_bing_url:
            qs = parse_qs(urlparse(link).query)
            if "url" in qs and qs["url"]:
                link = unquote(qs["url"][0])
        desc = _strip_html(d_m.group(1)) if d_m else ""
        pub_date = _strip_html(p_m.group(1)) if p_m else ""
        parts = []
        if pub_date:
            parts.append(f"[{pub_date}]")
        if desc and desc != title:
            parts.append(desc)
        snippet = " ".join(parts)[:380]
        out.append(
            {
                "title": title,
                "snippet": snippet,
                "url": link,
                "skip_page_fetch": "news.google.com" in link,
            }
        )
    return out


async def _fetch_bing_news_rss(
    session: aiohttp.ClientSession, query: str, limit: int = 5
) -> list[dict[str, Any]]:
    url = f"https://www.bing.com/news/search?q={quote_plus(query)}&format=rss"
    try:
        async with session.get(url, headers=SEARCH_HEADERS) as resp:
            if resp.status != 200:
                return []
            xml = (await resp.content.read(180_000)).decode("utf-8", errors="ignore")
            return _parse_rss_news_items(xml, limit=limit, unwrap_bing_url=True)
    except Exception:
        return []


async def _fetch_google_news_rss(
    session: aiohttp.ClientSession, query: str, limit: int = 4
) -> list[dict[str, Any]]:
    url = f"https://news.google.com/rss/search?q={quote_plus(query)}&hl=uz&gl=UZ&ceid=UZ:uz"
    try:
        async with session.get(url, headers=SEARCH_HEADERS) as resp:
            if resp.status != 200:
                return []
            xml = (await resp.content.read(180_000)).decode("utf-8", errors="ignore")
            return _parse_rss_news_items(xml, limit=limit, unwrap_bing_url=False)
    except Exception:
        return []


async def fetch_live_web_results(
    query: str, max_results: int = 6, allow_social_links: bool = False
) -> list[dict[str, Any]]:
    clean = _normalize_uzbek_query(query)[:260]
    if not clean:
        return []
    keyword_q = _build_search_query(clean)
    edu_mode = _is_uz_edu_query(clean)
    curr_mode = _is_currency_query(clean)
    timeout = aiohttp.ClientTimeout(total=5.0)
    async with aiohttp.ClientSession(timeout=timeout) as session:
        cbu_items, edu_items, ddg, b_news, g_news, uz_wiki, ru_wiki, en_wiki = await asyncio.gather(
            asyncio.wait_for(_fetch_cbu_exchange_rates(session, clean), timeout=2.0)
            if curr_mode
            else asyncio.sleep(0, result=[]),
            asyncio.wait_for(_fetch_uz_edu_candidates(session, clean), timeout=2.4)
            if edu_mode
            else asyncio.sleep(0, result=[]),
            asyncio.wait_for(_fetch_ddg_results(session, keyword_q, 8), timeout=2.2),
            asyncio.wait_for(_fetch_bing_news_rss(session, keyword_q, 5), timeout=2.2),
            asyncio.wait_for(_fetch_google_news_rss(session, keyword_q, 4), timeout=2.2),
            asyncio.wait_for(_fetch_wiki_results(session, "uz", keyword_q, 2), timeout=1.6),
            asyncio.wait_for(_fetch_wiki_results(session, "ru", keyword_q, 2), timeout=1.6),
            asyncio.wait_for(_fetch_wiki_results(session, "en", keyword_q, 2), timeout=1.6),
            return_exceptions=True,
        )
        raw_merged: list[dict[str, Any]] = []
        for batch in (cbu_items, edu_items, ddg, b_news, g_news, uz_wiki, ru_wiki, en_wiki):
            if isinstance(batch, list):
                raw_merged.extend(batch)

        tokens = _extract_query_tokens(clean)
        ranked = _deduplicate_and_rank(raw_merged, tokens, allow_social_links)[:max_results]
        to_enrich = [item for item in ranked if not item.get("skip_page_fetch") and not item.get("page_excerpt")][:3]
        if to_enrich:
            try:
                excerpts = await asyncio.wait_for(
                    asyncio.gather(
                        *(_fetch_clean_page_excerpt(session, item["url"]) for item in to_enrich),
                        return_exceptions=True,
                    ),
                    timeout=2.6,
                )
                for idx, excerpt in enumerate(excerpts):
                    if isinstance(excerpt, str) and excerpt:
                        to_enrich[idx]["page_excerpt"] = excerpt
            except asyncio.TimeoutError:
                pass
        return ranked


IMAGE_GEN_CMD_RE = re.compile(r"^/(imagine|draw|gen|art|chiz)\b\s*", re.IGNORECASE)
IMAGE_GEN_ACTION_RE = re.compile(
    r"(generatsiya|generate|chiz|chizib|yarat|yaratib|yasab|tasvirla|tayyorla|dizayn|render|"
    r"illustration|ilustratsiya|paint|sketch|сгенерируй|нарисуй|создай|"
    r"draw\s+(?:me\s+)?(?:a|an)?|make\s+(?:me\s+)?(?:a|an)?|create\s+(?:me\s+)?(?:a|an)?)",
    re.IGNORECASE,
)
IMAGE_WORD_RE = re.compile(
    r"(rasm|surat|foto|kartink|izobrajen|изображен|картинк|фото|image|picture|photo|pic|art|logo|avatar|poster|fon|oboy|wallpaper)",
    re.IGNORECASE,
)
IMAGE_EDIT_CUE_RE = re.compile(
    r"(o'zgartir|ozgartir|almashtir|tahrirla|anime|multfilm|pixar|3d|uslub|kiydir|"
    r"qo'sh|qosh|olib tashla|edit|remix|style|cartoon|transform|измени|отредактируй|переделай)",
    re.IGNORECASE,
)
IMAGE_SEARCH_CMD_RE = re.compile(r"^/(img|image|rasm|foto|photo)\b\s*", re.IGNORECASE)
IMAGE_SEARCH_ACTION_RE = re.compile(
    r"(yubor|tashla|top|topib|ber|ko'rsat|korsat|qidir|chiqar|send|find|show|get|give|"
    r"look\s+up|search|найди|покажи|пришли|отправь|скинь)",
    re.IGNORECASE,
)
IMAGE_DIRECT_POSSESSIVE_RE = re.compile(
    r"\b(rasmi|rasmini|rasmlari|rasmlarini|surati|suratini|fotosi|fotosini|ko'rinishi|korinishi)\b",
    re.IGNORECASE,
)
IMAGE_ANALYSIS_EXCL_RE = re.compile(
    r"(rasmda|rasmdagi|rasmga|suratda|fotoda|tahlil|tushuntir|o'qi|oqi|nima bor|nima deyilgan|qaysi|kim bu rasm|what is in)",
    re.IGNORECASE,
)


def is_image_generation_request(raw_prompt: str, has_attached_photo: bool = False) -> bool:
    norm = _normalize_uzbek_query(raw_prompt).strip()
    if not norm:
        return False
    if IMAGE_GEN_CMD_RE.search(norm):
        return True
    if has_attached_photo:
        return bool(IMAGE_GEN_ACTION_RE.search(norm) or IMAGE_EDIT_CUE_RE.search(norm))
    low = norm.lower()
    if IMAGE_GEN_ACTION_RE.search(norm) and (
        IMAGE_WORD_RE.search(norm)
        or any(k in low for k in ("generatsiya", "chiz", "нарисуй", "сгенерируй"))
    ):
        return True
    return False


def extract_image_generation_prompt(raw_prompt: str) -> str:
    cleaned = IMAGE_GEN_CMD_RE.sub("", _normalize_uzbek_query(raw_prompt)).strip()
    return cleaned or "A creative, high-quality artistic illustration"


def is_image_search_request(raw_prompt: str, has_attached_photo: bool = False) -> bool:
    if has_attached_photo:
        return False
    norm = _normalize_uzbek_query(raw_prompt).strip()
    if not norm or is_image_generation_request(norm, has_attached_photo=False):
        return False
    if IMAGE_SEARCH_CMD_RE.search(norm):
        return True
    if IMAGE_ANALYSIS_EXCL_RE.search(norm):
        return False
    if not IMAGE_WORD_RE.search(norm):
        return False
    if IMAGE_SEARCH_ACTION_RE.search(norm):
        return True
    words = norm.split()
    if IMAGE_DIRECT_POSSESSIVE_RE.search(norm):
        return 2 <= len(words) <= 8
    if 2 <= len(words) <= 6 and "?" not in norm and re.search(
        r"\b(rasm|rasmi|rasmlar|surat|surati|foto|fotosi|photo|picture|image|pic)\b",
        norm,
        flags=re.IGNORECASE,
    ):
        return True
    return False


def extract_image_search_query(raw_prompt: str) -> str:
    cleaned = IMAGE_SEARCH_CMD_RE.sub("", _normalize_uzbek_query(raw_prompt))
    cleaned = re.sub(r'[?!"\'«»]', " ", cleaned)
    cleaned = re.sub(
        r"\b(menga|manga|iltimos|bitta|bitda|bror|biror|bir|haqiqiy|asl|aniq|yangi|eng|chiroyli|qani|"
        r"haqida|haqidagi|odam|odamning|narsa|narsaning|"
        r"rasmini|rasmlar|rasmlarini|rasmlari|rasmi|rasm|suratini|surati|surat|fotosini|fotosi|foto|ko'rinishi|korinishi|"
        r"yuborib|yuboring|yubor|tashlab|tashlang|tashla|topib|toping|top|bering|ber|ko'rsatib|ko'rsating|ko'rsat|korsat|qidirib|qidir|chiqarib|chiqar|"
        r"send|find|show|give|get|photo|picture|image|pic|of|me|a|an|the|"
        r"найди|покажи|пришли|отправь|скинь|фото|картинку|картинка|изображение)\b",
        " ",
        cleaned,
        flags=re.IGNORECASE,
    )
    cleaned = re.sub(r"\s+", " ", cleaned).strip()
    return (cleaned or _normalize_uzbek_query(raw_prompt)[:90])[:100]


def _is_skipped_image_url(url: str) -> bool:
    low = url.lower()
    return low.endswith((".svg", ".gif", ".ico")) or ".svg?" in low


def _is_watermark_domain(domain: str) -> bool:
    low = domain.lower()
    return any(low == d or low.endswith(f".{d}") for d in WATERMARK_STOCK_DOMAINS)


def _compute_image_relevance_score(
    title: str, image_url: str, page_url: str, domain: str, query_tokens: list[str], base_score: int
) -> int:
    score = base_score
    low_domain = domain.lower()
    if "wikimedia.org" in low_domain or "wikipedia.org" in low_domain:
        score += 12
    if low_domain.endswith((".uz", ".gov", ".edu")):
        score += 6
    if query_tokens:
        haystack = f"{title} {image_url} {page_url} {low_domain}".lower()
        hits = 0
        for tok in query_tokens:
            root = tok.replace("'", "")[:6]
            if len(root) >= 3 and (tok in haystack or root in haystack):
                hits += 1
                score += 18
        if hits == len(query_tokens):
            score += 24
        elif hits == 0:
            score -= 22
    return score


async def _fetch_bing_images(session: aiohttp.ClientSession, query: str) -> list[dict[str, Any]]:
    url = f"https://www.bing.com/images/async?q={quote_plus(query)}&first=1&count=12&adlt=moderate"
    try:
        async with session.get(url, headers=SEARCH_HEADERS) as resp:
            if resp.status != 200:
                return []
            html = (await resp.content.read(240_000)).decode("utf-8", errors="ignore")
    except Exception:
        return []

    query_tokens = _extract_query_tokens(query)
    out: list[dict[str, Any]] = []
    seen: set[str] = set()
    for raw_json in re.findall(r'\bm="([^"]*murl[^"]*)"', html, flags=re.IGNORECASE):
        if len(out) >= 12:
            break
        try:
            obj = json.loads(html_lib.unescape(raw_json))
        except Exception:
            continue
        img_url = str(obj.get("murl", "")).strip()
        if not img_url.startswith("http") or img_url in seen or _is_skipped_image_url(img_url):
            continue
        seen.add(img_url)
        domain = _extract_domain(img_url)
        if _is_watermark_domain(domain):
            continue
        thumb_url = str(obj.get("turl", "")).strip()
        title = _strip_html(str(obj.get("t", "")))
        page_url = str(obj.get("purl", "")).strip()
        score = _compute_image_relevance_score(
            title, img_url, page_url, domain, query_tokens, base_score=78 - len(out) * 2
        )
        out.append(
            {
                "url": img_url,
                "fallback_url": thumb_url if thumb_url.startswith("http") else "",
                "title": title,
                "domain": domain,
                "score": score,
            }
        )
    return out


async def _fetch_wiki_page_images(
    session: aiohttp.ClientSession, lang: str, query: str
) -> list[dict[str, Any]]:
    url = (
        f"https://{lang}.wikipedia.org/w/api.php?action=query&generator=search"
        f"&gsrsearch={quote_plus(query)}&gsrlimit=3&prop=pageimages&piprop=thumbnail&pithumbsize=1024&format=json"
    )
    try:
        async with session.get(url, headers={"User-Agent": "ShaftoliAgentBot/1.0"}) as resp:
            if resp.status != 200:
                return []
            data = await resp.json()
    except Exception:
        return []
    pages = (data.get("query") or {}).get("pages") or {}
    query_tokens = _extract_query_tokens(query)
    out: list[dict[str, Any]] = []
    for page in pages.values():
        thumb = str((page.get("thumbnail") or {}).get("source", "")).strip()
        if not thumb.startswith("http") or _is_skipped_image_url(thumb):
            continue
        title = str(page.get("title", "")).strip()
        score = _compute_image_relevance_score(
            title, thumb, "", f"{lang}.wikipedia.org", query_tokens, base_score=72 - int(page.get("index", 5)) * 4
        )
        out.append(
            {
                "url": thumb,
                "fallback_url": "",
                "title": title,
                "domain": f"{lang}.wikipedia.org",
                "score": score,
            }
        )
    return out


async def _fetch_commons_images(session: aiohttp.ClientSession, query: str) -> list[dict[str, Any]]:
    url = (
        "https://commons.wikimedia.org/w/api.php?action=query&generator=search"
        f"&gsrnamespace=6&gsrsearch={quote_plus(query)}&gsrlimit=4&prop=imageinfo&iiprop=url|mime&iiurlwidth=1024&format=json"
    )
    try:
        async with session.get(url, headers={"User-Agent": "ShaftoliAgentBot/1.0"}) as resp:
            if resp.status != 200:
                return []
            data = await resp.json()
    except Exception:
        return []
    pages = (data.get("query") or {}).get("pages") or {}
    query_tokens = _extract_query_tokens(query)
    out: list[dict[str, Any]] = []
    for page in pages.values():
        info = ((page.get("imageinfo") or [{}])[0]) or {}
        mime = str(info.get("mime", "")).lower()
        if not mime.startswith("image/") or "svg" in mime:
            continue
        img_url = str(info.get("thumburl") or info.get("url") or "").strip()
        if not img_url.startswith("http"):
            continue
        title = str(page.get("title", "")).replace("File:", "").rsplit(".", 1)[0]
        score = _compute_image_relevance_score(
            title, img_url, "", "commons.wikimedia.org", query_tokens, base_score=58
        )
        out.append(
            {
                "url": img_url,
                "fallback_url": "",
                "title": title,
                "domain": "commons.wikimedia.org",
                "score": score,
            }
        )
    return out


async def _download_single_image(session: aiohttp.ClientSession, url: str) -> bytes | None:
    try:
        async with session.get(
            url,
            headers=SEARCH_HEADERS,
            allow_redirects=True,
            timeout=aiohttp.ClientTimeout(total=2.4),
        ) as resp:
            if resp.status != 200:
                return None
            ctype = resp.headers.get("Content-Type", "").split(";")[0].strip().lower()
            if ctype and (not ctype.startswith("image/") or "svg" in ctype or "gif" in ctype):
                return None
            raw_bytes = await resp.content.read(8 * 1024 * 1024)
            return raw_bytes if len(raw_bytes) >= 4096 else None
    except Exception:
        return None


async def search_and_download_best_image(raw_prompt: str) -> tuple[bytes, dict[str, Any]] | None:
    query = extract_image_search_query(raw_prompt)
    if not query:
        return None
    timeout = aiohttp.ClientTimeout(total=6.5)
    async with aiohttp.ClientSession(timeout=timeout) as session:
        b_res, wu_res, wr_res, we_res, cm_res = await asyncio.gather(
            asyncio.wait_for(_fetch_bing_images(session, query), timeout=2.4),
            asyncio.wait_for(_fetch_wiki_page_images(session, "uz", query), timeout=1.7),
            asyncio.wait_for(_fetch_wiki_page_images(session, "ru", query), timeout=1.7),
            asyncio.wait_for(_fetch_wiki_page_images(session, "en", query), timeout=1.7),
            asyncio.wait_for(_fetch_commons_images(session, query), timeout=1.7),
            return_exceptions=True,
        )
        merged: list[dict[str, Any]] = []
        for batch in (b_res, wu_res, wr_res, we_res, cm_res):
            if isinstance(batch, list):
                merged.extend(batch)
        seen: set[str] = set()
        candidates: list[dict[str, Any]] = []
        for item in sorted(merged, key=lambda x: x["score"], reverse=True):
            u = item["url"]
            if u.startswith("http") and u not in seen:
                seen.add(u)
                candidates.append(item)
        candidates = candidates[:8]
        if not candidates:
            return None

        async def fetch_cand(cand: dict[str, Any]) -> tuple[bytes, dict[str, Any]] | None:
            raw = await _download_single_image(session, cand["url"])
            if raw is None and cand.get("fallback_url"):
                raw = await _download_single_image(session, cand["fallback_url"])
            return (raw, cand) if raw is not None else None

        for idx in range(0, min(len(candidates), 6), 3):
            batch = candidates[idx:idx + 3]
            results = await asyncio.gather(*(fetch_cand(c) for c in batch), return_exceptions=True)
            for item in results:
                if isinstance(item, tuple):
                    return item
    return None


async def generate_image_reply(
    prompt: str,
    input_image_b64: str | None = None,
    input_image_mime: str | None = None,
) -> bytes:
    if _is_gemini_native_base_url():
        base_root = re.sub(r"/openai/?$", "", AI_BASE_URL.rstrip("/"))
        url = f"{base_root}/models/gemini-nano-banana-2.1:generateContent?key={AI_API_KEY}"
        parts: list[dict[str, Any]] = []
        if input_image_b64:
            parts.append(
                {
                    "inline_data": {
                        "mime_type": input_image_mime or "image/jpeg",
                        "data": input_image_b64,
                    }
                }
            )
        parts.append({"text": prompt.strip()})
        payload = {
            "contents": [{"role": "user", "parts": parts}],
            "generationConfig": {"responseModalities": ["IMAGE"]},
        }
        timeout = aiohttp.ClientTimeout(total=62.0)
        async with aiohttp.ClientSession(timeout=timeout) as session:
            async with session.post(url, json=payload) as resp:
                if resp.status != 200:
                    err = await resp.text()
                    raise RuntimeError(f"Rasm generatsiya xatosi (HTTP {resp.status}): {err[:180]}")
                root = await resp.json()
        resp_parts = ((root.get("candidates") or [{}])[0].get("content") or {}).get("parts") or []
        for p in resp_parts:
            inline = p.get("inlineData") or p.get("inline_data") or {}
            b64_data = inline.get("data")
            if b64_data:
                return base64.b64decode(b64_data)
        raise RuntimeError("AI model rasm ma'lumotini qaytarmadi.")

    if "openai.com" in AI_BASE_URL.lower():
        res = await ai_client.images.generate(
            model="gpt-image-1",
            prompt=prompt.strip(),
            size="1024x1024",
            n=1,
        )
        item = res.data[0]
        if getattr(item, "b64_json", None):
            return base64.b64decode(item.b64_json)
        if getattr(item, "url", None):
            async with aiohttp.ClientSession(timeout=aiohttp.ClientTimeout(total=30.0)) as session:
                async with session.get(item.url) as dl:
                    return await dl.read()
    raise RuntimeError("Rasm generatsiyasi uchun Gemini API yoki OpenAI provayderidan foydalaning.")


async def stream_ai_text_to_telegram(
    delta_iter: Any,
    context: ContextTypes.DEFAULT_TYPE,
    source_message: Message,
    sources_footer: str = "",
) -> str:
    """Matn chunklarini Telegramda jonli oqim sifatida tahrirlab boradi."""
    accumulated = ""
    sent_msg: Message | None = None
    last_published = ""
    last_edit_ts = 0.0
    edit_cooldown_until = 0.0

    async for delta in delta_iter:
        if not delta:
            continue
        accumulated += delta

        clean = accumulated.strip()
        now = time.monotonic()
        if sent_msg is None:
            if len(clean) >= MIN_FIRST_STREAM_CHARS:
                preview = clean[:TELEGRAM_MSG_LIMIT]
                try:
                    sent_msg = await send_reply(context, source_message, preview)
                    last_published = preview
                    last_edit_ts = time.monotonic()
                except TelegramError:
                    pass
        elif (
            now >= edit_cooldown_until
            and now - last_edit_ts >= STREAM_EDIT_INTERVAL_SEC
            and len(clean) <= TELEGRAM_MSG_LIMIT
            and len(clean) - len(last_published) >= MIN_STREAM_EDIT_DELTA_CHARS
        ):
            try:
                await edit_reply(context, source_message, sent_msg, clean)
                last_published = clean
                last_edit_ts = time.monotonic()
            except RetryAfter as retry_exc:
                edit_cooldown_until = time.monotonic() + min(float(retry_exc.retry_after), 8.0)
            except TelegramError:
                pass

    final_text = (
        accumulated.replace("**", "").strip()
        or "Kechirasiz, javob shakllantira olmadim. Savolni boshqacha yozib ko'ring."
    )
    if sources_footer and "http" not in final_text:
        final_text += sources_footer

    if sent_msg is None:
        for part in split_message(final_text):
            await send_reply(context, source_message, part)
    elif len(final_text) <= TELEGRAM_MSG_LIMIT:
        if final_text != last_published:
            try:
                await edit_reply(context, source_message, sent_msg, final_text)
            except RetryAfter as retry_exc:
                await asyncio.sleep(min(float(retry_exc.retry_after) + 0.2, 4.0))
                try:
                    await edit_reply(context, source_message, sent_msg, final_text)
                except TelegramError:
                    await send_reply(context, source_message, final_text)
            except TelegramError:
                await send_reply(context, source_message, final_text)
    else:
        parts = split_message(final_text)
        try:
            await edit_reply(context, source_message, sent_msg, parts[0])
        except TelegramError:
            await send_reply(context, source_message, parts[0])
        for extra in parts[1:]:
            await send_reply(context, source_message, extra)

    return final_text


def _is_gemini_native_base_url() -> bool:
    return "generativelanguage.googleapis.com" in AI_BASE_URL.lower()


async def stream_gemini_native_answer(
    chat_key: str,
    user_text: str,
    media_b64: str | None,
    media_mime: str | None,
    include_sources: bool,
    context: ContextTypes.DEFAULT_TYPE,
    source_message: Message,
) -> str:
    """Gemini native endpoint orqali Google Search + rasm + ovoz/audio javobini oqimda oladi."""
    today_iso = date.today().isoformat()
    base_root = re.sub(r"/openai/?$", "", AI_BASE_URL.rstrip("/"))
    url = f"{base_root}/models/{AI_MODEL}:streamGenerateContent?alt=sse&key={AI_API_KEY}"

    source_rule = (
        "Foydalanuvchi manba/havola so'ragan — javob oxirida rasmiy veb-havolalarni ham bering."
        if include_sources
        else "Foydalanuvchi havola/manba SO'RAMAGAN — javobingizda veb-sayt linklari (http...), 'Manbalar:' yoki ortiqcha havolalarni UMUMAN yozmang."
    )
    sys_instruction = (
        f"{SYSTEM_PROMPT}\n"
        f"Bugungi sana: {today_iso}.\n"
        "QAT'IY QOIDALAR:\n"
        "1) OTM, yo'nalishlar, kvotalar va kirish ballari bo'yicha rasmiy saytlar (.gov.uz, .edu.uz, uzbmb.uz, mandat.uzbmb.uz, universitet .uz saytlari) HAMDA ishonchli O'zbekiston ta'lim bazalari (oliygoh.uz, infoedu.uz, abituriyent.info, abt.uz) ma'lumotlaridan foydalaning; YouTube/Instagram/eBay kabi spam saytlarni e'tiborsiz qoldiring.\n"
        "2) Xotiradan raqam to'qimang, ammo qidiruvda yoki berilgan OTM jadvalida topilgan barcha yo'nalishlar, o'rinlar soni hamda grant/kontrakt ballarini o'quv yili bilan to'liq ko'rsating — 'ma'lumotga ega emasman' deb rad etmang.\n"
        "3) Telegram uchun toza oddiy matn ishlating (`•` ro'yxatlar), ** yoki ## belgilarini UMUMAN ishlatmang.\n"
        f"4) {source_rule}"
    )

    edu_results: list[dict[str, Any]] = []
    if not media_b64 and ENABLE_WEB_SEARCH and (_is_uz_edu_query(user_text) or _is_currency_query(user_text)):
        try:
            edu_results = await fetch_live_web_results(
                user_text, max_results=3, allow_social_links=include_sources
            )
        except Exception:
            edu_results = []

    enriched_user_text = user_text
    if edu_results:
        ctx_lines = [f"=== JONLI OTM VA KIRISH BALLARI MA'LUMOTLARI (Sana: {today_iso}) ==="]
        for idx, item in enumerate(edu_results, start=1):
            ctx_lines.append(f"{idx}. {item['title']} [{item.get('domain', '')}]")
            if item.get("snippet"):
                ctx_lines.append(f"   Qisqacha: {item['snippet']}")
            if item.get("page_excerpt"):
                ctx_lines.append(f"   Sahifa matni: {item['page_excerpt']}")
            if include_sources:
                ctx_lines.append(f"   Manba URL: {item['url']}")
        ctx_lines.append("=== MA'LUMOTLAR TUGADI ===")
        ctx_lines.append(
            "Yuqoridagi jadvallar va Google qidiruv ma'lumotlariga tayangan holda BARCHA ta'lim yo'nalishlari hamda grant/kontrakt kirish ballarini to'liq va tushunarli javob qilib bering.\n"
            f"Foydalanuvchi savoli: {user_text}"
        )
        enriched_user_text = "\n".join(ctx_lines)

    contents: list[dict[str, Any]] = []
    for item in history.get(chat_key)[-10:]:
        role = "model" if item["role"] == "assistant" else "user"
        contents.append({"role": role, "parts": [{"text": item["content"][:1800]}]})

    current_parts: list[dict[str, Any]] = [{"text": enriched_user_text}]
    if media_b64 and media_mime:
        current_parts.append({"inline_data": {"mime_type": media_mime, "data": media_b64}})
    contents.append({"role": "user", "parts": current_parts})

    payload = {
        "systemInstruction": {"parts": [{"text": sys_instruction}]},
        "contents": contents,
        "tools": [{"google_search": {}}],
        "generationConfig": {"temperature": TEMPERATURE, "maxOutputTokens": MAX_TOKENS},
    }

    grounding_links: list[tuple[str, str]] = []
    seen_uris: set[str] = set()

    async def gemini_deltas():
        timeout = aiohttp.ClientTimeout(total=90.0)
        async with aiohttp.ClientSession(timeout=timeout) as session:
            async with session.post(url, json=payload) as resp:
                if resp.status != 200:
                    err_text = await resp.text()
                    raise RuntimeError(f"Gemini HTTP {resp.status}: {err_text[:200]}")
                while True:
                    raw_line = await resp.content.readline()
                    if not raw_line:
                        break
                    line = raw_line.decode("utf-8", errors="ignore").strip()
                    if not line.startswith("data:"):
                        continue
                    data_str = line[5:].strip()
                    if not data_str or data_str == "[DONE]":
                        continue
                    try:
                        chunk_json = json.loads(data_str)
                    except json.JSONDecodeError:
                        continue
                    candidates = chunk_json.get("candidates") or []
                    if not candidates:
                        continue
                    cand = candidates[0]
                    parts = (cand.get("content") or {}).get("parts") or []
                    for part in parts:
                        txt = part.get("text")
                        if txt:
                            yield txt
                    if include_sources:
                        gm = cand.get("groundingMetadata") or {}
                        for gc in gm.get("groundingChunks") or []:
                            web_obj = gc.get("web") or {}
                            uri = str(web_obj.get("uri", "")).strip()
                            if uri.startswith("http") and uri not in seen_uris:
                                seen_uris.add(uri)
                                title = str(web_obj.get("title", "")).strip() or "Rasmiy manba"
                                grounding_links.append((title, uri))

    footer_items = grounding_links[:4] or [
        (item["title"], item["url"]) for item in edu_results[:4]
    ]
    return await stream_ai_text_to_telegram(
        gemini_deltas(),
        context=context,
        source_message=source_message,
        sources_footer=(
            ("\n\n🔎 Rasmiy manbalar:\n" + "\n".join(f"• {t} — {u}" for t, u in footer_items))
            if (include_sources and footer_items)
            else ""
        ),
    )


async def transcribe_audio_bytes(raw_bytes: bytes, mime_type: str) -> str:
    ext = "ogg" if "ogg" in mime_type else ("mp4" if "mp4" in mime_type else "mp3")
    model = "whisper-large-v3-turbo" if "groq.com" in AI_BASE_URL.lower() else "whisper-1"
    transcript = await ai_client.audio.transcriptions.create(
        model=model,
        file=(f"voice_message.{ext}", raw_bytes, mime_type),
    )
    text = getattr(transcript, "text", "") or ""
    return text.strip()


async def stream_ai_answer(
    chat_key: str,
    user_text: str,
    image_b64: str | None,
    context: ContextTypes.DEFAULT_TYPE,
    source_message: Message,
    audio_b64: str | None = None,
    audio_mime: str | None = None,
) -> str:
    """AI dan SSE streaming orqali javob oladi va Telegramda jonli yangilaydi."""
    include_sources = user_requested_sources(user_text)

    if _is_gemini_native_base_url():
        media_b64 = audio_b64 or image_b64
        media_mime = audio_mime if audio_b64 else ("image/jpeg" if image_b64 else None)
        return await stream_gemini_native_answer(
            chat_key=chat_key,
            user_text=user_text,
            media_b64=media_b64,
            media_mime=media_mime,
            include_sources=include_sources,
            context=context,
            source_message=source_message,
        )

    today_iso = date.today().isoformat()
    source_rule = (
        "3) Foydalanuvchi manba/havola so'ragani uchun javobda rasmiy havolalarni ham bering."
        if include_sources
        else "3) Foydalanuvchi havola/manba SO'RAMAGAN — javobingizda veb-sayt linklari (http...), 'Manbalar:' bo'limi yoki ortiqcha havolalarni UMUMAN yozmang."
    )
    system_content = (
        f"{SYSTEM_PROMPT}\n"
        f"Bugungi sana: {today_iso}.\n"
        "QAT'IY QOIDALAR:\n"
        "1) Xotiradan raqam, kirish ballari, yo'nalishlar soni, narx yoki sanalarni o'ylab topmang. Lekin qidiruv natijasida keltirilgan barcha yo'nalishlar, kvotalar va grant/kontrakt ballarini o'quv yili bilan to'liq taqdim eting.\n"
        "2) Telegram uchun oddiy toza matn ishlating (`•` ro'yxatlar), ** yoki ## belgilarini UMUMAN yozmang.\n"
        f"{source_rule}"
    )
    messages: list[dict[str, Any]] = [{"role": "system", "content": system_content}]
    messages.extend(history.get(chat_key)[-10:])

    search_results: list[dict[str, Any]] = []
    if not image_b64 and ENABLE_WEB_SEARCH and needs_web_search(user_text):
        search_results = await fetch_live_web_results(
            user_text,
            allow_social_links=include_sources,
        )

    if image_b64:
        messages.append(
            {
                "role": "user",
                "content": [
                    {"type": "text", "text": user_text},
                    {
                        "type": "image_url",
                        "image_url": {"url": f"data:image/jpeg;base64,{image_b64}"},
                    },
                ],
            }
        )
    elif search_results:
        search_lines = [f"=== RASMIY VA ISHONCHLI INTERNET QIDIRUV NATIJALARI (Sana: {today_iso}) ==="]
        for idx, item in enumerate(search_results, start=1):
            search_lines.append(f"{idx}. {item['title']} [{item.get('domain', '')}]")
            if item.get("snippet"):
                search_lines.append(f"   Qisqacha: {item['snippet']}")
            if item.get("page_excerpt"):
                search_lines.append(f"   Sahifa matni: {item['page_excerpt']}")
            if include_sources:
                search_lines.append(f"   Manba URL: {item['url']}")
        search_lines.append("=== QIDIRUV NATIJALARI TUGADI ===")
        search_lines.append(
            "Yuqoridagi sahifa matnlari va jadvallaridagi BARCHA yo'nalish nomlari, o'rinlar soni hamda grant/kontrakt kirish ballarini o'quv yili bilan to'liq taqdim eting; topilgan ma'lumotni rad etmang.\n"
            + (
                "Foydalanuvchi havola so'ragani uchun kerakli rasmiy havolani keltiring.\n"
                if include_sources
                else "Javobda linklar yoki 'Manbalar:' bo'limini UMUMAN yozmang.\n"
            )
            + f"Foydalanuvchi savoli: {user_text}"
        )
        messages.append({"role": "user", "content": "\n".join(search_lines)})
    else:
        messages.append({"role": "user", "content": user_text})

    stream = await ai_client.chat.completions.create(
        model=AI_MODEL,
        messages=messages,
        temperature=TEMPERATURE,
        max_tokens=MAX_TOKENS,
        stream=True,
    )

    async def openai_deltas():
        async for chunk in stream:
            if not chunk.choices:
                continue
            delta = chunk.choices[0].delta.content or ""
            if delta:
                yield delta

    footer = ""
    if include_sources and search_results:
        footer_lines = ["\n\n🔎 Rasmiy manbalar:"]
        for item in search_results[:4]:
            footer_lines.append(f"• {item['title']} — {item['url']}")
        footer = "\n".join(footer_lines)

    return await stream_ai_text_to_telegram(
        openai_deltas(),
        context=context,
        source_message=source_message,
        sources_footer=footer,
    )


# --------------------------------------------------------------------------
# Telegram Handlerlar
# --------------------------------------------------------------------------
async def cmd_start(update: Update, context: ContextTypes.DEFAULT_TYPE) -> None:
    msg = update.effective_message
    if not msg:
        return
    await send_reply(
        context,
        msg,
        "Salom! Men bulutli serverda 24/7 ishlaydigan ko'p funksiyali AI assistentman.\n\n"
        "• Matn, ovozli xabar, rasm va videolarni tushunaman.\n"
        "• Biror odam yoki narsa rasmini yubor desangiz — topib yuboraman.\n"
        "• Rasm generatsiya qil desangiz — AI rasm yaratib beraman.\n"
        "• /reset — suhbat tarixini tozalash\n"
        "• /help — imkoniyatlar",
    )


async def cmd_help(update: Update, context: ContextTypes.DEFAULT_TYPE) -> None:
    msg = update.effective_message
    if not msg:
        return
    await send_reply(
        context,
        msg,
        "Buyruqlar va imkoniyatlar:\n"
        "• Matn, ovozli xabar, rasm yoki video yuboring — darhol tushunib javob beraman.\n"
        "• \"Alisher Navoiy rasmini yubor\" — internetdan rasm topib yuboraman.\n"
        "• \"Tog'lar ustida quyosh chiqishi rasmini generatsiya qil\" — yangi rasm chizib beraman.\n"
        "• /reset — yangi mavzu boshlash uchun xotirani tozalaydi.",
    )


async def cmd_reset(update: Update, context: ContextTypes.DEFAULT_TYPE) -> None:
    msg = update.effective_message
    if not msg:
        return
    history.clear(chat_key_for(msg))
    await send_reply(context, msg, "Suhbat tarixi tozalandi. Yangi mavzudan boshlaymiz!")


def _extract_audio_descriptor(message: Message) -> tuple[str, str] | None:
    if message.voice:
        return message.voice.file_id, (message.voice.mime_type or "audio/ogg")
    if message.audio:
        return message.audio.file_id, (message.audio.mime_type or "audio/mpeg")
    if message.document and message.document.mime_type and message.document.mime_type.startswith("audio/"):
        return message.document.file_id, message.document.mime_type
    return None


def _extract_video_descriptor(message: Message) -> tuple[str, str, int] | None:
    if message.video:
        return (
            message.video.file_id,
            (message.video.mime_type or "video/mp4"),
            int(message.video.file_size or 0),
        )
    if message.video_note:
        return (
            message.video_note.file_id,
            "video/mp4",
            int(message.video_note.file_size or 0),
        )
    if message.animation:
        return (
            message.animation.file_id,
            (message.animation.mime_type or "video/mp4"),
            int(message.animation.file_size or 0),
        )
    if message.document and message.document.mime_type and message.document.mime_type.startswith("video/"):
        return (
            message.document.file_id,
            message.document.mime_type,
            int(message.document.file_size or 0),
        )
    return None


async def handle_text_photo_or_voice(update: Update, context: ContextTypes.DEFAULT_TYPE) -> None:
    message = update.effective_message
    if message is None:
        return

    # Botning o'z xabarlariga javob bermaymiz
    if message.from_user and context.bot.id and message.from_user.id == context.bot.id:
        return

    if not should_process_message(message, context.bot.username or ""):
        return

    has_photo = bool(message.photo) or bool(
        message.document and message.document.mime_type and message.document.mime_type.startswith("image/")
    )
    video_info = _extract_video_descriptor(message)
    audio_info = None if (has_photo or video_info is not None) else _extract_audio_descriptor(message)
    raw_text = (message.text or message.caption or "").strip()
    if not raw_text and not has_photo and video_info is None and audio_info is None:
        if message.document or message.sticker:
            await handle_unsupported(update, context)
        return

    user_prompt = raw_text or (
        "Ushbu rasmni batafsil tahlil qilib tushuntirib ber."
        if has_photo
        else (
            "Ushbu videodagi tasvirlar, voqealar, yozuvlar va ovozni tahlil qilib aniq tushuntirib ber."
            if video_info is not None
            else "Ushbu ovozli xabarni tinglab, foydalanuvchi tilda aniq va foydali javob ber."
        )
    )
    c_key = chat_key_for(message)
    lock = chat_locks[c_key]

    async with lock:
        try:
            biz_id = getattr(message, "business_connection_id", None)
            if biz_id:
                await context.bot.send_chat_action(
                    chat_id=message.chat_id,
                    action=ChatAction.TYPING,
                    business_connection_id=biz_id,
                )
            else:
                await context.bot.send_chat_action(
                    chat_id=message.chat_id,
                    action=ChatAction.TYPING,
                )

            image_b64: str | None = None
            image_mime: str | None = None
            media_b64: str | None = None
            media_mime: str | None = None
            history_note = user_prompt

            if video_info is not None:
                v_file_id, v_mime, v_size = video_info
                if v_size > 18 * 1024 * 1024:
                    await send_reply(
                        context,
                        message,
                        "Video hajmi juda katta (maksimal 18 MB). Iltimos, qisqaroq video yuboring.",
                    )
                    return
                tg_video = await context.bot.get_file(v_file_id)
                raw_video_bytes = bytes(await tg_video.download_as_bytearray())
                if len(raw_video_bytes) > 18 * 1024 * 1024:
                    await send_reply(
                        context,
                        message,
                        "Video hajmi 18 MB dan oshib ketdi. Kichikroq video yuboring.",
                    )
                    return
                if _is_gemini_native_base_url():
                    media_b64 = base64.b64encode(raw_video_bytes).decode("ascii")
                    media_mime = v_mime
                    history_note = f"[Video yuborildi] {raw_text}".strip()
                elif "openrouter.ai" in AI_BASE_URL.lower():
                    await send_reply(
                        context,
                        message,
                        "OpenRouter orqali videoni tushunish qo'llab-quvvatlanmaydi. Videolar uchun Gemini API ishlating.",
                    )
                    return
                else:
                    transcript = await transcribe_audio_bytes(raw_video_bytes, v_mime)
                    if not transcript:
                        await send_reply(
                            context,
                            message,
                            "Videodan nutq aniqlanmadi. To'liq vizual video tahlili uchun Gemini API ishlating.",
                        )
                        return
                    user_prompt = (
                        f"{raw_text}\n\n[Videodagi nutq matni]: {transcript}"
                        if raw_text
                        else transcript
                    )
                    history_note = f"[Video nutqi]: {transcript}"
            elif audio_info is not None:
                audio_file_id, detected_mime = audio_info
                tg_audio = await context.bot.get_file(audio_file_id)
                raw_audio_bytes = bytes(await tg_audio.download_as_bytearray())

                if _is_gemini_native_base_url():
                    media_b64 = base64.b64encode(raw_audio_bytes).decode("ascii")
                    media_mime = detected_mime
                    history_note = f"[Ovozli xabar yuborildi] {raw_text}".strip()
                elif "openrouter.ai" in AI_BASE_URL.lower():
                    await send_reply(
                        context,
                        message,
                        "OpenRouter orqali ovozli xabarni to'g'ridan-to'g'ri tanib bo'lmaydi. "
                        "Ovozli xabarlar uchun AI_BASE_URL sifatida Gemini yoki Groq (Whisper) ishlating.",
                    )
                    return
                else:
                    transcript = await transcribe_audio_bytes(raw_audio_bytes, detected_mime)
                    if not transcript:
                        await send_reply(
                            context,
                            message,
                            "Ovozli xabardagi nutqni aniqlab bo'lmadi. Iltimos, aniqroq gapirib qayta yuboring.",
                        )
                        return
                    user_prompt = (
                        f"{raw_text}\n\n[Ovozli xabar mazmuni]: {transcript}"
                        if raw_text
                        else transcript
                    )
                    history_note = f"[Ovoz]: {transcript}"
            elif has_photo:
                if message.photo:
                    tg_file = await context.bot.get_file(message.photo[-1].file_id)
                    image_mime = "image/jpeg"
                else:
                    tg_file = await context.bot.get_file(message.document.file_id)
                    image_mime = message.document.mime_type or "image/jpeg"
                raw_bytes = bytes(await tg_file.download_as_bytearray())
                image_b64 = base64.b64encode(raw_bytes).decode("ascii")
                history_note = f"[Rasm yuborildi] {user_prompt}"

            if audio_info is None and video_info is None and is_image_generation_request(
                user_prompt, has_attached_photo=bool(image_b64)
            ):
                gen_prompt = extract_image_generation_prompt(user_prompt)
                try:
                    await context.bot.send_chat_action(
                        chat_id=message.chat_id,
                        action=ChatAction.UPLOAD_PHOTO,
                        **({"business_connection_id": biz_id} if biz_id else {}),
                    )
                except TelegramError:
                    pass
                img_out = await asyncio.wait_for(
                    generate_image_reply(gen_prompt, image_b64, image_mime),
                    timeout=64.0,
                )
                await send_photo_reply(context, message, img_out, caption=f"🎨 {gen_prompt[:220]}")
                history.append(c_key, "user", history_note)
                history.append(c_key, "assistant", f"[Yaratilgan rasm] {gen_prompt}")
                return

            if not image_b64 and audio_info is None and video_info is None and is_image_search_request(
                user_prompt, has_attached_photo=False
            ):
                search_q = extract_image_search_query(user_prompt)
                try:
                    await context.bot.send_chat_action(
                        chat_id=message.chat_id,
                        action=ChatAction.UPLOAD_PHOTO,
                        **({"business_connection_id": biz_id} if biz_id else {}),
                    )
                except TelegramError:
                    pass
                found = await search_and_download_best_image(user_prompt)
                if found is not None:
                    img_bytes, cand = found
                    title_part = cand.get("title") or search_q
                    caption = (
                        f"🖼 {title_part[:180]}\nManba: {cand['url'][:200]}"
                        if user_requested_sources(user_prompt)
                        else f"🖼 {title_part[:220]}"
                    )
                    await send_photo_reply(context, message, img_bytes, caption=caption)
                    history.append(c_key, "user", history_note)
                    history.append(c_key, "assistant", f"[Rasm yuborildi] {title_part}")
                else:
                    not_found = f'😔 "{search_q}" bo\'yicha mos rasm topa olmadim. Aniqroq nom yozib ko\'ring.'
                    await send_reply(context, message, not_found)
                    history.append(c_key, "user", history_note)
                    history.append(c_key, "assistant", not_found)
                return

            turn_timeout = 64.0 if video_info is not None else 42.0
            answer = await asyncio.wait_for(
                stream_ai_answer(
                    chat_key=c_key,
                    user_text=user_prompt,
                    image_b64=image_b64,
                    context=context,
                    source_message=message,
                    audio_b64=media_b64,
                    audio_mime=media_mime,
                ),
                timeout=turn_timeout,
            )

            history.append(c_key, "user", history_note)
            history.append(c_key, "assistant", answer)

        except asyncio.TimeoutError:
            logger.warning("Javob tayyorlash vaqti tugadi (chat=%s)", c_key)
            try:
                await send_reply(
                    context,
                    message,
                    "Server javobi juda cho'zilib ketdi. Iltimos, savolingizni qaytadan yuboring.",
                )
            except TelegramError:
                pass
        except Exception as exc:
            logger.exception("Xabarni qayta ishlashda xato: %s", exc)
            try:
                await send_reply(
                    context,
                    message,
                    f"Kechirasiz, xatolik yuz berdi: {str(exc)[:180]}",
                )
            except TelegramError:
                pass


async def handle_unsupported(update: Update, context: ContextTypes.DEFAULT_TYPE) -> None:
    msg = update.effective_message
    if not msg:
        return
    if msg.from_user and context.bot.id and msg.from_user.id == context.bot.id:
        return
    if not should_process_message(msg, context.bot.username or ""):
        return
    await send_reply(
        context,
        msg,
        "Hozircha matn, ovozli xabar, rasm va videolarni tushunaman. Iltimos, savolingizni shu ko'rinishlarda yuboring.",
    )


async def on_error(update: object, context: ContextTypes.DEFAULT_TYPE) -> None:
    logger.error("Kutilmagan Telegram xatosi:", exc_info=context.error)


# --------------------------------------------------------------------------
# Telegram Application + HTTP Health/Webhook Server (24/7 Cloud Runner)
# --------------------------------------------------------------------------
def build_application() -> Application:
    app = (
        Application.builder()
        .token(TELEGRAM_BOT_TOKEN)
        .read_timeout(60)
        .write_timeout(60)
        .connect_timeout(30)
        .build()
    )
    app.add_handler(CommandHandler("start", cmd_start))
    app.add_handler(CommandHandler("help", cmd_help))
    app.add_handler(CommandHandler("reset", cmd_reset))
    app.add_handler(
        MessageHandler(
            (
                filters.TEXT
                | filters.PHOTO
                | filters.VOICE
                | filters.AUDIO
                | filters.VIDEO
                | filters.VIDEO_NOTE
                | filters.ANIMATION
                | filters.Document.ALL
            )
            & ~filters.COMMAND,
            handle_text_photo_or_voice,
        )
    )
    app.add_handler(
        MessageHandler(
            filters.Sticker.ALL & ~filters.COMMAND,
            handle_unsupported,
        )
    )
    app.add_error_handler(on_error)
    return app


async def run_bot_session(stop_event: asyncio.Event) -> None:
    ptb_app = build_application()
    mode = "webhook" if WEBHOOK_URL else "polling"

    async def handle_health(_request: web.Request) -> web.Response:
        uptime_sec = int(time.monotonic() - START_TIME)
        return web.json_response(
            {
                "status": "ok",
                "mode": mode,
                "model": AI_MODEL,
                "uptime_sec": uptime_sec,
            }
        )

    async def handle_webhook(request: web.Request) -> web.Response:
        if WEBHOOK_SECRET:
            header_secret = request.headers.get("X-Telegram-Bot-Api-Secret-Token", "")
            if header_secret != WEBHOOK_SECRET:
                return web.Response(status=403, text="Forbidden")
        try:
            data = await request.json()
            update = Update.de_json(data, ptb_app.bot)
            if update is not None:
                await ptb_app.update_queue.put(update)
            return web.Response(text="ok")
        except Exception as exc:
            logger.exception("Webhook payload xatosi: %s", exc)
            return web.Response(status=400, text="Bad Request")

    web_app = web.Application()
    web_app.router.add_get("/", handle_health)
    web_app.router.add_get("/health", handle_health)
    if WEBHOOK_URL:
        web_app.router.add_post(WEBHOOK_PATH, handle_webhook)

    runner = web.AppRunner(web_app)
    await runner.setup()
    site = web.TCPSite(runner, HOST, PORT)
    await site.start()
    logger.info("HTTP server ishga tushdi: http://%s:%s/health (rejim=%s)", HOST, PORT, mode)

    await ptb_app.initialize()
    await ptb_app.start()

    try:
        if WEBHOOK_URL:
            full_webhook = f"{WEBHOOK_URL}{WEBHOOK_PATH}"
            await ptb_app.bot.set_webhook(
                url=full_webhook,
                allowed_updates=Update.ALL_TYPES,
                secret_token=WEBHOOK_SECRET or None,
                drop_pending_updates=False,
            )
            logger.info("Telegram Webhook ulandi: %s", full_webhook)
        else:
            await ptb_app.bot.delete_webhook(drop_pending_updates=False)
            assert ptb_app.updater is not None
            await ptb_app.updater.start_polling(
                allowed_updates=Update.ALL_TYPES,
                drop_pending_updates=False,
                poll_interval=0.5,
                timeout=30,
            )
            logger.info("24/7 Long-Polling faol | model=%s", AI_MODEL)

        await stop_event.wait()
    finally:
        logger.info("Bot sessiyasi to'xtatilmoqda...")
        if ptb_app.updater and ptb_app.updater.running:
            await ptb_app.updater.stop()
        await ptb_app.stop()
        await ptb_app.shutdown()
        await runner.cleanup()


async def run_forever() -> None:
    stop_event = asyncio.Event()
    loop = asyncio.get_running_loop()

    for sig in (signal.SIGINT, signal.SIGTERM):
        try:
            loop.add_signal_handler(sig, stop_event.set)
        except NotImplementedError:
            pass

    backoff = 3
    while not stop_event.is_set():
        try:
            await run_bot_session(stop_event)
            backoff = 3
        except asyncio.CancelledError:
            break
        except Exception as exc:
            logger.exception("24/7 bot sessiyasi uzildi (%s). %s soniyada qayta ulanadi...", exc, backoff)
            try:
                await asyncio.wait_for(stop_event.wait(), timeout=backoff)
            except asyncio.TimeoutError:
                pass
            backoff = min(backoff * 2, 30)


def main() -> None:
    if not TELEGRAM_BOT_TOKEN:
        sys.exit("XATO: TELEGRAM_BOT_TOKEN topilmadi. Environment yoki .env faylga kiriting.")
    if not AI_API_KEY:
        sys.exit("XATO: AI_API_KEY topilmadi. Environment yoki .env faylga kiriting.")

    logger.info("24/7 Cloud Bot ishga tushmoqda | model=%s | base_url=%s", AI_MODEL, AI_BASE_URL)
    asyncio.run(run_forever())


if __name__ == "__main__":
    main()
