package com.example.data.repository

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit

class TelegramBotAuthException(message: String) : IOException(message)
class TelegramBotConflictException(message: String) : IOException(message)

data class TelegramBotInfo(
    val id: Long,
    val firstName: String,
    val username: String,
    val canReadAllGroupMessages: Boolean,
)

data class TelegramUpdateItem(
    val updateId: Long,
    val chatId: Long,
    val chatTitle: String,
    val chatType: String, // "private", "group", "supergroup"
    val messageId: Long,
    val senderId: Long,
    val senderName: String,
    val senderUsername: String?,
    val text: String,
    val isGroupChat: Boolean,
    val timestampSec: Long,
)

data class TelegramUpdatesBatch(
    val messages: List<TelegramUpdateItem>,
    val nextOffset: Long,
)

class TelegramBotApiClient(
    private val httpClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(35, TimeUnit.SECONDS)
        .writeTimeout(15, TimeUnit.SECONDS)
        .build(),
) {

    private fun baseUrl(botToken: String, method: String): String {
        val cleanToken = botToken.trim()
        require(cleanToken.contains(":")) { "Bot tokeni noto'g'ri formatda (Masalan: 123456:ABC...)." }
        return "https://api.telegram.org/bot$cleanToken/$method"
    }

    private fun executeGet(url: String): JSONObject {
        val req = Request.Builder().url(url).get().build()
        httpClient.newCall(req).execute().use { response ->
            val raw = response.body?.string().orEmpty()
            return parseTelegramResponse(response.code, raw)
        }
    }

    private fun executePostJson(url: String, payload: JSONObject): JSONObject {
        val reqBody = payload.toString().toRequestBody("application/json; charset=utf-8".toMediaType())
        val req = Request.Builder().url(url).post(reqBody).build()
        httpClient.newCall(req).execute().use { response ->
            val raw = response.body?.string().orEmpty()
            return parseTelegramResponse(response.code, raw)
        }
    }

    private fun parseTelegramResponse(code: Int, rawBody: String): JSONObject {
        val json = runCatching { JSONObject(rawBody) }.getOrNull()
        val ok = json?.optBoolean("ok", false) ?: false
        val desc = json?.optString("description")?.takeIf { it.isNotBlank() } ?: "HTTP $code"
        if (code == 401 || code == 404) {
            throw TelegramBotAuthException("Telegram bot tokeni noto'g'ri yoki o'chirilgan ($desc).")
        }
        if (code == 409) {
            throw TelegramBotConflictException("Bot boshqa joyda ham ishlamoqda ($desc).")
        }
        if (code !in 200..299 || !ok) {
            throw IOException("Telegram API xatoligi: $desc")
        }
        return json ?: throw IOException("Telegram API bo'sh javob qaytardi.")
    }

    suspend fun getMe(botToken: String): TelegramBotInfo = withContext(Dispatchers.IO) {
        val root = executeGet(baseUrl(botToken, "getMe"))
        val res = root.optJSONObject("result") ?: throw IOException("Bot ma'lumotlari topilmadi.")
        TelegramBotInfo(
            id = res.optLong("id", 0L),
            firstName = res.optString("first_name", "Telegram Bot"),
            username = res.optString("username", ""),
            canReadAllGroupMessages = res.optBoolean("can_read_all_group_messages", false),
        )
    }

    suspend fun deleteWebhook(botToken: String, dropPendingUpdates: Boolean = false) = withContext(Dispatchers.IO) {
        val payload = JSONObject().apply {
            put("drop_pending_updates", dropPendingUpdates)
        }
        executePostJson(baseUrl(botToken, "deleteWebhook"), payload)
    }

    suspend fun getUpdates(
        botToken: String,
        offset: Long,
        timeoutSeconds: Int = 20,
    ): TelegramUpdatesBatch = withContext(Dispatchers.IO) {
        val allowedUpdates = JSONArray()
            .put("message")
            .toString()

        val url = baseUrl(botToken, "getUpdates")
            .toHttpUrl()
            .newBuilder()
            .addQueryParameter("offset", offset.toString())
            .addQueryParameter("timeout", timeoutSeconds.coerceIn(1, 25).toString())
            .addQueryParameter("allowed_updates", allowedUpdates)
            .build()
            .toString()

        val root = executeGet(url)
        val arr = root.optJSONArray("result") ?: return@withContext TelegramUpdatesBatch(
            messages = emptyList(),
            nextOffset = offset,
        )

        var maxUpdateId = offset - 1
        val messages = mutableListOf<TelegramUpdateItem>()

        for (i in 0 until arr.length()) {
            val upd = arr.optJSONObject(i) ?: continue
            val updateId = upd.optLong("update_id", -1L)
            if (updateId >= 0 && updateId > maxUpdateId) {
                maxUpdateId = updateId
            }

            val msg = upd.optJSONObject("message") ?: continue
            val fromObj = msg.optJSONObject("from") ?: continue
            if (fromObj.optBoolean("is_bot", false)) continue

            val chatObj = msg.optJSONObject("chat") ?: continue
            val chatId = chatObj.optLong("id", 0L)
            if (chatId == 0L) continue
            val chatType = chatObj.optString("type", "private").ifBlank { "private" }
            if (chatType == "channel") continue

            val text = msg.optString("text").takeIf { it.isNotBlank() }
                ?: msg.optString("caption").takeIf { it.isNotBlank() }
                ?: continue

            val firstName = fromObj.optString("first_name", "").trim()
            val lastName = fromObj.optString("last_name", "").trim()
            val senderName = listOf(firstName, lastName).filter { it.isNotBlank() }.joinToString(" ")
                .ifBlank { fromObj.optString("username").takeIf { it.isNotBlank() } ?: "Telegram foydalanuvchi" }

            val isGroup = chatType == "group" || chatType == "supergroup"
            val chatTitle = if (isGroup) {
                chatObj.optString("title", "").trim().ifBlank { "Telegram guruh ($chatId)" }
            } else {
                senderName
            }

            messages.add(
                TelegramUpdateItem(
                    updateId = updateId,
                    chatId = chatId,
                    chatTitle = chatTitle,
                    chatType = chatType,
                    messageId = msg.optLong("message_id", 0L),
                    senderId = fromObj.optLong("id", 0L),
                    senderName = senderName,
                    senderUsername = fromObj.optString("username").takeIf { it.isNotBlank() },
                    text = text.trim(),
                    isGroupChat = isGroup,
                    timestampSec = msg.optLong("date", System.currentTimeMillis() / 1000L),
                )
            )
        }

        val nextOffset = if (maxUpdateId >= offset) maxUpdateId + 1 else offset
        TelegramUpdatesBatch(
            messages = messages,
            nextOffset = nextOffset,
        )
    }

    suspend fun sendChatAction(
        botToken: String,
        chatId: Long,
        action: String = "typing",
    ) = withContext(Dispatchers.IO) {
        runCatching {
            val payload = JSONObject().apply {
                put("chat_id", chatId)
                put("action", action)
            }
            executePostJson(baseUrl(botToken, "sendChatAction"), payload)
        }
    }

    suspend fun sendMessage(
        botToken: String,
        chatId: Long,
        text: String,
        replyToMessageId: Long? = null,
    ) = withContext(Dispatchers.IO) {
        val cleanText = text.trim().ifBlank { return@withContext }
        val chunks = cleanText.chunked(3900)
        chunks.forEachIndexed { idx, chunk ->
            val payload = JSONObject().apply {
                put("chat_id", chatId)
                put("text", chunk)
                if (idx == 0 && replyToMessageId != null && replyToMessageId > 0L) {
                    put("reply_parameters", JSONObject().apply { put("message_id", replyToMessageId) })
                }
            }
            try {
                executePostJson(baseUrl(botToken, "sendMessage"), payload)
            } catch (e: IOException) {
                if (payload.has("reply_parameters")) {
                    payload.remove("reply_parameters")
                    executePostJson(baseUrl(botToken, "sendMessage"), payload)
                } else {
                    throw e
                }
            }
        }
    }
}
