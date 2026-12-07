package com.example.core

import android.content.Context
import android.content.Intent
import android.util.Log
import androidx.core.app.NotificationManagerCompat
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
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Collections
import java.util.Date
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

data class TelegramBotConfig(
    val botToken: String = "",
    val personaPrompt: String = "Men foydalanuvchining shaxsiy Telegram akkauntida kelgan xabarlarga o'zbek tilida samimiy, aniq va foydali javob beruvchi AI yordamchisiman.",
    val replyMode: String = "all", // "all", "private_only", "group_only"
    val autoReplyEnabled: Boolean = true,
    val personalAutoReplyEnabled: Boolean = true,
    val botName: String = "",
    val botUsername: String = "",
    val canReadAllGroupMessages: Boolean = false,
    val canConnectToBusiness: Boolean = false,
)

data class TelegramChatLogItem(
    val id: String,
    val chatKey: String,
    val chatTitle: String,
    val senderName: String,
    val senderUsername: String?,
    val userMessage: String,
    val aiReply: String,
    val sourceTag: String, // "Shaxsiy Telegram", "TG Business", "Bot Chat"
    val isGroupChat: Boolean,
    val timestampText: String,
    val error: String? = null,
)

data class TelegramChatThreadSummary(
    val chatKey: String,
    val chatTitle: String,
    val senderUsername: String?,
    val sourceTag: String,
    val isGroupChat: Boolean,
    val lastUserMessage: String,
    val lastAiReply: String,
    val lastTimestampText: String,
    val messageCount: Int,
    val lastError: String? = null,
)

data class TelegramBotUiState(
    val config: TelegramBotConfig = TelegramBotConfig(),
    val isNotificationAccessGranted: Boolean = false,
    val isNotificationListenerConnected: Boolean = false,
    val isRunning: Boolean = false,
    val isTestingConnection: Boolean = false,
    val statusText: String = "To'xtatilgan",
    val personalStatusText: String = "Bildirishnoma ruxsati kutilmoqda",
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
    private const val KEY_PERSONAL_AUTO_REPLY = "personal_auto_reply"
    private const val KEY_BOT_NAME = "bot_name"
    private const val KEY_BOT_USERNAME = "bot_username"
    private const val KEY_CAN_READ_GROUPS = "can_read_groups"
    private const val KEY_CAN_BUSINESS = "can_business"
    private const val KEY_REPLIED_COUNT = "replied_count"
    private const val KEY_LOGS_JSON = "chat_logs_json"

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val api = TelegramBotApiClient()
    private val aiAgent = WorkspaceAiAgent()
    private val chatHistories = ConcurrentHashMap<String, MutableList<Pair<String, String>>>()
    private val inFlightPersonalChats = ConcurrentHashMap.newKeySet<String>()
    private val recentSentReplies: MutableSet<String> = Collections.synchronizedSet(
        object : LinkedHashMap<String, Boolean>(128, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Boolean>?): Boolean = size > 120
        }.keys
    )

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
        "private_only", "group_only", "all" -> raw
        else -> "all"
    }

    private fun offsetKeyForToken(token: String): String {
        val botId = token.trim().substringBefore(":").filter { it.isDigit() }.ifBlank { "default" }
        return "last_update_offset_$botId"
    }

    fun init(context: Context) {
        val appCtx = context.applicationContext
        if (!initialized) {
            val prefs = appCtx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            val savedReplyMode = normalizeReplyMode(prefs.getString(KEY_REPLY_MODE, "all"))
            val loaded = TelegramBotConfig(
                botToken = prefs.getString(KEY_TOKEN, "") ?: "",
                personaPrompt = prefs.getString(
                    KEY_PERSONA,
                    "Men foydalanuvchining shaxsiy Telegram akkauntida kelgan xabarlarga o'zbek tilida samimiy, aniq va foydali javob beruvchi AI yordamchisiman."
                ) ?: "",
                replyMode = savedReplyMode,
                autoReplyEnabled = prefs.getBoolean(KEY_AUTO_REPLY, true),
                personalAutoReplyEnabled = prefs.getBoolean(KEY_PERSONAL_AUTO_REPLY, true),
                botName = prefs.getString(KEY_BOT_NAME, "") ?: "",
                botUsername = prefs.getString(KEY_BOT_USERNAME, "") ?: "",
                canReadAllGroupMessages = prefs.getBoolean(KEY_CAN_READ_GROUPS, false),
                canConnectToBusiness = prefs.getBoolean(KEY_CAN_BUSINESS, false),
            )
            val restoredLogs = loadLogsFromPrefs(prefs)
            val restoredCount = prefs.getInt(KEY_REPLIED_COUNT, restoredLogs.count { it.error == null && it.aiReply.isNotBlank() })
            _uiState.value = _uiState.value.copy(
                config = loaded,
                repliedCount = restoredCount,
                logs = restoredLogs,
                activeChats = buildThreadSummaries(restoredLogs),
            )
            initialized = true
        }
        refreshNotificationAccessState(appCtx)
    }

    fun refreshNotificationAccessState(context: Context) {
        val appCtx = context.applicationContext
        val granted = runCatching {
            NotificationManagerCompat.getEnabledListenerPackages(appCtx).contains(appCtx.packageName)
        }.getOrDefault(false)
        val enabled = _uiState.value.config.personalAutoReplyEnabled
        val status = when {
            !granted -> "Telegram xabarlarini o'qish ruxsati berilmagan"
            !enabled -> "Shaxsiy Telegram avto-javob o'chirilgan"
            _uiState.value.isNotificationListenerConnected -> "Faol — Telegramingizga kelgan xabarlarga javob beradi"
            else -> "Ruxsat berilgan — Telegram xabarlari kutilmoqda"
        }
        _uiState.value = _uiState.value.copy(
            isNotificationAccessGranted = granted,
            personalStatusText = status,
        )
    }

    fun setNotificationListenerConnected(context: Context, connected: Boolean) {
        init(context)
        _uiState.value = _uiState.value.copy(isNotificationListenerConnected = connected)
        refreshNotificationAccessState(context)
    }

    fun setPersonalAutoReplyEnabled(context: Context, enabled: Boolean) {
        init(context)
        val appCtx = context.applicationContext
        val updated = _uiState.value.config.copy(personalAutoReplyEnabled = enabled)
        saveConfigToPrefs(appCtx, updated)
        _uiState.value = _uiState.value.copy(config = updated, lastError = null)
        refreshNotificationAccessState(appCtx)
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
        val cur = _uiState.value.config
        val updated = cur.copy(
            botToken = botToken?.trim() ?: cur.botToken,
            personaPrompt = personaPrompt ?: cur.personaPrompt,
            replyMode = replyMode?.let { normalizeReplyMode(it) } ?: cur.replyMode,
            autoReplyEnabled = autoReplyEnabled ?: cur.autoReplyEnabled,
        )
        saveConfigToPrefs(appCtx, updated)
        _uiState.value = _uiState.value.copy(config = updated, lastError = null)
    }

    private fun saveConfigToPrefs(context: Context, cfg: TelegramBotConfig) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
            .putString(KEY_TOKEN, cfg.botToken)
            .putString(KEY_PERSONA, cfg.personaPrompt)
            .putString(KEY_REPLY_MODE, cfg.replyMode)
            .putBoolean(KEY_AUTO_REPLY, cfg.autoReplyEnabled)
            .putBoolean(KEY_PERSONAL_AUTO_REPLY, cfg.personalAutoReplyEnabled)
            .putString(KEY_BOT_NAME, cfg.botName)
            .putString(KEY_BOT_USERNAME, cfg.botUsername)
            .putBoolean(KEY_CAN_READ_GROUPS, cfg.canReadAllGroupMessages)
            .putBoolean(KEY_CAN_BUSINESS, cfg.canConnectToBusiness)
            .apply()
    }

    fun handlePersonalTelegramNotification(
        context: Context,
        chatKey: String,
        chatTitle: String,
        senderName: String,
        messageText: String,
        isGroupChat: Boolean,
        timestampMs: Long,
        sendReplyBlock: (String) -> Result<Unit>,
    ) {
        val appCtx = context.applicationContext
        init(appCtx)
        val cfg = _uiState.value.config
        if (!cfg.personalAutoReplyEnabled) return

        when (cfg.replyMode) {
            "private_only" -> if (isGroupChat) return
            "group_only" -> if (!isGroupChat) return
        }

        val cleanMsg = messageText.trim()
        if (cleanMsg.isBlank()) return
        val replyFingerprint = "$chatKey|${cleanMsg.take(180)}"
        if (replyFingerprint in recentSentReplies) {
            return
        }

        if (!inFlightPersonalChats.add(chatKey)) {
            return
        }

        scope.launch {
            val timeStr = SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(timestampMs))
            try {
                configureAppCheck(appCtx, null)
                _uiState.value = _uiState.value.copy(
                    personalStatusText = "$chatTitle uchun AI javob tayyorlanmoqda..."
                )

                val history = chatHistories.getOrPut(chatKey) { mutableListOf() }
                val snapshotHistory = synchronized(history) { history.toList() }

                val aiReply = aiAgent.generateTelegramReply(
                    senderName = senderName,
                    chatTitle = chatTitle,
                    isGroupChat = isGroupChat,
                    incomingText = cleanMsg,
                    chatHistory = snapshotHistory,
                    botPersonaPrompt = cfg.personaPrompt,
                    languageCode = "uz",
                )

                recentSentReplies.add("$chatKey|${aiReply.trim().take(180)}")
                val sendRes = sendReplyBlock(aiReply)
                if (sendRes.isSuccess) {
                    synchronized(history) {
                        history.add("user" to cleanMsg)
                        history.add("model" to aiReply)
                        while (history.size > 12) {
                            history.removeAt(0)
                        }
                    }
                    recordInteraction(
                        appCtx = appCtx,
                        chatKey = chatKey,
                        chatTitle = chatTitle,
                        senderName = senderName,
                        senderUsername = null,
                        userMessage = cleanMsg,
                        aiReply = aiReply,
                        sourceTag = "Shaxsiy Telegram",
                        isGroupChat = isGroupChat,
                        timeStr = timeStr,
                        error = null,
                        countAsReply = true,
                    )
                    refreshNotificationAccessState(appCtx)
                } else {
                    val errMsg = sendRes.exceptionOrNull()?.localizedMessage ?: "Telegram bildirishnomasiga javob yuborib bo'lmadi."
                    recordInteraction(
                        appCtx = appCtx,
                        chatKey = chatKey,
                        chatTitle = chatTitle,
                        senderName = senderName,
                        senderUsername = null,
                        userMessage = cleanMsg,
                        aiReply = "",
                        sourceTag = "Shaxsiy Telegram",
                        isGroupChat = isGroupChat,
                        timeStr = timeStr,
                        error = errMsg,
                        countAsReply = false,
                    )
                    _uiState.value = _uiState.value.copy(lastError = errMsg)
                    refreshNotificationAccessState(appCtx)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val errMsg = e.localizedMessage ?: "AI javob tayyorlashda xatolik."
                Log.e(TAG, "Personal Telegram auto-reply error for $chatTitle", e)
                recordInteraction(
                    appCtx = appCtx,
                    chatKey = chatKey,
                    chatTitle = chatTitle,
                    senderName = senderName,
                    senderUsername = null,
                    userMessage = cleanMsg,
                    aiReply = "",
                    sourceTag = "Shaxsiy Telegram",
                    isGroupChat = isGroupChat,
                    timeStr = timeStr,
                    error = errMsg,
                    countAsReply = false,
                )
                _uiState.value = _uiState.value.copy(lastError = errMsg)
                refreshNotificationAccessState(appCtx)
            } finally {
                inFlightPersonalChats.remove(chatKey)
            }
        }
    }

    fun verifyConnection(context: Context, onResult: (Result<String>) -> Unit = {}) {
        init(context)
        val appCtx = context.applicationContext
        val token = _uiState.value.config.botToken.trim()
        if (token.isBlank() || !token.contains(":")) {
            val msg = "Avval @BotFather dan olingan to'g'ri Bot Token kiriting."
            _uiState.value = _uiState.value.copy(lastError = msg)
            onResult(Result.failure(IllegalArgumentException(msg)))
            return
        }

        scope.launch {
            _uiState.value = _uiState.value.copy(
                isTestingConnection = true,
                lastError = null,
                statusText = if (_uiState.value.isRunning) _uiState.value.statusText else "Tekshirilmoqda...",
            )
            try {
                val info = api.getMe(token)
                val updated = _uiState.value.config.copy(
                    botName = info.firstName,
                    botUsername = info.username,
                    canReadAllGroupMessages = info.canReadAllGroupMessages,
                    canConnectToBusiness = info.canConnectToBusiness,
                )
                saveConfigToPrefs(appCtx, updated)
                val msg = if (info.canConnectToBusiness) {
                    "@${info.username} ulandi (Business rejimi yoqilgan)!"
                } else {
                    "@${info.username} muvaffaqiyatli ulandi!"
                }
                _uiState.value = _uiState.value.copy(
                    config = updated,
                    isTestingConnection = false,
                    statusText = if (_uiState.value.isRunning) _uiState.value.statusText else "Tayyor (@${info.username})",
                    lastError = null,
                )
                onResult(Result.success(msg))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val errMsg = e.localizedMessage ?: "Telegram botga ulanib bo'lmadi."
                _uiState.value = _uiState.value.copy(
                    isTestingConnection = false,
                    statusText = if (_uiState.value.isRunning) _uiState.value.statusText else "Ulanishda xatolik",
                    lastError = errMsg,
                )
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
            _uiState.value = _uiState.value.copy(lastError = msg)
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
        _uiState.value = _uiState.value.copy(
            isRunning = false,
            statusText = "To'xtatilgan",
        )
        val stopIntent = Intent(appCtx, TelegramBotForegroundService::class.java).apply {
            action = TelegramBotForegroundService.ACTION_STOP_BOT
        }
        runCatching { appCtx.stopService(stopIntent) }
    }

    fun clearLogs(context: Context? = null) {
        chatHistories.clear()
        recentSentReplies.clear()
        _uiState.value = _uiState.value.copy(
            logs = emptyList(),
            activeChats = emptyList(),
            repliedCount = 0,
            lastError = null,
        )
        context?.applicationContext?.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)?.edit()
            ?.remove(KEY_LOGS_JSON)
            ?.putInt(KEY_REPLIED_COUNT, 0)
            ?.apply()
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

            _uiState.value = _uiState.value.copy(
                isRunning = true,
                statusText = "Telegramga ulanmoqda...",
                lastError = null,
            )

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

                _uiState.value = _uiState.value.copy(
                    config = syncedConfig,
                    isRunning = true,
                    statusText = "Faol (@${me.username}) — Chatlar kuzatilmoqda",
                    lastError = null,
                )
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
                            _uiState.value = _uiState.value.copy(
                                activeBusinessConnections = batch.activeBusinessConnections
                            )
                        }

                        for (item in batch.messages) {
                            if (!isActive) break
                            handleIncomingBotUpdate(
                                appCtx = appCtx,
                                token = currentToken,
                                cfg = _uiState.value.config,
                                item = item,
                            )
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: TelegramBotAuthException) {
                        Log.e(TAG, "Telegram token auth failed", e)
                        _uiState.value = _uiState.value.copy(
                            isRunning = false,
                            statusText = "Token xatoligi",
                            lastError = e.message,
                        )
                        activePollingToken = null
                        fatalStopCallback?.invoke()
                        return@launch
                    } catch (e: TelegramBotConflictException) {
                        Log.w(TAG, "Polling conflict: ${e.message}")
                        _uiState.value = _uiState.value.copy(
                            statusText = "Qayta ulanilmoqda (boshqa sessiya bilan to'qnashuv)...",
                            lastError = e.message,
                        )
                        delay(3500)
                    } catch (e: Exception) {
                        Log.w(TAG, "Polling transient error: ${e.message}")
                        _uiState.value = _uiState.value.copy(
                            statusText = "Aloqa uzildi, qayta ulanilmoqda...",
                            lastError = e.localizedMessage,
                        )
                        delay(3000)
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Bot startup failed", e)
                _uiState.value = _uiState.value.copy(
                    isRunning = false,
                    statusText = "Ishga tushmadi",
                    lastError = e.localizedMessage ?: "Telegram botni ishga tushirib bo'lmadi.",
                )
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
        when (cfg.replyMode) {
            "private_only" -> if (item.isGroupChat) return
            "group_only" -> if (!item.isGroupChat) return
        }

        val isBusiness = item.businessConnectionId != null
        val sourceTag = if (isBusiness) "TG Business" else "Bot Chat"
        val chatKey = if (isBusiness) "biz_${item.chatId}" else "bot_${item.chatId}"
        val timeStr = SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(item.timestampSec * 1000L))
        val replyMsgId = if (item.isGroupChat) item.messageId else null

        if (!isBusiness && item.text.startsWith("/")) {
            val cmd = item.text
                .substringBefore(" ")
                .substringBefore("@")
                .lowercase(Locale.ROOT)
            when (cmd) {
                "/clear" -> {
                    chatHistories.remove(chatKey)
                    val reply = "Suhbat xotirasi tozalandi. Yangi savolingizni yozishingiz mumkin!"
                    val sendRes = runCatching { api.sendMessage(token, item.chatId, reply, replyMsgId, item.businessConnectionId) }
                    recordInteraction(
                        appCtx = appCtx,
                        chatKey = chatKey,
                        chatTitle = item.chatTitle,
                        senderName = item.senderName,
                        senderUsername = item.senderUsername,
                        userMessage = item.text,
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
                    val reply = "Assalomu alaykum, ${item.senderName}! Men chatlarga avtomatik javob beruvchi AI botman. Savolingizni yozing — darhol javob beraman."
                    val sendRes = runCatching { api.sendMessage(token, item.chatId, reply, replyMsgId, item.businessConnectionId) }
                    recordInteraction(
                        appCtx = appCtx,
                        chatKey = chatKey,
                        chatTitle = item.chatTitle,
                        senderName = item.senderName,
                        senderUsername = item.senderUsername,
                        userMessage = item.text,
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
                chatTitle = item.chatTitle,
                senderName = item.senderName,
                senderUsername = item.senderUsername,
                userMessage = item.text,
                aiReply = "(Avtomatik javob o'chirilgan)",
                sourceTag = sourceTag,
                isGroupChat = item.isGroupChat,
                timeStr = timeStr,
                error = null,
                countAsReply = false,
            )
            return
        }

        _uiState.value = _uiState.value.copy(
            statusText = "${item.chatTitle} chatiga AI javob yozmoqda..."
        )

        try {
            api.sendChatAction(token, item.chatId, "typing", item.businessConnectionId)
            val history = chatHistories.getOrPut(chatKey) { mutableListOf() }
            val snapshotHistory = synchronized(history) { history.toList() }

            val aiReply = aiAgent.generateTelegramReply(
                senderName = item.senderName,
                chatTitle = item.chatTitle,
                isGroupChat = item.isGroupChat,
                incomingText = item.text,
                chatHistory = snapshotHistory,
                botPersonaPrompt = cfg.personaPrompt,
                languageCode = "uz",
            )

            api.sendMessage(
                botToken = token,
                chatId = item.chatId,
                text = aiReply,
                replyToMessageId = replyMsgId,
                businessConnectionId = item.businessConnectionId,
            )

            synchronized(history) {
                history.add("user" to item.text)
                history.add("model" to aiReply)
                while (history.size > 12) {
                    history.removeAt(0)
                }
            }

            recordInteraction(
                appCtx = appCtx,
                chatKey = chatKey,
                chatTitle = item.chatTitle,
                senderName = item.senderName,
                senderUsername = item.senderUsername,
                userMessage = item.text,
                aiReply = aiReply,
                sourceTag = sourceTag,
                isGroupChat = item.isGroupChat,
                timeStr = timeStr,
                error = null,
                countAsReply = true,
            )

            val botLabel = cfg.botUsername.takeIf { it.isNotBlank() }?.let { "@$it" } ?: "Telegram Bot"
            val newCount = _uiState.value.repliedCount
            _uiState.value = _uiState.value.copy(
                statusText = "Faol ($botLabel) — Chatlar kuzatilmoqda",
                lastError = null,
            )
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
                chatTitle = item.chatTitle,
                senderName = item.senderName,
                senderUsername = item.senderUsername,
                userMessage = item.text,
                aiReply = "",
                sourceTag = sourceTag,
                isGroupChat = item.isGroupChat,
                timeStr = timeStr,
                error = errMsg,
                countAsReply = false,
            )
            val botLabel = cfg.botUsername.takeIf { it.isNotBlank() }?.let { "@$it" } ?: "Telegram Bot"
            _uiState.value = _uiState.value.copy(
                lastError = errMsg,
                statusText = "Faol ($botLabel) — Chatlar kuzatilmoqda",
            )
        }
    }

    private fun recordInteraction(
        appCtx: Context,
        chatKey: String,
        chatTitle: String,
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
            chatTitle = chatTitle,
            senderName = senderName,
            senderUsername = senderUsername,
            userMessage = userMessage,
            aiReply = aiReply,
            sourceTag = sourceTag,
            isGroupChat = isGroupChat,
            timestampText = timeStr,
            error = error,
        )
        val updatedLogs = (listOf(logEntry) + _uiState.value.logs).take(40)
        val newCount = if (countAsReply) _uiState.value.repliedCount + 1 else _uiState.value.repliedCount
        val summaries = buildThreadSummaries(updatedLogs)

        _uiState.value = _uiState.value.copy(
            repliedCount = newCount,
            logs = updatedLogs,
            activeChats = summaries,
        )
        saveLogsToPrefs(appCtx, updatedLogs, newCount)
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
                chatTitle = latest.chatTitle.ifBlank { latest.senderName },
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
                        put("chatTitle", log.chatTitle)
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
                            chatTitle = obj.optString("chatTitle").ifBlank { senderName },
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
