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

data class WebImageCandidate(
    val imageUrl: String,
    val title: String,
    val sourceDomain: String,
    val pageUrl: String = "",
    val score: Int = 0,
)

data class DownloadedWebImage(
    val bytes: ByteArray,
    val mimeType: String,
    val candidate: WebImageCandidate,
)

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
        .connectTimeout(3_000, TimeUnit.MILLISECONDS)
        .readTimeout(4_000, TimeUnit.MILLISECONDS)
        .callTimeout(5_000, TimeUnit.MILLISECONDS)
        .followRedirects(true)
        .build(),
) {
    companion object {
        private const val TAG = "WebSearchGrounding"
        private const val SEARCH_TIMEOUT_MS = 4_800L
        private const val EDU_PORTAL_TIMEOUT_MS = 2_600L
        private const val PAGE_FETCH_TIMEOUT_MS = 2_400L
        private const val MAX_PAGE_BYTES = 360_000
        private const val MAX_EXCERPT_CHARS = 5_000
        private const val USER_AGENT =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Safari/537.36"

        private val GREETING_ONLY_REGEX = Regex(
            "^(salom|assalomu\\s+alaykum|va\\s+alaykum\\s+assalom|qalaysiz|qandaysiz|yaxshimisiz|rahmat|raxmat|ok|xo'p|xop|tushundim|ha|yo'q|yoq|hello|hi|hey|thanks|thank you|привет|здравствуйте|спасибо|ок)[!?.\\s]*$",
            RegexOption.IGNORE_CASE,
        )

        private val BOT_SELF_QUERY_REGEX = Regex(
            "(sen\\s+kim|siz\\s+kim|kim\\s+yarat|qanday\\s+yaratil|qanaqa\\s+yaratil|nima\\s+qila\\s+olasan|o'zing\\s+haqing|ozing\\s+haqing|isming\\s+nima|who\\s+are\\s+you|who\\s+made\\s+you|кто\\s+ты)",
            RegexOption.IGNORE_CASE,
        )

        private val UZ_EDU_QUERY_CUES = listOf(
            "universitet", "institut", "oliygoh", "otm", "kirish ball", "o'tish ball", "otish ball",
            "ballar", "ballari", "yo'nalish", "yonalish", "kvota", "qabul", "bakalavr", "magistratura",
            "контракт", "грант", "проходной балл", "университет", "институт", "направлен",
        )

        private val IMAGE_GEN_COMMAND_PREFIX = Regex(
            "^/(imagine|draw|gen|art|chiz)\\b\\s*",
            RegexOption.IGNORE_CASE,
        )

        private val IMAGE_GEN_ACTION_REGEX = Regex(
            "(generatsiya|generate|chiz|chizib|yarat|yaratib|yasab|tasvirla|tayyorla|dizayn|render|illustration|ilustratsiya|paint|sketch|сгенерируй|нарисуй|создай|draw\\s+(me\\s+)?(a|an)?|make\\s+(me\\s+)?(a|an)?|create\\s+(me\\s+)?(a|an)?)",
            RegexOption.IGNORE_CASE,
        )

        private val IMAGE_WORD_REGEX = Regex(
            "(rasm|surat|foto|kartink|izobrajen|изображен|картинк|фото|image|picture|photo|pic|art|logo|avatar|poster|fon|oboy|wallpaper)",
            RegexOption.IGNORE_CASE,
        )

        private val IMAGE_EDIT_CUE_REGEX = Regex(
            "(o'zgartir|ozgartir|almashtir|tahrirla|anime|multfilm|pixar|3d|uslub|kiydir|qo'sh|qosh|olib tashla|edit|remix|style|cartoon|transform|измени|отредактируй|переделай)",
            RegexOption.IGNORE_CASE,
        )

        private val IMAGE_SEARCH_COMMAND_PREFIX = Regex(
            "^/(img|image|rasm|foto|photo)\\b\\s*",
            RegexOption.IGNORE_CASE,
        )

        private val IMAGE_SEARCH_ACTION_REGEX = Regex(
            "(yubor|tashla|top|topib|ber|ko'rsat|korsat|qidir|chiqar|send|find|show|get|give|look\\s+up|search|найди|покажи|пришли|отправь|скинь)",
            RegexOption.IGNORE_CASE,
        )

        private val IMAGE_DIRECT_POSSESSIVE_REGEX = Regex(
            "\\b(rasmi|rasmini|rasmlari|rasmlarini|surati|suratini|fotosi|fotosini|ko'rinishi|korinishi)\\b",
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
            "oliygoh.uz", "infoedu.uz", "abituriyent.info", "abt.uz", "mandat.uzbmb.uz",
            "testmakon.uz", "otm.uz", "akadem.uz", "ilmlar.uz",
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

    fun isUzbekEducationQuery(rawPrompt: String): Boolean {
        val lower = normalizeUzbekQuery(rawPrompt).lowercase(Locale.ROOT)
        return UZ_EDU_QUERY_CUES.any { it in lower }
    }

    fun isImageGenerationRequest(rawPrompt: String, hasAttachedPhoto: Boolean = false): Boolean {
        val normalized = normalizeUzbekQuery(rawPrompt).trim()
        if (normalized.isBlank()) return false
        if (IMAGE_GEN_COMMAND_PREFIX.containsMatchIn(normalized)) return true
        if (hasAttachedPhoto) {
            return IMAGE_GEN_ACTION_REGEX.containsMatchIn(normalized) ||
                IMAGE_EDIT_CUE_REGEX.containsMatchIn(normalized)
        }
        val hasImageWord = IMAGE_WORD_REGEX.containsMatchIn(normalized)
        val hasGenAction = IMAGE_GEN_ACTION_REGEX.containsMatchIn(normalized)
        if (hasGenAction && (hasImageWord || "generatsiya" in normalized.lowercase(Locale.ROOT) || "chiz" in normalized.lowercase(Locale.ROOT) || "нарисуй" in normalized.lowercase(Locale.ROOT) || "сгенерируй" in normalized.lowercase(Locale.ROOT))) {
            return true
        }
        return false
    }

    fun extractImageGenerationPrompt(rawPrompt: String): String {
        val cleaned = normalizeUzbekQuery(rawPrompt)
            .replace(IMAGE_GEN_COMMAND_PREFIX, "")
            .trim()
        return cleaned.ifBlank { "A creative, high-quality artistic illustration" }
    }

    fun isImageSearchRequest(rawPrompt: String, hasAttachedPhoto: Boolean = false): Boolean {
        if (hasAttachedPhoto) return false
        val normalized = normalizeUzbekQuery(rawPrompt).trim()
        if (normalized.isBlank()) return false
        if (isImageGenerationRequest(normalized, hasAttachedPhoto = false)) return false
        if (IMAGE_SEARCH_COMMAND_PREFIX.containsMatchIn(normalized)) return true
        val hasImageWord = IMAGE_WORD_REGEX.containsMatchIn(normalized)
        if (!hasImageWord) return false
        if (IMAGE_SEARCH_ACTION_REGEX.containsMatchIn(normalized)) return true
        if (IMAGE_DIRECT_POSSESSIVE_REGEX.containsMatchIn(normalized)) {
            val words = normalized.split(Regex("\\s+")).filter { it.isNotBlank() }
            return words.size in 2..8
        }
        return false
    }

    fun extractImageSearchQuery(rawPrompt: String): String {
        val fillerRegex = Regex(
            "\\b(menga|manga|iltimos|bitta|bitda|bror|biror|bir|haqiqiy|asl|aniq|odam|odamning|narsa|narsaning|rasmini|rasmini|rasmlar|rasmlarini|rasmi|rasm|suratini|surati|surat|fotosini|fotosi|foto|ko'rinishi|korinishi|yubor|yuboring|tashla|tashlang|topib|top|ber|bering|ko'rsat|korsat|ko'rsating|qidir|chiqar|send|find|show|give|get|photo|picture|image|pic|of|me|a|an|the|найди|покажи|пришли|отправь|скинь|фото|картинку|картинка|изображение)\\b",
            RegexOption.IGNORE_CASE,
        )
        val stripped = normalizeUzbekQuery(rawPrompt)
            .replace(IMAGE_SEARCH_COMMAND_PREFIX, "")
            .replace(Regex("[?!\"'«»]"), " ")
            .replace(fillerRegex, " ")
            .replace(Regex("\\s+"), " ")
            .trim()
        return stripped.ifBlank { normalizeUzbekQuery(rawPrompt).take(90) }.take(100)
    }

    fun needsWebSearch(rawPrompt: String): Boolean {
        val text = rawPrompt.trim()
        if (text.length < 8) return false
        if (GREETING_ONLY_REGEX.matches(text)) return false
        if (BOT_SELF_QUERY_REGEX.containsMatchIn(text)) return false
        val lower = text.lowercase(Locale.ROOT)
        if (FACTUAL_CUE_WORDS.any { it in lower }) return true
        if ('?' in text) {
            val words = lower.split(Regex("\\s+")).filter { it.isNotBlank() }
            return words.size >= 4
        }
        return false
    }

    internal fun buildSearchQuery(normalizedQuery: String): String {
        val fillerRegex = Regex(
            "\\b(shahridagi|tumanidagi|viloyatidagi|nechta|qanday|qancha|qaysi|mavjud|ushbu|haqida|ma'lumot|malumot|ber|ayting|topib|iltimos|va|ham|bor)\\b",
            RegexOption.IGNORE_CASE,
        )
        val cleaned = normalizedQuery
            .replace("\"", " ")
            .replace("?", " ")
            .replace("!", " ")
            .replace(fillerRegex, " ")
            .replace(Regex("\\s+"), " ")
            .trim()
        val dedupedWords = ArrayList<String>()
        val seenWords = HashSet<String>()
        for (word in cleaned.split(" ")) {
            val trimmed = word.trim()
            if (trimmed.isNotEmpty() && seenWords.add(trimmed.lowercase(Locale.ROOT))) {
                dedupedWords.add(trimmed)
            }
        }
        val compact = dedupedWords.joinToString(" ")
        val chosen = if (dedupedWords.count { it.length >= 2 } >= 2) compact else normalizedQuery
        return chosen.take(140).trim()
    }

    suspend fun searchWeb(query: String, maxResults: Int = 5): WebSearchReport {
        val normalizedQuery = normalizeUzbekQuery(query).take(260)
        val askedForSources = userRequestedSources(query)
        if (normalizedQuery.isBlank()) {
            return WebSearchReport(normalizedQuery, emptyList(), askedForSources)
        }
        val searchKeywordQuery = buildSearchQuery(normalizedQuery)
        val isEduQuery = isUzbekEducationQuery(normalizedQuery)

        val items = withTimeoutOrNull(SEARCH_TIMEOUT_MS) {
            withContext(Dispatchers.IO) {
                coroutineScope {
                    // Single non-parallel DDG request avoids DDG 202 bot-challenge throttling
                    val ddgDeferred = async {
                        withTimeoutOrNull(2_400L) {
                            runCatching { fetchDuckDuckGoHtml(searchKeywordQuery, 8) }.getOrDefault(emptyList())
                        }.orEmpty()
                    }
                    val uzEduDeferred = async {
                        if (!isEduQuery) emptyList() else {
                            withTimeoutOrNull(2_400L) {
                                runCatching { fetchUzbekEduPortalCandidates(normalizedQuery) }.getOrDefault(emptyList())
                            }.orEmpty()
                        }
                    }
                    val uzWikiDeferred = async {
                        withTimeoutOrNull(1_500L) {
                            runCatching { fetchWikipediaSearch("uz", searchKeywordQuery, 2) }.getOrDefault(emptyList())
                        }.orEmpty()
                    }
                    val ruWikiDeferred = async {
                        withTimeoutOrNull(1_500L) {
                            runCatching { fetchWikipediaSearch("ru", searchKeywordQuery, 2) }.getOrDefault(emptyList())
                        }.orEmpty()
                    }

                    val rawMerged = ArrayList<WebSearchItem>()
                    rawMerged.addAll(uzEduDeferred.await())
                    rawMerged.addAll(ddgDeferred.await())
                    rawMerged.addAll(uzWikiDeferred.await())
                    rawMerged.addAll(ruWikiDeferred.await())

                    val queryTokens = extractQueryTokens(normalizedQuery)
                    val ranked = deduplicateAndRank(
                        items = rawMerged,
                        queryTokens = queryTokens,
                        allowSocialLinks = askedForSources,
                    ).take(maxResults)

                    // Fetch full readable text from top 2 pages so passing-score tables & exact facts are preserved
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

        Log.d(TAG, "Official web search for '${searchKeywordQuery.take(50)}' returned ${items.size} items")
        return WebSearchReport(normalizedQuery, items, askedForSources)
    }

    /**
     * Ultra-fast direct lookup from Uzbekistan university admission databases (infoedu.uz & oliygoh.uz)
     * so university majors & passing-score questions ALWAYS have verified tables under ~2.5s.
     */
    suspend fun searchUzbekEducationDirect(query: String): WebSearchReport {
        val normalizedQuery = normalizeUzbekQuery(query).take(260)
        val askedForSources = userRequestedSources(query)
        if (!isUzbekEducationQuery(normalizedQuery)) {
            return WebSearchReport(normalizedQuery, emptyList(), askedForSources)
        }
        val items = withTimeoutOrNull(EDU_PORTAL_TIMEOUT_MS) {
            withContext(Dispatchers.IO) {
                coroutineScope {
                    val candidates = runCatching { fetchUzbekEduPortalCandidates(normalizedQuery) }
                        .getOrDefault(emptyList())
                        .take(2)
                    candidates.map { item ->
                        async {
                            val excerpt = runCatching { fetchCleanPageExcerpt(item.url) }.getOrDefault("")
                            if (excerpt.isNotBlank()) item.copy(pageExcerpt = excerpt) else item
                        }
                    }.awaitAll().filter { it.pageExcerpt.isNotBlank() || it.snippet.isNotBlank() }
                }
            }
        }.orEmpty()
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
            appendLine("1) Yuqoridagi sahifa matnlari va jadvallaridagi BARCHA yo'nalish nomlari, o'rinlar soni hamda grant/kontrakt kirish ballarini to'liq va tushunarli qilib taqdim eting (qaysi o'quv yiliga oidligini ham ko'rsating).")
            appendLine("2) Manbada mavjud bo'lmagan raqamni o'ylab topmang; lekin manbada keltirilgan raqamlarni 'ma'lumotga ega emasman' deb rad etmang.")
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
        val combinedText = "${item.title} ${item.snippet} ${item.url} $lowerDomain".lowercase(Locale.ROOT)

        var score = item.authorityScore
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
        if (queryTokens.isNotEmpty() && tokenHits == 0) {
            return 0
        }
        return score
    }

    internal fun extractQueryTokens(query: String): List<String> {
        val stopWords = setOf(
            "va", "ham", "bilan", "uchun", "qancha", "nechta", "qanday", "qaysi",
            "mavjud", "nima", "bor", "bu", "ushbu", "haqida", "dan", "ning",
            "shahridagi", "tumanidagi", "viloyatidagi", "ularning", "qancha",
        )
        return normalizeUzbekQuery(query).lowercase(Locale.ROOT)
            .split(Regex("[^a-z0-9а-яё'ўқғҳ]+"))
            .filter { it.length >= 3 && it !in stopWords }
            .distinct()
    }

    internal fun extractDomain(url: String): String {
        return runCatching {
            URI(url).host?.lowercase(Locale.ROOT)?.removePrefix("www.").orEmpty()
        }.getOrDefault("")
    }

    private suspend fun fetchUzbekEduPortalCandidates(query: String): List<WebSearchItem> = coroutineScope {
        val tokens = extractQueryTokens(query).filter {
            it !in setOf("ta'lim", "talim", "yo'nalish", "yo'nalishlari", "yonalish", "yonalishlari", "kirish", "ball", "ballari", "ballar", "kvota", "kvotalar")
        }.ifEmpty { extractQueryTokens(query) }
        val searchTerm = tokens.firstOrNull { it.length >= 4 && it != "xalqaro" && it != "universiteti" && it != "universitetida" && it != "instituti" }
            ?: tokens.firstOrNull().orEmpty()

        val infoeduDeferred = async {
            runCatching { fetchInfoeduMatches(tokens) }.getOrDefault(emptyList())
        }
        val oliygohDeferred = async {
            runCatching { fetchOliygohMatches(searchTerm, tokens) }.getOrDefault(emptyList())
        }
        infoeduDeferred.await() + oliygohDeferred.await()
    }

    private fun fetchInfoeduMatches(tokens: List<String>): List<WebSearchItem> {
        val req = Request.Builder()
            .url("https://infoedu.uz/oliygohlar")
            .header("User-Agent", USER_AGENT)
            .get()
            .build()
        val html = httpClient.newCall(req).execute().use { resp ->
            if (resp.code != 200) return emptyList()
            readBoundedUtf8(resp, 450_000)
        }
        return matchPortalSlugs(
            html = html,
            hrefRegex = Regex("""href="(/oliygoh/([a-z0-9-]+))"[^>]*>(.*?)</a>""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)),
            baseUrl = "https://infoedu.uz",
            sourceName = "Infoedu",
            tokens = tokens,
        )
    }

    private fun fetchOliygohMatches(searchTerm: String, tokens: List<String>): List<WebSearchItem> {
        val encoded = URLEncoder.encode(searchTerm, "UTF-8")
        val req = Request.Builder()
            .url("https://oliygoh.uz/oliygohlar?search=$encoded")
            .header("User-Agent", USER_AGENT)
            .get()
            .build()
        val html = httpClient.newCall(req).execute().use { resp ->
            if (resp.code != 200) return emptyList()
            readBoundedUtf8(resp, 240_000)
        }
        return matchPortalSlugs(
            html = html,
            hrefRegex = Regex("""href="(/oliygohlar/([a-z0-9-]+))"[^>]*>(.*?)</a>""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)),
            baseUrl = "https://oliygoh.uz",
            sourceName = "Oliygoh",
            tokens = tokens,
        )
    }

    internal fun matchPortalSlugs(
        html: String,
        hrefRegex: Regex,
        baseUrl: String,
        sourceName: String,
        tokens: List<String>,
    ): List<WebSearchItem> {
        if (html.isBlank()) return emptyList()
        val seen = HashSet<String>()
        val candidates = ArrayList<WebSearchItem>()
        for (m in hrefRegex.findAll(html)) {
            val path = m.groupValues[1]
            val slug = m.groupValues[2].lowercase(Locale.ROOT)
            if (slug.all { it.isDigit() } || slug.length < 5) continue
            val fullUrl = "$baseUrl$path"
            if (!seen.add(fullUrl)) continue

            val slugNormalized = slug.replace('-', ' ')
            val anchorText = cleanHtmlText(m.groupValues.getOrElse(3) { "" })
            val haystack = "$slugNormalized $anchorText".lowercase(Locale.ROOT)
            var hitScore = 0
            for (tok in tokens) {
                val root = tok.replace("'", "").take(6)
                if (root.length >= 3 && root in haystack) {
                    hitScore += 20
                }
            }
            if (hitScore >= 20) {
                val title = anchorText.takeIf { it.length >= 6 } ?: "$sourceName: $slugNormalized"
                candidates.add(
                    WebSearchItem(
                        title = title,
                        snippet = "$sourceName rasmiy kirish ballari va ta'lim yo'nalishlari ma'lumotlari",
                        url = fullUrl,
                        source = sourceName,
                        authorityScore = hitScore + 25,
                    )
                )
            }
        }
        return candidates.sortedByDescending { it.authorityScore }.take(2)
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
            // Reject HTTP 202 (DuckDuckGo CAPTCHA/anomaly challenge)
            if (resp.code != 200) return emptyList()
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
            if (resp.code != 200) return emptyList()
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

    private fun readBoundedUtf8(resp: okhttp3.Response, maxBytes: Int): String {
        val body = resp.body ?: return ""
        val source = body.source()
        source.request(maxBytes.toLong())
        val bytes = source.buffer.readByteArray(minOf(source.buffer.size, maxBytes.toLong()))
        return String(bytes, Charsets.UTF_8)
    }

    internal fun fetchCleanPageExcerpt(url: String): String {
        val req = Request.Builder()
            .url(url)
            .header("User-Agent", USER_AGENT)
            .header("Accept-Language", "uz-UZ,uz;q=0.9,ru;q=0.8,en;q=0.7")
            .get()
            .build()

        val html = httpClient.newCall(req).execute().use { resp ->
            if (resp.code != 200) return ""
            val contentType = resp.header("Content-Type").orEmpty().lowercase(Locale.ROOT)
            if (contentType.isNotBlank() && "text/html" !in contentType && "text/plain" !in contentType) {
                return ""
            }
            readBoundedUtf8(resp, MAX_PAGE_BYTES)
        }
        return extractReadableExcerptFromHtml(html)
    }

    internal fun extractReadableExcerptFromHtml(html: String): String {
        if (html.isBlank()) return ""
        val mainSection = Regex("(?is)<main[^>]*>(.*?)</main>").find(html)?.groupValues?.getOrNull(1)
        val sourceSlice = if (!mainSection.isNullOrBlank() && mainSection.length >= 300) mainSection else html
        val withoutNoise = sourceSlice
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

    suspend fun searchAndDownloadBestImage(rawPrompt: String): DownloadedWebImage? {
        val searchQuery = extractImageSearchQuery(rawPrompt)
        if (searchQuery.isBlank()) return null

        val candidates = withTimeoutOrNull(5_500L) {
            withContext(Dispatchers.IO) {
                coroutineScope {
                    val bingDeferred = async {
                        runCatching { fetchBingImageCandidates(searchQuery) }.getOrDefault(emptyList())
                    }
                    val wikiUzDeferred = async {
                        runCatching { fetchWikipediaPageImages("uz", searchQuery) }.getOrDefault(emptyList())
                    }
                    val wikiEnDeferred = async {
                        runCatching { fetchWikipediaPageImages("en", searchQuery) }.getOrDefault(emptyList())
                    }
                    val commonsDeferred = async {
                        runCatching { fetchWikimediaCommonsImages(searchQuery) }.getOrDefault(emptyList())
                    }

                    val merged = ArrayList<WebImageCandidate>()
                    merged.addAll(bingDeferred.await())
                    merged.addAll(wikiUzDeferred.await())
                    merged.addAll(wikiEnDeferred.await())
                    merged.addAll(commonsDeferred.await())

                    val seen = HashSet<String>()
                    merged
                        .filter { it.imageUrl.startsWith("http") && seen.add(it.imageUrl) }
                        .sortedByDescending { it.score }
                        .take(8)
                }
            }
        }.orEmpty()

        if (candidates.isEmpty()) return null

        return withContext(Dispatchers.IO) {
            for (cand in candidates.take(6)) {
                val downloaded = runCatching { downloadValidRasterImage(cand.imageUrl) }.getOrNull()
                if (downloaded != null) {
                    return@withContext DownloadedWebImage(
                        bytes = downloaded.first,
                        mimeType = downloaded.second,
                        candidate = cand,
                    )
                }
            }
            null
        }
    }

    internal fun parseBingImageCandidates(html: String): List<WebImageCandidate> {
        if (html.isBlank()) return emptyList()
        val murlRegex = Regex("""murl&quot;:&quot;(https?://[^&]+)&quot;""")
        val titleRegex = Regex("""t&quot;:&quot;([^&]{2,120})&quot;""")
        val urls = murlRegex.findAll(html).toList()
        val titles = titleRegex.findAll(html).toList()
        val out = ArrayList<WebImageCandidate>()
        for ((idx, m) in urls.withIndex()) {
            if (out.size >= 10) break
            val imgUrl = m.groupValues[1].trim()
            val low = imgUrl.lowercase(Locale.ROOT)
            if (low.endsWith(".svg") || ".svg?" in low || low.endsWith(".gif")) continue
            val domain = extractDomain(imgUrl)
            val title = titles.getOrNull(idx)?.groupValues?.getOrNull(1)
                ?.let { cleanHtmlText(it) }
                .orEmpty()
            val bonus = if ("wikimedia.org" in domain || "wikipedia.org" in domain) 10 else 0
            out.add(
                WebImageCandidate(
                    imageUrl = imgUrl,
                    title = title,
                    sourceDomain = domain,
                    score = 70 - idx + bonus,
                )
            )
        }
        return out
    }

    private fun fetchBingImageCandidates(query: String): List<WebImageCandidate> {
        val encoded = URLEncoder.encode(query, "UTF-8")
        val req = Request.Builder()
            .url("https://www.bing.com/images/search?q=$encoded&adlt=moderate")
            .header("User-Agent", USER_AGENT)
            .header("Accept-Language", "uz-UZ,uz;q=0.9,ru;q=0.8,en;q=0.7")
            .get()
            .build()
        val html = httpClient.newCall(req).execute().use { resp ->
            if (resp.code != 200) return emptyList()
            readBoundedUtf8(resp, 240_000)
        }
        return parseBingImageCandidates(html)
    }

    private fun fetchWikipediaPageImages(lang: String, query: String): List<WebImageCandidate> {
        val encoded = URLEncoder.encode(query, "UTF-8")
        val url = "https://$lang.wikipedia.org/w/api.php?action=query&generator=search&gsrsearch=$encoded&gsrlimit=3&prop=pageimages&piprop=thumbnail&pithumbsize=1024&format=json"
        val req = Request.Builder()
            .url(url)
            .header("User-Agent", "ShaftoliAgent/1.0 (Android)")
            .get()
            .build()
        val body = httpClient.newCall(req).execute().use { resp ->
            if (resp.code != 200) return emptyList()
            resp.body?.string().orEmpty()
        }
        val pagesObj = runCatching {
            JSONObject(body).optJSONObject("query")?.optJSONObject("pages")
        }.getOrNull() ?: return emptyList()

        val out = ArrayList<WebImageCandidate>()
        val keys = pagesObj.keys()
        while (keys.hasNext()) {
            val page = pagesObj.optJSONObject(keys.next()) ?: continue
            val thumbUrl = page.optJSONObject("thumbnail")?.optString("source")?.trim().orEmpty()
            if (!thumbUrl.startsWith("http") || ".svg" in thumbUrl.lowercase(Locale.ROOT)) continue
            val title = page.optString("title").trim()
            val idx = page.optInt("index", 5)
            out.add(
                WebImageCandidate(
                    imageUrl = thumbUrl,
                    title = title,
                    sourceDomain = "$lang.wikipedia.org",
                    score = 68 - idx * 3,
                )
            )
        }
        return out
    }

    private fun fetchWikimediaCommonsImages(query: String): List<WebImageCandidate> {
        val encoded = URLEncoder.encode(query, "UTF-8")
        val url = "https://commons.wikimedia.org/w/api.php?action=query&generator=search&gsrnamespace=6&gsrsearch=$encoded&gsrlimit=4&prop=imageinfo&iiprop=url|mime&iiurlwidth=1024&format=json"
        val req = Request.Builder()
            .url(url)
            .header("User-Agent", "ShaftoliAgent/1.0 (Android)")
            .get()
            .build()
        val body = httpClient.newCall(req).execute().use { resp ->
            if (resp.code != 200) return emptyList()
            resp.body?.string().orEmpty()
        }
        val pagesObj = runCatching {
            JSONObject(body).optJSONObject("query")?.optJSONObject("pages")
        }.getOrNull() ?: return emptyList()

        val out = ArrayList<WebImageCandidate>()
        val keys = pagesObj.keys()
        while (keys.hasNext()) {
            val page = pagesObj.optJSONObject(keys.next()) ?: continue
            val info = page.optJSONArray("imageinfo")?.optJSONObject(0) ?: continue
            val mime = info.optString("mime").lowercase(Locale.ROOT)
            if (!mime.startsWith("image/") || "svg" in mime) continue
            val imgUrl = info.optString("thumburl").takeIf { it.isNotBlank() }
                ?: info.optString("url").takeIf { it.isNotBlank() }
                ?: continue
            out.add(
                WebImageCandidate(
                    imageUrl = imgUrl,
                    title = page.optString("title").removePrefix("File:").substringBeforeLast('.'),
                    sourceDomain = "commons.wikimedia.org",
                    score = 58,
                )
            )
        }
        return out
    }

    private fun downloadValidRasterImage(url: String): Pair<ByteArray, String>? {
        val req = Request.Builder()
            .url(url)
            .header("User-Agent", USER_AGENT)
            .header("Accept", "image/jpeg,image/png,image/webp,image/*;q=0.8")
            .get()
            .build()
        httpClient.newCall(req).execute().use { resp ->
            if (resp.code != 200) return null
            val contentType = resp.header("Content-Type").orEmpty().substringBefore(';').trim().lowercase(Locale.ROOT)
            if (contentType.isNotBlank() && (!contentType.startsWith("image/") || "svg" in contentType || "gif" in contentType)) {
                return null
            }
            val body = resp.body ?: return null
            val maxBytes = 8 * 1024 * 1024L
            if (body.contentLength() > maxBytes) return null
            val source = body.source()
            source.request(maxBytes + 1)
            if (source.buffer.size > maxBytes) return null
            val bytes = source.buffer.readByteArray()
            if (bytes.size < 4096) return null
            val resolvedMime = when {
                contentType in setOf("image/jpeg", "image/jpg", "image/png", "image/webp") ->
                    if (contentType == "image/jpg") "image/jpeg" else contentType
                bytes.size >= 4 && bytes[0] == 0x89.toByte() && bytes[1] == 0x50.toByte() -> "image/png"
                bytes.size >= 3 && bytes[0] == 0xFF.toByte() && bytes[1] == 0xD8.toByte() -> "image/jpeg"
                else -> "image/jpeg"
            }
            return bytes to resolvedMime
        }
    }

    private fun cleanHtmlTextPreservingNewlines(raw: String): String {
        return raw
            .replace(Regex("<[^>]+>"), " ")
            .replace("&amp;", "&")
            .replace("&quot;", "\"")
            .replace("&#39;", "'")
            .replace("&apos;", "'")
            .replace("&#x27;", "'")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&nbsp;", " ")
            .replace(Regex("[ \\t\\r]+"), " ")
            .replace(Regex("\\n[ \\t]*"), "\n")
            .replace(Regex("\\n{2,}"), "\n")
            .trim()
    }
}
