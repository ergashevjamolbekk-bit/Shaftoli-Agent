package com.example

import android.app.Activity
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Cloud
import androidx.compose.material.icons.filled.SmartToy
import androidx.compose.material.icons.filled.Workspaces
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.Cloud
import androidx.compose.material.icons.outlined.SmartToy
import androidx.compose.material.icons.outlined.Workspaces
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.credentials.CredentialManager
import androidx.lifecycle.ViewModelProvider.AndroidViewModelFactory.Companion.APPLICATION_KEY
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.example.core.DriveFileActions
import com.example.core.TelegramBotController
import com.example.core.configureAppCheck
import com.example.data.ai.WorkspaceAiAgent
import com.example.data.repository.FirestoreRepository
import com.example.data.repository.GoogleWorkspaceApiClient
import com.example.data.repository.GoogleWorkspaceAuthManager
import com.example.data.repository.WeatherRepository
import com.example.data.repository.WorkspaceAuthResult
import com.example.ui.screens.AgentChatScreen
import com.example.ui.screens.AnalysisBottomSheet
import com.example.ui.screens.AuthScreen
import com.example.ui.screens.SplashVideoScreen
import com.example.ui.screens.TelegramBotScreen
import com.example.ui.screens.WeatherAndProfileScreen
import com.example.ui.screens.WorkspaceHubScreen
import com.example.ui.screens.signOutFromGoogle
import com.example.ui.theme.WorkspaceAiTheme
import com.example.viewmodel.MainWorkspaceViewModel
import com.google.firebase.Firebase
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.FirebaseUser
import com.google.firebase.auth.auth
import com.google.firebase.firestore.FirebaseFirestore
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // Step 1: Configure App Check with launch intent before any UI or Firebase operations
        configureAppCheck(this, intent)
        TelegramBotController.autoStartIfEnabled(applicationContext)

        enableEdgeToEdge()
        setContent {
            WorkspaceAiTheme {
                Surface(modifier = Modifier.fillMaxSize()) {
                    WorkspaceRootApp()
                }
            }
        }
    }
}

private fun FirebaseAuth.authStateFlow(): Flow<FirebaseUser?> = callbackFlow {
    val listener = FirebaseAuth.AuthStateListener { auth ->
        trySend(auth.currentUser)
    }
    addAuthStateListener(listener)
    awaitClose { removeAuthStateListener(listener) }
}

@Composable
private fun WorkspaceRootApp() {
    var splashCompleted by rememberSaveable { mutableStateOf(false) }

    if (!splashCompleted) {
        SplashVideoScreen(onFinished = { splashCompleted = true })
        return
    }

    val auth = Firebase.auth
    val currentUser by auth.authStateFlow()
        .collectAsStateWithLifecycle(initialValue = auth.currentUser)

    val user = currentUser
    if (user == null) {
        AuthScreen(onAuthSuccess = {})
    } else {
        key(user.uid) {
            AuthenticatedWorkspaceShell(firebaseUser = user)
        }
    }
}

@Composable
private fun AuthenticatedWorkspaceShell(firebaseUser: FirebaseUser) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val credentialManager = remember { CredentialManager.create(context) }
    val snackbarHostState = remember { SnackbarHostState() }

    val viewModel: MainWorkspaceViewModel = viewModel(
        key = firebaseUser.uid,
        factory = viewModelFactory {
            initializer {
                val app = checkNotNull(this[APPLICATION_KEY])
                val databaseId = app.getString(R.string.firestore_database_id)
                val db = FirebaseFirestore.getInstance(databaseId)
                MainWorkspaceViewModel(
                    firestoreRepository = FirestoreRepository(db),
                    workspaceApi = GoogleWorkspaceApiClient(),
                    weatherRepository = WeatherRepository(),
                    aiAgent = WorkspaceAiAgent(),
                    currentUserId = firebaseUser.uid,
                    initialDisplayName = firebaseUser.displayName ?: "Workspace User",
                    initialEmail = firebaseUser.email ?: "user@google.com",
                    initialPhotoUrl = firebaseUser.photoUrl?.toString(),
                )
            }
        }
    )

    val profileState by viewModel.userProfileState.collectAsStateWithLifecycle()
    val messagesState by viewModel.messagesState.collectAsStateWithLifecycle()
    val notesState by viewModel.notesState.collectAsStateWithLifecycle()

    val workspaceToken by viewModel.workspaceToken.collectAsStateWithLifecycle()
    val isAuthorizingWorkspace by viewModel.isAuthorizingWorkspace.collectAsStateWithLifecycle()
    val isAgentBusy by viewModel.isAgentBusy.collectAsStateWithLifecycle()
    val agentStatusText by viewModel.agentStatusText.collectAsStateWithLifecycle()
    val streamingReply by viewModel.streamingReply.collectAsStateWithLifecycle()
    val agentError by viewModel.agentError.collectAsStateWithLifecycle()

    val gmailMessages by viewModel.gmailMessages.collectAsStateWithLifecycle()
    val isGmailLoading by viewModel.isGmailLoading.collectAsStateWithLifecycle()
    val gmailError by viewModel.gmailError.collectAsStateWithLifecycle()

    val driveFiles by viewModel.driveFiles.collectAsStateWithLifecycle()
    val isDriveLoading by viewModel.isDriveLoading.collectAsStateWithLifecycle()
    val driveError by viewModel.driveError.collectAsStateWithLifecycle()
    val driveFilter by viewModel.driveFilter.collectAsStateWithLifecycle()
    val driveFolderPath by viewModel.driveFolderPath.collectAsStateWithLifecycle()

    val computerFiles by viewModel.computerFiles.collectAsStateWithLifecycle()
    val isComputerLoading by viewModel.isComputerLoading.collectAsStateWithLifecycle()
    val computerError by viewModel.computerError.collectAsStateWithLifecycle()
    val computerFolderPath by viewModel.computerFolderPath.collectAsStateWithLifecycle()

    val calendarEvents by viewModel.calendarEvents.collectAsStateWithLifecycle()
    val isCalendarLoading by viewModel.isCalendarLoading.collectAsStateWithLifecycle()
    val calendarError by viewModel.calendarError.collectAsStateWithLifecycle()
    val calendarSpanMode by viewModel.calendarSpanMode.collectAsStateWithLifecycle()

    val contacts by viewModel.contacts.collectAsStateWithLifecycle()
    val isContactsLoading by viewModel.isContactsLoading.collectAsStateWithLifecycle()
    val contactsError by viewModel.contactsError.collectAsStateWithLifecycle()

    val weatherInfo by viewModel.weatherInfo.collectAsStateWithLifecycle()
    val isWeatherLoading by viewModel.isWeatherLoading.collectAsStateWithLifecycle()
    val weatherError by viewModel.weatherError.collectAsStateWithLifecycle()

    val analysisSheet by viewModel.analysisSheet.collectAsStateWithLifecycle()
    val snackbarMessage by viewModel.snackbarMessage.collectAsStateWithLifecycle()
    val activeFileTransferId by viewModel.activeFileTransferId.collectAsStateWithLifecycle()
    val messageDriveFiles by viewModel.messageDriveFiles.collectAsStateWithLifecycle()
    val streamingDriveFiles by viewModel.streamingDriveFiles.collectAsStateWithLifecycle()
    val emailReplyDraft by viewModel.emailReplyDraft.collectAsStateWithLifecycle()
    val isWorkspaceWriteBusy by viewModel.isWorkspaceWriteBusy.collectAsStateWithLifecycle()

    var selectedTab by rememberSaveable { mutableIntStateOf(0) }

    val authConsentLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartIntentSenderForResult()
    ) { activityResult ->
        if (activityResult.resultCode == Activity.RESULT_OK) {
            val tokenRes = GoogleWorkspaceAuthManager.extractTokenFromIntent(context, activityResult.data)
            tokenRes.onSuccess { token ->
                viewModel.onWorkspaceTokenAcquired(token)
            }.onFailure { err ->
                viewModel.onWorkspaceAuthRequired(err.localizedMessage)
            }
        } else {
            viewModel.onWorkspaceAuthRequired("Google Workspace ruxsati bekor qilindi.")
        }
    }

    fun requestWorkspaceAuthorization() {
        scope.launch {
            viewModel.setAuthorizingWorkspace(true)
            when (val res = GoogleWorkspaceAuthManager.requestAuthorization(context)) {
                is WorkspaceAuthResult.Authorized -> viewModel.onWorkspaceTokenAcquired(res.accessToken)
                is WorkspaceAuthResult.NeedsConsent -> {
                    viewModel.setAuthorizingWorkspace(false)
                    authConsentLauncher.launch(IntentSenderRequest.Builder(res.intentSender).build())
                }
                is WorkspaceAuthResult.Error -> viewModel.onWorkspaceAuthRequired(res.message)
            }
        }
    }

    // Attempt silent Workspace OAuth check once signed in
    LaunchedEffect(firebaseUser.uid) {
        when (val res = GoogleWorkspaceAuthManager.requestAuthorization(context)) {
            is WorkspaceAuthResult.Authorized -> viewModel.onWorkspaceTokenAcquired(res.accessToken)
            is WorkspaceAuthResult.NeedsConsent -> viewModel.onWorkspaceAuthRequired()
            is WorkspaceAuthResult.Error -> viewModel.onWorkspaceAuthRequired()
        }
    }

    LaunchedEffect(snackbarMessage) {
        val msg = snackbarMessage
        if (!msg.isNullOrBlank()) {
            snackbarHostState.showSnackbar(msg)
            viewModel.clearSnackbar()
        }
    }

    LaunchedEffect(viewModel) {
        viewModel.shareFileEvents.collect { req ->
            runCatching {
                DriveFileActions.launchActualFileShare(
                    context = context,
                    fileUri = req.uri,
                    mimeType = req.mimeType,
                    fileName = req.fileName,
                )
            }.onFailure { err ->
                viewModel.showMessage(err.localizedMessage ?: "Ulashish oynasini ochib bo'lmadi.")
            }
        }
    }

    AnalysisBottomSheet(
        state = analysisSheet,
        activeFileTransferId = activeFileTransferId,
        onDismiss = { viewModel.closeAnalysisSheet() },
        onSaveNote = {
            viewModel.saveNote(
                title = analysisSheet.title,
                summary = analysisSheet.content,
                sourceType = analysisSheet.sourceType,
                sourceRef = analysisSheet.sourceRef,
            )
        },
        onDownloadDriveFile = { file -> viewModel.downloadDriveFile(context, file) },
        onShareDriveFile = { file -> viewModel.shareDriveFile(context, file) },
    )

    val navItems = listOf(
        Triple("AI Agent", Icons.Filled.AutoAwesome, Icons.Outlined.AutoAwesome),
        Triple("Workspace", Icons.Filled.Workspaces, Icons.Outlined.Workspaces),
        Triple("Ob-havo", Icons.Filled.Cloud, Icons.Outlined.Cloud),
        Triple("TG Bot", Icons.Filled.SmartToy, Icons.Outlined.SmartToy),
    )

    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val useRail = maxWidth >= 600.dp

        Scaffold(
            contentWindowInsets = WindowInsets.safeDrawing,
            snackbarHost = { SnackbarHost(snackbarHostState) },
            bottomBar = {
                if (!useRail) {
                    NavigationBar(modifier = Modifier.navigationBarsPadding()) {
                        navItems.forEachIndexed { idx, (label, filled, outlined) ->
                            NavigationBarItem(
                                selected = selectedTab == idx,
                                onClick = { selectedTab = idx },
                                icon = {
                                    Icon(
                                        imageVector = if (selectedTab == idx) filled else outlined,
                                        contentDescription = label,
                                    )
                                },
                                label = { Text(label) },
                                modifier = Modifier.testTag("nav_tab_$idx"),
                            )
                        }
                    }
                }
            },
        ) { innerPadding ->
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
                    .imePadding()
            ) {
                if (useRail) {
                    NavigationRail {
                        navItems.forEachIndexed { idx, (label, filled, outlined) ->
                            NavigationRailItem(
                                selected = selectedTab == idx,
                                onClick = { selectedTab = idx },
                                icon = {
                                    Icon(
                                        imageVector = if (selectedTab == idx) filled else outlined,
                                        contentDescription = label,
                                    )
                                },
                                label = { Text(label) },
                                modifier = Modifier.testTag("nav_rail_$idx"),
                            )
                        }
                    }
                }

                Box(
                    modifier = Modifier.weight(1f).fillMaxSize(),
                    contentAlignment = Alignment.TopCenter,
                ) {
                    when (selectedTab) {
                        0 -> AgentChatScreen(
                            messagesState = messagesState,
                            workspaceToken = workspaceToken,
                            isAuthorizingWorkspace = isAuthorizingWorkspace,
                            isAgentBusy = isAgentBusy,
                            agentStatusText = agentStatusText,
                            streamingReply = streamingReply,
                            agentError = agentError,
                            driveFiles = driveFiles,
                            messageDriveFiles = messageDriveFiles,
                            streamingDriveFiles = streamingDriveFiles,
                            activeFileTransferId = activeFileTransferId,
                            onRequestWorkspaceConsent = { requestWorkspaceAuthorization() },
                            onSendPrompt = { viewModel.sendAgentMessage(it) },
                            onOpenDriveFolder = { folder ->
                                viewModel.openDriveFolder(folder, fromRoot = true)
                                selectedTab = 1
                            },
                            onAnalyzeDriveFile = { file, prompt -> viewModel.analyzeDriveFile(file, prompt) },
                            onDownloadDriveFile = { file -> viewModel.downloadDriveFile(context, file) },
                            onShareDriveFile = { file -> viewModel.shareDriveFile(context, file) },
                            onVoiceUnavailable = { msg -> viewModel.showMessage(msg) },
                            onSaveNote = { title, summary, type, ref -> viewModel.saveNote(title, summary, type, ref) },
                            onClearChat = { viewModel.clearChatHistory() },
                            onDismissError = { viewModel.dismissAgentError() },
                        )

                        1 -> WorkspaceHubScreen(
                            workspaceToken = workspaceToken,
                            isAuthorizingWorkspace = isAuthorizingWorkspace,
                            gmailMessages = gmailMessages,
                            isGmailLoading = isGmailLoading,
                            gmailError = gmailError,
                            driveFiles = driveFiles,
                            isDriveLoading = isDriveLoading,
                            driveError = driveError,
                            driveFilter = driveFilter,
                            driveFolderPath = driveFolderPath,
                            computerFiles = computerFiles,
                            isComputerLoading = isComputerLoading,
                            computerError = computerError,
                            computerFolderPath = computerFolderPath,
                            calendarEvents = calendarEvents,
                            isCalendarLoading = isCalendarLoading,
                            calendarError = calendarError,
                            calendarSpanMode = calendarSpanMode,
                            contacts = contacts,
                            isContactsLoading = isContactsLoading,
                            contactsError = contactsError,
                            activeFileTransferId = activeFileTransferId,
                            emailReplyDraft = emailReplyDraft,
                            isWorkspaceWriteBusy = isWorkspaceWriteBusy,
                            onRequestWorkspaceConsent = { requestWorkspaceAuthorization() },
                            onSearchGmail = { viewModel.loadGmail(it) },
                            onEmailAiAction = { email, mode -> viewModel.runEmailAiAction(email, mode) },
                            onEmailAiReply = { email -> viewModel.openEmailAiReply(email) },
                            onUpdateEmailReplyDraft = { to, subj, body, instr ->
                                viewModel.updateEmailReplyDraft(to, subj, body, instr)
                            },
                            onRegenerateEmailReply = { instr -> viewModel.regenerateEmailReply(instr) },
                            onSendEmailReply = { viewModel.sendEmailReply() },
                            onDismissEmailReply = { viewModel.dismissEmailReplyDialog() },
                            onSearchDrive = { q, filter -> viewModel.loadDrive(q, filter) },
                            onOpenDriveFolder = { folder -> viewModel.openDriveFolder(folder) },
                            onNavigateDriveBreadcrumb = { idx -> viewModel.navigateDriveBreadcrumb(idx) },
                            onNavigateDriveUp = { viewModel.navigateDriveUp() },
                            onSearchComputer = { q -> viewModel.loadComputerFiles(q) },
                            onOpenComputerFolder = { folder -> viewModel.openComputerFolder(folder) },
                            onNavigateComputerBreadcrumb = { idx -> viewModel.navigateComputerBreadcrumb(idx) },
                            onNavigateComputerUp = { viewModel.navigateComputerUp() },
                            onAnalyzeDriveFile = { file, prompt -> viewModel.analyzeDriveFile(file, prompt) },
                            onDownloadDriveFile = { file -> viewModel.downloadDriveFile(context, file) },
                            onShareDriveFile = { file -> viewModel.shareDriveFile(context, file) },
                            onCreateDriveFolder = { folderName, inComp -> viewModel.createDriveFolder(folderName, inComp) },
                            onUploadDriveFile = { uri, inComp -> viewModel.uploadDriveFile(context, uri, inComp) },
                            onVoiceUnavailable = { msg -> viewModel.showMessage(msg) },
                            onLoadCalendar = { viewModel.loadCalendar(it) },
                            onSummarizeCalendar = { viewModel.summarizeDailyCalendarPlan() },
                            onCreateCalendarEvent = { summary, date, start, end, location, desc ->
                                viewModel.createCalendarEvent(summary, date, start, end, location, desc)
                            },
                            onSearchContacts = { viewModel.loadContacts(it) },
                            onAskAgentAboutContact = { contact ->
                                selectedTab = 0
                                viewModel.sendAgentMessage(
                                    "${contact.displayName} bilan bog'liq ma'lumotlarni va oxirgi xatlarni ko'rsat"
                                )
                            },
                            onCreateContact = { first, last, phone, email, org ->
                                viewModel.createContact(first, last, phone, email, org)
                            },
                        )

                        2 -> WeatherAndProfileScreen(
                            firebaseUser = firebaseUser,
                            profileState = profileState,
                            notesState = notesState,
                            weatherInfo = weatherInfo,
                            isWeatherLoading = isWeatherLoading,
                            weatherError = weatherError,
                            workspaceConnected = workspaceToken != null,
                            onLoadWeatherCity = { viewModel.loadWeather(it) },
                            onLoadWeatherCoords = { lat, lon -> viewModel.loadWeatherByCoordinates(lat, lon) },
                            onAskWeatherAdvice = { w ->
                                selectedTab = 0
                                viewModel.sendAgentMessage(
                                    "${w.cityName} shahrida bugun ob-havo ${w.temperatureC.toInt()}°C (${w.conditionText}). Bugungi kunga kiyinish va reja bo'yicha maslahat ber."
                                )
                            },
                            onUpdatePreferences = { city, lang -> viewModel.updatePreferences(city, lang) },
                            onConnectWorkspace = { requestWorkspaceAuthorization() },
                            onDeleteNote = { viewModel.deleteNote(it) },
                            onSignOut = { signOutFromGoogle(credentialManager, scope) },
                        )

                        else -> TelegramBotScreen(
                            onShowMessage = { msg -> viewModel.showMessage(msg) },
                        )
                    }
                }
            }
        }
    }
}
