package com.example.ui.screens

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.CloudQueue
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.Forum
import androidx.compose.material.icons.filled.Groups
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Link
import androidx.compose.material.icons.filled.OpenInNew
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Save
import androidx.compose.material.icons.filled.SmartToy
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.core.TelegramBotController
import com.example.core.TelegramBotUiState
import com.example.core.TelegramChatLogItem
import com.example.core.TelegramChatThreadSummary

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun TelegramBotScreen(
    onShowMessage: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    LaunchedEffect(Unit) {
        TelegramBotController.init(context)
    }

    val uiState by TelegramBotController.uiState.collectAsStateWithLifecycle()

    var tokenDraft by rememberSaveable(uiState.config.botToken) {
        mutableStateOf(uiState.config.botToken)
    }
    var personaDraft by rememberSaveable(uiState.config.personaPrompt) {
        mutableStateOf(uiState.config.personaPrompt)
    }
    var aiApiKeyDraft by rememberSaveable(uiState.config.aiApiKey) {
        mutableStateOf(uiState.config.aiApiKey)
    }
    var aiBaseUrlDraft by rememberSaveable(uiState.config.aiBaseUrl) {
        mutableStateOf(uiState.config.aiBaseUrl)
    }
    var aiModelDraft by rememberSaveable(uiState.config.aiModel) {
        mutableStateOf(uiState.config.aiModel)
    }
    var cloudUrlDraft by rememberSaveable(uiState.config.cloudServerUrl) {
        mutableStateOf(uiState.config.cloudServerUrl)
    }
    var cloudCheckStatus by rememberSaveable { mutableStateOf<String?>(null) }
    var isCheckingCloud by rememberSaveable { mutableStateOf(false) }
    var showToken by rememberSaveable { mutableStateOf(false) }
    var showAiKey by rememberSaveable { mutableStateOf(false) }

    // Dedicated section menu inside TG Bot: 0 = Boshqaruv, 1 = Xabarlar (Jildlar)
    var activeSectionTab by rememberSaveable { mutableIntStateOf(0) }
    var selectedFolderFilter by rememberSaveable { mutableStateOf("all") } // all, private, group, business, timeline
    var selectedChatKey by rememberSaveable { mutableStateOf<String?>(null) }

    if (activeSectionTab == 1 && selectedChatKey != null) {
        BackHandler {
            selectedChatKey = null
        }
    }

    val startServiceSafely: () -> Unit = {
        TelegramBotController.updateSettings(
            context = context,
            botToken = tokenDraft,
            personaPrompt = personaDraft,
            aiApiKey = aiApiKeyDraft,
            aiBaseUrl = aiBaseUrlDraft,
            aiModel = aiModelDraft,
            cloudServerUrl = cloudUrlDraft,
        )
        val result = TelegramBotController.startBot(context)
        result.onSuccess {
            onShowMessage("Telegram AI bot ishga tushirildi.")
        }.onFailure { err ->
            onShowMessage(err.message ?: "Botni yoqishda xatolik.")
        }
    }

    val notificationPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
    ) { granted ->
        if (!granted) {
            onShowMessage("Bildirishnoma ruxsati berilmadi, lekin bot ishlashda davom etadi.")
        }
        startServiceSafely()
    }

    fun requestStartBot() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS,
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) {
                notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                return
            }
        }
        startServiceSafely()
    }

    fun openTelegramTarget(tgUri: String, webUrl: String) {
        val openedApp = runCatching {
            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(tgUri)))
        }.isSuccess
        if (!openedApp) {
            val openedWeb = runCatching {
                context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(webUrl)))
            }.isSuccess
            if (!openedWeb) {
                onShowMessage("Telegram ilovasi yoki brauzer topilmadi.")
            }
        }
    }

    Box(
        modifier = modifier.fillMaxSize(),
        contentAlignment = Alignment.TopCenter,
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 600.dp),
        ) {
            // Dedicated menu switch: Boshqaruv | Xabarlar (Jildlar)
            Surface(
                color = MaterialTheme.colorScheme.surfaceContainer,
                shape = RoundedCornerShape(18.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 10.dp),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(4.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    SectionMenuButton(
                        selected = activeSectionTab == 0,
                        icon = Icons.Filled.Tune,
                        label = "Boshqaruv",
                        badgeCount = null,
                        onClick = { activeSectionTab = 0 },
                        modifier = Modifier
                            .weight(1f)
                            .testTag("telegram_menu_control"),
                    )
                    SectionMenuButton(
                        selected = activeSectionTab == 1,
                        icon = Icons.Filled.Folder,
                        label = "Xabarlar",
                        badgeCount = uiState.activeChats.size.takeIf { it > 0 },
                        onClick = { activeSectionTab = 1 },
                        modifier = Modifier
                            .weight(1f)
                            .testTag("telegram_menu_messages"),
                    )
                }
            }

            if (activeSectionTab == 0) {
                ControlSectionContent(
                    uiState = uiState,
                    tokenDraft = tokenDraft,
                    onTokenChange = {
                        tokenDraft = it
                        TelegramBotController.updateSettings(context = context, botToken = it)
                    },
                    showToken = showToken,
                    onToggleShowToken = { showToken = !showToken },
                    personaDraft = personaDraft,
                    onPersonaChange = { personaDraft = it },
                    onToggleBot = {
                        if (uiState.isRunning) {
                            TelegramBotController.stopBot(context)
                            onShowMessage("Telegram AI bot to'xtatildi.")
                        } else {
                            requestStartBot()
                        }
                    },
                    onOpenBot = { username ->
                        openTelegramTarget(
                            tgUri = "tg://resolve?domain=$username",
                            webUrl = "https://t.me/$username",
                        )
                    },
                    onOpenBotFather = {
                        openTelegramTarget(
                            tgUri = "tg://resolve?domain=BotFather",
                            webUrl = "https://t.me/BotFather",
                        )
                    },
                    onVerifyConnection = {
                        TelegramBotController.updateSettings(
                            context = context,
                            botToken = tokenDraft,
                            personaPrompt = personaDraft,
                        )
                        TelegramBotController.verifyConnection(context) { result ->
                            result.onSuccess { onShowMessage(it) }
                                .onFailure { err ->
                                    onShowMessage(err.localizedMessage ?: "Tokenni tekshirib bo'lmadi.")
                                }
                        }
                    },
                    onToggleAutoReply = { enabled ->
                        TelegramBotController.updateSettings(context = context, autoReplyEnabled = enabled)
                    },
                    onSelectReplyMode = { modeKey ->
                        TelegramBotController.updateSettings(context = context, replyMode = modeKey)
                    },
                    onSaveSettings = {
                        TelegramBotController.updateSettings(
                            context = context,
                            botToken = tokenDraft,
                            personaPrompt = personaDraft,
                            aiApiKey = aiApiKeyDraft,
                            aiBaseUrl = aiBaseUrlDraft,
                            aiModel = aiModelDraft,
                            cloudServerUrl = cloudUrlDraft,
                        )
                        onShowMessage("Bot sozlamalari saqlandi.")
                    },
                    aiApiKeyDraft = aiApiKeyDraft,
                    onAiApiKeyChange = { aiApiKeyDraft = it },
                    showAiKey = showAiKey,
                    onToggleShowAiKey = { showAiKey = !showAiKey },
                    aiBaseUrlDraft = aiBaseUrlDraft,
                    onAiBaseUrlChange = { aiBaseUrlDraft = it },
                    aiModelDraft = aiModelDraft,
                    onAiModelChange = { aiModelDraft = it },
                    onSelectAiProvider = { provider ->
                        val (defaultUrl, defaultModel) = when (provider) {
                            "openai" -> "https://api.openai.com/v1" to "gpt-4o-mini"
                            "groq" -> "https://api.groq.com/openai/v1" to "llama-3.3-70b-versatile"
                            "openrouter" -> "https://openrouter.ai/api/v1" to "openai/gpt-4o-mini"
                            else -> aiBaseUrlDraft to aiModelDraft
                        }
                        if (provider != "gemini") {
                            aiBaseUrlDraft = defaultUrl
                            aiModelDraft = defaultModel
                        }
                        TelegramBotController.updateSettings(
                            context = context,
                            aiProvider = provider,
                            aiBaseUrl = defaultUrl,
                            aiModel = defaultModel,
                        )
                    },
                    cloudUrlDraft = cloudUrlDraft,
                    onCloudUrlChange = {
                        cloudUrlDraft = it
                        cloudCheckStatus = null
                    },
                    cloudCheckStatus = cloudCheckStatus,
                    isCheckingCloud = isCheckingCloud,
                    onCheckCloudHealth = {
                        TelegramBotController.updateSettings(
                            context = context,
                            cloudServerUrl = cloudUrlDraft,
                        )
                        isCheckingCloud = true
                        TelegramBotController.checkCloudServerHealth(context, cloudUrlDraft) { res ->
                            isCheckingCloud = false
                            res.onSuccess { msg ->
                                cloudCheckStatus = msg
                                onShowMessage(msg)
                            }.onFailure { err ->
                                val errMsg = err.message ?: "Bulutli serverga ulanib bo'lmadi."
                                cloudCheckStatus = errMsg
                                onShowMessage(errMsg)
                            }
                        }
                    },
                    onCopyCloudEnv = {
                        TelegramBotController.updateSettings(
                            context = context,
                            personaPrompt = personaDraft,
                            aiBaseUrl = aiBaseUrlDraft,
                            aiModel = aiModelDraft,
                            cloudServerUrl = cloudUrlDraft,
                        )
                        val envText = TelegramBotController.buildCloudEnvTemplate()
                        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? android.content.ClipboardManager
                        clipboard?.setPrimaryClip(android.content.ClipData.newPlainText("cloud_bot_env", envText))
                        onShowMessage("Server uchun .env sozlamalari nusxalandi (token va kalitlarni serverda kiriting).")
                    },
                    onOpenMessagesTab = { activeSectionTab = 1 },
                    showBatteryOptimizationHint = remember(context, uiState.isRunning) {
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                            val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
                            pm != null && !pm.isIgnoringBatteryOptimizations(context.packageName)
                        } else {
                            false
                        }
                    },
                    onOpenBatterySettings = {
                        runCatching {
                            context.startActivity(
                                Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)
                            )
                        }.onFailure {
                            onShowMessage("Qurilma batareya sozlamalarini ochib bo'lmadi.")
                        }
                    },
                )
            } else {
                MessagesFoldersContent(
                    uiState = uiState,
                    selectedFolderFilter = selectedFolderFilter,
                    onSelectFolderFilter = { selectedFolderFilter = it },
                    selectedChatKey = selectedChatKey,
                    onSelectChatKey = { selectedChatKey = it },
                    onClearLogs = {
                        selectedChatKey = null
                        TelegramBotController.clearLogs(context)
                        onShowMessage("Xabarlar tarixi tozalandi.")
                    },
                )
            }
        }
    }
}

@Composable
private fun SectionMenuButton(
    selected: Boolean,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    badgeCount: Int?,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val bgColor = if (selected) {
        MaterialTheme.colorScheme.primary
    } else {
        MaterialTheme.colorScheme.surfaceContainer
    }
    val contentColor = if (selected) {
        MaterialTheme.colorScheme.onPrimary
    } else {
        MaterialTheme.colorScheme.onSurfaceVariant
    }

    Surface(
        shape = RoundedCornerShape(14.dp),
        color = bgColor,
        modifier = modifier
            .heightIn(min = 48.dp)
            .clip(RoundedCornerShape(14.dp))
            .clickable(onClick = onClick),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.Center,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = contentColor,
                modifier = Modifier.size(18.dp),
            )
            Spacer(Modifier.width(8.dp))
            Text(
                text = label,
                style = MaterialTheme.typography.labelLarge,
                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                color = contentColor,
            )
            if (badgeCount != null) {
                Spacer(Modifier.width(6.dp))
                Surface(
                    shape = CircleShape,
                    color = if (selected) {
                        MaterialTheme.colorScheme.onPrimary.copy(alpha = 0.22f)
                    } else {
                        MaterialTheme.colorScheme.primary.copy(alpha = 0.16f)
                    },
                ) {
                    Text(
                        text = badgeCount.toString(),
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Bold,
                        color = if (selected) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.primary,
                        modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp),
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ControlSectionContent(
    uiState: TelegramBotUiState,
    tokenDraft: String,
    onTokenChange: (String) -> Unit,
    showToken: Boolean,
    onToggleShowToken: () -> Unit,
    personaDraft: String,
    onPersonaChange: (String) -> Unit,
    onToggleBot: () -> Unit,
    onOpenBot: (String) -> Unit,
    onOpenBotFather: () -> Unit,
    onVerifyConnection: () -> Unit,
    onToggleAutoReply: (Boolean) -> Unit,
    onSelectReplyMode: (String) -> Unit,
    onSaveSettings: () -> Unit,
    aiApiKeyDraft: String,
    onAiApiKeyChange: (String) -> Unit,
    showAiKey: Boolean,
    onToggleShowAiKey: () -> Unit,
    aiBaseUrlDraft: String,
    onAiBaseUrlChange: (String) -> Unit,
    aiModelDraft: String,
    onAiModelChange: (String) -> Unit,
    onSelectAiProvider: (String) -> Unit,
    cloudUrlDraft: String,
    onCloudUrlChange: (String) -> Unit,
    cloudCheckStatus: String?,
    isCheckingCloud: Boolean,
    onCheckCloudHealth: () -> Unit,
    onCopyCloudEnv: () -> Unit,
    onOpenMessagesTab: () -> Unit,
    showBatteryOptimizationHint: Boolean,
    onOpenBatterySettings: () -> Unit,
) {
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        item {
            BotStatusHeroCard(
                isRunning = uiState.isRunning,
                statusText = uiState.statusText,
                botUsername = uiState.config.botUsername,
                botName = uiState.config.botName,
                activeChatsCount = uiState.activeChats.size,
                repliedCount = uiState.repliedCount,
                activeBusinessConnections = uiState.activeBusinessConnections,
                lastError = uiState.lastError,
                onToggleBot = onToggleBot,
                onOpenBot = onOpenBot,
                onOpenMessagesTab = onOpenMessagesTab,
            )
        }

        if (uiState.config.botUsername.isNotBlank() && !uiState.config.canReadAllGroupMessages) {
            item {
                Card(
                    shape = MaterialTheme.shapes.large,
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.6f),
                    ),
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Info,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.secondary,
                            )
                            Text(
                                text = "Guruhlarda AI ishlashi uchun",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.Bold,
                            )
                        }
                        Text(
                            text = "Botda Group Privacy yoqilgan. Guruhdagi barcha xabarlarga javob berishi uchun botni guruhga Admin qiling yoki @BotFather → Group Privacy → Turn off qiling.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        OutlinedButton(
                            onClick = onOpenBotFather,
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .testTag("group_privacy_botfather_button"),
                        ) {
                            Icon(
                                imageVector = Icons.Filled.OpenInNew,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp),
                            )
                            Spacer(Modifier.width(6.dp))
                            Text("BotFather-ni ochish")
                        }
                    }
                }
            }
        }

        if (showBatteryOptimizationHint) {
            item {
                Card(
                    shape = MaterialTheme.shapes.large,
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.tertiaryContainer.copy(alpha = 0.55f),
                    ),
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Info,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.tertiary,
                            )
                            Text(
                                text = "Ilova yopiq bo'lganda ham ishlashi uchun",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.Bold,
                            )
                        }
                        Text(
                            text = "Bot ilova yopilganda va ekran o'chganda ham uzluksiz javob berishi uchun qurilma batareya cheklovini 'Cheklanmagan' (Unrestricted) qilib qo'ying.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        OutlinedButton(
                            onClick = onOpenBatterySettings,
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .testTag("battery_optimization_button"),
                        ) {
                            Icon(
                                imageVector = Icons.Filled.OpenInNew,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp),
                            )
                            Spacer(Modifier.width(6.dp))
                            Text("Batareya sozlamalarini ochish")
                        }
                    }
                }
            }
        }

        item {
            Card(
                shape = MaterialTheme.shapes.large,
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.surfaceContainer,
                ),
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Link,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                        )
                        Text(
                            text = "Bot Token va Ulanish",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }

                    OutlinedTextField(
                        value = tokenDraft,
                        onValueChange = onTokenChange,
                        label = { Text("Bot Token (@BotFather)") },
                        placeholder = { Text("123456789:ABCdef...") },
                        singleLine = true,
                        visualTransformation = if (showToken) {
                            VisualTransformation.None
                        } else {
                            PasswordVisualTransformation()
                        },
                        trailingIcon = {
                            IconButton(
                                onClick = onToggleShowToken,
                                modifier = Modifier.minimumInteractiveComponentSize(),
                            ) {
                                Icon(
                                    imageVector = if (showToken) {
                                        Icons.Filled.VisibilityOff
                                    } else {
                                        Icons.Filled.Visibility
                                    },
                                    contentDescription = if (showToken) {
                                        "Tokenni yashirish"
                                    } else {
                                        "Tokenni ko'rsatish"
                                    },
                                )
                            }
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("telegram_bot_token_input"),
                    )

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        FilledTonalButton(
                            onClick = onVerifyConnection,
                            enabled = !uiState.isTestingConnection,
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 48.dp)
                                .testTag("telegram_bot_verify_button"),
                        ) {
                            if (uiState.isTestingConnection) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(18.dp),
                                    strokeWidth = 2.dp,
                                )
                                Spacer(Modifier.width(8.dp))
                                Text("Tekshirilmoqda...")
                            } else {
                                Icon(
                                    imageVector = Icons.Filled.CheckCircle,
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp),
                                )
                                Spacer(Modifier.width(8.dp))
                                Text("Tekshirish")
                            }
                        }

                        OutlinedButton(
                            onClick = onOpenBotFather,
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .testTag("open_botfather_button"),
                        ) {
                            Icon(
                                imageVector = Icons.Filled.OpenInNew,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp),
                            )
                            Spacer(Modifier.width(6.dp))
                            Text("BotFather")
                        }
                    }
                }
            }
        }

        item {
            Card(
                shape = MaterialTheme.shapes.large,
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.surfaceContainer,
                ),
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Filled.AutoAwesome,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                        )
                        Text(
                            text = "Tezkor AI Rejimi va Ko'rsatmalar",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Avtomatik AI javob berish",
                                style = MaterialTheme.typography.bodyLarge,
                                fontWeight = FontWeight.Medium,
                            )
                            Text(
                                text = "Jonli yozish (streaming) va rasmlarni tezkor tahlil qilish",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Switch(
                            checked = uiState.config.autoReplyEnabled,
                            onCheckedChange = onToggleAutoReply,
                            modifier = Modifier.testTag("telegram_auto_reply_switch"),
                        )
                    }

                    Text(
                        text = "AI Modeli / Xizmati:",
                        style = MaterialTheme.typography.labelLarge,
                    )

                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        val providers = listOf(
                            "gemini" to "Gemini Flash-Lite (Tez)",
                            "openai" to "ChatGPT (OpenAI)",
                            "groq" to "Groq (Eng tez)",
                            "openrouter" to "OpenRouter",
                        )
                        providers.forEach { (key, label) ->
                            FilterChip(
                                selected = uiState.config.aiProvider == key,
                                onClick = { onSelectAiProvider(key) },
                                label = { Text(label) },
                                modifier = Modifier
                                    .heightIn(min = 48.dp)
                                    .testTag("telegram_ai_provider_$key"),
                            )
                        }
                    }

                    AnimatedVisibility(visible = uiState.config.aiProvider != "gemini") {
                        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            OutlinedTextField(
                                value = aiApiKeyDraft,
                                onValueChange = onAiApiKeyChange,
                                label = {
                                    Text(
                                        when (uiState.config.aiProvider) {
                                            "openai" -> "OpenAI API Key (sk-...)"
                                            "groq" -> "Groq API Key (gsk_...)"
                                            else -> "OpenRouter API Key (sk-or-...)"
                                        }
                                    )
                                },
                                singleLine = true,
                                visualTransformation = if (showAiKey) {
                                    VisualTransformation.None
                                } else {
                                    PasswordVisualTransformation()
                                },
                                trailingIcon = {
                                    IconButton(
                                        onClick = onToggleShowAiKey,
                                        modifier = Modifier.minimumInteractiveComponentSize(),
                                    ) {
                                        Icon(
                                            imageVector = if (showAiKey) {
                                                Icons.Filled.VisibilityOff
                                            } else {
                                                Icons.Filled.Visibility
                                            },
                                            contentDescription = if (showAiKey) {
                                                "Kalitni yashirish"
                                            } else {
                                                "Kalitni ko'rsatish"
                                            },
                                        )
                                    }
                                },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("telegram_ai_api_key_input"),
                            )

                            OutlinedTextField(
                                value = aiModelDraft,
                                onValueChange = onAiModelChange,
                                label = { Text("Model nomi") },
                                placeholder = { Text("gpt-4o-mini") },
                                singleLine = true,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("telegram_ai_model_input"),
                            )

                            OutlinedTextField(
                                value = aiBaseUrlDraft,
                                onValueChange = onAiBaseUrlChange,
                                label = { Text("API Base URL") },
                                placeholder = { Text("https://api.openai.com/v1") },
                                singleLine = true,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("telegram_ai_base_url_input"),
                            )
                        }
                    }

                    Text(
                        text = "Qaysi chatlarga javob berilsin:",
                        style = MaterialTheme.typography.labelLarge,
                    )

                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        val modes = listOf(
                            "all" to "Barcha chatlar",
                            "private_only" to "Shaxsiy chatlar",
                            "group_only" to "Guruhlar",
                            "business_only" to "Faqat TG Business",
                        )
                        modes.forEach { (modeKey, label) ->
                            FilterChip(
                                selected = uiState.config.replyMode == modeKey,
                                onClick = { onSelectReplyMode(modeKey) },
                                label = { Text(label) },
                                modifier = Modifier
                                    .heightIn(min = 48.dp)
                                    .testTag("telegram_reply_mode_$modeKey"),
                            )
                        }
                    }

                    OutlinedTextField(
                        value = personaDraft,
                        onValueChange = onPersonaChange,
                        label = { Text("AI suhbat uslubi va qoidalari") },
                        minLines = 3,
                        maxLines = 6,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("telegram_persona_input"),
                    )

                    Button(
                        onClick = onSaveSettings,
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .testTag("telegram_save_settings_button"),
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Save,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(Modifier.width(8.dp))
                        Text("Sozlamalarni saqlash")
                    }
                }
            }
        }

        item {
            Card(
                shape = MaterialTheme.shapes.large,
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.surfaceContainer,
                ),
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Filled.CloudQueue,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                        )
                        Text(
                            text = "24/7 Bulutli Server (Cloud Bot)",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }

                    Text(
                        text = "Telefon o'chganda ham bot 24/7 ishlashi uchun loyihadagi cloud_bot/bot.py kodini Render, Cloud Run, Railway yoki VPS serverga joylang. Server yoniq paytida ilovadagi lokal botni to'xtatib qo'ying (aks holda 409 Conflict chiqadi).",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )

                    OutlinedTextField(
                        value = cloudUrlDraft,
                        onValueChange = onCloudUrlChange,
                        label = { Text("Bulutli server manzili (URL)") },
                        placeholder = { Text("https://my-bot.onrender.com") },
                        singleLine = true,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("telegram_cloud_url_input"),
                    )

                    if (!cloudCheckStatus.isNullOrBlank()) {
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.7f),
                        ) {
                            Text(
                                text = cloudCheckStatus,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSecondaryContainer,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 12.dp, vertical = 8.dp),
                            )
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        FilledTonalButton(
                            onClick = onCheckCloudHealth,
                            enabled = !isCheckingCloud,
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 48.dp)
                                .testTag("telegram_cloud_health_button"),
                        ) {
                            if (isCheckingCloud) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(18.dp),
                                    strokeWidth = 2.dp,
                                )
                            } else {
                                Icon(
                                    imageVector = Icons.Filled.CheckCircle,
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp),
                                )
                            }
                            Spacer(Modifier.width(6.dp))
                            Text("Server holati")
                        }

                        OutlinedButton(
                            onClick = onCopyCloudEnv,
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 48.dp)
                                .testTag("telegram_cloud_copy_env_button"),
                        ) {
                            Icon(
                                imageVector = Icons.Filled.ContentCopy,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp),
                            )
                            Spacer(Modifier.width(6.dp))
                            Text(".env nusxalash")
                        }
                    }
                }
            }
        }

        item { Spacer(Modifier.height(16.dp)) }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun MessagesFoldersContent(
    uiState: TelegramBotUiState,
    selectedFolderFilter: String,
    onSelectFolderFilter: (String) -> Unit,
    selectedChatKey: String?,
    onSelectChatKey: (String?) -> Unit,
    onClearLogs: () -> Unit,
) {
    val selectedThread = remember(uiState.activeChats, selectedChatKey) {
        selectedChatKey?.let { key -> uiState.activeChats.firstOrNull { it.chatKey == key } }
    }

    if (selectedChatKey != null && selectedThread != null) {
        val threadMessages = remember(uiState.logs, selectedChatKey) {
            uiState.logs.filter { it.chatKey == selectedChatKey }.reversed()
        }
        Column(modifier = Modifier.fillMaxSize()) {
            // Folder detail header
            Surface(
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                tonalElevation = 2.dp,
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 8.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    IconButton(
                        onClick = { onSelectChatKey(null) },
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .testTag("back_to_folders_button"),
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = "Jildlarga qaytish",
                        )
                    }
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = selectedThread.chatTitle,
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = "${selectedThread.folderCategory} • ${threadMessages.size} ta xabar",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Surface(
                        shape = RoundedCornerShape(50),
                        color = MaterialTheme.colorScheme.primaryContainer,
                    ) {
                        Text(
                            text = selectedThread.folderCategory,
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                        )
                    }
                }
            }

            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                items(threadMessages, key = { it.id }) { log ->
                    FolderConversationTurn(log = log)
                }
                item { Spacer(Modifier.height(16.dp)) }
            }
        }
        return
    }

    val privateCount = remember(uiState.activeChats) {
        uiState.activeChats.count { it.folderCategory == "Shaxsiy" }
    }
    val groupCount = remember(uiState.activeChats) {
        uiState.activeChats.count { it.folderCategory == "Guruh" }
    }
    val businessCount = remember(uiState.activeChats) {
        uiState.activeChats.count { it.folderCategory == "TG Business" }
    }

    val visibleFolders = remember(uiState.activeChats, selectedFolderFilter) {
        when (selectedFolderFilter) {
            "private" -> uiState.activeChats.filter { it.folderCategory == "Shaxsiy" }
            "group" -> uiState.activeChats.filter { it.folderCategory == "Guruh" }
            "business" -> uiState.activeChats.filter { it.folderCategory == "TG Business" }
            else -> uiState.activeChats
        }
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Folder,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                        )
                        Text(
                            text = "Xabarlar jildlari",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                        )
                    }
                    if (uiState.logs.isNotEmpty()) {
                        TextButton(
                            onClick = onClearLogs,
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .testTag("telegram_clear_logs_button"),
                        ) {
                            Icon(
                                imageVector = Icons.Filled.DeleteSweep,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp),
                            )
                            Spacer(Modifier.width(4.dp))
                            Text("Tozalash")
                        }
                    }
                }

                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    val folderTabs = listOf(
                        "all" to "Barchasi (${uiState.activeChats.size})",
                        "private" to "Shaxsiy ($privateCount)",
                        "group" to "Guruhlar ($groupCount)",
                        "business" to "TG Business ($businessCount)",
                        "timeline" to "Xabarlar oqimi (${uiState.logs.size})",
                    )
                    folderTabs.forEach { (key, label) ->
                        FilterChip(
                            selected = selectedFolderFilter == key,
                            onClick = { onSelectFolderFilter(key) },
                            label = { Text(label) },
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .testTag("telegram_folder_filter_$key"),
                        )
                    }
                }
            }
        }

        if (uiState.logs.isEmpty()) {
            item {
                Card(
                    shape = MaterialTheme.shapes.large,
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                    ),
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(28.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Forum,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(40.dp),
                        )
                        Text(
                            text = "Hali xabarlar kelmadi",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Text(
                            text = "Boshqaruv bo'limidan botni yoqing — har bir foydalanuvchi va guruh suhbatlari alohida jild ko'rinishida shu yerda yig'iladi.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        } else if (selectedFolderFilter == "timeline") {
            items(uiState.logs, key = { it.id }) { log ->
                TelegramLogCard(log = log)
            }
        } else if (visibleFolders.isEmpty()) {
            item {
                Card(
                    shape = MaterialTheme.shapes.large,
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                    ),
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(24.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Text(
                            text = "Bu jildda hozircha suhbatlar yo'q",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        } else {
            items(visibleFolders, key = { it.chatKey }) { thread ->
                ChatFolderCard(
                    thread = thread,
                    onClick = { onSelectChatKey(thread.chatKey) },
                )
            }
        }

        item { Spacer(Modifier.height(16.dp)) }
    }
}

@Composable
private fun ChatFolderCard(
    thread: TelegramChatThreadSummary,
    onClick: () -> Unit,
) {
    Card(
        shape = MaterialTheme.shapes.large,
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainer,
        ),
        modifier = Modifier
            .fillMaxWidth()
            .clip(MaterialTheme.shapes.large)
            .clickable(onClick = onClick)
            .testTag("chat_folder_${thread.chatKey}"),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .size(48.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .background(
                        when (thread.folderCategory) {
                            "TG Business" -> MaterialTheme.colorScheme.secondaryContainer
                            "Guruh" -> MaterialTheme.colorScheme.tertiaryContainer
                            else -> MaterialTheme.colorScheme.primaryContainer
                        }
                    ),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = when {
                        thread.isGroupChat -> Icons.Filled.Groups
                        else -> Icons.Filled.Person
                    },
                    contentDescription = thread.folderCategory,
                    tint = when (thread.folderCategory) {
                        "TG Business" -> MaterialTheme.colorScheme.onSecondaryContainer
                        "Guruh" -> MaterialTheme.colorScheme.onTertiaryContainer
                        else -> MaterialTheme.colorScheme.onPrimaryContainer
                    },
                )
            }

            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = buildString {
                            append(thread.chatTitle)
                            if (!thread.isGroupChat && !thread.senderUsername.isNullOrBlank()) {
                                append(" (@${thread.senderUsername})")
                            }
                        },
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = thread.lastTimestampText,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }

                Text(
                    text = thread.lastUserMessage,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )

                Text(
                    text = if (!thread.lastError.isNullOrBlank()) {
                        "Xatolik: ${thread.lastError}"
                    } else {
                        "AI: ${thread.lastAiReply}"
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = if (!thread.lastError.isNullOrBlank()) {
                        MaterialTheme.colorScheme.error
                    } else {
                        MaterialTheme.colorScheme.primary
                    },
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )

                Row(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Surface(
                        shape = RoundedCornerShape(50),
                        color = MaterialTheme.colorScheme.surfaceContainerHighest,
                    ) {
                        Text(
                            text = thread.folderCategory,
                            style = MaterialTheme.typography.labelSmall,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                        )
                    }
                    Surface(
                        shape = RoundedCornerShape(50),
                        color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.65f),
                    ) {
                        Text(
                            text = "${thread.messageCount} ta xabar",
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.Medium,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                        )
                    }
                }
            }

            Icon(
                imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                contentDescription = "Jildni ochish",
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun FolderConversationTurn(log: TelegramChatLogItem) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        // Incoming message bubble
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.Start,
        ) {
            Surface(
                shape = RoundedCornerShape(16.dp, 16.dp, 16.dp, 4.dp),
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                modifier = Modifier.widthIn(max = 320.dp),
            ) {
                Column(
                    modifier = Modifier.padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = log.senderName,
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.primary,
                        )
                        Text(
                            text = log.timestampText,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Text(
                        text = log.userMessage,
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
            }
        }

        // AI reply bubble
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.End,
        ) {
            Surface(
                shape = RoundedCornerShape(16.dp, 16.dp, 4.dp, 16.dp),
                color = if (!log.error.isNullOrBlank()) {
                    MaterialTheme.colorScheme.errorContainer
                } else {
                    MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.72f)
                },
                modifier = Modifier.widthIn(max = 320.dp),
            ) {
                Column(
                    modifier = Modifier.padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Text(
                        text = if (!log.error.isNullOrBlank()) "Xatolik" else "AI Javob",
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Bold,
                        color = if (!log.error.isNullOrBlank()) {
                            MaterialTheme.colorScheme.onErrorContainer
                        } else {
                            MaterialTheme.colorScheme.onPrimaryContainer
                        },
                    )
                    Text(
                        text = log.error ?: log.aiReply,
                        style = MaterialTheme.typography.bodyMedium,
                        color = if (!log.error.isNullOrBlank()) {
                            MaterialTheme.colorScheme.onErrorContainer
                        } else {
                            MaterialTheme.colorScheme.onPrimaryContainer
                        },
                    )
                }
            }
        }
    }
}

@Composable
private fun BotStatusHeroCard(
    isRunning: Boolean,
    statusText: String,
    botUsername: String,
    botName: String,
    activeChatsCount: Int,
    repliedCount: Int,
    activeBusinessConnections: Int,
    lastError: String?,
    onToggleBot: () -> Unit,
    onOpenBot: (String) -> Unit,
    onOpenMessagesTab: () -> Unit,
) {
    val gradient = Brush.linearGradient(
        colors = if (isRunning) {
            listOf(
                MaterialTheme.colorScheme.primaryContainer,
                MaterialTheme.colorScheme.secondaryContainer,
            )
        } else {
            listOf(
                MaterialTheme.colorScheme.surfaceContainerHigh,
                MaterialTheme.colorScheme.surfaceContainer,
            )
        }
    )

    Card(
        shape = MaterialTheme.shapes.extraLarge,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .background(gradient)
                .padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    modifier = Modifier.weight(1f),
                ) {
                    Box(
                        modifier = Modifier
                            .size(48.dp)
                            .clip(CircleShape)
                            .background(
                                if (isRunning) {
                                    MaterialTheme.colorScheme.primary
                                } else {
                                    MaterialTheme.colorScheme.surfaceVariant
                                }
                            ),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = Icons.Filled.SmartToy,
                            contentDescription = "Telegram AI Bot",
                            tint = if (isRunning) {
                                MaterialTheme.colorScheme.onPrimary
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            },
                        )
                    }
                    Column {
                        Text(
                            text = botName.ifBlank { "Telegram AI Bot" },
                            style = MaterialTheme.typography.titleLarge,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = if (botUsername.isNotBlank()) "@$botUsername" else "Token kiritilmagan",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }

                Surface(
                    shape = RoundedCornerShape(50),
                    color = if (isRunning) {
                        MaterialTheme.colorScheme.primary
                    } else {
                        MaterialTheme.colorScheme.outline.copy(alpha = 0.2f)
                    },
                ) {
                    Text(
                        text = if (isRunning) "Faol" else "To'xtatilgan",
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = if (isRunning) {
                            MaterialTheme.colorScheme.onPrimary
                        } else {
                            MaterialTheme.colorScheme.onSurface
                        },
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                    )
                }
            }

            Text(
                text = statusText,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            Row(
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "Jildlar: $activeChatsCount",
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.Medium,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .clickable(onClick = onOpenMessagesTab)
                        .padding(horizontal = 4.dp, vertical = 2.dp),
                )
                Text(text = "•", style = MaterialTheme.typography.labelLarge)
                Text(
                    text = "Javoblar: $repliedCount",
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.Medium,
                )
                if (activeBusinessConnections > 0) {
                    Text(text = "•", style = MaterialTheme.typography.labelLarge)
                    Text(
                        text = "Business: $activeBusinessConnections",
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
            }

            AnimatedVisibility(visible = !lastError.isNullOrBlank()) {
                Surface(
                    shape = MaterialTheme.shapes.medium,
                    color = MaterialTheme.colorScheme.error.copy(alpha = 0.14f),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(10.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            imageVector = Icons.Filled.ErrorOutline,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.error,
                            modifier = Modifier.size(18.dp),
                        )
                        Text(
                            text = lastError.orEmpty(),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Button(
                    onClick = onToggleBot,
                    colors = if (isRunning) {
                        ButtonDefaults.buttonColors(
                            containerColor = MaterialTheme.colorScheme.error,
                            contentColor = MaterialTheme.colorScheme.onError,
                        )
                    } else {
                        ButtonDefaults.buttonColors()
                    },
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp)
                        .testTag("telegram_bot_toggle_button"),
                ) {
                    Icon(
                        imageVector = if (isRunning) Icons.Filled.Stop else Icons.Filled.PlayArrow,
                        contentDescription = null,
                        modifier = Modifier.size(20.dp),
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(if (isRunning) "Botni To'xtatish" else "Botni Yoqish")
                }

                if (botUsername.isNotBlank()) {
                    OutlinedButton(
                        onClick = { onOpenBot(botUsername) },
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .testTag("open_telegram_bot_button"),
                    ) {
                        Icon(
                            imageVector = Icons.Filled.OpenInNew,
                            contentDescription = "Telegramda ochish",
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(Modifier.width(6.dp))
                        Text("Ochish")
                    }
                }
            }
        }
    }
}

@Composable
private fun TelegramLogCard(log: TelegramChatLogItem) {
    Card(
        shape = MaterialTheme.shapes.large,
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainer,
        ),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier.weight(1f),
                ) {
                    Icon(
                        imageVector = if (log.isGroupChat) Icons.Filled.Groups else Icons.Filled.Person,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(16.dp),
                    )
                    Text(
                        text = buildString {
                            if (log.isGroupChat) {
                                append("${log.chatTitle} • ${log.senderName}")
                            } else {
                                append(log.senderName)
                                if (!log.senderUsername.isNullOrBlank()) {
                                    append(" (@${log.senderUsername})")
                                }
                            }
                        },
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Surface(
                        shape = RoundedCornerShape(50),
                        color = if (log.sourceTag == "TG Business") {
                            MaterialTheme.colorScheme.secondaryContainer
                        } else {
                            MaterialTheme.colorScheme.primaryContainer
                        },
                    ) {
                        Text(
                            text = log.sourceTag,
                            style = MaterialTheme.typography.labelSmall,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                        )
                    }
                    Text(
                        text = log.timestampText,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            Text(
                text = log.userMessage,
                style = MaterialTheme.typography.bodyMedium,
            )

            HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.25f))

            if (!log.error.isNullOrBlank()) {
                Text(
                    text = "Xatolik: ${log.error}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            } else {
                Text(
                    text = "AI javobi: ${log.aiReply}",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
        }
    }
}
