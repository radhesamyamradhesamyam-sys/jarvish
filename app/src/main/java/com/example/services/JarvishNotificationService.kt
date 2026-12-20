package com.example.services

import android.app.Notification
import android.app.PendingIntent
import android.app.RemoteInput
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import android.util.Log
import com.example.UshaSystemPermissions
import java.text.SimpleDateFormat
import java.util.ArrayDeque
import java.util.Date
import java.util.Locale

data class IncomingMessage(
    val key: String,
    val packageName: String,
    val appLabel: String,
    val sender: String,
    val text: String,
    val timestampMs: Long,
    val replyAction: Notification.Action? = null,
    val remoteInput: RemoteInput? = null,
) {
    val canQuickReply: Boolean
        get() = replyAction?.actionIntent != null && remoteInput != null

    val isWhatsApp: Boolean
        get() = packageName == "com.whatsapp" || packageName == "com.whatsapp.w4b"
}

data class QuickReplyResult(
    val success: Boolean,
    val message: String,
)

/**
 * NotificationListenerService for Jarvish:
 *  - Captures recent incoming WhatsApp and SMS/Messages notifications in memory.
 *  - Reads them aloud or summarizes them on demand ("mere messages padho").
 *  - Sends direct quick-replies via Notification.Action + RemoteInput without opening the app.
 */
class JarvishNotificationService : NotificationListenerService() {

    override fun onListenerConnected() {
        super.onListenerConnected()
        isConnected = true
        appContextRef = applicationContext
        // Seed any currently visible message notifications so "mere messages padho" works immediately
        runCatching {
            activeNotifications?.forEach { sbn ->
                recordNotificationIfRelevant(sbn)
            }
        }
    }

    override fun onListenerDisconnected() {
        isConnected = false
        super.onListenerDisconnected()
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        if (sbn == null) return
        appContextRef = applicationContext
        recordNotificationIfRelevant(sbn)
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification?) {
        if (sbn == null) return
        val key = sbn.key ?: return
        synchronized(lock) {
            recentMessages.removeAll { it.key == key }
        }
    }

    private fun recordNotificationIfRelevant(sbn: StatusBarNotification) {
        val pkg = sbn.packageName ?: return
        if (pkg == packageName) return

        val notification = sbn.notification ?: return
        if ((notification.flags and Notification.FLAG_GROUP_SUMMARY) != 0) return

        val isSupportedApp = pkg in SUPPORTED_PACKAGES ||
            notification.category == Notification.CATEGORY_MESSAGE
        if (!isSupportedApp) return

        val extras = notification.extras ?: return
        val rawTitle = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.trim().orEmpty()
        val rawText = (
            extras.getCharSequence(Notification.EXTRA_BIG_TEXT)
                ?: extras.getCharSequence(Notification.EXTRA_TEXT)
            )?.toString()?.trim().orEmpty()

        if (rawTitle.isBlank() || rawText.isBlank()) return
        if (isNoiseSummaryText(rawText)) return

        val appLabel = when (pkg) {
            "com.whatsapp", "com.whatsapp.w4b" -> "WhatsApp"
            else -> "SMS"
        }

        val (replyAction, remoteInput) = findQuickReplyAction(notification)
        val entry = IncomingMessage(
            key = sbn.key ?: "$pkg:${rawTitle.hashCode()}",
            packageName = pkg,
            appLabel = appLabel,
            sender = rawTitle.take(60),
            text = rawText.replace(Regex("\\s+"), " ").take(240),
            timestampMs = sbn.postTime.takeIf { it > 0L } ?: System.currentTimeMillis(),
            replyAction = replyAction,
            remoteInput = remoteInput,
        )

        synchronized(lock) {
            val isDuplicate = recentMessages.any { existing ->
                existing.packageName == entry.packageName &&
                    existing.sender.equals(entry.sender, ignoreCase = true) &&
                    existing.text == entry.text &&
                    kotlin.math.abs(existing.timestampMs - entry.timestampMs) < DEDUPE_WINDOW_MS
            }
            if (isDuplicate) {
                if (entry.canQuickReply) {
                    recentMessages.removeAll { it.key == entry.key }
                    recentMessages.addFirst(entry)
                }
                return
            }

            // Replace older notification from same sender/key so unread list stays fresh
            recentMessages.removeAll {
                it.key == entry.key &&
                    it.sender.equals(entry.sender, ignoreCase = true) &&
                    it.packageName == entry.packageName
            }
            recentMessages.addFirst(entry)
            while (recentMessages.size > MAX_STORED_MESSAGES) {
                recentMessages.removeLast()
            }
        }
    }

    private fun findQuickReplyAction(
        notification: Notification,
    ): Pair<Notification.Action?, RemoteInput?> {
        val actions = notification.actions ?: return null to null
        var fallbackAction: Notification.Action? = null
        var fallbackInput: RemoteInput? = null

        for (action in actions) {
            val inputs = action.remoteInputs ?: continue
            val input = inputs.firstOrNull { it.allowFreeFormInput } ?: inputs.firstOrNull() ?: continue
            if (action.actionIntent == null) continue
            val label = action.title?.toString()?.lowercase(Locale.ROOT).orEmpty()
            if (label.contains("reply") || label.contains("respond") || label.contains("उत्तर") || label.contains("jawab")) {
                return action to input
            }
            if (fallbackAction == null) {
                fallbackAction = action
                fallbackInput = input
            }
        }
        return fallbackAction to fallbackInput
    }

    private fun isNoiseSummaryText(text: String): Boolean {
        val lower = text.lowercase(Locale.ROOT)
        return lower == "checking for new messages" ||
            lower == "whatsapp web is currently active" ||
            lower.matches(Regex("^\\d+\\s+new messages?$")) ||
            lower.matches(Regex("^\\d+\\s+messages? from \\d+ chats?$"))
    }

    companion object {
        private const val TAG = "JarvishNotifService"
        private const val MAX_STORED_MESSAGES = 12
        private const val DEDUPE_WINDOW_MS = 15_000L

        private val SUPPORTED_PACKAGES = setOf(
            "com.whatsapp",
            "com.whatsapp.w4b",
            "com.google.android.apps.messaging",
            "com.android.mms",
            "com.samsung.android.messaging",
            "com.android.messaging",
        )

        private val lock = Any()
        private val recentMessages = ArrayDeque<IncomingMessage>()

        @Volatile
        var isConnected: Boolean = false
            private set

        @Volatile
        private var appContextRef: Context? = null

        fun hasNotificationAccess(context: Context): Boolean =
            isConnected || UshaSystemPermissions.isNotificationListenerEnabled(context)

        fun getRecentMessages(
            maxCount: Int = 5,
            whatsAppOnly: Boolean = false,
            smsOnly: Boolean = false,
        ): List<IncomingMessage> {
            synchronized(lock) {
                return recentMessages
                    .asSequence()
                    .filter { msg ->
                        when {
                            whatsAppOnly -> msg.isWhatsApp
                            smsOnly -> !msg.isWhatsApp
                            else -> true
                        }
                    }
                    .take(maxCount)
                    .toList()
            }
        }

        fun getUnreadCount(): Int = synchronized(lock) { recentMessages.size }

        fun readMessagesReply(
            context: Context,
            preferHindi: Boolean,
            voiceMode: Boolean,
            whatsAppOnly: Boolean = false,
            smsOnly: Boolean = false,
        ): String {
            if (!hasNotificationAccess(context)) {
                UshaSystemPermissions.openNotificationListenerSettings(context)
                return if (preferHindi) {
                    "सर, WhatsApp और SMS पढ़ने के लिए Notification Access चालू कीजिए। मैंने सेटिंग्स खोल दी है।"
                } else {
                    "Sir, WhatsApp aur SMS padhne ke liye Notification Access on kijiye. Maine settings khol di hai."
                }
            }

            val messages = getRecentMessages(
                maxCount = if (voiceMode) 2 else 5,
                whatsAppOnly = whatsAppOnly,
                smsOnly = smsOnly,
            )
            if (messages.isEmpty()) {
                return when {
                    whatsAppOnly -> "Sir, abhi koi naya WhatsApp message nahi aaya hai."
                    smsOnly -> "Sir, abhi koi naya SMS nahi aaya hai."
                    else -> "Sir, abhi koi naya WhatsApp ya SMS message nahi hai."
                }
            }

            return if (voiceMode) {
                val first = messages.first()
                val snippet = first.text.take(70)
                val extra = if (messages.size > 1) " Aur ${messages.size - 1} aur message hai." else ""
                "Sir, ${first.appLabel} par ${first.sender} ka message hai: $snippet.$extra"
            } else {
                val timeFmt = SimpleDateFormat("h:mm a", Locale.getDefault())
                buildString {
                    append("Sir, aapke recent messages:\n")
                    messages.forEach { msg ->
                        val time = timeFmt.format(Date(msg.timestampMs))
                        val replyHint = if (msg.canQuickReply) " [quick-reply ready]" else ""
                        append("• ${msg.appLabel} · ${msg.sender} ($time): ${msg.text}$replyHint\n")
                    }
                    append("\nReply bhejne ke liye kahiye: \"reply [aapka jawab]\"")
                }.trim()
            }
        }

        fun replyToMessage(
            context: Context,
            replyText: String,
            targetSender: String? = null,
        ): QuickReplyResult {
            val cleanReply = replyText.trim()
            if (cleanReply.isEmpty()) {
                return QuickReplyResult(false, "Sir, reply mein kya bhejna hai?")
            }
            if (!hasNotificationAccess(context)) {
                UshaSystemPermissions.openNotificationListenerSettings(context)
                return QuickReplyResult(
                    false,
                    "Sir, quick-reply ke liye Notification Access enable kijiye. Maine settings khol di hai.",
                )
            }

            val target: IncomingMessage? = synchronized(lock) {
                val candidates = recentMessages.filter { it.canQuickReply }
                if (!targetSender.isNullOrBlank()) {
                    val needle = targetSender.trim().lowercase(Locale.ROOT)
                    candidates.firstOrNull { it.sender.lowercase(Locale.ROOT).contains(needle) }
                } else {
                    candidates.firstOrNull()
                }
            }

            if (target == null) {
                val who = if (!targetSender.isNullOrBlank()) " from $targetSender" else ""
                return QuickReplyResult(
                    false,
                    "Sir, abhi koi quick-reply wala message$who nahi mila.",
                )
            }

            val action = target.replyAction ?: return QuickReplyResult(false, "Sir, is message par direct reply available nahi hai.")
            val remoteInput = target.remoteInput ?: return QuickReplyResult(false, "Sir, is message par direct reply available nahi hai.")
            val pendingIntent: PendingIntent = action.actionIntent
                ?: return QuickReplyResult(false, "Sir, reply action expire ho gaya hai.")

            val sendIntent = Intent()
            val bundle = Bundle().apply {
                putCharSequence(remoteInput.resultKey, cleanReply)
            }
            RemoteInput.addResultsToIntent(arrayOf(remoteInput), sendIntent, bundle)

            return try {
                pendingIntent.send(appContextRef ?: context.applicationContext, 0, sendIntent)
                QuickReplyResult(
                    success = true,
                    message = "Ji Sir, ${target.sender} ko ${target.appLabel} par reply bhej diya: \"$cleanReply\"",
                )
            } catch (e: PendingIntent.CanceledException) {
                Log.w(TAG, "Quick-reply PendingIntent canceled", e)
                QuickReplyResult(
                    success = false,
                    message = "Sir, ${target.sender} ka notification expire ho gaya, reply nahi gaya.",
                )
            } catch (t: Throwable) {
                Log.w(TAG, "Quick-reply failed", t)
                QuickReplyResult(
                    success = false,
                    message = "Sir, reply bhejne mein issue aaya. Kripya dubara koshish karein.",
                )
            }
        }
    }
}
