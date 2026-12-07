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
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

data class TelegramBotConfig(
    val botToken: String = "",
    val personaPrompt: String = "Men foydalanuvchining shaxsiy Telegram AI yordamchisiman. Savollarga o'zbek tilida aniq, samimiy va foydali javob beraman.",
    val replyMode: String = "all", // "all", "business_only", "bot_only"
    val autoReplyEnabled: Boolean = true,
    val botName: String = "",
    val botUsername: String = "",
    val canConnectToBusiness: Boolean = false,
)

data class TelegramChatLogItem(
    val id: String,
    val chatId: Long,
    val senderName: String,
    val senderUsername: String?,
    val userMessage: String,
    val aiReply: String,
    val isBusinessChat: Boolean,
    val timestampText: String,
    val error: String? = null,
)

data class TelegramBotUiState(
    val config: TelegramBotConfig = TelegramBotConfig(),
    val isRunning: Boolean = false,
    val isTestingConnection: Boolean = false,
    val statusText: String = "To'xtatilgan",
    val lastError: String? = null,
    val repliedCount: Int = 0,
    val activeBusinessConnections: Int = 0,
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
    private const val KEY_CAN_BUSINESS = "can_business"
    private const val KEY_OFFSET = "last_update_offset"

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val api = TelegramBotApiClient()
    private val aiAgent = WorkspaceAiAgent()
    private val chatHistories = ConcurrentHashMap<Long, MutableList<Pair<String, String>>>()

    private var pollingJob: Job? = null
    @Volatile
    private var initialized = false

    private val _uiState = MutableStateFlow(TelegramBotUiState())
    val uiState: StateFlow<TelegramBotUiState> = _uiState.asStateFlow()

    fun init(context: Context) {
        if (initialized) return
        val appCtx = context.applicationContext
        val prefs = appCtx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val loaded = TelegramBotConfig(
            botToken = prefs.getString(KEY_TOKEN, "") ?: "",
            personaPrompt = prefs.getString(
                KEY_PERSONA,
                "Men foydalanuvchining shaxsiy Telegram AI yordamchisiman. Savollarga o'zbek tilida aniq, samimiy va foydali javob beraman."
            ) ?: "",
            replyMode = prefs.getString(KEY_REPLY_MODE, "all") ?: "all",
            autoReplyEnabled = prefs.getBoolean(KEY_AUTO_REPLY, true),
            botName = prefs.getString(KEY_BOT_NAME, "") ?: "",
            botUsername = prefs.getString(KEY_BOT_USERNAME, "") ?: "",
            canConnectToBusiness = prefs.getBoolean(KEY_CAN_BUSINESS, false),
        )
        _uiState.value = _uiState.value.copy(config = loaded)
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
        val cur = _uiState.value.config
        val updated = cur.copy(
            botToken = botToken?.trim() ?: cur.botToken,
            personaPrompt = personaPrompt ?: cur.personaPrompt,
            replyMode = replyMode ?: cur.replyMode,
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
            .putString(KEY_BOT_NAME, cfg.botName)
            .putString(KEY_BOT_USERNAME, cfg.botUsername)
            .putBoolean(KEY_CAN_BUSINESS, cfg.canConnectToBusiness)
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
                    canConnectToBusiness = info.canConnectToBusiness,
                )
                saveConfigToPrefs(appCtx, updated)
                val msg = if (info.canConnectToBusiness) {
                    "@${info.username} ulandi (Business rejimi yoqilgan!)"
                } else {
                    "@${info.username} ulandi!"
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
        val intent = Intent(appCtx, TelegramBotForegroundService::class.java).apply {
            action = TelegramBotForegroundService.ACTION_START_BOT
        }
        ContextCompat.startForegroundService(appCtx, intent)
        return Result.success(Unit)
    }

    fun stopBot(context: Context) {
        init(context)
        val appCtx = context.applicationContext
        pollingJob?.cancel()
        pollingJob = null
        _uiState.value = _uiState.value.copy(
            isRunning = false,
            statusText = "To'xtatilgan",
        )
        val stopIntent = Intent(appCtx, TelegramBotForegroundService::class.java).apply {
            action = TelegramBotForegroundService.ACTION_STOP_BOT
        }
        runCatching { appCtx.stopService(stopIntent) }
    }

    fun clearLogs() {
        chatHistories.clear()
        _uiState.value = _uiState.value.copy(logs = emptyList(), lastError = null)
    }

    fun startPollingLoopFromService(
        serviceContext: Context,
        onNotificationUpdate: (title: String, text: String) -> Unit,
        onFatalStop: () -> Unit,
    ) {
        init(serviceContext)
        val appCtx = serviceContext.applicationContext
        configureAppCheck(appCtx, null)

        pollingJob?.cancel()
        pollingJob = scope.launch {
            val prefs = appCtx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            var offset = prefs.getLong(KEY_OFFSET, 0L)

            _uiState.value = _uiState.value.copy(
                isRunning = true,
                statusText = "Telegramga ulanmoqda...",
                lastError = null,
            )

            try {
                val initialToken = _uiState.value.config.botToken.trim()
                val me = api.getMe(initialToken)
                val syncedConfig = _uiState.value.config.copy(
                    botName = me.firstName,
                    botUsername = me.username,
                    canConnectToBusiness = me.canConnectToBusiness,
                )
                saveConfigToPrefs(appCtx, syncedConfig)
                runCatching { api.deleteWebhook(initialToken, dropPendingUpdates = false) }

                _uiState.value = _uiState.value.copy(
                    config = syncedConfig,
                    isRunning = true,
                    statusText = "Faol (@${me.username}) — Xabarlar kutilmoqda",
                    lastError = null,
                )
                onNotificationUpdate(
                    "Telegram AI Bot faol (@${me.username})",
                    "Xabarlar kutilmoqda • Javoblar: ${_uiState.value.repliedCount}"
                )

                while (isActive) {
                    val cfg = _uiState.value.config
                    val token = cfg.botToken.trim()
                    if (token.isBlank()) break

                    try {
                        val batch = api.getUpdates(token, offset = offset, timeoutSeconds = 20)
                        if (batch.nextOffset > offset) {
                            offset = batch.nextOffset
                            prefs.edit().putLong(KEY_OFFSET, offset).apply()
                        }
                        if (batch.activeBusinessConnections > 0) {
                            _uiState.value = _uiState.value.copy(
                                activeBusinessConnections = batch.activeBusinessConnections
                            )
                        }

                        for (item in batch.messages) {
                            if (!isActive) break
                            handleIncomingUpdate(
                                token = token,
                                cfg = _uiState.value.config,
                                item = item,
                                onNotificationUpdate = onNotificationUpdate,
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
                        onFatalStop()
                        return@launch
                    } catch (e: TelegramBotConflictException) {
                        Log.w(TAG, "Polling conflict: ${e.message}")
                        _uiState.value = _uiState.value.copy(
                            statusText = "Qayta ulanilmoqda (conflict)...",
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
                onFatalStop()
            }
        }
    }

    private suspend fun handleIncomingUpdate(
        token: String,
        cfg: TelegramBotConfig,
        item: TelegramUpdateItem,
        onNotificationUpdate: (title: String, text: String) -> Unit,
    ) {
        val isBusiness = item.businessConnectionId != null
        when (cfg.replyMode) {
            "business_only" -> if (!isBusiness) return
            "bot_only" -> if (isBusiness) return
        }

        val timeStr = SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date())

        // Handle slash commands in normal bot chat
        if (!isBusiness && item.text.startsWith("/")) {
            val cmd = item.text.substringBefore(" ").lowercase(Locale.ROOT)
            when (cmd) {
                "/clear" -> {
                    chatHistories.remove(item.chatId)
                    val reply = "Suhbat xotirasi tozalandi. Yangi savolingizni yozishingiz mumkin!"
                    runCatching { api.sendMessage(token, item.chatId, reply, item.messageId, null) }
                    appendLog(item, reply, isBusiness = false, timeStr = timeStr)
                    return
                }
                "/start", "/help" -> {
                    val reply = "Assalomu alaykum, ${item.senderName}! Men sun'iy intellekt yordamchisiman. Menga istalgan savolingizni yozing — darhol javob beraman. Xotirani tozalash uchun /clear buyrug'idan foydalaning."
                    runCatching { api.sendMessage(token, item.chatId, reply, item.messageId, null) }
                    appendLog(item, reply, isBusiness = false, timeStr = timeStr)
                    return
                }
            }
        }

        if (!cfg.autoReplyEnabled) {
            appendLog(
                item = item,
                aiReply = "(Avtomatik javob o'chirilgan — faqat qayd etildi)",
                isBusiness = isBusiness,
                timeStr = timeStr,
            )
            return
        }

        _uiState.value = _uiState.value.copy(
            statusText = "${item.senderName} uchun AI javob yozmoqda..."
        )

        try {
            api.sendChatAction(token, item.chatId, "typing", item.businessConnectionId)
            val history = chatHistories.getOrPut(item.chatId) { mutableListOf() }
            val snapshotHistory = synchronized(history) { history.toList() }

            val aiReply = aiAgent.generateTelegramReply(
                senderName = item.senderName,
                incomingText = item.text,
                chatHistory = snapshotHistory,
                botPersonaPrompt = cfg.personaPrompt,
                isBusinessAccountChat = isBusiness,
                languageCode = "uz",
            )

            api.sendMessage(
                botToken = token,
                chatId = item.chatId,
                text = aiReply,
                replyToMessageId = item.messageId,
                businessConnectionId = item.businessConnectionId,
            )

            synchronized(history) {
                history.add("user" to item.text)
                history.add("model" to aiReply)
                while (history.size > 12) {
                    history.removeAt(0)
                }
            }

            val newCount = _uiState.value.repliedCount + 1
            appendLog(item, aiReply, isBusiness = isBusiness, timeStr = timeStr)
            val botLabel = cfg.botUsername.takeIf { it.isNotBlank() }?.let { "@$it" } ?: "Telegram Bot"
            _uiState.value = _uiState.value.copy(
                repliedCount = newCount,
                statusText = "Faol ($botLabel) — Xabarlar kutilmoqda",
                lastError = null,
            )
            onNotificationUpdate(
                "Telegram AI Bot faol ($botLabel)",
                "Oxirgi javob: ${item.senderName} • Jami: $newCount"
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val errMsg = e.localizedMessage ?: "Javob yuborishda xatolik"
            Log.e(TAG, "Failed handling Telegram message from ${item.senderName}", e)
            appendLog(item, aiReply = "", isBusiness = isBusiness, timeStr = timeStr, error = errMsg)
            _uiState.value = _uiState.value.copy(
                lastError = errMsg,
                statusText = "Faol — Xabarlar kutilmoqda",
            )
        }
    }

    private fun appendLog(
        item: TelegramUpdateItem,
        aiReply: String,
        isBusiness: Boolean,
        timeStr: String,
        error: String? = null,
    ) {
        val logEntry = TelegramChatLogItem(
            id = "${item.updateId}_${System.nanoTime()}",
            chatId = item.chatId,
            senderName = item.senderName,
            senderUsername = item.senderUsername,
            userMessage = item.text,
            aiReply = aiReply,
            isBusinessChat = isBusiness,
            timestampText = timeStr,
            error = error,
        )
        val updatedLogs = (listOf(logEntry) + _uiState.value.logs).take(40)
        _uiState.value = _uiState.value.copy(logs = updatedLogs)
    }
}
