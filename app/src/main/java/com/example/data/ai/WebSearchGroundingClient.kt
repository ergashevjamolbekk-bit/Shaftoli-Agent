package com.example.data.ai

import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.net.URI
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
    val pageExcerpt: String = "",
    val authorityScore: Int = 0,
)

data class WebSearchReport(
    val query: String,
    val items: List<WebSearchItem>,
    val userAskedForSources: Boolean = false,
) {
    val isNotEmpty: Boolean get() = items.isNotEmpty()
}

/**
 * Official-first live web search grounding helper:
 * 1) Filters out casual/self-referential prompts so ordinary chat doesn't trigger noisy searches.
 * 2) Prioritizes official sources (.gov.uz, .edu.uz, lex.uz, uzbmb.uz, .uz university/news sites, Wikipedia)
 *    and discards social/shopping spam (YouTube, Instagram, TikTok, eBay, etc.).
 * 3) Reads actual clean text excerpts from top official pages for comprehensive, accurate answers.
 * 4) Surfaces source links ONLY when the user explicitly requests sources/links.
 */
class WebSearchGroundingClient(
    private val httpClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(2500, TimeUnit.MILLISECONDS)
        .readTimeout(2800, TimeUnit.MILLISECONDS)
        .callTimeout(3200, TimeUnit.MILLISECONDS)
        .followRedirects(true)
        .build(),
) {
    companion object {
        private const val TAG = "WebSearchGrounding"
        private const val SEARCH_TIMEOUT_MS = 3_200L
        private const val PAGE_FETCH_TIMEOUT_MS = 1_600L
        private const val MAX_PAGE_BYTES = 96_000
        private const val MAX_EXCERPT_CHARS = 1_800
        private const val USER_AGENT =
            "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Mobile Safari/537.36"

        private val GREETING_ONLY_REGEX = Regex(
            "^(salom|assalomu\\s+alaykum|va\\s+alaykum\\s+assalom|qalaysiz|qandaysiz|yaxshimisiz|rahmat|raxmat|ok|xo'p|xop|tushundim|ha|yo'q|yoq|hello|hi|hey|thanks|thank you|привет|здравствуйте|спасибо|ок)[!?.\\s]*$",
            RegexOption.IGNORE_CASE,
        )

        private val BOT_SELF_QUERY_REGEX = Regex(
            "(sen\\s+kim|siz\\s+kim|kim\\s+yarat|qanday\\s+yaratil|qanaqa\\s+yaratil|nima\\s+qila\\s+olasan|o'zing\\s+haqing|ozing\\s+haqing|isming\\s+nima|who\\s+are\\s+you|who\\s+made\\s+you|кто\\s+ты)",
            RegexOption.IGNORE_CASE,
        )

        private val SOURCE_REQUEST_CUES = listOf(
            "manba", "manbalar", "manbasi", "manbasini", "havola", "link", "ssilka", "url",
            "sayt", "sayti", "saytini", "rasmiy sayt", "qayerdan olding", "qayerdan",
            "источник", "ссылк", "сайт", "source", "sources", "reference", "website",
        )

        private val FACTUAL_CUE_WORDS = listOf(
            "nechta", "qancha", "qaysi", "qachon", "qayerda", "kim",
            "ball", "ballar", "kirish", "kvota", "yo'nalish", "yonalish", "fakultet",
            "universitet", "institut", "oliygoh", "ta'lim", "talim", "kontrakt",
            "narx", "kurs", "dollar", "valyuta", "ob-havo", "harorat",
            "yangilik", "qonun", "modda", "qaror", "farmon", "kodeks",
            "statistika", "manzil", "telefon", "jadval", "reys", "poezd", "samolyot",
            "chempion", "natija", "prezident", "vazirlik", "hokimiyat",
            "сколько", "какой", "какие", "когда", "где", "университет",
            "проходной", "балл", "курс", "цена", "закон",
            "how many", "which", "score", "admission", "university", "price", "news",
        )

        private val JUNK_DOMAINS = setOf(
            "youtube.com", "m.youtube.com", "youtu.be",
            "instagram.com", "www.instagram.com",
            "tiktok.com", "www.tiktok.com",
            "facebook.com", "m.facebook.com", "fb.com",
            "ebay.com", "www.ebay.com",
            "aliexpress.com", "www.aliexpress.com",
            "amazon.com", "www.amazon.com",
            "pinterest.com", "ok.ru", "vk.com", "rutube.ru",
        )

        private val HIGH_AUTHORITY_DOMAINS = listOf(
            "gov.uz", "lex.uz", "uzbmb.uz", "dtm.uz", "bilim.uz", "edu.uz",
            "my.gov.uz", "stat.uz", "cbu.uz", "prezident.uz", "soliq.uz", "norma.uz",
            "univ-silkroad.uz", "tuit.uz", "nuu.uz", "tsul.uz", "tdiu.uz", "samdu.uz",
            "kun.uz", "gazeta.uz", "uza.uz", "daryo.uz", "spot.uz", "xabar.uz",
        )
    }

    fun userRequestedSources(rawPrompt: String): Boolean {
        val lower = rawPrompt.lowercase(Locale.ROOT)
        return SOURCE_REQUEST_CUES.any { cue ->
            if (cue == "url" || cue == "link" || cue == "sayt") {
                Regex("\\b${Regex.escape(cue)}\\b").containsMatchIn(lower)
            } else {
                cue in lower
            }
        }
    }

    fun needsWebSearch(rawPrompt: String): Boolean {
        val text = rawPrompt.trim()
        if (text.length < 8) return false
        if (GREETING_ONLY_REGEX.matches(text)) return false
        if (BOT_SELF_QUERY_REGEX.containsMatchIn(text)) return false
        val lower = text.lowercase(Locale.ROOT)
        if (FACTUAL_CUE_WORDS.any { it in lower }) return true
        // Simple conversational questions without factual keywords shouldn't trigger noisy web searches
        if ('?' in text) {
            val words = lower.split(Regex("\\s+")).filter { it.isNotBlank() }
            return words.size >= 4
        }
        return false
    }

    suspend fun searchWeb(query: String, maxResults: Int = 5): WebSearchReport {
        val normalizedQuery = normalizeUzbekQuery(query).take(220)
        val askedForSources = userRequestedSources(query)
        if (normalizedQuery.isBlank()) {
            return WebSearchReport(normalizedQuery, emptyList(), askedForSources)
        }

        val items = withTimeoutOrNull(SEARCH_TIMEOUT_MS) {
            withContext(Dispatchers.IO) {
                coroutineScope {
                    val officialSiteQuery = "$normalizedQuery site:uz"
                    val ddgGeneralDeferred = async {
                        withTimeoutOrNull(2_000L) {
                            runCatching { fetchDuckDuckGoHtml(normalizedQuery, 6) }.getOrDefault(emptyList())
                        }.orEmpty()
                    }
                    val ddgUzOfficialDeferred = async {
                        withTimeoutOrNull(2_000L) {
                            runCatching { fetchDuckDuckGoHtml(officialSiteQuery, 6) }.getOrDefault(emptyList())
                        }.orEmpty()
                    }
                    val uzWikiDeferred = async {
                        withTimeoutOrNull(1_400L) {
                            runCatching { fetchWikipediaSearch("uz", normalizedQuery, 2) }.getOrDefault(emptyList())
                        }.orEmpty()
                    }
                    val ruWikiDeferred = async {
                        withTimeoutOrNull(1_400L) {
                            runCatching { fetchWikipediaSearch("ru", normalizedQuery, 2) }.getOrDefault(emptyList())
                        }.orEmpty()
                    }

                    val rawMerged = ArrayList<WebSearchItem>()
                    rawMerged.addAll(ddgUzOfficialDeferred.await())
                    rawMerged.addAll(ddgGeneralDeferred.await())
                    rawMerged.addAll(uzWikiDeferred.await())
                    rawMerged.addAll(ruWikiDeferred.await())

                    val queryTokens = extractQueryTokens(normalizedQuery)
                    val ranked = deduplicateAndRank(
                        items = rawMerged,
                        queryTokens = queryTokens,
                        allowSocialLinks = askedForSources,
                    ).take(maxResults)

                    // Fetch full readable text from top 2 official pages under strict 1.6s budget
                    val enrichedTop = withTimeoutOrNull(PAGE_FETCH_TIMEOUT_MS) {
                        ranked.take(2).map { item ->
                            async {
                                val excerpt = runCatching { fetchCleanPageExcerpt(item.url) }.getOrDefault("")
                                if (excerpt.isNotBlank()) item.copy(pageExcerpt = excerpt) else item
                            }
                        }.awaitAll()
                    } ?: ranked.take(2)

                    enrichedTop + ranked.drop(2)
                }
            }
        }.orEmpty()

        Log.d(TAG, "Official web search for '${normalizedQuery.take(50)}' returned ${items.size} items")
        return WebSearchReport(normalizedQuery, items, askedForSources)
    }

    fun formatPromptContext(report: WebSearchReport): String {
        if (!report.isNotEmpty) return ""
        val today = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())
        return buildString {
            appendLine("=== RASMIY VA ISHONCHLI INTERNET QIDIRUV NATIJALARI (Sana: $today) ===")
            report.items.forEachIndexed { idx, item ->
                appendLine("${idx + 1}. ${item.title} [${extractDomain(item.url)}]")
                if (item.snippet.isNotBlank()) {
                    appendLine("   Qisqacha: ${item.snippet}")
                }
                if (item.pageExcerpt.isNotBlank()) {
                    appendLine("   Sahifa matni: ${item.pageExcerpt}")
                }
                if (report.userAskedForSources) {
                    appendLine("   Manba URL: ${item.url}")
                }
            }
            appendLine("=== QIDIRUV NATIJALARI TUGADI ===")
            appendLine("QAT'IY QOIDALAR:")
            appendLine("1) Faqat yuqoridagi rasmiy/ishonchli manbalarda tasdiqlangan fakt, ro'yxat va raqamlarga tayanib batafsil javob bering.")
            appendLine("2) Agar aniq raqam (masalan, joriy yil kirish ballari, kvotalar yoki barcha yo'nalishlar soni) manbalarda to'liq berilmagan bo'lsa, TAXMIN QILMANG — topilgan aniq raqamlar qaysi yilga oidligini yozing.")
            if (report.userAskedForSources) {
                appendLine("3) Foydalanuvchi manba/havola so'ragani uchun rasmiy havolalarni ham keltiring.")
            } else {
                appendLine("3) Foydalanuvchi havola/manba SO'RAMAGAN — javobingizda veb-sayt linklari (http...), 'Manbalar:' bo'limi yoki ortiqcha havolalarni UMUMAN yozmang.")
            }
        }.trim()
    }

    fun formatSourcesFooter(report: WebSearchReport, limit: Int = 4): String {
        if (!report.isNotEmpty || !report.userAskedForSources) return ""
        return buildString {
            append("\n\n🔎 Rasmiy manbalar:")
            report.items.take(limit).forEach { item ->
                append("\n• ${item.title} — ${item.url}")
            }
        }
    }

    internal fun normalizeUzbekQuery(raw: String): String {
        return raw
            .replace('ʻ', '\'')
            .replace('ʼ', '\'')
            .replace('’', '\'')
            .replace('‘', '\'')
            .replace('`', '\'')
            .replace(Regex("\\s+"), " ")
            .trim()
    }

    internal fun deduplicateAndRank(
        items: List<WebSearchItem>,
        queryTokens: List<String>,
        allowSocialLinks: Boolean = false,
    ): List<WebSearchItem> {
        val seenUrls = HashSet<String>()
        val scored = ArrayList<WebSearchItem>(items.size)

        for (item in items) {
            val normalizedUrl = item.url.trimEnd('/')
            if (normalizedUrl.isBlank() || !seenUrls.add(normalizedUrl)) continue
            val domain = extractDomain(normalizedUrl)
            if (domain.isBlank()) continue
            if (!allowSocialLinks && isJunkDomain(domain)) continue

            val score = computeAuthorityAndRelevanceScore(item, domain, queryTokens)
            if (score <= 0) continue
            scored.add(item.copy(authorityScore = score))
        }
        return scored.sortedByDescending { it.authorityScore }
    }

    private fun isJunkDomain(domain: String): Boolean {
        val lower = domain.lowercase(Locale.ROOT)
        return JUNK_DOMAINS.any { junk -> lower == junk || lower.endsWith(".$junk") }
    }

    private fun computeAuthorityAndRelevanceScore(
        item: WebSearchItem,
        domain: String,
        queryTokens: List<String>,
    ): Int {
        val lowerDomain = domain.lowercase(Locale.ROOT)
        val combinedText = "${item.title} ${item.snippet} $lowerDomain".lowercase(Locale.ROOT)

        var score = 0
        when {
            lowerDomain == "gov.uz" || lowerDomain.endsWith(".gov.uz") ||
                lowerDomain == "edu.uz" || lowerDomain.endsWith(".edu.uz") -> score += 60
            HIGH_AUTHORITY_DOMAINS.any { lowerDomain == it || lowerDomain.endsWith(".$it") } -> score += 50
            lowerDomain.endsWith(".uz") -> score += 35
            lowerDomain.endsWith(".gov") || lowerDomain.endsWith(".edu") -> score += 30
            "wikipedia.org" in lowerDomain -> score += 20
            else -> score += 5
        }

        var tokenHits = 0
        for (tok in queryTokens) {
            if (tok in combinedText) {
                tokenHits++
                score += 12
            }
        }
        // Require at least 1 query keyword hit unless query had no meaningful tokens
        if (queryTokens.isNotEmpty() && tokenHits == 0) {
            return 0
        }
        return score
    }

    private fun extractQueryTokens(query: String): List<String> {
        val stopWords = setOf(
            "va", "ham", "bilan", "uchun", "qancha", "nechta", "qanday", "qaysi",
            "mavjud", "nima", "bor", "bu", "ushbu", "haqida", "dan", "ning",
        )
        return query.lowercase(Locale.ROOT)
            .split(Regex("[^a-z0-9а-яё'ўқғҳ]+"))
            .filter { it.length >= 3 && it !in stopWords }
            .distinct()
    }

    internal fun extractDomain(url: String): String {
        return runCatching {
            URI(url).host?.lowercase(Locale.ROOT)?.removePrefix("www.").orEmpty()
        }.getOrDefault("")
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

    internal fun parseDuckDuckGoHtml(html: String, limit: Int = 7): List<WebSearchItem> {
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

    internal fun fetchCleanPageExcerpt(url: String): String {
        val req = Request.Builder()
            .url(url)
            .header("User-Agent", USER_AGENT)
            .header("Accept-Language", "uz-UZ,uz;q=0.9,ru;q=0.8,en;q=0.7")
            .get()
            .build()

        val html = httpClient.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) return ""
            val contentType = resp.header("Content-Type").orEmpty().lowercase(Locale.ROOT)
            if (contentType.isNotBlank() && "text/html" !in contentType && "text/plain" !in contentType) {
                return ""
            }
            val body = resp.body ?: return ""
            val source = body.source()
            source.request(MAX_PAGE_BYTES.toLong())
            val bytes = source.buffer.readByteArray(minOf(source.buffer.size, MAX_PAGE_BYTES.toLong()))
            String(bytes, Charsets.UTF_8)
        }
        return extractReadableExcerptFromHtml(html)
    }

    internal fun extractReadableExcerptFromHtml(html: String): String {
        if (html.isBlank()) return ""
        val withoutNoise = html
            .replace(Regex("(?is)<script[^>]*>.*?</script>"), " ")
            .replace(Regex("(?is)<style[^>]*>.*?</style>"), " ")
            .replace(Regex("(?is)<noscript[^>]*>.*?</noscript>"), " ")
            .replace(Regex("(?is)<nav[^>]*>.*?</nav>"), " ")
            .replace(Regex("(?is)<header[^>]*>.*?</header>"), " ")
            .replace(Regex("(?is)<footer[^>]*>.*?</footer>"), " ")
            .replace(Regex("(?is)<svg[^>]*>.*?</svg>"), " ")
            .replace(Regex("(?is)<(br|p|div|li|tr|h[1-6])[^>]*>"), "\n")
        val cleaned = cleanHtmlTextPreservingNewlines(withoutNoise)
        if (cleaned.length <= MAX_EXCERPT_CHARS) return cleaned
        return cleaned.take(MAX_EXCERPT_CHARS).substringBeforeLast('\n', cleaned.take(MAX_EXCERPT_CHARS)).trim()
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

    private fun cleanHtmlTextPreservingNewlines(raw: String): String {
        return raw
            .replace(Regex("<[^>]+>"), " ")
            .replace("&amp;", "&")
            .replace("&quot;", "\"")
            .replace("&#39;", "'")
            .replace("&apos;", "'")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&nbsp;", " ")
            .replace(Regex("[ \\t\\r]+"), " ")
            .replace(Regex("\\n[ \\t]*"), "\n")
            .replace(Regex("\\n{2,}"), "\n")
            .trim()
    }
}
