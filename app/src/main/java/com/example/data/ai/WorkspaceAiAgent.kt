package com.example.data.ai

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Log
import com.example.core.forceRefreshAppCheckToken
import com.example.model.ChatMessage
import com.example.model.DriveFileItem
import com.example.model.GmailMessageItem
import com.google.firebase.Firebase
import com.google.firebase.ai.GenerativeModel
import com.google.firebase.ai.ai
import com.google.firebase.ai.type.Content
import com.google.firebase.ai.type.GenerateContentResponse
import com.google.firebase.ai.type.ImagePart
import com.google.firebase.ai.type.QuotaExceededException
import com.google.firebase.ai.type.RequestTimeoutException
import com.google.firebase.ai.type.ResponseModality
import com.google.firebase.ai.type.Schema
import com.google.firebase.ai.type.ServerException
import com.google.firebase.ai.type.ThinkingLevel
import com.google.firebase.ai.type.Tool
import com.google.firebase.ai.type.content
import com.google.firebase.ai.type.generationConfig
import com.google.firebase.ai.type.thinkingConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.zip.ZipInputStream

data class AgentToolPlan(
    val needsContacts: Boolean = false,
    val contactQuery: String = "",
    val needsGmail: Boolean = false,
    val gmailQuery: String = "",
    val translateToLanguage: String = "",
    val needsDriveSearch: Boolean = false,
    val driveQuery: String = "",
    val needsDriveAnalysis: Boolean = false,
    val driveFileHint: String = "",
    val needsCalendar: Boolean = false,
    val calendarDayOffset: Int = 0,
    val needsWeather: Boolean = false,
    val weatherCity: String = "",
    val reasonSummary: String = "",
    val fastFileDelivery: Boolean = false,
) {
    val requiresWorkspaceToken: Boolean
        get() = needsContacts || needsGmail || needsDriveSearch || needsDriveAnalysis || needsCalendar
}

data class EmailReplyAiResult(
    val analysisSummary: String,
    val replySubject: String,
    val replyBody: String,
)

class WorkspaceAiAgent {
    companion object {
        private const val TAG = "WorkspaceAiAgent"
        private const val PRIMARY_MODEL = "gemini-4-hydrogen"
        private const val FLASH_MODEL = "gemini-3.8-flash"
        private const val FALLBACK_MODEL = "gemini-3.5-flash-lite"
        private const val IMAGE_GEN_MODEL = "gemini-nano-banana-2.1"
        private const val PRIMARY_TIMEOUT_MS = 18_000L
        private const val FALLBACK_TIMEOUT_MS = 22_000L
        private const val IMAGE_GEN_TIMEOUT_MS = 60_000L

        private val TRANSIENT_HTTP_REGEX = Regex("\\b(?:429|503|504)\\b")
        private val NON_TRANSIENT_HTTP_REGEX = Regex("\\b(?:400|401|403)\\b")
        private val TRANSIENT_PHRASES = listOf(
            "unavailable",
            "overloaded",
            "high demand",
            "resource exhausted",
            "resource_exhausted",
            "quota",
            "rate limit",
            "too many requests",
            "deadline exceeded",
        )
    }

    private val webSearchClient = WebSearchGroundingClient()

    private fun currentIsoDate(): String =
        SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())

    private val plannerSchema = Schema.obj(
        properties = mapOf(
            "needsContacts" to Schema.boolean(description = "True if user asks to find or look up contacts/phone/email."),
            "contactQuery" to Schema.string(description = "Name or keyword for contacts search, empty string if listing all."),
            "needsGmail" to Schema.boolean(description = "True if user asks to read, search, summarize, or translate Gmail messages."),
            "gmailQuery" to Schema.string(description = "Gmail search query if specified, else empty string."),
            "translateToLanguage" to Schema.string(description = "Target language if translation requested (e.g. Uzbek, English, Russian), else empty."),
            "needsDriveSearch" to Schema.boolean(description = "True if user asks to find, search, list, send to chat, drop, share, or download files or folders in Google Drive (e.g. '3 mavzu faylini top', 'papkalarimni ko'rsat', 'faylni chatga yubor')."),
            "driveQuery" to Schema.string(description = "File or folder name/keyword for Drive search (e.g. '3 mavzu', 'shartnoma'), else empty."),
            "needsDriveAnalysis" to Schema.boolean(description = "True ONLY if user explicitly asks to analyze, read inside, summarize contents, or explain the text/content of a specific Drive file or folder. Keep FALSE if user only asks to find, send to chat, share, or download."),
            "driveFileHint" to Schema.string(description = "Target filename or folder clue for Drive file analysis."),
            "needsCalendar" to Schema.boolean(description = "True if user asks about daily plans, schedule, meetings, or calendar events."),
            "calendarDayOffset" to Schema.integer(description = "0 for today, 1 for tomorrow, -1 for yesterday."),
            "needsWeather" to Schema.boolean(description = "True if user asks about weather, forecast, or temperature."),
            "weatherCity" to Schema.string(description = "City name mentioned by user, or empty string to use default city."),
            "reasonSummary" to Schema.string(description = "Short Uzbek phrase describing the planned action.")
        )
    )

    private fun buildSystemInstruction(
        languageCode: String,
        enableGoogleSearch: Boolean = false,
        includeSources: Boolean = false,
    ) = content {
        text(
            buildString {
                appendLine("You are Shaftoli Agent, a smart, accurate personal AI assistant integrated with Google Workspace (Gmail, Google Drive, Google Calendar, Google Contacts) and live Weather.")
                appendLine("- Today's date: ${currentIsoDate()}.")
                appendLine("- Respond primarily in ${languageDisplayName(languageCode)} unless the user explicitly writes in or requests another language.")
                appendLine("- Be concise, well-structured, factual, and honest. Use bullet points and clear headings.")
                appendLine("- NEVER invent personal emails, files, folders, contacts, calendar events, or weather figures. Only cite personal data provided in tool context or attached files.")
                appendLine("- NEVER guess or fabricate numbers, university department counts, admission passing scores (kirish ballari), prices, legal rules, dates, or statistics.")
                if (enableGoogleSearch) {
                    appendLine("- Google Search grounding is ENABLED. Whenever the user asks about real-world facts, universities, major counts, admission passing scores (kirish ballari), quotas, prices, news, rules, or current events, ALWAYS run Google Search prioritizing official sources (.gov.uz, .edu.uz, lex.uz, uzbmb.uz, mandat.uzbmb.uz, official university .uz sites) AND trusted Uzbekistan education portals (oliygoh.uz, infoedu.uz, abituriyent.info, abt.uz) while ignoring social media/shopping spam. Present complete verified major lists, quotas, and grant/contract passing scores along with the academic year rather than refusing.")
                }
                if (includeSources) {
                    appendLine("- The user asked for sources/links: include concise official source links in your reply.")
                } else {
                    appendLine("- Do NOT include any website URLs, links (http...), or a 'Manbalar:' / 'Sources:' section in your reply unless the user explicitly asks for links or sources.")
                }
                appendLine("- When Google Drive files or folders are provided in tool context for delivery to chat, interactive cards with \"Ulashish\", \"Tahlil qilish\", and \"Yuklash\" (and \"Ochish\" for folders) buttons are displayed directly inside your chat bubble. Acknowledge the matched items clearly and invite the user to open, share, analyze, or download them from the card below.")
                append("- When explaining any educational, technical, or business topic, break it down step-by-step with verified examples.")
            }
        )
    }

    private fun createChatModel(
        modelName: String,
        level: ThinkingLevel,
        languageCode: String,
        enableGoogleSearch: Boolean = false,
        includeSources: Boolean = false,
    ): GenerativeModel =
        Firebase.ai.generativeModel(
            modelName = modelName,
            generationConfig = generationConfig {
                temperature = 0.25f
                thinkingConfig = thinkingConfig {
                    thinkingLevel = level
                }
            },
            tools = if (enableGoogleSearch) listOf(Tool.googleSearch()) else null,
            systemInstruction = buildSystemInstruction(languageCode, enableGoogleSearch, includeSources),
        )

    private val driveRankSchema = Schema.obj(
        properties = mapOf(
            "matchedIds" to Schema.array(
                items = Schema.string(),
                description = "Ordered list of matching Drive file IDs from best match to least match (max 8)."
            )
        )
    )

    private val driveRankModel by lazy {
        Firebase.ai.generativeModel(
            modelName = FALLBACK_MODEL,
            generationConfig = generationConfig {
                responseMimeType = "application/json"
                responseSchema = driveRankSchema
                maxOutputTokens = 1024
                thinkingConfig = thinkingConfig {
                    thinkingLevel = ThinkingLevel.MINIMAL
                }
            },
            systemInstruction = content {
                text(
                    """
                    You are a human-like smart Google Drive file and folder matcher.
                    Given the user's natural request and a list of Drive files & folders (id | name | mimeType), select the items the user actually meant (including folders `application/vnd.google-apps.folder` when relevant).
                    Think like a human:
                    - Match across Uzbek Latin, Uzbek Cyrillic, Russian, and English scripts (e.g. "3 mavzu" matches "3_mavzu.pdf", "3-mavzu", "3 мавзу.pptx", "3-Мавзу", "Uchinchi mavzu", "Учинчи мавзу", "Tema 3").
                    - Ignore underscores (_), hyphens (-), dots, brackets, capitalization, and minor typos.
                    - Match number words and numerals (e.g. 3 <-> uch/uchinchi/третий).
                    - Return only the IDs of genuinely relevant files/folders in matchedIds, ordered best first. Return empty matchedIds if nothing matches.
                    """.trimIndent()
                )
            }
        )
    }

    private val plannerModel by lazy {
        Firebase.ai.generativeModel(
            modelName = FALLBACK_MODEL,
            generationConfig = generationConfig {
                responseMimeType = "application/json"
                responseSchema = plannerSchema
                maxOutputTokens = 2048
                thinkingConfig = thinkingConfig {
                    thinkingLevel = ThinkingLevel.MINIMAL
                }
            },
            systemInstruction = content {
                text(
                    """
                    Classify the user's request and decide which Google Workspace or Weather tools are needed.
                    Respond strictly in JSON matching the schema.
                    Rules:
                    - If the user asks to find, list, get, send to chat, share, or download a Drive file, folder, folder contents, or topic from a subject folder (e.g. "3 mavzuni top", "papkalarimni ko'rsat", "iqtisodiyot nazariyasi papkasi ichidagi fayllarni yubor", "iqtisodiyot nazariyasi fanidan 3-mavzuni topib ber"), set needsDriveSearch=true, put the full relevant subject/folder/topic phrase into driveQuery, and keep needsDriveAnalysis=false.
                    - Set needsDriveAnalysis=true ONLY when the user specifically wants the file or folder contents analyzed, read, summarized, or explained.
                    - If the user asks to explain a general educational/conceptual topic with no personal file or Workspace data, set all tool booleans to false.
                    """.trimIndent()
                )
            }
        )
    }

    private fun languageDisplayName(code: String): String = when (code) {
        "en" -> "English"
        "ru" -> "Russian"
        else -> "Uzbek"
    }

    private fun isAppCheckFailure(e: Exception): Boolean {
        val msg = e.message.orEmpty().lowercase()
        return "app check" in msg || "appcheck" in msg
    }

    private fun isQuotaFailure(e: Exception): Boolean {
        if (e is QuotaExceededException) return true
        val msg = e.message.orEmpty().lowercase()
        return "quota" in msg || "resource_exhausted" in msg || "resource exhausted" in msg ||
            "rate limit" in msg || "too many requests" in msg || Regex("\\b429\\b").containsMatchIn(msg)
    }

    private fun wrapAiFailureIfNeeded(e: Exception): Exception {
        if (isAppCheckFailure(e)) {
            return IllegalStateException(
                "Firebase App Check tokeni yaroqsiz. Telefonning tizim vaqti va internetini tekshiring yoki TG Bot → AI Modeli bo'limida 'Gemini API (Kalit + Qidiruv)' yoxud 'Groq (Eng tez)' rejimini tanlang.",
                e,
            )
        }
        if (isQuotaFailure(e)) {
            return IllegalStateException(
                "Gemini kunlik/daqiqalik bepul kvotasi tugadi. Biroz kuting yoki TG Bot → AI Modeli bo'limida 'Groq (Eng tez)' (be'pul va katta limit) yoxud boshqa API kalit kiriting.",
                e,
            )
        }
        return e
    }

    private fun collectGroundingSources(
        response: GenerateContentResponse,
        sources: LinkedHashMap<String, String>,
    ) {
        val metadata = response.candidates.firstOrNull()?.groundingMetadata ?: return
        metadata.groundingChunks.forEach { chunk ->
            val web = chunk.web ?: return@forEach
            val uri = web.uri?.trim().orEmpty()
            if (uri.startsWith("http")) {
                val title = web.title?.trim().orEmpty()
                    .ifBlank { web.domain?.trim().orEmpty() }
                    .ifBlank { uri.removePrefix("https://").removePrefix("http://").substringBefore("/") }
                sources.putIfAbsent(uri, title)
            }
        }
    }

    private fun formatGroundingFooter(
        sources: LinkedHashMap<String, String>,
        includeSources: Boolean,
        limit: Int = 4,
    ): String {
        if (!includeSources || sources.isEmpty()) return ""
        return buildString {
            append("\n\n🔎 Rasmiy manbalar:")
            sources.entries.take(limit).forEach { (uri, title) ->
                append("\n• $title — $uri")
            }
        }
    }

    private fun isTransientAiFailure(e: Exception): Boolean {
        if (e is RequestTimeoutException || e is QuotaExceededException) return true
        if (e is ServerException) {
            val msg = e.message.orEmpty().lowercase()
            if ("app check" in msg || "appcheck" in msg || NON_TRANSIENT_HTTP_REGEX.containsMatchIn(msg)) return false
            return TRANSIENT_HTTP_REGEX.containsMatchIn(msg) ||
                TRANSIENT_PHRASES.any { it in msg }
        }
        return false
    }

    private suspend fun <T> runWithFallback(
        primary: GenerativeModel,
        fallback: GenerativeModel,
        block: suspend (GenerativeModel) -> T,
    ): T {
        var refreshedAppCheck = false
        while (true) {
            try {
                return withTimeout(PRIMARY_TIMEOUT_MS) { block(primary) }
            } catch (e: TimeoutCancellationException) {
                currentCoroutineContext().ensureActive()
                Log.w(TAG, "Primary model timed out; falling back", e)
                break
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (isAppCheckFailure(e) && !refreshedAppCheck) {
                    refreshedAppCheck = true
                    Log.w(TAG, "App Check failed on primary model; attempting single token refresh", e)
                    if (forceRefreshAppCheckToken()) continue
                }
                if (isAppCheckFailure(e)) throw wrapAiFailureIfNeeded(e)
                if (!isTransientAiFailure(e)) throw e
                Log.w(TAG, "Primary model hit transient error; falling back", e)
                break
            }
        }
        return try {
            withTimeout(FALLBACK_TIMEOUT_MS) { block(fallback) }
        } catch (e: Exception) {
            throw wrapAiFailureIfNeeded(e)
        }
    }

    suspend fun planTools(userPrompt: String, defaultCity: String): AgentToolPlan {
        tryFastLocalDrivePlan(userPrompt)?.let { fastPlan ->
            Log.d(TAG, "Using fast local Drive plan for prompt")
            return fastPlan
        }

        val rawPlan = try {
            val jsonStr = withTimeout(18_000L) {
                val sb = StringBuilder()
                plannerModel.generateContentStream(
                    "User default city: $defaultCity\nUser request: $userPrompt"
                ).collect { chunk ->
                    sb.append(chunk.text.orEmpty())
                }
                sb.toString()
            }
            if (jsonStr.isBlank()) {
                AgentToolPlan()
            } else {
                val obj = JSONObject(jsonStr)
                AgentToolPlan(
                    needsContacts = obj.optBoolean("needsContacts", false),
                    contactQuery = obj.optString("contactQuery"),
                    needsGmail = obj.optBoolean("needsGmail", false),
                    gmailQuery = obj.optString("gmailQuery"),
                    translateToLanguage = obj.optString("translateToLanguage"),
                    needsDriveSearch = obj.optBoolean("needsDriveSearch", false),
                    driveQuery = obj.optString("driveQuery"),
                    needsDriveAnalysis = obj.optBoolean("needsDriveAnalysis", false),
                    driveFileHint = obj.optString("driveFileHint"),
                    needsCalendar = obj.optBoolean("needsCalendar", false),
                    calendarDayOffset = obj.optInt("calendarDayOffset", 0),
                    needsWeather = obj.optBoolean("needsWeather", false),
                    weatherCity = obj.optString("weatherCity"),
                    reasonSummary = obj.optString("reasonSummary"),
                )
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Tool planner fallback to heuristic check: ${e.message}")
            AgentToolPlan()
        }
        return applyDriveHeuristicSafetyNet(userPrompt, rawPlan)
    }

    private fun tryFastLocalDrivePlan(userPrompt: String): AgentToolPlan? {
        val lower = userPrompt.lowercase()
        val hasOtherToolCue = listOf(
            "gmail", "email", "pochta", "xat", "kalendar", "calendar", "reja", "uchrashuv",
            "kontakt", "contact", "telefon", "nomer", "raqam", "ob-havo", "havo", "harorat", "yomg'ir"
        ).any { it in lower }
        if (hasOtherToolCue) return null

        val wantsAnalysisOrExplanation = listOf(
            "tahlil", "o'qib", "oqib", "mazmun", "xulosa", "tarjima", "tushuntir",
            "qisqacha", "nima yozilgan", "nima haqida", "haqida gapir", "qanday ishlaydi"
        ).any { it in lower }
        if (wantsAnalysisOrExplanation) return null

        val hasDriveObjectCue = listOf(
            "fayl", "file", "papka", "papaka", "jild", "folder", "drive", "drayv", "hujjat",
            ".pdf", "pdf", ".doc", "docx", ".xls", "xlsx", ".ppt", "pptx",
            "prezentatsiya", "taqdimot", "slayd", "mavzu", "dars", "fanidan", "fandan",
            "leksiya", "maruza", "ma'ruza", "файл", "папка", "документ"
        ).any { it in lower }

        val hasRetrievalVerb = listOf(
            "top", "yubor", "yubir", "tashla", "jo'nat", "jonat", "chatga", "ulash",
            "yukla", "ko'rsat", "korsat", "chiqar", "och", "ber", "найди", "покажи", "отправ"
        ).any { it in lower }

        if (hasDriveObjectCue && hasRetrievalVerb) {
            return AgentToolPlan(
                needsDriveSearch = true,
                driveQuery = userPrompt,
                needsDriveAnalysis = false,
                reasonSummary = "Drive papka va fayllarini tezkor qidirish",
                fastFileDelivery = true,
            )
        }
        return null
    }

    private fun applyDriveHeuristicSafetyNet(userPrompt: String, plan: AgentToolPlan): AgentToolPlan {
        if (plan.needsDriveSearch || plan.needsDriveAnalysis) return plan
        val lower = userPrompt.lowercase()
        val hasExplicitFileNoun = listOf(
            "fayl", "file", "papka", "papaka", "jild", "folder", "drive", "drayv", "hujjat", "document",
            ".pdf", "pdf", ".doc", "docx", ".xls", "xlsx", ".ppt", "pptx",
            "prezentatsiya", "taqdimot", "slayd", "fanidan", "fandan", "mavzu", "файл", "папка", "документ"
        ).any { it in lower }
        val hasSendOrFindVerb = listOf(
            "top", "yubor", "yubir", "tashla", "jo'nat", "jonat", "chatga", "ulash", "yuklab", "ko'rsat", "korsat", "chiqar", "ber", "найди", "отправ"
        ).any { it in lower }

        if (hasExplicitFileNoun && hasSendOrFindVerb && !plan.needsGmail && !plan.needsContacts && !plan.needsCalendar) {
            val wantsAnalysis = listOf("tahlil", "o'qib ber", "oqib ber", "mazmun", "xulosa", "tarjima", "tushuntir")
                .any { it in lower }
            return plan.copy(
                needsDriveSearch = true,
                driveQuery = plan.driveQuery.ifBlank { userPrompt },
                needsDriveAnalysis = wantsAnalysis,
                driveFileHint = if (wantsAnalysis) plan.driveFileHint.ifBlank { userPrompt } else plan.driveFileHint,
                reasonSummary = plan.reasonSummary.ifBlank { "Google Drive faylini qidirish" },
            )
        }
        return plan
    }

    suspend fun rankDriveFilesSemantically(
        userPrompt: String,
        driveQueryHint: String,
        candidates: List<DriveFileItem>,
    ): List<DriveFileItem> {
        if (candidates.isEmpty()) return emptyList()
        val effectiveQuery = driveQueryHint.ifBlank { userPrompt }
        val heuristicTop = com.example.core.UzbekSmartSearch.rankFilesHeuristically(effectiveQuery, candidates)

        // If user didn't specify a specific file name/topic (just listing recent files), return recent ones directly
        val meaningfulTokens = com.example.core.UzbekSmartSearch.extractMeaningfulTokens(effectiveQuery)
        if (driveQueryHint.isBlank() && meaningfulTokens.isEmpty()) {
            return candidates.take(10)
        }

        val limitedCandidates = candidates.take(65)
        val catalogText = limitedCandidates.joinToString("\n") { f ->
            "${f.id} | ${f.name} | ${f.mimeType}"
        }

        return try {
            val jsonStr = withTimeout(15_000L) {
                val sb = StringBuilder()
                driveRankModel.generateContentStream(
                    """
                    User request: $userPrompt
                    Extracted file query: $driveQueryHint
                    
                    Available Drive files:
                    $catalogText
                    """.trimIndent()
                ).collect { chunk ->
                    sb.append(chunk.text.orEmpty())
                }
                sb.toString()
            }
            if (jsonStr.isBlank()) return heuristicTop.take(8)
            val arr = JSONObject(jsonStr).optJSONArray("matchedIds")
            val byId = limitedCandidates.associateBy { it.id }
            val aiMatched = mutableListOf<DriveFileItem>()
            if (arr != null) {
                for (i in 0 until arr.length()) {
                    val id = arr.optString(i)
                    byId[id]?.let { aiMatched.add(it) }
                }
            }
            if (aiMatched.isNotEmpty()) {
                // Append any strong heuristic matches not already listed so nothing obvious is missed
                val seen = aiMatched.map { it.id }.toSet()
                (aiMatched + heuristicTop.filterNot { it.id in seen }).take(8)
            } else {
                heuristicTop.take(8)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Semantic Drive rerank failed, using heuristic fallback: ${e.message}")
            heuristicTop.take(8)
        }
    }

    fun streamAgentReply(
        userPrompt: String,
        history: List<ChatMessage>,
        toolContext: String?,
        languageCode: String,
    ): Flow<String> = flow {
        val useGoogleSearch = toolContext.isNullOrBlank()
        val includeSources = webSearchClient.userRequestedSources(userPrompt)
        val directReport = if (useGoogleSearch && (webSearchClient.isUzbekEducationQuery(userPrompt) || webSearchClient.isCurrencyQuery(userPrompt))) {
            runCatching { webSearchClient.searchLiveUtilityDirect(userPrompt) }.getOrNull()
        } else {
            null
        }
        val primary = createChatModel(
            PRIMARY_MODEL,
            ThinkingLevel.LOW,
            languageCode,
            enableGoogleSearch = useGoogleSearch,
            includeSources = includeSources,
        )
        val fallback = createChatModel(
            FALLBACK_MODEL,
            ThinkingLevel.MINIMAL,
            languageCode,
            enableGoogleSearch = useGoogleSearch,
            includeSources = includeSources,
        )

        val recentHistory = history.takeLast(8).map { msg ->
            content(if (msg.role == "model") "model" else "user") {
                text(msg.content.take(4000))
            }
        }

        val combinedPrompt = buildString {
            if (!toolContext.isNullOrBlank()) {
                append("=== LIVE WORKSPACE & WEATHER DATA ===\n")
                append(toolContext)
                append("\n=== END DATA ===\n\n")
            } else if (directReport?.isNotEmpty == true) {
                append(webSearchClient.formatPromptContext(directReport))
                append("\n\n")
            }
            append("User request: ")
            append(userPrompt)
        }

        val accumulated = StringBuilder()
        val sources = LinkedHashMap<String, String>()
        runWithFallback(primary, fallback) { model ->
            accumulated.clear()
            sources.clear()
            val chat = model.startChat(history = recentHistory)
            chat.sendMessageStream(combinedPrompt).collect { chunk ->
                collectGroundingSources(chunk, sources)
                val delta = chunk.text
                if (!delta.isNullOrEmpty()) {
                    accumulated.append(delta)
                    emit(accumulated.toString())
                }
            }
        }
        if (accumulated.isBlank()) {
            throw IllegalStateException("AI model bo'sh javob qaytardi.")
        }
        val footer = formatGroundingFooter(sources, includeSources = includeSources)
        if (footer.isNotBlank() && "http" !in accumulated.toString()) {
            accumulated.append(footer)
            emit(accumulated.toString())
        } else if (includeSources && directReport?.isNotEmpty == true && "http" !in accumulated.toString()) {
            accumulated.append(webSearchClient.formatSourcesFooter(directReport))
            emit(accumulated.toString())
        }
    }

    fun streamAnalyzeDriveFile(
        file: DriveFileItem,
        bytes: ByteArray,
        resolvedMimeType: String,
        analysisPrompt: String,
        languageCode: String,
    ): Flow<String> = flow {
        val primary = createChatModel(PRIMARY_MODEL, ThinkingLevel.LOW, languageCode)
        val fallback = createChatModel(FALLBACK_MODEL, ThinkingLevel.MINIMAL, languageCode)

        val promptContent = when {
            resolvedMimeType.startsWith("image/") -> {
                val bitmap = decodeScaledBitmap(bytes, maxDim = 2048)
                    ?: throw IllegalStateException("Rasmni o'qib bo'lmadi.")
                content {
                    image(bitmap)
                    text("Fayl nomi: ${file.name}\nVazifa: $analysisPrompt")
                }
            }
            resolvedMimeType == "application/pdf" -> {
                content {
                    inlineData(bytes, "application/pdf")
                    text("PDF fayl nomi: ${file.name}\nVazifa: $analysisPrompt")
                }
            }
            else -> {
                val extractedText = extractReadableDocumentText(bytes, resolvedMimeType)
                if (extractedText.isBlank()) {
                    throw IllegalStateException("Ushbu fayl formatini (${resolvedMimeType.substringAfterLast('/')}) matn ko'rinishida tahlil qilib bo'lmadi.")
                }
                content {
                    text("Fayl nomi: ${file.name} ($resolvedMimeType)\n\nFayl matni:\n${extractedText.take(40_000)}\n\nVazifa: $analysisPrompt")
                }
            }
        }

        val accumulated = StringBuilder()
        runWithFallback(primary, fallback) { model ->
            accumulated.clear()
            model.generateContentStream(promptContent).collect { chunk ->
                val delta = chunk.text
                if (!delta.isNullOrEmpty()) {
                    accumulated.append(delta)
                    emit(accumulated.toString())
                }
            }
        }
        if (accumulated.isBlank()) {
            throw IllegalStateException("Fayl tahlili bo'sh javob qaytardi.")
        }
    }

    fun streamEmailAction(
        email: GmailMessageItem,
        actionPrompt: String,
        languageCode: String,
    ): Flow<String> = flow {
        val primary = createChatModel(PRIMARY_MODEL, ThinkingLevel.LOW, languageCode)
        val fallback = createChatModel(FALLBACK_MODEL, ThinkingLevel.MINIMAL, languageCode)

        val prompt = """
            Email Subject: ${email.subject}
            From: ${email.from}
            Date: ${email.date}
            Body:
            ${email.body.take(12_000)}
            
            Instruction: $actionPrompt
        """.trimIndent()

        val accumulated = StringBuilder()
        runWithFallback(primary, fallback) { model ->
            accumulated.clear()
            model.generateContentStream(prompt).collect { chunk ->
                val delta = chunk.text
                if (!delta.isNullOrEmpty()) {
                    accumulated.append(delta)
                    emit(accumulated.toString())
                }
            }
        }
        if (accumulated.isBlank()) {
            throw IllegalStateException("Email bo'yicha javob bo'sh qaytdi.")
        }
    }

    private val emailReplySchema = Schema.obj(
        properties = mapOf(
            "analysisSummary" to Schema.string(description = "Concise 2-4 sentence analysis of the email's main message, sender intent, and key action items."),
            "replySubject" to Schema.string(description = "Clean reply subject starting with 'Re: '."),
            "replyBody" to Schema.string(description = "Polite, natural, complete email reply body ready to send."),
        )
    )

    private fun createEmailReplyModel(modelName: String, level: ThinkingLevel, languageCode: String): GenerativeModel =
        Firebase.ai.generativeModel(
            modelName = modelName,
            generationConfig = generationConfig {
                responseMimeType = "application/json"
                responseSchema = emailReplySchema
                maxOutputTokens = 2048
                thinkingConfig = thinkingConfig {
                    thinkingLevel = level
                }
            },
            systemInstruction = content {
                text(
                    """
                    You are an expert email assistant.
                    1. Write `analysisSummary` in ${languageDisplayName(languageCode)}: briefly summarize what the email is about, tone/urgency, and what the sender expects.
                    2. Write `replySubject` as a clean `Re: ...` subject line.
                    3. Write `replyBody` as a polite, helpful, ready-to-send reply. Unless the user's custom instruction specifies another language, reply in the same language as the incoming email (or ${languageDisplayName(languageCode)} if unclear). Do not include markdown code fences.
                    """.trimIndent()
                )
            }
        )

    suspend fun draftEmailReply(
        email: GmailMessageItem,
        customInstruction: String,
        languageCode: String,
    ): EmailReplyAiResult {
        val primary = createEmailReplyModel(PRIMARY_MODEL, ThinkingLevel.LOW, languageCode)
        val fallback = createEmailReplyModel(FALLBACK_MODEL, ThinkingLevel.MINIMAL, languageCode)

        val userInstr = customInstruction.trim().ifBlank {
            "Xabarni tahlil qilib, munosib, samimiy va professional javob xati tayyorla."
        }
        val prompt = """
            From: ${email.from}
            Subject: ${email.subject}
            Date: ${email.date}
            Email Body:
            ${email.body.take(10_000)}

            User instruction for reply: $userInstr
        """.trimIndent()

        val jsonStr = runWithFallback(primary, fallback) { model ->
            val sb = StringBuilder()
            model.generateContentStream(prompt).collect { chunk ->
                sb.append(chunk.text.orEmpty())
            }
            sb.toString()
        }
        if (jsonStr.isBlank()) {
            throw IllegalStateException("AI email javobini tuza olmadi.")
        }
        val obj = JSONObject(jsonStr)
        val defaultSubject = if (email.subject.lowercase().startsWith("re:")) email.subject else "Re: ${email.subject}"
        return EmailReplyAiResult(
            analysisSummary = obj.optString("analysisSummary").ifBlank { "Email tahlil qilindi." },
            replySubject = obj.optString("replySubject").ifBlank { defaultSubject },
            replyBody = obj.optString("replyBody").ifBlank { "Assalomu alaykum! Xabaringiz uchun rahmat." },
        )
    }

    private fun createTelegramModel(
        modelName: String,
        level: ThinkingLevel,
        systemPrompt: String,
        enableGoogleSearch: Boolean = false,
    ): GenerativeModel = Firebase.ai.generativeModel(
        modelName = modelName,
        generationConfig = generationConfig {
            temperature = 0.25f
            maxOutputTokens = 2000
            thinkingConfig = thinkingConfig {
                thinkingLevel = level
            }
        },
        tools = if (enableGoogleSearch) listOf(Tool.googleSearch()) else null,
        systemInstruction = content { text(systemPrompt) },
    )

    private suspend fun collectStreamWithFastFailover(
        primary: GenerativeModel,
        fallback: GenerativeModel,
        historyContents: List<Content>,
        promptContent: Content,
        firstTokenTimeoutMs: Long = 5_000L,
        noSearchFallback: GenerativeModel? = null,
        rawUserPrompt: String = "",
        includeSources: Boolean = false,
        onAccumulatedText: suspend (String) -> Unit,
    ): String {
        val sb = StringBuilder()
        val sources = LinkedHashMap<String, String>()
        var refreshedAppCheck = false
        while (true) {
            sb.clear()
            sources.clear()
            var emittedAny = false
            try {
                coroutineScope {
                    val streamJob = launch {
                        val chat = primary.startChat(history = historyContents)
                        chat.sendMessageStream(promptContent).collect { chunk ->
                            collectGroundingSources(chunk, sources)
                            val delta = chunk.text
                            if (!delta.isNullOrEmpty()) {
                                emittedAny = true
                                sb.append(delta)
                                onAccumulatedText(sb.toString())
                            }
                        }
                    }
                    val watchdogJob = launch {
                        delay(firstTokenTimeoutMs)
                        if (!emittedAny && streamJob.isActive) {
                            streamJob.cancel(CancellationException("TTFT_TIMEOUT"))
                        }
                    }
                    streamJob.join()
                    watchdogJob.cancel()
                }
                if (sb.isNotBlank()) {
                    val footer = formatGroundingFooter(sources, includeSources = includeSources)
                    if (footer.isNotBlank() && "http" !in sb.toString()) {
                        sb.append(footer)
                        onAccumulatedText(sb.toString())
                    }
                    return sb.toString().trim()
                }
                break
            } catch (e: CancellationException) {
                if (!currentCoroutineContext().isActive) throw e
                Log.w(TAG, "Primary Telegram stream cancelled cleanly; switching to fallback")
                break
            } catch (e: Exception) {
                if (isAppCheckFailure(e) && !refreshedAppCheck) {
                    refreshedAppCheck = true
                    Log.w(TAG, "Telegram stream App Check failed; attempting single token refresh", e)
                    if (forceRefreshAppCheckToken()) continue
                }
                if (isAppCheckFailure(e)) throw wrapAiFailureIfNeeded(e)
                if (!isTransientAiFailure(e)) throw e
                Log.w(TAG, "Primary Telegram stream transient error (${e.message}); switching to fallback")
                break
            }
        }

        currentCoroutineContext().ensureActive()
        sb.clear()
        sources.clear()
        try {
            withTimeout(FALLBACK_TIMEOUT_MS) {
                val chat = fallback.startChat(history = historyContents)
                chat.sendMessageStream(promptContent).collect { chunk ->
                    collectGroundingSources(chunk, sources)
                    val delta = chunk.text
                    if (!delta.isNullOrEmpty()) {
                        sb.append(delta)
                        onAccumulatedText(sb.toString())
                    }
                }
            }
        } catch (e: Exception) {
            if (noSearchFallback != null && isQuotaFailure(e)) {
                Log.w(TAG, "Grounded search hit quota; retrying with live web search context on noSearchFallback", e)
                currentCoroutineContext().ensureActive()
                sb.clear()
                sources.clear()
                val webReport = if (rawUserPrompt.isNotBlank() && webSearchClient.needsWebSearch(rawUserPrompt)) {
                    webSearchClient.searchWeb(rawUserPrompt)
                } else {
                    WebSearchReport(rawUserPrompt, emptyList())
                }
                val fallbackPrompt = if (webReport.isNotEmpty) {
                    content("user") {
                        text("${webSearchClient.formatPromptContext(webReport)}\n\nFoydalanuvchi savoli: $rawUserPrompt")
                    }
                } else {
                    promptContent
                }
                try {
                    withTimeout(FALLBACK_TIMEOUT_MS) {
                        val chat = noSearchFallback.startChat(history = historyContents)
                        chat.sendMessageStream(fallbackPrompt).collect { chunk ->
                            val delta = chunk.text
                            if (!delta.isNullOrEmpty()) {
                                sb.append(delta)
                                onAccumulatedText(sb.toString())
                            }
                        }
                    }
                    if (includeSources && webReport.isNotEmpty && sb.isNotBlank() && "http" !in sb.toString()) {
                        sb.append(webSearchClient.formatSourcesFooter(webReport))
                        onAccumulatedText(sb.toString())
                    }
                } catch (fallbackErr: Exception) {
                    throw wrapAiFailureIfNeeded(fallbackErr)
                }
            } else {
                throw wrapAiFailureIfNeeded(e)
            }
        }
        val footer = formatGroundingFooter(sources, includeSources = includeSources)
        if (footer.isNotBlank() && sb.isNotBlank() && "http" !in sb.toString()) {
            sb.append(footer)
            onAccumulatedText(sb.toString())
        }
        return sb.toString().trim()
    }

    fun streamTelegramReply(
        senderName: String,
        chatTitle: String,
        isGroupChat: Boolean,
        incomingText: String,
        chatHistory: List<Pair<String, String>>,
        botPersonaPrompt: String,
        languageCode: String = "uz",
    ): Flow<String> = channelFlow {
        val includeSources = webSearchClient.userRequestedSources(incomingText)
        val sysPrompt = buildString {
            appendLine("You are a fast, smart, highly accurate AI assistant replying inside Telegram.")
            appendLine("Today's date: ${currentIsoDate()}.")
            if (isGroupChat) {
                appendLine("Context: Telegram group '$chatTitle', replying to '$senderName'.")
            } else {
                appendLine("Context: 1-on-1 Telegram chat with '$senderName'.")
            }
            if (botPersonaPrompt.isNotBlank()) {
                appendLine("\nPersona & instructions:\n${botPersonaPrompt.trim()}")
            }
            appendLine(
                buildString {
                    appendLine("\nStrict Accuracy & Completeness Rules:")
                    appendLine("- Reply in the exact same language as the user's message (default ${languageDisplayName(languageCode)}; fluent in Uzbek Latin/Cyrillic, Russian, English).")
                    appendLine("- You have live Google Search enabled. When the user asks about universities, major counts, admission passing scores (kirish ballari), quotas, prices, laws, dates, news, or facts, ALWAYS search and present complete verified numbers and lists (including grant and contract scores per major and the academic year). For Uzbekistan OTM queries, search both official portals (uzbmb.uz, mandat.uzbmb.uz, edu.uz, university .uz sites) AND verified education portals (oliygoh.uz, infoedu.uz, abituriyent.info, abt.uz). Ignore social/video/shopping spam.")
                    appendLine("- Never invent numbers from memory, but NEVER refuse with 'ma'lumotga ega emasman' when search or provided live OTM context contains verified tables or recent-year figures.")
                    if (includeSources) {
                        appendLine("- The user asked for sources/links: include concise source links.")
                    } else {
                        appendLine("- NEVER include website URLs, links (http...), or a 'Manbalar:' section unless the user explicitly asks for sources or links.")
                    }
                    append("- Use clean plain-text formatting for Telegram: use `•` bullets and numbered lists, and DO NOT use Markdown `**` or `##` symbols.")
                }
            )
        }

        val isFactualQuery = webSearchClient.needsWebSearch(incomingText)
        val eduReport = if (webSearchClient.isUzbekEducationQuery(incomingText) || webSearchClient.isCurrencyQuery(incomingText)) {
            runCatching { webSearchClient.searchLiveUtilityDirect(incomingText) }.getOrNull()
        } else {
            null
        }
        val fastPrimary = if (isFactualQuery) {
            createTelegramModel(FLASH_MODEL, ThinkingLevel.LOW, sysPrompt, enableGoogleSearch = true)
        } else {
            createTelegramModel(FALLBACK_MODEL, ThinkingLevel.MINIMAL, sysPrompt, enableGoogleSearch = false)
        }
        val flashFallback = createTelegramModel(FALLBACK_MODEL, ThinkingLevel.MINIMAL, sysPrompt, enableGoogleSearch = isFactualQuery)
        val noSearchFallback = createTelegramModel(FALLBACK_MODEL, ThinkingLevel.MINIMAL, sysPrompt, enableGoogleSearch = false)

        val historyContents = chatHistory.takeLast(10).map { (role, text) ->
            content(if (role == "model") "model" else "user") {
                text(text.take(1800))
            }
        }
        val enrichedPromptText = if (eduReport?.isNotEmpty == true) {
            "${webSearchClient.formatPromptContext(eduReport)}\n\nFoydalanuvchi savoli: ${incomingText.take(3000)}"
        } else {
            incomingText.take(3500)
        }
        val promptContent = content("user") {
            text(enrichedPromptText)
        }

        val finalReply = collectStreamWithFastFailover(
            primary = fastPrimary,
            fallback = flashFallback,
            historyContents = historyContents,
            promptContent = promptContent,
            firstTokenTimeoutMs = if (isFactualQuery) 11_000L else 4_000L,
            noSearchFallback = noSearchFallback,
            rawUserPrompt = incomingText,
            includeSources = includeSources,
            onAccumulatedText = { partial -> send(partial) },
        )
        if (finalReply.isBlank()) {
            send("Kechirasiz, javob shakllantira olmadim. Savolni boshqacha yozib ko'ring.")
        } else if (includeSources && eduReport?.isNotEmpty == true && "http" !in finalReply) {
            send(finalReply + webSearchClient.formatSourcesFooter(eduReport))
        }
    }

    fun streamTelegramImageReply(
        senderName: String,
        chatTitle: String,
        isGroupChat: Boolean,
        imageBytes: ByteArray,
        imageMimeType: String,
        captionPrompt: String,
        chatHistory: List<Pair<String, String>>,
        botPersonaPrompt: String,
        languageCode: String = "uz",
    ): Flow<String> = channelFlow {
        val includeSources = webSearchClient.userRequestedSources(captionPrompt)
        val sysPrompt = buildString {
            appendLine("You are a smart multimodal AI assistant analyzing images sent in Telegram.")
            if (isGroupChat) {
                appendLine("Context: Telegram group '$chatTitle', user '$senderName'.")
            } else {
                appendLine("Context: 1-on-1 Telegram chat with '$senderName'.")
            }
            if (botPersonaPrompt.isNotBlank()) {
                appendLine("\nPersona & instructions:\n${botPersonaPrompt.trim()}")
            }
            appendLine(
                """
                
                Rules:
                - Carefully inspect the image: read any visible text/OCR, solve math/code/questions if shown, explain diagrams, UI, or real-world objects accurately.
                - Respond in the caption's language (default ${languageDisplayName(languageCode)}) with clean, well-structured plain text for Telegram.
                - Do NOT include website URLs or 'Manbalar:' links unless the user explicitly asks for links.
                """.trimIndent()
            )
        }

        val fastVisionPrimary = createTelegramModel(FALLBACK_MODEL, ThinkingLevel.MINIMAL, sysPrompt)
        val flashVisionFallback = createTelegramModel(FLASH_MODEL, ThinkingLevel.LOW, sysPrompt)

        val userTask = captionPrompt.trim().ifBlank {
            "Ushbu rasmni diqqat bilan tahlil qilib ber: rasmda nima bor, agar matn, savol yoki masala bo'lsa uni o'qib, aniq tushuntirib ber."
        }
        val bitmap = decodeScaledBitmap(imageBytes, maxDim = 1536)
        val promptContent = content("user") {
            if (bitmap != null) {
                image(bitmap)
            } else {
                inlineData(imageBytes, imageMimeType.ifBlank { "image/jpeg" })
            }
            text("Foydalanuvchi ($senderName) rasm yubordi.\nVazifa: $userTask")
        }

        val historyContents = chatHistory.takeLast(4).map { (role, text) ->
            content(if (role == "model") "model" else "user") {
                text(text.take(1500))
            }
        }

        val finalReply = collectStreamWithFastFailover(
            primary = fastVisionPrimary,
            fallback = flashVisionFallback,
            historyContents = historyContents,
            promptContent = promptContent,
            firstTokenTimeoutMs = 8_000L,
            includeSources = includeSources,
            onAccumulatedText = { partial -> send(partial) },
        )
        if (finalReply.isBlank()) {
            send("Rasmni ko'rdim, lekin tahlil matnini tuza olmadim.")
        }
    }

    fun streamTelegramAudioReply(
        senderName: String,
        chatTitle: String,
        isGroupChat: Boolean,
        audioBytes: ByteArray,
        audioMimeType: String,
        captionPrompt: String,
        chatHistory: List<Pair<String, String>>,
        botPersonaPrompt: String,
        languageCode: String = "uz",
    ): Flow<String> = channelFlow {
        val includeSources = webSearchClient.userRequestedSources(captionPrompt)
        val sysPrompt = buildString {
            appendLine("You are a smart voice-capable AI assistant replying inside Telegram.")
            appendLine("Today's date: ${currentIsoDate()}.")
            if (isGroupChat) {
                appendLine("Context: Telegram group '$chatTitle', replying to '$senderName'.")
            } else {
                appendLine("Context: 1-on-1 Telegram chat with '$senderName'.")
            }
            if (botPersonaPrompt.isNotBlank()) {
                appendLine("\nPersona & instructions:\n${botPersonaPrompt.trim()}")
            }
            appendLine(
                buildString {
                    appendLine("\nRules:")
                    appendLine("- Listen carefully to the user's voice/audio message (Uzbek, Russian, or English) and answer directly in the same language.")
                    appendLine("- If the user asks a factual question in the voice message, use Google Search prioritizing official sources (.gov.uz, .edu.uz, lex.uz, uzbmb.uz, .uz official sites) and never guess numbers.")
                    appendLine("- Do NOT add URLs or a 'Manbalar:' section unless the speaker explicitly asks for links or sources.")
                    append("- Use clean plain-text formatting for Telegram.")
                }
            )
        }

        val voicePrimary = createTelegramModel(FLASH_MODEL, ThinkingLevel.MINIMAL, sysPrompt, enableGoogleSearch = true)
        val voiceFallback = createTelegramModel(FALLBACK_MODEL, ThinkingLevel.MINIMAL, sysPrompt, enableGoogleSearch = true)
        val noSearchVoiceFallback = createTelegramModel(FALLBACK_MODEL, ThinkingLevel.MINIMAL, sysPrompt, enableGoogleSearch = false)

        val userTask = captionPrompt.trim().ifBlank {
            "Foydalanuvchi ($senderName) ovozli xabar yubordi. Ovozda aytilgan gapni tushunib, unga to'g'ridan-to'g'ri, aniq va samimiy javob bering."
        }
        val promptContent = content("user") {
            inlineData(audioBytes, audioMimeType.ifBlank { "audio/ogg" })
            text(userTask)
        }

        val historyContents = chatHistory.takeLast(6).map { (role, text) ->
            content(if (role == "model") "model" else "user") {
                text(text.take(1500))
            }
        }

        val finalReply = collectStreamWithFastFailover(
            primary = voicePrimary,
            fallback = voiceFallback,
            historyContents = historyContents,
            promptContent = promptContent,
            firstTokenTimeoutMs = 9_000L,
            noSearchFallback = noSearchVoiceFallback,
            includeSources = includeSources,
            onAccumulatedText = { partial -> send(partial) },
        )
        if (finalReply.isBlank()) {
            send("Ovozli xabarni eshitdim, lekin javob tuza olmadim. Iltimos, qayta yuborib ko'ring.")
        }
    }

    suspend fun generateTelegramImage(
        prompt: String,
        inputImageBytes: ByteArray? = null,
    ): ByteArray {
        val cleanPrompt = prompt.trim().ifBlank { "A vivid, detailed artistic illustration" }
        val imageModel = Firebase.ai.generativeModel(
            modelName = IMAGE_GEN_MODEL,
            generationConfig = generationConfig {
                responseModalities = listOf(ResponseModality.IMAGE)
            },
        )
        var refreshedAppCheck = false
        while (true) {
            try {
                val bitmap = withTimeout(IMAGE_GEN_TIMEOUT_MS) {
                    val response = if (inputImageBytes != null && inputImageBytes.isNotEmpty()) {
                        val sourceBitmap = decodeScaledBitmap(inputImageBytes, maxDim = 1536)
                            ?: throw IllegalStateException("Kiruvchi rasmni o'qib bo'lmadi.")
                        imageModel.generateContent(
                            content {
                                image(sourceBitmap)
                                text(cleanPrompt)
                            }
                        )
                    } else {
                        imageModel.generateContent(cleanPrompt)
                    }
                    response.candidates.firstOrNull()
                        ?.content?.parts?.filterIsInstance<ImagePart>()
                        ?.firstOrNull()?.image
                } ?: throw IllegalStateException("AI model rasm qaytarmadi. Promptni boshqacha yozib ko'ring.")

                val out = ByteArrayOutputStream()
                bitmap.compress(Bitmap.CompressFormat.JPEG, 92, out)
                return out.toByteArray()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (isAppCheckFailure(e) && !refreshedAppCheck) {
                    refreshedAppCheck = true
                    if (forceRefreshAppCheckToken()) continue
                }
                throw wrapAiFailureIfNeeded(e)
            }
        }
    }

    fun streamTelegramVideoReply(
        senderName: String,
        chatTitle: String,
        isGroupChat: Boolean,
        videoBytes: ByteArray,
        videoMimeType: String,
        captionPrompt: String,
        chatHistory: List<Pair<String, String>>,
        botPersonaPrompt: String,
        languageCode: String = "uz",
    ): Flow<String> = channelFlow {
        val includeSources = webSearchClient.userRequestedSources(captionPrompt)
        val sysPrompt = buildString {
            appendLine("You are a smart multimodal AI assistant analyzing videos and video messages sent in Telegram.")
            appendLine("Today's date: ${currentIsoDate()}.")
            if (isGroupChat) {
                appendLine("Context: Telegram group '$chatTitle', user '$senderName'.")
            } else {
                appendLine("Context: 1-on-1 Telegram chat with '$senderName'.")
            }
            if (botPersonaPrompt.isNotBlank()) {
                appendLine("\nPersona & instructions:\n${botPersonaPrompt.trim()}")
            }
            appendLine(
                buildString {
                    appendLine("\nRules:")
                    appendLine("- Watch and listen to the entire video carefully: describe visual scenes, actions, objects, people, visible on-screen text, and spoken words/audio accurately.")
                    appendLine("- If the user asked a specific question or request in the caption or spoken in the video, answer it directly.")
                    appendLine("- Respond in the user's language (default ${languageDisplayName(languageCode)}) using clean Telegram plain text (`•` bullets, no `**` or `##`).")
                    append("- Do NOT include website URLs or 'Manbalar:' links unless the user explicitly asks for sources.")
                }
            )
        }

        val videoPrimary = createTelegramModel(FLASH_MODEL, ThinkingLevel.LOW, sysPrompt)
        val videoFallback = createTelegramModel(FALLBACK_MODEL, ThinkingLevel.MINIMAL, sysPrompt)

        val userTask = captionPrompt.trim().ifBlank {
            "Foydalanuvchi ($senderName) video yubordi. Videodagi voqealar, ko'rinishlar, matnlar va gapirilgan so'zlarni tahlil qilib aniq tushuntirib ber."
        }
        val safeMime = videoMimeType.takeIf { it.startsWith("video/") } ?: "video/mp4"
        val promptContent = content("user") {
            inlineData(videoBytes, safeMime)
            text(userTask)
        }

        val historyContents = chatHistory.takeLast(4).map { (role, text) ->
            content(if (role == "model") "model" else "user") {
                text(text.take(1500))
            }
        }

        val finalReply = collectStreamWithFastFailover(
            primary = videoPrimary,
            fallback = videoFallback,
            historyContents = historyContents,
            promptContent = promptContent,
            firstTokenTimeoutMs = 24_000L,
            includeSources = includeSources,
            onAccumulatedText = { partial -> send(partial) },
        )
        if (finalReply.isBlank()) {
            send("Videoni ko'rdim, lekin tahlil matnini tuza olmadim. Qisqaroq video yuborib ko'ring.")
        }
    }

    private fun extractReadableDocumentText(bytes: ByteArray, mimeType: String): String {
        val isZipHeader = bytes.size >= 4 &&
            bytes[0] == 0x50.toByte() && bytes[1] == 0x4B.toByte() &&
            bytes[2] == 0x03.toByte() && bytes[3] == 0x04.toByte()
        if (isZipHeader || "officedocument" in mimeType.lowercase()) {
            val extracted = extractTextFromOoxmlZip(bytes)
            if (extracted.isNotBlank()) return extracted
        }
        val raw = String(bytes, Charsets.UTF_8)
        val controlCount = raw.take(1000).count { it.code < 9 || (it.code in 14..31) }
        return if (controlCount > 40) "" else raw
    }

    private fun extractTextFromOoxmlZip(bytes: ByteArray): String {
        return runCatching {
            val sb = StringBuilder()
            ZipInputStream(ByteArrayInputStream(bytes)).use { zis ->
                var entry = zis.nextEntry
                while (entry != null) {
                    val name = entry.name.lowercase()
                    val isXmlContent = !entry.isDirectory && (
                        name == "word/document.xml" ||
                            (name.startsWith("ppt/slides/slide") && name.endsWith(".xml")) ||
                            name == "xl/sharedstrings.xml" ||
                            (name.startsWith("xl/worksheets/sheet") && name.endsWith(".xml"))
                        )
                    if (isXmlContent) {
                        val xml = zis.readBytes().toString(Charsets.UTF_8)
                        val plain = xml
                            .replace(Regex("</w:p>|</a:p>|</si>|</row>"), "\n")
                            .replace(Regex("<[^>]+>"), " ")
                            .replace("&amp;", "&")
                            .replace("&lt;", "<")
                            .replace("&gt;", ">")
                            .replace("&quot;", "\"")
                            .replace("&apos;", "'")
                            .replace(Regex("[ \\t]+"), " ")
                            .replace(Regex("\\n{3,}"), "\n\n")
                            .trim()
                        if (plain.isNotBlank()) {
                            if (sb.isNotEmpty()) sb.append("\n\n")
                            sb.append(plain)
                        }
                    }
                    if (sb.length >= 42_000) break
                    entry = zis.nextEntry
                }
            }
            sb.toString().trim()
        }.getOrDefault("")
    }

    private fun decodeScaledBitmap(bytes: ByteArray, maxDim: Int): Bitmap? {
        val boundsOpts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, boundsOpts)
        var sampleSize = 1
        while (boundsOpts.outWidth / sampleSize > maxDim || boundsOpts.outHeight / sampleSize > maxDim) {
            sampleSize *= 2
        }
        val decodeOpts = BitmapFactory.Options().apply { inSampleSize = sampleSize }
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, decodeOpts)
    }
}
