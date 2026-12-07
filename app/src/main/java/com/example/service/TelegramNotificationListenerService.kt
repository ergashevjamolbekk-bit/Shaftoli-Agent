package com.example.service

import android.app.Notification
import android.app.RemoteInput
import android.content.Intent
import android.os.Bundle
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import android.util.Log
import androidx.core.app.NotificationCompat
import com.example.core.TelegramBotController
import com.example.core.configureAppCheck
import java.util.Collections

class TelegramNotificationListenerService : NotificationListenerService() {

    companion object {
        private const val TAG = "TelegramNotifListener"
        private val TELEGRAM_PACKAGES = setOf(
            "org.telegram.messenger",
            "org.telegram.messenger.web",
            "org.telegram.messenger.beta",
            "org.thunderdog.challegram",
            "org.telegram.plus",
            "uz.unnarsx.cherrygram",
            "tw.nekomimi.nekogram",
            "nekox.messenger",
            "com.iMe.android",
        )
    }

    private val seenNotificationKeys: MutableSet<String> = Collections.synchronizedSet(
        object : LinkedHashMap<String, Boolean>(300, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Boolean>?): Boolean = size > 300
        }.keys
    )

    override fun onCreate() {
        super.onCreate()
        configureAppCheck(applicationContext, null)
        TelegramBotController.init(applicationContext)
    }

    override fun onListenerConnected() {
        super.onListenerConnected()
        Log.d(TAG, "TelegramNotificationListenerService connected")
        configureAppCheck(applicationContext, null)
        TelegramBotController.setNotificationListenerConnected(applicationContext, true)
    }

    override fun onListenerDisconnected() {
        TelegramBotController.setNotificationListenerConnected(applicationContext, false)
        super.onListenerDisconnected()
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        if (sbn == null) return
        val pkg = sbn.packageName ?: return
        val isTelegramPkg = pkg in TELEGRAM_PACKAGES || pkg.startsWith("org.telegram.")
        if (!isTelegramPkg) return

        val notification = sbn.notification ?: return
        if (sbn.isOngoing) return
        if ((notification.flags and Notification.FLAG_ONGOING_EVENT) != 0) return
        if ((notification.flags and Notification.FLAG_GROUP_SUMMARY) != 0) return

        // Ignore stale notifications older than 90 seconds (e.g. backlog when permission is first enabled).
        if (System.currentTimeMillis() - sbn.postTime > 90_000L) return

        val replyAction = findReplyAction(notification) ?: return
        val remoteInput = replyAction.remoteInputs?.firstOrNull() ?: return
        val actionIntent = replyAction.actionIntent ?: return

        val extracted = extractIncomingMessage(notification, sbn.key) ?: return
        if (extracted.isOwnMessage || extracted.messageText.isBlank()) return

        val dedupKey = "$pkg|${sbn.key}|${extracted.timestampMs}|${extracted.messageText.hashCode()}"
        if (!seenNotificationKeys.add(dedupKey)) return

        val chatKey = "tg_personal_${pkg}_${extracted.chatTitle.lowercase().hashCode()}"

        TelegramBotController.handlePersonalTelegramNotification(
            context = applicationContext,
            chatKey = chatKey,
            chatTitle = extracted.chatTitle,
            senderName = extracted.senderName,
            messageText = extracted.messageText,
            isGroupChat = extracted.isGroupChat,
            timestampMs = extracted.timestampMs,
            sendReplyBlock = { replyText ->
                runCatching {
                    val replyIntent = Intent()
                    val bundle = Bundle().apply {
                        putCharSequence(remoteInput.resultKey, replyText)
                    }
                    RemoteInput.addResultsToIntent(arrayOf(remoteInput), replyIntent, bundle)
                    actionIntent.send(applicationContext, 0, replyIntent)
                }
            },
        )
    }

    private fun findReplyAction(notification: Notification): Notification.Action? {
        val actions = notification.actions ?: return null
        return actions.firstOrNull { action ->
            action.actionIntent != null && !action.remoteInputs.isNullOrEmpty()
        }
    }

    private data class ExtractedTelegramMessage(
        val chatTitle: String,
        val senderName: String,
        val messageText: String,
        val isGroupChat: Boolean,
        val timestampMs: Long,
        val isOwnMessage: Boolean,
    )

    private fun extractIncomingMessage(
        notification: Notification,
        sbnKey: String,
    ): ExtractedTelegramMessage? {
        val style = NotificationCompat.MessagingStyle.extractMessagingStyleFromNotification(notification)
        if (style != null && style.messages.isNotEmpty()) {
            val lastMsg = style.messages.last()
            val text = lastMsg.text?.toString()?.trim().orEmpty()
            if (text.isBlank()) return null

            val selfUserKey = style.user?.key
            val selfUserName = style.user?.name?.toString()?.trim()
            val msgPersonKey = lastMsg.person?.key
            val msgPersonName = lastMsg.person?.name?.toString()?.trim().orEmpty()
            val isSelf = (selfUserKey != null && msgPersonKey == selfUserKey) ||
                (selfUserName != null && msgPersonName == selfUserName) ||
                msgPersonName.equals("You", ignoreCase = true) ||
                msgPersonName.equals("Siz", ignoreCase = true)

            val convTitle = style.conversationTitle?.toString()?.trim()
            val isGroup = style.isGroupConversation || (!convTitle.isNullOrBlank() && msgPersonName.isNotBlank() && convTitle != msgPersonName)
            val chatTitle = convTitle?.takeIf { it.isNotBlank() }
                ?: msgPersonName.ifBlank { "Telegram foydalanuvchi" }
            val senderName = msgPersonName.ifBlank { chatTitle }

            return ExtractedTelegramMessage(
                chatTitle = chatTitle,
                senderName = senderName,
                messageText = text,
                isGroupChat = isGroup,
                timestampMs = if (lastMsg.timestamp > 0L) lastMsg.timestamp else notification.`when`.takeIf { it > 0L } ?: System.currentTimeMillis(),
                isOwnMessage = isSelf,
            )
        }

        val extras = notification.extras ?: return null
        val rawTitle = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.trim().orEmpty()
        val rawText = (extras.getCharSequence(Notification.EXTRA_BIG_TEXT)
            ?: extras.getCharSequence(Notification.EXTRA_TEXT))?.toString()?.trim().orEmpty()
        if (rawText.isBlank()) return null

        val cleanTitle = rawTitle.ifBlank { "Telegram ($sbnKey)" }
        val colonSplit = cleanTitle.indexOf(": ")
        val isGroup = colonSplit > 0
        val chatTitle = if (isGroup) cleanTitle.substring(0, colonSplit).trim() else cleanTitle
        val senderName = if (isGroup) cleanTitle.substring(colonSplit + 2).trim().ifBlank { chatTitle } else chatTitle

        return ExtractedTelegramMessage(
            chatTitle = chatTitle,
            senderName = senderName,
            messageText = rawText,
            isGroupChat = isGroup,
            timestampMs = notification.`when`.takeIf { it > 0L } ?: System.currentTimeMillis(),
            isOwnMessage = false,
        )
    }
}
