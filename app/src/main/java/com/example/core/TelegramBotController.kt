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
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import kotlin.random.Random

data class TelegramBotConfig(
    val botToken: String = "",
    val personaPrompt: String = "Men foydalanuvchining Telegram AI yordamchisiman. Rasmlarni tahlil qilaman, kunlik rejalar, Gmail va Drive fayllari bilan yordam beraman.",
    val replyMode: String = "all", // "all", "private_only", "group_only", "business_only"
    val autoReplyEnabled: Boolean = true,
    val botName: String = "",
    val botUsername: String = "",
    val canReadAllGroupMessages: Boolean = false,
    val canConnectToBusiness: Boolean = false,
    val ownerUserId: Long = 0L,
    val ownerPrivateChatId: Long = 0L,
    val ownerName: String = "",
    val pairingCode: String = "",
    val dailyBriefingEnabled: Boolean = true,
    val dailyBriefingHour: Int = 8,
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
    val sourceTag: String, // "TG Business", "Bot Chat", "Kunlik Reja"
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
)

data class TelegramBotUiState(
    val config: TelegramBotConfig = TelegramBotConfig(),
    val isRunning: Boolean = false,
    val isTestingConnection: Boolean = false,
    val isSendingBriefing: Boolean = false,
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
    private const val KEY_OWNER_USER_ID = "owner_user_id"
    private const val KEY_OWNER_CHAT_ID = "owner_private_chat_id"
    private const val KEY_OWNER_NAME = "owner_name"
    private const val KEY_PAIRING_CODE = "pairing_code"
    private const val KEY_DAILY_BRIEFING = "daily_briefing_enabled"
    private const val KEY_DAILY_BRIEFING_HOUR = "daily_briefing_hour"
    private const val KEY_LAST_BRIEFING_DATE = "last_briefing_date"
    private const val KEY_REPLIED_COUNT = "replied_count"
    private const val KEY_LOGS_JSON = "chat_logs_json"

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val api = TelegramBotApiClient()
    private val aiAgent = WorkspaceAiAgent()
    private val workspaceExecutor = TelegramWorkspaceExecutor(aiAgent = aiAgent)
    private val chatHistories = ConcurrentHashMap<String, MutableList<Pair<String, String>>>()

    private var pollingJob: Job? = null
    private var activePollingToken: String? = null
    private var lastBriefingCheckMs: Long = 0L

    @Volatile
    private var notificationUpdater: ((title: String, text: String) -> Unit)? = null

    @Volatile
    private var fatalStopCallback: (() -> Unit)? = null

    @Volatile
    private var initialized = false

    private val _uiState = MutableStateFlow(TelegramBotUiState())
    val uiState: StateFlow<TelegramBotUiState> = _uiState.asStateFlow()

    fun updateCachedWorkspaceToken(token: String?) {
        workspaceExecutor.updateCachedToken(token)
    }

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
        val code = prefs.getString(KEY_PAIRING_CODE, null)?.takeIf { it.length == 6 }
            ?: Random.nextInt(100000, 999999).toString().also {
                prefs.edit().putString(KEY_PAIRING_CODE, it).apply()
            }

        val loaded = TelegramBotConfig(
            botToken = prefs.getString(KEY_TOKEN, "") ?: "",
            personaPrompt = prefs.getString(
                KEY_PERSONA,
                "Men foydalanuvchining Telegram AI yordamchisiman. Rasmlarni tahlil qilaman, kunlik rejalar, Gmail va Drive fayllari bilan yordam beraman."
            ) ?: "",
            replyMode = savedReplyMode,
            autoReplyEnabled = prefs.getBoolean(KEY_AUTO_REPLY, true),
            botName = prefs.getString(KEY_BOT_NAME, "") ?: "",
            botUsername = prefs.getString(KEY_BOT_USERNAME, "") ?: "",
            canReadAllGroupMessages = prefs.getBoolean(KEY_CAN_READ_GROUPS, false),
            canConnectToBusiness = prefs.getBoolean(KEY_CAN_BUSINESS, false),
            ownerUserId = prefs.getLong(KEY_OWNER_USER_ID, 0L),
            ownerPrivateChatId = prefs.getLong(KEY_OWNER_CHAT_ID, 0L),
            ownerName = prefs.getString(KEY_OWNER_NAME, "") ?: "",
            pairingCode = code,
            dailyBriefingEnabled = prefs.getBoolean(KEY_DAILY_BRIEFING, true),
            dailyBriefingHour = prefs.getInt(KEY_DAILY_BRIEFING_HOUR, 8).coerceIn(5, 22),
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

    fun updateSettings(
        context: Context,
        botToken: String? = null,
        personaPrompt: String? = null,
        replyMode: String? = null,
        autoReplyEnabled: Boolean? = null,
        dailyBriefingEnabled: Boolean? = null,
        dailyBriefingHour: Int? = null,
    ) {
        init(context)
        val appCtx = context.applicationContext
        val cur = _uiState.value.config
        val updated = cur.copy(
            botToken = botToken?.trim() ?: cur.botToken,
            personaPrompt = personaPrompt ?: cur.personaPrompt,
            replyMode = replyMode?.let { normalizeReplyMode(it) } ?: cur.replyMode,
            autoReplyEnabled = autoReplyEnabled ?: cur.autoReplyEnabled,
            dailyBriefingEnabled = dailyBriefingEnabled ?: cur.dailyBriefingEnabled,
            dailyBriefingHour = dailyBriefingHour?.coerceIn(5, 22) ?: cur.dailyBriefingHour,
        )
        saveConfigToPrefs(appCtx, updated)
        _uiState.value = _uiState.value.copy(config = updated, lastError = null)
    }

    fun assignOwnerFromThread(context: Context, thread: TelegramChatThreadSummary) {
        init(context)
        val appCtx = context.applicationContext
        val targetUserId = if (thread.senderId > 0L) thread.senderId else if (!thread.isGroupChat) thread.chatId else 0L
        if (targetUserId <= 0L) return
        val privateChat = if (!thread.isGroupChat) thread.chatId else _uiState.value.config.ownerPrivateChatId
        val updated = _uiState.value.config.copy(
            ownerUserId = targetUserId,
            ownerPrivateChatId = privateChat,
            ownerName = thread.senderName.ifBlank { thread.chatTitle },
        )
        saveConfigToPrefs(appCtx, updated)
        _uiState.value = _uiState.value.copy(config = updated, lastError = null)
    }

    fun clearOwner(context: Context) {
        init(context)
        val appCtx = context.applicationContext
        val updated = _uiState.value.config.copy(
            ownerUserId = 0L,
            ownerPrivateChatId = 0L,
            ownerName = "",
        )
        saveConfigToPrefs(appCtx, updated)
        _uiState.value = _uiState.value.copy(config = updated)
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
            .putLong(KEY_OWNER_USER_ID, cfg.ownerUserId)
            .putLong(KEY_OWNER_CHAT_ID, cfg.ownerPrivateChatId)
            .putString(KEY_OWNER_NAME, cfg.ownerName)
            .putString(KEY_PAIRING_CODE, cfg.pairingCode)
            .putBoolean(KEY_DAILY_BRIEFING, cfg.dailyBriefingEnabled)
            .putInt(KEY_DAILY_BRIEFING_HOUR, cfg.dailyBriefingHour)
            .apply()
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
                val msg = if (info.canReadAllGroupMessages) {
                    "@${info.username} ulandi (Guruh va shaxsiy chatlar tayyor)!"
                } else {
                    "@${info.username} ulandi! Guruhlar uchun Group Privacy ni o'chiring yoki botni Admin qiling."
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

    fun sendDailyBriefingNow(context: Context, onResult: (Result<String>) -> Unit = {}) {
        init(context)
        val appCtx = context.applicationContext
        val cfg = _uiState.value.config
        val token = cfg.botToken.trim()
        if (token.isBlank() || !token.contains(":")) {
            val msg = "Avval Bot Token kiriting."
            onResult(Result.failure(IllegalArgumentException(msg)))
            return
        }
        val targetChatId = cfg.ownerPrivateChatId.takeIf { it != 0L } ?: cfg.ownerUserId.takeIf { it > 0L }
        if (targetChatId == null) {
            val msg = "Avval Telegramda botingizga `/admin ${cfg.pairingCode}` yuboring yoki Chatlar ro'yxatidan o'zingizni Admin qiling."
            onResult(Result.failure(IllegalStateException(msg)))
            return
        }

        scope.launch {
            _uiState.value = _uiState.value.copy(isSendingBriefing = true, lastError = null)
            try {
                val briefingRes = workspaceExecutor.buildDailyPlanBriefing(appCtx)
                val briefingText = briefingRes.getOrThrow()
                api.sendMessage(token, targetChatId, briefingText)

                val todayStr = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())
                appCtx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
                    .putString(KEY_LAST_BRIEFING_DATE, todayStr)
                    .apply()

                val timeStr = SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date())
                recordInteraction(
                    appCtx = appCtx,
                    chatKey = "bot_$targetChatId",
                    chatId = targetChatId,
                    chatTitle = cfg.ownerName.ifBlank { "Kunlik Reja" },
                    senderId = cfg.ownerUserId,
                    senderName = cfg.ownerName.ifBlank { "Admin" },
                    senderUsername = null,
                    userMessage = "Kunlik rejalar hisoboti",
                    aiReply = briefingText,
                    sourceTag = "Kunlik Reja",
                    isGroupChat = false,
                    timeStr = timeStr,
                    error = null,
                    countAsReply = true,
                )
                _uiState.value = _uiState.value.copy(isSendingBriefing = false)
                onResult(Result.success("Bugungi rejalar Telegramingizga yuborildi!"))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val errMsg = e.localizedMessage ?: "Rejalarni yuborib bo'lmadi."
                _uiState.value = _uiState.value.copy(isSendingBriefing = false, lastError = errMsg)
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

                        maybeSendScheduledDailyBriefing(appCtx, currentToken, _uiState.value.config)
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

    private suspend fun maybeSendScheduledDailyBriefing(
        appCtx: Context,
        token: String,
        cfg: TelegramBotConfig,
    ) {
        val now = System.currentTimeMillis()
        if (now - lastBriefingCheckMs < 60_000L) return
        lastBriefingCheckMs = now

        if (!cfg.dailyBriefingEnabled) return
        val targetChatId = cfg.ownerPrivateChatId.takeIf { it != 0L } ?: return
        val cal = Calendar.getInstance()
        if (cal.get(Calendar.HOUR_OF_DAY) < cfg.dailyBriefingHour) return

        val todayStr = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(cal.time)
        val prefs = appCtx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        if (prefs.getString(KEY_LAST_BRIEFING_DATE, "") == todayStr) return

        val briefingRes = workspaceExecutor.buildDailyPlanBriefing(appCtx)
        val briefingText = briefingRes.getOrNull() ?: return
        runCatching {
            api.sendMessage(token, targetChatId, briefingText)
            prefs.edit().putString(KEY_LAST_BRIEFING_DATE, todayStr).apply()
            val timeStr = SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date())
            recordInteraction(
                appCtx = appCtx,
                chatKey = "bot_$targetChatId",
                chatId = targetChatId,
                chatTitle = cfg.ownerName.ifBlank { "Kunlik Reja" },
                senderId = cfg.ownerUserId,
                senderName = cfg.ownerName.ifBlank { "Admin" },
                senderUsername = null,
                userMessage = "Avtomatik kunlik rejalar (${cfg.dailyBriefingHour}:00)",
                aiReply = briefingText,
                sourceTag = "Kunlik Reja",
                isGroupChat = false,
                timeStr = timeStr,
                error = null,
                countAsReply = true,
            )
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

        // Slash commands handling
        if (!isBusiness && item.text.startsWith("/")) {
            val rawParts = item.text.trim().split(Regex("\\s+"))
            val cmd = rawParts.firstOrNull().orEmpty()
                .substringBefore("@")
                .lowercase(Locale.ROOT)
            val arg = rawParts.drop(1).joinToString(" ").trim()

            when (cmd) {
                "/admin" -> {
                    val reply = if (arg == cfg.pairingCode && cfg.pairingCode.isNotBlank()) {
                        val updated = cfg.copy(
                            ownerUserId = item.senderId,
                            ownerPrivateChatId = if (!item.isGroupChat) item.chatId else cfg.ownerPrivateChatId,
                            ownerName = item.senderName,
                        )
                        saveConfigToPrefs(appCtx, updated)
                        _uiState.value = _uiState.value.copy(config = updated)
                        "Tasdiqlandi! Endi siz (${item.senderName}) bot egasisiz. Menga:\n• Rasm yuborib tahlil qildirishingiz\n• Kunlik rejalaringizni so'rashingiz (/rejalar)\n• Gmail xabarlaringizni olishingiz (/gmail)\n• Google Drive fayllaringizni yuklab olishingiz (/drive) mumkin!"
                    } else {
                        "Admin kodi noto'g'ri. Ilovadagi 'TG Bot' bo'limida ko'rsatilgan 6 xonali kodni kiriting (Masalan: /admin 123456) yoki chat ro'yxatidan 'Admin qilish' tugmasini bosing."
                    }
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
                "/clear" -> {
                    chatHistories.remove(chatKey)
                    val reply = "Suhbat xotirasi tozalandi. Yangi savolingizni yoki rasmingizni yuborishingiz mumkin!"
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
                    val adminHint = if (cfg.ownerUserId == 0L) {
                        "\n\nAdmin sifatida ulanish uchun ilovada ko'rsatilgan kod bilan `/admin <kod>` yuboring."
                    } else ""
                    val reply = "Assalomu alaykum, ${item.senderName}! Men sun'iy intellekt botman.\n\nImkoniyatlarim:\n• Oddiy suhbat va savol-javob (guruh va shaxsiy chatlarda)\n• Yuborilgan rasmlarni AI orqali tahlil qilish\n• Admin uchun: Kunlik rejalar (/rejalar), Gmail xabarlar (/gmail) va Google Drive fayllar (/drive)$adminHint"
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

        _uiState.value = _uiState.value.copy(
            statusText = "${item.chatTitle} chatiga AI javob tayyorlamoqda..."
        )

        try {
            api.sendChatAction(token, item.chatId, "typing", item.messageThreadId, item.businessConnectionId)
            val history = chatHistories.getOrPut(chatKey) { mutableListOf() }
            val snapshotHistory = synchronized(history) { history.toList() }

            val aiReply: String
            var sentFileNote = ""

            if (item.photoFileId != null) {
                val imgBytes = api.downloadTelegramFile(token, item.photoFileId)
                aiReply = aiAgent.generateTelegramImageReply(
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
                val basePlan = aiAgent.planTools(item.text, "Tashkent")
                val finalPlan = workspaceExecutor.detectExplicitWorkspaceIntent(item.text, basePlan)
                val needsPrivateWorkspace = finalPlan.needsCalendar || finalPlan.needsGmail ||
                    finalPlan.needsDriveSearch || finalPlan.needsDriveAnalysis

                if (needsPrivateWorkspace) {
                    val isAuthorizedOwner = !isBusiness && cfg.ownerUserId != 0L && item.senderId == cfg.ownerUserId
                    if (!isAuthorizedOwner) {
                        aiReply = if (cfg.ownerUserId == 0L) {
                            "Gmail, Google Drive va Kalendar rejalari uchun avval ilovadagi 'TG Bot' bo'limidan o'zingizni Admin qilib tasdiqlang (`/admin ${cfg.pairingCode}`)."
                        } else {
                            "Kechirasiz, Gmail, Google Drive fayllari va shaxsiy kunlik rejalar faqat bot egasi (Admin) uchun himoyalangan."
                        }
                    } else {
                        val outcome = workspaceExecutor.handleOwnerWorkspaceRequest(
                            appCtx = appCtx,
                            telegramApi = api,
                            botToken = token,
                            chatId = item.chatId,
                            replyToMessageId = replyMsgId,
                            messageThreadId = item.messageThreadId,
                            businessConnectionId = item.businessConnectionId,
                            senderName = item.senderName,
                            chatTitle = item.chatTitle,
                            isGroupChat = item.isGroupChat,
                            userText = item.text,
                            plan = finalPlan,
                            history = snapshotHistory,
                            personaPrompt = cfg.personaPrompt,
                        )
                        aiReply = outcome.replyText
                        if (outcome.sentFilesCount > 0) {
                            sentFileNote = " (${outcome.sentFilesCount} ta Drive fayl yuborildi)"
                        }
                    }
                } else {
                    aiReply = aiAgent.generateTelegramReply(
                        senderName = item.senderName,
                        chatTitle = item.chatTitle,
                        isGroupChat = item.isGroupChat,
                        incomingText = item.text,
                        chatHistory = snapshotHistory,
                        botPersonaPrompt = cfg.personaPrompt,
                        languageCode = "uz",
                    )
                }
            }

            api.sendMessage(
                botToken = token,
                chatId = item.chatId,
                text = aiReply,
                replyToMessageId = replyMsgId,
                messageThreadId = item.messageThreadId,
                businessConnectionId = item.businessConnectionId,
            )

            synchronized(history) {
                history.add("user" to displayUserText)
                history.add("model" to aiReply)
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
                aiReply = aiReply + sentFileNote,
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
            _uiState.value = _uiState.value.copy(
                lastError = errMsg,
                statusText = "Faol ($botLabel) — Chatlar kuzatilmoqda",
            )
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
