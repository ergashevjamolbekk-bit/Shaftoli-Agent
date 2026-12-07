package com.example.ui.screens

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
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
import androidx.compose.material.icons.filled.AdminPanelSettings
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.CalendarMonth
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.Forum
import androidx.compose.material.icons.filled.Groups
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Link
import androidx.compose.material.icons.filled.OpenInNew
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Save
import androidx.compose.material.icons.filled.Send
import androidx.compose.material.icons.filled.SmartToy
import androidx.compose.material.icons.filled.Stop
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
import com.example.core.TelegramBotConfig
import com.example.core.TelegramBotController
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
    var showToken by rememberSaveable { mutableStateOf(false) }
    var feedTab by rememberSaveable { mutableIntStateOf(0) } // 0 = Chatlar, 1 = Barcha xabarlar

    val startServiceSafely: () -> Unit = {
        TelegramBotController.updateSettings(
            context = context,
            botToken = tokenDraft,
            personaPrompt = personaDraft,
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

    fun copyToClipboard(label: String, text: String) {
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        cm?.setPrimaryClip(ClipData.newPlainText(label, text))
        onShowMessage("Nusxalandi: $text")
    }

    Box(
        modifier = modifier.fillMaxSize(),
        contentAlignment = Alignment.TopCenter,
    ) {
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 600.dp),
            contentPadding = PaddingValues(16.dp),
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
                                    text = "Guruhlarda AI ishlashi uchun muhim qadam",
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.Bold,
                                )
                            }
                            Text(
                                text = "Hozir botda Group Privacy yoqilgan — Telegram guruhdagi oddiy xabarlarni botga yubormaydi. Guruhlarda ishlashi uchun quyidagilardan birini qiling:\n" +
                                    "1) Botni guruhingizga Admin qilib qo'shing (eng osoni!), YOKI\n" +
                                    "2) @BotFather → /mybots → Bot Settings → Group Privacy → Turn off.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            OutlinedButton(
                                onClick = {
                                    openTelegramTarget(
                                        tgUri = "tg://resolve?domain=BotFather",
                                        webUrl = "https://t.me/BotFather",
                                    )
                                },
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

            item {
                AdminAndWorkspaceCard(
                    config = uiState.config,
                    isSendingBriefing = uiState.isSendingBriefing,
                    onCopyAdminCommand = {
                        copyToClipboard("Admin kodi", "/admin ${uiState.config.pairingCode}")
                    },
                    onClearOwner = {
                        TelegramBotController.clearOwner(context)
                        onShowMessage("Admin bog'lanishi uzildi.")
                    },
                    onToggleDailyBriefing = { enabled ->
                        TelegramBotController.updateSettings(
                            context = context,
                            dailyBriefingEnabled = enabled,
                        )
                    },
                    onSelectBriefingHour = { hour ->
                        TelegramBotController.updateSettings(
                            context = context,
                            dailyBriefingHour = hour,
                        )
                    },
                    onSendBriefingNow = {
                        TelegramBotController.sendDailyBriefingNow(context) { res ->
                            res.onSuccess { onShowMessage(it) }
                                .onFailure { onShowMessage(it.localizedMessage ?: "Yuborishda xatolik") }
                        }
                    },
                )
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
                            onValueChange = {
                                tokenDraft = it
                                TelegramBotController.updateSettings(
                                    context = context,
                                    botToken = it,
                                )
                            },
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
                                    onClick = { showToken = !showToken },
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
                                onClick = {
                                    TelegramBotController.updateSettings(
                                        context = context,
                                        botToken = tokenDraft,
                                        personaPrompt = personaDraft,
                                    )
                                    TelegramBotController.verifyConnection(context) { result ->
                                        result.onSuccess { msg -> onShowMessage(msg) }
                                            .onFailure { err ->
                                                onShowMessage(
                                                    err.localizedMessage ?: "Tokenni tekshirib bo'lmadi."
                                                )
                                            }
                                    }
                                },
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
                                onClick = {
                                    openTelegramTarget(
                                        tgUri = "tg://resolve?domain=BotFather",
                                        webUrl = "https://t.me/BotFather",
                                    )
                                },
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
                                text = "AI Rejim va Ko'rsatmalar",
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
                                    text = "Rasm tahlili, chatlar va Workspace buyruqlari",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            Switch(
                                checked = uiState.config.autoReplyEnabled,
                                onCheckedChange = { enabled ->
                                    TelegramBotController.updateSettings(
                                        context = context,
                                        autoReplyEnabled = enabled,
                                    )
                                },
                                modifier = Modifier.testTag("telegram_auto_reply_switch"),
                            )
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
                                    onClick = {
                                        TelegramBotController.updateSettings(
                                            context = context,
                                            replyMode = modeKey,
                                        )
                                    },
                                    label = { Text(label) },
                                    modifier = Modifier
                                        .heightIn(min = 48.dp)
                                        .testTag("telegram_reply_mode_$modeKey"),
                                )
                            }
                        }

                        OutlinedTextField(
                            value = personaDraft,
                            onValueChange = { personaDraft = it },
                            label = { Text("AI suhbat uslubi va qoidalari") },
                            minLines = 3,
                            maxLines = 6,
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("telegram_persona_input"),
                        )

                        Button(
                            onClick = {
                                TelegramBotController.updateSettings(
                                    context = context,
                                    botToken = tokenDraft,
                                    personaPrompt = personaDraft,
                                )
                                onShowMessage("Bot sozlamalari saqlandi.")
                            },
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
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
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
                                imageVector = Icons.Filled.Forum,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                            )
                            Text(
                                text = "Telegram Chatlar va Avto-Javoblar",
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.SemiBold,
                            )
                        }

                        if (uiState.logs.isNotEmpty()) {
                            TextButton(
                                onClick = { TelegramBotController.clearLogs(context) },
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

                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(
                            selected = feedTab == 0,
                            onClick = { feedTab = 0 },
                            label = { Text("Chatlar (${uiState.activeChats.size})") },
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .testTag("telegram_feed_tab_chats"),
                        )
                        FilterChip(
                            selected = feedTab == 1,
                            onClick = { feedTab = 1 },
                            label = { Text("Barcha xabarlar (${uiState.logs.size})") },
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .testTag("telegram_feed_tab_logs"),
                        )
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
                                .padding(24.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Filled.SmartToy,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(36.dp),
                            )
                            Text(
                                text = "Hali xabarlar kelmadi",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.Medium,
                            )
                            Text(
                                text = "Botni yoqing — yuborilgan rasmlar, guruh va shaxsiy chatlar, Gmail/Drive/Reja javoblari shu yerda ko'rinadi.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            } else if (feedTab == 0) {
                items(uiState.activeChats, key = { it.chatKey }) { thread ->
                    TelegramChatThreadCard(
                        thread = thread,
                        isCurrentOwner = uiState.config.ownerUserId != 0L && thread.senderId == uiState.config.ownerUserId,
                        onAssignOwner = {
                            TelegramBotController.assignOwnerFromThread(context, thread)
                            onShowMessage("${thread.senderName} bot Admini sifatida belgilandi!")
                        },
                    )
                }
            } else {
                items(uiState.logs, key = { it.id }) { log ->
                    TelegramLogCard(log = log)
                }
            }

            item { Spacer(Modifier.height(16.dp)) }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AdminAndWorkspaceCard(
    config: TelegramBotConfig,
    isSendingBriefing: Boolean,
    onCopyAdminCommand: () -> Unit,
    onClearOwner: () -> Unit,
    onToggleDailyBriefing: (Boolean) -> Unit,
    onSelectBriefingHour: (Int) -> Unit,
    onSendBriefingNow: () -> Unit,
) {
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
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Icon(
                        imageVector = Icons.Filled.AdminPanelSettings,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                    )
                    Text(
                        text = "Admin, Kunlik Reja, Gmail va Drive",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
                if (config.ownerUserId != 0L) {
                    TextButton(
                        onClick = onClearOwner,
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .testTag("clear_bot_owner_button"),
                    ) {
                        Text("Uzish")
                    }
                }
            }

            if (config.ownerUserId == 0L) {
                Text(
                    text = "Bot sizning Gmail xabarlaringizni, Drive fayllaringizni va kunlik rejalaringizni faqat sizga yuborishi uchun Telegramdan botingizga quyidagi buyruqni yuboring (yoki pastdagi Chatlar ro'yxatidan o'zingizni Admin qiling):",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Surface(
                    shape = MaterialTheme.shapes.medium,
                    color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = "/admin ${config.pairingCode}",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                        )
                        FilledTonalButton(
                            onClick = onCopyAdminCommand,
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .testTag("copy_admin_command_button"),
                        ) {
                            Icon(
                                imageVector = Icons.Filled.ContentCopy,
                                contentDescription = "Nusxalash",
                                modifier = Modifier.size(16.dp),
                            )
                            Spacer(Modifier.width(6.dp))
                            Text("Nusxalash")
                        }
                    }
                }
            } else {
                Surface(
                    shape = MaterialTheme.shapes.medium,
                    color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f),
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Text(
                            text = "Tasdiqlangan Admin: ${config.ownerName.ifBlank { "Egasi" }} (ID: ${config.ownerUserId})",
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.Bold,
                        )
                        Text(
                            text = "Telegramda botga bemalol yozing: 'bugungi rejalarim', 'gmail xabarlarimni yubor', 'drive dan ... faylni tashla' yoki rasm yuboring!",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }

                HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.25f))

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.weight(1f),
                    ) {
                        Icon(
                            imageVector = Icons.Filled.CalendarMonth,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(20.dp),
                        )
                        Column {
                            Text(
                                text = "Kunlik rejalarni Telegramga yuborish",
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.Medium,
                            )
                            Text(
                                text = "Har kuni soat ${config.dailyBriefingHour}:00 da avtomatik",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                    Switch(
                        checked = config.dailyBriefingEnabled,
                        onCheckedChange = onToggleDailyBriefing,
                        modifier = Modifier.testTag("daily_briefing_switch"),
                    )
                }

                if (config.dailyBriefingEnabled) {
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        listOf(7, 8, 9, 10).forEach { hour ->
                            FilterChip(
                                selected = config.dailyBriefingHour == hour,
                                onClick = { onSelectBriefingHour(hour) },
                                label = { Text("${hour}:00") },
                                modifier = Modifier
                                    .heightIn(min = 48.dp)
                                    .testTag("briefing_hour_$hour"),
                            )
                        }
                    }
                }

                FilledTonalButton(
                    onClick = onSendBriefingNow,
                    enabled = !isSendingBriefing,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .testTag("send_briefing_now_button"),
                ) {
                    if (isSendingBriefing) {
                        CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                        Spacer(Modifier.width(8.dp))
                        Text("Yuborilmoqda...")
                    } else {
                        Icon(
                            imageVector = Icons.Filled.Send,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(Modifier.width(8.dp))
                        Text("Bugungi rejalarni hozir Telegramga yuborish")
                    }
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
                    text = "Chatlar: $activeChatsCount",
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.Medium,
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
private fun TelegramChatThreadCard(
    thread: TelegramChatThreadSummary,
    isCurrentOwner: Boolean,
    onAssignOwner: () -> Unit,
) {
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
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.weight(1f),
                ) {
                    Icon(
                        imageVector = if (thread.isGroupChat) Icons.Filled.Groups else Icons.Filled.Person,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(18.dp),
                    )
                    Text(
                        text = buildString {
                            append(thread.chatTitle)
                            if (!thread.isGroupChat && !thread.senderUsername.isNullOrBlank()) {
                                append(" (@${thread.senderUsername})")
                            }
                        },
                        style = MaterialTheme.typography.titleSmall,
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
                        color = if (thread.sourceTag == "TG Business") {
                            MaterialTheme.colorScheme.secondaryContainer
                        } else {
                            MaterialTheme.colorScheme.primaryContainer
                        },
                    ) {
                        Text(
                            text = "${thread.sourceTag} • ${thread.messageCount}",
                            style = MaterialTheme.typography.labelSmall,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                        )
                    }
                    Text(
                        text = thread.lastTimestampText,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            Text(
                text = "Kelgan xabar: ${thread.lastUserMessage}",
                style = MaterialTheme.typography.bodyMedium,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
            )

            HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.25f))

            if (!thread.lastError.isNullOrBlank()) {
                Text(
                    text = "Xatolik: ${thread.lastError}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            } else {
                Text(
                    text = "AI javobi: ${thread.lastAiReply}",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.primary,
                )
            }

            if (isCurrentOwner) {
                Text(
                    text = "Tasdiqlangan Admin ✓",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary,
                    fontWeight = FontWeight.SemiBold,
                )
            } else if (!thread.isGroupChat && thread.senderId > 0L && thread.sourceTag == "Bot Chat") {
                TextButton(
                    onClick = onAssignOwner,
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("assign_owner_${thread.chatKey}"),
                ) {
                    Icon(
                        imageVector = Icons.Filled.AdminPanelSettings,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                    )
                    Spacer(Modifier.width(4.dp))
                    Text("Admin qilish (Gmail / Drive / Reja uchun)")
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
