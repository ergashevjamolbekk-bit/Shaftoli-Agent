package com.example.data.repository

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.ConnectionPool
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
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
    val audioFileId: String? = null,
    val audioMimeType: String? = null,
    val isVoiceMessage: Boolean = false,
    val videoFileId: String? = null,
    val videoMimeType: String? = null,
    val videoFileSizeBytes: Long = 0L,
    val businessConnectionId: String?,
    val isGroupChat: Boolean,
    val isUnsupportedMedia: Boolean = false,
    val timestampSec: Long,
)

data class TelegramUpdatesBatch(
    val messages: List<TelegramUpdateItem>,
    val nextOffset: Long,
    val activeBusinessConnections: Int,
)

class TelegramBotApiClient(
    private val httpClient: OkHttpClient = OkHttpClient.Builder()
        .connectionPool(ConnectionPool(6, 5, TimeUnit.MINUTES))
        .retryOnConnectionFailure(true)
        .connectTimeout(12, TimeUnit.SECONDS)
        .readTimeout(35, TimeUnit.SECONDS)
        .writeTimeout(15, TimeUnit.SECONDS)
        .build(),
) {
    companion object {
        private const val GROUP_ANONYMOUS_BOT_ID = 1087968824L
        private const val MAX_TELEGRAM_IMAGE_BYTES = 15 * 1024 * 1024
        const val MAX_TELEGRAM_VIDEO_BYTES = 18 * 1024 * 1024
        const val TELEGRAM_MSG_LIMIT = 4000

        /**
         * Splits long replies cleanly at newline or whitespace boundaries (matching bot.py split_message).
         */
        fun splitTelegramMessage(text: String, limit: Int = TELEGRAM_MSG_LIMIT): List<String> {
            val clean = text.trim()
            if (clean.isEmpty()) return emptyList()
            if (clean.length <= limit) return listOf(clean)

            val parts = mutableListOf<String>()
            var remaining = clean
            while (remaining.length > limit) {
                var cut = remaining.lastIndexOf('\n', startIndex = limit)
                if (cut < limit / 2) {
                    cut = remaining.lastIndexOf(' ', startIndex = limit)
                }
                if (cut < limit / 2) {
                    cut = limit
                }
                parts.add(remaining.substring(0, cut).trimEnd())
                remaining = remaining.substring(cut).trimStart()
            }
            if (remaining.isNotEmpty()) {
                parts.add(remaining)
            }
            return parts
        }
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

    suspend fun downloadTelegramFile(
        botToken: String,
        fileId: String,
        maxBytes: Int = MAX_TELEGRAM_VIDEO_BYTES,
    ): ByteArray = withContext(Dispatchers.IO) {
        val infoUrl = baseUrl(botToken, "getFile")
            .toHttpUrl()
            .newBuilder()
            .addQueryParameter("file_id", fileId)
            .build()
            .toString()
        val infoJson = executeGet(infoUrl)
        val resultObj = infoJson.optJSONObject("result")
        val reportedSize = resultObj?.optLong("file_size", 0L) ?: 0L
        if (reportedSize > maxBytes.toLong()) {
            val mb = maxBytes / (1024 * 1024)
            throw IOException("Media fayl hajmi juda katta (maksimal $mb MB).")
        }
        val filePath = resultObj?.optString("file_path")
            ?.takeIf { it.isNotBlank() }
            ?: throw IOException("Telegram fayl yo'li topilmadi.")

        val req = Request.Builder().url(fileDownloadUrl(botToken, filePath)).get().build()
        httpClient.newCall(req).execute().use { response ->
            if (!response.isSuccessful) {
                throw IOException("Telegramdan faylni yuklab bo'lmadi (HTTP ${response.code}).")
            }
            val body = response.body ?: throw IOException("Bo'sh media javobi.")
            val len = body.contentLength()
            if (len > maxBytes) {
                val mb = maxBytes / (1024 * 1024)
                throw IOException("Media fayl hajmi juda katta (maksimal $mb MB).")
            }
            val bytes = body.bytes()
            if (bytes.size > maxBytes) {
                val mb = maxBytes / (1024 * 1024)
                throw IOException("Media fayl hajmi $mb MB dan oshib ketdi.")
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

            var photoFileId: String? = null
            var photoMimeType: String? = null
            val photosArr = msg.optJSONArray("photo")
            if (photosArr != null && photosArr.length() > 0) {
                val bestPhoto = photosArr.optJSONObject(photosArr.length() - 1)
                photoFileId = bestPhoto?.optString("file_id")?.takeIf { it.isNotBlank() }
                if (photoFileId != null) photoMimeType = "image/jpeg"
            }
            if (photoFileId == null) {
                val docObj = msg.optJSONObject("document")
                val docMime = docObj?.optString("mime_type").orEmpty()
                if (docMime.startsWith("image/")) {
                    photoFileId = docObj?.optString("file_id")?.takeIf { it.isNotBlank() }
                    photoMimeType = docMime
                }
            }

            var audioFileId: String? = null
            var audioMimeType: String? = null
            var isVoiceMessage = false
            var videoFileId: String? = null
            var videoMimeType: String? = null
            var videoFileSizeBytes = 0L

            if (photoFileId == null) {
                val videoObj = msg.optJSONObject("video")
                val videoNoteObj = msg.optJSONObject("video_note")
                val animationObj = msg.optJSONObject("animation")
                val voiceObj = msg.optJSONObject("voice")
                val audioObj = msg.optJSONObject("audio")
                val docObj = msg.optJSONObject("document")
                val docMime = docObj?.optString("mime_type").orEmpty()

                when {
                    videoObj != null -> {
                        videoFileId = videoObj.optString("file_id").takeIf { it.isNotBlank() }
                        videoMimeType = videoObj.optString("mime_type").ifBlank { "video/mp4" }
                        videoFileSizeBytes = videoObj.optLong("file_size", 0L)
                    }
                    videoNoteObj != null -> {
                        videoFileId = videoNoteObj.optString("file_id").takeIf { it.isNotBlank() }
                        videoMimeType = "video/mp4"
                        videoFileSizeBytes = videoNoteObj.optLong("file_size", 0L)
                    }
                    animationObj != null -> {
                        videoFileId = animationObj.optString("file_id").takeIf { it.isNotBlank() }
                        videoMimeType = animationObj.optString("mime_type").ifBlank { "video/mp4" }
                        videoFileSizeBytes = animationObj.optLong("file_size", 0L)
                    }
                    docMime.startsWith("video/") -> {
                        videoFileId = docObj?.optString("file_id")?.takeIf { it.isNotBlank() }
                        videoMimeType = docMime
                        videoFileSizeBytes = docObj?.optLong("file_size", 0L) ?: 0L
                    }
                    voiceObj != null -> {
                        audioFileId = voiceObj.optString("file_id").takeIf { it.isNotBlank() }
                        audioMimeType = voiceObj.optString("mime_type").ifBlank { "audio/ogg" }
                        isVoiceMessage = audioFileId != null
                    }
                    audioObj != null -> {
                        audioFileId = audioObj.optString("file_id").takeIf { it.isNotBlank() }
                        audioMimeType = audioObj.optString("mime_type").ifBlank { "audio/mpeg" }
                        isVoiceMessage = audioFileId != null
                    }
                    docMime.startsWith("audio/") -> {
                        audioFileId = docObj?.optString("file_id")?.takeIf { it.isNotBlank() }
                        audioMimeType = docMime
                        isVoiceMessage = audioFileId != null
                    }
                }
            }

            val rawText = msg.optString("text").takeIf { it.isNotBlank() }
                ?: msg.optString("caption").takeIf { it.isNotBlank() }
                ?: ""

            val hasUnsupportedMedia = photoFileId == null && audioFileId == null && videoFileId == null &&
                msg.has("document")

            if (rawText.isBlank() && photoFileId == null && audioFileId == null && videoFileId == null && !hasUnsupportedMedia) continue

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
                    audioFileId = audioFileId,
                    audioMimeType = audioMimeType,
                    isVoiceMessage = isVoiceMessage,
                    videoFileId = videoFileId,
                    videoMimeType = videoMimeType,
                    videoFileSizeBytes = videoFileSizeBytes,
                    businessConnectionId = businessConnectionId,
                    isGroupChat = isGroup,
                    isUnsupportedMedia = hasUnsupportedMedia && rawText.isBlank(),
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

    suspend fun sendMessageReturningId(
        botToken: String,
        chatId: Long,
        text: String,
        replyToMessageId: Long? = null,
        messageThreadId: Int? = null,
        businessConnectionId: String? = null,
    ): Long? = withContext(Dispatchers.IO) {
        val cleanText = text.trim().ifBlank { return@withContext null }
        val payload = JSONObject().apply {
            put("chat_id", chatId)
            put("text", cleanText.take(3950))
            if (messageThreadId != null && messageThreadId > 0) {
                put("message_thread_id", messageThreadId)
            }
            if (!businessConnectionId.isNullOrBlank() && businessConnectionId != "business") {
                put("business_connection_id", businessConnectionId)
            }
            if (replyToMessageId != null && replyToMessageId > 0L) {
                put("reply_parameters", JSONObject().apply { put("message_id", replyToMessageId) })
            }
        }
        val responseJson = try {
            executePostJson(baseUrl(botToken, "sendMessage"), payload)
        } catch (e: IOException) {
            if (payload.has("reply_parameters")) {
                payload.remove("reply_parameters")
                executePostJson(baseUrl(botToken, "sendMessage"), payload)
            } else {
                throw e
            }
        }
        responseJson.optJSONObject("result")?.optLong("message_id", 0L)?.takeIf { it > 0L }
    }

    suspend fun editMessageText(
        botToken: String,
        chatId: Long,
        messageId: Long,
        text: String,
        businessConnectionId: String? = null,
    ) = withContext(Dispatchers.IO) {
        val cleanText = text.trim().ifBlank { return@withContext }
        val payload = JSONObject().apply {
            put("chat_id", chatId)
            put("message_id", messageId)
            put("text", cleanText.take(3950))
            if (!businessConnectionId.isNullOrBlank() && businessConnectionId != "business") {
                put("business_connection_id", businessConnectionId)
            }
        }
        executePostJson(baseUrl(botToken, "editMessageText"), payload)
    }

    suspend fun sendMessage(
        botToken: String,
        chatId: Long,
        text: String,
        replyToMessageId: Long? = null,
        messageThreadId: Int? = null,
        businessConnectionId: String? = null,
    ) = withContext(Dispatchers.IO) {
        val parts = splitTelegramMessage(text, TELEGRAM_MSG_LIMIT)
        parts.forEachIndexed { idx, part ->
            sendMessageReturningId(
                botToken = botToken,
                chatId = chatId,
                text = part,
                replyToMessageId = if (idx == 0) replyToMessageId else null,
                messageThreadId = messageThreadId,
                businessConnectionId = businessConnectionId,
            )
        }
    }

    suspend fun sendPhotoBytes(
        botToken: String,
        chatId: Long,
        photoBytes: ByteArray,
        mimeType: String = "image/jpeg",
        caption: String? = null,
        replyToMessageId: Long? = null,
        messageThreadId: Int? = null,
        businessConnectionId: String? = null,
    ): Long? = withContext(Dispatchers.IO) {
        val ext = when {
            "png" in mimeType.lowercase() -> "png"
            "webp" in mimeType.lowercase() -> "webp"
            else -> "jpg"
        }
        val cleanMime = if (mimeType.startsWith("image/")) mimeType else "image/jpeg"
        val cleanCaption = caption?.trim()?.take(1000).orEmpty()

        fun buildBody(includeReply: Boolean): MultipartBody {
            return MultipartBody.Builder()
                .setType(MultipartBody.FORM)
                .addFormDataPart("chat_id", chatId.toString())
                .apply {
                    if (cleanCaption.isNotEmpty()) {
                        addFormDataPart("caption", cleanCaption)
                    }
                    if (messageThreadId != null && messageThreadId > 0) {
                        addFormDataPart("message_thread_id", messageThreadId.toString())
                    }
                    if (!businessConnectionId.isNullOrBlank() && businessConnectionId != "business") {
                        addFormDataPart("business_connection_id", businessConnectionId)
                    }
                    if (includeReply && replyToMessageId != null && replyToMessageId > 0L) {
                        addFormDataPart(
                            "reply_parameters",
                            JSONObject().apply { put("message_id", replyToMessageId) }.toString()
                        )
                    }
                }
                .addFormDataPart(
                    "photo",
                    "image.$ext",
                    photoBytes.toRequestBody(cleanMime.toMediaType()),
                )
                .build()
        }

        val url = baseUrl(botToken, "sendPhoto")
        val responseJson = try {
            val req = Request.Builder().url(url).post(buildBody(includeReply = true)).build()
            httpClient.newCall(req).execute().use { resp ->
                parseTelegramResponse(resp.code, resp.body?.string().orEmpty())
            }
        } catch (e: IOException) {
            if (replyToMessageId != null && replyToMessageId > 0L) {
                val req = Request.Builder().url(url).post(buildBody(includeReply = false)).build()
                httpClient.newCall(req).execute().use { resp ->
                    parseTelegramResponse(resp.code, resp.body?.string().orEmpty())
                }
            } else {
                throw e
            }
        }
        responseJson.optJSONObject("result")?.optLong("message_id", 0L)?.takeIf { it > 0L }
    }
}
