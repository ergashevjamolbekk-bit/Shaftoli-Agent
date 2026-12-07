package com.example.core

import android.content.Context
import android.util.Log
import com.example.data.ai.AgentToolPlan
import com.example.data.ai.WorkspaceAiAgent
import com.example.data.repository.GoogleWorkspaceApiClient
import com.example.data.repository.GoogleWorkspaceAuthManager
import com.example.data.repository.TelegramBotApiClient
import com.example.data.repository.WorkspaceAuthResult
import com.example.data.repository.WorkspaceUnauthorizedException
import com.example.model.CalendarEventItem
import com.example.model.DriveFileItem
import com.example.model.GmailMessageItem
import kotlinx.coroutines.CancellationException

data class TelegramWorkspaceOutcome(
    val replyText: String,
    val sentFilesCount: Int = 0,
    val error: String? = null,
)

class TelegramWorkspaceExecutor(
    private val workspaceApi: GoogleWorkspaceApiClient = GoogleWorkspaceApiClient(),
    private val aiAgent: WorkspaceAiAgent = WorkspaceAiAgent(),
) {
    companion object {
        private const val TAG = "TelegramWorkspaceExec"
        private const val MAX_TELEGRAM_SEND_BYTES = 35 * 1024 * 1024
    }

    @Volatile
    private var cachedWorkspaceToken: String? = null

    fun updateCachedToken(token: String?) {
        if (!token.isNullOrBlank()) {
            cachedWorkspaceToken = token
        }
    }

    suspend fun resolveToken(appCtx: Context, forceRefresh: Boolean = false): String? {
        if (!forceRefresh && !cachedWorkspaceToken.isNullOrBlank()) {
            return cachedWorkspaceToken
        }
        return when (val res = GoogleWorkspaceAuthManager.requestAuthorization(appCtx)) {
            is WorkspaceAuthResult.Authorized -> {
                cachedWorkspaceToken = res.accessToken
                res.accessToken
            }
            else -> null
        }
    }

    private suspend fun <T> withValidToken(
        appCtx: Context,
        block: suspend (String) -> T,
    ): T {
        val token = resolveToken(appCtx, forceRefresh = false)
            ?: throw IllegalStateException("Google Workspace ulanmagan. Ilovadagi Workspace bo'limidan Google ruxsatini bering.")
        return try {
            block(token)
        } catch (e: WorkspaceUnauthorizedException) {
            Log.w(TAG, "Workspace token expired; silently refreshing")
            cachedWorkspaceToken = null
            val freshToken = resolveToken(appCtx, forceRefresh = true)
                ?: throw IllegalStateException("Google Workspace ruxsati eskirgan. Ilovada Workspace bo'limidan qayta ulaning.")
            block(freshToken)
        }
    }

    fun detectExplicitWorkspaceIntent(text: String, aiPlan: AgentToolPlan): AgentToolPlan {
        val lower = text.lowercase()
        val cmd = lower.substringBefore(" ").substringBefore("@")
        val wantsCalendar = aiPlan.needsCalendar || cmd == "/rejalar" || listOf(
            "kunlik reja", "rejalarim", "rejam", "bugungi reja", "ertangi reja", "kalendar", "tadbirlar"
        ).any { it in lower }
        val wantsGmail = aiPlan.needsGmail || cmd == "/gmail" || cmd == "/pochta" || listOf(
            "gmail", "email", "pochta", "xatlarim", "habarlarim", "xabarlarim"
        ).any { it in lower }
        val wantsDrive = aiPlan.needsDriveSearch || aiPlan.needsDriveAnalysis || cmd == "/drive" || listOf(
            "drive", "drayv", "fayllarim", "fayl", "papka", "hujjat"
        ).any { it in lower }

        val calOffset = if ("erta" in lower) 1 else aiPlan.calendarDayOffset
        return aiPlan.copy(
            needsCalendar = wantsCalendar,
            calendarDayOffset = calOffset,
            needsGmail = wantsGmail,
            needsDriveSearch = wantsDrive,
            driveQuery = aiPlan.driveQuery.ifBlank { if (wantsDrive) text else "" },
        )
    }

    suspend fun handleOwnerWorkspaceRequest(
        appCtx: Context,
        telegramApi: TelegramBotApiClient,
        botToken: String,
        chatId: Long,
        replyToMessageId: Long?,
        messageThreadId: Int?,
        businessConnectionId: String?,
        senderName: String,
        chatTitle: String,
        isGroupChat: Boolean,
        userText: String,
        plan: AgentToolPlan,
        history: List<Pair<String, String>>,
        personaPrompt: String,
    ): TelegramWorkspaceOutcome {
        return try {
            val ctxParts = mutableListOf<String>()
            var sentDocsCount = 0

            if (plan.needsCalendar) {
                val events = withValidToken(appCtx) { wsToken ->
                    workspaceApi.getCalendarEvents(wsToken, dayOffset = plan.calendarDayOffset, daysSpan = 1)
                }
                ctxParts.add(formatCalendarContext(events, plan.calendarDayOffset))
            }

            if (plan.needsGmail) {
                val emails = withValidToken(appCtx) { wsToken ->
                    workspaceApi.listGmailMessages(wsToken, query = plan.gmailQuery, maxResults = 6)
                }
                ctxParts.add(formatGmailContext(emails))
            }

            if (plan.needsDriveSearch || plan.needsDriveAnalysis) {
                val query = plan.driveQuery.ifBlank { userText }
                val searchRes = withValidToken(appCtx) { wsToken ->
                    workspaceApi.smartSearchDriveWithFolders(wsToken, query, maxResults = 10)
                }
                val ranked = when {
                    searchRes.matchedFolder != null && searchRes.wantsAllFolderContents ->
                        searchRes.folderChildren.take(10)
                    searchRes.matchedItems.isNotEmpty() ->
                        aiAgent.rankDriveFilesSemantically(userText, query, searchRes.matchedItems)
                    else -> emptyList()
                }

                val filesToSend = ranked.filterNot { it.isFolder }.take(3)
                val sentNames = mutableListOf<String>()
                val failedNotes = mutableListOf<String>()

                for (file in filesToSend) {
                    try {
                        val (bytes, mime, fileName) = withValidToken(appCtx) { wsToken ->
                            workspaceApi.downloadDriveFileForLocalUse(wsToken, file)
                        }
                        if (bytes.size > MAX_TELEGRAM_SEND_BYTES) {
                            failedNotes.add("${file.name} (hajmi 35 MB dan katta: ${file.webViewLink.orEmpty()})")
                            continue
                        }
                        telegramApi.sendDocument(
                            botToken = botToken,
                            chatId = chatId,
                            fileName = fileName,
                            mimeType = mime,
                            bytes = bytes,
                            caption = "Google Drive: ${file.name}",
                            replyToMessageId = replyToMessageId,
                            messageThreadId = messageThreadId,
                            businessConnectionId = businessConnectionId,
                        )
                        sentDocsCount++
                        sentNames.add(fileName)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        Log.w(TAG, "Failed sending Drive file ${file.name} to Telegram", e)
                        failedNotes.add("${file.name} (yuborilmadi: ${e.localizedMessage ?: "xatolik"})")
                    }
                }

                ctxParts.add(
                    formatDriveContext(
                        matchedFolder = searchRes.matchedFolder,
                        matchedItems = ranked,
                        sentFileNames = sentNames,
                        failedNotes = failedNotes,
                    )
                )
            }

            val workspaceContext = ctxParts.joinToString("\n\n").ifBlank { null }
            val replyText = aiAgent.generateTelegramReply(
                senderName = senderName,
                chatTitle = chatTitle,
                isGroupChat = isGroupChat,
                incomingText = userText,
                chatHistory = history,
                botPersonaPrompt = personaPrompt,
                workspaceContext = workspaceContext,
                languageCode = "uz",
            )
            TelegramWorkspaceOutcome(replyText = replyText, sentFilesCount = sentDocsCount)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val msg = e.localizedMessage ?: "Google Workspace ma'lumotlarini olishda xatolik."
            TelegramWorkspaceOutcome(
                replyText = "Kechirasiz, Google Workspace bilan ishlashda xatolik yuz berdi: $msg",
                error = msg,
            )
        }
    }

    suspend fun buildDailyPlanBriefing(appCtx: Context): Result<String> {
        return try {
            val events = withValidToken(appCtx) { wsToken ->
                workspaceApi.getCalendarEvents(wsToken, dayOffset = 0, daysSpan = 1)
            }
            val unreadEmails = runCatching {
                withValidToken(appCtx) { wsToken ->
                    workspaceApi.listGmailMessages(wsToken, query = "is:unread", maxResults = 3)
                }
            }.getOrDefault(emptyList())

            val msg = buildString {
                appendLine("Assalomu alaykum! Bugungi kunlik rejalaringiz:")
                appendLine()
                if (events.isEmpty()) {
                    appendLine("• Bugun Google Kalendarda belgilangan rejalar yo'q.")
                } else {
                    events.forEachIndexed { idx, ev ->
                        val timePart = if (ev.allDay) {
                            ev.startDisplay
                        } else if (ev.endDisplay.isNotBlank()) {
                            "${ev.startDisplay} – ${ev.endDisplay}"
                        } else {
                            ev.startDisplay
                        }
                        append("${idx + 1}. ${ev.summary} ($timePart)")
                        if (!ev.location.isNullOrBlank()) append(" • ${ev.location}")
                        appendLine()
                    }
                }
                if (unreadEmails.isNotEmpty()) {
                    appendLine()
                    appendLine("O'qilmagan Gmail xabarlar (${unreadEmails.size} ta oxirgisi):")
                    unreadEmails.forEach { email ->
                        appendLine("• ${email.subject} — ${email.from}")
                    }
                }
            }.trim()
            Result.success(msg)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    private fun formatCalendarContext(events: List<CalendarEventItem>, dayOffset: Int): String {
        val dayLabel = when (dayOffset) {
            0 -> "Bugungi"
            1 -> "Ertangi"
            -1 -> "Kechagi"
            else -> "$dayOffset-kunlik"
        }
        if (events.isEmpty()) return "$dayLabel Google Calendar rejalari: Tadbirlar topilmadi."
        return buildString {
            appendLine("$dayLabel Google Calendar rejalari (${events.size} ta):")
            events.forEachIndexed { idx, ev ->
                appendLine("${idx + 1}. ${ev.summary} | Vaqti: ${ev.startDisplay}${if (ev.endDisplay.isNotBlank()) " - ${ev.endDisplay}" else ""} | Joy: ${ev.location ?: "-"} | Izoh: ${ev.description ?: "-"}")
            }
        }
    }

    private fun formatGmailContext(emails: List<GmailMessageItem>): String {
        if (emails.isEmpty()) return "Gmail xabarlar: Yangi yoki mos keluvchi xatlar topilmadi."
        return buildString {
            appendLine("Oxirgi Gmail xabarlari (${emails.size} ta):")
            emails.forEachIndexed { idx, email ->
                appendLine("--- Xat #${idx + 1} ---")
                appendLine("Kimdan: ${email.from}")
                appendLine("Mavzu: ${email.subject}")
                appendLine("Sana: ${email.date}")
                appendLine("Matn: ${email.body.ifBlank { email.snippet }.take(700)}")
            }
        }
    }

    private fun formatDriveContext(
        matchedFolder: DriveFileItem?,
        matchedItems: List<DriveFileItem>,
        sentFileNames: List<String>,
        failedNotes: List<String>,
    ): String = buildString {
        if (matchedFolder != null) {
            appendLine("Topilgan Google Drive papkasi: ${matchedFolder.name}")
        }
        if (matchedItems.isEmpty()) {
            appendLine("Google Drive qidiruvi: Mos fayl yoki papka topilmadi.")
        } else {
            appendLine("Topilgan Drive elementlari:")
            matchedItems.forEachIndexed { idx, f ->
                val kind = if (f.isFolder) "Papka" else "Fayl"
                appendLine("${idx + 1}. [$kind] ${f.name} ${if (!f.webViewLink.isNullOrBlank()) "(Havola: ${f.webViewLink})" else ""}")
            }
        }
        if (sentFileNames.isNotEmpty()) {
            appendLine("\nTelegram chatga fayl sifatida yuborildi: ${sentFileNames.joinToString(", ")}")
        }
        if (failedNotes.isNotEmpty()) {
            appendLine("Yuborilmagan fayllar: ${failedNotes.joinToString("; ")}")
        }
    }
}
