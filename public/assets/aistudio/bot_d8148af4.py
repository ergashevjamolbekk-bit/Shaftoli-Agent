#!/usr/bin/env python3
"""
Telegram AI bot — sun'iy intellekt yordamida avtomatik javob beruvchi bot.

Xususiyatlari:
  * Kelgan matnli xabarlarni tushunib, mazmunli javob qaytaradi.
  * Har bir foydalanuvchi (chat) uchun suhbat tarixini eslab qoladi.
  * Tarix diskda saqlanadi — bot qayta ishga tushsa ham yo'qolmaydi.
  * /reset buyrug'i bilan suhbatni tozalash mumkin.
  * Uzun javoblar Telegram limitiga mos bo'lib bo'linadi.
  * Bitta foydalanuvchidan kelgan bir vaqtning o'zida bir nechta xabar
    aralashib ketmasligi uchun har bir chat uchun navbat (lock) ishlatiladi.

Ishga tushirish:  python bot.py
"""

from __future__ import annotations

import asyncio
import json
import logging
import os
import sys
from collections import defaultdict, deque
from pathlib import Path

from dotenv import load_dotenv
from openai import AsyncOpenAI
from telegram import Update
from telegram.constants import ChatAction
from telegram.ext import (
    Application,
    CommandHandler,
    ContextTypes,
    MessageHandler,
    filters,
)

# --------------------------------------------------------------------------
# Sozlamalar (.env faylidan o'qiladi)
# --------------------------------------------------------------------------
load_dotenv()

TELEGRAM_BOT_TOKEN = os.getenv("TELEGRAM_BOT_TOKEN", "").strip()
AI_API_KEY = os.getenv("AI_API_KEY", "").strip()
AI_BASE_URL = os.getenv("AI_BASE_URL", "https://api.openai.com/v1").strip()
AI_MODEL = os.getenv("AI_MODEL", "gpt-4o-mini").strip()

SYSTEM_PROMPT = os.getenv(
    "SYSTEM_PROMPT",
    (
        "Siz foydalanuvchilarga yordam beradigan aqlli va xushmuomala suhbatdosh "
        "assistentsiz. Foydalanuvchi qaysi tilda yozsa, o'sha tilda javob bering. "
        "Javoblaringiz aniq, foydali va qisqa bo'lsin. Bilmasangiz, to'g'ridan-to'g'ri "
        "ayting — hech qachon ma'lumotni o'ylab topmang."
    ),
).strip()

MAX_HISTORY_MESSAGES = int(os.getenv("MAX_HISTORY_MESSAGES", "20"))
MAX_TOKENS = int(os.getenv("MAX_TOKENS", "800"))
TEMPERATURE = float(os.getenv("TEMPERATURE", "0.7"))
HISTORY_FILE = Path(os.getenv("HISTORY_FILE", "data/history.json"))

TELEGRAM_MSG_LIMIT = 4000  # Telegram chegarasi 4096, xavfsizlik uchun 4000

logging.basicConfig(
    format="%(asctime)s | %(levelname)-8s | %(name)s | %(message)s",
    level=logging.INFO,
)
logging.getLogger("httpx").setLevel(logging.WARNING)
logger = logging.getLogger("telegram-ai-bot")

# --------------------------------------------------------------------------
# Suhbat tarixini saqlash
# --------------------------------------------------------------------------
class HistoryStore:
    """Har bir chat uchun xabarlar tarixini xotirada + diskda saqlaydi."""

    def __init__(self, path: Path, max_messages: int) -> None:
        self.path = path
        self.max_messages = max_messages
        self._data: dict[str, deque] = {}
        self._load()

    def _load(self) -> None:
        if not self.path.exists():
            return
        try:
            raw = json.loads(self.path.read_text(encoding="utf-8"))
            for chat_id, messages in raw.items():
                self._data[str(chat_id)] = deque(messages)
            logger.info("Tarix yuklandi: %s chat", len(self._data))
        except Exception as exc:  # buzilgan fayl botni to'xtatmasligi kerak
            logger.warning("Tarix faylini o'qib bo'lmadi (%s), bo'sh boshlanadi", exc)

    def _save(self) -> None:
        try:
            self.path.parent.mkdir(parents=True, exist_ok=True)
            tmp = self.path.with_suffix(".tmp")
            payload = {k: list(v) for k, v in self._data.items()}
            tmp.write_text(
                json.dumps(payload, ensure_ascii=False, indent=2), encoding="utf-8"
            )
            tmp.replace(self.path)  # atomar yozish
        except Exception as exc:
            logger.warning("Tarixni saqlab bo'lmadi: %s", exc)

    def get(self, chat_id: int) -> list[dict]:
        return list(self._data.get(str(chat_id), []))

    def append(self, chat_id: int, role: str, content: str) -> None:
        key = str(chat_id)
        dq = self._data.setdefault(key, deque())
        dq.append({"role": role, "content": content})
        # Eng qadimgi xabarlarni tashlab, limitga moslashtiramiz.
        # Tarix doim foydalanuvchi xabaridan boshlanishi kerak.
        while len(dq) > self.max_messages or (dq and dq[0]["role"] != "user"):
            dq.popleft()
        self._save()

    def clear(self, chat_id: int) -> None:
        self._data.pop(str(chat_id), None)
        self._save()


history = HistoryStore(HISTORY_FILE, MAX_HISTORY_MESSAGES)

# Har bir chat uchun navbat — bir vaqtda ikkita so'rov ketmasligi uchun
chat_locks: dict[str, asyncio.Lock] = defaultdict(asyncio.Lock)

ai_client = AsyncOpenAI(api_key=AI_API_KEY, base_url=AI_BASE_URL)


# --------------------------------------------------------------------------
# Yordamchi funksiyalar
# --------------------------------------------------------------------------
def split_message(text: str, limit: int = TELEGRAM_MSG_LIMIT) -> list[str]:
    """Uzun matnni Telegram limitiga mos bo'laklarga bo'ladi."""
    if len(text) <= limit:
        return [text]

    parts: list[str] = []
    remaining = text
    while len(remaining) > limit:
        cut = remaining.rfind("\n", 0, limit)
        if cut < limit // 2:  # juda erta bo'lsa, bo'sh joy bo'yicha kesamiz
            cut = remaining.rfind(" ", 0, limit)
        if cut < limit // 2:
            cut = limit
        parts.append(remaining[:cut].rstrip())
        remaining = remaining[cut:].lstrip()
    if remaining:
        parts.append(remaining)
    return parts


async def ask_ai(chat_id: int, user_text: str) -> str:
    """Suhbat tarixini hisobga olib, AI dan javob oladi."""
    messages = [{"role": "system", "content": SYSTEM_PROMPT}]
    messages.extend(history.get(chat_id))
    messages.append({"role": "user", "content": user_text})

    response = await ai_client.chat.completions.create(
        model=AI_MODEL,
        messages=messages,
        temperature=TEMPERATURE,
        max_tokens=MAX_TOKENS,
    )
    answer = (response.choices[0].message.content or "").strip()
    return answer or "Kechirasiz, javob shakllantira olmadim. Savolni boshqacha yozib ko'ring."


# --------------------------------------------------------------------------
# Handlerlar
# --------------------------------------------------------------------------
async def cmd_start(update: Update, context: ContextTypes.DEFAULT_TYPE) -> None:
    await update.message.reply_text(
        "Salom! 👋 Men sun'iy intellekt bilan ishlaydigan botman.\n\n"
        "Menga istalgan savolingizni yozing — tushunib, mazmunli javob beraman. "
        "Suhbat davomida oldingi xabarlaringizni eslab qolaman, shuning uchun "
        "savollarni ketma-ket, oddiy suhbat kabi yozishingiz mumkin.\n\n"
        "Buyruqlar:\n"
        "/reset — suhbat tarixini tozalash\n"
        "/help — yordam"
    )


async def cmd_help(update: Update, context: ContextTypes.DEFAULT_TYPE) -> None:
    await update.message.reply_text(
        "Qanday ishlayman:\n"
        "• Menga oddiy matn yozing — javob beraman.\n"
        "• Oldingi xabarlarni eslab qolaman, shuning uchun \"u haqida batafsil ayt\" "
        "kabi davomiy savollar ham ishlaydi.\n"
        "• /reset — yangi mavzuni boshidan boshlash uchun tarixni tozalaydi.\n\n"
        "Eslatma: men sun'iy intellektman, muhim ma'lumotlarni mustaqil tekshirib ko'ring."
    )


async def cmd_reset(update: Update, context: ContextTypes.DEFAULT_TYPE) -> None:
    history.clear(update.effective_chat.id)
    await update.message.reply_text("✅ Suhbat tarixi tozalandi. Yangi mavzudan boshlaymiz!")


async def handle_message(update: Update, context: ContextTypes.DEFAULT_TYPE) -> None:
    message = update.effective_message
    if message is None or not message.text:
        return

    chat_id = update.effective_chat.id
    user_text = message.text.strip()
    if not user_text:
        return

    lock = chat_locks[str(chat_id)]
    if lock.locked():
        await message.reply_text("⏳ Oldingi javobni tayyorlayapman, bir oz kuting...")
        return

    async with lock:
        try:
            await context.bot.send_chat_action(chat_id=chat_id, action=ChatAction.TYPING)
            answer = await ask_ai(chat_id, user_text)

            # Javob muvaffaqiyatli bo'lgandan keyingina tarixga yozamiz
            history.append(chat_id, "user", user_text)
            history.append(chat_id, "assistant", answer)

            for part in split_message(answer):
                await message.reply_text(part)

        except Exception as exc:
            logger.exception("Xabarni qayta ishlashda xato: %s", exc)
            await message.reply_text(
                "😔 Kechirasiz, hozir javob bera olmadim. Birozdan so'ng qayta urinib ko'ring."
            )


async def handle_unsupported(update: Update, context: ContextTypes.DEFAULT_TYPE) -> None:
    await update.effective_message.reply_text(
        "Hozircha faqat matnli xabarlarni tushunaman. Iltimos, savolingizni yozib yuboring."
    )


async def on_error(update: object, context: ContextTypes.DEFAULT_TYPE) -> None:
    logger.error("Kutilmagan xato:", exc_info=context.error)


# --------------------------------------------------------------------------
# Ishga tushirish
# --------------------------------------------------------------------------
def main() -> None:
    if not TELEGRAM_BOT_TOKEN:
        sys.exit("❌ TELEGRAM_BOT_TOKEN topilmadi. .env faylini to'ldiring.")
    if not AI_API_KEY:
        sys.exit("❌ AI_API_KEY topilmadi. .env faylini to'ldiring.")

    logger.info("Bot ishga tushmoqda | model=%s | base_url=%s", AI_MODEL, AI_BASE_URL)

    app = (
        Application.builder()
        .token(TELEGRAM_BOT_TOKEN)
        .read_timeout(60)
        .write_timeout(60)
        .build()
    )

    app.add_handler(CommandHandler("start", cmd_start))
    app.add_handler(CommandHandler("help", cmd_help))
    app.add_handler(CommandHandler("reset", cmd_reset))
    app.add_handler(MessageHandler(filters.TEXT & ~filters.COMMAND, handle_message))
    app.add_handler(
        MessageHandler(
            (filters.PHOTO | filters.VOICE | filters.Document.ALL | filters.VIDEO)
            & ~filters.COMMAND,
            handle_unsupported,
        )
    )
    app.add_error_handler(on_error)

    logger.info("✅ Bot tayyor. Telegramda botga xabar yozib ko'ring.")
    app.run_polling(allowed_updates=Update.ALL_TYPES, drop_pending_updates=True)


if __name__ == "__main__":
    main()
