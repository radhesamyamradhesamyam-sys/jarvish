package com.example.ai

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import com.example.services.JarvishNotificationService
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Generates the "Good morning Jarvish" / "Daily report" briefing summary using
 * real device time, date, battery level, unread WhatsApp/SMS notifications, and saved notes.
 */
class JarvishDailyBriefing(
    private val context: Context,
    private val smartBrain: JarvishSmartBrain,
) {
    private val appContext = context.applicationContext

    fun isBriefingCommand(lowerInput: String): Boolean {
        val clean = lowerInput.trim()
        return clean.contains("good morning jarvish") ||
            clean.contains("good morning jarvis") ||
            clean == "good morning" ||
            clean.contains("daily report") ||
            clean.contains("daily briefing") ||
            clean.contains("morning briefing") ||
            clean.contains("morning report") ||
            clean.contains("aaj ki report") ||
            clean.contains("subah ki report") ||
            clean.contains("brief me") ||
            clean == "briefing" ||
            clean.contains("गुड मॉर्निंग") ||
            clean.contains("डेली रिपोर्ट")
    }

    fun buildBriefing(voiceMode: Boolean): String {
        val now = Date()
        val timeStr = SimpleDateFormat("h:mm a", Locale.getDefault()).format(now)
        val dateStr = SimpleDateFormat("EEEE, d MMMM yyyy", Locale.getDefault()).format(now)
        val (batteryPct, isCharging) = readBatteryState()
        val notes = smartBrain.getSavedNotes(limit = 4)
        val unreadCount = if (JarvishNotificationService.hasNotificationAccess(appContext)) {
            JarvishNotificationService.getUnreadCount()
        } else {
            -1
        }

        val batteryText = if (batteryPct >= 0) {
            if (isCharging) "$batteryPct% (charging)" else "$batteryPct%"
        } else {
            "unavailable"
        }

        return if (voiceMode) {
            buildString {
                append("Good morning Sir. Abhi $timeStr hai, $dateStr. ")
                if (batteryPct >= 0) {
                    append("Battery $batteryPct% hai. ")
                }
                if (unreadCount > 0) {
                    append("$unreadCount naye message waiting hain. ")
                }
                if (notes.isNotEmpty()) {
                    append("Saved note: ${notes.first().text.take(60)}.")
                } else {
                    append("Abhi koi saved note nahi hai.")
                }
            }.trim()
        } else {
            buildString {
                append("Good morning Sir, aapki Daily Briefing:\n")
                append("• Time: $timeStr\n")
                append("• Date: $dateStr\n")
                append("• Battery: $batteryText\n")
                if (unreadCount > 0) {
                    append("• Messages: $unreadCount unread notification(s)\n")
                } else if (unreadCount == 0) {
                    append("• Messages: Koi naya message nahi hai\n")
                }
                if (notes.isNotEmpty()) {
                    append("• Saved Notes (${notes.size}):\n")
                    notes.forEach { note ->
                        append("  - ${note.text}\n")
                    }
                } else {
                    append("• Saved Notes: Koi saved note nahi hai (clipboard ya \"note save karo ...\" se add karein)\n")
                }
            }.trim()
        }
    }

    private fun readBatteryState(): Pair<Int, Boolean> {
        return runCatching {
            val statusIntent = appContext.registerReceiver(
                null,
                IntentFilter(Intent.ACTION_BATTERY_CHANGED),
            )
            val level = statusIntent?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
            val scale = statusIntent?.getIntExtra(BatteryManager.EXTRA_SCALE, -1) ?: -1
            val status = statusIntent?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
            val charging = status == BatteryManager.BATTERY_STATUS_CHARGING ||
                status == BatteryManager.BATTERY_STATUS_FULL
            val pct = if (level >= 0 && scale > 0) (level * 100) / scale else -1
            pct to charging
        }.getOrDefault(-1 to false)
    }
}
