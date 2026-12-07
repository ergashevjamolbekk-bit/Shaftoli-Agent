package com.example.ui.screens

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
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
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Forum
import androidx.compose.material.icons.filled.Groups
import androidx.compose.material.icons.filled.NotificationsActive
import androidx.compose.material.icons.filled.OpenInNew
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Save
import androidx.compose.material.icons.filled.Security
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
import androidx.compose.runtime.DisposableEffect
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
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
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
    val lifecycleOwner = LocalLifecycleOwner.current

    LaunchedEffect(Unit) {
        TelegramBotController.init(context)
    }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                TelegramBotController.refreshNotificationAccessState(context)
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
        }
    }

    val uiState by TelegramBotController.uiState.collectAsStateWithLifecycle()

    var tokenDraft by rememberSaveable(uiState.config.botToken) {
        mutableStateOf(uiState.config.botToken)
    }
    var personaDraft by rememberSaveable(uiState.config.personaPrompt) {
        mutableStateOf(uiState.config.personaPrompt)
    }
    var showToken by rememberSaveable { mutableStateOf(false) }
    var showBotTokenSection by rememberSaveable { mutableStateOf(false) }
    var feedTab by rememberSaveable { mutableIntStateOf(0) } // 0 = Chatlar, 1 = Barcha xabarlar

    val startServiceSafely: () -> Unit = {
        TelegramBotController.updateSettings(
            context = context,
            botToken = tokenDraft,
            personaPrompt = personaDraft,
        )
        val result = TelegramBotController.startBot(context)
        result.onSuccess {
            onShowMessage("Bot chatlarga javob berish uchun yoqildi.")
        }.onFailure { err ->
            onShowMessage(err.message ?: "Botni yoqishda xatolik.")
        }
    }

    val notificationPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
    ) { granted ->
        if (!granted) {
            onShowMessage("Bildirishnoma ruxsati berilmadi, lekin bot fon rejimida ishlaydi.")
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

    fun openNotificationListenerSettings() {
        val opened = runCatching {
            val intent = Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)
            context.startActivity(intent)
        }.isSuccess
        if (!opened) {
            onShowMessage("Bildirishnomaga kirish sozlamalarini ochib bo'lmadi.")
        }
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
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 600.dp),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            item {
                PersonalTelegramHeroCard(
                    isAccessGranted = uiState.isNotificationAccessGranted,
                    isListenerConnected = uiState.isNotificationListenerConnected,
                    personalAutoReplyEnabled = uiState.config.personalAutoReplyEnabled,
                    personalStatusText = uiState.personalStatusText,
                    activeChatsCount = uiState.activeChats.size,
                    repliedCount = uiState.repliedCount,
                    lastError = uiState.lastError,
                    onTogglePersonalAutoReply = { enabled ->
                        TelegramBotController.setPersonalAutoReplyEnabled(context, enabled)
                        onShowMessage(
                            if (enabled) {
                                "Shaxsiy Telegramingizga avto-javob yoqildi."
                            } else {
                                "Shaxsiy Telegramingizga avto-javob o'chirildi."
                            }
                        )
                    },
                    onOpenNotificationAccess = { openNotificationListenerSettings() },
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
                                imageVector = Icons.Filled.AutoAwesome,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                            )
                            Text(
                                text = "Chatlarga Avto-Javob Sozlamalari",
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.SemiBold,
                            )
                        }

                        Text(
                            text = "Qaysi chatlarga avto javob berilsin:",
                            style = MaterialTheme.typography.labelLarge,
                        )

                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            val modes = listOf(
                                "all" to "Barcha chatlar",
                                "private_only" to "Faqat shaxsiy chatlar",
                                "group_only" to "Faqat guruhlar",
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
                            label = { Text("Sizning nomingizdan AI suhbat uslubi va qoidalari") },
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
                                    personaPrompt = personaDraft,
                                )
                                onShowMessage("AI suhbat uslubi saqlandi.")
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
                                imageVector = Icons.Filled.NotificationsActive,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(36.dp),
                            )
                            Text(
                                text = "Hali Telegram xabarlari kelmadi",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.Medium,
                            )
                            Text(
                                text = "Yuqoridan bildirishnoma ruxsatini yoqing — shaxsiy Telegramingizga kim yozsa ham, AI darhol sizning nomingizdan javob yozadi va shu yerda ko'rsatadi.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            } else if (feedTab == 0) {
                items(uiState.activeChats, key = { it.chatKey }) { thread ->
                    TelegramChatThreadCard(thread = thread)
                }
            } else {
                items(uiState.logs, key = { it.id }) { log ->
                    TelegramLogCard(log = log)
                }
            }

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
                            .padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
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
                                    imageVector = Icons.Filled.SmartToy,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.secondary,
                                )
                                Column {
                                    Text(
                                        text = "Qo'shimcha: @BotFather Bot / Business",
                                        style = MaterialTheme.typography.titleSmall,
                                        fontWeight = FontWeight.SemiBold,
                                    )
                                    Text(
                                        text = if (uiState.isRunning) {
                                            uiState.statusText
                                        } else {
                                            "Bot tokeni yoki Telegram Business rejimi (ixtiyoriy)"
                                        },
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                            IconButton(
                                onClick = { showBotTokenSection = !showBotTokenSection },
                                modifier = Modifier
                                    .minimumInteractiveComponentSize()
                                    .testTag("toggle_botfather_section_button"),
                            ) {
                                Icon(
                                    imageVector = if (showBotTokenSection) {
                                        Icons.Filled.ExpandLess
                                    } else {
                                        Icons.Filled.ExpandMore
                                    },
                                    contentDescription = if (showBotTokenSection) {
                                        "Yopish"
                                    } else {
                                        "Ochish"
                                    },
                                )
                            }
                        }

                        AnimatedVisibility(visible = showBotTokenSection) {
                            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                                HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.25f))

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
                                ) {
                                    Button(
                                        onClick = {
                                            if (uiState.isRunning) {
                                                TelegramBotController.stopBot(context)
                                                onShowMessage("Telegram bot to'xtatildi.")
                                            } else {
                                                requestStartBot()
                                            }
                                        },
                                        colors = if (uiState.isRunning) {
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
                                            imageVector = if (uiState.isRunning) Icons.Filled.Stop else Icons.Filled.PlayArrow,
                                            contentDescription = null,
                                            modifier = Modifier.size(18.dp),
                                        )
                                        Spacer(Modifier.width(6.dp))
                                        Text(if (uiState.isRunning) "Botni To'xtatish" else "Botni Yoqish")
                                    }

                                    FilledTonalButton(
                                        onClick = {
                                            TelegramBotController.updateSettings(
                                                context = context,
                                                botToken = tokenDraft,
                                            )
                                            TelegramBotController.verifyConnection(context) { res ->
                                                res.onSuccess { onShowMessage(it) }
                                                    .onFailure { onShowMessage(it.localizedMessage ?: "Xatolik") }
                                            }
                                        },
                                        enabled = !uiState.isTestingConnection,
                                        modifier = Modifier
                                            .heightIn(min = 48.dp)
                                            .testTag("telegram_bot_verify_button"),
                                    ) {
                                        if (uiState.isTestingConnection) {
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
                                            Spacer(Modifier.width(6.dp))
                                            Text("Tekshirish")
                                        }
                                    }
                                }

                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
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
                                            modifier = Modifier.size(16.dp),
                                        )
                                        Spacer(Modifier.width(6.dp))
                                        Text("BotFather")
                                    }

                                    if (uiState.config.botUsername.isNotBlank()) {
                                        OutlinedButton(
                                            onClick = {
                                                openTelegramTarget(
                                                    tgUri = "tg://resolve?domain=${uiState.config.botUsername}",
                                                    webUrl = "https://t.me/${uiState.config.botUsername}",
                                                )
                                            },
                                            modifier = Modifier
                                                .heightIn(min = 48.dp)
                                                .testTag("open_telegram_bot_button"),
                                        ) {
                                            Icon(
                                                imageVector = Icons.Filled.OpenInNew,
                                                contentDescription = null,
                                                modifier = Modifier.size(16.dp),
                                            )
                                            Spacer(Modifier.width(6.dp))
                                            Text("@${uiState.config.botUsername}")
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }

            item { Spacer(Modifier.height(16.dp)) }
        }
    }
}

@Composable
private fun PersonalTelegramHeroCard(
    isAccessGranted: Boolean,
    isListenerConnected: Boolean,
    personalAutoReplyEnabled: Boolean,
    personalStatusText: String,
    activeChatsCount: Int,
    repliedCount: Int,
    lastError: String?,
    onTogglePersonalAutoReply: (Boolean) -> Unit,
    onOpenNotificationAccess: () -> Unit,
) {
    val isActiveNow = isAccessGranted && personalAutoReplyEnabled
    val gradient = Brush.linearGradient(
        colors = if (isActiveNow) {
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
                                if (isActiveNow) {
                                    MaterialTheme.colorScheme.primary
                                } else {
                                    MaterialTheme.colorScheme.surfaceVariant
                                }
                            ),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = Icons.Filled.NotificationsActive,
                            contentDescription = "Shaxsiy Telegram Avto-Javob",
                            tint = if (isActiveNow) {
                                MaterialTheme.colorScheme.onPrimary
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            },
                        )
                    }
                    Column {
                        Text(
                            text = "Shaxsiy Telegram Avto-Javob",
                            style = MaterialTheme.typography.titleLarge,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = "Sizga yozgan odamlarga AI javob beradi",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }

                Surface(
                    shape = RoundedCornerShape(50),
                    color = if (isActiveNow) {
                        MaterialTheme.colorScheme.primary
                    } else {
                        MaterialTheme.colorScheme.outline.copy(alpha = 0.2f)
                    },
                ) {
                    Text(
                        text = when {
                            !isAccessGranted -> "Ruxsat kerak"
                            isActiveNow -> "Faol"
                            else -> "O'chirilgan"
                        },
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = if (isActiveNow) {
                            MaterialTheme.colorScheme.onPrimary
                        } else {
                            MaterialTheme.colorScheme.onSurface
                        },
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                    )
                }
            }

            Text(
                text = personalStatusText,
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
                    text = "Avto-javoblar: $repliedCount",
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.Medium,
                )
                if (isAccessGranted && isListenerConnected) {
                    Text(text = "•", style = MaterialTheme.typography.labelLarge)
                    Text(
                        text = "Ulangan ✓",
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.primary,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            }

            if (isAccessGranted) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Telegramimga yozganlarga avto-javob",
                            style = MaterialTheme.typography.bodyLarge,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Text(
                            text = "Telegram bildirishnomalari yoqilgan bo'lishi kerak",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Switch(
                        checked = personalAutoReplyEnabled,
                        onCheckedChange = onTogglePersonalAutoReply,
                        modifier = Modifier.testTag("personal_telegram_auto_reply_switch"),
                    )
                }
            } else {
                Surface(
                    shape = MaterialTheme.shapes.medium,
                    color = MaterialTheme.colorScheme.surface.copy(alpha = 0.72f),
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Text(
                            text = "Qanday ishlaydi (Premium shart emas):",
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.Bold,
                        )
                        Text(
                            text = "Pastdagi tugmani bosing → 'Shaftoli Agent' (Shaftoli Telegram Avto-Javob) ruxsatini yoqing. Shundan so'ng shaxsiy Telegramingizga yozgan har bir kishiga sizning nomingizdan AI javob yozadi.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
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

            Button(
                onClick = onOpenNotificationAccess,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .testTag("telegram_notification_access_button"),
            ) {
                Icon(
                    imageVector = Icons.Filled.Security,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    if (isAccessGranted) {
                        "Bildirishnoma Ruxsati Sozlamalari ✓"
                    } else {
                        "Telegram Xabarlariga Ruxsat Berish"
                    }
                )
            }
        }
    }
}

@Composable
private fun TelegramChatThreadCard(thread: TelegramChatThreadSummary) {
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
                        color = if (thread.sourceTag == "Shaxsiy Telegram") {
                            MaterialTheme.colorScheme.primaryContainer
                        } else {
                            MaterialTheme.colorScheme.secondaryContainer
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
                    text = "AI avto-javob: ${thread.lastAiReply}",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.primary,
                )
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
                        color = if (log.sourceTag == "Shaxsiy Telegram") {
                            MaterialTheme.colorScheme.primaryContainer
                        } else {
                            MaterialTheme.colorScheme.secondaryContainer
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
