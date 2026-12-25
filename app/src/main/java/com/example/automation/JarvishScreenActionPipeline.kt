package com.example.automation

import android.content.Context
import android.util.Log
import com.example.security.JarvishBiometricVault
import com.example.services.JarvishAccessibilityService
import com.example.services.JarvishMultiTouchMapper
import com.example.services.JarvishNotificationService
import com.example.services.JarvishNotifier
import com.example.services.JarvishServiceBridge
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

    fun isAccessibilityEnabledInSettings(): Boolean =
        JarvishAccessibilityService.isEnabledInSettings(appContext)

    suspend fun awaitAccessibilityConnected(maxWaitMs: Long = 1000L): Boolean =
        JarvishAccessibilityService.awaitConnected(appContext, maxWaitMs) != null

    fun launchApp(name: String): String? = safeCall("launchApp") {
        JarvishServiceBridge.publishDeviceAction(
            id = "device_launch",
            title = "Opening $name",
            stage = "Launching App",
            progressPercent = 45,
        )
        val launched = appHelper.launchAppByFuzzyName(name)
        if (launched != null) {
            JarvishServiceBridge.publishDeviceAction(
                id = "device_launch",
                title = "Opened $launched",
                stage = "Completed",
                progressPercent = 100,
                isCompleted = true,
            )
        } else {
            JarvishServiceBridge.publishDeviceAction(
                id = "device_launch",
                title = "Open $name",
                stage = "App Not Found",
                progressPercent = 20,
                isFailed = true,
            )
        }
        launched
    }

    fun isInsideExternalApp(): Boolean = safeCall("isInsideExternalApp") {
        JarvishAccessibilityService.instance?.isInsideExternalApp(appContext.packageName)
    } ?: false

    fun isExplicitDeviceSettingsCommand(lower: String): Boolean {
        val clean = lower.trim()
        return EXPLICIT_DEVICE_SETTINGS_REGEX.containsMatchIn(clean)
    }

    fun isInAppSettingsCommand(lower: String): Boolean {
        val clean = lower.trim()
        return !isExplicitDeviceSettingsCommand(clean) &&
            IN_APP_SETTINGS_REGEX.containsMatchIn(clean)
    }

    fun isVisionGestureCommand(lower: String): Boolean {
        val clean = lower.trim()
        if (clean.isEmpty()) return false
        return VISION_GESTURE_REGEX.containsMatchIn(clean) ||
            DEVANAGARI_TAP_KEYWORDS.any { clean.contains(it) } ||
            IN_APP_TARGET_KEYWORDS.any { clean.contains(it) }
    }

    /**
     * Recognizes short direct visible-item commands spoken/typed inside an already opened external app
     * (e.g., "search", "profile", "project", "video", "link", "new project") without hijacking
     * general questions like "video kaise banate hain".
     */
    fun isDirectVisibleItemCommand(lower: String): Boolean {
        val clean = lower.trim().trimEnd('?', '.', '!', '।')
        if (clean.isEmpty() || clean.length > 36) return false
        if (QUESTION_OR_CREATE_REGEX.containsMatchIn(clean)) return false
        return DIRECT_ITEM_REGEX.containsMatchIn(clean)
    }

    fun getInteractiveScreenMap(maxItems: Int = 45): String = safeCall("getInteractiveScreenMap") {
        JarvishAccessibilityService.instance?.formatInteractiveScreenMap(maxItems)
    }.orEmpty()

    /**
     * Attempts a 0ms human-like click on a visible UI element matching [raw] (with Hindi/Hinglish/English synonyms)
     * across all active windows (main app + dialogs + bottom sheets + menus).
     * Returns `(true, confirmation)` if tapped, or `null` if no direct node matched (caller can fall back to Gemini Vision).
     */
    fun tryClickVisibleElement(raw: String, preferHindi: Boolean = true): Pair<Boolean, String>? {
        val service = JarvishAccessibilityService.instance ?: return null
        val target = extractClickTargetLabel(raw)
        if (target.isBlank()) return null

        val matchedLabel = safeCall("clickNodeAndGetLabel") {
            service.clickNodeAndGetLabel(target)
        } ?: return null

        JarvishServiceBridge.publishDeviceAction(
            id = "device_gesture",
            title = matchedLabel.take(38),
            stage = "Tapped $matchedLabel",
            progressPercent = 100,
            isCompleted = true,
        )
        val reply = if (preferHindi) {
            "Ji Sir, '$matchedLabel' par tap kar diya."
        } else {
            "Tapped '$matchedLabel', Sir."
        }
        return true to reply
    }

    fun extractClickTargetLabel(raw: String): String {
        var cleaned = raw.trim().trimEnd('?', '.', '!', '।')
        val lower = cleaned.lowercase(java.util.Locale.ROOT)
        // Explicit visual/positional descriptions must go straight to Gemini Vision (don't guess text!)
        if (VISUAL_ONLY_HINTS.any { lower.contains(it) }) return ""

        // Strip common leading action verbs
        val prefixStripped = cleaned.replace(LEADING_ACTION_VERB_REGEX, "").trim()
        cleaned = prefixStripped.ifBlank { cleaned }

        // Strip common trailing action verbs (English, Hinglish, Devanagari)
        cleaned = cleaned.replace(TRAILING_ACTION_VERB_REGEX, "").trim()
        cleaned = cleaned.replace(Regex("\\s+(?:button|icon|tab|option|par|pe|ko|बटन|आइकन|टैब|ऑप्शन|पर|को)$", RegexOption.IGNORE_CASE), "").trim()
        return cleaned.trim('"', '\'').take(48)
    }

    fun tryOpenAccountSettings(lower: String): Pair<Boolean, String>? {
        val clean = lower.trim()
        if (!ACCOUNT_NAV_REGEX.containsMatchIn(clean)) return null
        JarvishServiceBridge.publishDeviceAction(
            id = "device_accounts",
            title = "Account Settings",
            stage = "Navigating to Accounts",
            progressPercent = 50,
        )
        val opened = safeCall("openAccountSettings") {
            val intent = android.content.Intent(android.provider.Settings.ACTION_SYNC_SETTINGS).apply {
                addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            val ok = runCatching {
                appContext.startActivity(intent)
                true
            }.getOrDefault(false)
            if (ok) {
                true
            } else {
                appContext.startActivity(
                    android.content.Intent(android.provider.Settings.ACTION_SETTINGS).apply {
                        addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
                    },
                )
                true
            }
        } ?: false
        JarvishServiceBridge.publishDeviceAction(
            id = "device_accounts",
            title = "Account Settings",
            stage = if (opened) "Accounts Opened" else "Failed",
            progressPercent = if (opened) 100 else 20,
            isCompleted = opened,
            isFailed = !opened,
        )
        return if (opened) {
            true to "Ji Boss, device accounts & sync settings khol di hain."
        } else {
            false to "Boss, account settings abhi nahi khul payi."
        }
    }

    fun executeVisionGesture(
        plan: com.example.core.ScreenActionPlan,
        commandLabel: String,
    ): Pair<Boolean, String> {
        val actionId = "device_gesture"
        val cleanTitle = commandLabel.trim().take(38).ifEmpty { plan.action }
        JarvishServiceBridge.publishDeviceAction(
            id = actionId,
            title = cleanTitle,
            stage = "Vision Executing ${plan.action}",
            progressPercent = 70,
        )

        val service = JarvishAccessibilityService.instance
        if (service == null) {
            val enabledInSettings = isAccessibilityEnabledInSettings()
            JarvishServiceBridge.publishDeviceAction(
                id = actionId,
                title = cleanTitle,
                stage = if (enabledInSettings) "Accessibility Reconnecting" else "Accessibility Needed",
                progressPercent = 25,
                isFailed = true,
            )
            if (enabledInSettings) {
                return false to JarvishAccessibilityService.ACCESSIBILITY_RECONNECTING_PROMPT
            }
            JarvishAccessibilityService.promptPermissionIfMissing(appContext)
            return false to JarvishAccessibilityService.ACCESSIBILITY_PERMISSION_PROMPT
        }

        if (plan.action == "NONE") {
            JarvishServiceBridge.publishDeviceAction(
                id = actionId,
                title = cleanTitle,
                stage = "Target Not Visible",
                progressPercent = 30,
                isFailed = true,
            )
            return false to (plan.spokenReply.ifBlank { "Boss, screen par woh button ya area clear nahi dikh raha hai." })
        }

        val dm = appContext.resources.displayMetrics
        val w = dm.widthPixels.toFloat().coerceAtLeast(1f)
        val h = dm.heightPixels.toFloat().coerceAtLeast(1f)
        val px = plan.x.coerceIn(0.02f, 0.98f) * w
        val py = plan.y.coerceIn(0.02f, 0.98f) * h
        val px2 = plan.x2.coerceIn(0.02f, 0.98f) * w
        val py2 = plan.y2.coerceIn(0.02f, 0.98f) * h
        val multiPts = plan.points.map { (nx, ny) ->
            (nx.coerceIn(0.02f, 0.98f) * w) to (ny.coerceIn(0.02f, 0.98f) * h)
        }

        val executed = safeCall("executeVisionGesture:${plan.action}") {
            when (plan.action) {
                "TAP" -> service.performTap(px, py, plan.durationMs)
                "LONG_PRESS" -> service.performMultiFingerHold(listOf(px to py), plan.durationMs.coerceAtLeast(500L))
                "SWIPE" -> service.performMultiFingerSwipe(
                    startPoints = listOf(px to py),
                    endPoints = listOf(px2 to py2),
                    durationMs = plan.durationMs.coerceAtLeast(180L),
                )
                "MULTI_TAP" -> {
                    val pts = if (multiPts.size >= 2) multiPts else listOf(px to py, (w * 0.65f) to py)
                    service.performMultiFingerTap(pts, plan.durationMs)
                }
                "MULTI_HOLD" -> {
                    val pts = if (multiPts.size >= 2) multiPts else listOf(px to py, (w * 0.65f) to py)
                    service.performMultiFingerHold(pts, plan.durationMs.coerceAtLeast(500L))
                }
                "SCROLL_DOWN" -> service.scrollScreen(true)
                "SCROLL_UP" -> service.scrollScreen(false)
                "PINCH_IN" -> service.performPinchGesture(true)
                "PINCH_OUT" -> service.performPinchGesture(false)
                "BACK" -> service.performBack()
                "HOME" -> service.performHome()
                else -> false
            }
        } ?: false

        JarvishServiceBridge.publishDeviceAction(
            id = actionId,
            title = cleanTitle,
            stage = if (executed) "${plan.action} Done" else "Gesture Failed",
            progressPercent = if (executed) 100 else 35,
            isCompleted = executed,
            isFailed = !executed,
        )

        val spoken = if (executed) {
            plan.spokenReply.ifBlank { "Ji Boss, screen par ${plan.action.lowercase().replace('_', ' ')} kar diya hai." }
        } else {
            "Boss, screen gesture dispatch nahi ho paya. Kripya dubara try karein."
        }
        return executed to spoken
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
        JarvishServiceBridge.publishDeviceAction(
            id = "device_multitouch",
            title = "Multi-Touch Combo",
            stage = "Executing Saved Touches",
            progressPercent = 65,
        )
        val res = multiTouchMapper.executeSavedMultiTouch(durationMs)
        JarvishServiceBridge.publishDeviceAction(
            id = "device_multitouch",
            title = "Multi-Touch Combo",
            stage = if (res.executed) "${res.pointCount}-Finger Done" else "Failed",
            progressPercent = if (res.executed) 100 else 25,
            isCompleted = res.executed,
            isFailed = !res.executed,
        )
        res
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
        private val VISION_GESTURE_REGEX = Regex(
            "(tap\\s+on|click\\s+on|press\\s+on|touch\\s+on|select\\s+|choose\\s+|hit\\s+|\\btap\\s+|\\bclick\\s+|dabao|daba\\s+do|daba\\s+de|chhuo|par\\s+click|pe\\s+click|par\\s+tap|pe\\s+tap|par\\s+dabao|pe\\s+dabao|yahan\\s+tap|yahan\\s+click|long\\s+press|press\\s+and\\s+hold|hold\\s+on|swipe\\s+(?:left|right|up|down)|drag\\s+from|two\\s+finger|2\\s+finger|multi[-\\s]?tap|multi[-\\s]?hold|game\\s+control|first\\s+video|second\\s+video|pehle\\s+video|pehla\\s+video|dusra\\s+video|teesra\\s+video|open\\s+link|click\\s+link|link\\s+kholo|open\\s+project|new\\s+project|project\\s+kholo|video\\s+chalao|video\\s+kholo|play\\s+video|search\\s+bar|search\\s+kholo)",
            RegexOption.IGNORE_CASE,
        )
        private val DIRECT_ITEM_REGEX = Regex(
            "^(?:search|search\\s+bar|search\\s+box|profile|my\\s+profile|account|channel|project|projects|new\\s+project|video|videos|link|links|settings?|notifications?|menu|home|shorts|reels|library|history|create|upload|like|share|comment|comments|subscribe|follow|skip\\s+ad|edit\\s+profile|सर्च|प्रोफाइल|प्रोफ़ाइल|प्रोजेक्ट|वीडियो|लिंक|सेटिंग्स?|नोटिफिकेशन|मेनू|होम|शॉर्ट्स|रील्स|लाइक|शेयर|कमेंट|सब्सक्राइब)(?:\\s+(?:kholo|open|par|pe|click|tap|dabao|chalao|खोलो|पर|क्लिक|टैप|दबाओ))?$",
            RegexOption.IGNORE_CASE,
        )
        private val QUESTION_OR_CREATE_REGEX = Regex(
            "\\b(kaise|kya|kyu|kyon|kab|kahan|banao|bnana|banate|how|what|why|when|where|code|script|story|kahani|explain|meaning|tutorial)\\b",
            RegexOption.IGNORE_CASE,
        )
        private val DEVANAGARI_TAP_KEYWORDS = listOf(
            "टैप", "क्लिक", "दबाओ", "दबा दो", "छुओ", "पर क्लिक", "पर टैप", "पर दबा",
            "प्रोफाइल", "प्रोफ़ाइल", "सेटिंग", "सेटिंग्स", "सर्च", "नोटिफिकेशन", "घंटी",
            "मेनू", "लाइक", "शेयर", "कमेंट", "सब्सक्राइब", "ऑर्डर", "शॉर्ट्स",
            "प्रोजेक्ट", "वीडियो", "लिंक", "टेक्स्ट", "पहला वीडियो", "दूसरा वीडियो",
        )
        private val IN_APP_TARGET_KEYWORDS = listOf(
            "profile kholo", "open profile", "my profile", "you tab", "account kholo",
            "open account", "channel kholo", "open channel", "setting kholo", "settings kholo",
            "open setting", "open settings", "search kholo", "open search", "search bar",
            "project kholo", "open project", "new project", "create project", "my project",
            "video kholo", "open video", "video chalao", "play video",
            "link kholo", "open link", "click link", "tap link", "text par click", "text pe click",
            "notification kholo", "notifications kholo", "open notification", "open notifications",
            "bell icon", "gear icon", "three dot", "3 dot", "menu kholo", "open menu", "more options",
            "order now", "buy now", "skip ad", "shorts kholo", "reels kholo",
            "subscriptions kholo", "comment kholo", "comments kholo", "like karo",
            "subscribe karo", "share karo", "download karo", "play karo", "pause karo",
        )
        private val EXPLICIT_DEVICE_SETTINGS_REGEX = Regex(
            "(phone|mobile|device|android|system|wifi|wi-fi|bluetooth|display|sound|battery)\\s+settings?|फोन\\s+सेटिंग|मोबाइल\\s+सेटिंग|डिवाइस\\s+सेटिंग|वाई-?फाई\\s+सेटिंग|ब्लूटूथ\\s+सेटिंग",
            RegexOption.IGNORE_CASE,
        )
        private val IN_APP_SETTINGS_REGEX = Regex(
            "(^|\\s)(settings?|सेटिंग्स?)(\\s|$)",
            RegexOption.IGNORE_CASE,
        )
        private val VISUAL_ONLY_HINTS = listOf(
            "first video", "second video", "third video", "pehla video", "pehle video",
            "dusra video", "teesra video", "पहला वीडियो", "दूसरा वीडियो",
            "red button", "blue button", "purple button", "green button", "yellow button",
            "laal button", "neela button", "hara button", "peela button",
            "top right", "top left", "bottom right", "bottom left",
            "right corner", "left corner", "upar right", "niche right", "neeche right",
            "swipe ", "drag ", "long press", "hold on", "two finger", "2 finger", "multi",
            "game control", "gear icon", "three dot", "3 dot", "bell icon",
        )
        private val LEADING_ACTION_VERB_REGEX = Regex(
            "^(?:please\\s+|jarvis\\s+|jarvish\\s+)?(?:tap\\s+on|click\\s+on|press\\s+on|touch\\s+on|open\\s+|tap\\s+|click\\s+|press\\s+|select\\s+|choose\\s+|hit\\s+|kholo\\s+|dabao\\s+|क्लिक\\s+|टैप\\s+)",
            RegexOption.IGNORE_CASE,
        )
        private val TRAILING_ACTION_VERB_REGEX = Regex(
            "\\s+(?:par\\s+click\\s+karo|pe\\s+click\\s+karo|par\\s+tap\\s+karo|pe\\s+tap\\s+karo|par\\s+dabao|pe\\s+dabao|par\\s+daba\\s+do|pe\\s+daba\\s+do|click\\s+karo|tap\\s+karo|daba\\s+do|daba\\s+de|dabao|chhuo|khol\\s+do|khol\\s+de|kholiye|kholo|karo|chalao|open\\s+karo|पर\\s+क्लिक\\s+करो|पर\\s+टैप\\s+करो|पर\\s+दबाओ|पर\\s+दबा\\s+दो|क्लिक\\s+करो|टैप\\s+करो|दबा\\s+दो|दबाओ|खोल\\s+दो|खोलिए|खोलो|चलाओ|करो)$",
            RegexOption.IGNORE_CASE,
        )
        private val ACCOUNT_NAV_REGEX = Regex(
            "\\b(manage\\s+account|google\\s+account|account\\s+settings|accounts?\\s+kholo|switch\\s+account|logged\\s+in\\s+account|youtube\\s+account|gmail\\s+account)\\b",
            RegexOption.IGNORE_CASE,
        )
    }
}
