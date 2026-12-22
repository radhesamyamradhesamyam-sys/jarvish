package com.example.actions

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import java.util.Locale

/**
 * Voice/text launcher with Hindi Devanagari and Hinglish spelling aliases.
 * Uses the `<queries>` MAIN/LAUNCHER intent already declared in `AndroidManifest.xml`
 * (no `QUERY_ALL_PACKAGES` permission required).
 */
object JarvishAppLauncher {

    private val appAliases: Map<String, List<String>> = mapOf(
        "whatsapp" to listOf("whatsapp", "what's app", "whats app", "watsapp", "व्हाट्सएप", "व्हाट्सऐप"),
        "youtube" to listOf("youtube", "you tube", "यूट्यूब"),
        "chrome" to listOf("chrome", "google chrome", "browser", "क्रोम", "ब्राउज़र"),
        "google" to listOf("google", "गूगल"),
        "instagram" to listOf("instagram", "insta", "इंस्टाग्राम", "इंस्टा"),
        "facebook" to listOf("facebook", "fb", "फेसबुक"),
        "telegram" to listOf("telegram", "टेलीग्राम"),
        "gmail" to listOf("gmail", "mail", "email", "जीमेल", "ईमेल"),
        "camera" to listOf("camera", "कैमरा"),
        "settings" to listOf("settings", "setting", "सेटिंग", "सेटिंग्स"),
        "play store" to listOf("play store", "playstore", "प्ले स्टोर"),
        "maps" to listOf("maps", "google maps", "मैप्स", "गूगल मैप्स"),
        "spotify" to listOf("spotify", "स्पॉटिफाई"),
        "chatgpt" to listOf("chatgpt", "chat gpt", "चैट जीपीटी", "चैटजीपीटी"),
        "gemini" to listOf("gemini", "जेमिनी"),
    )

    private val englishTriggerRegex = Regex("\\b(open|launch|start|kholo|khol|chalao|chala)\\b")
    private val hindiTriggers = listOf("खोलो", "खोल दो", "खोल", "चलाओ", "ओपन", "लॉन्च", "स्टार्ट")
    private val fillerWordRegex = Regex("\\b(app|application|ko|karo|do|please|jarvis|jarvish|sir|boss)\\b")
    private val hindiFillerRegex = Regex("(ऐप|को|करो|दो|सर|प्लीज़|कृपया|जार्विस|जार्विश)")
    private val whitespaceRegex = Regex("\\s+")

    /**
     * Parses a voice/text command (English, Hinglish, or Hindi Devanagari) and launches
     * the matching installed launcher app immediately. Returns a respectful spoken/text
     * confirmation if an app intent was matched and attempted, or null otherwise.
     */
    fun tryOpenAppFromCommand(
        context: Context,
        userCommand: String,
        preferHindi: Boolean = true,
    ): String? {
        val lower = userCommand.lowercase(Locale.ROOT).trim()
        if (lower.isBlank()) return null

        val hasTrigger = englishTriggerRegex.containsMatchIn(lower) ||
            hindiTriggers.any { lower.contains(it) }
        if (!hasTrigger) return null

        var targetName = englishTriggerRegex.replace(lower, " ")
        hindiTriggers.forEach { trigger ->
            targetName = targetName.replace(trigger, " ")
        }
        targetName = targetName
            .replace(fillerWordRegex, " ")
            .replace(hindiFillerRegex, " ")
            .replace(whitespaceRegex, " ")
            .trim()

        if (targetName.length < 2) return null

        val normalizedTarget = resolveAlias(targetName)
        val launchedLabel = launchMatchingLauncherApp(context, normalizedTarget)
        return when {
            launchedLabel != null -> if (preferHindi) {
                "जी सर, $launchedLabel खोल रहा हूँ।"
            } else {
                "Opening $launchedLabel, Sir."
            }
            normalizedTarget in appAliases.keys -> if (preferHindi) {
                "माफ़ कीजिए सर, $normalizedTarget अभी खुल नहीं पा रहा है।"
            } else {
                "Sorry Sir, I could not open $normalizedTarget."
            }
            else -> null
        }
    }

    /**
     * Resolves an app alias (Hindi/Hinglish/English) and launches the best matching
     * installed launcher app. Returns the launched app display label or null.
     */
    fun launchByAliasOrName(context: Context, rawName: String): String? {
        val cleaned = rawName.lowercase(Locale.ROOT).trim()
        if (cleaned.length < 2) return null
        val normalizedTarget = resolveAlias(cleaned)
        return launchMatchingLauncherApp(context, normalizedTarget)
    }

    private fun resolveAlias(targetName: String): String {
        // Match longest alias first so "google maps" resolves to "maps" instead of "google"
        val exactMatch = appAliases.entries.firstOrNull { (_, aliases) ->
            aliases.any { alias -> targetName == alias }
        }
        if (exactMatch != null) return exactMatch.key

        val bestContained = appAliases.entries
            .flatMap { (key, aliases) -> aliases.map { alias -> key to alias } }
            .filter { (_, alias) -> targetName.contains(alias) }
            .maxByOrNull { (_, alias) -> alias.length }
        return bestContained?.first ?: targetName
    }

    private fun launchMatchingLauncherApp(
        context: Context,
        normalizedTarget: String,
    ): String? {
        val pm = context.packageManager
        val mainIntent = Intent(Intent.ACTION_MAIN, null).apply {
            addCategory(Intent.CATEGORY_LAUNCHER)
        }
        val installedApps = runCatching {
            pm.queryIntentActivities(mainIntent, PackageManager.MATCH_ALL)
        }.getOrDefault(emptyList())

        val matchedApp = installedApps
            .mapNotNull { resolveInfo ->
                val display = resolveInfo.loadLabel(pm)?.toString()?.trim().orEmpty()
                if (display.isEmpty()) return@mapNotNull null
                val label = display.lowercase(Locale.ROOT)
                val score = when {
                    label == normalizedTarget -> 100
                    label.startsWith(normalizedTarget) -> 85
                    label.contains(normalizedTarget) -> 70
                    label.length >= 3 && normalizedTarget.contains(label) -> 60
                    else -> 0
                }
                if (score > 0) Triple(resolveInfo, display, score) else null
            }
            .maxByOrNull { it.third }
            ?: return null

        val pkgName = matchedApp.first.activityInfo.packageName
        val launchIntent = pm.getLaunchIntentForPackage(pkgName)?.apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        } ?: return null

        return if (runCatching { context.startActivity(launchIntent) }.isSuccess) {
            matchedApp.second
        } else {
            null
        }
    }
}
