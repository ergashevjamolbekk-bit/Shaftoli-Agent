package com.example.ui.screens

import android.content.Intent
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.AttachFile
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.BookmarkAdd
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.Link
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.OpenInNew
import androidx.compose.material.icons.filled.PictureAsPdf
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import com.example.R
import com.example.model.ChatMessage
import com.example.model.DriveFileItem
import com.example.ui.components.CreatorContactMenuSheet
import com.example.ui.components.rememberVoiceSearchLauncher
import com.example.viewmodel.FirestoreState
import com.example.viewmodel.WorkspaceErrorState
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AgentChatScreen(
    messagesState: FirestoreState<List<ChatMessage>>,
    workspaceToken: String?,
    isAuthorizingWorkspace: Boolean,
    isAgentBusy: Boolean,
    agentStatusText: String?,
    streamingReply: String?,
    agentError: WorkspaceErrorState?,
    driveFiles: List<DriveFileItem>,
    messageDriveFiles: Map<String, List<DriveFileItem>>,
    streamingDriveFiles: List<DriveFileItem>,
    activeFileTransferId: String?,
    onRequestWorkspaceConsent: () -> Unit,
    onSendPrompt: (String) -> Unit,
    onOpenDriveFolder: (DriveFileItem) -> Unit,
    onAnalyzeDriveFile: (DriveFileItem, String) -> Unit,
    onDownloadDriveFile: (DriveFileItem) -> Unit,
    onShareDriveFile: (DriveFileItem) -> Unit,
    onVoiceUnavailable: (String) -> Unit,
    onSaveNote: (title: String, summary: String, sourceType: String, sourceRef: String?) -> Unit,
    onClearChat: () -> Unit,
    onDismissError: () -> Unit,
) {
    val context = LocalContext.current
    var inputText by rememberSaveable { mutableStateOf("") }
    var showDrivePicker by remember { mutableStateOf(false) }
    var showCreatorMenu by remember { mutableStateOf(false) }
    val listState = rememberLazyListState()

    val launchVoicePrompt = rememberVoiceSearchLauncher(
        promptText = "Gapiring — Shaftoli Agent eshitmoqda...",
        onResult = { spoken ->
            if (!isAgentBusy) {
                onSendPrompt(spoken)
            } else {
                inputText = spoken
            }
        },
        onUnavailable = onVoiceUnavailable,
    )

    val messages = (messagesState as? FirestoreState.Success)?.data.orEmpty()

    LaunchedEffect(messages.size, streamingReply) {
        val total = messages.size + if (streamingReply != null) 1 else 0
        if (total > 0) {
            listState.animateScrollToItem(total - 1)
        }
    }

    CreatorContactMenuSheet(
        visible = showCreatorMenu,
        onDismiss = { showCreatorMenu = false },
    )

    if (showDrivePicker) {
        BackHandler { showDrivePicker = false }
        ModalBottomSheet(onDismissRequest = { showDrivePicker = false }) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 8.dp)
            ) {
                Text(
                    text = "Drive faylini AI tahlilga tanlang",
                    style = MaterialTheme.typography.titleLarge,
                )
                Spacer(Modifier.height(6.dp))
                Text(
                    text = "Rasm, PDF yoki Google hujjatni tanlang — Gemini uni o'qib tahlil qilib beradi.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(14.dp))
                if (workspaceToken == null) {
                    Button(
                        onClick = {
                            showDrivePicker = false
                            onRequestWorkspaceConsent()
                        },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text("Avval Google Workspace-ga ruxsat bering")
                    }
                    Spacer(Modifier.height(24.dp))
                } else if (driveFiles.isEmpty()) {
                    Text(
                        text = "Hozircha Drive fayllari topilmadi. Workspace bo'limidan yangilang.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(vertical = 20.dp),
                    )
                } else {
                    LazyColumn(
                        modifier = Modifier.height(340.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        items(driveFiles, key = { it.id }) { file ->
                            val icon = when {
                                file.isFolder -> Icons.Default.Folder
                                file.isImage -> Icons.Default.Image
                                file.isPdf -> Icons.Default.PictureAsPdf
                                else -> Icons.Default.Description
                            }
                            Card(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable {
                                        showDrivePicker = false
                                        val prompt = inputText.trim().ifBlank {
                                            "Ushbu faylni to'liq tahlil qilib, asosiy ma'lumotlarni tushuntirib ber."
                                        }
                                        inputText = ""
                                        onAnalyzeDriveFile(file, prompt)
                                    },
                                colors = CardDefaults.cardColors(
                                    containerColor = MaterialTheme.colorScheme.surfaceContainerHigh
                                ),
                            ) {
                                Row(
                                    modifier = Modifier.padding(14.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Icon(
                                        imageVector = icon,
                                        contentDescription = null,
                                        tint = if (file.isFolder) MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.primary,
                                    )
                                    Spacer(Modifier.width(12.dp))
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = file.name,
                                            style = MaterialTheme.typography.titleSmall,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                        Text(
                                            text = if (file.isFolder) "Papka" else file.mimeType.substringAfterLast('/'),
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                    Icon(
                                        imageVector = Icons.Default.AutoAwesome,
                                        contentDescription = "Tahlil qilish",
                                        tint = MaterialTheme.colorScheme.tertiary,
                                    )
                                }
                            }
                        }
                    }
                    Spacer(Modifier.height(16.dp))
                }
            }
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .widthIn(max = 780.dp)
    ) {
        // Top Header
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Image(
                    painter = painterResource(id = R.drawable.img_shaftoli_agent),
                    contentDescription = "Shaftoli Agent Avatar",
                    contentScale = ContentScale.Crop,
                    modifier = Modifier
                        .size(42.dp)
                        .clip(CircleShape)
                        .border(1.5.dp, MaterialTheme.colorScheme.primary, CircleShape),
                )
                Spacer(Modifier.width(12.dp))
                Column {
                    Text(
                        text = "Shaftoli Agent",
                        style = MaterialTheme.typography.titleLarge,
                    )
                    Text(
                        text = if (workspaceToken != null) {
                            "Google Workspace ulangan"
                        } else {
                            "Workspace ulanmagan"
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = if (workspaceToken != null) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            MaterialTheme.colorScheme.tertiary
                        },
                    )
                }
            }

            Row(verticalAlignment = Alignment.CenterVertically) {
                if (messages.isNotEmpty()) {
                    IconButton(
                        onClick = onClearChat,
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .testTag("clear_chat_button"),
                    ) {
                        Icon(
                            imageVector = Icons.Default.DeleteSweep,
                            contentDescription = "Suhbatni tozalash",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                IconButton(
                    onClick = { showCreatorMenu = true },
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .testTag("creator_menu_button"),
                ) {
                    Icon(
                        imageVector = Icons.Default.Menu,
                        contentDescription = "Aloqa menyusi",
                        tint = MaterialTheme.colorScheme.primary,
                    )
                }
            }
        }

        // Workspace Consent Banner
        AnimatedVisibility(visible = workspaceToken == null) {
            Card(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 4.dp),
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.7f)
                ),
                shape = RoundedCornerShape(16.dp),
            ) {
                Row(
                    modifier = Modifier.padding(14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        imageVector = Icons.Default.Link,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                    )
                    Spacer(Modifier.width(12.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Gmail, Drive, Kalendar va Kontaktlarni ulang",
                            style = MaterialTheme.typography.titleSmall,
                        )
                        Text(
                            text = "Agent shaxsiy ma'lumotlaringiz bilan ishlashi uchun bir marta ruxsat bering.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Spacer(Modifier.width(8.dp))
                    Button(
                        onClick = onRequestWorkspaceConsent,
                        enabled = !isAuthorizingWorkspace,
                        modifier = Modifier.testTag("connect_workspace_button"),
                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
                    ) {
                        if (isAuthorizingWorkspace) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(16.dp),
                                strokeWidth = 2.dp,
                                color = MaterialTheme.colorScheme.onPrimary,
                            )
                        } else {
                            Text("Ulash")
                        }
                    }
                }
            }
        }

        // Quick Prompts Row
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            val quickPrompts = listOf(
                "Bugungi rejalarimni ayt",
                "Bugun ob-havo qanday?",
                "Oxirgi Gmail xatlarimni o'qib ber",
                "Drivedagi oxirgi fayllarimni top",
                "Kontaktlarimni ko'rsat",
                "Sun'iy intellekt qanday ishlashini tushuntir",
            )
            quickPrompts.forEach { suggestion ->
                AssistChip(
                    onClick = { onSendPrompt(suggestion) },
                    label = { Text(suggestion, style = MaterialTheme.typography.bodySmall) },
                )
            }
        }

        // Error Banner
        AnimatedVisibility(visible = agentError != null) {
            val err = agentError
            Card(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 4.dp),
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.error.copy(alpha = 0.14f)
                ),
            ) {
                Column(modifier = Modifier.padding(12.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = err?.message.orEmpty(),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                            modifier = Modifier.weight(1f),
                        )
                        IconButton(
                            onClick = onDismissError,
                            modifier = Modifier.minimumInteractiveComponentSize(),
                        ) {
                            Icon(
                                imageVector = Icons.Default.Close,
                                contentDescription = "Yopish",
                                tint = MaterialTheme.colorScheme.error,
                            )
                        }
                    }
                    val activationUrl = err?.activationUrl
                    if (!activationUrl.isNullOrBlank()) {
                        Spacer(Modifier.height(8.dp))
                        Button(
                            onClick = {
                                runCatching {
                                    context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(activationUrl)))
                                }
                            },
                            modifier = Modifier.testTag("open_api_console_button"),
                        ) {
                            Icon(Icons.Default.OpenInNew, null, Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Google Cloud Console-da yoqish")
                        }
                    }
                }
            }
        }

        // Chat Feed
        Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
            if (messagesState is FirestoreState.Loading) {
                CircularProgressIndicator(modifier = Modifier.align(Alignment.Center))
            } else if (messages.isEmpty() && streamingReply == null) {
                EmptyAgentHero(
                    modifier = Modifier
                        .align(Alignment.Center)
                        .padding(24.dp),
                    onSuggestionClick = onSendPrompt,
                )
            } else {
                LazyColumn(
                    state = listState,
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    items(messages, key = { it.id.ifBlank { it.hashCode().toString() } }) { msg ->
                        val resolvedFiles = remember(msg.id, msg.attachedFilesJson, messageDriveFiles) {
                            messageDriveFiles[msg.id]?.takeIf { it.isNotEmpty() }
                                ?: msg.parsedAttachedFiles()
                        }
                        ChatBubble(
                            message = msg,
                            attachedFiles = resolvedFiles,
                            activeFileTransferId = activeFileTransferId,
                            onOpenFolder = onOpenDriveFolder,
                            onAnalyzeFile = { file ->
                                onAnalyzeDriveFile(
                                    file,
                                    "Ushbu faylni to'liq tahlil qilib, asosiy ma'lumotlarni tushuntirib ber."
                                )
                            },
                            onDownloadFile = onDownloadDriveFile,
                            onShareFile = onShareDriveFile,
                            onSave = {
                                onSaveNote(
                                    msg.attachmentTitle ?: "AI Suhbat Xulosasi",
                                    msg.content,
                                    if (msg.attachmentTitle != null) "drive" else "topic",
                                    msg.toolSummary,
                                )
                            },
                        )
                    }
                    if (streamingReply != null) {
                        item(key = "streaming_turn") {
                            ChatBubble(
                                message = ChatMessage(
                                    id = "streaming",
                                    role = "model",
                                    content = streamingReply,
                                    toolSummary = agentStatusText,
                                ),
                                attachedFiles = streamingDriveFiles,
                                activeFileTransferId = activeFileTransferId,
                                onOpenFolder = onOpenDriveFolder,
                                onAnalyzeFile = { file ->
                                    onAnalyzeDriveFile(
                                        file,
                                        "Ushbu faylni to'liq tahlil qilib, asosiy ma'lumotlarni tushuntirib ber."
                                    )
                                },
                                onDownloadFile = onDownloadDriveFile,
                                onShareFile = onShareDriveFile,
                                onSave = {},
                                isStreaming = true,
                            )
                        }
                    }
                }
            }
        }

        // Live Tool Status Indicator
        AnimatedVisibility(visible = isAgentBusy && agentStatusText != null) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                CircularProgressIndicator(
                    modifier = Modifier.size(14.dp),
                    strokeWidth = 2.dp,
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    text = agentStatusText.orEmpty(),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
        }

        // Bottom Composer
        Surface(
            tonalElevation = 4.dp,
            color = MaterialTheme.colorScheme.surfaceContainer,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(
                    onClick = { showDrivePicker = true },
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .testTag("attach_drive_button"),
                ) {
                    Icon(
                        imageVector = Icons.Default.AttachFile,
                        contentDescription = "Drive faylini tahlilga biriktirish",
                        tint = MaterialTheme.colorScheme.primary,
                    )
                }

                OutlinedTextField(
                    value = inputText,
                    onValueChange = { inputText = it },
                    placeholder = {
                        Text(
                            text = "Savol bering yoki vazifa buyuring...",
                            style = MaterialTheme.typography.bodyMedium,
                        )
                    },
                    maxLines = 4,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                    keyboardActions = KeyboardActions(
                        onSend = {
                            if (inputText.isNotBlank() && !isAgentBusy) {
                                val text = inputText
                                inputText = ""
                                onSendPrompt(text)
                            }
                        }
                    ),
                    shape = RoundedCornerShape(22.dp),
                    modifier = Modifier
                        .weight(1f)
                        .testTag("agent_prompt_input"),
                )

                IconButton(
                    onClick = launchVoicePrompt,
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .testTag("voice_prompt_button"),
                ) {
                    Icon(
                        imageVector = Icons.Default.Mic,
                        contentDescription = "Ovoz bilan qidirish",
                        tint = MaterialTheme.colorScheme.secondary,
                    )
                }

                Spacer(Modifier.width(4.dp))

                FilledIconButton(
                    onClick = {
                        val text = inputText
                        inputText = ""
                        onSendPrompt(text)
                    },
                    enabled = inputText.isNotBlank() && !isAgentBusy,
                    modifier = Modifier
                        .size(48.dp)
                        .testTag("send_prompt_button"),
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.Send,
                        contentDescription = "Yuborish",
                    )
                }
            }
        }
    }
}

@Composable
private fun ChatBubble(
    message: ChatMessage,
    attachedFiles: List<DriveFileItem>,
    activeFileTransferId: String?,
    onOpenFolder: (DriveFileItem) -> Unit,
    onAnalyzeFile: (DriveFileItem) -> Unit,
    onDownloadFile: (DriveFileItem) -> Unit,
    onShareFile: (DriveFileItem) -> Unit,
    onSave: () -> Unit,
    isStreaming: Boolean = false,
) {
    val isUser = message.role == "user"
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = if (isUser) Arrangement.End else Arrangement.Start,
    ) {
        Surface(
            shape = RoundedCornerShape(
                topStart = 20.dp,
                topEnd = 20.dp,
                bottomStart = if (isUser) 20.dp else 4.dp,
                bottomEnd = if (isUser) 4.dp else 20.dp,
            ),
            color = if (isUser) {
                MaterialTheme.colorScheme.primaryContainer
            } else {
                MaterialTheme.colorScheme.surfaceContainerHigh
            },
            modifier = Modifier.widthIn(max = 560.dp),
        ) {
            Column(modifier = Modifier.padding(14.dp)) {
                if (!message.toolSummary.isNullOrBlank()) {
                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.7f),
                        modifier = Modifier.padding(bottom = 8.dp),
                    ) {
                        Text(
                            text = message.toolSummary,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.secondary,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                        )
                    }
                }
                Text(
                    text = message.content,
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                if (!isUser && attachedFiles.isNotEmpty()) {
                    Spacer(Modifier.height(12.dp))
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        attachedFiles.forEach { file ->
                            ChatDriveFileWindow(
                                file = file,
                                isTransferring = activeFileTransferId == file.id,
                                onOpenFolder = { onOpenFolder(file) },
                                onShareFile = { onShareFile(file) },
                                onAnalyzeFile = { onAnalyzeFile(file) },
                                onDownloadFile = { onDownloadFile(file) },
                            )
                        }
                    }
                }
                if (!isUser && !isStreaming) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 6.dp),
                        horizontalArrangement = Arrangement.End,
                    ) {
                        TextButton(
                            onClick = onSave,
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Default.BookmarkAdd,
                                contentDescription = "Eslatmalarga saqlash",
                                modifier = Modifier.size(16.dp),
                            )
                            Spacer(Modifier.width(4.dp))
                            Text("Saqlash", style = MaterialTheme.typography.labelSmall)
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ChatDriveFileWindow(
    file: DriveFileItem,
    isTransferring: Boolean,
    onOpenFolder: () -> Unit,
    onShareFile: () -> Unit,
    onAnalyzeFile: () -> Unit,
    onDownloadFile: () -> Unit,
) {
    val fileIcon = when {
        file.isFolder -> Icons.Default.Folder
        file.isImage -> Icons.Default.Image
        file.isPdf -> Icons.Default.PictureAsPdf
        else -> Icons.Default.Description
    }
    val typeBadge = when {
        file.isFolder -> "Papka"
        file.isPdf -> "PDF hujjat"
        file.isImage -> "Rasm"
        file.mimeType == "application/vnd.google-apps.document" || "wordprocessing" in file.mimeType -> "Hujjat"
        file.mimeType == "application/vnd.google-apps.spreadsheet" || "spreadsheet" in file.mimeType -> "Jadval"
        file.mimeType == "application/vnd.google-apps.presentation" || "presentation" in file.mimeType -> "Taqdimot"
        else -> file.mimeType.substringAfterLast('/').uppercase(Locale.ROOT).take(12)
    }

    Surface(
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surface,
        tonalElevation = 2.dp,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.65f)),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("chat_file_window_${file.id}"),
    ) {
        Column(modifier = Modifier.padding(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (file.isImage && !file.thumbnailLink.isNullOrBlank()) {
                    AsyncImage(
                        model = file.thumbnailLink,
                        contentDescription = file.name,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier
                            .size(44.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .background(MaterialTheme.colorScheme.primaryContainer),
                    )
                } else {
                    Box(
                        modifier = Modifier
                            .size(44.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .background(
                                if (file.isFolder) {
                                    MaterialTheme.colorScheme.tertiaryContainer.copy(alpha = 0.85f)
                                } else {
                                    MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.75f)
                                }
                            ),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = fileIcon,
                            contentDescription = null,
                            tint = if (file.isFolder) MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(24.dp),
                        )
                    }
                }
                Spacer(Modifier.width(12.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = file.name,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Spacer(Modifier.height(2.dp))
                    Text(
                        text = if (file.isFolder) {
                            "Papka • Google Drive"
                        } else {
                            "$typeBadge • ${formatChatFileSize(file.sizeBytes)}"
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            if (isTransferring) {
                Spacer(Modifier.height(8.dp))
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            }

            Spacer(Modifier.height(10.dp))

            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (file.isFolder) {
                    Button(
                        onClick = onOpenFolder,
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                        modifier = Modifier
                            .defaultMinSize(minHeight = 48.dp)
                            .testTag("chat_file_open_${file.id}"),
                    ) {
                        Icon(Icons.Default.FolderOpen, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Ochish", style = MaterialTheme.typography.labelMedium)
                    }
                }

                FilledTonalButton(
                    onClick = { if (!isTransferring) onShareFile() },
                    enabled = !isTransferring,
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                    modifier = Modifier
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("chat_file_share_${file.id}"),
                ) {
                    Icon(Icons.Default.Share, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Ulashish", style = MaterialTheme.typography.labelMedium)
                }

                FilledTonalButton(
                    onClick = onAnalyzeFile,
                    colors = ButtonDefaults.filledTonalButtonColors(
                        containerColor = MaterialTheme.colorScheme.tertiaryContainer,
                        contentColor = MaterialTheme.colorScheme.onTertiaryContainer,
                    ),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                    modifier = Modifier
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("chat_file_analyze_${file.id}"),
                ) {
                    Icon(Icons.Default.AutoAwesome, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Tahlil qilish", style = MaterialTheme.typography.labelMedium)
                }

                OutlinedButton(
                    onClick = { if (!isTransferring) onDownloadFile() },
                    enabled = !isTransferring,
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                    modifier = Modifier
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("chat_file_download_${file.id}"),
                ) {
                    Icon(Icons.Default.Download, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Yuklash", style = MaterialTheme.typography.labelMedium)
                }
            }
        }
    }
}

private fun formatChatFileSize(bytes: Long): String {
    if (bytes <= 0L) return "Google Drive"
    val kb = bytes / 1024.0
    if (kb < 1024.0) return String.format(Locale.US, "%.0f KB", kb.coerceAtLeast(1.0))
    return String.format(Locale.US, "%.1f MB", kb / 1024.0)
}

@Composable
private fun EmptyAgentHero(
    modifier: Modifier = Modifier,
    onSuggestionClick: (String) -> Unit,
) {
    Column(
        modifier = modifier,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Image(
            painter = painterResource(id = R.drawable.img_shaftoli_agent),
            contentDescription = "Shaftoli Agent",
            contentScale = ContentScale.Crop,
            modifier = Modifier
                .size(92.dp)
                .clip(CircleShape)
                .border(2.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.6f), CircleShape),
        )
        Spacer(Modifier.height(16.dp))
        Text(
            text = "Salom! Qanday yordam beray?",
            style = MaterialTheme.typography.headlineSmall,
            fontWeight = FontWeight.Bold,
        )
        Spacer(Modifier.height(8.dp))
        Text(
            text = "Men Google Workspace xatlaringizni o'qiyman va tarjima qilaman, Drive rasm/PDF fayllarini tahlil qilaman, kunlik rejalaringiz, kontaktlaringiz, ob-havo hamda istalgan mavzuni tushuntirib beraman.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(16.dp))
        Card(
            modifier = Modifier
                .fillMaxWidth()
                .clickable { onSuggestionClick("Bugungi kunlik rejalarim va ob-havo haqida qisqacha ma'lumot ber") },
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
        ) {
            Row(
                modifier = Modifier.padding(14.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    imageVector = Icons.Default.AutoAwesome,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                )
                Spacer(Modifier.width(10.dp))
                Text(
                    text = "\"Bugungi kunlik rejalarim va ob-havo haqida qisqacha ma'lumot ber\"",
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        }
    }
}
