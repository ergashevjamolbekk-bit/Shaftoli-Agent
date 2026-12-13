package com.example.data.ai

import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.net.URLDecoder
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit

data class WebSearchItem(
    val title: String,
    val snippet: String,
    val url: String,
    val source: String,
)

data class WebSearchReport(
    val query: String,
    val items: List<WebSearchItem>,
) {
    val isNotEmpty: Boolean get() = items.isNotEmpty()
}

/**
 * Lightweight zero-key live web search grounding helper (DuckDuckGo HTML + Wikipedia API)
 * used to ground OpenAI / Groq / OpenRouter / non-search fallback answers with real web facts
 * and prevent hallucinations on current, local, or numerical questions.
 */
class WebSearchGroundingClient(
    private val httpClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(4, TimeUnit.SECONDS)
        .readTimeout(5, TimeUnit.SECONDS)
        .followRedirects(true)
        .build(),
) {
    companion object {
        private const val TAG = "WebSearchGrounding"
        private const val SEARCH_TIMEOUT_MS = 4_800L
        private const val USER_AGENT =
            "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Mobile Safari/537.36"

        private val GREETING_ONLY_REGEX = Regex(
            "^(salom|assalomu\\s+alaykum|va\\s+alaykum\\s+assalom|qalaysiz|qandaysiz|yaxshimisiz|rahmat|raxmat|ok|xo'p|xop|tushundim|ha|yo'q|yoq|hello|hi|hey|thanks|thank you|привет|здравствуйте|спасибо|ок)[!?.\\s]*$",
            RegexOption.IGNORE_CASE,
        )

        private val FACTUAL_CUE_WORDS = listOf(
            "nechta", "qancha", "qanday", "qaysi", "qachon", "qayerda", "kim", "nima",
            "ball", "ballar", "kirish", "kvota", "yo'nalish", "yonalish", "universitet",
            "institut", "narx", "kurs", "dollar", "valyuta", "ob-havo", "harorat",
            "yangilik", "qonun", "modda", "qaror", "statistika", "manzil", "telefon",
            "sayt", "jadval", "reys", "poezd", "samolyot", "chempion", "natija",
            "сколько", "какой", "какие", "когда", "где", "почему", "университет",
            "проходной", "балл", "курс", "цена", "what", "how many", "which", "when",
            "score", "admission", "university", "price", "news",
        )
    }

    fun needsWebSearch(rawPrompt: String): Boolean {
        val text = rawPrompt.trim()
        if (text.length < 6) return false
        if (GREETING_ONLY_REGEX.matches(text)) return false
        if ('?' in text) return true
        val lower = text.lowercase(Locale.ROOT)
        if (FACTUAL_CUE_WORDS.any { it in lower }) return true
        val wordCount = lower.split(Regex("\\s+")).count { it.isNotBlank() }
        return wordCount >= 4
    }

    suspend fun searchWeb(query: String, maxResults: Int = 5): WebSearchReport {
        val cleanQuery = query.trim().take(240)
        if (cleanQuery.isBlank()) return WebSearchReport(cleanQuery, emptyList())

        val items = withTimeoutOrNull(SEARCH_TIMEOUT_MS) {
            withContext(Dispatchers.IO) {
                coroutineScope {
                    val ddgDeferred = async { runCatching { fetchDuckDuckGoHtml(cleanQuery, maxResults) }.getOrDefault(emptyList()) }
                    val uzWikiDeferred = async { runCatching { fetchWikipediaSearch("uz", cleanQuery, 2) }.getOrDefault(emptyList()) }
                    val enWikiDeferred = async { runCatching { fetchWikipediaSearch("en", cleanQuery, 2) }.getOrDefault(emptyList()) }

                    val combined = ArrayList<WebSearchItem>(maxResults + 2)
                    val seenUrls = HashSet<String>()

                    fun addUnique(list: List<WebSearchItem>) {
                        for (item in list) {
                            val normalizedUrl = item.url.trimEnd('/')
                            if (normalizedUrl.isNotBlank() && seenUrls.add(normalizedUrl)) {
                                combined.add(item)
                            }
                            if (combined.size >= maxResults) break
                        }
                    }

                    addUnique(ddgDeferred.await())
                    if (combined.size < maxResults) addUnique(uzWikiDeferred.await())
                    if (combined.size < maxResults) addUnique(enWikiDeferred.await())
                    combined.take(maxResults)
                }
            }
        }.orEmpty()

        Log.d(TAG, "Web search for '${cleanQuery.take(50)}' returned ${items.size} items")
        return WebSearchReport(cleanQuery, items)
    }

    fun formatPromptContext(report: WebSearchReport): String {
        if (!report.isNotEmpty) return ""
        val today = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())
        return buildString {
            appendLine("=== JONLI INTERNET QIDIRUV NATIJALARI (Bugungi sana: $today) ===")
            report.items.forEachIndexed { idx, item ->
                appendLine("${idx + 1}. ${item.title}")
                if (item.snippet.isNotBlank()) {
                    appendLine("   Mazmuni: ${item.snippet}")
                }
                appendLine("   Manba URL: ${item.url}")
            }
            appendLine("=== QIDIRUV NATIJALARI TUGADI ===")
            appendLine(
                "QAT'IY QOIDA: Yuqoridagi qidiruv natijalariga asoslanib javob bering. " +
                    "Agar aniq raqamlar (masalan, joriy yil kirish ballari, kvotalar yoki barcha yo'nalishlar ro'yxati) " +
                    "natijalarda to'liq berilmagan bo'lsa, raqamni TAXMIN QILMANG va O'YLAB TOPMANG — " +
                    "faqat tasdiqlangan ma'lumotni yozing va qayerdan tekshirish mumkinligini ayting."
            )
        }.trim()
    }

    fun formatSourcesFooter(report: WebSearchReport, limit: Int = 4): String {
        if (!report.isNotEmpty) return ""
        return buildString {
            append("\n\n🔎 Manbalar:")
            report.items.take(limit).forEach { item ->
                append("\n• ${item.title} — ${item.url}")
            }
        }
    }

    private fun fetchDuckDuckGoHtml(query: String, limit: Int): List<WebSearchItem> {
        val encoded = URLEncoder.encode(query, "UTF-8")
        val req = Request.Builder()
            .url("https://html.duckduckgo.com/html/?q=$encoded")
            .header("User-Agent", USER_AGENT)
            .header("Accept-Language", "uz-UZ,uz;q=0.9,ru;q=0.8,en;q=0.7")
            .get()
            .build()

        val html = httpClient.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) return emptyList()
            resp.body?.string().orEmpty()
        }
        if (html.isBlank()) return emptyList()

        return parseDuckDuckGoHtml(html, limit)
    }

    internal fun parseDuckDuckGoHtml(html: String, limit: Int = 5): List<WebSearchItem> {
        val results = mutableListOf<WebSearchItem>()
        val anchorRegex = Regex(
            """<a[^>]*class="[^"]*result__a[^"]*"[^>]*href="([^"]+)"[^>]*>(.*?)</a>""",
            setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL),
        )
        val snippetRegex = Regex(
            """class="[^"]*result__snippet[^"]*"[^>]*>(.*?)</(?:a|div|span)>""",
            setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL),
        )

        val anchors = anchorRegex.findAll(html).toList()
        val snippets = snippetRegex.findAll(html).toList()

        for ((idx, match) in anchors.withIndex()) {
            if (results.size >= limit) break
            val rawHref = match.groupValues[1]
            val url = extractRealDuckDuckGoUrl(rawHref) ?: continue
            val title = cleanHtmlText(match.groupValues[2])
            if (title.isBlank()) continue
            val snippet = snippets.getOrNull(idx)?.groupValues?.getOrNull(1)
                ?.let { cleanHtmlText(it) }
                .orEmpty()
            results.add(
                WebSearchItem(
                    title = title,
                    snippet = snippet,
                    url = url,
                    source = "Web",
                )
            )
        }
        return results
    }

    private fun extractRealDuckDuckGoUrl(rawHref: String): String? {
        val decodedHref = cleanHtmlText(rawHref)
        val uddgMatch = Regex("""[?&]uddg=([^&]+)""").find(decodedHref)
        val resolved = if (uddgMatch != null) {
            runCatching { URLDecoder.decode(uddgMatch.groupValues[1], "UTF-8") }.getOrDefault(decodedHref)
        } else if (decodedHref.startsWith("//")) {
            "https:$decodedHref"
        } else {
            decodedHref
        }
        return resolved.takeIf { it.startsWith("http://") || it.startsWith("https://") }
    }

    private fun fetchWikipediaSearch(lang: String, query: String, limit: Int): List<WebSearchItem> {
        val encoded = URLEncoder.encode(query, "UTF-8")
        val req = Request.Builder()
            .url("https://$lang.wikipedia.org/w/api.php?action=query&list=search&srsearch=$encoded&srlimit=$limit&utf8=1&format=json")
            .header("User-Agent", "ShaftoliAgent/1.0 (Android)")
            .get()
            .build()

        val body = httpClient.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) return emptyList()
            resp.body?.string().orEmpty()
        }
        if (body.isBlank()) return emptyList()

        val arr = runCatching {
            JSONObject(body).optJSONObject("query")?.optJSONArray("search")
        }.getOrNull() ?: return emptyList()

        val out = mutableListOf<WebSearchItem>()
        for (i in 0 until arr.length()) {
            val item = arr.optJSONObject(i) ?: continue
            val title = item.optString("title").trim()
            if (title.isBlank()) continue
            val snippet = cleanHtmlText(item.optString("snippet"))
            val slug = URLEncoder.encode(title.replace(' ', '_'), "UTF-8")
            out.add(
                WebSearchItem(
                    title = "$title (Wikipedia)",
                    snippet = snippet,
                    url = "https://$lang.wikipedia.org/wiki/$slug",
                    source = "Wikipedia-$lang",
                )
            )
        }
        return out
    }

    private fun cleanHtmlText(raw: String): String {
        return raw
            .replace(Regex("<[^>]+>"), " ")
            .replace("&amp;", "&")
            .replace("&quot;", "\"")
            .replace("&#39;", "'")
            .replace("&apos;", "'")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&nbsp;", " ")
            .replace(Regex("\\s+"), " ")
            .trim()
    }
}
