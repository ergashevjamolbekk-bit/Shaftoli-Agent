package com.example.core

import android.content.Context
import android.util.Log
import com.example.BuildConfig
import com.example.data.ai.OpenAiCompatibleClient
import com.example.data.ai.WebSearchGroundingClient
import com.example.data.ai.WorkspaceAiAgent
import com.example.data.repository.TelegramBotApiClient
import com.example.data.repository.TelegramBotAuthException
import com.example.data.repository.TelegramBotConflictException
import com.example.data.repository.TelegramUpdateItem
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

data class TelegramBotConfig(
    val botToken: String = "",
    val personaPrompt: String = "Siz foydalanuvchilarga yordam beradigan aqlli va xushmuomala assistentsiz. Foydalanuvchi qaysi tilda yozsa, o'sha tilda javob bering. Javoblar aniq, foydali va qisqa bo'lsin.",
    val replyMode: String = "all", // "all", "private_only", "group_only", "business_only"
    val autoReplyEnabled: Boolean = true,
    val botName: String = "",
    val botUsername: String = "",
    val canReadAllGroupMessages: Boolean = false,
    val canConnectToBusiness: Boolean = false,
    val aiProvider: String = "gemini", // "gemini", "gemini_api", "openai", "groq", "openrouter"
    val aiApiKey: String = "",
    val aiBaseUrl: String = "https://api.openai.com/v1",
    val aiModel: String = "gpt-4o-mini",
    val cloudServerUrl: String = "",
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
    private const val KEY_AI_PROVIDER = "ai_provider"
    private const val KEY_AI_API_KEY = "ai_api_key"
    private const val KEY_AI_BASE_URL = "ai_base_url"
    private const val KEY_AI_MODEL = "ai_model"
    private const val KEY_CLOUD_SERVER_URL = "cloud_server_url"
    private const val KEY_REPLIED_COUNT = "replied_count"
    private const val KEY_LOGS_JSON = "chat_logs_json"

    private const val STREAM_EDIT_INTERVAL_MS = 1_350L
    private const val MIN_FIRST_STREAM_CHARS = 24
    private const val MIN_STREAM_EDIT_DELTA_CHARS = 32
    private const val MAX_SINGLE_MESSAGE_CHARS = 3900
    private const val PER_MESSAGE_TURN_TIMEOUT_MS = 65_000L

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val api = TelegramBotApiClient()
    private val aiAgent = WorkspaceAiAgent()
    private val openAiClient = OpenAiCompatibleClient()
    private val webSearchClient = WebSearchGroundingClient()
    private val healthClient = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .build()
    private val activeChatJobs = ConcurrentHashMap<String, Job>()
    private val chatQueueLock = Any()
    private val logWriteLock = Any()

    @Volatile
    private var historyStore: TelegramHistoryStore? = null

    private var pollingJob: Job? = null
    private var activePollingToken: String? = null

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

    private fun isUsableAiKey(raw: String?): Boolean {
        val key = raw?.trim().orEmpty()
        return key.length >= 10 && !key.startsWith("REPLACE") && !key.startsWith("sk-xxx")
    }

    private fun normalizeProvider(raw: String?): String = when (raw) {
        "openai", "groq", "openrouter", "gemini", "gemini_api" -> raw
        else -> "gemini"
    }

    internal fun defaultBaseUrlForProvider(provider: String): String = when (normalizeProvider(provider)) {
        "gemini_api" -> "https://generativelanguage.googleapis.com/v1beta"
        "groq" -> "https://api.groq.com/openai/v1"
        "openrouter" -> "https://openrouter.ai/api/v1"
        "openai" -> "https://api.openai.com/v1"
        else -> "https://generativelanguage.googleapis.com/v1beta/openai/"
    }

    internal fun defaultModelForProvider(provider: String): String = when (normalizeProvider(provider)) {
        "gemini_api" -> "gemini-3.5-flash-lite"
        "groq" -> "llama-3.3-70b-versatile"
        "openrouter" -> "openai/gpt-4o-mini"
        "openai" -> "gpt-4o-mini"
        else -> "gemini-3.5-flash-lite"
    }

    internal fun inferProviderForKey(rawKey: String?): String? {
        val key = rawKey?.trim().orEmpty()
        return when {
            key.startsWith("AIza") -> "gemini_api"
            key.startsWith("gsk_") -> "groq"
            key.startsWith("sk-or-") -> "openrouter"
            key.startsWith("sk-") -> "openai"
            else -> null
        }
    }

    private fun providerApiKeyPref(provider: String) = "${KEY_AI_API_KEY}_${normalizeProvider(provider)}"
    private fun providerBaseUrlPref(provider: String) = "${KEY_AI_BASE_URL}_${normalizeProvider(provider)}"
    private fun providerModelPref(provider: String) = "${KEY_AI_MODEL}_${normalizeProvider(provider)}"

    internal fun isUrlCompatibleWithProvider(url: String, provider: String): Boolean {
        val low = url.trim().lowercase(Locale.ROOT)
        if (!low.startsWith("http")) return false
        return when (normalizeProvider(provider)) {
            "gemini_api", "gemini" -> "googleapis.com" in low
            "groq" -> "groq.com" in low
            "openrouter" -> "openrouter.ai" in low
            "openai" -> "groq.com" !in low && "openrouter.ai" !in low && "googleapis.com" !in low
            else -> true
        }
    }

    internal fun isModelCompatibleWithProvider(model: String, provider: String): Boolean {
        val low = model.trim().lowercase(Locale.ROOT)
        if (low.isBlank()) return false
        return when (normalizeProvider(provider)) {
            "gemini_api", "gemini" -> low.startsWith("gemini")
            "groq" -> !low.startsWith("gemini") && !low.startsWith("gpt-") && !low.contains("/")
            "openrouter" -> true
            "openai" -> !low.startsWith("gemini") && !low.contains("llama") && !low.contains("mixtral")
            else -> true
        }
    }

    internal fun isKeyCompatibleWithProvider(key: String, provider: String): Boolean {
        val inferred = inferProviderForKey(key) ?: return true
        val normProvider = normalizeProvider(provider)
        return inferred == normProvider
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

        val savedProvider = normalizeProvider(prefs.getString(KEY_AI_PROVIDER, "gemini"))
        val legacyAiKey = prefs.getString(KEY_AI_API_KEY, "")?.trim().orEmpty()
        val legacyBaseUrl = prefs.getString(KEY_AI_BASE_URL, "")?.trim().orEmpty()
        val legacyModel = prefs.getString(KEY_AI_MODEL, "")?.trim().orEmpty()

        // Migrate legacy single shared key/url/model cleanly into per-provider slots without leaking Groq keys into Gemini
        val inferredLegacyOwner = inferProviderForKey(legacyAiKey)
        if (legacyAiKey.isNotBlank() && isUsableAiKey(legacyAiKey)) {
            val targetOwner = inferredLegacyOwner ?: savedProvider
            if (prefs.getString(providerApiKeyPref(targetOwner), "").isNullOrBlank()) {
                prefs.edit().putString(providerApiKeyPref(targetOwner), legacyAiKey).apply()
            }
            if (targetOwner == savedProvider) {
                if (isUrlCompatibleWithProvider(legacyBaseUrl, targetOwner) &&
                    prefs.getString(providerBaseUrlPref(targetOwner), "").isNullOrBlank()
                ) {
                    prefs.edit().putString(providerBaseUrlPref(targetOwner), legacyBaseUrl).apply()
                }
                if (isModelCompatibleWithProvider(legacyModel, targetOwner) &&
                    prefs.getString(providerModelPref(targetOwner), "").isNullOrBlank()
                ) {
                    prefs.edit().putString(providerModelPref(targetOwner), legacyModel).apply()
                }
            }
        }

        val secretAiKey = BuildConfig.AI_API_KEY.trim().takeIf { isUsableAiKey(it) }.orEmpty()
        val perProviderKey = prefs.getString(providerApiKeyPref(savedProvider), "")?.trim().orEmpty()
        val candidateKey = when {
            perProviderKey.isNotBlank() && isKeyCompatibleWithProvider(perProviderKey, savedProvider) -> perProviderKey
            legacyAiKey.isNotBlank() && isKeyCompatibleWithProvider(legacyAiKey, savedProvider) && savedProvider != "gemini" -> legacyAiKey
            secretAiKey.isNotBlank() && isKeyCompatibleWithProvider(secretAiKey, savedProvider) && savedProvider != "gemini" -> secretAiKey
            else -> ""
        }
        val rawProviderUrl = prefs.getString(providerBaseUrlPref(savedProvider), "")?.trim().orEmpty()
            .ifBlank { legacyBaseUrl }
        val resolvedBaseUrl = if (isUrlCompatibleWithProvider(rawProviderUrl, savedProvider)) {
            rawProviderUrl
        } else {
            defaultBaseUrlForProvider(savedProvider)
        }
        val rawProviderModel = prefs.getString(providerModelPref(savedProvider), "")?.trim().orEmpty()
            .ifBlank { legacyModel }
        val resolvedModel = if (isModelCompatibleWithProvider(rawProviderModel, savedProvider)) {
            rawProviderModel
        } else {
            defaultModelForProvider(savedProvider)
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
            aiProvider = savedProvider,
            aiApiKey = candidateKey,
            aiBaseUrl = resolvedBaseUrl,
            aiModel = resolvedModel,
            cloudServerUrl = prefs.getString(KEY_CLOUD_SERVER_URL, "")?.trim().orEmpty(),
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

    fun switchAiProvider(
        context: Context,
        newProvider: String,
        currentApiKey: String,
        currentBaseUrl: String,
        currentModel: String,
    ): TelegramBotConfig {
        init(context)
        val appCtx = context.applicationContext
        val prefs = appCtx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val targetProvider = normalizeProvider(newProvider)
        val previousConfig = _uiState.value.config
        val prevProvider = normalizeProvider(previousConfig.aiProvider)

        // Persist the outgoing provider's unsaved draft strictly in its own slot (never into the new provider)
        if (prevProvider != "gemini" && prevProvider != targetProvider) {
            val trimmedPrevKey = currentApiKey.trim()
            val keyOwner = inferProviderForKey(trimmedPrevKey)
            val editor = prefs.edit()
            if (trimmedPrevKey.isBlank() || keyOwner == null || keyOwner == prevProvider) {
                editor.putString(providerApiKeyPref(prevProvider), trimmedPrevKey)
            } else if (keyOwner != targetProvider) {
                editor.putString(providerApiKeyPref(keyOwner), trimmedPrevKey)
            }
            if (isUrlCompatibleWithProvider(currentBaseUrl, prevProvider)) {
                editor.putString(providerBaseUrlPref(prevProvider), currentBaseUrl.trim())
            }
            if (isModelCompatibleWithProvider(currentModel, prevProvider)) {
                editor.putString(providerModelPref(prevProvider), currentModel.trim())
            }
            editor.apply()
        }

        val loadedKey = if (targetProvider == "gemini") {
            ""
        } else {
            val stored = prefs.getString(providerApiKeyPref(targetProvider), "")?.trim().orEmpty()
            if (isKeyCompatibleWithProvider(stored, targetProvider)) stored else ""
        }
        val storedUrl = prefs.getString(providerBaseUrlPref(targetProvider), "")?.trim().orEmpty()
        val loadedUrl = if (isUrlCompatibleWithProvider(storedUrl, targetProvider)) {
            storedUrl
        } else {
            defaultBaseUrlForProvider(targetProvider)
        }
        val storedModel = prefs.getString(providerModelPref(targetProvider), "")?.trim().orEmpty()
        val loadedModel = if (isModelCompatibleWithProvider(storedModel, targetProvider)) {
            storedModel
        } else {
            defaultModelForProvider(targetProvider)
        }

        val nextCfg = previousConfig.copy(
            aiProvider = targetProvider,
            aiApiKey = loadedKey,
            aiBaseUrl = loadedUrl,
            aiModel = loadedModel,
        )
        _uiState.update { it.copy(config = nextCfg, lastError = null) }
        saveConfigToPrefs(appCtx, nextCfg)
        return nextCfg
    }

    fun updateSettings(
        context: Context,
        botToken: String? = null,
        personaPrompt: String? = null,
        replyMode: String? = null,
        autoReplyEnabled: Boolean? = null,
        aiProvider: String? = null,
        aiApiKey: String? = null,
        aiBaseUrl: String? = null,
        aiModel: String? = null,
        cloudServerUrl: String? = null,
    ) {
        init(context)
        val appCtx = context.applicationContext
        var updatedCfg = _uiState.value.config
        _uiState.update { state ->
            val cur = state.config
            val resolvedProvider = aiProvider?.let { normalizeProvider(it) } ?: cur.aiProvider
            val trimmedKey = aiApiKey?.trim() ?: cur.aiApiKey
            val trimmedUrl = aiBaseUrl?.trim() ?: cur.aiBaseUrl
            val trimmedModel = aiModel?.trim() ?: cur.aiModel
            updatedCfg = cur.copy(
                botToken = botToken?.trim() ?: cur.botToken,
                personaPrompt = personaPrompt ?: cur.personaPrompt,
                replyMode = replyMode?.let { normalizeReplyMode(it) } ?: cur.replyMode,
                autoReplyEnabled = autoReplyEnabled ?: cur.autoReplyEnabled,
                aiProvider = resolvedProvider,
                aiApiKey = trimmedKey,
                aiBaseUrl = trimmedUrl,
                aiModel = trimmedModel,
                cloudServerUrl = cloudServerUrl?.trim() ?: cur.cloudServerUrl,
            )
            state.copy(config = updatedCfg, lastError = null)
        }
        saveConfigToPrefs(appCtx, updatedCfg)
    }

    private fun saveConfigToPrefs(context: Context, cfg: TelegramBotConfig) {
        val editor = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
            .putString(KEY_TOKEN, cfg.botToken)
            .putString(KEY_PERSONA, cfg.personaPrompt)
            .putString(KEY_REPLY_MODE, cfg.replyMode)
            .putBoolean(KEY_AUTO_REPLY, cfg.autoReplyEnabled)
            .putString(KEY_BOT_NAME, cfg.botName)
            .putString(KEY_BOT_USERNAME, cfg.botUsername)
            .putBoolean(KEY_CAN_READ_GROUPS, cfg.canReadAllGroupMessages)
            .putBoolean(KEY_CAN_BUSINESS, cfg.canConnectToBusiness)
            .putString(KEY_AI_PROVIDER, cfg.aiProvider)
            .putString(KEY_AI_API_KEY, cfg.aiApiKey)
            .putString(KEY_AI_BASE_URL, cfg.aiBaseUrl)
            .putString(KEY_AI_MODEL, cfg.aiModel)
            .putString(KEY_CLOUD_SERVER_URL, cfg.cloudServerUrl)

        if (cfg.aiProvider != "gemini") {
            if (isKeyCompatibleWithProvider(cfg.aiApiKey, cfg.aiProvider)) {
                editor.putString(providerApiKeyPref(cfg.aiProvider), cfg.aiApiKey)
            }
            if (isUrlCompatibleWithProvider(cfg.aiBaseUrl, cfg.aiProvider)) {
                editor.putString(providerBaseUrlPref(cfg.aiProvider), cfg.aiBaseUrl)
            }
            if (isModelCompatibleWithProvider(cfg.aiModel, cfg.aiProvider)) {
                editor.putString(providerModelPref(cfg.aiProvider), cfg.aiModel)
            }
        }
        editor.apply()
    }

    fun buildCloudEnvTemplate(): String {
        val cfg = _uiState.value.config
        val (baseUrl, model) = when (cfg.aiProvider) {
            "openai", "groq", "openrouter" -> cfg.aiBaseUrl to cfg.aiModel
            "gemini_api" -> "https://generativelanguage.googleapis.com/v1beta/openai/" to cfg.aiModel.ifBlank { "gemini-3.5-flash-lite" }
            else -> "https://generativelanguage.googleapis.com/v1beta/openai/" to "gemini-3.5-flash-lite"
        }
        val safeUrl = cfg.cloudServerUrl.trim().trimEnd('/')
        val cleanPersona = cfg.personaPrompt.replace("\n", " ").trim()
        return buildString {
            appendLine("TELEGRAM_BOT_TOKEN=REPLACE_WITH_YOUR_BOT_TOKEN")
            appendLine("AI_API_KEY=REPLACE_WITH_YOUR_AI_API_KEY")
            appendLine("AI_BASE_URL=$baseUrl")
            appendLine("AI_MODEL=$model")
            appendLine("REPLY_MODE=${cfg.replyMode}")
            appendLine("GROUP_REPLY_ALL=true")
            if (safeUrl.startsWith("http")) {
                appendLine("WEBHOOK_URL=$safeUrl")
            } else {
                appendLine("WEBHOOK_URL=")
            }
            appendLine("SYSTEM_PROMPT=$cleanPersona")
        }
    }

    fun checkCloudServerHealth(
        context: Context,
        rawUrl: String,
        onResult: (Result<String>) -> Unit,
    ) {
        init(context)
        val trimmed = rawUrl.trim().trimEnd('/')
        if (!trimmed.startsWith("http://") && !trimmed.startsWith("https://")) {
            onResult(Result.failure(IllegalArgumentException("To'liq HTTPS manzil kiriting (masalan: https://my-bot.onrender.com)")))
            return
        }
        val healthUrl = if (trimmed.endsWith("/health")) trimmed else "$trimmed/health"
        scope.launch {
            val result = runCatching {
                withContext(Dispatchers.IO) {
                    val req = Request.Builder().url(healthUrl).get().build()
                    healthClient.newCall(req).execute().use { resp ->
                        val body = resp.body?.string().orEmpty()
                        if (!resp.isSuccessful) {
                            error("Server javobi: HTTP ${resp.code}")
                        }
                        val json = runCatching { JSONObject(body) }.getOrNull()
                        val mode = json?.optString("mode").orEmpty().ifBlank { "online" }
                        val model = json?.optString("model").orEmpty()
                        val uptime = json?.optLong("uptime_sec", -1L) ?: -1L
                        val uptimePart = if (uptime >= 0L) " • Uptime: ${uptime}s" else ""
                        val modelPart = if (model.isNotBlank()) " • Model: $model" else ""
                        "Bulutli server 24/7 faol ($mode$modelPart$uptimePart)"
                    }
                }
            }
            onResult(result)
        }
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
        val cfg = _uiState.value.config
        val token = cfg.botToken.trim()
        if (token.isBlank() || !token.contains(":")) {
            val msg = "Botni yoqish uchun avval @BotFather tokenini kiriting."
            _uiState.update { it.copy(lastError = msg) }
            return Result.failure(IllegalArgumentException(msg))
        }
        if (cfg.aiProvider != "gemini" && !isUsableAiKey(cfg.aiApiKey)) {
            val msg = "Tanlangan AI (${cfg.aiProvider.uppercase()}) uchun API kalit kiriting yoki 'Gemini + Qidiruv (Bepul)' ni tanlang."
            _uiState.update { it.copy(lastError = msg) }
            return Result.failure(IllegalArgumentException(msg))
        }
        if (cfg.aiProvider != "gemini" && !isKeyCompatibleWithProvider(cfg.aiApiKey, cfg.aiProvider)) {
            val detected = inferProviderForKey(cfg.aiApiKey)?.uppercase() ?: "boshqa xizmat"
            val msg = "Kiritilgan API kalit $detected ga tegishli. Tanlangan rejim (${cfg.aiProvider}) uchun mos API kalit kiriting."
            _uiState.update { it.copy(lastError = msg) }
            return Result.failure(IllegalArgumentException(msg))
        }

        appCtx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
            .putBoolean(KEY_BOT_ENABLED, true)
            .apply()

        ensurePollingLoop(appCtx)

        return Result.success(Unit)
    }

    fun stopBot(context: Context) {
        init(context)
        val appCtx = context.applicationContext
        appCtx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
            .putBoolean(KEY_BOT_ENABLED, false)
            .apply()

        pollingJob?.cancel()
        pollingJob = null
        activePollingToken = null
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
                        statusText = "Faol (@${me.username}) — Ilova ichida ishlamoqda",
                        lastError = null,
                    )
                }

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

                        for (item in batch.messages) {
                            if (!isActive) break
                            val isBusiness = item.businessConnectionId != null
                            val chatKey = if (isBusiness) "biz_${item.chatId}" else "bot_${item.chatId}"
                            synchronized(chatQueueLock) {
                                val previousJob = activeChatJobs[chatKey]
                                val nextJob = scope.launch {
                                    runCatching { previousJob?.join() }
                                    handleIncomingBotUpdate(
                                        appCtx = appCtx,
                                        token = currentToken,
                                        cfg = _uiState.value.config,
                                        item = item,
                                    )
                                }
                                activeChatJobs[chatKey] = nextJob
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
            }
        }
    }

    private fun buildReplyFlow(
        cfg: TelegramBotConfig,
        item: TelegramUpdateItem,
        snapshotHistory: List<Pair<String, String>>,
        imgBytes: ByteArray?,
        audioBytes: ByteArray? = null,
        videoBytes: ByteArray? = null,
        effectiveUserText: String = item.text,
    ): Flow<String> {
        val todayStr = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())
        val mediaBytes = imgBytes ?: videoBytes ?: audioBytes
        val mediaMime = when {
            imgBytes != null -> item.photoMimeType
            videoBytes != null -> item.videoMimeType
            audioBytes != null -> item.audioMimeType
            else -> null
        }

        if (cfg.aiProvider == "gemini_api" && isUsableAiKey(cfg.aiApiKey)) {
            val sysPrompt = buildString {
                if (cfg.personaPrompt.isNotBlank()) appendLine(cfg.personaPrompt.trim())
                appendLine("Bugungi sana: $todayStr.")
                if (item.isGroupChat) {
                    appendLine("Telegram guruhi: '${item.chatTitle}'. Foydalanuvchi: '${item.senderName}'.")
                } else {
                    appendLine("Foydalanuvchi: '${item.senderName}'.")
                }
                appendLine(
                    "Sizda jonli Google Qidiruv (google_search) mavjud. Aniq faktlar, universitet yo'nalishlari, kirish ballari, narxlar, qonunlar yoki yangiliklar so'ralganda Google Qidiruv hamda O'zbekiston ta'lim bazalaridan (uzbmb.uz, mandat.uzbmb.uz, oliygoh.uz, infoedu.uz, abituriyent.info, edu.uz, rasmiy .uz saytlar) foydalaning va topilgan barcha yo'nalishlar hamda grant/kontrakt ballarini o'quv yili bilan to'liq ko'rsating. Javobda ** yoki ## kabi belgilarsiz toza oddiy matn ishlating. Foydalanuvchi havola yoki manba so'ramasa, veb-sayt linklarini yozmang."
                )
            }
            return openAiClient.streamGeminiNativeWithSearch(
                apiKey = cfg.aiApiKey,
                baseUrl = cfg.aiBaseUrl,
                model = cfg.aiModel,
                systemPrompt = sysPrompt,
                chatHistory = snapshotHistory,
                userText = effectiveUserText,
                imageBytes = mediaBytes,
                imageMimeType = mediaMime,
            )
        }

        if (cfg.aiProvider != "gemini" && isUsableAiKey(cfg.aiApiKey)) {
            val sysPrompt = buildString {
                if (cfg.personaPrompt.isNotBlank()) appendLine(cfg.personaPrompt.trim())
                appendLine("Bugungi sana: $todayStr.")
                if (item.isGroupChat) {
                    appendLine("Telegram guruhi: '${item.chatTitle}'. Foydalanuvchi: '${item.senderName}'.")
                } else {
                    appendLine("Foydalanuvchi: '${item.senderName}'.")
                }
                appendLine(
                    "Foydalanuvchi qaysi tilda yozsa, o'sha tilda aniq va to'liq javob bering. Agar xabarda jonli qidiruv yoki OTM jadvali natijalari berilgan bo'lsa, o'sha barcha tasdiqlangan yo'nalishlar va grant/kontrakt kirish ballarini to'liq keltiring (o'quv yilini ko'rsating). Javobda ** yoki ## kabi belgilarsiz oddiy matn ishlating. Foydalanuvchi manba/link so'ramasa, javobda veb-sayt havolalarini yozmang."
                )
            }
            return openAiClient.streamChatCompletion(
                apiKey = cfg.aiApiKey,
                baseUrl = cfg.aiBaseUrl,
                model = cfg.aiModel,
                systemPrompt = sysPrompt,
                chatHistory = snapshotHistory,
                userText = effectiveUserText,
                imageBytes = imgBytes,
                imageMimeType = item.photoMimeType,
            )
        }

        return when {
            imgBytes != null -> aiAgent.streamTelegramImageReply(
                senderName = item.senderName,
                chatTitle = item.chatTitle,
                isGroupChat = item.isGroupChat,
                imageBytes = imgBytes,
                imageMimeType = item.photoMimeType ?: "image/jpeg",
                captionPrompt = effectiveUserText,
                chatHistory = snapshotHistory,
                botPersonaPrompt = cfg.personaPrompt,
                languageCode = "uz",
            )
            videoBytes != null -> aiAgent.streamTelegramVideoReply(
                senderName = item.senderName,
                chatTitle = item.chatTitle,
                isGroupChat = item.isGroupChat,
                videoBytes = videoBytes,
                videoMimeType = item.videoMimeType ?: "video/mp4",
                captionPrompt = effectiveUserText,
                chatHistory = snapshotHistory,
                botPersonaPrompt = cfg.personaPrompt,
                languageCode = "uz",
            )
            audioBytes != null -> aiAgent.streamTelegramAudioReply(
                senderName = item.senderName,
                chatTitle = item.chatTitle,
                isGroupChat = item.isGroupChat,
                audioBytes = audioBytes,
                audioMimeType = item.audioMimeType ?: "audio/ogg",
                captionPrompt = effectiveUserText,
                chatHistory = snapshotHistory,
                botPersonaPrompt = cfg.personaPrompt,
                languageCode = "uz",
            )
            else -> aiAgent.streamTelegramReply(
                senderName = item.senderName,
                chatTitle = item.chatTitle,
                isGroupChat = item.isGroupChat,
                incomingText = effectiveUserText,
                chatHistory = snapshotHistory,
                botPersonaPrompt = cfg.personaPrompt,
                languageCode = "uz",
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
        var displayUserText = buildString {
            when {
                item.photoFileId != null -> append("[Rasm] ")
                item.videoFileId != null -> append("[Video] ")
                item.audioFileId != null -> append("[Ovozli xabar] ")
                item.isUnsupportedMedia -> append("[Media] ")
            }
            append(
                item.text.ifBlank {
                    when {
                        item.photoFileId != null -> "(Matnsiz rasm)"
                        item.videoFileId != null -> "(Video xabar)"
                        item.audioFileId != null -> "(Ovozli xabar)"
                        else -> "(Media fayl)"
                    }
                }
            )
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
                    val reply = "Salom, ${item.senderName}! 👋 Men sun'iy intellekt bilan ishlaydigan ko'p funksiyali botman.\n\n" +
                        "Menga savol yozing, rasm, video yoki ovozli xabar yuboring — darhol tushunib javob beraman. Shuningdek, xohlagan odam/narsa rasmini topib yuborishim yoki yangi rasm generatsiya qilib berishim mumkin!\n\n" +
                        "Buyruqlar:\n" +
                        "/reset — suhbat tarixini tozalash\n" +
                        "/help — imkoniyatlar"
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
                    val reply = "Imkoniyatlarim:\n" +
                        "• Matn, ovozli xabar, rasm va videolarni tushunaman.\n" +
                        "• \"Ilon Mask rasmini yubor\" desangiz — internetdan rasm topib yuboraman.\n" +
                        "• \"Kosmosa uchayotgan mashina rasmini generatsiya qil\" desangiz — AI rasm yaratib beraman.\n" +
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
            val reply = "Hozircha matn, ovozli xabar, rasm va videolarni tushunaman. Iltimos, savolingizni shu ko'rinishlarda yuboring."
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

        try {
            _uiState.update {
                it.copy(statusText = "${item.chatTitle} chatiga javob yozilmoqda...")
            }

            scope.launch {
                api.sendChatAction(token, item.chatId, "typing", item.messageThreadId, item.businessConnectionId)
            }

            var sentMessageId: Long? = null
            var lastPublishedText = ""
            var lastPublishTimeMs = 0L
            var editCooldownUntilMs = 0L
            var latestAccumulated = ""
            var handledDirectMedia = false

            withTimeout(PER_MESSAGE_TURN_TIMEOUT_MS) {
                val snapshotHistory = store.getHistory(chatKey)
                val imgBytes = if (item.photoFileId != null) {
                    api.downloadTelegramFile(token, item.photoFileId)
                } else {
                    null
                }
                val rawAudioBytes = if (item.audioFileId != null) {
                    api.downloadTelegramFile(token, item.audioFileId)
                } else {
                    null
                }
                val rawVideoBytes = if (item.videoFileId != null) {
                    if (item.videoFileSizeBytes > TelegramBotApiClient.MAX_TELEGRAM_VIDEO_BYTES.toLong()) {
                        throw IllegalStateException("Video hajmi juda katta (maksimal 18 MB). Qisqaroq video yuboring.")
                    }
                    api.downloadTelegramFile(token, item.videoFileId, TelegramBotApiClient.MAX_TELEGRAM_VIDEO_BYTES)
                } else {
                    null
                }

                var effectiveUserText = item.text
                var audioBytesForAi: ByteArray? = rawAudioBytes
                var videoBytesForAi: ByteArray? = rawVideoBytes

                if (rawAudioBytes != null && cfg.aiProvider != "gemini" && cfg.aiProvider != "gemini_api") {
                    if (cfg.aiProvider == "openrouter") {
                        throw IllegalStateException("OpenRouter ovozli xabarlarni qo'llab-quvvatlamaydi. Ovoz uchun Gemini yoki Groq ni tanlang.")
                    }
                    val transcript = openAiClient.transcribeAudio(
                        apiKey = cfg.aiApiKey,
                        baseUrl = cfg.aiBaseUrl,
                        audioBytes = rawAudioBytes,
                        mimeType = item.audioMimeType ?: "audio/ogg",
                    )
                    effectiveUserText = if (item.text.isNotBlank()) {
                        "${item.text}\n[Ovozli xabar matni]: $transcript"
                    } else {
                        transcript
                    }
                    displayUserText = "[Ovoz] $transcript"
                    audioBytesForAi = null
                }

                if (rawVideoBytes != null && cfg.aiProvider != "gemini" && cfg.aiProvider != "gemini_api") {
                    if (cfg.aiProvider == "openrouter") {
                        throw IllegalStateException("Videoni to'liq ko'rish va tushunish uchun TG Bot sozlamalarida Gemini ni tanlang.")
                    }
                    val transcript = runCatching {
                        openAiClient.transcribeAudio(
                            apiKey = cfg.aiApiKey,
                            baseUrl = cfg.aiBaseUrl,
                            audioBytes = rawVideoBytes,
                            mimeType = item.videoMimeType ?: "video/mp4",
                        )
                    }.getOrDefault("")
                    if (transcript.isBlank()) {
                        throw IllegalStateException("Ushbu provayder videoni ko'ra olmadi. To'liq video tahlili uchun Gemini ni tanlang.")
                    }
                    effectiveUserText = buildString {
                        if (item.text.isNotBlank()) appendLine(item.text)
                        append("[Videodagi nutq matni]: $transcript")
                    }
                    videoBytesForAi = null
                }

                // 1) Runtime AI Image Generation / Editing
                if (audioBytesForAi == null && videoBytesForAi == null &&
                    webSearchClient.isImageGenerationRequest(effectiveUserText, hasAttachedPhoto = imgBytes != null)
                ) {
                    val genPrompt = webSearchClient.extractImageGenerationPrompt(effectiveUserText)
                    scope.launch {
                        api.sendChatAction(token, item.chatId, "upload_photo", item.messageThreadId, item.businessConnectionId)
                    }
                    val (generatedBytes, mime) = when {
                        cfg.aiProvider == "gemini_api" && isUsableAiKey(cfg.aiApiKey) ->
                            openAiClient.generateImageGeminiNative(
                                apiKey = cfg.aiApiKey,
                                baseUrl = cfg.aiBaseUrl,
                                prompt = genPrompt,
                                inputImageBytes = imgBytes,
                                inputImageMimeType = item.photoMimeType,
                            )
                        cfg.aiProvider == "openai" && isUsableAiKey(cfg.aiApiKey) ->
                            openAiClient.generateImageOpenAi(
                                apiKey = cfg.aiApiKey,
                                baseUrl = cfg.aiBaseUrl,
                                prompt = genPrompt,
                            )
                        else -> aiAgent.generateTelegramImage(genPrompt, inputImageBytes = imgBytes) to "image/jpeg"
                    }
                    val caption = "🎨 ${genPrompt.take(240)}"
                    api.sendPhotoBytes(
                        botToken = token,
                        chatId = item.chatId,
                        photoBytes = generatedBytes,
                        mimeType = mime,
                        caption = caption,
                        replyToMessageId = replyMsgId,
                        messageThreadId = item.messageThreadId,
                        businessConnectionId = item.businessConnectionId,
                    )
                    val logReply = "[Yaratilgan rasm] $genPrompt"
                    store.appendTurn(chatKey, displayUserText, logReply)
                    recordInteraction(
                        appCtx = appCtx,
                        chatKey = chatKey,
                        chatId = item.chatId,
                        chatTitle = item.chatTitle,
                        senderId = item.senderId,
                        senderName = item.senderName,
                        senderUsername = item.senderUsername,
                        userMessage = displayUserText,
                        aiReply = logReply,
                        sourceTag = sourceTag,
                        isGroupChat = item.isGroupChat,
                        timeStr = timeStr,
                        error = null,
                        countAsReply = true,
                    )
                    val botLabel = cfg.botUsername.takeIf { it.isNotBlank() }?.let { "@$it" } ?: "Telegram Bot"
                    _uiState.update { it.copy(statusText = "Faol ($botLabel) — Ilova ichida ishlamoqda", lastError = null) }
                    handledDirectMedia = true
                    return@withTimeout
                }

                // 2) Web Image Search (find & send real photo of person/object)
                if (imgBytes == null && audioBytesForAi == null && videoBytesForAi == null &&
                    webSearchClient.isImageSearchRequest(effectiveUserText, hasAttachedPhoto = false)
                ) {
                    val searchQuery = webSearchClient.extractImageSearchQuery(effectiveUserText)
                    val includeSources = webSearchClient.userRequestedSources(effectiveUserText)
                    scope.launch {
                        api.sendChatAction(token, item.chatId, "upload_photo", item.messageThreadId, item.businessConnectionId)
                    }
                    val found = webSearchClient.searchAndDownloadBestImage(effectiveUserText)
                    if (found != null) {
                        val titlePart = found.candidate.title.takeIf { it.isNotBlank() } ?: searchQuery
                        val caption = if (includeSources) {
                            "🖼 ${titlePart.take(180)}\nManba: ${found.candidate.imageUrl.take(200)}"
                        } else {
                            "🖼 ${titlePart.take(220)}"
                        }
                        api.sendPhotoBytes(
                            botToken = token,
                            chatId = item.chatId,
                            photoBytes = found.bytes,
                            mimeType = found.mimeType,
                            caption = caption,
                            replyToMessageId = replyMsgId,
                            messageThreadId = item.messageThreadId,
                            businessConnectionId = item.businessConnectionId,
                        )
                        val logReply = "[Rasm yuborildi] $titlePart"
                        store.appendTurn(chatKey, displayUserText, logReply)
                        recordInteraction(
                            appCtx = appCtx,
                            chatKey = chatKey,
                            chatId = item.chatId,
                            chatTitle = item.chatTitle,
                            senderId = item.senderId,
                            senderName = item.senderName,
                            senderUsername = item.senderUsername,
                            userMessage = displayUserText,
                            aiReply = logReply,
                            sourceTag = sourceTag,
                            isGroupChat = item.isGroupChat,
                            timeStr = timeStr,
                            error = null,
                            countAsReply = true,
                        )
                    } else {
                        val notFoundMsg = "😔 \"$searchQuery\" bo'yicha mos rasm topa olmadim. Aniqroq ism yoki nom yozib ko'ring."
                        api.sendMessage(
                            botToken = token,
                            chatId = item.chatId,
                            text = notFoundMsg,
                            replyToMessageId = replyMsgId,
                            messageThreadId = item.messageThreadId,
                            businessConnectionId = item.businessConnectionId,
                        )
                        store.appendTurn(chatKey, displayUserText, notFoundMsg)
                        recordInteraction(
                            appCtx = appCtx,
                            chatKey = chatKey,
                            chatId = item.chatId,
                            chatTitle = item.chatTitle,
                            senderId = item.senderId,
                            senderName = item.senderName,
                            senderUsername = item.senderUsername,
                            userMessage = displayUserText,
                            aiReply = notFoundMsg,
                            sourceTag = sourceTag,
                            isGroupChat = item.isGroupChat,
                            timeStr = timeStr,
                            error = null,
                            countAsReply = true,
                        )
                    }
                    val botLabel = cfg.botUsername.takeIf { it.isNotBlank() }?.let { "@$it" } ?: "Telegram Bot"
                    _uiState.update { it.copy(statusText = "Faol ($botLabel) — Ilova ichida ishlamoqda", lastError = null) }
                    handledDirectMedia = true
                    return@withTimeout
                }

                val replyFlow = buildReplyFlow(
                    cfg = cfg,
                    item = item,
                    snapshotHistory = snapshotHistory,
                    imgBytes = imgBytes,
                    audioBytes = audioBytesForAi,
                    videoBytes = videoBytesForAi,
                    effectiveUserText = effectiveUserText,
                )

                replyFlow.conflate().collect { accumulated ->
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
                                lastPublishTimeMs = System.currentTimeMillis()
                            }
                        }
                    } else if (
                        now >= editCooldownUntilMs &&
                        now - lastPublishTimeMs >= STREAM_EDIT_INTERVAL_MS &&
                        clean.length <= MAX_SINGLE_MESSAGE_CHARS &&
                        clean.length - lastPublishedText.length >= MIN_STREAM_EDIT_DELTA_CHARS
                    ) {
                        runCatching {
                            api.editMessageText(
                                botToken = token,
                                chatId = item.chatId,
                                messageId = sentMessageId,
                                text = clean,
                                businessConnectionId = item.businessConnectionId,
                            )
                        }.onSuccess {
                            lastPublishedText = clean
                            lastPublishTimeMs = System.currentTimeMillis()
                        }.onFailure { err ->
                            val retrySec = extractTelegramRetryAfterSec(err.message)
                            if (retrySec > 0L) {
                                editCooldownUntilMs = System.currentTimeMillis() + (retrySec * 1000L).coerceAtMost(8_000L)
                            }
                        }
                    }
                }
            }

            if (handledDirectMedia) return

            val finalReply = sanitizeTelegramPlainText(
                latestAccumulated.trim().ifBlank {
                    "Kechirasiz, javob shakllantira olmadim. Savolni boshqacha yozib ko'ring."
                }
            )

            deliverFinalTelegramReply(
                token = token,
                item = item,
                replyMsgId = replyMsgId,
                sentMessageId = sentMessageId,
                lastPublishedText = lastPublishedText,
                finalReply = finalReply,
            )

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
            _uiState.update {
                it.copy(
                    statusText = "Faol ($botLabel) — Ilova ichida ishlamoqda",
                    lastError = null,
                )
            }
        } catch (e: TimeoutCancellationException) {
            if (!currentCoroutineContext().isActive) throw e
            Log.w(TAG, "Timed out generating reply for ${item.chatTitle}")
            val errMsg = "Javob berish vaqti tugadi (internet yoki AI server sekinlashdi)."
            runCatching {
                api.sendMessage(
                    botToken = token,
                    chatId = item.chatId,
                    text = "⏱️ Server javobi juda cho'zilib ketdi. Iltimos, savolingizni qaytadan yuboring.",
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
                    statusText = "Faol ($botLabel) — Ilova ichida ishlamoqda",
                )
            }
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
                    statusText = "Faol ($botLabel) — Ilova ichida ishlamoqda",
                )
            }
        }
    }

    private fun sanitizeTelegramPlainText(raw: String): String {
        return raw
            .replace("**", "")
            .replace(Regex("(?m)^#{1,4}\\s+"), "")
            .trim()
    }

    private fun extractTelegramRetryAfterSec(errorMessage: String?): Long {
        if (errorMessage.isNullOrBlank()) return 0L
        return Regex("retry after\\s+(\\d+)", RegexOption.IGNORE_CASE)
            .find(errorMessage)
            ?.groupValues
            ?.getOrNull(1)
            ?.toLongOrNull()
            ?: 0L
    }

    private suspend fun deliverFinalTelegramReply(
        token: String,
        item: TelegramUpdateItem,
        replyMsgId: Long?,
        sentMessageId: Long?,
        lastPublishedText: String,
        finalReply: String,
    ) {
        if (sentMessageId == null) {
            api.sendMessage(
                botToken = token,
                chatId = item.chatId,
                text = finalReply,
                replyToMessageId = replyMsgId,
                messageThreadId = item.messageThreadId,
                businessConnectionId = item.businessConnectionId,
            )
            return
        }

        if (finalReply.length <= MAX_SINGLE_MESSAGE_CHARS) {
            if (finalReply == lastPublishedText) return
            try {
                api.editMessageText(
                    botToken = token,
                    chatId = item.chatId,
                    messageId = sentMessageId,
                    text = finalReply,
                    businessConnectionId = item.businessConnectionId,
                )
            } catch (editErr: Exception) {
                val msg = editErr.message.orEmpty().lowercase()
                if ("not modified" in msg) return
                val retrySec = extractTelegramRetryAfterSec(editErr.message)
                if (retrySec > 0L) {
                    delay((retrySec * 1000L + 200L).coerceAtMost(4_500L))
                }
                val retried = runCatching {
                    api.editMessageText(
                        botToken = token,
                        chatId = item.chatId,
                        messageId = sentMessageId,
                        text = finalReply,
                        businessConnectionId = item.businessConnectionId,
                    )
                }
                if (retried.isFailure) {
                    api.sendMessage(
                        botToken = token,
                        chatId = item.chatId,
                        text = finalReply,
                        replyToMessageId = replyMsgId,
                        messageThreadId = item.messageThreadId,
                        businessConnectionId = item.businessConnectionId,
                    )
                }
            }
            return
        }

        val parts = TelegramBotApiClient.splitTelegramMessage(finalReply, TelegramBotApiClient.TELEGRAM_MSG_LIMIT)
        val firstPart = parts.firstOrNull().orEmpty()
        if (firstPart.isNotBlank() && firstPart != lastPublishedText) {
            runCatching {
                api.editMessageText(
                    botToken = token,
                    chatId = item.chatId,
                    messageId = sentMessageId,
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
