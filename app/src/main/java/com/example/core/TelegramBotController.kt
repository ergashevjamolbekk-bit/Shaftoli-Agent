package com.example.core

import android.content.Context
import android.content.Intent
import android.os.PowerManager
import android.util.Log
import androidx.core.content.ContextCompat
import com.example.BuildConfig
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
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

data class TelegramBotConfig(
    val botToken: String = "",
    val personaPrompt: String = "Siz foydalanuvchilarga yordam beradigan aqlli va xushmuomala assistentsiz. Foydalanuvchi qaysi tilda yozsa, o'sha tilda javob bering. Javoblar aniq, foydali va qisqa bo'lsin.",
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
    private const val KEY_BOT_ENABLED = "bot_enabled_persist"
    private const val KEY_BOT_NAME = "bot_name"
    private const val KEY_BOT_USERNAME = "bot_username"
    private const val KEY_CAN_READ_GROUPS = "can_read_groups"
    private const val KEY_CAN_BUSINESS = "can_business"
    private const val KEY_REPLIED_COUNT = "replied_count"
    private const val KEY_LOGS_JSON = "chat_logs_json"

    private const val STREAM_EDIT_INTERVAL_MS = 650L
    private const val MIN_FIRST_STREAM_CHARS = 24
    private const val MAX_SINGLE_MESSAGE_CHARS = 3900

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val api = TelegramBotApiClient()
    private val aiAgent = WorkspaceAiAgent()
    private val chatMutexes = ConcurrentHashMap<String, Mutex>()
    private val logWriteLock = Any()

    @Volatile
    private var historyStore: TelegramHistoryStore? = null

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

    private fun isUsableToken(raw: String?): Boolean {
        val token = raw?.trim().orEmpty()
        if (token.length < 25 || !token.contains(":")) return false
        if (token.startsWith("REPLACE") || token.startsWith("123456789:")) return false
        return token.substringBefore(":").all { it.isDigit() }
    }

    private fun normalizeReplyMode(raw: String?): String = when (raw) {
        "private_only", "group_only", "business_only", "all" -> raw
        else -> "all"
    }

    private fun offsetKeyForToken(token: String): String {
        val botId = token.trim().substringBefore(":").filter { it.isDigit() }.ifBlank { "default" }
        return "last_update_offset_$botId"
    }

    private fun getHistoryStore(context: Context): TelegramHistoryStore {
        return historyStore ?: synchronized(this) {
            historyStore ?: TelegramHistoryStore(context.applicationContext, maxMessages = 20).also {
                historyStore = it
            }
        }
    }

    fun init(context: Context) {
        if (initialized) return
        val appCtx = context.applicationContext
        getHistoryStore(appCtx)
        val prefs = appCtx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val savedReplyMode = normalizeReplyMode(prefs.getString(KEY_REPLY_MODE, "all"))
        val defaultPersona =
            "Siz foydalanuvchilarga yordam beradigan aqlli va xushmuomala assistentsiz. Foydalanuvchi qaysi tilda yozsa, o'sha tilda javob bering. Javoblar aniq, foydali va qisqa bo'lsin."

        val storedToken = prefs.getString(KEY_TOKEN, "")?.trim().orEmpty()
        val secretToken = BuildConfig.TELEGRAM_BOT_TOKEN.trim().takeIf { isUsableToken(it) }.orEmpty()
        val effectiveToken = storedToken.ifBlank { secretToken }
        if (storedToken.isBlank() && secretToken.isNotBlank()) {
            prefs.edit().putString(KEY_TOKEN, secretToken).apply()
        }

        val loaded = TelegramBotConfig(
            botToken = effectiveToken,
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

    fun isBotPersistentlyEnabled(context: Context): Boolean {
        init(context)
        val appCtx = context.applicationContext
        val prefs = appCtx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val hasValidToken = isUsableToken(_uiState.value.config.botToken)
        if (!hasValidToken) return false
        // Auto-start if user enabled it OR if a valid token was provisioned via BuildConfig and user never turned it off
        return if (prefs.contains(KEY_BOT_ENABLED)) {
            prefs.getBoolean(KEY_BOT_ENABLED, false)
        } else {
            isUsableToken(BuildConfig.TELEGRAM_BOT_TOKEN)
        }
    }

    fun autoStartIfEnabled(context: Context) {
        val appCtx = context.applicationContext
        if (isBotPersistentlyEnabled(appCtx)) {
            startBot(appCtx)
        }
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

        appCtx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
            .putBoolean(KEY_BOT_ENABLED, true)
            .commit()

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
        appCtx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
            .putBoolean(KEY_BOT_ENABLED, false)
            .commit()

        detachServicePollingOnly()

        val stopIntent = Intent(appCtx, TelegramBotForegroundService::class.java).apply {
            action = TelegramBotForegroundService.ACTION_STOP_BOT
        }
        runCatching { appCtx.stopService(stopIntent) }
    }

    fun detachServicePollingOnly() {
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
    }

    fun clearLogs(context: Context? = null) {
        synchronized(logWriteLock) {
            context?.let { getHistoryStore(it).clearAll() } ?: historyStore?.clearAll()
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
                "Ilova yopiq bo'lsa ham ishlaydi • Javoblar: ${state.repliedCount}",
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
                        statusText = "Faol (@${me.username}) — Fonda tezkor ishlamoqda",
                        lastError = null,
                    )
                }
                notificationUpdater?.invoke(
                    "Telegram AI Bot faol (@${me.username})",
                    "Fonda tezkor ishlamoqda • Javoblar: ${_uiState.value.repliedCount}",
                )

                while (isActive) {
                    val currentToken = _uiState.value.config.botToken.trim()
                    if (currentToken.isBlank() || currentToken != tokenSnapshot) break

                    try {
                        val batch = api.getUpdates(currentToken, offset = offset, timeoutSeconds = 25)
                        if (batch.nextOffset > offset) {
                            offset = batch.nextOffset
                            prefs.edit().putLong(offsetKey, offset).apply()
                        }
                        if (batch.activeBusinessConnections > 0) {
                            _uiState.update {
                                it.copy(activeBusinessConnections = batch.activeBusinessConnections)
                            }
                        }

                        // Dispatch each chat update asynchronously with per-chat Mutex (matching bot.py chat_locks)
                        for (item in batch.messages) {
                            if (!isActive) break
                            val isBusiness = item.businessConnectionId != null
                            val chatKey = if (isBusiness) "biz_${item.chatId}" else "bot_${item.chatId}"
                            scope.launch {
                                val mutex = chatMutexes.getOrPut(chatKey) { Mutex() }
                                if (!mutex.tryLock()) {
                                    runCatching {
                                        api.sendMessage(
                                            botToken = currentToken,
                                            chatId = item.chatId,
                                            text = "⏳ Oldingi javobni tayyorlayapman, bir oz kuting...",
                                            replyToMessageId = if (item.isGroupChat) item.messageId else null,
                                            messageThreadId = item.messageThreadId,
                                            businessConnectionId = item.businessConnectionId,
                                        )
                                    }
                                    return@launch
                                }
                                try {
                                    handleIncomingBotUpdate(
                                        appCtx = appCtx,
                                        token = currentToken,
                                        cfg = _uiState.value.config,
                                        item = item,
                                    )
                                } finally {
                                    mutex.unlock()
                                }
                            }
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: TelegramBotAuthException) {
                        Log.e(TAG, "Telegram token auth failed", e)
                        prefs.edit().putBoolean(KEY_BOT_ENABLED, false).apply()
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
            else if (item.isUnsupportedMedia) append("[Media] ")
            append(item.text.ifBlank { if (item.photoFileId != null) "(Matnsiz rasm)" else "(Media fayl)" })
        }

        val store = getHistoryStore(appCtx)

        if (!isBusiness && item.text.startsWith("/")) {
            val cmd = item.text.trim().split(Regex("\\s+")).firstOrNull().orEmpty()
                .substringBefore("@")
                .lowercase(Locale.ROOT)
            when (cmd) {
                "/reset", "/clear" -> {
                    store.clearChat(chatKey)
                    val reply = "✅ Suhbat tarixi tozalandi. Yangi mavzudan boshlaymiz!"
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
                "/start" -> {
                    val reply = "Salom, ${item.senderName}! 👋 Men sun'iy intellekt bilan ishlaydigan tezkor botman.\n\n" +
                        "Menga istalgan savolingizni yozing yoki rasm yuboring — darhol tushunib, mazmunli javob beraman. " +
                        "Suhbat davomida oldingi xabarlaringizni eslab qolaman.\n\n" +
                        "Buyruqlar:\n" +
                        "/reset — suhbat tarixini tozalash\n" +
                        "/help — yordam"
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
                "/help" -> {
                    val reply = "Qanday ishlayman:\n" +
                        "• Oddiy matn yozing — tezkor javob beraman.\n" +
                        "• Rasm yuboring — matn, masala yoki rasmni tahlil qilaman.\n" +
                        "• Oldingi 20 ta xabarni eslab qolaman.\n" +
                        "• /reset — suhbat tarixini tozalaydi."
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

        if (item.isUnsupportedMedia) {
            val reply = "Hozircha matnli xabarlar va rasmlarni tushunaman. Iltimos, savolingizni matn yoki rasm ko'rinishida yuboring."
            runCatching {
                api.sendMessage(token, item.chatId, reply, replyMsgId, item.messageThreadId, item.businessConnectionId)
            }
            return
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

        // Acquire short CPU wake lock so replies finish fast even when screen is off
        val pm = appCtx.getSystemService(Context.POWER_SERVICE) as? PowerManager
        val wakeLock = runCatching {
            pm?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "$TAG:ReplyWakeLock")?.apply {
                acquire(25_000L)
            }
        }.getOrNull()

        try {
            _uiState.update {
                it.copy(statusText = "${item.chatTitle} chatiga javob yozilmoqda...")
            }

            scope.launch {
                api.sendChatAction(token, item.chatId, "typing", item.messageThreadId, item.businessConnectionId)
            }

            val snapshotHistory = store.getHistory(chatKey)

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
                "Kechirasiz, javob shakllantira olmadim. Savolni boshqacha yozib ko'ring."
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
                val parts = TelegramBotApiClient.splitTelegramMessage(finalReply, TelegramBotApiClient.TELEGRAM_MSG_LIMIT)
                val firstPart = parts.firstOrNull().orEmpty()
                if (firstPart.isNotBlank() && firstPart != lastPublishedText) {
                    runCatching {
                        api.editMessageText(
                            botToken = token,
                            chatId = item.chatId,
                            messageId = msgIdSnapshot,
                            text = firstPart,
                            businessConnectionId = item.businessConnectionId,
                        )
                    }
                }
                parts.drop(1).forEach { extraPart ->
                    api.sendMessageReturningId(
                        botToken = token,
                        chatId = item.chatId,
                        text = extraPart,
                        replyToMessageId = null,
                        messageThreadId = item.messageThreadId,
                        businessConnectionId = item.businessConnectionId,
                    )
                }
            }

            // Persist conversation turn atomically on disk after successful reply
            store.appendTurn(chatKey, displayUserText, finalReply)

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
                    statusText = "Faol ($botLabel) — Fonda tezkor ishlamoqda",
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
            runCatching {
                api.sendMessage(
                    botToken = token,
                    chatId = item.chatId,
                    text = "😔 Kechirasiz, hozir javob bera olmadim. Birozdan so'ng qayta urinib ko'ring.",
                    replyToMessageId = replyMsgId,
                    messageThreadId = item.messageThreadId,
                    businessConnectionId = item.businessConnectionId,
                )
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
                    statusText = "Faol ($botLabel) — Fonda tezkor ishlamoqda",
                )
            }
        } finally {
            runCatching {
                if (wakeLock?.isHeld == true) wakeLock.release()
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
