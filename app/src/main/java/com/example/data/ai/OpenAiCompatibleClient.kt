package com.example.data.ai

import android.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.withContext
import okhttp3.ConnectionPool
import okhttp3.MediaType.Companion.toMediaType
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
        .connectionPool(ConnectionPool(6, 5, TimeUnit.MINUTES))
        .retryOnConnectionFailure(true)
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .writeTimeout(20, TimeUnit.SECONDS)
        .build(),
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
        temperature: Double = 0.7,
        maxTokens: Int = 1000,
    ): Flow<String> = channelFlow {
        val cleanKey = apiKey.trim()
        require(cleanKey.isNotBlank() && !cleanKey.startsWith("REPLACE")) {
            "Tanlangan AI xizmati uchun API kalit kiritilmagan."
        }
        val cleanBase = baseUrl.trim().trimEnd('/').ifBlank { "https://api.openai.com/v1" }
        val cleanModel = model.trim().ifBlank { "gpt-4o-mini" }

        val messagesJson = JSONArray().apply {
            if (systemPrompt.isNotBlank()) {
                put(
                    JSONObject().apply {
                        put("role", "system")
                        put("content", systemPrompt.trim())
                    }
                )
            }
            chatHistory.takeLast(20).forEach { (role, text) ->
                val openAiRole = if (role == "model" || role == "assistant") "assistant" else "user"
                put(
                    JSONObject().apply {
                        put("role", openAiRole)
                        put("content", text.take(2500))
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
                        put("content", userText.take(3500))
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
            }
        }
    }
}
