package com.example.automation

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioManager
import android.net.Uri
import android.os.Build
import android.provider.AlarmClock
import android.provider.ContactsContract
import android.provider.Settings
import android.util.Log
import androidx.core.content.ContextCompat
import com.example.services.JarvishServiceBridge
import java.util.Locale
import kotlin.math.roundToInt

data class DailyActionOutcome(
    val handled: Boolean,
    val executed: Boolean = false,
    val replyText: String = "",
    val topic: String? = null,
    val needsContactsPermission: Boolean = false,
)

/**
 * Handles Jarvish's practical daily-use device actions:
 *  1. Direct Contacts lookup (`ContactsContract`) -> Dialer (`ACTION_DIAL`) & WhatsApp message launch.
 *  2. Native Alarm & Timer control (`AlarmClock.ACTION_SET_ALARM` & `ACTION_SET_TIMER`).
 *  3. Hardware Volume (`AudioManager`) & Screen Brightness control (window brightness + optional system write).
 */
class JarvishDailyActionsHelper(context: Context) {

    private val appContext = context.applicationContext
    private val audioManager = appContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager

    fun tryHandleCommand(rawInput: String): DailyActionOutcome {
        val trimmed = rawInput.trim()
        if (trimmed.isEmpty()) return DailyActionOutcome(handled = false)

        // 1. WhatsApp message command ("message rahul on whatsapp hello", "whatsapp mom hi")
        tryHandleWhatsApp(trimmed)?.let { return it }

        // 2. Direct call command ("call mom", "rahul ko call karo")
        tryHandleCall(trimmed)?.let { return it }

        // 3. Alarm & Timer commands
        tryHandleAlarm(trimmed)?.let { return it }
        tryHandleTimer(trimmed)?.let { return it }

        // 4. Hardware Volume & Screen Brightness
        tryHandleVolume(trimmed)?.let { return it }
        tryHandleBrightness(trimmed)?.let { return it }

        return DailyActionOutcome(handled = false)
    }

    // --- 1. Contacts Call & WhatsApp ---

    private fun tryHandleCall(input: String): DailyActionOutcome? {
        val lower = input.lowercase(Locale.ROOT).trim()
        val targetName = when {
            lower.startsWith("call ") -> input.substring(5).trim()
            lower.startsWith("dial ") -> input.substring(5).trim()
            lower.startsWith("phone ") && !lower.contains("settings") -> input.substring(6).trim()
            lower.endsWith(" ko call karo") -> input.dropLast(13).trim()
            lower.endsWith(" ko phone karo") -> input.dropLast(14).trim()
            lower.endsWith(" call karo") -> input.dropLast(10).trim()
            else -> return null
        }.trim()

        if (targetName.isBlank()) return null

        // If the user literally dictated a phone number, dial directly without contacts permission
        val digitsOnly = targetName.filter { it.isDigit() || it == '+' }
        if (digitsOnly.count { it.isDigit() } >= 6 && targetName.all { it.isDigit() || it == '+' || it == ' ' || it == '-' }) {
            val ok = launchDialer(digitsOnly)
            return DailyActionOutcome(
                handled = true,
                executed = ok,
                replyText = if (ok) "Ji Sir, $digitsOnly par call laga raha hoon." else "Sir, dialer open nahi hua.",
                topic = digitsOnly,
            )
        }

        if (!hasContactsPermission()) {
            JarvishServiceBridge.onContactsPermissionRequested?.invoke()
            return DailyActionOutcome(
                handled = true,
                executed = false,
                needsContactsPermission = true,
                replyText = "Sir, contact dhoondhne ke liye Contacts permission allow kijiye.",
                topic = targetName,
            )
        }

        val contact = findContactByName(targetName)
            ?: return DailyActionOutcome(
                handled = true,
                executed = false,
                replyText = "Sir, '$targetName' contacts mein nahi mila.",
                topic = targetName,
            )

        val ok = launchDialer(contact.second)
        return DailyActionOutcome(
            handled = true,
            executed = ok,
            replyText = if (ok) {
                "Ji Sir, ${contact.first} ko call laga raha hoon."
            } else {
                "Sir, call launch nahi ho payi."
            },
            topic = contact.first,
        )
    }

    private fun tryHandleWhatsApp(input: String): DailyActionOutcome? {
        val lower = input.lowercase(Locale.ROOT)
        if (!lower.contains("whatsapp")) return null

        // Match English & Hinglish patterns cleanly
        val parsed = WHATSAPP_MSG_REGEX.find(input)?.let { m ->
            m.groupValues[1].trim() to m.groupValues[2].trim()
        } ?: WHATSAPP_SEND_TO_REGEX.find(input)?.let { m ->
            m.groupValues[1].trim() to m.groupValues[2].trim()
        } ?: WHATSAPP_HINDI_REGEX.find(input)?.let { m ->
            m.groupValues[1].trim() to m.groupValues[2].trim()
        } ?: WHATSAPP_SHORT_REGEX.find(input)?.let { m ->
            val rest = m.groupValues[1].trim()
            val firstWord = rest.substringBefore(' ').trim()
            val msg = rest.substringAfter(' ', missingDelimiterValue = "").trim()
            firstWord to msg
        } ?: return null

        val contactName = parsed.first.trim()
        val message = parsed.second.trim()
        if (contactName.isBlank()) return null

        if (!hasContactsPermission()) {
            JarvishServiceBridge.onContactsPermissionRequested?.invoke()
            return DailyActionOutcome(
                handled = true,
                executed = false,
                needsContactsPermission = true,
                replyText = "Sir, WhatsApp bhejne ke liye Contacts permission allow kijiye.",
                topic = contactName,
            )
        }

        val contact = findContactByName(contactName)
            ?: return DailyActionOutcome(
                handled = true,
                executed = false,
                replyText = "Sir, '$contactName' contacts mein nahi mila.",
                topic = contactName,
            )

        val ok = launchWhatsApp(contact.second, message)
        return DailyActionOutcome(
            handled = true,
            executed = ok,
            replyText = if (ok) {
                "Ji Sir, ${contact.first} ko WhatsApp message khol raha hoon."
            } else {
                "Sir, WhatsApp launch nahi ho paya."
            },
            topic = contact.first,
        )
    }

    private fun hasContactsPermission(): Boolean = try {
        ContextCompat.checkSelfPermission(
            appContext,
            Manifest.permission.READ_CONTACTS,
        ) == PackageManager.PERMISSION_GRANTED
    } catch (_: Throwable) {
        false
    }

    private fun findContactByName(rawQuery: String): Pair<String, String>? {
        val query = rawQuery.trim().lowercase(Locale.ROOT)
        if (query.isEmpty()) return null

        var bestName: String? = null
        var bestPhone: String? = null
        var bestScore = 0

        val projection = arrayOf(
            ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
            ContactsContract.CommonDataKinds.Phone.NUMBER,
        )
        runCatching {
            appContext.contentResolver.query(
                ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
                projection,
                null,
                null,
                null,
            )?.use { cursor ->
                val nameIdx = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME)
                val phoneIdx = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.NUMBER)
                while (cursor.moveToNext()) {
                    val name = cursor.getString(nameIdx)?.trim().orEmpty()
                    val phone = cursor.getString(phoneIdx)?.trim().orEmpty()
                    if (name.isEmpty() || phone.isEmpty()) continue
                    val lowerName = name.lowercase(Locale.ROOT)
                    val score = when {
                        lowerName == query -> 100
                        lowerName.startsWith(query) -> 85
                        lowerName.contains(query) -> 70
                        query.contains(lowerName) && lowerName.length >= 3 -> 60
                        else -> 0
                    }
                    if (score > bestScore) {
                        bestScore = score
                        bestName = name
                        bestPhone = phone
                        if (score == 100) break
                    }
                }
            }
        }.onFailure { err ->
            Log.w(TAG, "ContactsContract lookup failed", err)
        }

        return if (bestName != null && bestPhone != null && bestScore >= 60) {
            bestName!! to bestPhone!!
        } else {
            null
        }
    }

    private fun launchDialer(phoneNumber: String): Boolean = runCatching {
        val intent = Intent(Intent.ACTION_DIAL, Uri.parse("tel:${Uri.encode(phoneNumber)}")).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        appContext.startActivity(intent)
        true
    }.getOrDefault(false)

    private fun launchWhatsApp(rawPhone: String, message: String): Boolean {
        val digitsOnly = rawPhone.filter { it.isDigit() }
        if (digitsOnly.isEmpty()) return false
        val e164 = when {
            digitsOnly.length == 10 -> "91$digitsOnly"
            else -> digitsOnly
        }
        val uri = Uri.parse("https://api.whatsapp.com/send?phone=$e164&text=${Uri.encode(message)}")
        val targeted = Intent(Intent.ACTION_VIEW, uri).apply {
            setPackage("com.whatsapp")
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return runCatching {
            appContext.startActivity(targeted)
            true
        }.getOrElse {
            runCatching {
                val fallback = Intent(Intent.ACTION_VIEW, uri).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                appContext.startActivity(fallback)
                true
            }.getOrDefault(false)
        }
    }

    // --- 2. Native Alarm & Timer Control ---

    private fun tryHandleAlarm(input: String): DailyActionOutcome? {
        val lower = input.lowercase(Locale.ROOT)
        if (!lower.contains("alarm") && !lower.contains("अलार्म")) return null

        val match = TIME_REGEX.find(lower) ?: return null
        var hour = match.groupValues[1].toIntOrNull() ?: return null
        val minute = match.groupValues[2].toIntOrNull() ?: 0
        val mer = match.groupValues[3].lowercase(Locale.ROOT)

        when {
            mer == "pm" && hour in 1..11 -> hour += 12
            mer == "am" && hour == 12 -> hour = 0
            mer.isBlank() && (lower.contains("shaam") || lower.contains("sham") || lower.contains("evening") ||
                lower.contains("raat") || lower.contains("night") || lower.contains("dopahar")) && hour in 1..11 ->
                hour += 12
        }

        if (hour !in 0..23 || minute !in 0..59) return null

        val intent = Intent(AlarmClock.ACTION_SET_ALARM).apply {
            putExtra(AlarmClock.EXTRA_HOUR, hour)
            putExtra(AlarmClock.EXTRA_MINUTES, minute)
            putExtra(AlarmClock.EXTRA_MESSAGE, "Jarvish Alarm")
            putExtra(AlarmClock.EXTRA_SKIP_UI, false)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        val ok = runCatching { appContext.startActivity(intent); true }.getOrDefault(false)
        val formatted = format12Hour(hour, minute)
        return DailyActionOutcome(
            handled = true,
            executed = ok,
            replyText = if (ok) "Ji Sir, $formatted ka alarm set kar raha hoon." else "Sir, Clock app unavailable hai.",
            topic = "Alarm $formatted",
        )
    }

    private fun tryHandleTimer(input: String): DailyActionOutcome? {
        val lower = input.lowercase(Locale.ROOT)
        if (!lower.contains("timer") && !lower.contains("टाइमर")) return null

        val match = TIMER_DURATION_REGEX.find(lower) ?: return null
        val value = match.groupValues[1].toIntOrNull() ?: return null
        val unit = match.groupValues[2].lowercase(Locale.ROOT)
        if (value <= 0) return null

        val (seconds, label) = when {
            unit.startsWith("h") || unit.startsWith("ghant") -> (value * 3600) to "$value hour"
            unit.startsWith("s") -> value to "$value second"
            else -> (value * 60) to "$value minute"
        }

        val intent = Intent(AlarmClock.ACTION_SET_TIMER).apply {
            putExtra(AlarmClock.EXTRA_LENGTH, seconds)
            putExtra(AlarmClock.EXTRA_MESSAGE, "Jarvish Timer")
            putExtra(AlarmClock.EXTRA_SKIP_UI, false)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        val ok = runCatching { appContext.startActivity(intent); true }.getOrDefault(false)
        return DailyActionOutcome(
            handled = true,
            executed = ok,
            replyText = if (ok) "Ji Sir, $label timer set kar diya." else "Sir, timer set nahi ho paya.",
            topic = "$label timer",
        )
    }

    // --- 3. Hardware Volume & Brightness Control ---

    private fun tryHandleVolume(input: String): DailyActionOutcome? {
        val lower = input.lowercase(Locale.ROOT)
        val mentionsVolume = lower.contains("volume") || lower.contains("awaaz") || lower.contains("awaz") ||
            lower.contains("sound") || lower == "mute" || lower == "unmute" || lower == "silent"
        if (!mentionsVolume) return null
        val am = audioManager ?: return null

        val isRing = lower.contains("ring") || lower.contains("call")
        val stream = if (isRing) AudioManager.STREAM_RING else AudioManager.STREAM_MUSIC
        val streamLabel = if (isRing) "Ringtone" else "Media"
        val maxVol = am.getStreamMaxVolume(stream).coerceAtLeast(1)

        val percent = PERCENT_REGEX.find(lower)?.groupValues?.getOrNull(1)?.toIntOrNull()
        return runCatching {
            when {
                percent != null -> {
                    val clamped = percent.coerceIn(0, 100)
                    val target = ((clamped / 100f) * maxVol).roundToInt().coerceIn(0, maxVol)
                    am.setStreamVolume(stream, target, AudioManager.FLAG_SHOW_UI)
                    DailyActionOutcome(true, true, "Ji Sir, $streamLabel volume $clamped% kar diya.", "Volume")
                }
                lower.contains("unmute") -> {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                        am.adjustStreamVolume(stream, AudioManager.ADJUST_UNMUTE, AudioManager.FLAG_SHOW_UI)
                    } else {
                        am.setStreamVolume(stream, (maxVol * 0.6f).roundToInt(), AudioManager.FLAG_SHOW_UI)
                    }
                    DailyActionOutcome(true, true, "Ji Sir, $streamLabel unmute kar diya.", "Volume")
                }
                lower.contains("mute") || lower.contains("silent") || lower.contains("band") || lower.contains("zero") -> {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                        am.adjustStreamVolume(stream, AudioManager.ADJUST_MUTE, AudioManager.FLAG_SHOW_UI)
                    } else {
                        am.setStreamVolume(stream, 0, AudioManager.FLAG_SHOW_UI)
                    }
                    DailyActionOutcome(true, true, "Ji Sir, $streamLabel mute kar diya.", "Volume")
                }
                lower.contains("full") || lower.contains("max") -> {
                    am.setStreamVolume(stream, maxVol, AudioManager.FLAG_SHOW_UI)
                    DailyActionOutcome(true, true, "Ji Sir, $streamLabel volume full kar diya.", "Volume")
                }
                lower.contains("up") || lower.contains("badha") || lower.contains("increase") || lower.contains("zyada") || lower.contains("high") -> {
                    am.adjustStreamVolume(stream, AudioManager.ADJUST_RAISE, AudioManager.FLAG_SHOW_UI)
                    DailyActionOutcome(true, true, "Ji Sir, $streamLabel volume badha diya.", "Volume")
                }
                lower.contains("down") || lower.contains("kam") || lower.contains("decrease") || lower.contains("low") -> {
                    am.adjustStreamVolume(stream, AudioManager.ADJUST_LOWER, AudioManager.FLAG_SHOW_UI)
                    DailyActionOutcome(true, true, "Ji Sir, $streamLabel volume kam kar diya.", "Volume")
                }
                else -> null
            }
        }.getOrNull()
    }

    private fun tryHandleBrightness(input: String): DailyActionOutcome? {
        val lower = input.lowercase(Locale.ROOT)
        if (!lower.contains("brightness") && !lower.contains("roshni") && !lower.contains("light")) {
            return null
        }
        // Ignore torch commands ("torch on", "light chalu karo")
        if (lower.contains("torch") || lower.contains("flash") || lower.contains("chalu") || lower.contains("band")) {
            return null
        }

        val currentFraction = (JarvishServiceBridge.requestedBrightness.value ?: readSystemBrightnessFraction())
            .coerceIn(0.05f, 1.0f)
        val percent = PERCENT_REGEX.find(lower)?.groupValues?.getOrNull(1)?.toIntOrNull()

        val nextFraction = when {
            percent != null -> (percent.coerceIn(5, 100) / 100f)
            lower.contains("full") || lower.contains("max") || lower.contains("100") -> 1.0f
            lower.contains("low") || lower.contains("min") || lower.contains("dim") -> 0.15f
            lower.contains("up") || lower.contains("badha") || lower.contains("increase") || lower.contains("zyada") ->
                (currentFraction + 0.25f).coerceAtMost(1.0f)
            lower.contains("down") || lower.contains("kam") || lower.contains("decrease") ->
                (currentFraction - 0.25f).coerceAtLeast(0.10f)
            else -> return null
        }

        JarvishServiceBridge.setRequestedBrightness(nextFraction)
        val wroteSystem = tryWriteSystemBrightness(nextFraction)
        val pct = (nextFraction * 100).roundToInt()
        val msg = if (wroteSystem) {
            "Ji Sir, brightness $pct% set kar di."
        } else {
            "Ji Sir, screen brightness $pct% adjust kar di."
        }
        return DailyActionOutcome(true, true, msg, "Brightness")
    }

    private fun readSystemBrightnessFraction(): Float = runCatching {
        val value = Settings.System.getInt(appContext.contentResolver, Settings.System.SCREEN_BRIGHTNESS)
        (value / 255f).coerceIn(0.05f, 1.0f)
    }.getOrDefault(0.55f)

    private fun tryWriteSystemBrightness(fraction: Float): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && !Settings.System.canWrite(appContext)) {
            return false
        }
        return runCatching {
            val val255 = (fraction * 255f).roundToInt().coerceIn(10, 255)
            Settings.System.putInt(
                appContext.contentResolver,
                Settings.System.SCREEN_BRIGHTNESS_MODE,
                Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL,
            )
            Settings.System.putInt(
                appContext.contentResolver,
                Settings.System.SCREEN_BRIGHTNESS,
                val255,
            )
            true
        }.getOrDefault(false)
    }

    private fun format12Hour(hour24: Int, minute: Int): String {
        val amPm = if (hour24 >= 12) "PM" else "AM"
        val h12 = when {
            hour24 == 0 -> 12
            hour24 > 12 -> hour24 - 12
            else -> hour24
        }
        return if (minute == 0) "$h12 $amPm" else "$h12:${minute.toString().padStart(2, '0')} $amPm"
    }

    companion object {
        private const val TAG = "JarvishDailyActions"

        private val WHATSAPP_MSG_REGEX = Regex(
            "(?:message|msg|text)\\s+(.+?)\\s+on\\s+whatsapp\\s+(.+)",
            RegexOption.IGNORE_CASE,
        )
        private val WHATSAPP_SEND_TO_REGEX = Regex(
            "(?:send\\s+)?whatsapp\\s+(?:message\\s+)?to\\s+(.+?)\\s+(?:saying\\s+|that\\s+)?(.+)",
            RegexOption.IGNORE_CASE,
        )
        private val WHATSAPP_HINDI_REGEX = Regex(
            "(.+?)\\s+ko\\s+whatsapp\\s+(?:par|pe)?\\s*(?:message\\s+)?(.+?)(?:\\s+bhejo)?$",
            RegexOption.IGNORE_CASE,
        )
        private val WHATSAPP_SHORT_REGEX = Regex(
            "whatsapp\\s+(.+)",
            RegexOption.IGNORE_CASE,
        )
        private val TIME_REGEX = Regex("(\\d{1,2})(?::(\\d{2}))?\\s*(am|pm)?", RegexOption.IGNORE_CASE)
        private val TIMER_DURATION_REGEX = Regex(
            "(\\d{1,3})\\s*(seconds?|secs?|minutes?|mins?|hours?|hrs?|ghante?|ghanta)",
            RegexOption.IGNORE_CASE,
        )
        private val PERCENT_REGEX = Regex("(\\d{1,3})\\s*(?:%|percent|pratishat)?")
    }
}
