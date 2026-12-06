package com.example.ui.screens

import android.content.Intent
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.filled.Reply
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Business
import androidx.compose.material.icons.filled.CalendarToday
import androidx.compose.material.icons.filled.Computer
import androidx.compose.material.icons.filled.Contacts
import androidx.compose.material.icons.filled.CreateNewFolder
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Email
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.LocationOn
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.OpenInNew
import androidx.compose.material.icons.filled.PersonAdd
import androidx.compose.material.icons.filled.Phone
import androidx.compose.material.icons.filled.PictureAsPdf
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Translate
import androidx.compose.material.icons.filled.UploadFile
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import com.example.model.CalendarEventItem
import com.example.model.ContactItem
import com.example.model.DriveFileItem
import com.example.model.GmailMessageItem
import com.example.ui.components.CreateCalendarEventDialog
import com.example.ui.components.CreateContactDialog
import com.example.ui.components.CreateDriveFolderDialog
import com.example.ui.components.EmailAiReplyDialog
import com.example.ui.components.rememberVoiceSearchLauncher
import com.example.viewmodel.DriveFolderBreadcrumb
import com.example.viewmodel.EmailReplyDraftState
import com.example.viewmodel.WorkspaceErrorState

@Composable
fun WorkspaceHubScreen(
    workspaceToken: String?,
    isAuthorizingWorkspace: Boolean,
    gmailMessages: List<GmailMessageItem>,
    isGmailLoading: Boolean,
    gmailError: WorkspaceErrorState?,
    driveFiles: List<DriveFileItem>,
    isDriveLoading: Boolean,
    driveError: WorkspaceErrorState?,
    driveFilter: String,
    driveFolderPath: List<DriveFolderBreadcrumb>,
    computerFiles: List<DriveFileItem>,
    isComputerLoading: Boolean,
    computerError: WorkspaceErrorState?,
    computerFolderPath: List<DriveFolderBreadcrumb>,
    calendarEvents: List<CalendarEventItem>,
    isCalendarLoading: Boolean,
    calendarError: WorkspaceErrorState?,
    calendarSpanMode: String,
    contacts: List<ContactItem>,
    isContactsLoading: Boolean,
    contactsError: WorkspaceErrorState?,
    activeFileTransferId: String?,
    emailReplyDraft: EmailReplyDraftState,
    isWorkspaceWriteBusy: Boolean,
    onRequestWorkspaceConsent: () -> Unit,
    onSearchGmail: (String) -> Unit,
    onEmailAiAction: (GmailMessageItem, String) -> Unit,
    onEmailAiReply: (GmailMessageItem) -> Unit,
    onUpdateEmailReplyDraft: (String?, String?, String?, String?) -> Unit,
    onRegenerateEmailReply: (String) -> Unit,
    onSendEmailReply: () -> Unit,
    onDismissEmailReply: () -> Unit,
    onSearchDrive: (String, String) -> Unit,
    onOpenDriveFolder: (DriveFileItem) -> Unit,
    onNavigateDriveBreadcrumb: (Int) -> Unit,
    onNavigateDriveUp: () -> Boolean,
    onSearchComputer: (String) -> Unit,
    onOpenComputerFolder: (DriveFileItem) -> Unit,
    onNavigateComputerBreadcrumb: (Int) -> Unit,
    onNavigateComputerUp: () -> Boolean,
    onAnalyzeDriveFile: (DriveFileItem, String) -> Unit,
    onDownloadDriveFile: (DriveFileItem) -> Unit,
    onShareDriveFile: (DriveFileItem) -> Unit,
    onCreateDriveFolder: (String, Boolean) -> Unit,
    onUploadDriveFile: (Uri, Boolean) -> Unit,
    onVoiceUnavailable: (String) -> Unit,
    onLoadCalendar: (String) -> Unit,
    onSummarizeCalendar: () -> Unit,
    onCreateCalendarEvent: (String, String, String, String, String?, String?) -> Unit,
    onSearchContacts: (String) -> Unit,
    onAskAgentAboutContact: (ContactItem) -> Unit,
    onCreateContact: (String, String?, String?, String?, String?) -> Unit,
) {
    var selectedSection by rememberSaveable { mutableIntStateOf(0) }
    var filePromptTarget by remember { mutableStateOf<DriveFileItem?>(null) }
    var customFileQuestion by remember { mutableStateOf("") }
    var showCreateFolderDialog by remember { mutableStateOf(false) }
    var createFolderInComputer by remember { mutableStateOf(false) }
    var uploadInComputer by remember { mutableStateOf(false) }
    var showCreateEventDialog by remember { mutableStateOf(false) }
    var showCreateContactDialog by remember { mutableStateOf(false) }

    val driveUploadPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            onUploadDriveFile(uri, uploadInComputer)
        }
    }

    EmailAiReplyDialog(
        state = emailReplyDraft,
        onDismiss = onDismissEmailReply,
        onUpdateDraft = onUpdateEmailReplyDraft,
        onRegenerate = onRegenerateEmailReply,
        onSend = onSendEmailReply,
        onRequestConsent = onRequestWorkspaceConsent,
    )

    if (showCreateFolderDialog) {
        val currentFolderName = if (createFolderInComputer) {
            computerFolderPath.lastOrNull()?.name
        } else {
            driveFolderPath.lastOrNull()?.name
        }
        CreateDriveFolderDialog(
            currentFolderName = currentFolderName,
            onDismiss = { showCreateFolderDialog = false },
            onCreate = { folderName ->
                showCreateFolderDialog = false
                onCreateDriveFolder(folderName, createFolderInComputer)
            },
        )
    }

    if (showCreateEventDialog) {
        CreateCalendarEventDialog(
            onDismiss = { showCreateEventDialog = false },
            onCreate = { summary, date, startTime, endTime, location, description ->
                showCreateEventDialog = false
                onCreateCalendarEvent(summary, date, startTime, endTime, location, description)
            },
        )
    }

    if (showCreateContactDialog) {
        CreateContactDialog(
            onDismiss = { showCreateContactDialog = false },
            onCreate = { givenName, familyName, phone, email, organization ->
                showCreateContactDialog = false
                onCreateContact(givenName, familyName, phone, email, organization)
            },
        )
    }

    if (filePromptTarget != null) {
        val target = filePromptTarget!!
        AlertDialog(
            onDismissRequest = { filePromptTarget = null },
            title = { Text("Drive faylini AI tahlil qilish", maxLines = 1, overflow = TextOverflow.Ellipsis) },
            text = {
                Column {
                    Text(
                        text = target.name,
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.primary,
                    )
                    Spacer(Modifier.height(10.dp))
                    OutlinedTextField(
                        value = customFileQuestion,
                        onValueChange = { customFileQuestion = it },
                        label = { Text("Nima haqida tahlil qilay? (ixtiyoriy)") },
                        placeholder = { Text("Masalan: Asosiy xulosa va raqamlarni chiqarib ber") },
                        maxLines = 3,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        val q = customFileQuestion
                        filePromptTarget = null
                        customFileQuestion = ""
                        onAnalyzeDriveFile(target, q)
                    }
                ) {
                    Text("Tahlil qilish")
                }
            },
            dismissButton = {
                TextButton(onClick = { filePromptTarget = null }) {
                    Text("Bekor qilish")
                }
            },
        )
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .widthIn(max = 820.dp)
            .padding(horizontal = 16.dp)
    ) {
        Spacer(Modifier.height(10.dp))
        Text(
            text = "Google Workspace",
            style = MaterialTheme.typography.headlineMedium,
        )
        Spacer(Modifier.height(10.dp))

        val sections = listOf(
            "Gmail" to Icons.Default.Email,
            "Drive" to Icons.Default.FolderOpen,
            "Kompyuter" to Icons.Default.Computer,
            "Rejalar" to Icons.Default.CalendarToday,
            "Kontaktlar" to Icons.Default.Contacts,
        )
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            sections.forEachIndexed { idx, (label, icon) ->
                FilterChip(
                    selected = selectedSection == idx,
                    onClick = { selectedSection = idx },
                    label = { Text(label) },
                    leadingIcon = {
                        Icon(
                            imageVector = icon,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                    },
                    modifier = Modifier.testTag("workspace_tab_$idx"),
                )
            }
        }

        Spacer(Modifier.height(12.dp))

        if (workspaceToken == null) {
            WorkspacePermissionPromptCard(
                isLoading = isAuthorizingWorkspace,
                onConnect = onRequestWorkspaceConsent,
            )
        } else {
            when (selectedSection) {
                0 -> GmailSection(
                    messages = gmailMessages,
                    isLoading = isGmailLoading,
                    error = gmailError,
                    onSearch = onSearchGmail,
                    onEmailAction = onEmailAiAction,
                    onEmailAiReply = onEmailAiReply,
                    onVoiceUnavailable = onVoiceUnavailable,
                )
                1 -> DriveSection(
                    files = driveFiles,
                    isLoading = isDriveLoading,
                    isWriteBusy = isWorkspaceWriteBusy,
                    error = driveError,
                    activeFilter = driveFilter,
                    folderPath = driveFolderPath,
                    activeFileTransferId = activeFileTransferId,
                    onSearch = onSearchDrive,
                    onOpenFolder = onOpenDriveFolder,
                    onNavigateBreadcrumb = onNavigateDriveBreadcrumb,
                    onNavigateUp = onNavigateDriveUp,
                    onAnalyzeClick = { filePromptTarget = it },
                    onDownloadClick = onDownloadDriveFile,
                    onShareClick = onShareDriveFile,
                    onCreateFolderClick = {
                        createFolderInComputer = false
                        showCreateFolderDialog = true
                    },
                    onUploadFileClick = {
                        uploadInComputer = false
                        driveUploadPicker.launch(arrayOf("*/*"))
                    },
                    onVoiceUnavailable = onVoiceUnavailable,
                )
                2 -> ComputerSection(
                    files = computerFiles,
                    isLoading = isComputerLoading,
                    isWriteBusy = isWorkspaceWriteBusy,
                    error = computerError,
                    folderPath = computerFolderPath,
                    activeFileTransferId = activeFileTransferId,
                    onSearch = onSearchComputer,
                    onOpenFolder = onOpenComputerFolder,
                    onNavigateBreadcrumb = onNavigateComputerBreadcrumb,
                    onNavigateUp = onNavigateComputerUp,
                    onAnalyzeClick = { filePromptTarget = it },
                    onDownloadClick = onDownloadDriveFile,
                    onShareClick = onShareDriveFile,
                    onCreateFolderClick = {
                        createFolderInComputer = true
                        showCreateFolderDialog = true
                    },
                    onUploadFileClick = {
                        uploadInComputer = true
                        driveUploadPicker.launch(arrayOf("*/*"))
                    },
                    onVoiceUnavailable = onVoiceUnavailable,
                )
                3 -> CalendarSection(
                    events = calendarEvents,
                    isLoading = isCalendarLoading,
                    isWriteBusy = isWorkspaceWriteBusy,
                    error = calendarError,
                    spanMode = calendarSpanMode,
                    onSelectSpan = onLoadCalendar,
                    onSummarize = onSummarizeCalendar,
                    onAddEventClick = { showCreateEventDialog = true },
                )
                else -> ContactsSection(
                    contacts = contacts,
                    isLoading = isContactsLoading,
                    isWriteBusy = isWorkspaceWriteBusy,
                    error = contactsError,
                    onSearch = onSearchContacts,
                    onAskAgent = onAskAgentAboutContact,
                    onAddContactClick = { showCreateContactDialog = true },
                    onVoiceUnavailable = onVoiceUnavailable,
                )
            }
        }
    }
}

@Composable
private fun WorkspacePermissionPromptCard(
    isLoading: Boolean,
    onConnect: () -> Unit,
) {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 20.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
        shape = RoundedCornerShape(22.dp),
    ) {
        Column(
            modifier = Modifier.padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Icon(
                imageVector = Icons.Default.AutoAwesome,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(48.dp),
            )
            Spacer(Modifier.height(14.dp))
            Text(
                text = "Google Workspace ruxsati kerak",
                style = MaterialTheme.typography.titleLarge,
            )
            Spacer(Modifier.height(8.dp))
            Text(
                text = "Gmail xatlaringiz, Drive rasm/PDF fayllaringiz, Kalendar rejalaringiz va Kontaktlaringizni ko'rish hamda AI orqali tahlil qilish uchun ruxsat bering.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(18.dp))
            Button(
                onClick = onConnect,
                enabled = !isLoading,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(50.dp)
                    .testTag("grant_workspace_oauth_button"),
            ) {
                if (isLoading) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(20.dp),
                        strokeWidth = 2.dp,
                        color = MaterialTheme.colorScheme.onPrimary,
                    )
                } else {
                    Text("Google Workspace-ga ruxsat berish")
                }
            }
        }
    }
}

@Composable
private fun SearchRow(
    query: String,
    onQueryChange: (String) -> Unit,
    placeholder: String,
    onSubmit: () -> Unit,
    onRefresh: () -> Unit,
    onVoiceQuery: (String) -> Unit,
    onVoiceUnavailable: (String) -> Unit,
    testTag: String,
) {
    val launchVoice = rememberVoiceSearchLauncher(
        promptText = placeholder,
        onResult = onVoiceQuery,
        onUnavailable = onVoiceUnavailable,
    )
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        OutlinedTextField(
            value = query,
            onValueChange = onQueryChange,
            placeholder = { Text(placeholder) },
            singleLine = true,
            leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
            trailingIcon = {
                IconButton(
                    onClick = launchVoice,
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .testTag("${testTag}_voice"),
                ) {
                    Icon(
                        imageVector = Icons.Default.Mic,
                        contentDescription = "Ovoz bilan qidirish",
                        tint = MaterialTheme.colorScheme.secondary,
                    )
                }
            },
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            keyboardActions = KeyboardActions(onSearch = { onSubmit() }),
            shape = RoundedCornerShape(16.dp),
            modifier = Modifier
                .weight(1f)
                .testTag(testTag),
        )
        Spacer(Modifier.width(8.dp))
        IconButton(
            onClick = onRefresh,
            modifier = Modifier.minimumInteractiveComponentSize(),
        ) {
            Icon(
                imageVector = Icons.Default.Refresh,
                contentDescription = "Yangilash",
                tint = MaterialTheme.colorScheme.primary,
            )
        }
    }
}

@Composable
private fun GmailSection(
    messages: List<GmailMessageItem>,
    isLoading: Boolean,
    error: WorkspaceErrorState?,
    onSearch: (String) -> Unit,
    onEmailAction: (GmailMessageItem, String) -> Unit,
    onEmailAiReply: (GmailMessageItem) -> Unit,
    onVoiceUnavailable: (String) -> Unit,
) {
    var query by rememberSaveable { mutableStateOf("") }
    Column(modifier = Modifier.fillMaxSize()) {
        SearchRow(
            query = query,
            onQueryChange = { query = it },
            placeholder = "Gmail xatlaridan qidirish...",
            onSubmit = { onSearch(query) },
            onRefresh = { onSearch(query) },
            onVoiceQuery = { spoken ->
                query = spoken
                onSearch(spoken)
            },
            onVoiceUnavailable = onVoiceUnavailable,
            testTag = "gmail_search_input",
        )
        Spacer(Modifier.height(10.dp))

        if (isLoading) {
            Box(Modifier.fillMaxSize()) {
                CircularProgressIndicator(Modifier.align(Alignment.Center))
            }
        } else if (error != null) {
            ErrorStateCard(error) { onSearch(query) }
        } else if (messages.isEmpty()) {
            EmptyStateCard("Xatlar topilmadi", "Qidiruv so'zini o'zgartiring yoki yangilang.")
        } else {
            LazyColumn(
                verticalArrangement = Arrangement.spacedBy(10.dp),
                contentPadding = PaddingValues(bottom = 16.dp),
            ) {
                items(messages, key = { it.id }) { email ->
                    Card(
                        colors = CardDefaults.cardColors(
                            containerColor = MaterialTheme.colorScheme.surfaceContainer
                        ),
                        shape = RoundedCornerShape(18.dp),
                    ) {
                        Column(modifier = Modifier.padding(14.dp)) {
                            Text(
                                text = email.subject,
                                style = MaterialTheme.typography.titleMedium,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Spacer(Modifier.height(4.dp))
                            Text(
                                text = email.from,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.primary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Spacer(Modifier.height(6.dp))
                            Text(
                                text = email.snippet,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 3,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Spacer(Modifier.height(10.dp))
                            Row(
                                modifier = Modifier.horizontalScroll(rememberScrollState()),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Button(
                                    onClick = { onEmailAiReply(email) },
                                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                                    modifier = Modifier.testTag("email_ai_reply_${email.id}"),
                                ) {
                                    Icon(Icons.AutoMirrored.Filled.Reply, null, Modifier.size(16.dp))
                                    Spacer(Modifier.width(6.dp))
                                    Text("AI javob")
                                }
                                FilledTonalButton(
                                    onClick = { onEmailAction(email, "summarize") },
                                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                                ) {
                                    Icon(Icons.Default.AutoAwesome, null, Modifier.size(16.dp))
                                    Spacer(Modifier.width(6.dp))
                                    Text("O'qish va Xulosa")
                                }
                                OutlinedButton(
                                    onClick = { onEmailAction(email, "translate_uz") },
                                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                                ) {
                                    Icon(Icons.Default.Translate, null, Modifier.size(16.dp))
                                    Spacer(Modifier.width(6.dp))
                                    Text("O'zbekchaga")
                                }
                                OutlinedButton(
                                    onClick = { onEmailAction(email, "translate_en") },
                                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                                ) {
                                    Text("English")
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun DriveSection(
    files: List<DriveFileItem>,
    isLoading: Boolean,
    isWriteBusy: Boolean,
    error: WorkspaceErrorState?,
    activeFilter: String,
    folderPath: List<DriveFolderBreadcrumb>,
    activeFileTransferId: String?,
    onSearch: (String, String) -> Unit,
    onOpenFolder: (DriveFileItem) -> Unit,
    onNavigateBreadcrumb: (Int) -> Unit,
    onNavigateUp: () -> Boolean,
    onAnalyzeClick: (DriveFileItem) -> Unit,
    onDownloadClick: (DriveFileItem) -> Unit,
    onShareClick: (DriveFileItem) -> Unit,
    onCreateFolderClick: () -> Unit,
    onUploadFileClick: () -> Unit,
    onVoiceUnavailable: (String) -> Unit,
) {
    var query by rememberSaveable { mutableStateOf("") }

    BackHandler(enabled = folderPath.isNotEmpty() && query.isBlank()) {
        onNavigateUp()
    }

    Column(modifier = Modifier.fillMaxSize()) {
        SearchRow(
            query = query,
            onQueryChange = { query = it },
            placeholder = "Drive fayl va papkalarini qidirish...",
            onSubmit = { onSearch(query, activeFilter) },
            onRefresh = { onSearch(query, activeFilter) },
            onVoiceQuery = { spoken ->
                query = spoken
                onSearch(spoken, activeFilter)
            },
            onVoiceUnavailable = onVoiceUnavailable,
            testTag = "drive_search_input",
        )
        Spacer(Modifier.height(8.dp))
        Row(
            modifier = Modifier.horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            listOf(
                "all" to "Hammasi",
                "folder" to "Papkalar",
                "image" to "Rasmlar",
                "pdf" to "PDF",
                "doc" to "Hujjatlar",
            ).forEach { (key, label) ->
                FilterChip(
                    selected = activeFilter == key,
                    onClick = { onSearch(query, key) },
                    label = { Text(label) },
                    modifier = Modifier.testTag("drive_filter_$key"),
                )
            }
        }
        Spacer(Modifier.height(6.dp))
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            FilledTonalButton(
                onClick = onCreateFolderClick,
                enabled = !isWriteBusy,
                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
                modifier = Modifier.testTag("create_drive_folder_button"),
            ) {
                Icon(Icons.Default.CreateNewFolder, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text("Yangi papka")
            }
            Button(
                onClick = onUploadFileClick,
                enabled = !isWriteBusy,
                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
                modifier = Modifier.testTag("upload_drive_file_button"),
            ) {
                Icon(Icons.Default.UploadFile, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text("Fayl yuklash")
            }
        }
        if (isWriteBusy) {
            Spacer(Modifier.height(6.dp))
            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
        }
        if (folderPath.isNotEmpty() && query.isBlank()) {
            Spacer(Modifier.height(8.dp))
            Surface(
                shape = RoundedCornerShape(14.dp),
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 8.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    IconButton(
                        onClick = { onNavigateUp() },
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .testTag("drive_folder_back_button"),
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = "Orqaga",
                            tint = MaterialTheme.colorScheme.primary,
                        )
                    }
                    Row(
                        modifier = Modifier
                            .weight(1f)
                            .horizontalScroll(rememberScrollState()),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        TextButton(
                            onClick = { onNavigateBreadcrumb(-1) },
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                        ) {
                            Text("Drive", style = MaterialTheme.typography.labelLarge)
                        }
                        folderPath.forEachIndexed { idx, crumb ->
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp),
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            TextButton(
                                onClick = { onNavigateBreadcrumb(idx) },
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                            ) {
                                Text(
                                    text = crumb.name,
                                    style = MaterialTheme.typography.labelLarge,
                                    fontWeight = if (idx == folderPath.lastIndex) FontWeight.Bold else FontWeight.Normal,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                }
            }
        }
        Spacer(Modifier.height(10.dp))

        if (isLoading) {
            Box(Modifier.fillMaxSize()) {
                CircularProgressIndicator(Modifier.align(Alignment.Center))
            }
        } else if (error != null) {
            ErrorStateCard(error) { onSearch(query, activeFilter) }
        } else if (files.isEmpty()) {
            EmptyStateCard(
                title = if (folderPath.isNotEmpty() && query.isBlank()) "Papka bo'sh" else "Fayl va papkalar topilmadi",
                subtitle = if (folderPath.isNotEmpty() && query.isBlank()) {
                    "Bu papkada hozircha fayl yo'q."
                } else {
                    "Drive-da mos element yo'q yoki filtrni o'zgartiring."
                },
            )
        } else {
            LazyColumn(
                verticalArrangement = Arrangement.spacedBy(10.dp),
                contentPadding = PaddingValues(bottom = 16.dp),
            ) {
                items(files, key = { it.id }) { file ->
                    val isTransferring = activeFileTransferId == file.id
                    val icon = when {
                        file.isFolder -> Icons.Default.Folder
                        file.isImage -> Icons.Default.Image
                        file.isPdf -> Icons.Default.PictureAsPdf
                        else -> Icons.Default.Description
                    }
                    val cardModifier = if (file.isFolder) {
                        Modifier
                            .fillMaxWidth()
                            .clickable {
                                query = ""
                                onOpenFolder(file)
                            }
                    } else {
                        Modifier.fillMaxWidth()
                    }
                    Card(
                        modifier = cardModifier,
                        colors = CardDefaults.cardColors(
                            containerColor = MaterialTheme.colorScheme.surfaceContainer
                        ),
                        shape = RoundedCornerShape(18.dp),
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(14.dp),
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Surface(
                                    shape = RoundedCornerShape(12.dp),
                                    color = if (file.isFolder) {
                                        MaterialTheme.colorScheme.tertiaryContainer.copy(alpha = 0.8f)
                                    } else {
                                        MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.6f)
                                    },
                                    modifier = Modifier.size(46.dp),
                                ) {
                                    Box(contentAlignment = Alignment.Center) {
                                        Icon(
                                            imageVector = icon,
                                            contentDescription = null,
                                            tint = if (file.isFolder) {
                                                MaterialTheme.colorScheme.tertiary
                                            } else {
                                                MaterialTheme.colorScheme.primary
                                            },
                                        )
                                    }
                                }
                                Spacer(Modifier.width(12.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = file.name,
                                        style = MaterialTheme.typography.titleSmall,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    val subtitleText = if (file.isFolder) {
                                        "Papka • Ochish uchun bosing"
                                    } else {
                                        val sizeKb = if (file.sizeBytes > 0) "${file.sizeBytes / 1024} KB • " else ""
                                        "$sizeKb${file.mimeType.substringAfterLast('/')}"
                                    }
                                    Text(
                                        text = subtitleText,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                                if (isTransferring) {
                                    CircularProgressIndicator(
                                        modifier = Modifier.size(22.dp),
                                        strokeWidth = 2.dp,
                                    )
                                }
                            }
                            Spacer(Modifier.height(10.dp))
                            Row(
                                modifier = Modifier.horizontalScroll(rememberScrollState()),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                if (file.isFolder) {
                                    Button(
                                        onClick = {
                                            query = ""
                                            onOpenFolder(file)
                                        },
                                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                                        modifier = Modifier.testTag("open_drive_folder_${file.id}"),
                                    ) {
                                        Icon(Icons.Default.FolderOpen, null, Modifier.size(16.dp))
                                        Spacer(Modifier.width(4.dp))
                                        Text("Ochish")
                                    }
                                }
                                FilledTonalButton(
                                    onClick = { onAnalyzeClick(file) },
                                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                                ) {
                                    Icon(Icons.Default.AutoAwesome, null, Modifier.size(16.dp))
                                    Spacer(Modifier.width(4.dp))
                                    Text("Tahlil")
                                }
                                OutlinedButton(
                                    onClick = { if (!isTransferring) onDownloadClick(file) },
                                    enabled = !isTransferring,
                                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                                    modifier = Modifier.testTag("download_drive_button_${file.id}"),
                                ) {
                                    Icon(Icons.Default.Download, null, Modifier.size(16.dp))
                                    Spacer(Modifier.width(4.dp))
                                    Text("Yuklash")
                                }
                                OutlinedButton(
                                    onClick = { if (!isTransferring) onShareClick(file) },
                                    enabled = !isTransferring,
                                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                                    modifier = Modifier.testTag("share_drive_button_${file.id}"),
                                ) {
                                    Icon(Icons.Default.Share, null, Modifier.size(16.dp))
                                    Spacer(Modifier.width(4.dp))
                                    Text("Ulashish")
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ComputerSection(
    files: List<DriveFileItem>,
    isLoading: Boolean,
    isWriteBusy: Boolean,
    error: WorkspaceErrorState?,
    folderPath: List<DriveFolderBreadcrumb>,
    activeFileTransferId: String?,
    onSearch: (String) -> Unit,
    onOpenFolder: (DriveFileItem) -> Unit,
    onNavigateBreadcrumb: (Int) -> Unit,
    onNavigateUp: () -> Boolean,
    onAnalyzeClick: (DriveFileItem) -> Unit,
    onDownloadClick: (DriveFileItem) -> Unit,
    onShareClick: (DriveFileItem) -> Unit,
    onCreateFolderClick: () -> Unit,
    onUploadFileClick: () -> Unit,
    onVoiceUnavailable: (String) -> Unit,
) {
    var query by rememberSaveable { mutableStateOf("") }
    val context = LocalContext.current

    BackHandler(enabled = folderPath.isNotEmpty() && query.isBlank()) {
        onNavigateUp()
    }

    Column(modifier = Modifier.fillMaxSize()) {
        SearchRow(
            query = query,
            onQueryChange = { query = it },
            placeholder = "Kompyuter fayllaridan qidirish...",
            onSubmit = { onSearch(query) },
            onRefresh = { onSearch(query) },
            onVoiceQuery = { spoken ->
                query = spoken
                onSearch(spoken)
            },
            onVoiceUnavailable = onVoiceUnavailable,
            testTag = "computer_search_input",
        )
        if (folderPath.isNotEmpty() && query.isBlank()) {
            Spacer(Modifier.height(8.dp))
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                FilledTonalButton(
                    onClick = onCreateFolderClick,
                    enabled = !isWriteBusy,
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
                    modifier = Modifier.testTag("create_computer_folder_button"),
                ) {
                    Icon(Icons.Default.CreateNewFolder, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Yangi papka")
                }
                Button(
                    onClick = onUploadFileClick,
                    enabled = !isWriteBusy,
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
                    modifier = Modifier.testTag("upload_computer_file_button"),
                ) {
                    Icon(Icons.Default.UploadFile, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Fayl yuklash")
                }
            }
            if (isWriteBusy) {
                Spacer(Modifier.height(6.dp))
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            }
            Spacer(Modifier.height(8.dp))
            Surface(
                shape = RoundedCornerShape(14.dp),
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 8.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    IconButton(
                        onClick = { onNavigateUp() },
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .testTag("computer_folder_back_button"),
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = "Orqaga",
                            tint = MaterialTheme.colorScheme.primary,
                        )
                    }
                    Row(
                        modifier = Modifier
                            .weight(1f)
                            .horizontalScroll(rememberScrollState()),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        TextButton(
                            onClick = { onNavigateBreadcrumb(-1) },
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                        ) {
                            Text("Kompyuter", style = MaterialTheme.typography.labelLarge)
                        }
                        folderPath.forEachIndexed { idx, crumb ->
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp),
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            TextButton(
                                onClick = { onNavigateBreadcrumb(idx) },
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                            ) {
                                Text(
                                    text = crumb.name,
                                    style = MaterialTheme.typography.labelLarge,
                                    fontWeight = if (idx == folderPath.lastIndex) FontWeight.Bold else FontWeight.Normal,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                }
            }
        }
        Spacer(Modifier.height(10.dp))

        if (isLoading) {
            Box(Modifier.fillMaxSize()) {
                CircularProgressIndicator(Modifier.align(Alignment.Center))
            }
        } else if (error != null) {
            ErrorStateCard(error) { onSearch(query) }
        } else if (files.isEmpty()) {
            if (folderPath.isEmpty() && query.isBlank()) {
                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
                    shape = RoundedCornerShape(18.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(modifier = Modifier.padding(18.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                imageVector = Icons.Default.Computer,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(28.dp),
                            )
                            Spacer(Modifier.width(10.dp))
                            Text(
                                text = "Ulangan kompyuter topilmadi",
                                style = MaterialTheme.typography.titleMedium,
                            )
                        }
                        Spacer(Modifier.height(8.dp))
                        Text(
                            text = "1. Kompyuteringizga \"Google Drive for desktop\" o'rnatib, kerakli papkalarni sinxronlang.\n2. Agar kompyuteringiz Drive'ning \"Kompyuterlar (Computers)\" bo'limida ko'rinsa-yu bu yerda chiqmasa, drive.google.com saytida kompyuter papkasi ustiga o'ng tugma bosib \"Drive'ga yorliq qo'shish\" (Add shortcut to Drive) qiling — shundan keyin barcha papka va fayllaringiz shu menyuda chiqadi.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Spacer(Modifier.height(12.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(
                                onClick = {
                                    runCatching {
                                        context.startActivity(
                                            Intent(Intent.ACTION_VIEW, Uri.parse("https://drive.google.com/drive/computers"))
                                        )
                                    }
                                },
                                modifier = Modifier.testTag("open_drive_computers_web_button"),
                            ) {
                                Icon(Icons.Default.OpenInNew, null, Modifier.size(16.dp))
                                Spacer(Modifier.width(6.dp))
                                Text("Drive Kompyuterlar")
                            }
                            OutlinedButton(
                                onClick = { onSearch("") },
                                modifier = Modifier.testTag("refresh_computer_files_button"),
                            ) {
                                Icon(Icons.Default.Refresh, null, Modifier.size(16.dp))
                                Spacer(Modifier.width(6.dp))
                                Text("Tekshirish")
                            }
                        }
                    }
                }
            } else {
                EmptyStateCard(
                    title = if (folderPath.isNotEmpty() && query.isBlank()) "Kompyuter papkasi bo'sh" else "Kompyuterdan fayl topilmadi",
                    subtitle = "Boshqa kalit so'z kiriting yoki yangilab ko'ring.",
                )
            }
        } else {
            LazyColumn(
                verticalArrangement = Arrangement.spacedBy(10.dp),
                contentPadding = PaddingValues(bottom = 16.dp),
            ) {
                items(files, key = { it.id }) { file ->
                    val isTransferring = activeFileTransferId == file.id
                    val isComputerRoot = folderPath.isEmpty() && query.isBlank() && file.isFolder
                    val icon = when {
                        isComputerRoot -> Icons.Default.Computer
                        file.isFolder -> Icons.Default.Folder
                        file.isImage -> Icons.Default.Image
                        file.isPdf -> Icons.Default.PictureAsPdf
                        else -> Icons.Default.Description
                    }
                    val cardModifier = if (file.isFolder) {
                        Modifier
                            .fillMaxWidth()
                            .clickable {
                                query = ""
                                onOpenFolder(file)
                            }
                    } else {
                        Modifier.fillMaxWidth()
                    }
                    Card(
                        modifier = cardModifier,
                        colors = CardDefaults.cardColors(
                            containerColor = MaterialTheme.colorScheme.surfaceContainer
                        ),
                        shape = RoundedCornerShape(18.dp),
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(14.dp),
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Surface(
                                    shape = RoundedCornerShape(12.dp),
                                    color = if (file.isFolder) {
                                        MaterialTheme.colorScheme.tertiaryContainer.copy(alpha = 0.8f)
                                    } else {
                                        MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.6f)
                                    },
                                    modifier = Modifier.size(46.dp),
                                ) {
                                    Box(contentAlignment = Alignment.Center) {
                                        Icon(
                                            imageVector = icon,
                                            contentDescription = null,
                                            tint = if (file.isFolder) {
                                                MaterialTheme.colorScheme.tertiary
                                            } else {
                                                MaterialTheme.colorScheme.primary
                                            },
                                        )
                                    }
                                }
                                Spacer(Modifier.width(12.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = file.name,
                                        style = MaterialTheme.typography.titleSmall,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    val subtitleText = when {
                                        isComputerRoot -> "Ulangan kompyuter / sinxron papka • Ochish"
                                        file.isFolder -> "Kompyuter papkasi • Ochish uchun bosing"
                                        else -> {
                                            val sizeKb = if (file.sizeBytes > 0) "${file.sizeBytes / 1024} KB • " else ""
                                            "$sizeKb${file.mimeType.substringAfterLast('/')}"
                                        }
                                    }
                                    Text(
                                        text = subtitleText,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                                if (isTransferring) {
                                    CircularProgressIndicator(
                                        modifier = Modifier.size(22.dp),
                                        strokeWidth = 2.dp,
                                    )
                                }
                            }
                            Spacer(Modifier.height(10.dp))
                            Row(
                                modifier = Modifier.horizontalScroll(rememberScrollState()),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                if (file.isFolder) {
                                    Button(
                                        onClick = {
                                            query = ""
                                            onOpenFolder(file)
                                        },
                                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                                        modifier = Modifier.testTag("open_computer_folder_${file.id}"),
                                    ) {
                                        Icon(Icons.Default.FolderOpen, null, Modifier.size(16.dp))
                                        Spacer(Modifier.width(4.dp))
                                        Text("Ochish")
                                    }
                                }
                                FilledTonalButton(
                                    onClick = { onAnalyzeClick(file) },
                                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                                ) {
                                    Icon(Icons.Default.AutoAwesome, null, Modifier.size(16.dp))
                                    Spacer(Modifier.width(4.dp))
                                    Text("Tahlil")
                                }
                                OutlinedButton(
                                    onClick = { if (!isTransferring) onDownloadClick(file) },
                                    enabled = !isTransferring,
                                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                                ) {
                                    Icon(Icons.Default.Download, null, Modifier.size(16.dp))
                                    Spacer(Modifier.width(4.dp))
                                    Text("Yuklash")
                                }
                                OutlinedButton(
                                    onClick = { if (!isTransferring) onShareClick(file) },
                                    enabled = !isTransferring,
                                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                                ) {
                                    Icon(Icons.Default.Share, null, Modifier.size(16.dp))
                                    Spacer(Modifier.width(4.dp))
                                    Text("Ulashish")
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun CalendarSection(
    events: List<CalendarEventItem>,
    isLoading: Boolean,
    isWriteBusy: Boolean,
    error: WorkspaceErrorState?,
    spanMode: String,
    onSelectSpan: (String) -> Unit,
    onSummarize: () -> Unit,
    onAddEventClick: () -> Unit,
) {
    Column(modifier = Modifier.fillMaxSize()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            listOf("today" to "Bugun", "tomorrow" to "Ertaga", "week" to "Hafta").forEach { (key, label) ->
                FilterChip(
                    selected = spanMode == key,
                    onClick = { onSelectSpan(key) },
                    label = { Text(label) },
                )
            }
        }
        Spacer(Modifier.height(6.dp))
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Button(
                onClick = onAddEventClick,
                enabled = !isWriteBusy,
                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
                modifier = Modifier.testTag("add_calendar_event_button"),
            ) {
                Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text("Yangi reja")
            }
            FilledTonalButton(
                onClick = onSummarize,
                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
            ) {
                Icon(Icons.Default.AutoAwesome, null, Modifier.size(16.dp))
                Spacer(Modifier.width(6.dp))
                Text("AI Reja")
            }
        }
        if (isWriteBusy) {
            Spacer(Modifier.height(6.dp))
            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
        }
        Spacer(Modifier.height(10.dp))

        if (isLoading) {
            Box(Modifier.fillMaxSize()) {
                CircularProgressIndicator(Modifier.align(Alignment.Center))
            }
        } else if (error != null) {
            ErrorStateCard(error) { onSelectSpan(spanMode) }
        } else if (events.isEmpty()) {
            EmptyStateCard("Tadbirlar yo'q", "Tanlangan muddat uchun Google Kalendarda reja topilmadi.")
        } else {
            LazyColumn(
                verticalArrangement = Arrangement.spacedBy(10.dp),
                contentPadding = PaddingValues(bottom = 16.dp),
            ) {
                items(events, key = { it.id }) { event ->
                    Card(
                        colors = CardDefaults.cardColors(
                            containerColor = MaterialTheme.colorScheme.surfaceContainer
                        ),
                        shape = RoundedCornerShape(18.dp),
                    ) {
                        Column(modifier = Modifier.padding(14.dp)) {
                            Text(
                                text = event.summary,
                                style = MaterialTheme.typography.titleMedium,
                            )
                            Spacer(Modifier.height(4.dp))
                            Text(
                                text = if (event.endDisplay.isNotBlank()) {
                                    "${event.startDisplay} — ${event.endDisplay}"
                                } else {
                                    event.startDisplay
                                },
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.primary,
                            )
                            if (!event.location.isNullOrBlank()) {
                                Spacer(Modifier.height(6.dp))
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Icon(
                                        imageVector = Icons.Default.LocationOn,
                                        contentDescription = null,
                                        modifier = Modifier.size(14.dp),
                                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                    Spacer(Modifier.width(4.dp))
                                    Text(
                                        text = event.location,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                            if (!event.description.isNullOrBlank()) {
                                Spacer(Modifier.height(6.dp))
                                Text(
                                    text = event.description,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 3,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ContactsSection(
    contacts: List<ContactItem>,
    isLoading: Boolean,
    isWriteBusy: Boolean,
    error: WorkspaceErrorState?,
    onSearch: (String) -> Unit,
    onAskAgent: (ContactItem) -> Unit,
    onAddContactClick: () -> Unit,
    onVoiceUnavailable: (String) -> Unit,
) {
    var query by rememberSaveable { mutableStateOf("") }
    Column(modifier = Modifier.fillMaxSize()) {
        SearchRow(
            query = query,
            onQueryChange = { query = it },
            placeholder = "Kontakt ismi yoki emailini qidiring...",
            onSubmit = { onSearch(query) },
            onRefresh = { onSearch(query) },
            onVoiceQuery = { spoken ->
                query = spoken
                onSearch(spoken)
            },
            onVoiceUnavailable = onVoiceUnavailable,
            testTag = "contacts_search_input",
        )
        Spacer(Modifier.height(8.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "Kontaktlar (${contacts.size})",
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Button(
                onClick = onAddContactClick,
                enabled = !isWriteBusy,
                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
                modifier = Modifier.testTag("add_contact_button"),
            ) {
                Icon(Icons.Default.PersonAdd, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text("Yangi kontakt")
            }
        }
        if (isWriteBusy) {
            Spacer(Modifier.height(6.dp))
            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
        }
        Spacer(Modifier.height(10.dp))

        if (isLoading) {
            Box(Modifier.fillMaxSize()) {
                CircularProgressIndicator(Modifier.align(Alignment.Center))
            }
        } else if (error != null) {
            ErrorStateCard(error) { onSearch(query) }
        } else if (contacts.isEmpty()) {
            EmptyStateCard("Kontaktlar topilmadi", "Ism, telefon yoki email bo'yicha qidirib ko'ring.")
        } else {
            LazyColumn(
                verticalArrangement = Arrangement.spacedBy(10.dp),
                contentPadding = PaddingValues(bottom = 16.dp),
            ) {
                items(contacts, key = { it.resourceName.ifBlank { it.displayName } }) { contact ->
                    Card(
                        colors = CardDefaults.cardColors(
                            containerColor = MaterialTheme.colorScheme.surfaceContainer
                        ),
                        shape = RoundedCornerShape(18.dp),
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(14.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            if (!contact.photoUrl.isNullOrBlank()) {
                                AsyncImage(
                                    model = contact.photoUrl,
                                    contentDescription = contact.displayName,
                                    contentScale = ContentScale.Crop,
                                    modifier = Modifier
                                        .size(46.dp)
                                        .clip(CircleShape),
                                )
                            } else {
                                Surface(
                                    shape = CircleShape,
                                    color = MaterialTheme.colorScheme.secondaryContainer,
                                    modifier = Modifier.size(46.dp),
                                ) {
                                    Box(contentAlignment = Alignment.Center) {
                                        Text(
                                            text = contact.displayName.take(1).uppercase(),
                                            style = MaterialTheme.typography.titleMedium,
                                            fontWeight = FontWeight.Bold,
                                            color = MaterialTheme.colorScheme.secondary,
                                        )
                                    }
                                }
                            }
                            Spacer(Modifier.width(12.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = contact.displayName,
                                    style = MaterialTheme.typography.titleSmall,
                                )
                                if (!contact.phone.isNullOrBlank()) {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Icon(Icons.Default.Phone, null, Modifier.size(13.dp), tint = MaterialTheme.colorScheme.primary)
                                        Spacer(Modifier.width(4.dp))
                                        Text(contact.phone, style = MaterialTheme.typography.bodySmall)
                                    }
                                }
                                if (!contact.email.isNullOrBlank()) {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Icon(Icons.Default.Email, null, Modifier.size(13.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                                        Spacer(Modifier.width(4.dp))
                                        Text(
                                            text = contact.email,
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                }
                                if (!contact.organization.isNullOrBlank()) {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Icon(Icons.Default.Business, null, Modifier.size(13.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                                        Spacer(Modifier.width(4.dp))
                                        Text(contact.organization, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    }
                                }
                            }
                            IconButton(onClick = { onAskAgent(contact) }) {
                                Icon(
                                    imageVector = Icons.Default.AutoAwesome,
                                    contentDescription = "AI bilan ishlash",
                                    tint = MaterialTheme.colorScheme.primary,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ErrorStateCard(error: WorkspaceErrorState, onRetry: () -> Unit) {
    val context = LocalContext.current
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.error.copy(alpha = 0.14f)),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Text(
                text = error.message,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.error,
            )
            Spacer(Modifier.height(12.dp))
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (!error.activationUrl.isNullOrBlank()) {
                    Button(
                        onClick = {
                            runCatching {
                                context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(error.activationUrl)))
                            }
                        },
                        modifier = Modifier.testTag("enable_workspace_api_button"),
                    ) {
                        Icon(Icons.Default.OpenInNew, null, Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Google Cloud-da yoqish")
                    }
                }
                OutlinedButton(
                    onClick = onRetry,
                    modifier = Modifier.testTag("retry_workspace_section_button"),
                ) {
                    Text("Qayta urinish")
                }
            }
        }
    }
}

@Composable
private fun EmptyStateCard(title: String, subtitle: String) {
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(text = title, style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.height(6.dp))
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}
