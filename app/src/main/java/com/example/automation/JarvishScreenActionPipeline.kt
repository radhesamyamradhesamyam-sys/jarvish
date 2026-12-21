package com.example.automation

import android.content.Context
import android.util.Log
import com.example.security.JarvishBiometricVault
import com.example.services.JarvishAccessibilityService
import com.example.services.JarvishMultiTouchMapper
import com.example.services.JarvishNotificationService
import com.example.services.JarvishNotifier
import com.example.services.MultiTouchRunResult
import com.example.services.QuickReplyResult

/**
 * Unified, crash-guarded external app, screen automation, macro, daily-actions,
 * notification-reader, and security-vault pipeline connecting:
 *  - [JarvishAppAndBuildHelper] (`PackageManager` fuzzy app launching)
 *  - [JarvishAccessibilityService] (screen reading, link copy/open, text click, input typing, scroll, nav)
 *  - [JarvishMacroEngine] (voice-trained chained multi-step macros)
 *  - [JarvishMultiTouchMapper] (saved 1–5 finger profiles and repeat loop)
 *  - [JarvishDailyActionsHelper] (Contacts call/WhatsApp, alarms/timers, volume/brightness)
 *  - [JarvishNotificationService] (incoming WhatsApp/SMS read-aloud and quick reply)
 *  - [JarvishBiometricVault] (Keystore AES-256-GCM vault status checks without exposing secrets)
 *  - [JarvishNotifier] (on-demand task-completion notification + ready cue)
 */
class JarvishScreenActionPipeline(
    context: Context,
    private val appHelper: JarvishAppAndBuildHelper = JarvishAppAndBuildHelper(context),
    private val macroEngine: JarvishMacroEngine? = null,
    private val multiTouchMapper: JarvishMultiTouchMapper = JarvishMultiTouchMapper.getInstance(context),
    private val dailyActionsHelper: JarvishDailyActionsHelper = JarvishDailyActionsHelper(context),
    private val biometricVault: JarvishBiometricVault = JarvishBiometricVault(context),
) {
    private val appContext: Context = context.applicationContext

    fun isAccessibilityConnected(): Boolean = JarvishAccessibilityService.isConnected

    fun launchApp(name: String): String? = safeCall("launchApp") {
        appHelper.launchAppByFuzzyName(name)
    }

    fun readScreen(maxItems: Int = 40): List<String> = safeCall("readScreen") {
        JarvishAccessibilityService.instance?.readScreenText(maxItems)
    }.orEmpty()

    fun copyVisibleLink(): String? = safeCall("copyVisibleLink") {
        JarvishAccessibilityService.instance?.copyFirstVisibleLinkToClipboard()
    }

    fun openVisibleLink(): String? = safeCall("openVisibleLink") {
        JarvishAccessibilityService.instance?.openFirstVisibleLink()
    }

    fun clickText(text: String): Boolean = safeCall("clickText") {
        JarvishAccessibilityService.instance?.clickNodeByText(text)
    } ?: false

    fun typeText(text: String, fieldHint: String? = null): Boolean = safeCall("typeText") {
        JarvishAccessibilityService.instance?.typeTextInFocusedOrMatchingField(text, fieldHint)
    } ?: false

    fun scroll(forward: Boolean): Boolean = safeCall("scroll") {
        JarvishAccessibilityService.instance?.scrollScreen(forward)
    } ?: false

    fun goBack(): Boolean = safeCall("goBack") {
        JarvishAccessibilityService.instance?.performBack()
    } ?: false

    fun goHome(): Boolean = safeCall("goHome") {
        JarvishAccessibilityService.instance?.performHome()
    } ?: false

    fun openRecents(): Boolean = safeCall("openRecents") {
        JarvishAccessibilityService.instance?.openRecents()
    } ?: false

    fun runMultiTouch(durationMs: Long = 60L): MultiTouchRunResult = safeCall("runMultiTouch") {
        multiTouchMapper.executeSavedMultiTouch(durationMs)
    } ?: MultiTouchRunResult(
        executed = false,
        pointCount = 0,
        message = "Sir, multi-touch action abhi run nahi ho paya.",
    )

    fun startTouchLoop(intervalMs: Long = JarvishMultiTouchMapper.DEFAULT_LOOP_INTERVAL_MS): Boolean =
        safeCall("startTouchLoop") {
            multiTouchMapper.startRepeatLoop(intervalMs)
        } ?: false

    fun stopTouchLoop(): Boolean = safeCall("stopTouchLoop") {
        multiTouchMapper.stopRepeatLoop()
    } ?: false

    fun showTouchMapper(): Boolean = safeCall("showTouchMapper") {
        multiTouchMapper.showMapper()
    } ?: false

    fun handleDailyCommand(rawInput: String): DailyActionOutcome = safeCall("handleDailyCommand") {
        dailyActionsHelper.tryHandleCommand(rawInput)
    } ?: DailyActionOutcome(handled = false)

    fun readIncomingMessages(
        preferHindi: Boolean,
        voiceMode: Boolean,
        whatsAppOnly: Boolean = false,
        smsOnly: Boolean = false,
    ): String = safeCall("readIncomingMessages") {
        JarvishNotificationService.readMessagesReply(
            context = appContext,
            preferHindi = preferHindi,
            voiceMode = voiceMode,
            whatsAppOnly = whatsAppOnly,
            smsOnly = smsOnly,
        )
    } ?: "Sir, abhi notifications padhne mein dikkat aa rahi hai."

    fun replyToIncomingMessage(
        replyText: String,
        targetSender: String? = null,
    ): QuickReplyResult = safeCall("replyToIncomingMessage") {
        JarvishNotificationService.replyToMessage(
            context = appContext,
            replyText = replyText,
            targetSender = targetSender,
        )
    } ?: QuickReplyResult(
        success = false,
        message = "Sir, reply bhejne mein dikkat aayi.",
    )

    fun isSaveMacroCommand(lower: String): Boolean =
        macroEngine?.isSaveMacroCommand(lower) == true

    fun isListMacrosCommand(lower: String): Boolean =
        macroEngine?.isListMacrosCommand(lower) == true

    fun isDeleteMacroCommand(lower: String): Boolean =
        macroEngine?.isDeleteMacroCommand(lower) == true

    fun saveMacroFromCommand(rawCommand: String): JarvishMacro? = safeCall("saveMacroFromCommand") {
        macroEngine?.saveMacroFromCommand(rawCommand)
    }

    fun deleteMacroFromCommand(rawCommand: String): String? = safeCall("deleteMacroFromCommand") {
        macroEngine?.deleteMacroFromCommand(rawCommand)
    }

    fun listMacrosSummary(voiceMode: Boolean): String = safeCall("listMacrosSummary") {
        macroEngine?.formatMacrosSummary(voiceMode)
    } ?: "Sir, macro engine abhi tayar nahi hai."

    suspend fun runMacro(trigger: String): MacroRunReport? = try {
        macroEngine?.runMacroIfMatched(trigger)
    } catch (t: Throwable) {
        Log.w(TAG, "runMacro failed safely", t)
        null
    }

    fun isBiometricAvailable(): Boolean = safeCall("isBiometricAvailable") {
        biometricVault.isBiometricAvailable()
    } ?: false

    fun vaultEntryCount(): Int = safeCall("vaultEntryCount") {
        biometricVault.entryCount()
    } ?: 0

    fun notifyTaskComplete(
        title: String = JarvishNotifier.DEFAULT_TITLE,
        body: String = JarvishNotifier.DEFAULT_BODY,
        playReadySound: Boolean = true,
    ) {
        safeCall("notifyTaskComplete") {
            JarvishNotifier.notifyTaskComplete(
                context = appContext,
                title = title,
                body = body,
                playReadySound = playReadySound,
            )
        }
    }

    fun promptAccessibilityIfMissing(): Boolean = safeCall("promptAccessibility") {
        JarvishAccessibilityService.promptPermissionIfMissing(appContext)
    } ?: false

    private inline fun <T> safeCall(op: String, block: () -> T): T? {
        return try {
            block()
        } catch (t: Throwable) {
            Log.w(TAG, "Pipeline action '$op' caught safely", t)
            null
        }
    }

    companion object {
        private const val TAG = "JarvishScreenPipeline"
    }
}
