package com.example.viewmodel

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.core.DriveFileActions
import com.example.data.ai.AgentToolPlan
import com.example.data.ai.WorkspaceAiAgent
import com.example.data.repository.FirestoreRepository
import com.example.data.repository.GoogleWorkspaceApiClient
import com.example.data.repository.WeatherRepository
import com.example.data.repository.WorkspaceApiDisabledException
import com.example.data.repository.WorkspaceUnauthorizedException
import com.example.model.CalendarEventItem
import com.example.model.ChatMessage
import com.example.model.ContactItem
import com.example.model.DriveFileItem
import com.example.model.DriveFileJsonCodec
import com.example.model.GmailMessageItem
import com.example.model.UserProfile
import com.example.model.WeatherInfo
import com.example.model.WorkspaceNote
import com.google.firebase.firestore.FirebaseFirestoreException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream

sealed interface FirestoreState<out T> {
    data object Loading : FirestoreState<Nothing>
    data class Success<T>(val data: T) : FirestoreState<T>
    data class Error(val message: String) : FirestoreState<Nothing>
}

data class WorkspaceErrorState(
    val message: String,
    val activationUrl: String? = null,
)

data class AnalysisSheetState(
    val isOpen: Boolean = false,
    val title: String = "",
    val subtitle: String = "",
    val sourceType: String = "drive",
    val sourceRef: String? = null,
    val driveFile: DriveFileItem? = null,
    val isLoading: Boolean = false,
    val content: String = "",
    val error: String? = null,
    val errorActivationUrl: String? = null,
)

data class ShareFileRequest(
    val uri: Uri,
    val mimeType: String,
    val fileName: String,
)

data class DriveFolderBreadcrumb(
    val id: String,
    val name: String,
)

data class EmailReplyDraftState(
    val isOpen: Boolean = false,
    val sourceEmail: GmailMessageItem? = null,
    val toEmail: String = "",
    val subject: String = "",
    val analysisSummary: String = "",
    val replyBody: String = "",
    val instruction: String = "",
    val isGenerating: Boolean = false,
    val isSending: Boolean = false,
    val error: String? = null,
    val errorActivationUrl: String? = null,
    val needsReconsent: Boolean = false,
)

class MainWorkspaceViewModel(
    private val firestoreRepository: FirestoreRepository,
    private val workspaceApi: GoogleWorkspaceApiClient,
    private val weatherRepository: WeatherRepository,
    private val aiAgent: WorkspaceAiAgent,
    private val currentUserId: String,
    initialDisplayName: String,
    initialEmail: String,
    initialPhotoUrl: String?,
) : ViewModel() {

    companion object {
        private const val TAG = "MainWorkspaceVM"
        private const val STOP_TIMEOUT_MS = 5000L
    }

    val userProfileState: StateFlow<FirestoreState<UserProfile?>> =
        firestoreRepository.observeUserProfile(currentUserId)
            .map<UserProfile?, FirestoreState<UserProfile?>> { FirestoreState.Success(it) }
            .catch { error ->
                val firestoreErr = generateSequence(error) { it.cause }
                    .filterIsInstance<FirebaseFirestoreException>()
                    .firstOrNull()
                if (firestoreErr == null && error is CancellationException) throw error
                val root = firestoreErr ?: error
                Log.w(TAG, "Error observing profile", root)
                emit(FirestoreState.Error(root.message ?: "Profilni yuklab bo'lmadi"))
            }
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS), FirestoreState.Loading)

    val messagesState: StateFlow<FirestoreState<List<ChatMessage>>> =
        firestoreRepository.observeMessages(currentUserId)
            .map<List<ChatMessage>, FirestoreState<List<ChatMessage>>> { FirestoreState.Success(it) }
            .catch { error ->
                val firestoreErr = generateSequence(error) { it.cause }
                    .filterIsInstance<FirebaseFirestoreException>()
                    .firstOrNull()
                if (firestoreErr == null && error is CancellationException) throw error
                val root = firestoreErr ?: error
                Log.w(TAG, "Error observing messages", root)
                emit(FirestoreState.Error(root.message ?: "Xabarlarni yuklab bo'lmadi"))
            }
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS), FirestoreState.Loading)

    val notesState: StateFlow<FirestoreState<List<WorkspaceNote>>> =
        firestoreRepository.observeNotes(currentUserId)
            .map<List<WorkspaceNote>, FirestoreState<List<WorkspaceNote>>> { FirestoreState.Success(it) }
            .catch { error ->
                val firestoreErr = generateSequence(error) { it.cause }
                    .filterIsInstance<FirebaseFirestoreException>()
                    .firstOrNull()
                if (firestoreErr == null && error is CancellationException) throw error
                val root = firestoreErr ?: error
                Log.w(TAG, "Error observing notes", root)
                emit(FirestoreState.Error(root.message ?: "Eslatmalarni yuklab bo'lmadi"))
            }
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS), FirestoreState.Loading)

    private val _workspaceToken = MutableStateFlow<String?>(null)
    val workspaceToken: StateFlow<String?> = _workspaceToken.asStateFlow()

    private val _needsWorkspaceConsent = MutableStateFlow(false)
    val needsWorkspaceConsent: StateFlow<Boolean> = _needsWorkspaceConsent.asStateFlow()

    private val _isAuthorizingWorkspace = MutableStateFlow(false)
    val isAuthorizingWorkspace: StateFlow<Boolean> = _isAuthorizingWorkspace.asStateFlow()

    private val _isAgentBusy = MutableStateFlow(false)
    val isAgentBusy: StateFlow<Boolean> = _isAgentBusy.asStateFlow()

    private val _agentStatusText = MutableStateFlow<String?>(null)
    val agentStatusText: StateFlow<String?> = _agentStatusText.asStateFlow()

    private val _streamingReply = MutableStateFlow<String?>(null)
    val streamingReply: StateFlow<String?> = _streamingReply.asStateFlow()

    private val _agentError = MutableStateFlow<WorkspaceErrorState?>(null)
    val agentError: StateFlow<WorkspaceErrorState?> = _agentError.asStateFlow()

    private val _pendingWorkspacePrompt = MutableStateFlow<String?>(null)
    val pendingWorkspacePrompt: StateFlow<String?> = _pendingWorkspacePrompt.asStateFlow()

    // Gmail state
    private val _gmailMessages = MutableStateFlow<List<GmailMessageItem>>(emptyList())
    val gmailMessages: StateFlow<List<GmailMessageItem>> = _gmailMessages.asStateFlow()
    private val _isGmailLoading = MutableStateFlow(false)
    val isGmailLoading: StateFlow<Boolean> = _isGmailLoading.asStateFlow()
    private val _gmailError = MutableStateFlow<WorkspaceErrorState?>(null)
    val gmailError: StateFlow<WorkspaceErrorState?> = _gmailError.asStateFlow()

    // Drive state
    private val _driveFiles = MutableStateFlow<List<DriveFileItem>>(emptyList())
    val driveFiles: StateFlow<List<DriveFileItem>> = _driveFiles.asStateFlow()
    private val _isDriveLoading = MutableStateFlow(false)
    val isDriveLoading: StateFlow<Boolean> = _isDriveLoading.asStateFlow()
    private val _driveError = MutableStateFlow<WorkspaceErrorState?>(null)
    val driveError: StateFlow<WorkspaceErrorState?> = _driveError.asStateFlow()
    private val _driveFilter = MutableStateFlow("all")
    val driveFilter: StateFlow<String> = _driveFilter.asStateFlow()
    private val _driveFolderPath = MutableStateFlow<List<DriveFolderBreadcrumb>>(emptyList())
    val driveFolderPath: StateFlow<List<DriveFolderBreadcrumb>> = _driveFolderPath.asStateFlow()

    // Computer Synced Drive state
    private val _computerFiles = MutableStateFlow<List<DriveFileItem>>(emptyList())
    val computerFiles: StateFlow<List<DriveFileItem>> = _computerFiles.asStateFlow()
    private val _isComputerLoading = MutableStateFlow(false)
    val isComputerLoading: StateFlow<Boolean> = _isComputerLoading.asStateFlow()
    private val _computerError = MutableStateFlow<WorkspaceErrorState?>(null)
    val computerError: StateFlow<WorkspaceErrorState?> = _computerError.asStateFlow()
    private val _computerFolderPath = MutableStateFlow<List<DriveFolderBreadcrumb>>(emptyList())
    val computerFolderPath: StateFlow<List<DriveFolderBreadcrumb>> = _computerFolderPath.asStateFlow()

    // Calendar state
    private val _calendarEvents = MutableStateFlow<List<CalendarEventItem>>(emptyList())
    val calendarEvents: StateFlow<List<CalendarEventItem>> = _calendarEvents.asStateFlow()
    private val _isCalendarLoading = MutableStateFlow(false)
    val isCalendarLoading: StateFlow<Boolean> = _isCalendarLoading.asStateFlow()
    private val _calendarError = MutableStateFlow<WorkspaceErrorState?>(null)
    val calendarError: StateFlow<WorkspaceErrorState?> = _calendarError.asStateFlow()
    private val _calendarSpanMode = MutableStateFlow("today") // today, tomorrow, week
    val calendarSpanMode: StateFlow<String> = _calendarSpanMode.asStateFlow()

    // Contacts state
    private val _contacts = MutableStateFlow<List<ContactItem>>(emptyList())
    val contacts: StateFlow<List<ContactItem>> = _contacts.asStateFlow()
    private val _isContactsLoading = MutableStateFlow(false)
    val isContactsLoading: StateFlow<Boolean> = _isContactsLoading.asStateFlow()
    private val _contactsError = MutableStateFlow<WorkspaceErrorState?>(null)
    val contactsError: StateFlow<WorkspaceErrorState?> = _contactsError.asStateFlow()

    // Weather state
    private val _weatherInfo = MutableStateFlow<WeatherInfo?>(null)
    val weatherInfo: StateFlow<WeatherInfo?> = _weatherInfo.asStateFlow()
    private val _isWeatherLoading = MutableStateFlow(false)
    val isWeatherLoading: StateFlow<Boolean> = _isWeatherLoading.asStateFlow()
    private val _weatherError = MutableStateFlow<String?>(null)
    val weatherError: StateFlow<String?> = _weatherError.asStateFlow()

    // Analysis Modal Sheet state
    private val _analysisSheet = MutableStateFlow(AnalysisSheetState())
    val analysisSheet: StateFlow<AnalysisSheetState> = _analysisSheet.asStateFlow()

    private val _snackbarMessage = MutableStateFlow<String?>(null)
    val snackbarMessage: StateFlow<String?> = _snackbarMessage.asStateFlow()

    private val _activeFileTransferId = MutableStateFlow<String?>(null)
    val activeFileTransferId: StateFlow<String?> = _activeFileTransferId.asStateFlow()

    private val _messageDriveFiles = MutableStateFlow<Map<String, List<DriveFileItem>>>(emptyMap())
    val messageDriveFiles: StateFlow<Map<String, List<DriveFileItem>>> = _messageDriveFiles.asStateFlow()

    private val _streamingDriveFiles = MutableStateFlow<List<DriveFileItem>>(emptyList())
    val streamingDriveFiles: StateFlow<List<DriveFileItem>> = _streamingDriveFiles.asStateFlow()

    private val _shareFileEvents = MutableSharedFlow<ShareFileRequest>(extraBufferCapacity = 1)
    val shareFileEvents: SharedFlow<ShareFileRequest> = _shareFileEvents.asSharedFlow()

    private val _emailReplyDraft = MutableStateFlow(EmailReplyDraftState())
    val emailReplyDraft: StateFlow<EmailReplyDraftState> = _emailReplyDraft.asStateFlow()

    private val _isWorkspaceWriteBusy = MutableStateFlow(false)
    val isWorkspaceWriteBusy: StateFlow<Boolean> = _isWorkspaceWriteBusy.asStateFlow()

    init {
        viewModelScope.launch {
            firestoreRepository.ensureUserProfile(
                userId = currentUserId,
                displayName = initialDisplayName,
                email = initialEmail,
                photoUrl = initialPhotoUrl,
            )
        }
        loadWeather("Tashkent")
    }

    private fun currentLanguage(): String {
        val state = userProfileState.value
        return (state as? FirestoreState.Success)?.data?.preferredLanguage ?: "uz"
    }

    private fun currentCity(): String {
        val state = userProfileState.value
        return (state as? FirestoreState.Success)?.data?.preferredCity ?: "Tashkent"
    }

    fun setAuthorizingWorkspace(loading: Boolean) {
        _isAuthorizingWorkspace.value = loading
    }

    fun onWorkspaceTokenAcquired(token: String) {
        _workspaceToken.value = token
        com.example.core.TelegramBotController.updateCachedWorkspaceToken(token)
        _needsWorkspaceConsent.value = false
        _isAuthorizingWorkspace.value = false

        // Automatically load initial Workspace previews
        loadGmail("")
        loadDrive("", _driveFilter.value)
        loadComputerFiles("")
        loadCalendar(_calendarSpanMode.value)
        loadContacts("")

        val pending = _pendingWorkspacePrompt.value
        if (!pending.isNullOrBlank()) {
            _pendingWorkspacePrompt.value = null
            sendAgentMessage(pending, skipSavingUserMessage = true)
        }
    }

    fun onWorkspaceAuthRequired(errorMessage: String? = null) {
        _needsWorkspaceConsent.value = true
        _isAuthorizingWorkspace.value = false
        if (!errorMessage.isNullOrBlank()) {
            _snackbarMessage.value = errorMessage
        }
    }

    fun clearSnackbar() {
        _snackbarMessage.value = null
    }

    fun showMessage(message: String) {
        _snackbarMessage.value = message
    }

    fun dismissAgentError() {
        _agentError.value = null
    }

    // --- AGENT CHAT ---

    fun sendAgentMessage(prompt: String, skipSavingUserMessage: Boolean = false) {
        val trimmed = prompt.trim()
        if (trimmed.isBlank() || _isAgentBusy.value) return

        viewModelScope.launch {
            _agentError.value = null
            _isAgentBusy.value = true
            _streamingReply.value = null
            _streamingDriveFiles.value = emptyList()
            _agentStatusText.value = "So'rov tahlil qilinmoqda..."

            try {
                if (!skipSavingUserMessage) {
                    firestoreRepository.addMessage(currentUserId, "user", trimmed)
                }

                val plan = aiAgent.planTools(trimmed, currentCity())
                val token = _workspaceToken.value

                if (plan.requiresWorkspaceToken && token.isNullOrBlank()) {
                    _pendingWorkspacePrompt.value = trimmed
                    _needsWorkspaceConsent.value = true
                    _isAgentBusy.value = false
                    _agentStatusText.value = null
                    _snackbarMessage.value = "Google Workspace ma'lumotlari uchun ruxsat bering."
                    return@launch
                }

                val contextBuilder = StringBuilder()
                val usedTools = mutableListOf<String>()
                var firstDisabledError: WorkspaceApiDisabledException? = null
                var matchedDriveFilesForReply: List<DriveFileItem> = emptyList()

                if (plan.needsWeather) {
                    _agentStatusText.value = "Ob-havo ma'lumotlari olinmoqda..."
                    val city = plan.weatherCity.ifBlank { currentCity() }
                    try {
                        val weather = weatherRepository.fetchWeatherByCity(city)
                        _weatherInfo.value = weather
                        usedTools.add("Ob-havo (${weather.cityName})")
                        contextBuilder.append(formatWeatherContext(weather)).append("\n\n")
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        contextBuilder.append("Weather error for $city: ${e.message}\n\n")
                    }
                }

                if (token != null) {
                    if (plan.needsContacts) {
                        _agentStatusText.value = "Kontaktlar qidirilmoqda..."
                        try {
                            val contactsList = workspaceApi.searchContacts(token, plan.contactQuery)
                            if (plan.contactQuery.isBlank()) _contacts.value = contactsList
                            usedTools.add("Kontaktlar (${contactsList.size})")
                            contextBuilder.append(formatContactsContext(contactsList)).append("\n\n")
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: WorkspaceUnauthorizedException) {
                            throw e
                        } catch (e: WorkspaceApiDisabledException) {
                            if (firstDisabledError == null) firstDisabledError = e
                            contextBuilder.append("Contacts unavailable: ${e.apiService} is disabled.\n\n")
                        }
                    }

                    if (plan.needsGmail) {
                        _agentStatusText.value = "Gmail xabarlari o'qilmoqda..."
                        try {
                            val emails = workspaceApi.listGmailMessages(token, plan.gmailQuery, maxResults = 6)
                            if (plan.gmailQuery.isBlank()) _gmailMessages.value = emails
                            usedTools.add("Gmail (${emails.size})")
                            contextBuilder.append(formatGmailContext(emails, plan.translateToLanguage)).append("\n\n")
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: WorkspaceUnauthorizedException) {
                            throw e
                        } catch (e: WorkspaceApiDisabledException) {
                            if (firstDisabledError == null) firstDisabledError = e
                            contextBuilder.append("Gmail unavailable: ${e.apiService} is disabled.\n\n")
                        }
                    }

                    if (plan.needsCalendar) {
                        _agentStatusText.value = "Kunlik rejalar tekshirilmoqda..."
                        try {
                            val events = workspaceApi.getCalendarEvents(token, dayOffset = plan.calendarDayOffset, daysSpan = 1)
                            if (plan.calendarDayOffset == 0) _calendarEvents.value = events
                            usedTools.add("Kalendar (${events.size})")
                            contextBuilder.append(formatCalendarContext(events)).append("\n\n")
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: WorkspaceUnauthorizedException) {
                            throw e
                        } catch (e: WorkspaceApiDisabledException) {
                            if (firstDisabledError == null) firstDisabledError = e
                            contextBuilder.append("Calendar unavailable: ${e.apiService} is disabled.\n\n")
                        }
                    }

                    if (plan.needsDriveSearch || plan.needsDriveAnalysis) {
                        val queryHint = plan.driveFileHint.ifBlank { plan.driveQuery }
                        _agentStatusText.value = "Google Drive papka va fayllari tezkor qidirilmoqda..."
                        try {
                            val folderResult = workspaceApi.smartSearchDriveWithFolders(
                                accessToken = token,
                                query = queryHint,
                                maxResults = 15,
                            )
                            val files = when {
                                folderResult.matchedItems.isNotEmpty() -> folderResult.matchedItems
                                folderResult.folderChildren.isNotEmpty() -> {
                                    _agentStatusText.value = "AI eng mos fayllarni saralamoqda..."
                                    aiAgent.rankDriveFilesSemantically(trimmed, queryHint, folderResult.folderChildren)
                                }
                                else -> emptyList()
                            }
                            if (queryHint.isBlank() && folderResult.matchedFolder == null) {
                                _driveFiles.value = folderResult.folderChildren.take(24)
                            }
                            usedTools.add(
                                if (folderResult.matchedFolder != null) {
                                    "Drive • ${folderResult.matchedFolder.name} (${files.size})"
                                } else {
                                    "Drive (${files.size})"
                                }
                            )
                            matchedDriveFilesForReply = files.take(15)
                            _streamingDriveFiles.value = matchedDriveFilesForReply

                            if (plan.needsDriveAnalysis && files.isNotEmpty()) {
                                val target = files.firstOrNull { !it.isFolder } ?: files.first()
                                _agentStatusText.value = "'${target.name}' fayli AI bilan tahlil qilinmoqda..."
                                val (bytes, mime) = workspaceApi.downloadDriveFileForAnalysis(token, target)
                                val analysisBuffer = StringBuilder()
                                aiAgent.streamAnalyzeDriveFile(
                                    file = target,
                                    bytes = bytes,
                                    resolvedMimeType = mime,
                                    analysisPrompt = trimmed,
                                    languageCode = currentLanguage(),
                                ).collect { partial ->
                                    _streamingReply.value = partial
                                    analysisBuffer.clear()
                                    analysisBuffer.append(partial)
                                }
                                val finalAnalysis = analysisBuffer.toString()
                                if (finalAnalysis.isNotBlank()) {
                                    val encodedFiles = DriveFileJsonCodec.encodeList(matchedDriveFilesForReply)
                                    val savedRes = firestoreRepository.addMessage(
                                        userId = currentUserId,
                                        role = "model",
                                        content = finalAnalysis,
                                        toolSummary = "Drive Tahlil: ${target.name}",
                                        attachmentTitle = target.name,
                                        attachedFilesJson = encodedFiles,
                                    )
                                    savedRes.onSuccess { msgId ->
                                        _messageDriveFiles.value = _messageDriveFiles.value + (msgId to matchedDriveFilesForReply)
                                    }
                                }
                                _streamingReply.value = null
                                _streamingDriveFiles.value = emptyList()
                                _agentStatusText.value = null
                                _isAgentBusy.value = false
                                return@launch
                            } else if (
                                !plan.needsDriveAnalysis &&
                                plan.fastFileDelivery &&
                                matchedDriveFilesForReply.isNotEmpty() &&
                                usedTools.size == 1 &&
                                !plan.needsWeather &&
                                firstDisabledError == null
                            ) {
                                val folder = folderResult.matchedFolder
                                val instantReply = when {
                                    folder != null && folderResult.wantsAllFolderContents -> {
                                        if (folderResult.folderChildren.isEmpty()) {
                                            "📁 '${folder.name}' papkasi topildi, lekin uning ichida hozircha fayl yo'q."
                                        } else {
                                            val extraNote = if (folderResult.folderChildren.size > 14) {
                                                " (Chatda dastlabki 14 tasi ko'rsatildi; hammasini ko'rish uchun papka kartasidagi Ochish tugmasini bosing.)"
                                            } else {
                                                ""
                                            }
                                            "📁 '${folder.name}' papkasi va uning ichidagi ${folderResult.folderChildren.size} ta element topildi.$extraNote\n\nQuyidagi kartalardan ochishingiz, ulashishingiz, yuklab olishingiz yoki AI tahlil qilishingiz mumkin."
                                        }
                                    }
                                    folder != null -> {
                                        "📁 '${folder.name}' papkasidan mos fayl(lar) topildi (${matchedDriveFilesForReply.size} ta).\n\nQuyidagi kartalardan yuklab olishingiz, ulashishingiz yoki tahlil qilishingiz mumkin."
                                    }
                                    else -> {
                                        "Google Drive'dan ${matchedDriveFilesForReply.size} ta mos fayl/papka topildi.\n\nQuyidagi kartalardan yuklab olishingiz, ulashishingiz yoki tahlil qilishingiz mumkin."
                                    }
                                }
                                val encodedFiles = DriveFileJsonCodec.encodeList(matchedDriveFilesForReply)
                                val savedRes = firestoreRepository.addMessage(
                                    userId = currentUserId,
                                    role = "model",
                                    content = instantReply,
                                    toolSummary = usedTools.joinToString(" • "),
                                    attachmentTitle = folder?.name ?: matchedDriveFilesForReply.firstOrNull()?.name,
                                    attachedFilesJson = encodedFiles,
                                )
                                savedRes.onSuccess { msgId ->
                                    _messageDriveFiles.value = _messageDriveFiles.value + (msgId to matchedDriveFilesForReply)
                                }
                                _streamingReply.value = null
                                _streamingDriveFiles.value = emptyList()
                                _agentStatusText.value = null
                                _isAgentBusy.value = false
                                return@launch
                            } else {
                                if (folderResult.matchedFolder != null) {
                                    contextBuilder.append("Matched subject folder: ${folderResult.matchedFolder.name} (items inside: ${folderResult.folderChildren.size})\n")
                                    if (files.isEmpty() && folderResult.folderChildren.isNotEmpty()) {
                                        contextBuilder.append("Available files inside '${folderResult.matchedFolder.name}':\n")
                                        folderResult.folderChildren.take(12).forEach { child ->
                                            contextBuilder.append("- ${child.name}\n")
                                        }
                                    }
                                }
                                contextBuilder.append(formatDriveContext(files)).append("\n\n")
                            }
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: WorkspaceUnauthorizedException) {
                            throw e
                        } catch (e: WorkspaceApiDisabledException) {
                            if (firstDisabledError == null) firstDisabledError = e
                            contextBuilder.append("Drive unavailable: ${e.apiService} is disabled.\n\n")
                        }
                    }
                }

                if (firstDisabledError != null) {
                    val disabledErr = firstDisabledError!!
                    _agentError.value = WorkspaceErrorState(
                        message = disabledErr.message ?: "${disabledErr.apiService} Google Cloud loyihada yoqilmagan.",
                        activationUrl = disabledErr.activationUrl,
                    )
                    if (usedTools.isEmpty() && !plan.needsWeather) {
                        return@launch
                    }
                }

                _agentStatusText.value = if (usedTools.isEmpty()) {
                    "AI javob tayyorlamoqda..."
                } else {
                    "AI umumlashtirmoqda (${usedTools.joinToString(", ")})..."
                }

                val history = (messagesState.value as? FirestoreState.Success)?.data.orEmpty()
                val replyBuffer = StringBuilder()
                aiAgent.streamAgentReply(
                    userPrompt = trimmed,
                    history = history,
                    toolContext = contextBuilder.toString().takeIf { it.isNotBlank() },
                    languageCode = currentLanguage(),
                ).collect { partial ->
                    _streamingReply.value = partial
                    replyBuffer.clear()
                    replyBuffer.append(partial)
                }

                val finalReply = replyBuffer.toString()
                if (finalReply.isNotBlank()) {
                    val encodedFiles = DriveFileJsonCodec.encodeList(matchedDriveFilesForReply)
                    val savedRes = firestoreRepository.addMessage(
                        userId = currentUserId,
                        role = "model",
                        content = finalReply,
                        toolSummary = usedTools.takeIf { it.isNotEmpty() }?.joinToString(" • "),
                        attachmentTitle = matchedDriveFilesForReply.firstOrNull()?.name,
                        attachedFilesJson = encodedFiles,
                    )
                    if (matchedDriveFilesForReply.isNotEmpty()) {
                        savedRes.onSuccess { msgId ->
                            _messageDriveFiles.value = _messageDriveFiles.value + (msgId to matchedDriveFilesForReply)
                        }
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: WorkspaceUnauthorizedException) {
                _workspaceToken.value = null
                _needsWorkspaceConsent.value = true
                _pendingWorkspacePrompt.value = trimmed
                _agentError.value = WorkspaceErrorState(
                    message = "Google Workspace ruxsati yangilanishi kerak. Ruxsat tugmasini bosing."
                )
            } catch (e: WorkspaceApiDisabledException) {
                Log.w(TAG, "Workspace API disabled: ${e.apiService}", e)
                _agentError.value = WorkspaceErrorState(
                    message = e.message ?: "${e.apiService} Google Cloud loyihada yoqilmagan.",
                    activationUrl = e.activationUrl,
                )
            } catch (e: Exception) {
                Log.e(TAG, "Agent execution failed", e)
                _agentError.value = WorkspaceErrorState(
                    message = e.localizedMessage ?: "AI agentda xatolik yuz berdi."
                )
            } finally {
                _streamingReply.value = null
                _streamingDriveFiles.value = emptyList()
                _agentStatusText.value = null
                _isAgentBusy.value = false
            }
        }
    }

    fun clearChatHistory() {
        viewModelScope.launch {
            val res = firestoreRepository.clearMessages(currentUserId)
            if (res.isSuccess) {
                _messageDriveFiles.value = emptyMap()
            } else {
                _snackbarMessage.value = res.exceptionOrNull()?.localizedMessage ?: "Tarixni tozalab bo'lmadi."
            }
        }
    }

    // --- WORKSPACE TABS DATA ---

    fun loadGmail(query: String) {
        val token = _workspaceToken.value ?: run {
            _needsWorkspaceConsent.value = true
            return
        }
        viewModelScope.launch {
            _isGmailLoading.value = true
            _gmailError.value = null
            try {
                _gmailMessages.value = workspaceApi.listGmailMessages(token, query, maxResults = 12)
            } catch (e: CancellationException) {
                throw e
            } catch (e: WorkspaceUnauthorizedException) {
                _workspaceToken.value = null
                _needsWorkspaceConsent.value = true
                _gmailError.value = WorkspaceErrorState(e.message ?: "Ruxsat kerak")
            } catch (e: WorkspaceApiDisabledException) {
                _gmailError.value = WorkspaceErrorState(e.message ?: "Gmail API o'chirilgan.", e.activationUrl)
            } catch (e: Exception) {
                _gmailError.value = WorkspaceErrorState(e.localizedMessage ?: "Gmail xatolarini yuklab bo'lmadi.")
            } finally {
                _isGmailLoading.value = false
            }
        }
    }

    fun openDriveFolder(folder: DriveFileItem, fromRoot: Boolean = false) {
        if (!folder.isFolder) return
        val targetId = folder.effectiveId
        val current = _driveFolderPath.value
        _driveFolderPath.value = when {
            fromRoot -> listOf(DriveFolderBreadcrumb(targetId, folder.name))
            current.lastOrNull()?.id == targetId -> current
            else -> current + DriveFolderBreadcrumb(targetId, folder.name)
        }
        _driveFilter.value = "all"
        loadDrive("", "all", targetId)
    }

    fun navigateDriveBreadcrumb(index: Int) {
        if (index < 0) {
            _driveFolderPath.value = emptyList()
            loadDrive("", _driveFilter.value, null)
        } else {
            val trimmed = _driveFolderPath.value.take(index + 1)
            _driveFolderPath.value = trimmed
            loadDrive("", _driveFilter.value, trimmed.lastOrNull()?.id)
        }
    }

    fun navigateDriveUp(): Boolean {
        val current = _driveFolderPath.value
        if (current.isEmpty()) return false
        val parentPath = current.dropLast(1)
        _driveFolderPath.value = parentPath
        loadDrive("", _driveFilter.value, parentPath.lastOrNull()?.id)
        return true
    }

    fun loadDrive(
        query: String,
        filter: String = _driveFilter.value,
        folderId: String? = _driveFolderPath.value.lastOrNull()?.id,
    ) {
        _driveFilter.value = filter
        val token = _workspaceToken.value ?: run {
            _needsWorkspaceConsent.value = true
            return
        }
        viewModelScope.launch {
            _isDriveLoading.value = true
            _driveError.value = null
            try {
                val mimeArg = if (filter == "all") null else filter
                val effectiveParent = if (query.isNotBlank()) null else folderId
                _driveFiles.value = workspaceApi.searchDriveFiles(
                    accessToken = token,
                    query = query,
                    mimeFilter = mimeArg,
                    parentFolderId = effectiveParent,
                    pageSize = 36,
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: WorkspaceUnauthorizedException) {
                _workspaceToken.value = null
                _needsWorkspaceConsent.value = true
                _driveError.value = WorkspaceErrorState(e.message ?: "Ruxsat kerak")
            } catch (e: WorkspaceApiDisabledException) {
                _driveError.value = WorkspaceErrorState(e.message ?: "Google Drive API o'chirilgan.", e.activationUrl)
            } catch (e: Exception) {
                _driveError.value = WorkspaceErrorState(e.localizedMessage ?: "Drive fayllarini yuklab bo'lmadi.")
            } finally {
                _isDriveLoading.value = false
            }
        }
    }

    fun openComputerFolder(folder: DriveFileItem) {
        if (!folder.isFolder) return
        val targetId = folder.effectiveId
        val current = _computerFolderPath.value
        _computerFolderPath.value = if (current.lastOrNull()?.id == targetId) {
            current
        } else {
            current + DriveFolderBreadcrumb(targetId, folder.name)
        }
        loadComputerFiles("", targetId)
    }

    fun navigateComputerBreadcrumb(index: Int) {
        if (index < 0) {
            _computerFolderPath.value = emptyList()
            loadComputerFiles("", null)
        } else {
            val trimmed = _computerFolderPath.value.take(index + 1)
            _computerFolderPath.value = trimmed
            loadComputerFiles("", trimmed.lastOrNull()?.id)
        }
    }

    fun navigateComputerUp(): Boolean {
        val current = _computerFolderPath.value
        if (current.isEmpty()) return false
        val parentPath = current.dropLast(1)
        _computerFolderPath.value = parentPath
        loadComputerFiles("", parentPath.lastOrNull()?.id)
        return true
    }

    fun loadComputerFiles(
        query: String,
        folderId: String? = _computerFolderPath.value.lastOrNull()?.id,
    ) {
        val token = _workspaceToken.value ?: run {
            _needsWorkspaceConsent.value = true
            return
        }
        viewModelScope.launch {
            _isComputerLoading.value = true
            _computerError.value = null
            try {
                _computerFiles.value = workspaceApi.listComputerSyncedItems(
                    accessToken = token,
                    query = query,
                    parentFolderId = folderId,
                    pageSize = 60,
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: WorkspaceUnauthorizedException) {
                _workspaceToken.value = null
                _needsWorkspaceConsent.value = true
                _computerError.value = WorkspaceErrorState(e.message ?: "Ruxsat kerak")
            } catch (e: WorkspaceApiDisabledException) {
                _computerError.value = WorkspaceErrorState(e.message ?: "Google Drive API o'chirilgan.", e.activationUrl)
            } catch (e: Exception) {
                _computerError.value = WorkspaceErrorState(e.localizedMessage ?: "Kompyuter fayllarini yuklab bo'lmadi.")
            } finally {
                _isComputerLoading.value = false
            }
        }
    }

    fun loadCalendar(spanMode: String = _calendarSpanMode.value) {
        _calendarSpanMode.value = spanMode
        val token = _workspaceToken.value ?: run {
            _needsWorkspaceConsent.value = true
            return
        }
        val (offset, span) = when (spanMode) {
            "tomorrow" -> 1 to 1
            "week" -> 0 to 7
            else -> 0 to 1
        }
        viewModelScope.launch {
            _isCalendarLoading.value = true
            _calendarError.value = null
            try {
                _calendarEvents.value = workspaceApi.getCalendarEvents(token, offset, span)
            } catch (e: CancellationException) {
                throw e
            } catch (e: WorkspaceUnauthorizedException) {
                _workspaceToken.value = null
                _needsWorkspaceConsent.value = true
                _calendarError.value = WorkspaceErrorState(e.message ?: "Ruxsat kerak")
            } catch (e: WorkspaceApiDisabledException) {
                _calendarError.value = WorkspaceErrorState(e.message ?: "Google Calendar API o'chirilgan.", e.activationUrl)
            } catch (e: Exception) {
                _calendarError.value = WorkspaceErrorState(e.localizedMessage ?: "Kalendar rejalarini yuklab bo'lmadi.")
            } finally {
                _isCalendarLoading.value = false
            }
        }
    }

    fun loadContacts(query: String) {
        val token = _workspaceToken.value ?: run {
            _needsWorkspaceConsent.value = true
            return
        }
        viewModelScope.launch {
            _isContactsLoading.value = true
            _contactsError.value = null
            try {
                _contacts.value = workspaceApi.searchContacts(token, query)
            } catch (e: CancellationException) {
                throw e
            } catch (e: WorkspaceUnauthorizedException) {
                _workspaceToken.value = null
                _needsWorkspaceConsent.value = true
                _contactsError.value = WorkspaceErrorState(e.message ?: "Ruxsat kerak")
            } catch (e: WorkspaceApiDisabledException) {
                _contactsError.value = WorkspaceErrorState(e.message ?: "Google People API o'chirilgan.", e.activationUrl)
            } catch (e: Exception) {
                _contactsError.value = WorkspaceErrorState(e.localizedMessage ?: "Kontaktlarni yuklab bo'lmadi.")
            } finally {
                _isContactsLoading.value = false
            }
        }
    }

    // --- WEATHER ---

    fun loadWeather(city: String) {
        viewModelScope.launch {
            _isWeatherLoading.value = true
            _weatherError.value = null
            try {
                _weatherInfo.value = weatherRepository.fetchWeatherByCity(city)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _weatherError.value = e.localizedMessage ?: "Ob-havo ma'lumotlarini olib bo'lmadi."
            } finally {
                _isWeatherLoading.value = false
            }
        }
    }

    fun loadWeatherByCoordinates(lat: Double, lon: Double) {
        viewModelScope.launch {
            _isWeatherLoading.value = true
            _weatherError.value = null
            try {
                _weatherInfo.value = weatherRepository.fetchWeatherByCoordinates(lat, lon)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _weatherError.value = e.localizedMessage ?: "GPS bo'yicha ob-havo olinmadi."
            } finally {
                _isWeatherLoading.value = false
            }
        }
    }

    fun updatePreferences(city: String, languageCode: String) {
        viewModelScope.launch {
            val res = firestoreRepository.updatePreferences(currentUserId, city, languageCode)
            if (res.isSuccess) {
                _snackbarMessage.value = "Sozlamalar saqlandi"
                loadWeather(city)
            } else {
                _snackbarMessage.value = res.exceptionOrNull()?.localizedMessage ?: "Saqlashda xatolik"
            }
        }
    }

    // --- MULTIMODAL FILE / EMAIL / NOTE ANALYSIS SHEET ---

    fun analyzeDriveFile(file: DriveFileItem, customPrompt: String) {
        val token = _workspaceToken.value ?: run {
            _needsWorkspaceConsent.value = true
            return
        }
        viewModelScope.launch {
            _analysisSheet.value = AnalysisSheetState(
                isOpen = true,
                title = file.name,
                subtitle = "Google Drive AI Tahlili",
                sourceType = "drive",
                sourceRef = file.name,
                driveFile = file,
                isLoading = true,
                content = "",
                error = null,
            )
            try {
                val (bytes, resolvedMime) = workspaceApi.downloadDriveFileForAnalysis(token, file)
                val effectivePrompt = customPrompt.trim().ifBlank {
                    "Ushbu faylni batafsil tahlil qilib ber: asosiy mazmuni, muhim raqamlar/ma'lumotlar va xulosalarni yoz."
                }
                aiAgent.streamAnalyzeDriveFile(
                    file = file,
                    bytes = bytes,
                    resolvedMimeType = resolvedMime,
                    analysisPrompt = effectivePrompt,
                    languageCode = currentLanguage(),
                ).collect { partial ->
                    _analysisSheet.value = _analysisSheet.value.copy(
                        isLoading = false,
                        content = partial,
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: WorkspaceUnauthorizedException) {
                _workspaceToken.value = null
                _needsWorkspaceConsent.value = true
                _analysisSheet.value = _analysisSheet.value.copy(
                    isLoading = false,
                    error = e.message,
                )
            } catch (e: WorkspaceApiDisabledException) {
                _analysisSheet.value = _analysisSheet.value.copy(
                    isLoading = false,
                    error = e.message,
                    errorActivationUrl = e.activationUrl,
                )
            } catch (e: Exception) {
                _analysisSheet.value = _analysisSheet.value.copy(
                    isLoading = false,
                    error = e.localizedMessage ?: "Faylni tahlil qilishda xatolik yuz berdi.",
                )
            }
        }
    }

    fun runEmailAiAction(email: GmailMessageItem, mode: String) {
        val (subtitle, prompt) = when (mode) {
            "translate_uz" -> "O'zbek tiliga tarjima" to
                "Ushbu email xabarini to'liq, tabiiy va aniq o'zbek tiliga tarjima qilib ber."
            "translate_en" -> "Ingliz tiliga tarjima" to
                "Translate this email accurately and naturally into English."
            else -> "Email tahlili va xulosasi" to
                "Ushbu emailni o'qib ber, asosiy mazmunini va bajarilishi kerak bo'lgan ishlarni qisqacha tushuntir."
        }
        viewModelScope.launch {
            _analysisSheet.value = AnalysisSheetState(
                isOpen = true,
                title = email.subject,
                subtitle = subtitle,
                sourceType = "gmail",
                sourceRef = email.from,
                isLoading = true,
                content = "",
                error = null,
            )
            try {
                aiAgent.streamEmailAction(
                    email = email,
                    actionPrompt = prompt,
                    languageCode = currentLanguage(),
                ).collect { partial ->
                    _analysisSheet.value = _analysisSheet.value.copy(
                        isLoading = false,
                        content = partial,
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _analysisSheet.value = _analysisSheet.value.copy(
                    isLoading = false,
                    error = e.localizedMessage ?: "Emailni qayta ishlashda xatolik.",
                )
            }
        }
    }

    fun openEmailAiReply(email: GmailMessageItem) {
        val recipient = workspaceApi.extractEmailAddress(email.from)
        val defaultSubject = if (email.subject.lowercase().startsWith("re:")) {
            email.subject
        } else {
            "Re: ${email.subject}"
        }
        _emailReplyDraft.value = EmailReplyDraftState(
            isOpen = true,
            sourceEmail = email,
            toEmail = recipient,
            subject = defaultSubject,
            analysisSummary = "",
            replyBody = "",
            instruction = "",
            isGenerating = true,
            isSending = false,
            error = null,
            needsReconsent = false,
        )
        generateEmailReplyInternal(email, instruction = "")
    }

    fun regenerateEmailReply(instruction: String) {
        val email = _emailReplyDraft.value.sourceEmail ?: return
        _emailReplyDraft.value = _emailReplyDraft.value.copy(
            instruction = instruction,
            isGenerating = true,
            error = null,
            needsReconsent = false,
        )
        generateEmailReplyInternal(email, instruction = instruction)
    }

    private fun generateEmailReplyInternal(email: GmailMessageItem, instruction: String) {
        viewModelScope.launch {
            try {
                val res = aiAgent.draftEmailReply(
                    email = email,
                    customInstruction = instruction,
                    languageCode = currentLanguage(),
                )
                _emailReplyDraft.value = _emailReplyDraft.value.copy(
                    isGenerating = false,
                    analysisSummary = res.analysisSummary,
                    subject = res.replySubject,
                    replyBody = res.replyBody,
                    error = null,
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _emailReplyDraft.value = _emailReplyDraft.value.copy(
                    isGenerating = false,
                    error = e.localizedMessage ?: "AI javob tayyorlashda xatolik yuz berdi.",
                )
            }
        }
    }

    fun updateEmailReplyDraft(
        toEmail: String? = null,
        subject: String? = null,
        replyBody: String? = null,
        instruction: String? = null,
    ) {
        val cur = _emailReplyDraft.value
        _emailReplyDraft.value = cur.copy(
            toEmail = toEmail ?: cur.toEmail,
            subject = subject ?: cur.subject,
            replyBody = replyBody ?: cur.replyBody,
            instruction = instruction ?: cur.instruction,
            error = null,
        )
    }

    fun dismissEmailReplyDialog() {
        _emailReplyDraft.value = EmailReplyDraftState()
    }

    fun sendEmailReply() {
        val draft = _emailReplyDraft.value
        val source = draft.sourceEmail ?: return
        if (draft.isSending || draft.isGenerating) return
        val token = _workspaceToken.value ?: run {
            _needsWorkspaceConsent.value = true
            _emailReplyDraft.value = draft.copy(
                error = "Email yuborish uchun Google Workspace ruxsatini yangilang.",
                needsReconsent = true,
            )
            return
        }
        if (draft.toEmail.isBlank() || draft.replyBody.isBlank()) {
            _emailReplyDraft.value = draft.copy(error = "Qabul qiluvchi va javob matnini kiriting.")
            return
        }

        viewModelScope.launch {
            _emailReplyDraft.value = _emailReplyDraft.value.copy(
                isSending = true,
                error = null,
                errorActivationUrl = null,
                needsReconsent = false,
            )
            try {
                workspaceApi.sendGmailReply(
                    accessToken = token,
                    toEmail = draft.toEmail,
                    subject = draft.subject,
                    bodyText = draft.replyBody,
                    threadId = source.threadId,
                    inReplyTo = source.messageIdHeader,
                )
                _emailReplyDraft.value = EmailReplyDraftState()
                _snackbarMessage.value = "${draft.toEmail} manziliga javob yuborildi!"
            } catch (e: CancellationException) {
                throw e
            } catch (e: WorkspaceUnauthorizedException) {
                _workspaceToken.value = null
                _needsWorkspaceConsent.value = true
                _emailReplyDraft.value = _emailReplyDraft.value.copy(
                    isSending = false,
                    error = e.message ?: "Email yuborish ruxsatini tasdiqlang.",
                    needsReconsent = true,
                )
            } catch (e: WorkspaceApiDisabledException) {
                _emailReplyDraft.value = _emailReplyDraft.value.copy(
                    isSending = false,
                    error = e.message,
                    errorActivationUrl = e.activationUrl,
                )
            } catch (e: Exception) {
                _emailReplyDraft.value = _emailReplyDraft.value.copy(
                    isSending = false,
                    error = e.localizedMessage ?: "Email yuborishda xatolik yuz berdi.",
                )
            }
        }
    }

    // --- WORKSPACE WRITE ACTIONS (DRIVE, CALENDAR, CONTACTS) ---

    fun createDriveFolder(folderName: String, inComputerSection: Boolean = false) {
        val cleanName = folderName.trim()
        if (cleanName.isBlank()) {
            _snackbarMessage.value = "Papka nomini kiriting."
            return
        }
        val token = _workspaceToken.value ?: run {
            _needsWorkspaceConsent.value = true
            _snackbarMessage.value = "Google Workspace ruxsati kerak."
            return
        }
        if (_isWorkspaceWriteBusy.value) return
        val currentParentId = if (inComputerSection) {
            _computerFolderPath.value.lastOrNull()?.id
        } else {
            _driveFolderPath.value.lastOrNull()?.id
        }

        viewModelScope.launch {
            _isWorkspaceWriteBusy.value = true
            try {
                val created = workspaceApi.createDriveFolder(
                    accessToken = token,
                    folderName = cleanName,
                    parentFolderId = currentParentId,
                )
                _snackbarMessage.value = "'${created.name}' papkasi yaratildi."
                if (inComputerSection) {
                    loadComputerFiles("", currentParentId)
                } else {
                    loadDrive("", _driveFilter.value, currentParentId)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: WorkspaceUnauthorizedException) {
                _workspaceToken.value = null
                _needsWorkspaceConsent.value = true
                _snackbarMessage.value = e.message ?: "Drive yozish ruxsatini yangilang."
            } catch (e: WorkspaceApiDisabledException) {
                val errState = WorkspaceErrorState(e.message ?: "Google Drive API o'chirilgan.", e.activationUrl)
                if (inComputerSection) _computerError.value = errState else _driveError.value = errState
            } catch (e: Exception) {
                _snackbarMessage.value = e.localizedMessage ?: "Papka yaratib bo'lmadi."
            } finally {
                _isWorkspaceWriteBusy.value = false
            }
        }
    }

    fun uploadDriveFile(context: Context, uri: Uri, inComputerSection: Boolean = false) {
        val token = _workspaceToken.value ?: run {
            _needsWorkspaceConsent.value = true
            _snackbarMessage.value = "Google Workspace ruxsati kerak."
            return
        }
        if (_isWorkspaceWriteBusy.value) return
        val appContext = context.applicationContext
        val currentParentId = if (inComputerSection) {
            _computerFolderPath.value.lastOrNull()?.id
        } else {
            _driveFolderPath.value.lastOrNull()?.id
        }

        viewModelScope.launch {
            _isWorkspaceWriteBusy.value = true
            _snackbarMessage.value = "Fayl Google Drive-ga yuklanmoqda..."
            try {
                val (fileName, mimeType, bytes) = withContext(Dispatchers.IO) {
                    readUriForUpload(appContext, uri)
                }
                val uploaded = workspaceApi.uploadDriveFile(
                    accessToken = token,
                    fileName = fileName,
                    mimeType = mimeType,
                    bytes = bytes,
                    parentFolderId = currentParentId,
                )
                _snackbarMessage.value = "'${uploaded.name}' Google Drive-ga yuklandi!"
                if (inComputerSection) {
                    loadComputerFiles("", currentParentId)
                } else {
                    loadDrive("", _driveFilter.value, currentParentId)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: WorkspaceUnauthorizedException) {
                _workspaceToken.value = null
                _needsWorkspaceConsent.value = true
                _snackbarMessage.value = e.message ?: "Drive yuklash ruxsatini yangilang."
            } catch (e: WorkspaceApiDisabledException) {
                val errState = WorkspaceErrorState(e.message ?: "Google Drive API o'chirilgan.", e.activationUrl)
                if (inComputerSection) _computerError.value = errState else _driveError.value = errState
            } catch (e: Exception) {
                _snackbarMessage.value = e.localizedMessage ?: "Faylni yuklashda xatolik yuz berdi."
            } finally {
                _isWorkspaceWriteBusy.value = false
            }
        }
    }

    private fun readUriForUpload(context: Context, uri: Uri): Triple<String, String, ByteArray> {
        val resolver = context.contentResolver
        var displayName = "Yuklangan_fayl"
        resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) {
                val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (idx >= 0) {
                    cursor.getString(idx)?.takeIf { it.isNotBlank() }?.let { displayName = it }
                }
            }
        }
        val mimeType = resolver.getType(uri) ?: "application/octet-stream"
        val maxBytes = 25 * 1024 * 1024
        val baos = ByteArrayOutputStream()
        resolver.openInputStream(uri)?.use { input ->
            val buffer = ByteArray(16 * 1024)
            var total = 0
            while (true) {
                val read = input.read(buffer)
                if (read == -1) break
                total += read
                if (total > maxBytes) {
                    throw IllegalStateException("Fayl hajmi 25 MB dan katta bo'lmasligi kerak.")
                }
                baos.write(buffer, 0, read)
            }
        } ?: throw IllegalStateException("Tanlangan faylni ochib bo'lmadi.")
        return Triple(displayName, mimeType, baos.toByteArray())
    }

    fun createCalendarEvent(
        summary: String,
        dateYyyyMmDd: String,
        startTimeHhMm: String,
        endTimeHhMm: String,
        location: String?,
        description: String?,
    ) {
        val token = _workspaceToken.value ?: run {
            _needsWorkspaceConsent.value = true
            _snackbarMessage.value = "Google Workspace ruxsati kerak."
            return
        }
        if (_isWorkspaceWriteBusy.value) return

        viewModelScope.launch {
            _isWorkspaceWriteBusy.value = true
            try {
                val created = workspaceApi.createCalendarEvent(
                    accessToken = token,
                    summary = summary,
                    dateYyyyMmDd = dateYyyyMmDd,
                    startTimeHhMm = startTimeHhMm,
                    endTimeHhMm = endTimeHhMm,
                    location = location,
                    description = description,
                )
                _snackbarMessage.value = "'${created.summary}' rejasi Kalendarga qo'shildi!"
                loadCalendar(_calendarSpanMode.value)
            } catch (e: CancellationException) {
                throw e
            } catch (e: WorkspaceUnauthorizedException) {
                _workspaceToken.value = null
                _needsWorkspaceConsent.value = true
                _snackbarMessage.value = e.message ?: "Kalendar yozish ruxsatini yangilang."
            } catch (e: WorkspaceApiDisabledException) {
                _calendarError.value = WorkspaceErrorState(e.message ?: "Google Calendar API o'chirilgan.", e.activationUrl)
            } catch (e: Exception) {
                _snackbarMessage.value = e.localizedMessage ?: "Rejani qo'shishda xatolik yuz berdi."
            } finally {
                _isWorkspaceWriteBusy.value = false
            }
        }
    }

    fun createContact(
        givenName: String,
        familyName: String?,
        phone: String?,
        email: String?,
        organization: String?,
    ) {
        val token = _workspaceToken.value ?: run {
            _needsWorkspaceConsent.value = true
            _snackbarMessage.value = "Google Workspace ruxsati kerak."
            return
        }
        if (_isWorkspaceWriteBusy.value) return

        viewModelScope.launch {
            _isWorkspaceWriteBusy.value = true
            try {
                val created = workspaceApi.createContact(
                    accessToken = token,
                    givenName = givenName,
                    familyName = familyName,
                    phone = phone,
                    email = email,
                    organization = organization,
                )
                _snackbarMessage.value = "'${created.displayName}' kontaktlarga qo'shildi!"
                loadContacts("")
            } catch (e: CancellationException) {
                throw e
            } catch (e: WorkspaceUnauthorizedException) {
                _workspaceToken.value = null
                _needsWorkspaceConsent.value = true
                _snackbarMessage.value = e.message ?: "Kontakt yaratish ruxsatini yangilang."
            } catch (e: WorkspaceApiDisabledException) {
                _contactsError.value = WorkspaceErrorState(e.message ?: "Google People API o'chirilgan.", e.activationUrl)
            } catch (e: Exception) {
                _snackbarMessage.value = e.localizedMessage ?: "Kontakt qo'shishda xatolik yuz berdi."
            } finally {
                _isWorkspaceWriteBusy.value = false
            }
        }
    }

    fun summarizeDailyCalendarPlan() {
        val events = _calendarEvents.value
        val summaryPrompt = if (events.isEmpty()) {
            "Bugungi kun uchun kalendarda tadbir yo'q. Samarali kun o'tkazish uchun qisqa tavsiya ber."
        } else {
            "Quyidagi kalendar rejalarimni tartiblab, kunlik reja va tayyorgarlik bo'yicha maslahat ber:\n" +
                formatCalendarContext(events)
        }
        viewModelScope.launch {
            _analysisSheet.value = AnalysisSheetState(
                isOpen = true,
                title = "Kunlik reja xulosasi",
                subtitle = "Google Calendar AI Rejalashtiruvchi",
                sourceType = "calendar",
                sourceRef = _calendarSpanMode.value,
                isLoading = true,
            )
            try {
                aiAgent.streamAgentReply(
                    userPrompt = summaryPrompt,
                    history = emptyList(),
                    toolContext = null,
                    languageCode = currentLanguage(),
                ).collect { partial ->
                    _analysisSheet.value = _analysisSheet.value.copy(
                        isLoading = false,
                        content = partial,
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _analysisSheet.value = _analysisSheet.value.copy(
                    isLoading = false,
                    error = e.localizedMessage ?: "Rejani tuzishda xatolik.",
                )
            }
        }
    }

    fun closeAnalysisSheet() {
        _analysisSheet.value = AnalysisSheetState()
    }

    fun saveNote(title: String, summary: String, sourceType: String, sourceRef: String? = null) {
        viewModelScope.launch {
            val res = firestoreRepository.addNote(
                userId = currentUserId,
                title = title,
                summary = summary,
                sourceType = sourceType,
                sourceRef = sourceRef,
            )
            if (res.isSuccess) {
                _snackbarMessage.value = "Eslatma saqlandi"
            } else {
                _snackbarMessage.value = res.exceptionOrNull()?.localizedMessage ?: "Saqlab bo'lmadi"
            }
        }
    }

    fun deleteNote(noteId: String) {
        viewModelScope.launch {
            val res = firestoreRepository.deleteNote(currentUserId, noteId)
            if (res.isFailure) {
                _snackbarMessage.value = res.exceptionOrNull()?.localizedMessage ?: "O'chirib bo'lmadi"
            }
        }
    }

    // --- DRIVE FILE DOWNLOAD & ACTUAL FILE SHARE ---

    fun downloadDriveFile(context: Context, file: DriveFileItem) {
        val token = _workspaceToken.value ?: run {
            _needsWorkspaceConsent.value = true
            _snackbarMessage.value = "Avval Google Workspace-ga ruxsat bering."
            return
        }
        if (_activeFileTransferId.value != null) return

        val appContext = context.applicationContext
        viewModelScope.launch {
            _activeFileTransferId.value = file.id
            _snackbarMessage.value = if (file.isFolder) {
                "'${file.name}' papkasi arxivlanib yuklanmoqda..."
            } else {
                "'${file.name}' yuklab olinmoqda..."
            }
            try {
                val (bytes, mime, resolvedName) = workspaceApi.downloadDriveFileForLocalUse(token, file)
                val saveRes = DriveFileActions.saveToDeviceDownloads(appContext, bytes, resolvedName, mime)
                saveRes.onSuccess { msg ->
                    _snackbarMessage.value = msg
                }.onFailure { err ->
                    _snackbarMessage.value = err.localizedMessage ?: "Faylni saqlashda xatolik."
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: WorkspaceUnauthorizedException) {
                _workspaceToken.value = null
                _needsWorkspaceConsent.value = true
                _snackbarMessage.value = e.message ?: "Ruxsat yangilanishi kerak."
            } catch (e: WorkspaceApiDisabledException) {
                _driveError.value = WorkspaceErrorState(e.message ?: "Drive API o'chirilgan.", e.activationUrl)
                _snackbarMessage.value = e.message
            } catch (e: Exception) {
                _snackbarMessage.value = e.localizedMessage ?: "Yuklab olishda xatolik yuz berdi."
            } finally {
                _activeFileTransferId.value = null
            }
        }
    }

    fun shareDriveFile(context: Context, file: DriveFileItem) {
        val token = _workspaceToken.value ?: run {
            _needsWorkspaceConsent.value = true
            _snackbarMessage.value = "Avval Google Workspace-ga ruxsat bering."
            return
        }
        if (_activeFileTransferId.value != null) return

        val appContext = context.applicationContext
        viewModelScope.launch {
            _activeFileTransferId.value = file.id
            _snackbarMessage.value = if (file.isFolder) {
                "'${file.name}' papkasi ulashish uchun tayyorlanmoqda..."
            } else {
                "'${file.name}' ulashish uchun tayyorlanmoqda..."
            }
            try {
                val (bytes, mime, resolvedName) = workspaceApi.downloadDriveFileForLocalUse(token, file)
                val uriRes = DriveFileActions.prepareShareFileUri(appContext, bytes, resolvedName, mime)
                uriRes.onSuccess { (fileUri, safeName) ->
                    _shareFileEvents.emit(
                        ShareFileRequest(
                            uri = fileUri,
                            mimeType = mime,
                            fileName = safeName,
                        )
                    )
                }.onFailure { err ->
                    _snackbarMessage.value = err.localizedMessage ?: "Faylni ulashishga tayyorlab bo'lmadi."
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: WorkspaceUnauthorizedException) {
                _workspaceToken.value = null
                _needsWorkspaceConsent.value = true
                _snackbarMessage.value = e.message ?: "Ruxsat yangilanishi kerak."
            } catch (e: WorkspaceApiDisabledException) {
                _driveError.value = WorkspaceErrorState(e.message ?: "Drive API o'chirilgan.", e.activationUrl)
                _snackbarMessage.value = e.message
            } catch (e: Exception) {
                _snackbarMessage.value = e.localizedMessage ?: "Ulashishda xatolik yuz berdi."
            } finally {
                _activeFileTransferId.value = null
            }
        }
    }

    // --- FORMATTING HELPERS ---

    private fun formatContactsContext(list: List<ContactItem>): String {
        if (list.isEmpty()) return "Contacts: No matching contacts found."
        return "Contacts found (${list.size}):\n" + list.take(15).joinToString("\n") { c ->
            "- ${c.displayName} | Email: ${c.email ?: "-"} | Tel: ${c.phone ?: "-"} | Ish: ${c.organization ?: "-"}"
        }
    }

    private fun formatGmailContext(list: List<GmailMessageItem>, translateTo: String): String {
        if (list.isEmpty()) return "Gmail: No matching emails found."
        val translateNote = if (translateTo.isNotBlank()) " (User requested translation to: $translateTo)" else ""
        return "Gmail messages (${list.size})$translateNote:\n" + list.joinToString("\n---\n") { m ->
            "Subject: ${m.subject}\nFrom: ${m.from}\nDate: ${m.date}\nBody: ${m.body.take(1800)}"
        }
    }

    private fun formatDriveContext(list: List<DriveFileItem>): String {
        if (list.isEmpty()) return "Google Drive: No matching files or folders found."
        return "Google Drive items found (${list.size}) — interactive cards with Ulashish, Tahlil qilish, Yuklash (and Ochish for folders) buttons are attached directly to this chat reply:\n" +
            list.joinToString("\n") { f ->
                val kind = if (f.isFolder) "Papka" else "Fayl"
                "- [$kind] ${f.name} | Type: ${f.mimeType} | Size: ${f.sizeBytes} bytes | Modified: ${f.modifiedTime}"
            }
    }

    private fun formatCalendarContext(list: List<CalendarEventItem>): String {
        if (list.isEmpty()) return "Google Calendar: No events scheduled for this period."
        return "Google Calendar events (${list.size}):\n" + list.joinToString("\n") { e ->
            "- ${e.summary} (${e.startDisplay}${if (e.endDisplay.isNotBlank()) " - ${e.endDisplay}" else ""})" +
                (e.location?.let { " | Joy: $it" } ?: "") +
                (e.description?.let { " | Izoh: ${it.take(200)}" } ?: "")
        }
    }

    private fun formatWeatherContext(w: WeatherInfo): String {
        val days = w.dailyForecast.joinToString("\n") { d ->
            "  * ${d.date}: ${d.minTempC.toInt()}°C .. ${d.maxTempC.toInt()}°C (${d.conditionText})"
        }
        return """
            Weather for ${w.cityName}${w.country?.let { ", $it" } ?: ""}:
            Current: ${w.temperatureC}°C (feels like ${w.feelsLikeC}°C), ${w.conditionText}
            Humidity: ${w.humidityPercent}%, Wind: ${w.windKmh} km/h
            Forecast:
            $days
        """.trimIndent()
    }
}
