package com.example.training

import android.content.Context
import com.example.core.AutoPilotActionPlan
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

/**
 * Learned action memory for a specific app screen ("Chappa-Chappa" UI Atlas).
 * Every successful tap, multi-touch combo, swipe, or typing step strengthens confidence;
 * failed/stuck steps lower confidence so Jarvish automatically self-improvises better paths.
 */
data class AppAtlasEntry(
    val appKey: String,
    val domain: String,
    val screenSignature: String,
    val action: String,
    val targetText: String = "",
    val x: Float = 0.5f,
    val y: Float = 0.5f,
    val x2: Float = 0.5f,
    val y2: Float = 0.5f,
    val points: List<Pair<Float, Float>> = emptyList(),
    val durationMs: Long = 120L,
    val reason: String = "",
    val successCount: Int = 1,
    val failCount: Int = 0,
    val lastUpdatedMs: Long = System.currentTimeMillis(),
) {
    val confidenceScore: Int
        get() = (successCount * 3) - (failCount * 2)

    fun toPlan(): AutoPilotActionPlan = AutoPilotActionPlan(
        action = action,
        x = x,
        y = y,
        x2 = x2,
        y2 = y2,
        points = points,
        durationMs = durationMs,
        targetText = targetText,
        reason = reason.ifBlank { "Learned: ${targetText.ifBlank { action }}" },
    )
}

/**
 * Persistent on-device "Chappa-Chappa" App UI Atlas & Experience Memory.
 *
 * 1. Comes pre-seeded with verified Day-1 playbooks for games (Free Fire/BGMI),
 *    video editors (CapCut/VN/KineMaster/Alight Motion), 2D animation (FlipaClip/ibisPaint),
 *    coding IDEs (Acode/Termux/Sketchware), and daily apps (YouTube/Chrome/WhatsApp/Instagram).
 * 2. Continuously records real outcomes from Auto-Pilot runs so Jarvish genuinely learns
 *    every app's layout, popups, buttons, and multi-touch coordinates on the user's phone.
 */
class JarvishAppAtlasStore private constructor(context: Context) {

    private val prefs = context.applicationContext.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
    private val lock = Any()
    private val entries = mutableListOf<AppAtlasEntry>()

    init {
        loadOrSeed()
    }

    private fun loadOrSeed() {
        synchronized(lock) {
            entries.clear()
            val raw = prefs.getString(KEY_ATLAS_JSON, null)
            if (!raw.isNullOrBlank()) {
                runCatching {
                    val arr = JSONArray(raw)
                    for (i in 0 until arr.length()) {
                        parseEntry(arr.optJSONObject(i))?.let { entries.add(it) }
                    }
                }
            }
            if (entries.isEmpty()) {
                entries.addAll(defaultSeedPlaybooks())
                persistLocked()
            }
        }
    }

    fun findBestLearnedAction(
        packageName: String,
        domain: String,
        screenSignature: String,
        screenMap: String,
        excludeActions: Set<String> = emptySet(),
    ): AutoPilotActionPlan? {
        val pkgLower = packageName.lowercase(Locale.ROOT)
        val mapLower = screenMap.lowercase(Locale.ROOT)
        val sigKey = compactSignature(screenSignature)

        val best = synchronized(lock) {
            entries
                .asSequence()
                .filter { e ->
                    val appMatch = e.appKey.equals(pkgLower, ignoreCase = true) ||
                        (pkgLower.isNotBlank() && pkgLower.contains(e.appKey, ignoreCase = true)) ||
                        e.appKey.equals(domain, ignoreCase = true)
                    if (!appMatch) return@filter false
                    if (e.confidenceScore < 0) return@filter false
                    if (e.action == "CLICK_TEXT" && e.targetText.isNotBlank()) {
                        // Only reuse a learned label tap when that label is actually visible on screen right now
                        if (!mapLower.contains(e.targetText.lowercase(Locale.ROOT))) return@filter false
                    } else if (e.screenSignature != "*" && e.screenSignature != sigKey) {
                        return@filter false
                    }
                    val token = "${e.action}:${e.targetText.lowercase(Locale.ROOT)}"
                    token !in excludeActions
                }
                .maxByOrNull { e ->
                    var score = e.confidenceScore * 10
                    if (pkgLower.isNotBlank() && pkgLower.contains(e.appKey, ignoreCase = true)) score += 25
                    if (e.screenSignature == sigKey) score += 20
                    score
                }
        }
        return best?.toPlan()
    }

    fun recordOutcome(
        packageName: String,
        domain: String,
        screenSignature: String,
        plan: AutoPilotActionPlan,
        succeeded: Boolean,
    ) {
        if (plan.action == "WAIT" || plan.action == "DONE") return
        val appKey = packageName.lowercase(Locale.ROOT).ifBlank { domain.uppercase(Locale.ROOT) }
        val sigKey = if (plan.action == "CLICK_TEXT" && plan.targetText.isNotBlank()) "*" else compactSignature(screenSignature)
        val now = System.currentTimeMillis()

        synchronized(lock) {
            val idx = entries.indexOfFirst { e ->
                e.appKey == appKey &&
                    e.screenSignature == sigKey &&
                    e.action == plan.action &&
                    e.targetText.equals(plan.targetText, ignoreCase = true) &&
                    (plan.action == "CLICK_TEXT" || (kotlin.math.abs(e.x - plan.x) < 0.08f && kotlin.math.abs(e.y - plan.y) < 0.08f))
            }
            if (idx >= 0) {
                val old = entries[idx]
                entries[idx] = old.copy(
                    successCount = old.successCount + if (succeeded) 1 else 0,
                    failCount = old.failCount + if (succeeded) 0 else 1,
                    lastUpdatedMs = now,
                )
            } else {
                entries.add(
                    AppAtlasEntry(
                        appKey = appKey,
                        domain = domain.uppercase(Locale.ROOT),
                        screenSignature = sigKey,
                        action = plan.action,
                        targetText = plan.targetText.take(40),
                        x = plan.x,
                        y = plan.y,
                        x2 = plan.x2,
                        y2 = plan.y2,
                        points = plan.points.take(5),
                        durationMs = plan.durationMs,
                        reason = plan.reason.ifBlank { "Atlas: ${plan.targetText.ifBlank { plan.action }}" },
                        successCount = if (succeeded) 1 else 0,
                        failCount = if (succeeded) 0 else 1,
                        lastUpdatedMs = now,
                    ),
                )
                if (entries.size > MAX_ENTRIES) {
                    entries.sortByDescending { it.confidenceScore * 1000L + (it.lastUpdatedMs / 10000L) }
                    while (entries.size > MAX_ENTRIES) {
                        entries.removeAt(entries.lastIndex)
                    }
                }
            }
            persistLocked()
        }
    }

    fun getAppSummary(): AtlasStats = synchronized(lock) {
        val uniqueApps = entries.map { it.appKey }.toSet()
        val learnedCount = entries.count { it.successCount > 0 }
        val totalHits = entries.sumOf { it.successCount }
        AtlasStats(
            mappedApps = uniqueApps.size,
            totalNodes = entries.size,
            verifiedNodes = learnedCount,
            totalSuccessfulActions = totalHits,
            sampleApps = uniqueApps.take(8).toList(),
        )
    }

    fun getAtlasReport(appFilter: String? = null): String = synchronized(lock) {
        val filtered = if (appFilter.isNullOrBlank()) {
            entries
        } else {
            val q = appFilter.lowercase(Locale.ROOT)
            entries.filter { it.appKey.contains(q) || it.domain.lowercase(Locale.ROOT).contains(q) }
        }
        if (filtered.isEmpty()) {
            return "Abhi '$appFilter' ke liye koi saved app map nahi mila. Auto-Pilot chalate hi main iska layout yaad kar lunga."
        }
        val byApp = filtered.groupBy { it.appKey }
        buildString {
            append("App UI Atlas (Chappa-Chappa Memory): ${byApp.size} apps · ${filtered.size} learned actions\n")
            byApp.entries.take(8).forEach { (app, list) ->
                val top = list.sortedByDescending { it.confidenceScore }.take(3)
                    .joinToString(", ") { it.targetText.ifBlank { it.action } }
                append("• $app (${list.size} steps): $top\n")
            }
        }.trim()
    }

    private fun compactSignature(raw: String): String {
        val clean = raw.lowercase(Locale.ROOT).replace(Regex("\\s+"), " ").trim()
        return clean.take(48).ifEmpty { "*" }
    }

    private fun persistLocked() {
        runCatching {
            val arr = JSONArray()
            entries.forEach { e ->
                val obj = JSONObject().apply {
                    put("appKey", e.appKey)
                    put("domain", e.domain)
                    put("sig", e.screenSignature)
                    put("action", e.action)
                    put("target", e.targetText)
                    put("x", e.x.toDouble())
                    put("y", e.y.toDouble())
                    put("x2", e.x2.toDouble())
                    put("y2", e.y2.toDouble())
                    put("dur", e.durationMs)
                    put("reason", e.reason)
                    put("ok", e.successCount)
                    put("fail", e.failCount)
                    put("ts", e.lastUpdatedMs)
                    val pts = JSONArray()
                    e.points.forEach { (px, py) ->
                        pts.put(JSONObject().put("x", px.toDouble()).put("y", py.toDouble()))
                    }
                    put("pts", pts)
                }
                arr.put(obj)
            }
            prefs.edit().putString(KEY_ATLAS_JSON, arr.toString()).apply()
        }
    }

    private fun parseEntry(obj: JSONObject?): AppAtlasEntry? {
        if (obj == null) return null
        val appKey = obj.optString("appKey", "").trim()
        val action = obj.optString("action", "").trim()
        if (appKey.isEmpty() || action.isEmpty()) return null
        val ptsArr = obj.optJSONArray("pts")
        val pts = buildList {
            if (ptsArr != null) {
                for (i in 0 until ptsArr.length()) {
                    val p = ptsArr.optJSONObject(i) ?: continue
                    add(p.optDouble("x", 0.5).toFloat() to p.optDouble("y", 0.5).toFloat())
                }
            }
        }
        return AppAtlasEntry(
            appKey = appKey,
            domain = obj.optString("domain", "GENERAL"),
            screenSignature = obj.optString("sig", "*"),
            action = action,
            targetText = obj.optString("target", ""),
            x = obj.optDouble("x", 0.5).toFloat(),
            y = obj.optDouble("y", 0.5).toFloat(),
            x2 = obj.optDouble("x2", 0.5).toFloat(),
            y2 = obj.optDouble("y2", 0.5).toFloat(),
            points = pts,
            durationMs = obj.optLong("dur", 120L),
            reason = obj.optString("reason", ""),
            successCount = obj.optInt("ok", 1),
            failCount = obj.optInt("fail", 0),
            lastUpdatedMs = obj.optLong("ts", System.currentTimeMillis()),
        )
    }

    private fun defaultSeedPlaybooks(): List<AppAtlasEntry> = listOf(
        // Games — Universal Battle Royale + Open-World/Rockstar + Casual (NO single-game limit!)
        AppAtlasEntry("GAME", "GAME", "*", "CLICK_TEXT", "skip", reason = "Game: Skip intro/ad", successCount = 3),
        AppAtlasEntry("GAME", "GAME", "*", "CLICK_TEXT", "close", reason = "Game: Close popup", successCount = 3),
        AppAtlasEntry("GAME", "GAME", "*", "CLICK_TEXT", "later", reason = "Game: Dismiss dialog", successCount = 3),
        AppAtlasEntry("GAME", "GAME", "*", "CLICK_TEXT", "character", reason = "Game: Character/Loadout", successCount = 3),
        AppAtlasEntry("GAME", "GAME", "*", "CLICK_TEXT", "start", reason = "Game: Start match", successCount = 4),
        AppAtlasEntry("GAME", "GAME", "*", "CLICK_TEXT", "play", reason = "Game: Play", successCount = 4),
        AppAtlasEntry("GAME", "GAME", "*", "CLICK_TEXT", "resume", reason = "Game: Resume mission", successCount = 3),
        AppAtlasEntry("GAME", "GAME", "*", "CLICK_TEXT", "continue", reason = "Game: Continue", successCount = 3),
        AppAtlasEntry("GAME", "GAME", "*", "COMBO_SWIPE_TAP", "", x = 0.18f, y = 0.72f, x2 = 0.26f, y2 = 0.56f, points = listOf(0.84f to 0.70f, 0.74f to 0.80f), durationMs = 300L, reason = "Game HUD: Move + Action", successCount = 3),
        AppAtlasEntry("pubg", "GAME", "*", "CLICK_TEXT", "start", reason = "PUBG/BGMI: Start match", successCount = 4),
        AppAtlasEntry("pubg", "GAME", "*", "CLICK_TEXT", "ok", reason = "PUBG/BGMI: Confirm dialog", successCount = 3),
        AppAtlasEntry("rockstar", "GAME", "*", "CLICK_TEXT", "resume", reason = "Rockstar/GTA: Resume", successCount = 4),
        AppAtlasEntry("rockstar", "GAME", "*", "CLICK_TEXT", "start game", reason = "Rockstar/GTA: Start game", successCount = 4),
        AppAtlasEntry("gta", "GAME", "*", "CLICK_TEXT", "offline", reason = "GTA: Offline play", successCount = 3),

        // Project Upload & Publishing (YouTube, YouTube Studio, Reels, GitHub)
        AppAtlasEntry("UPLOAD", "UPLOAD", "*", "CLICK_TEXT", "create", reason = "Upload: Tap Create/+", successCount = 4),
        AppAtlasEntry("UPLOAD", "UPLOAD", "*", "CLICK_TEXT", "upload a video", reason = "Upload: Pick video upload", successCount = 4),
        AppAtlasEntry("UPLOAD", "UPLOAD", "*", "CLICK_TEXT", "upload", reason = "Upload: Upload button", successCount = 4),
        AppAtlasEntry("UPLOAD", "UPLOAD", "*", "CLICK_TEXT", "next", reason = "Upload: Next step", successCount = 4),
        AppAtlasEntry("UPLOAD", "UPLOAD", "*", "CLICK_TEXT", "title", reason = "Upload: Write heading/title", successCount = 4),
        AppAtlasEntry("UPLOAD", "UPLOAD", "*", "CLICK_TEXT", "description", reason = "Upload: Write description", successCount = 3),
        AppAtlasEntry("UPLOAD", "UPLOAD", "*", "CLICK_TEXT", "audience", reason = "Upload: Audience setting", successCount = 3),
        AppAtlasEntry("UPLOAD", "UPLOAD", "*", "CLICK_TEXT", "no, it's not made for kids", reason = "Upload: Not for kids", successCount = 3),
        AppAtlasEntry("UPLOAD", "UPLOAD", "*", "CLICK_TEXT", "visibility", reason = "Upload: Visibility setup", successCount = 3),
        AppAtlasEntry("UPLOAD", "UPLOAD", "*", "CLICK_TEXT", "publish", reason = "Upload: Publish live", successCount = 3),

        // Settings Mastery (Android & In-App Settings)
        AppAtlasEntry("SETTINGS", "SETTINGS", "*", "CLICK_TEXT", "settings", reason = "Settings: Open settings", successCount = 4),
        AppAtlasEntry("SETTINGS", "SETTINGS", "*", "CLICK_TEXT", "display", reason = "Settings: Display options", successCount = 3),
        AppAtlasEntry("SETTINGS", "SETTINGS", "*", "CLICK_TEXT", "graphics", reason = "Settings: Graphics/FPS", successCount = 3),
        AppAtlasEntry("SETTINGS", "SETTINGS", "*", "CLICK_TEXT", "controls", reason = "Settings: Controls/HUD", successCount = 3),
        AppAtlasEntry("SETTINGS", "SETTINGS", "*", "CLICK_TEXT", "sensitivity", reason = "Settings: Sensitivity", successCount = 3),
        AppAtlasEntry("SETTINGS", "SETTINGS", "*", "CLICK_TEXT", "sound", reason = "Settings: Audio/Sound", successCount = 3),
        AppAtlasEntry("SETTINGS", "SETTINGS", "*", "CLICK_TEXT", "battery", reason = "Settings: Battery mode", successCount = 3),
        AppAtlasEntry("SETTINGS", "SETTINGS", "*", "CLICK_TEXT", "network", reason = "Settings: Network/Wi-Fi", successCount = 3),

        // Video Editing (CapCut / VN / KineMaster / Alight Motion)
        AppAtlasEntry("VIDEO_EDIT", "VIDEO_EDIT", "*", "CLICK_TEXT", "new project", reason = "Edit: New project", successCount = 4),
        AppAtlasEntry("VIDEO_EDIT", "VIDEO_EDIT", "*", "CLICK_TEXT", "create", reason = "Edit: Create project", successCount = 3),
        AppAtlasEntry("VIDEO_EDIT", "VIDEO_EDIT", "*", "CLICK_TEXT", "add", reason = "Edit: Add media clip", successCount = 3),
        AppAtlasEntry("VIDEO_EDIT", "VIDEO_EDIT", "*", "CLICK_TEXT", "next", reason = "Edit: Next step", successCount = 3),
        AppAtlasEntry("VIDEO_EDIT", "VIDEO_EDIT", "*", "CLICK_TEXT", "4k", reason = "Edit: 4K export option", successCount = 3),
        AppAtlasEntry("VIDEO_EDIT", "VIDEO_EDIT", "*", "CLICK_TEXT", "export", reason = "Edit: Export video", successCount = 3),

        // 2D/3D/4K Animation (FlipaClip / ibisPaint / Prisma3D)
        AppAtlasEntry("ANIMATION", "ANIMATION", "*", "CLICK_TEXT", "new project", reason = "Anim: New project", successCount = 3),
        AppAtlasEntry("ANIMATION", "ANIMATION", "*", "CLICK_TEXT", "canvas", reason = "Anim: Open canvas", successCount = 3),
        AppAtlasEntry("ANIMATION", "ANIMATION", "*", "CLICK_TEXT", "create project", reason = "Anim: Create project", successCount = 3),
        AppAtlasEntry("ANIMATION", "ANIMATION", "*", "CLICK_TEXT", "render", reason = "Anim: 3D/4K render", successCount = 2),
        AppAtlasEntry("ANIMATION", "ANIMATION", "*", "DRAW_PATH", "", points = listOf(0.32f to 0.48f, 0.48f to 0.36f, 0.64f to 0.48f, 0.48f to 0.60f), durationMs = 460L, reason = "Anim: Draw smooth stroke", successCount = 2),

        // Coding IDEs (Acode / Termux / Spck / Sketchware)
        AppAtlasEntry("CODING", "CODING", "*", "CLICK_TEXT", "new file", reason = "Code: New file", successCount = 3),
        AppAtlasEntry("CODING", "CODING", "*", "CLICK_TEXT", "new project", reason = "Code: New project", successCount = 3),
        AppAtlasEntry("CODING", "CODING", "*", "CLICK_TEXT", "run", reason = "Code: Run script", successCount = 3),
        AppAtlasEntry("CODING", "CODING", "*", "CLICK_TEXT", "save", reason = "Code: Save file", successCount = 3),

        // Common Daily Apps (YouTube / Chrome / WhatsApp / Instagram)
        AppAtlasEntry("youtube", "GENERAL", "*", "CLICK_TEXT", "search", reason = "YouTube: Search", successCount = 4),
        AppAtlasEntry("youtube", "GENERAL", "*", "CLICK_TEXT", "you", reason = "YouTube: Profile/You tab", successCount = 4),
        AppAtlasEntry("youtube", "GENERAL", "*", "CLICK_TEXT", "shorts", reason = "YouTube: Shorts tab", successCount = 3),
        AppAtlasEntry("chrome", "GENERAL", "*", "CLICK_TEXT", "search", reason = "Chrome: Address/Search bar", successCount = 4),
        AppAtlasEntry("whatsapp", "GENERAL", "*", "CLICK_TEXT", "search", reason = "WhatsApp: Search chats", successCount = 4),
        AppAtlasEntry("instagram", "GENERAL", "*", "CLICK_TEXT", "reels", reason = "Instagram: Reels tab", successCount = 3),
        AppAtlasEntry("instagram", "GENERAL", "*", "CLICK_TEXT", "profile", reason = "Instagram: Profile tab", successCount = 3),
    )

    data class AtlasStats(
        val mappedApps: Int,
        val totalNodes: Int,
        val verifiedNodes: Int,
        val totalSuccessfulActions: Int,
        val sampleApps: List<String>,
    )

    companion object {
        private const val PREF_NAME = "jarvish_app_atlas_store"
        private const val KEY_ATLAS_JSON = "atlas_entries_json"
        private const val MAX_ENTRIES = 2000

        @Volatile
        private var instance: JarvishAppAtlasStore? = null

        @JvmStatic
        fun getInstance(context: Context): JarvishAppAtlasStore =
            instance ?: synchronized(this) {
                instance ?: JarvishAppAtlasStore(context).also { instance = it }
            }
    }
}
