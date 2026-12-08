package com.example.core

import android.content.Context
import android.content.Intent
import android.util.Log
import androidx.core.content.ContextCompat
import com.example.data.ai.WorkspaceAiAgent
import com.example.data.repository.TelegramBotApiClient
import com.example.data.repository.TelegramBotAuthException
import com.example.data.repository.TelegramBotConflictException
import com.example.data.repository.TelegramUpdateItem
import com.example.service.TelegramBotForegroundService
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

data class TelegramBotConfig(
    val botToken: String = "",
    val personaPrompt: String = "Men aqlli, tez va do'stona sun'iy intellekt yordamchisiman. Har qanday savolga aniq javob beraman va yuborilgan rasmlarni tahlil qilaman.",
    val replyMode: String = "all", // "all", "private_only", "group_only", "business_only"
    val autoReplyEnabled: Boolean = true,
    val botName: String = "",
    val botUsername: String = "",
    val canReadAllGroupMessages: Boolean = false,
    val canConnectToBusiness: Boolean = false,
)

data class TelegramChatLogItem(
    val id: String,
    val chatKey: String,
    val chatId: Long,
    val chatTitle: String,
    val senderId: Long,
    val senderName: String,
    val senderUsername: String?,
    val userMessage: String,
    val aiReply: String,
    val sourceTag: String, // "TG Business" | "Bot Chat"
    val isGroupChat: Boolean,
    val timestampText: String,
    val error: String? = null,
)

data class TelegramChatThreadSummary(
    val chatKey: String,
    val chatId: Long,
    val senderId: Long,
    val chatTitle: String,
    val senderName: String,
    val senderUsername: String?,
    val sourceTag: String,
    val isGroupChat: Boolean,
    val lastUserMessage: String,
    val lastAiReply: String,
    val lastTimestampText: String,
    val messageCount: Int,
    val lastError: String? = null,
) {
    val folderCategory: String
        get() = when {
            sourceTag == "TG Business" -> "TG Business"
            isGroupChat -> "Guruh"
            else -> "Shaxsiy"
        }
}

data class TelegramBotUiState(
    val config: TelegramBotConfig = TelegramBotConfig(),
    val isRunning: Boolean = false,
    val isTestingConnection: Boolean = false,
    val statusText: String = "To'xtatilgan",
    val lastError: String? = null,
    val repliedCount: Int = 0,
    val activeBusinessConnections: Int = 0,
    val activeChats: List<TelegramChatThreadSummary> = emptyList(),
    val logs: List<TelegramChatLogItem> = emptyList(),
)

object TelegramBotController {
    private const val TAG = "TelegramBotController"
    private const val PREFS_NAME = "telegram_bot_prefs"
    private const val KEY_TOKEN = "bot_token"
    private const val KEY_PERSONA = "persona_prompt"
    private const val KEY_REPLY_MODE = "reply_mode"
    private const val KEY_AUTO_REPLY = "auto_reply"
    private const val KEY_BOT_NAME = "bot_name"
    private const val KEY_BOT_USERNAME = "bot_username"
    private const val KEY_CAN_READ_GROUPS = "can_read_groups"
    private const val KEY_CAN_BUSINESS = "can_business"
    private const val KEY_REPLIED_COUNT = "replied_count"
    private const val KEY_LOGS_JSON = "chat_logs_json"

    private const val STREAM_EDIT_INTERVAL_MS = 850L
    private const val MIN_FIRST_STREAM_CHARS = 14
    private const val MAX_SINGLE_MESSAGE_CHARS = 3900

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val api = TelegramBotApiClient()
    private val aiAgent = WorkspaceAiAgent()
    private val chatHistories = ConcurrentHashMap<String, MutableList<Pair<String, String>>>()
    private val chatMutexes = ConcurrentHashMap<String, Mutex>()
    private val logWriteLock = Any()

    private var pollingJob: Job? = null
    private var activePollingToken: String? = null

    @Volatile
    private var notificationUpdater: ((title: String, text: String) -> Unit)? = null

    @Volatile
    private var fatalStopCallback: (() -> Unit)? = null

    @Volatile
    private var initialized = false

    private val _uiState = MutableStateFlow(TelegramBotUiState())
    val uiState: StateFlow<TelegramBotUiState> = _uiState.asStateFlow()

    private fun normalizeReplyMode(raw: String?): String = when (raw) {
        "private_only", "group_only", "business_only", "all" -> raw
        else -> "all"
    }

    private fun offsetKeyForToken(token: String): String {
        val botId = token.trim().substringBefore(":").filter { it.isDigit() }.ifBlank { "default" }
        return "last_update_offset_$botId"
    }

    fun init(context: Context) {
        if (initialized) return
        val appCtx = context.applicationContext
        val prefs = appCtx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val savedReplyMode = normalizeReplyMode(prefs.getString(KEY_REPLY_MODE, "all"))
        val defaultPersona =
            "Men aqlli, tez va do'stona sun'iy intellekt yordamchisiman. Har qanday savolga aniq javob beraman va yuborilgan rasmlarni tahlil qilaman."

        val loaded = TelegramBotConfig(
            botToken = prefs.getString(KEY_TOKEN, "") ?: "",
            personaPrompt = prefs.getString(KEY_PERSONA, defaultPersona) ?: defaultPersona,
            replyMode = savedReplyMode,
            autoReplyEnabled = prefs.getBoolean(KEY_AUTO_REPLY, true),
            botName = prefs.getString(KEY_BOT_NAME, "") ?: "",
            botUsername = prefs.getString(KEY_BOT_USERNAME, "") ?: "",
            canReadAllGroupMessages = prefs.getBoolean(KEY_CAN_READ_GROUPS, false),
            canConnectToBusiness = prefs.getBoolean(KEY_CAN_BUSINESS, false),
        )
        val restoredLogs = loadLogsFromPrefs(prefs)
        val restoredCount = prefs.getInt(
            KEY_REPLIED_COUNT,
            restoredLogs.count { it.error == null && it.aiReply.isNotBlank() },
        )
        _uiState.update {
            it.copy(
                config = loaded,
                repliedCount = restoredCount,
                logs = restoredLogs,
                activeChats = buildThreadSummaries(restoredLogs),
            )
        }
        initialized = true
    }

    fun updateSettings(
        context: Context,
        botToken: String? = null,
        personaPrompt: String? = null,
        replyMode: String? = null,
        autoReplyEnabled: Boolean? = null,
    ) {
        init(context)
        val appCtx = context.applicationContext
        var updatedCfg = _uiState.value.config
        _uiState.update { state ->
            val cur = state.config
            updatedCfg = cur.copy(
                botToken = botToken?.trim() ?: cur.botToken,
                personaPrompt = personaPrompt ?: cur.personaPrompt,
                replyMode = replyMode?.let { normalizeReplyMode(it) } ?: cur.replyMode,
                autoReplyEnabled = autoReplyEnabled ?: cur.autoReplyEnabled,
            )
            state.copy(config = updatedCfg, lastError = null)
        }
        saveConfigToPrefs(appCtx, updatedCfg)
    }

    private fun saveConfigToPrefs(context: Context, cfg: TelegramBotConfig) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
            .putString(KEY_TOKEN, cfg.botToken)
            .putString(KEY_PERSONA, cfg.personaPrompt)
            .putString(KEY_REPLY_MODE, cfg.replyMode)
            .putBoolean(KEY_AUTO_REPLY, cfg.autoReplyEnabled)
            .putString(KEY_BOT_NAME, cfg.botName)
            .putString(KEY_BOT_USERNAME, cfg.botUsername)
            .putBoolean(KEY_CAN_READ_GROUPS, cfg.canReadAllGroupMessages)
            .putBoolean(KEY_CAN_BUSINESS, cfg.canConnectToBusiness)
            .apply()
    }

    fun verifyConnection(context: Context, onResult: (Result<String>) -> Unit = {}) {
        init(context)
        val appCtx = context.applicationContext
        val token = _uiState.value.config.botToken.trim()
        if (token.isBlank() || !token.contains(":")) {
            val msg = "Avval @BotFather dan olingan to'g'ri Bot Token kiriting."
            _uiState.update { it.copy(lastError = msg) }
            onResult(Result.failure(IllegalArgumentException(msg)))
            return
        }

        scope.launch {
            _uiState.update {
                it.copy(
                    isTestingConnection = true,
                    lastError = null,
                    statusText = if (it.isRunning) it.statusText else "Tekshirilmoqda...",
                )
            }
            try {
                val info = api.getMe(token)
                val updated = _uiState.value.config.copy(
                    botName = info.firstName,
                    botUsername = info.username,
                    canReadAllGroupMessages = info.canReadAllGroupMessages,
                    canConnectToBusiness = info.canConnectToBusiness,
                )
                saveConfigToPrefs(appCtx, updated)
                val msg = if (info.canReadAllGroupMessages) {
                    "@${info.username} ulandi (Guruh va shaxsiy chatlar tayyor)!"
                } else {
                    "@${info.username} ulandi! Guruhlar uchun botni Admin qiling yoki @BotFather da Group Privacy ni o'chiring."
                }
                _uiState.update {
                    it.copy(
                        config = updated,
                        isTestingConnection = false,
                        statusText = if (it.isRunning) it.statusText else "Tayyor (@${info.username})",
                        lastError = null,
                    )
                }
                onResult(Result.success(msg))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val errMsg = e.localizedMessage ?: "Telegram botga ulanib bo'lmadi."
                _uiState.update {
                    it.copy(
                        isTestingConnection = false,
                        statusText = if (it.isRunning) it.statusText else "Ulanishda xatolik",
                        lastError = errMsg,
                    )
                }
                onResult(Result.failure(e))
            }
        }
    }

    fun startBot(context: Context): Result<Unit> {
        init(context)
        val appCtx = context.applicationContext
        val token = _uiState.value.config.botToken.trim()
        if (token.isBlank() || !token.contains(":")) {
            val msg = "Botni yoqish uchun avval @BotFather tokenini kiriting."
            _uiState.update { it.copy(lastError = msg) }
            return Result.failure(IllegalArgumentException(msg))
        }

        ensurePollingLoop(appCtx)

        runCatching {
            val intent = Intent(appCtx, TelegramBotForegroundService::class.java).apply {
                action = TelegramBotForegroundService.ACTION_START_BOT
            }
            ContextCompat.startForegroundService(appCtx, intent)
        }.onFailure { err ->
            Log.w(TAG, "Foreground service start warning: ${err.message}")
        }

        return Result.success(Unit)
    }

    fun stopBot(context: Context) {
        init(context)
        val appCtx = context.applicationContext
        pollingJob?.cancel()
        pollingJob = null
        activePollingToken = null
        notificationUpdater = null
        fatalStopCallback = null
        _uiState.update {
            it.copy(
                isRunning = false,
                statusText = "To'xtatilgan",
            )
        }
        val stopIntent = Intent(appCtx, TelegramBotForegroundService::class.java).apply {
            action = TelegramBotForegroundService.ACTION_STOP_BOT
        }
        runCatching { appCtx.stopService(stopIntent) }
    }

    fun clearLogs(context: Context? = null) {
        synchronized(logWriteLock) {
            chatHistories.clear()
            _uiState.update {
                it.copy(
                    logs = emptyList(),
                    activeChats = emptyList(),
                    repliedCount = 0,
                    lastError = null,
                )
            }
            context?.applicationContext?.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)?.edit()
                ?.remove(KEY_LOGS_JSON)
                ?.putInt(KEY_REPLIED_COUNT, 0)
                ?.apply()
        }
    }

    fun attachServiceAndEnsurePolling(
        serviceContext: Context,
        onNotificationUpdate: (title: String, text: String) -> Unit,
        onFatalStop: () -> Unit,
    ) {
        init(serviceContext)
        notificationUpdater = onNotificationUpdate
        fatalStopCallback = onFatalStop
        ensurePollingLoop(serviceContext.applicationContext)

        val state = _uiState.value
        val botLabel = state.config.botUsername.takeIf { it.isNotBlank() }?.let { "@$it" } ?: "Telegram AI Bot"
        if (state.isRunning) {
            onNotificationUpdate(
                "Telegram AI Bot faol ($botLabel)",
                "Chatlar kuzatilmoqda • Javoblar: ${state.repliedCount}",
            )
        }
    }

    private fun ensurePollingLoop(appCtx: Context) {
        val tokenSnapshot = _uiState.value.config.botToken.trim()
        if (tokenSnapshot.isBlank() || !tokenSnapshot.contains(":")) return

        if (pollingJob?.isActive == true && activePollingToken == tokenSnapshot) {
            return
        }

        configureAppCheck(appCtx, null)
        pollingJob?.cancel()
        activePollingToken = tokenSnapshot

        pollingJob = scope.launch {
            val prefs = appCtx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            val offsetKey = offsetKeyForToken(tokenSnapshot)
            var offset = prefs.getLong(offsetKey, 0L)

            _uiState.update {
                it.copy(
                    isRunning = true,
                    statusText = "Telegramga ulanmoqda...",
                    lastError = null,
                )
            }

            try {
                val me = api.getMe(tokenSnapshot)
                val syncedConfig = _uiState.value.config.copy(
                    botName = me.firstName,
                    botUsername = me.username,
                    canReadAllGroupMessages = me.canReadAllGroupMessages,
                    canConnectToBusiness = me.canConnectToBusiness,
                )
                saveConfigToPrefs(appCtx, syncedConfig)

                runCatching { api.deleteWebhook(tokenSnapshot, dropPendingUpdates = false) }
                    .onFailure { Log.w(TAG, "deleteWebhook warning: ${it.message}") }

                _uiState.update {
                    it.copy(
                        config = syncedConfig,
                        isRunning = true,
                        statusText = "Faol (@${me.username}) — Tezkor AI tayyor",
                        lastError = null,
                    )
                }
                notificationUpdater?.invoke(
                    "Telegram AI Bot faol (@${me.username})",
                    "Chatlar kuzatilmoqda • Javoblar: ${_uiState.value.repliedCount}",
                )

                while (isActive) {
                    val currentToken = _uiState.value.config.botToken.trim()
                    if (currentToken.isBlank() || currentToken != tokenSnapshot) break

                    try {
                        val batch = api.getUpdates(currentToken, offset = offset, timeoutSeconds = 20)
                        if (batch.nextOffset > offset) {
                            offset = batch.nextOffset
                            prefs.edit().putLong(offsetKey, offset).apply()
                        }
                        if (batch.activeBusinessConnections > 0) {
                            _uiState.update {
                                it.copy(activeBusinessConnections = batch.activeBusinessConnections)
                            }
                        }

                        // Dispatch each chat update asynchronously with per-chat Mutex so polling never stalls
                        for (item in batch.messages) {
                            if (!isActive) break
                            val isBusiness = item.businessConnectionId != null
                            val chatKey = if (isBusiness) "biz_${item.chatId}" else "bot_${item.chatId}"
                            scope.launch {
                                val mutex = chatMutexes.getOrPut(chatKey) { Mutex() }
                                mutex.withLock {
                                    handleIncomingBotUpdate(
                                        appCtx = appCtx,
                                        token = currentToken,
                                        cfg = _uiState.value.config,
                                        item = item,
                                    )
                                }
                            }
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: TelegramBotAuthException) {
                        Log.e(TAG, "Telegram token auth failed", e)
                        _uiState.update {
                            it.copy(
                                isRunning = false,
                                statusText = "Token xatoligi",
                                lastError = e.message,
                            )
                        }
                        activePollingToken = null
                        fatalStopCallback?.invoke()
                        return@launch
                    } catch (e: TelegramBotConflictException) {
                        Log.w(TAG, "Polling conflict: ${e.message}")
                        _uiState.update {
                            it.copy(
                                statusText = "Qayta ulanilmoqda (boshqa sessiya bilan to'qnashuv)...",
                                lastError = e.message,
                            )
                        }
                        delay(3500)
                    } catch (e: Exception) {
                        Log.w(TAG, "Polling transient error: ${e.message}")
                        _uiState.update {
                            it.copy(
                                statusText = "Aloqa uzildi, qayta ulanilmoqda...",
                                lastError = e.localizedMessage,
                            )
                        }
                        delay(3000)
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Bot startup failed", e)
                _uiState.update {
                    it.copy(
                        isRunning = false,
                        statusText = "Ishga tushmadi",
                        lastError = e.localizedMessage ?: "Telegram botni ishga tushirib bo'lmadi.",
                    )
                }
                activePollingToken = null
                fatalStopCallback?.invoke()
            }
        }
    }

    private suspend fun handleIncomingBotUpdate(
        appCtx: Context,
        token: String,
        cfg: TelegramBotConfig,
        item: TelegramUpdateItem,
    ) {
        val isBusiness = item.businessConnectionId != null
        when (cfg.replyMode) {
            "private_only" -> if (item.isGroupChat) return
            "group_only" -> if (!item.isGroupChat) return
            "business_only" -> if (!isBusiness) return
        }

        val sourceTag = if (isBusiness) "TG Business" else "Bot Chat"
        val chatKey = if (isBusiness) "biz_${item.chatId}" else "bot_${item.chatId}"
        val timeStr = SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(item.timestampSec * 1000L))
        val replyMsgId = if (item.isGroupChat) item.messageId else null
        val displayUserText = buildString {
            if (item.photoFileId != null) append("[Rasm] ")
            append(item.text.ifBlank { "(Matnsiz rasm)" })
        }

        if (!isBusiness && item.text.startsWith("/")) {
            val cmd = item.text.trim().split(Regex("\\s+")).firstOrNull().orEmpty()
                .substringBefore("@")
                .lowercase(Locale.ROOT)
            when (cmd) {
                "/clear" -> {
                    chatHistories.remove(chatKey)
                    val reply = "Suhbat xotirasi tozalandi. Yangi savolingizni yuborishingiz mumkin!"
                    val sendRes = runCatching {
                        api.sendMessage(token, item.chatId, reply, replyMsgId, item.messageThreadId, null)
                    }
                    recordInteraction(
                        appCtx = appCtx,
                        chatKey = chatKey,
                        chatId = item.chatId,
                        chatTitle = item.chatTitle,
                        senderId = item.senderId,
                        senderName = item.senderName,
                        senderUsername = item.senderUsername,
                        userMessage = displayUserText,
                        aiReply = reply,
                        sourceTag = sourceTag,
                        isGroupChat = item.isGroupChat,
                        timeStr = timeStr,
                        error = sendRes.exceptionOrNull()?.localizedMessage,
                        countAsReply = sendRes.isSuccess,
                    )
                    return
                }
                "/start", "/help" -> {
                    val reply = "Assalomu alaykum, ${item.senderName}! Men Gemini darajasidagi tezkor AI yordamchiman.\n\n• Istalgan savol yoki matn yozing — darhol javob beraman\n• Rasm yuboring — matn/masala/rasmni tahlil qilib tushuntiraman\n• Guruhlarda ham bemalol suhbatlashaman\n• Suhbat tarixini tozalash uchun /clear yuboring"
                    val sendRes = runCatching {
                        api.sendMessage(token, item.chatId, reply, replyMsgId, item.messageThreadId, null)
                    }
                    recordInteraction(
                        appCtx = appCtx,
                        chatKey = chatKey,
                        chatId = item.chatId,
                        chatTitle = item.chatTitle,
                        senderId = item.senderId,
                        senderName = item.senderName,
                        senderUsername = item.senderUsername,
                        userMessage = displayUserText,
                        aiReply = reply,
                        sourceTag = sourceTag,
                        isGroupChat = item.isGroupChat,
                        timeStr = timeStr,
                        error = sendRes.exceptionOrNull()?.localizedMessage,
                        countAsReply = sendRes.isSuccess,
                    )
                    return
                }
            }
        }

        if (!cfg.autoReplyEnabled) {
            recordInteraction(
                appCtx = appCtx,
                chatKey = chatKey,
                chatId = item.chatId,
                chatTitle = item.chatTitle,
                senderId = item.senderId,
                senderName = item.senderName,
                senderUsername = item.senderUsername,
                userMessage = displayUserText,
                aiReply = "(Avtomatik javob o'chirilgan)",
                sourceTag = sourceTag,
                isGroupChat = item.isGroupChat,
                timeStr = timeStr,
                error = null,
                countAsReply = false,
            )
            return
        }

        _uiState.update {
            it.copy(statusText = "${item.chatTitle} chatiga javob yozilmoqda...")
        }

        try {
            // Fire typing indicator without blocking AI inference startup
            scope.launch {
                api.sendChatAction(token, item.chatId, "typing", item.messageThreadId, item.businessConnectionId)
            }

            val history = chatHistories.getOrPut(chatKey) { mutableListOf() }
            val snapshotHistory = synchronized(history) { history.toList() }

            val replyFlow = if (item.photoFileId != null) {
                val imgBytes = api.downloadTelegramFile(token, item.photoFileId)
                aiAgent.streamTelegramImageReply(
                    senderName = item.senderName,
                    chatTitle = item.chatTitle,
                    isGroupChat = item.isGroupChat,
                    imageBytes = imgBytes,
                    imageMimeType = item.photoMimeType ?: "image/jpeg",
                    captionPrompt = item.text,
                    chatHistory = snapshotHistory,
                    botPersonaPrompt = cfg.personaPrompt,
                    languageCode = "uz",
                )
            } else {
                aiAgent.streamTelegramReply(
                    senderName = item.senderName,
                    chatTitle = item.chatTitle,
                    isGroupChat = item.isGroupChat,
                    incomingText = item.text,
                    chatHistory = snapshotHistory,
                    botPersonaPrompt = cfg.personaPrompt,
                    languageCode = "uz",
                )
            }

            var sentMessageId: Long? = null
            var lastPublishedText = ""
            var lastPublishTimeMs = 0L
            var latestAccumulated = ""

            replyFlow.collect { accumulated ->
                latestAccumulated = accumulated
                val clean = accumulated.trim()
                if (clean.isBlank()) return@collect

                val now = System.currentTimeMillis()
                if (sentMessageId == null) {
                    val readyForInitialSend = clean.length >= MIN_FIRST_STREAM_CHARS ||
                        clean.endsWith(".") || clean.endsWith("!") || clean.endsWith("?") || clean.endsWith("\n")
                    if (readyForInitialSend) {
                        val preview = clean.take(MAX_SINGLE_MESSAGE_CHARS)
                        val msgId = runCatching {
                            api.sendMessageReturningId(
                                botToken = token,
                                chatId = item.chatId,
                                text = preview,
                                replyToMessageId = replyMsgId,
                                messageThreadId = item.messageThreadId,
                                businessConnectionId = item.businessConnectionId,
                            )
                        }.getOrNull()
                        if (msgId != null) {
                            sentMessageId = msgId
                            lastPublishedText = preview
                            lastPublishTimeMs = now
                        }
                    }
                } else if (now - lastPublishTimeMs >= STREAM_EDIT_INTERVAL_MS && clean.length <= MAX_SINGLE_MESSAGE_CHARS) {
                    if (clean != lastPublishedText) {
                        runCatching {
                            api.editMessageText(
                                botToken = token,
                                chatId = item.chatId,
                                messageId = sentMessageId!!,
                                text = clean,
                                businessConnectionId = item.businessConnectionId,
                            )
                        }.onSuccess {
                            lastPublishedText = clean
                            lastPublishTimeMs = now
                        }
                    }
                }
            }

            val finalReply = latestAccumulated.trim().ifBlank {
                "Assalomu alaykum! Xabaringizni oldim, lekin javob tuza olmadim."
            }

            val msgIdSnapshot = sentMessageId
            if (msgIdSnapshot == null) {
                api.sendMessage(
                    botToken = token,
                    chatId = item.chatId,
                    text = finalReply,
                    replyToMessageId = replyMsgId,
                    messageThreadId = item.messageThreadId,
                    businessConnectionId = item.businessConnectionId,
                )
            } else if (finalReply.length <= MAX_SINGLE_MESSAGE_CHARS) {
                if (finalReply != lastPublishedText) {
                    try {
                        api.editMessageText(
                            botToken = token,
                            chatId = item.chatId,
                            messageId = msgIdSnapshot,
                            text = finalReply,
                            businessConnectionId = item.businessConnectionId,
                        )
                    } catch (editErr: Exception) {
                        val msg = editErr.message.orEmpty().lowercase()
                        if ("not modified" !in msg) throw editErr
                    }
                }
            } else {
                val chunks = finalReply.chunked(MAX_SINGLE_MESSAGE_CHARS)
                val firstChunk = chunks.first()
                if (firstChunk != lastPublishedText) {
                    runCatching {
                        api.editMessageText(
                            botToken = token,
                            chatId = item.chatId,
                            messageId = msgIdSnapshot,
                            text = firstChunk,
                            businessConnectionId = item.businessConnectionId,
                        )
                    }
                }
                chunks.drop(1).forEach { extraChunk ->
                    api.sendMessageReturningId(
                        botToken = token,
                        chatId = item.chatId,
                        text = extraChunk,
                        replyToMessageId = null,
                        messageThreadId = item.messageThreadId,
                        businessConnectionId = item.businessConnectionId,
                    )
                }
            }

            synchronized(history) {
                history.add("user" to displayUserText)
                history.add("model" to finalReply)
                while (history.size > 12) {
                    history.removeAt(0)
                }
            }

            recordInteraction(
                appCtx = appCtx,
                chatKey = chatKey,
                chatId = item.chatId,
                chatTitle = item.chatTitle,
                senderId = item.senderId,
                senderName = item.senderName,
                senderUsername = item.senderUsername,
                userMessage = displayUserText,
                aiReply = finalReply,
                sourceTag = sourceTag,
                isGroupChat = item.isGroupChat,
                timeStr = timeStr,
                error = null,
                countAsReply = true,
            )

            val botLabel = cfg.botUsername.takeIf { it.isNotBlank() }?.let { "@$it" } ?: "Telegram Bot"
            val newCount = _uiState.value.repliedCount
            _uiState.update {
                it.copy(
                    statusText = "Faol ($botLabel) — Tezkor AI tayyor",
                    lastError = null,
                )
            }
            notificationUpdater?.invoke(
                "Telegram AI Bot faol ($botLabel)",
                "Oxirgi javob: ${item.chatTitle} • Jami: $newCount",
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val errMsg = e.localizedMessage ?: "Javob yuborishda xatolik"
            Log.e(TAG, "Failed handling Telegram update from ${item.chatTitle}", e)
            recordInteraction(
                appCtx = appCtx,
                chatKey = chatKey,
                chatId = item.chatId,
                chatTitle = item.chatTitle,
                senderId = item.senderId,
                senderName = item.senderName,
                senderUsername = item.senderUsername,
                userMessage = displayUserText,
                aiReply = "",
                sourceTag = sourceTag,
                isGroupChat = item.isGroupChat,
                timeStr = timeStr,
                error = errMsg,
                countAsReply = false,
            )
            val botLabel = cfg.botUsername.takeIf { it.isNotBlank() }?.let { "@$it" } ?: "Telegram Bot"
            _uiState.update {
                it.copy(
                    lastError = errMsg,
                    statusText = "Faol ($botLabel) — Tezkor AI tayyor",
                )
            }
        }
    }

    private fun recordInteraction(
        appCtx: Context,
        chatKey: String,
        chatId: Long,
        chatTitle: String,
        senderId: Long,
        senderName: String,
        senderUsername: String?,
        userMessage: String,
        aiReply: String,
        sourceTag: String,
        isGroupChat: Boolean,
        timeStr: String,
        error: String?,
        countAsReply: Boolean,
    ) {
        val logEntry = TelegramChatLogItem(
            id = "${chatKey}_${System.nanoTime()}",
            chatKey = chatKey,
            chatId = chatId,
            chatTitle = chatTitle,
            senderId = senderId,
            senderName = senderName,
            senderUsername = senderUsername,
            userMessage = userMessage,
            aiReply = aiReply,
            sourceTag = sourceTag,
            isGroupChat = isGroupChat,
            timestampText = timeStr,
            error = error,
        )
        synchronized(logWriteLock) {
            var updatedLogsSnapshot: List<TelegramChatLogItem> = emptyList()
            var newCountSnapshot = 0
            _uiState.update { cur ->
                updatedLogsSnapshot = (listOf(logEntry) + cur.logs).take(80)
                newCountSnapshot = if (countAsReply) cur.repliedCount + 1 else cur.repliedCount
                cur.copy(
                    repliedCount = newCountSnapshot,
                    logs = updatedLogsSnapshot,
                    activeChats = buildThreadSummaries(updatedLogsSnapshot),
                )
            }
            saveLogsToPrefs(appCtx, updatedLogsSnapshot, newCountSnapshot)
        }
    }

    private fun buildThreadSummaries(logs: List<TelegramChatLogItem>): List<TelegramChatThreadSummary> {
        val grouped = LinkedHashMap<String, MutableList<TelegramChatLogItem>>()
        for (log in logs) {
            grouped.getOrPut(log.chatKey) { mutableListOf() }.add(log)
        }
        return grouped.entries.map { (chatKey, entries) ->
            val latest = entries.first()
            TelegramChatThreadSummary(
                chatKey = chatKey,
                chatId = latest.chatId,
                senderId = latest.senderId,
                chatTitle = latest.chatTitle.ifBlank { latest.senderName },
                senderName = latest.senderName,
                senderUsername = latest.senderUsername,
                sourceTag = latest.sourceTag,
                isGroupChat = latest.isGroupChat,
                lastUserMessage = latest.userMessage,
                lastAiReply = latest.aiReply,
                lastTimestampText = latest.timestampText,
                messageCount = entries.size,
                lastError = latest.error,
            )
        }
    }

    private fun saveLogsToPrefs(appCtx: Context, logs: List<TelegramChatLogItem>, repliedCount: Int) {
        runCatching {
            val arr = JSONArray()
            logs.forEach { log ->
                arr.put(
                    JSONObject().apply {
                        put("id", log.id)
                        put("chatKey", log.chatKey)
                        put("chatId", log.chatId)
                        put("chatTitle", log.chatTitle)
                        put("senderId", log.senderId)
                        put("senderName", log.senderName)
                        put("senderUsername", log.senderUsername ?: "")
                        put("userMessage", log.userMessage)
                        put("aiReply", log.aiReply)
                        put("sourceTag", log.sourceTag)
                        put("isGroupChat", log.isGroupChat)
                        put("timestampText", log.timestampText)
                        put("error", log.error ?: "")
                    }
                )
            }
            appCtx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
                .putString(KEY_LOGS_JSON, arr.toString())
                .putInt(KEY_REPLIED_COUNT, repliedCount)
                .apply()
        }
    }

    private fun loadLogsFromPrefs(prefs: android.content.SharedPreferences): List<TelegramChatLogItem> {
        val raw = prefs.getString(KEY_LOGS_JSON, null) ?: return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            buildList {
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    val err = obj.optString("error").takeIf { it.isNotBlank() }
                    val uname = obj.optString("senderUsername").takeIf { it.isNotBlank() }
                    val senderName = obj.optString("senderName", "Telegram")
                    val chatKey = obj.optString("chatKey").ifBlank {
                        "chat_${obj.optLong("chatId", i.toLong())}"
                    }
                    add(
                        TelegramChatLogItem(
                            id = obj.optString("id", "log_$i"),
                            chatKey = chatKey,
                            chatId = obj.optLong("chatId", 0L),
                            chatTitle = obj.optString("chatTitle").ifBlank { senderName },
                            senderId = obj.optLong("senderId", 0L),
                            senderName = senderName,
                            senderUsername = uname,
                            userMessage = obj.optString("userMessage", ""),
                            aiReply = obj.optString("aiReply", ""),
                            sourceTag = obj.optString("sourceTag").ifBlank { "Bot Chat" },
                            isGroupChat = obj.optBoolean("isGroupChat", false),
                            timestampText = obj.optString("timestampText", ""),
                            error = err,
                        )
                    )
                }
            }
        }.getOrDefault(emptyList())
    }
}
