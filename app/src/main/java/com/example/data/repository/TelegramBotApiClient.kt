package com.example.data.repository

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

class TelegramBotAuthException(message: String) : IOException(message)
class TelegramBotConflictException(message: String) : IOException(message)

data class TelegramBotInfo(
    val id: Long,
    val firstName: String,
    val username: String,
    val canReadAllGroupMessages: Boolean,
    val canConnectToBusiness: Boolean,
)

data class TelegramUpdateItem(
    val updateId: Long,
    val chatId: Long,
    val chatTitle: String,
    val chatType: String,
    val messageId: Long,
    val messageThreadId: Int?,
    val senderId: Long,
    val senderName: String,
    val senderUsername: String?,
    val text: String,
    val photoFileId: String?,
    val photoMimeType: String?,
    val businessConnectionId: String?,
    val isGroupChat: Boolean,
    val timestampSec: Long,
)

data class TelegramUpdatesBatch(
    val messages: List<TelegramUpdateItem>,
    val nextOffset: Long,
    val activeBusinessConnections: Int,
)

class TelegramBotApiClient(
    private val httpClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(45, TimeUnit.SECONDS)
        .writeTimeout(45, TimeUnit.SECONDS)
        .build(),
) {
    companion object {
        private const val GROUP_ANONYMOUS_BOT_ID = 1087968824L
        private const val MAX_TELEGRAM_IMAGE_BYTES = 15 * 1024 * 1024
    }

    private val businessConnectionOwners = ConcurrentHashMap<String, Long>()
    private val activeBusinessConnectionsSet = ConcurrentHashMap.newKeySet<String>()

    private fun baseUrl(botToken: String, method: String): String {
        val cleanToken = botToken.trim()
        require(cleanToken.contains(":")) { "Bot tokeni noto'g'ri formatda (Masalan: 123456:ABC...)." }
        return "https://api.telegram.org/bot$cleanToken/$method"
    }

    private fun fileDownloadUrl(botToken: String, filePath: String): String {
        val cleanToken = botToken.trim()
        return "https://api.telegram.org/file/bot$cleanToken/$filePath"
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
            canConnectToBusiness = res.optBoolean("can_connect_to_business", false),
        )
    }

    suspend fun deleteWebhook(botToken: String, dropPendingUpdates: Boolean = false) = withContext(Dispatchers.IO) {
        val payload = JSONObject().apply {
            put("drop_pending_updates", dropPendingUpdates)
        }
        executePostJson(baseUrl(botToken, "deleteWebhook"), payload)
    }

    suspend fun downloadTelegramFile(botToken: String, fileId: String): ByteArray = withContext(Dispatchers.IO) {
        val infoUrl = baseUrl(botToken, "getFile")
            .toHttpUrl()
            .newBuilder()
            .addQueryParameter("file_id", fileId)
            .build()
            .toString()
        val infoJson = executeGet(infoUrl)
        val filePath = infoJson.optJSONObject("result")?.optString("file_path")
            ?.takeIf { it.isNotBlank() }
            ?: throw IOException("Telegram rasm fayl yo'li topilmadi.")

        val req = Request.Builder().url(fileDownloadUrl(botToken, filePath)).get().build()
        httpClient.newCall(req).execute().use { response ->
            if (!response.isSuccessful) {
                throw IOException("Telegramdan rasmni yuklab bo'lmadi (HTTP ${response.code}).")
            }
            val body = response.body ?: throw IOException("Bo'sh rasm javobi.")
            val len = body.contentLength()
            if (len > MAX_TELEGRAM_IMAGE_BYTES) {
                throw IOException("Rasm hajmi juda katta (maksimal 15 MB).")
            }
            val bytes = body.bytes()
            if (bytes.size > MAX_TELEGRAM_IMAGE_BYTES) {
                throw IOException("Rasm hajmi 15 MB dan oshib ketdi.")
            }
            bytes
        }
    }

    suspend fun getUpdates(
        botToken: String,
        offset: Long,
        timeoutSeconds: Int = 20,
    ): TelegramUpdatesBatch = withContext(Dispatchers.IO) {
        val allowedUpdates = JSONArray()
            .put("message")
            .put("business_message")
            .put("business_connection")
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
            activeBusinessConnections = activeBusinessConnectionsSet.size,
        )

        var maxUpdateId = offset - 1
        val messages = mutableListOf<TelegramUpdateItem>()

        for (i in 0 until arr.length()) {
            val upd = arr.optJSONObject(i) ?: continue
            val updateId = upd.optLong("update_id", -1L)
            if (updateId >= 0 && updateId > maxUpdateId) {
                maxUpdateId = updateId
            }

            val bizConn = upd.optJSONObject("business_connection")
            if (bizConn != null) {
                val connId = bizConn.optString("id")
                val ownerId = bizConn.optJSONObject("user")?.optLong("id", 0L) ?: 0L
                val isEnabled = bizConn.optBoolean("is_enabled", true)
                if (connId.isNotBlank()) {
                    if (isEnabled) {
                        activeBusinessConnectionsSet.add(connId)
                        if (ownerId > 0L) businessConnectionOwners[connId] = ownerId
                    } else {
                        activeBusinessConnectionsSet.remove(connId)
                    }
                }
                continue
            }

            val bizMsg = upd.optJSONObject("business_message")
            val stdMsg = upd.optJSONObject("message")
            val msg = bizMsg ?: stdMsg ?: continue
            val businessConnectionId = msg.optString("business_connection_id").takeIf { it.isNotBlank() }
                ?: if (bizMsg != null) "business" else null
            if (businessConnectionId != null) {
                activeBusinessConnectionsSet.add(businessConnectionId)
            }

            if (msg.has("sender_business_bot")) continue
            val fromObj = msg.optJSONObject("from") ?: continue
            val senderId = fromObj.optLong("id", 0L)
            val isAnonGroupAdmin = senderId == GROUP_ANONYMOUS_BOT_ID
            // Skip real bots, but allow GroupAnonymousBot (human group admins posting anonymously)
            if (fromObj.optBoolean("is_bot", false) && !isAnonGroupAdmin) continue

            val chatObj = msg.optJSONObject("chat") ?: continue
            val chatId = chatObj.optLong("id", 0L)
            if (chatId == 0L) continue
            val chatType = chatObj.optString("type", "private").ifBlank { "private" }
            if (chatType == "channel") continue

            if (businessConnectionId != null) {
                val knownOwnerId = businessConnectionOwners[businessConnectionId]
                if ((knownOwnerId != null && senderId == knownOwnerId) || (chatType == "private" && senderId != chatId)) {
                    continue
                }
            }

            // Extract largest photo OR image document
            var photoFileId: String? = null
            var photoMimeType: String? = null
            val photosArr = msg.optJSONArray("photo")
            if (photosArr != null && photosArr.length() > 0) {
                val bestPhoto = photosArr.optJSONObject(photosArr.length() - 1)
                photoFileId = bestPhoto?.optString("file_id")?.takeIf { it.isNotBlank() }
                if (photoFileId != null) {
                    photoMimeType = "image/jpeg"
                }
            }
            if (photoFileId == null) {
                val docObj = msg.optJSONObject("document")
                val docMime = docObj?.optString("mime_type").orEmpty()
                if (docMime.startsWith("image/")) {
                    photoFileId = docObj?.optString("file_id")?.takeIf { it.isNotBlank() }
                    photoMimeType = docMime
                }
            }

            val rawText = msg.optString("text").takeIf { it.isNotBlank() }
                ?: msg.optString("caption").takeIf { it.isNotBlank() }
                ?: ""

            if (rawText.isBlank() && photoFileId == null) continue

            val firstName = fromObj.optString("first_name", "").trim()
            val lastName = fromObj.optString("last_name", "").trim()
            val senderChatTitle = msg.optJSONObject("sender_chat")?.optString("title")?.trim()
            val senderName = if (isAnonGroupAdmin && !senderChatTitle.isNullOrBlank()) {
                senderChatTitle
            } else {
                listOf(firstName, lastName).filter { it.isNotBlank() }.joinToString(" ")
                    .ifBlank { fromObj.optString("username").takeIf { it.isNotBlank() } ?: "Telegram foydalanuvchi" }
            }

            val isGroup = chatType == "group" || chatType == "supergroup"
            val chatTitle = if (isGroup) {
                chatObj.optString("title", "").trim().ifBlank { "Telegram guruh ($chatId)" }
            } else {
                senderName
            }
            val threadId = msg.optInt("message_thread_id", 0).takeIf { it > 0 }

            messages.add(
                TelegramUpdateItem(
                    updateId = updateId,
                    chatId = chatId,
                    chatTitle = chatTitle,
                    chatType = chatType,
                    messageId = msg.optLong("message_id", 0L),
                    messageThreadId = threadId,
                    senderId = senderId,
                    senderName = senderName,
                    senderUsername = fromObj.optString("username").takeIf { it.isNotBlank() },
                    text = rawText.trim(),
                    photoFileId = photoFileId,
                    photoMimeType = photoMimeType,
                    businessConnectionId = businessConnectionId,
                    isGroupChat = isGroup,
                    timestampSec = msg.optLong("date", System.currentTimeMillis() / 1000L),
                )
            )
        }

        val nextOffset = if (maxUpdateId >= offset) maxUpdateId + 1 else offset
        TelegramUpdatesBatch(
            messages = messages,
            nextOffset = nextOffset,
            activeBusinessConnections = activeBusinessConnectionsSet.size,
        )
    }

    suspend fun sendChatAction(
        botToken: String,
        chatId: Long,
        action: String = "typing",
        messageThreadId: Int? = null,
        businessConnectionId: String? = null,
    ) = withContext(Dispatchers.IO) {
        runCatching {
            val payload = JSONObject().apply {
                put("chat_id", chatId)
                put("action", action)
                if (messageThreadId != null && messageThreadId > 0) {
                    put("message_thread_id", messageThreadId)
                }
                if (!businessConnectionId.isNullOrBlank() && businessConnectionId != "business") {
                    put("business_connection_id", businessConnectionId)
                }
            }
            executePostJson(baseUrl(botToken, "sendChatAction"), payload)
        }
    }

    suspend fun sendMessage(
        botToken: String,
        chatId: Long,
        text: String,
        replyToMessageId: Long? = null,
        messageThreadId: Int? = null,
        businessConnectionId: String? = null,
    ) = withContext(Dispatchers.IO) {
        val cleanText = text.trim().ifBlank { return@withContext }
        val chunks = cleanText.chunked(3900)
        chunks.forEachIndexed { idx, chunk ->
            val payload = JSONObject().apply {
                put("chat_id", chatId)
                put("text", chunk)
                if (messageThreadId != null && messageThreadId > 0) {
                    put("message_thread_id", messageThreadId)
                }
                if (!businessConnectionId.isNullOrBlank() && businessConnectionId != "business") {
                    put("business_connection_id", businessConnectionId)
                }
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

    suspend fun sendDocument(
        botToken: String,
        chatId: Long,
        fileName: String,
        mimeType: String,
        bytes: ByteArray,
        caption: String? = null,
        replyToMessageId: Long? = null,
        messageThreadId: Int? = null,
        businessConnectionId: String? = null,
    ) = withContext(Dispatchers.IO) {
        fun buildAndExecute(includeReply: Boolean) {
            val mediaType = mimeType.toMediaTypeOrNull() ?: "application/octet-stream".toMediaType()
            val bodyBuilder = MultipartBody.Builder()
                .setType(MultipartBody.FORM)
                .addFormDataPart("chat_id", chatId.toString())
                .addFormDataPart("document", fileName, bytes.toRequestBody(mediaType))
            if (!caption.isNullOrBlank()) {
                bodyBuilder.addFormDataPart("caption", caption.take(1000))
            }
            if (messageThreadId != null && messageThreadId > 0) {
                bodyBuilder.addFormDataPart("message_thread_id", messageThreadId.toString())
            }
            if (!businessConnectionId.isNullOrBlank() && businessConnectionId != "business") {
                bodyBuilder.addFormDataPart("business_connection_id", businessConnectionId)
            }
            if (includeReply && replyToMessageId != null && replyToMessageId > 0L) {
                bodyBuilder.addFormDataPart(
                    "reply_parameters",
                    JSONObject().apply { put("message_id", replyToMessageId) }.toString(),
                )
            }
            val request = Request.Builder()
                .url(baseUrl(botToken, "sendDocument"))
                .post(bodyBuilder.build())
                .build()
            httpClient.newCall(request).execute().use { response ->
                val raw = response.body?.string().orEmpty()
                parseTelegramResponse(response.code, raw)
            }
        }

        try {
            buildAndExecute(includeReply = replyToMessageId != null && replyToMessageId > 0L)
        } catch (e: IOException) {
            if (replyToMessageId != null && replyToMessageId > 0L) {
                buildAndExecute(includeReply = false)
            } else {
                throw e
            }
        }
    }
}
