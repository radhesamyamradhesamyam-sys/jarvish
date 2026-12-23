package com.example.actions

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Context
import android.content.Intent
import android.graphics.Path
import android.net.Uri
import android.os.Bundle
import android.view.accessibility.AccessibilityNodeInfo
import java.net.URLEncoder
import java.util.Locale

/**
 * Direct online action engine for voice and text commands:
 * 1. YouTube search & auto-play first video.
 * 2. WhatsApp direct number message or contact search & auto-send.
 * 3. Google live browser search.
 * 4. Generic app launch fallback via [JarvishAppLauncher].
 *
 * Returns a spoken/text confirmation when an action is matched, or `null` so the
 * normal AI brain answers conversational queries without extra latency.
 */
object JarvishOnlineActionEngine {

    private val ytQueryStripRegex = Regex(
        "(?i)\\b(youtube|par|pe|on|mein|me|play|chalao|chala|search|karo|dikhao|video|gaana|song|jarvis|jarvish|sir|boss|please|ko)\\b",
    )
    private val ytHindiStripRegex = Regex("(यूट्यूब|पर|में|चलाओ|चला|दिखाओ|सर्च|करो|वीडियो|गाना|सर|प्लीज़|कृपया|जार्विस|जार्विश)")
    private val googleQueryStripRegex = Regex(
        "(?i)\\b(google|par|pe|on|mein|me|search|karo|kholo|batao|jarvis|jarvish|sir|boss|please)\\b",
    )
    private val googleHindiStripRegex = Regex("(गूगल|पर|में|सर्च|करो|खोलो|बताओ|सर|प्लीज़|कृपया|जार्विस|जार्विश)")
    private val whitespaceRegex = Regex("\\s+")
    private val phoneRegex = Regex("(\\+91)?\\d{10}")
    private val waMsgExtractRegex = Regex(
        "(?i).*?(?:message\\s+bhejo|msg\\s+bhejo|send\\s+message|मैसेज\\s+भेजो|संदेश\\s+भेजो|likho|bol\\s+do|that)\\s*",
    )
    private val waContactRegex = Regex(
        "(?i)(?:whatsapp|व्हाट्सएप|व्हाट्सऐप)\\s*(?:par|pe|mein|पर|में)?\\s*([a-zA-Z0-9\\u0900-\\u097F\\s]+?)\\s*(?:ko|to|को)\\s*(?:message|msg|मैसेज|संदेश|likho|bhejo|भेजो)",
    )
    private val waContactTrailingMsgRegex = Regex(
        "(?i)(?:whatsapp|व्हाट्सएप|व्हाट्सऐप)\\s*(?:par|pe|mein|पर|में)?\\s*([a-zA-Z0-9\\u0900-\\u097F]+)\\s*(?:ko|to|को)\\s+(.+?)\\s*(?:bhejo|likho|send|भेजो|लिखो)\\s*$",
    )
    private val waDirectMessageTriggerRegex = Regex(
        "(?i)(message\\s+bhejo|msg\\s+bhejo|send\\s+message|मैसेज\\s+भेजो|संदेश\\s+भेजो|whatsapp\\s+(par|pe|mein).*?(bhejo|likho|send|msg|message)|व्हाट्सएप\\s*(पर|में).*?(भेजो|लिखो|मैसेज))",
    )
    private val searchIntentRegex = Regex(
        "(?i)\\b(search\\s+karo|search\\s+on\\s+google|google\\s+search|google\\s+par\\b|google\\s+pe\\b|google\\s+mein\\b)\\b",
    )
    private val ytIntentRegex = Regex(
        "(?i)\\b(youtube\\s+(par|pe|mein)|play\\b.+\\bon\\s+youtube|video\\s+dikhao|chalao|गाना\\s+चलाओ|वीडियो\\s+दिखाओ)\\b",
    )
    private val questionGuardRegex = Regex(
        "(?i)\\b(kya\\s+hai|kya\\s+hota|kaise\\s+banta|kaise\\s+hota|what\\s+is|how\\s+to|why\\s+|history|monetization|meaning|अर्थ|कैसे\\s+होता|क्या\\s+है)\\b",
    )

    fun executeOnlineCommand(
        context: Context,
        userCommand: String,
        preferHindi: Boolean = true,
    ): String? {
        val raw = userCommand.trim()
        if (raw.length < 3) return null
        val lower = raw.lowercase(Locale.ROOT)
        val isQuestion = questionGuardRegex.containsMatchIn(lower)

        // 1. YouTube video search & auto-play
        val hasYtAction = !isQuestion && !lower.contains("play store") && !lower.contains("प्ले स्टोर") && (
            ytIntentRegex.containsMatchIn(raw) ||
                ((lower.contains("youtube") || lower.contains("यूट्यूब")) &&
                    (lower.contains("play") || lower.contains("chalao") || lower.contains("chala") ||
                        lower.contains("search") || lower.contains("dikhao") || lower.contains("चलाओ") ||
                        lower.contains("दिखाओ") || lower.contains("गाना"))) ||
                (lower.startsWith("play ") && !lower.contains("game"))
            )
        if (hasYtAction) {
            val query = raw
                .replace(ytQueryStripRegex, " ")
                .replace(ytHindiStripRegex, " ")
                .replace(whitespaceRegex, " ")
                .trim()
            if (query.isNotBlank()) {
                return openAndSearchYouTube(context, query, preferHindi)
            }
        }

        // 2. WhatsApp direct message send (mobile number or contact search)
        if (!isQuestion && waDirectMessageTriggerRegex.containsMatchIn(raw)) {
            return handleWhatsAppAction(context, raw, preferHindi)
        }

        // 3. Google live browser search
        val hasGoogleSearchIntent = !isQuestion && (
            searchIntentRegex.containsMatchIn(raw) ||
                ((lower.contains("google") || lower.contains("गूगल")) &&
                    (lower.contains("search") || lower.contains("सर्च") || lower.contains("dhundo") || lower.contains("ढूंढो")))
            )
        if (hasGoogleSearchIntent) {
            val searchQuery = raw
                .replace(googleQueryStripRegex, " ")
                .replace(googleHindiStripRegex, " ")
                .replace(whitespaceRegex, " ")
                .trim()
            if (searchQuery.isNotBlank()) {
                val encoded = URLEncoder.encode(searchQuery, "UTF-8")
                val intent = Intent(
                    Intent.ACTION_VIEW,
                    Uri.parse("https://www.google.com/search?q=$encoded"),
                ).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                return if (runCatching { context.startActivity(intent) }.isSuccess) {
                    if (preferHindi) {
                        "जी सर, गूगल पर '$searchQuery' सर्च कर रहा हूँ।"
                    } else {
                        "Searching Google for '$searchQuery', Sir."
                    }
                } else {
                    if (preferHindi) {
                        "माफ़ कीजिए सर, अभी ब्राउज़र खुल नहीं पा रहा है।"
                    } else {
                        "Sorry Sir, I could not open the browser right now."
                    }
                }
            }
        }

        // 4. Generic app launcher fallback (e.g. "Instagram kholo", "YouTube kholo", "WhatsApp kholo")
        return JarvishAppLauncher.tryOpenAppFromCommand(context, raw, preferHindi)
    }

    private fun openAndSearchYouTube(
        context: Context,
        query: String,
        preferHindi: Boolean,
    ): String {
        val encoded = URLEncoder.encode(query, "UTF-8")
        val ytAppIntent = Intent(Intent.ACTION_SEARCH).apply {
            setPackage("com.google.android.youtube")
            putExtra("query", query)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return if (runCatching { context.startActivity(ytAppIntent) }.isSuccess) {
            JarvishAutoAccessibilityBridge.scheduleAutoClickFirstVideo()
            if (preferHindi) {
                "जी सर, यूट्यूब पर '$query' सर्च करके चला रहा हूँ।"
            } else {
                "Searching and playing '$query' on YouTube, Sir."
            }
        } else {
            val webIntent = Intent(
                Intent.ACTION_VIEW,
                Uri.parse("https://www.youtube.com/results?search_query=$encoded"),
            ).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            if (runCatching { context.startActivity(webIntent) }.isSuccess) {
                if (preferHindi) {
                    "जी सर, यूट्यूब पर '$query' खोल रहा हूँ।"
                } else {
                    "Opening YouTube results for '$query', Sir."
                }
            } else {
                if (preferHindi) {
                    "माफ़ कीजिए सर, यूट्यूब अभी खुल नहीं पा रहा है।"
                } else {
                    "Sorry Sir, I could not open YouTube right now."
                }
            }
        }
    }

    private fun handleWhatsAppAction(
        context: Context,
        rawCommand: String,
        preferHindi: Boolean,
    ): String {
        val phoneMatch = phoneRegex.find(rawCommand.replace(" ", ""))
        val trailingMatch = waContactTrailingMsgRegex.find(rawCommand)
        val msgBody = when {
            waMsgExtractRegex.containsMatchIn(rawCommand) ->
                rawCommand.replace(waMsgExtractRegex, "").trim().ifBlank { "Hello" }
            trailingMatch != null ->
                trailingMatch.groupValues[2].trim().ifBlank { "Hello" }
            else -> "Hello"
        }

        if (phoneMatch != null) {
            var number = phoneMatch.value.replace("+", "")
            if (number.length == 10) number = "91$number"
            val encodedText = URLEncoder.encode(msgBody, "UTF-8")
            val waIntent = Intent(
                Intent.ACTION_VIEW,
                Uri.parse("https://api.whatsapp.com/send?phone=$number&text=$encodedText"),
            ).apply {
                setPackage("com.whatsapp")
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            return if (runCatching { context.startActivity(waIntent) }.isSuccess) {
                JarvishAutoAccessibilityBridge.scheduleWhatsAppSendClick()
                if (preferHindi) {
                    "जी सर, व्हाट्सएप पर मैसेज तैयार करके भेज रहा हूँ।"
                } else {
                    "Preparing and sending the WhatsApp message, Sir."
                }
            } else {
                if (preferHindi) {
                    "माफ़ कीजिए सर, फ़ोन में व्हाट्सएप नहीं मिला।"
                } else {
                    "Sorry Sir, WhatsApp is not installed on this device."
                }
            }
        }

        val nameMatch = waContactRegex.find(rawCommand)
        val contactName = nameMatch?.groupValues?.get(1)?.trim()
            ?.takeIf { it.isNotEmpty() }
            ?: trailingMatch?.groupValues?.get(1)?.trim().orEmpty()
        val launchIntent = context.packageManager.getLaunchIntentForPackage("com.whatsapp")?.apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return if (launchIntent != null && runCatching { context.startActivity(launchIntent) }.isSuccess) {
            if (contactName.isNotBlank()) {
                JarvishAutoAccessibilityBridge.scheduleWhatsAppContactMessage(contactName, msgBody)
                if (preferHindi) {
                    "जी सर, व्हाट्सएप खोलकर '$contactName' को '$msgBody' भेज रहा हूँ।"
                } else {
                    "Opening WhatsApp to send '$msgBody' to $contactName, Sir."
                }
            } else {
                if (preferHindi) {
                    "जी सर, व्हाट्सएप खोल दिया है।"
                } else {
                    "WhatsApp is open, Sir."
                }
            }
        } else {
            if (preferHindi) {
                "माफ़ कीजिए सर, फ़ोन में व्हाट्सएप नहीं मिला।"
            } else {
                "Sorry Sir, WhatsApp is not installed on this device."
            }
        }
    }
}

/**
 * Accessibility auto-pilot bridge executing scheduled YouTube auto-play and
 * WhatsApp search/type/send actions cleanly with cooldowns and 15s auto-expiry.
 */
object JarvishAutoAccessibilityBridge {
    private const val ACTION_EXPIRE_MS = 15_000L
    private const val YT_SETTLE_DELAY_MS = 1_200L
    private const val STEP_COOLDOWN_MS = 650L

    @Volatile
    var pendingAction: String? = null
    @Volatile
    var targetContact: String = ""
    @Volatile
    var targetMessage: String = ""
    @Volatile
    var actionTimestamp: Long = 0L
    @Volatile
    private var lastStepAtMs: Long = 0L
    @Volatile
    private var contactTypedAtMs: Long = 0L
    @Volatile
    private var contactClicked: Boolean = false

    fun scheduleAutoClickFirstVideo() {
        pendingAction = "YT_PLAY_FIRST"
        targetContact = ""
        targetMessage = ""
        actionTimestamp = System.currentTimeMillis()
        lastStepAtMs = 0L
    }

    fun scheduleWhatsAppSendClick() {
        pendingAction = "WA_CLICK_SEND"
        targetContact = ""
        targetMessage = ""
        actionTimestamp = System.currentTimeMillis()
        lastStepAtMs = 0L
    }

    fun scheduleWhatsAppContactMessage(contact: String, message: String) {
        pendingAction = "WA_SEARCH_AND_SEND"
        targetContact = contact.trim()
        targetMessage = message.trim()
        actionTimestamp = System.currentTimeMillis()
        lastStepAtMs = 0L
        contactTypedAtMs = 0L
        contactClicked = false
    }

    fun clearPending() {
        pendingAction = null
        targetContact = ""
        targetMessage = ""
        contactClicked = false
        contactTypedAtMs = 0L
    }

    /**
     * Invoked from `JarvishAccessibilityService.onAccessibilityEvent()`.
     */
    fun onScreenUpdated(service: AccessibilityService) {
        val action = pendingAction ?: return
        val now = System.currentTimeMillis()
        if (now - actionTimestamp > ACTION_EXPIRE_MS) {
            clearPending()
            return
        }
        if (now - lastStepAtMs < STEP_COOLDOWN_MS) return

        val root = service.rootInActiveWindow ?: return
        when (action) {
            "WA_CLICK_SEND" -> {
                val sendNodes = root.findAccessibilityNodeInfosByViewId("com.whatsapp:id/send")
                if (!sendNodes.isNullOrEmpty()) {
                    sendNodes[0].performAction(AccessibilityNodeInfo.ACTION_CLICK)
                    lastStepAtMs = now
                    clearPending()
                }
            }

            "YT_PLAY_FIRST" -> {
                if (now - actionTimestamp < YT_SETTLE_DELAY_MS) return
                val pkg = root.packageName?.toString().orEmpty()
                if (pkg.isNotEmpty() && !pkg.contains("youtube", ignoreCase = true)) return
                val clickedNode = clickFirstYouTubeVideoNode(root)
                if (!clickedNode) {
                    val dm = service.resources.displayMetrics
                    performTap(service, dm.widthPixels * 0.5f, dm.heightPixels * 0.32f)
                }
                lastStepAtMs = now
                clearPending()
            }

            "WA_SEARCH_AND_SEND" -> {
                handleWhatsAppSearchAndSend(root, now)
            }
        }
    }

    private fun handleWhatsAppSearchAndSend(root: AccessibilityNodeInfo, now: Long) {
        val pkg = root.packageName?.toString().orEmpty()
        if (pkg.isNotEmpty() && pkg != "com.whatsapp") return

        // Step D & E: If chat input box is visible and contact was selected, type message & send
        val entryNodes = root.findAccessibilityNodeInfosByViewId("com.whatsapp:id/entry")
        if (!entryNodes.isNullOrEmpty() && (contactClicked || targetContact.isBlank())) {
            val entry = entryNodes[0]
            val currentText = entry.text?.toString().orEmpty()
            if (currentText != targetMessage) {
                val args = Bundle().apply {
                    putCharSequence(
                        AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE,
                        targetMessage,
                    )
                }
                entry.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
                lastStepAtMs = now
                return
            }
            val sendNodes = root.findAccessibilityNodeInfosByViewId("com.whatsapp:id/send")
            if (!sendNodes.isNullOrEmpty()) {
                sendNodes[0].performAction(AccessibilityNodeInfo.ACTION_CLICK)
                lastStepAtMs = now
                clearPending()
            }
            return
        }

        // Step C: If contact query was typed, click the matching row
        if (contactTypedAtMs > 0L && !contactClicked) {
            val rowNodes = buildList {
                addAll(root.findAccessibilityNodeInfosByViewId("com.whatsapp:id/conversations_row_contact_name").orEmpty())
                addAll(root.findAccessibilityNodeInfosByViewId("com.whatsapp:id/contactpicker_row_name").orEmpty())
            }
            val match = rowNodes.firstOrNull { node ->
                val label = node.text?.toString()?.trim().orEmpty()
                label.contains(targetContact, ignoreCase = true)
            }
            if (match != null) {
                var clickable: AccessibilityNodeInfo? = match
                while (clickable != null && !clickable.isClickable) {
                    clickable = clickable.parent
                }
                (clickable ?: match).performAction(AccessibilityNodeInfo.ACTION_CLICK)
                contactClicked = true
                lastStepAtMs = now
            }
            return
        }

        // Step B: If search box is visible, type contact name
        val searchInput = root.findAccessibilityNodeInfosByViewId("com.whatsapp:id/search_src_text")
        if (!searchInput.isNullOrEmpty()) {
            val box = searchInput[0]
            if (box.text?.toString()?.trim() != targetContact) {
                val args = Bundle().apply {
                    putCharSequence(
                        AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE,
                        targetContact,
                    )
                }
                box.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
                contactTypedAtMs = now
                lastStepAtMs = now
            }
            return
        }

        // Step A: Click search icon in WhatsApp top bar
        val searchBtn = root.findAccessibilityNodeInfosByViewId("com.whatsapp:id/menuitem_search")
        if (!searchBtn.isNullOrEmpty()) {
            searchBtn[0].performAction(AccessibilityNodeInfo.ACTION_CLICK)
            lastStepAtMs = now
        }
    }

    private fun clickFirstYouTubeVideoNode(root: AccessibilityNodeInfo): Boolean {
        val candidateIds = listOf(
            "com.google.android.youtube:id/thumbnail",
            "com.google.android.youtube:id/video_info_view",
            "com.google.android.youtube:id/title",
        )
        for (id in candidateIds) {
            val nodes = root.findAccessibilityNodeInfosByViewId(id)
            if (!nodes.isNullOrEmpty()) {
                for (node in nodes) {
                    var clickable: AccessibilityNodeInfo? = node
                    while (clickable != null && !clickable.isClickable) {
                        clickable = clickable.parent
                    }
                    if (clickable != null && clickable.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
                        return true
                    }
                }
            }
        }
        return false
    }

    private fun performTap(service: AccessibilityService, x: Float, y: Float) {
        val path = Path().apply { moveTo(x, y) }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0L, 60L))
            .build()
        runCatching { service.dispatchGesture(gesture, null, null) }
    }
}
