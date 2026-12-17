package com.example.data.ai

import android.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.withContext
import okhttp3.ConnectionPool
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit

/**
 * Streaming OpenAI-compatible Chat Completions client supporting OpenAI ChatGPT,
 * Groq, OpenRouter, or any OpenAI-compatible endpoint (modeled after bot.py).
 */
class OpenAiCompatibleClient(
    private val httpClient: OkHttpClient = OkHttpClient.Builder()
        .connectionPool(ConnectionPool(8, 5, TimeUnit.MINUTES))
        .retryOnConnectionFailure(true)
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(24, TimeUnit.SECONDS)
        .writeTimeout(15, TimeUnit.SECONDS)
        .build(),
    private val webSearchClient: WebSearchGroundingClient = WebSearchGroundingClient(),
) {
    fun streamChatCompletion(
        apiKey: String,
        baseUrl: String,
        model: String,
        systemPrompt: String,
        chatHistory: List<Pair<String, String>>,
        userText: String,
        imageBytes: ByteArray? = null,
        imageMimeType: String? = null,
        temperature: Double = 0.25,
        maxTokens: Int = 1600,
        enableWebSearch: Boolean = true,
    ): Flow<String> = channelFlow {
        val cleanKey = apiKey.trim()
        require(cleanKey.isNotBlank() && !cleanKey.startsWith("REPLACE")) {
            "Tanlangan AI xizmati uchun API kalit kiritilmagan."
        }
        val cleanBase = baseUrl.trim().trimEnd('/').ifBlank { "https://api.openai.com/v1" }
        val cleanModel = model.trim().ifBlank { "gpt-4o-mini" }

        val searchReport = if (imageBytes == null && enableWebSearch && webSearchClient.needsWebSearch(userText)) {
            webSearchClient.searchWeb(userText)
        } else {
            WebSearchReport(userText, emptyList())
        }
        val groundedUserText = if (searchReport.isNotEmpty) {
            "${webSearchClient.formatPromptContext(searchReport)}\n\nFoydalanuvchi savoli: ${userText.take(3000)}"
        } else {
            userText.take(3500)
        }

        val messagesJson = JSONArray().apply {
            if (systemPrompt.isNotBlank()) {
                put(
                    JSONObject().apply {
                        put("role", "system")
                        put("content", systemPrompt.trim())
                    }
                )
            }
            chatHistory.takeLast(10).forEach { (role, text) ->
                val openAiRole = if (role == "model" || role == "assistant") "assistant" else "user"
                put(
                    JSONObject().apply {
                        put("role", openAiRole)
                        put("content", text.take(1800))
                    }
                )
            }
            if (imageBytes != null && imageBytes.isNotEmpty()) {
                val mime = imageMimeType?.takeIf { it.startsWith("image/") } ?: "image/jpeg"
                val b64 = Base64.encodeToString(imageBytes, Base64.NO_WRAP)
                val contentParts = JSONArray().apply {
                    put(
                        JSONObject().apply {
                            put("type", "text")
                            put("text", userText.ifBlank { "Ushbu rasmni batafsil tahlil qilib tushuntirib ber." })
                        }
                    )
                    put(
                        JSONObject().apply {
                            put("type", "image_url")
                            put(
                                "image_url",
                                JSONObject().apply {
                                    put("url", "data:$mime;base64,$b64")
                                }
                            )
                        }
                    )
                }
                put(
                    JSONObject().apply {
                        put("role", "user")
                        put("content", contentParts)
                    }
                )
            } else {
                put(
                    JSONObject().apply {
                        put("role", "user")
                        put("content", groundedUserText)
                    }
                )
            }
        }

        val payload = JSONObject().apply {
            put("model", cleanModel)
            put("messages", messagesJson)
            put("temperature", temperature)
            put("max_tokens", maxTokens)
            put("stream", true)
        }

        val req = Request.Builder()
            .url("$cleanBase/chat/completions")
            .addHeader("Authorization", "Bearer $cleanKey")
            .addHeader("Content-Type", "application/json")
            .addHeader("Accept", "text/event-stream")
            .post(payload.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))
            .build()

        withContext(Dispatchers.IO) {
            httpClient.newCall(req).execute().use { response ->
                if (!response.isSuccessful) {
                    val errBody = response.body?.string().orEmpty()
                    val parsedMsg = runCatching {
                        JSONObject(errBody).optJSONObject("error")?.optString("message")
                    }.getOrNull()?.takeIf { it.isNotBlank() }
                    throw IOException(parsedMsg ?: "AI API xatoligi (HTTP ${response.code})")
                }

                val source = response.body?.source()
                    ?: throw IOException("AI serveridan bo'sh javob keldi.")

                val accumulated = StringBuilder()
                while (!source.exhausted()) {
                    val line = source.readUtf8Line() ?: break
                    if (!line.startsWith("data:")) continue
                    val dataStr = line.removePrefix("data:").trim()
                    if (dataStr == "[DONE]" || dataStr.isBlank()) {
                        if (dataStr == "[DONE]") break
                        continue
                    }

                    val chunkObj = runCatching { JSONObject(dataStr) }.getOrNull() ?: continue
                    val choices = chunkObj.optJSONArray("choices") ?: continue
                    if (choices.length() == 0) continue
                    val deltaObj = choices.optJSONObject(0)?.optJSONObject("delta") ?: continue
                    val deltaText = deltaObj.optString("content", "")
                    if (deltaText.isNotEmpty()) {
                        accumulated.append(deltaText)
                        send(accumulated.toString())
                    }
                }
                if (accumulated.isBlank()) {
                    throw IOException("AI model bo'sh javob qaytardi.")
                }
                if (searchReport.isNotEmpty && searchReport.userAskedForSources && "http" !in accumulated.toString()) {
                    accumulated.append(webSearchClient.formatSourcesFooter(searchReport))
                    send(accumulated.toString())
                }
            }
        }
    }

    /**
     * Transcribes Telegram voice/audio files using Groq (`whisper-large-v3-turbo`) or OpenAI (`whisper-1`).
     */
    suspend fun transcribeAudio(
        apiKey: String,
        baseUrl: String,
        audioBytes: ByteArray,
        mimeType: String,
    ): String = withContext(Dispatchers.IO) {
        val cleanKey = apiKey.trim()
        require(cleanKey.isNotBlank() && !cleanKey.startsWith("REPLACE")) {
            "Ovozni matnga aylantirish uchun API kalit kiritilmagan."
        }
        val cleanBase = baseUrl.trim().trimEnd('/').ifBlank { "https://api.openai.com/v1" }
        val whisperModel = if ("groq.com" in cleanBase.lowercase()) {
            "whisper-large-v3-turbo"
        } else {
            "whisper-1"
        }
        val cleanMime = mimeType.ifBlank { "audio/ogg" }
        val ext = when {
            "ogg" in cleanMime -> "ogg"
            "mp4" in cleanMime || "m4a" in cleanMime -> "mp4"
            "wav" in cleanMime -> "wav"
            "webm" in cleanMime -> "webm"
            else -> "mp3"
        }

        val multipart = MultipartBody.Builder()
            .setType(MultipartBody.FORM)
            .addFormDataPart("model", whisperModel)
            .addFormDataPart(
                "file",
                "voice.$ext",
                audioBytes.toRequestBody(cleanMime.toMediaType()),
            )
            .build()

        val req = Request.Builder()
            .url("$cleanBase/audio/transcriptions")
            .addHeader("Authorization", "Bearer $cleanKey")
            .post(multipart)
            .build()

        httpClient.newCall(req).execute().use { resp ->
            val body = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) {
                val parsedMsg = runCatching {
                    JSONObject(body).optJSONObject("error")?.optString("message")
                }.getOrNull()?.takeIf { it.isNotBlank() }
                throw IOException(parsedMsg ?: "Ovozni tushunish xatoligi (HTTP ${resp.code})")
            }
            val text = runCatching { JSONObject(body).optString("text") }.getOrDefault("").trim()
            if (text.isBlank()) {
                throw IOException("Ovozli xabardan nutq aniqlanmadi.")
            }
            text
        }
    }

    /**
     * Streams native Gemini API (`streamGenerateContent?alt=sse`) using a user-supplied
     * Google AI Studio API key with Google Search grounding enabled (`google_search` tool).
     */
    fun streamGeminiNativeWithSearch(
        apiKey: String,
        baseUrl: String,
        model: String,
        systemPrompt: String,
        chatHistory: List<Pair<String, String>>,
        userText: String,
        imageBytes: ByteArray? = null,
        imageMimeType: String? = null,
        temperature: Double = 0.25,
        maxTokens: Int = 2000,
    ): Flow<String> = channelFlow {
        val cleanKey = apiKey.trim()
        require(cleanKey.isNotBlank() && !cleanKey.startsWith("REPLACE")) {
            "Gemini API kaliti kiritilmagan."
        }
        val rawBase = baseUrl.trim().trimEnd('/')
        val cleanBase = if ("googleapis.com" in rawBase.lowercase()) {
            rawBase
        } else {
            "https://generativelanguage.googleapis.com/v1beta"
        }
        val rawModel = model.trim().removePrefix("models/")
        val cleanModel = if (rawModel.lowercase().startsWith("gemini")) {
            rawModel
        } else {
            "gemini-3.5-flash-lite"
        }
        val includeSources = webSearchClient.userRequestedSources(userText)

        val contentsJson = JSONArray()
        val normalizedHistory = chatHistory.takeLast(10)
            .dropWhile { (role, _) -> role == "model" || role == "assistant" }
        normalizedHistory.forEach { (role, text) ->
            val geminiRole = if (role == "model" || role == "assistant") "model" else "user"
            val parts = JSONArray().apply {
                put(JSONObject().apply { put("text", text.take(1800)) })
            }
            contentsJson.put(
                JSONObject().apply {
                    put("role", geminiRole)
                    put("parts", parts)
                }
            )
        }

        val preloadedEduReport = if (imageBytes == null && (webSearchClient.isUzbekEducationQuery(userText) || webSearchClient.isCurrencyQuery(userText))) {
            runCatching { webSearchClient.searchLiveUtilityDirect(userText) }.getOrNull()
        } else {
            null
        }

        val currentParts = JSONArray().apply {
            val mime = imageMimeType?.takeIf {
                it.startsWith("image/") || it.startsWith("audio/") || it.startsWith("video/")
            } ?: "image/jpeg"
            val promptText = if (imageBytes != null && imageBytes.isNotEmpty()) {
                when {
                    mime.startsWith("video/") -> userText.ifBlank {
                        "Foydalanuvchi video yubordi. Videodagi tasvirlar, harakatlar, yozuvlar va ovozni tahlil qilib aniq tushuntirib bering."
                    }
                    mime.startsWith("audio/") -> userText.ifBlank {
                        "Ovozli xabarni tinglab, aytilgan fikr yoki savolga to'g'ridan-to'g'ri va aniq javob bering."
                    }
                    else -> userText.ifBlank { "Ushbu rasmni batafsil tahlil qilib tushuntirib ber." }
                }
            } else if (preloadedEduReport?.isNotEmpty == true) {
                "${webSearchClient.formatPromptContext(preloadedEduReport)}\n\nFoydalanuvchi savoli: ${userText.take(3000)}"
            } else {
                userText.take(3500)
            }
            put(JSONObject().apply { put("text", promptText) })
            if (imageBytes != null && imageBytes.isNotEmpty()) {
                val b64 = Base64.encodeToString(imageBytes, Base64.NO_WRAP)
                put(
                    JSONObject().apply {
                        put(
                            "inline_data",
                            JSONObject().apply {
                                put("mime_type", mime)
                                put("data", b64)
                            }
                        )
                    }
                )
            }
        }
        contentsJson.put(
            JSONObject().apply {
                put("role", "user")
                put("parts", currentParts)
            }
        )

        val isMediaOrSearch = imageBytes != null || webSearchClient.needsWebSearch(userText)
        val attemptPlan = buildList {
            if (isMediaOrSearch) {
                add(cleanModel to true)
                if (cleanModel != "gemini-3.5-flash-lite") {
                    add("gemini-3.5-flash-lite" to true)
                }
                add("gemini-3.5-flash-lite" to false)
            } else {
                add("gemini-3.5-flash-lite" to false)
                if (cleanModel != "gemini-3.5-flash-lite") {
                    add(cleanModel to false)
                }
            }
        }

        withContext(Dispatchers.IO) {
            var lastFailure: IOException? = null
            var succeeded = false
            var fallbackWebReport: WebSearchReport? = null

            for ((targetModel, useSearch) in attemptPlan) {
                if (!useSearch && imageBytes == null && fallbackWebReport == null && webSearchClient.needsWebSearch(userText)) {
                    fallbackWebReport = webSearchClient.searchWeb(userText)
                }
                val activeContentsJson = if (!useSearch && fallbackWebReport?.isNotEmpty == true) {
                    val cloned = JSONArray(contentsJson.toString())
                    val lastIdx = cloned.length() - 1
                    if (lastIdx >= 0) {
                        val lastUserObj = cloned.getJSONObject(lastIdx)
                        val parts = lastUserObj.getJSONArray("parts")
                        if (parts.length() > 0) {
                            parts.getJSONObject(0).put(
                                "text",
                                "${webSearchClient.formatPromptContext(fallbackWebReport)}\n\nFoydalanuvchi savoli: ${userText.take(3000)}",
                            )
                        }
                    }
                    cloned
                } else {
                    contentsJson
                }

                val payload = JSONObject().apply {
                    if (systemPrompt.isNotBlank()) {
                        put(
                            "system_instruction",
                            JSONObject().apply {
                                put(
                                    "parts",
                                    JSONArray().apply {
                                        put(JSONObject().apply { put("text", systemPrompt.trim()) })
                                    }
                                )
                            }
                        )
                    }
                    put("contents", activeContentsJson)
                    if (useSearch) {
                        put(
                            "tools",
                            JSONArray().apply {
                                put(JSONObject().apply { put("google_search", JSONObject()) })
                            }
                        )
                    }
                    put(
                        "generationConfig",
                        JSONObject().apply {
                            put("temperature", temperature)
                            put("maxOutputTokens", maxTokens)
                        }
                    )
                }

                val req = Request.Builder()
                    .url("$cleanBase/models/$targetModel:streamGenerateContent?alt=sse")
                    .addHeader("x-goog-api-key", cleanKey)
                    .addHeader("Content-Type", "application/json")
                    .addHeader("Accept", "text/event-stream")
                    .post(payload.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))
                    .build()

                try {
                    httpClient.newCall(req).execute().use { response ->
                        if (!response.isSuccessful) {
                            val errBody = response.body?.string().orEmpty()
                            val parsedMsg = runCatching {
                                JSONObject(errBody).optJSONObject("error")?.optString("message")
                            }.getOrNull()?.takeIf { it.isNotBlank() }
                            val rawErr = parsedMsg ?: "Gemini API xatoligi (HTTP ${response.code})"
                            val retryableStatus = response.code == 429 || response.code == 404 ||
                                response.code >= 500 || (response.code == 400 && useSearch)
                            if (retryableStatus) {
                                lastFailure = GeminiHttpFailure(response.code, rawErr)
                                return@use
                            }
                            throw IOException(rawErr)
                        }

                        val source = response.body?.source()
                            ?: throw IOException("Gemini serveridan bo'sh javob keldi.")

                        val accumulated = StringBuilder()
                        val sources = LinkedHashMap<String, String>()
                        while (!source.exhausted()) {
                            val line = source.readUtf8Line() ?: break
                            if (!line.startsWith("data:")) continue
                            val dataStr = line.removePrefix("data:").trim()
                            if (dataStr == "[DONE]" || dataStr.isBlank()) {
                                if (dataStr == "[DONE]") break
                                continue
                            }

                            val chunkObj = runCatching { JSONObject(dataStr) }.getOrNull() ?: continue
                            val candidates = chunkObj.optJSONArray("candidates") ?: continue
                            if (candidates.length() == 0) continue
                            val cand = candidates.optJSONObject(0) ?: continue

                            val parts = cand.optJSONObject("content")?.optJSONArray("parts")
                            if (parts != null) {
                                for (i in 0 until parts.length()) {
                                    val part = parts.optJSONObject(i) ?: continue
                                    if (part.optBoolean("thought", false)) continue
                                    val deltaText = part.optString("text", "")
                                    if (deltaText.isNotEmpty()) {
                                        accumulated.append(deltaText)
                                        send(accumulated.toString())
                                    }
                                }
                            }

                            val chunks = cand.optJSONObject("groundingMetadata")?.optJSONArray("groundingChunks")
                            if (chunks != null) {
                                for (i in 0 until chunks.length()) {
                                    val web = chunks.optJSONObject(i)?.optJSONObject("web") ?: continue
                                    val uri = web.optString("uri").trim()
                                    if (uri.startsWith("http")) {
                                        val title = web.optString("title").trim()
                                            .ifBlank { uri.removePrefix("https://").removePrefix("http://").substringBefore("/") }
                                        sources.putIfAbsent(uri, title)
                                    }
                                }
                            }
                        }
                        if (accumulated.isBlank()) {
                            throw IOException("Gemini API bo'sh javob qaytardi.")
                        }
                        if (includeSources && sources.isNotEmpty() && "http" !in accumulated.toString()) {
                            accumulated.append("\n\n🔎 Rasmiy manbalar:")
                            sources.entries.take(4).forEach { (uri, title) ->
                                accumulated.append("\n• $title — $uri")
                            }
                            send(accumulated.toString())
                        } else if (includeSources && !useSearch && fallbackWebReport?.isNotEmpty == true && "http" !in accumulated.toString()) {
                            accumulated.append(webSearchClient.formatSourcesFooter(fallbackWebReport))
                            send(accumulated.toString())
                        }
                        succeeded = true
                    }
                } catch (e: GeminiHttpFailure) {
                    lastFailure = e
                }
                if (succeeded) break
            }

            if (!succeeded) {
                val failure = lastFailure
                if (failure is GeminiHttpFailure && failure.code == 429) {
                    throw IOException(
                        "Gemini API bepul kvotasi (limiti) tugagan. Yangi Google Cloud loyihasidan API kalit oling, billing ulang yoki TG Bot → AI Modeli bo'limida 'Groq (Eng tez)' (console.groq.com — bepul va katta limit) ni tanlang."
                    )
                }
                throw failure ?: IOException("Gemini API javob qaytarmadi.")
            }
        }
    }

    suspend fun generateImageGeminiNative(
        apiKey: String,
        baseUrl: String,
        prompt: String,
        inputImageBytes: ByteArray? = null,
        inputImageMimeType: String? = null,
    ): Pair<ByteArray, String> = withContext(Dispatchers.IO) {
        val cleanKey = apiKey.trim()
        require(cleanKey.isNotBlank() && !cleanKey.startsWith("REPLACE")) {
            "Gemini API kaliti kiritilmagan."
        }
        val rawBase = baseUrl.trim().trimEnd('/')
        val cleanBase = if ("googleapis.com" in rawBase.lowercase()) {
            rawBase
        } else {
            "https://generativelanguage.googleapis.com/v1beta"
        }

        val parts = JSONArray().apply {
            if (inputImageBytes != null && inputImageBytes.isNotEmpty()) {
                val b64 = Base64.encodeToString(inputImageBytes, Base64.NO_WRAP)
                put(
                    JSONObject().apply {
                        put(
                            "inline_data",
                            JSONObject().apply {
                                put("mime_type", inputImageMimeType?.ifBlank { "image/jpeg" } ?: "image/jpeg")
                                put("data", b64)
                            }
                        )
                    }
                )
            }
            put(JSONObject().apply { put("text", prompt.trim()) })
        }

        val payload = JSONObject().apply {
            put(
                "contents",
                JSONArray().apply {
                    put(
                        JSONObject().apply {
                            put("role", "user")
                            put("parts", parts)
                        }
                    )
                }
            )
            put(
                "generationConfig",
                JSONObject().apply {
                    put("responseModalities", JSONArray().put("IMAGE"))
                }
            )
        }

        val imageClient = httpClient.newBuilder()
            .readTimeout(65, TimeUnit.SECONDS)
            .build()

        val req = Request.Builder()
            .url("$cleanBase/models/gemini-nano-banana-2.1:generateContent")
            .addHeader("x-goog-api-key", cleanKey)
            .addHeader("Content-Type", "application/json")
            .post(payload.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))
            .build()

        imageClient.newCall(req).execute().use { resp ->
            val raw = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) {
                val parsedMsg = runCatching {
                    JSONObject(raw).optJSONObject("error")?.optString("message")
                }.getOrNull()?.takeIf { it.isNotBlank() }
                throw IOException(parsedMsg ?: "Rasm generatsiya xatoligi (HTTP ${resp.code})")
            }
            val root = JSONObject(raw)
            val respParts = root.optJSONArray("candidates")
                ?.optJSONObject(0)
                ?.optJSONObject("content")
                ?.optJSONArray("parts")
                ?: throw IOException("Gemini rasm javobi bo'sh keldi.")
            for (i in 0 until respParts.length()) {
                val p = respParts.optJSONObject(i) ?: continue
                val inline = p.optJSONObject("inlineData") ?: p.optJSONObject("inline_data") ?: continue
                val b64 = inline.optString("data")
                if (b64.isNotBlank()) {
                    val mime = inline.optString("mimeType").ifBlank {
                        inline.optString("mime_type").ifBlank { "image/png" }
                    }
                    return@withContext Base64.decode(b64, Base64.DEFAULT) to mime
                }
            }
            throw IOException("AI model rasm ma'lumotini qaytarmadi.")
        }
    }

    suspend fun generateImageOpenAi(
        apiKey: String,
        baseUrl: String,
        prompt: String,
    ): Pair<ByteArray, String> = withContext(Dispatchers.IO) {
        val cleanKey = apiKey.trim()
        require(cleanKey.isNotBlank() && !cleanKey.startsWith("REPLACE")) {
            "API kaliti kiritilmagan."
        }
        val cleanBase = baseUrl.trim().trimEnd('/').ifBlank { "https://api.openai.com/v1" }
        val imageClient = httpClient.newBuilder().readTimeout(65, TimeUnit.SECONDS).build()

        val payload = JSONObject().apply {
            put("model", "gpt-image-1")
            put("prompt", prompt.trim())
            put("n", 1)
            put("size", "1024x1024")
        }
        val req = Request.Builder()
            .url("$cleanBase/images/generations")
            .addHeader("Authorization", "Bearer $cleanKey")
            .addHeader("Content-Type", "application/json")
            .post(payload.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))
            .build()

        imageClient.newCall(req).execute().use { resp ->
            val raw = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) {
                val parsedMsg = runCatching {
                    JSONObject(raw).optJSONObject("error")?.optString("message")
                }.getOrNull()?.takeIf { it.isNotBlank() }
                throw IOException(parsedMsg ?: "Rasm generatsiya xatoligi (HTTP ${resp.code})")
            }
            val item = JSONObject(raw).optJSONArray("data")?.optJSONObject(0)
                ?: throw IOException("Rasm javobi bo'sh qaytdi.")
            val b64 = item.optString("b64_json")
            if (b64.isNotBlank()) {
                return@withContext Base64.decode(b64, Base64.DEFAULT) to "image/png"
            }
            val imgUrl = item.optString("url")
            if (imgUrl.startsWith("http")) {
                val dlReq = Request.Builder().url(imgUrl).get().build()
                imageClient.newCall(dlReq).execute().use { dlResp ->
                    if (!dlResp.isSuccessful) throw IOException("Yaratilgan rasmni yuklab bo'lmadi.")
                    val bytes = dlResp.body?.bytes() ?: throw IOException("Bo'sh rasm.")
                    return@withContext bytes to "image/png"
                }
            }
            throw IOException("Rasm URL yoki base64 topilmadi.")
        }
    }

    private class GeminiHttpFailure(val code: Int, message: String) : IOException(message)
}
