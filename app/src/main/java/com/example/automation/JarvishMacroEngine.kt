package com.example.automation

import android.content.Context
import android.content.SharedPreferences
import com.example.background.JarvishTaskExecutor
import com.example.services.JarvishAccessibilityService
import com.example.services.JarvishNotifier
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

enum class MacroActionType {
    OPEN_APP,
    WAIT_MS,
    TAP_COORDS,
    MULTI_TAP,
    CLICK_TEXT,
    TYPE_TEXT,
    SCROLL_DOWN,
    SCROLL_UP,
    COPY_LINK,
    OPEN_LINK,
    BACK,
    HOME,
    BUILD_WORKSPACE,
}

data class MacroStep(
    val type: MacroActionType,
    val param: String = "",
) {
    fun toJson(): JSONObject = JSONObject()
        .put("type", type.name)
        .put("param", param)

    fun describe(): String = when (type) {
        MacroActionType.OPEN_APP -> "Open $param"
        MacroActionType.WAIT_MS -> "Wait ${param}ms"
        MacroActionType.TAP_COORDS -> "Tap ($param)"
        MacroActionType.MULTI_TAP -> "Multi-tap ($param)"
        MacroActionType.CLICK_TEXT -> "Click \"$param\""
        MacroActionType.TYPE_TEXT -> "Type \"$param\""
        MacroActionType.SCROLL_DOWN -> "Scroll down"
        MacroActionType.SCROLL_UP -> "Scroll up"
        MacroActionType.COPY_LINK -> "Copy link"
        MacroActionType.OPEN_LINK -> "Open link"
        MacroActionType.BACK -> "Back"
        MacroActionType.HOME -> "Home"
        MacroActionType.BUILD_WORKSPACE -> "Build starter code"
    }

    companion object {
        fun fromJson(obj: JSONObject): MacroStep? {
            val typeName = obj.optString("type")
            val type = runCatching { MacroActionType.valueOf(typeName) }.getOrNull() ?: return null
            return MacroStep(type = type, param = obj.optString("param"))
        }
    }
}

data class JarvishMacro(
    val trigger: String,
    val steps: List<MacroStep>,
) {
    fun summary(): String = steps.joinToString(" → ") { it.describe() }
}

data class MacroRunReport(
    val trigger: String,
    val completedSteps: Int,
    val totalSteps: Int,
    val summary: String,
)

/**
 * Persistent smart workflow automation engine for Jarvish.
 * Binds a single voice trigger (e.g., "Start Work", "Gaming Setup") to a chained sequence of
 * actions stored in SharedPreferences and executed sequentially off the Main UI thread.
 */
class JarvishMacroEngine(
    context: Context,
    private val appHelper: JarvishAppAndBuildHelper = JarvishAppAndBuildHelper(context),
) {
    private val appContext = context.applicationContext
    private val prefs: SharedPreferences = appContext
        .getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)

    fun getAllMacros(): List<JarvishMacro> {
        return prefs.all.entries
            .mapNotNull { (key, value) ->
                val rawJson = value as? String ?: return@mapNotNull null
                parseMacro(key, rawJson)
            }
            .sortedBy { it.trigger.lowercase(Locale.ROOT) }
    }

    fun getMacro(rawTrigger: String): JarvishMacro? {
        val trigger = normalizeTrigger(rawTrigger)
        val rawJson = prefs.getString(trigger, null) ?: return null
        return parseMacro(trigger, rawJson)
    }

    fun saveMacro(rawTrigger: String, steps: List<MacroStep>): JarvishMacro? {
        val trigger = normalizeTrigger(rawTrigger)
        if (trigger.isEmpty() || steps.isEmpty()) return null
        val safeSteps = steps.take(MAX_STEPS_PER_MACRO)
        val jsonArr = JSONArray()
        safeSteps.forEach { jsonArr.put(it.toJson()) }
        prefs.edit().putString(trigger, jsonArr.toString()).apply()
        return JarvishMacro(trigger = trigger, steps = safeSteps)
    }

    fun deleteMacro(rawTrigger: String): Boolean {
        val trigger = normalizeTrigger(rawTrigger)
        if (!prefs.contains(trigger)) return false
        prefs.edit().remove(trigger).apply()
        return true
    }

    fun clearAllMacros() {
        prefs.edit().clear().apply()
    }

    suspend fun runMacroIfMatched(rawSpeech: String): MacroRunReport? {
        val macro = getMacro(rawSpeech) ?: return null
        return executeMacro(macro)
    }

    suspend fun executeMacro(macro: JarvishMacro): MacroRunReport =
        withContext(JarvishTaskExecutor.dispatcher) {
            var completed = 0
            val notes = mutableListOf<String>()

            for (step in macro.steps) {
                val ok = when (step.type) {
                    MacroActionType.OPEN_APP -> {
                        val launched = appHelper.launchAppByFuzzyName(step.param)
                        if (launched != null) notes.add("opened $launched")
                        launched != null
                    }
                    MacroActionType.WAIT_MS -> {
                        val ms = step.param.toLongOrNull()?.coerceIn(50L, 10_000L) ?: 1_000L
                        delay(ms)
                        true
                    }
                    MacroActionType.TAP_COORDS -> {
                        val pt = parsePoint(step.param)
                        pt != null && JarvishAccessibilityService.instance?.performTap(pt.first, pt.second) == true
                    }
                    MacroActionType.MULTI_TAP -> {
                        val pts = step.param.split(';').mapNotNull(::parsePoint)
                        pts.isNotEmpty() && JarvishAccessibilityService.instance?.performMultiFingerTap(pts) == true
                    }
                    MacroActionType.CLICK_TEXT ->
                        JarvishAccessibilityService.instance?.clickNodeByText(step.param) == true
                    MacroActionType.TYPE_TEXT ->
                        JarvishAccessibilityService.instance?.typeTextInFocusedOrMatchingField(step.param) == true
                    MacroActionType.SCROLL_DOWN ->
                        JarvishAccessibilityService.instance?.scrollScreen(forward = true) == true
                    MacroActionType.SCROLL_UP ->
                        JarvishAccessibilityService.instance?.scrollScreen(forward = false) == true
                    MacroActionType.COPY_LINK -> {
                        val url = JarvishAccessibilityService.instance?.copyFirstVisibleLinkToClipboard()
                        if (url != null) notes.add("copied link")
                        url != null
                    }
                    MacroActionType.OPEN_LINK -> {
                        val url = JarvishAccessibilityService.instance?.openFirstVisibleLink()
                        if (url != null) notes.add("opened link")
                        url != null
                    }
                    MacroActionType.BACK ->
                        JarvishAccessibilityService.instance?.performBack() == true
                    MacroActionType.HOME ->
                        JarvishAccessibilityService.instance?.performHome() == true
                    MacroActionType.BUILD_WORKSPACE -> {
                        val file = appHelper.createStarterProjectFile(
                            templateType = step.param.ifBlank { JarvishAppAndBuildHelper.TEMPLATE_COMPOSE },
                            copyToClipboard = true,
                        )
                        if (file != null) notes.add("created ${file.name}")
                        file != null
                    }
                }
                if (ok) completed++
            }

            val detail = if (notes.isNotEmpty()) notes.joinToString(", ") else "$completed/${macro.steps.size} steps"
            val summary = "Macro '${macro.trigger}' complete ($detail), Sir."
            JarvishNotifier.notifyTaskComplete(
                context = appContext,
                title = JarvishNotifier.DEFAULT_TITLE,
                body = JarvishNotifier.DEFAULT_BODY,
                playReadySound = true,
            )
            MacroRunReport(
                trigger = macro.trigger,
                completedSteps = completed,
                totalSteps = macro.steps.size,
                summary = summary,
            )
        }

    fun isSaveMacroCommand(lower: String): Boolean =
        SAVE_MACRO_PREFIX_REGEX.containsMatchIn(lower.trim())

    fun isListMacrosCommand(lower: String): Boolean {
        val clean = normalizeTrigger(lower)
        return clean == "macros" ||
            clean == "list macros" ||
            clean == "show macros" ||
            clean == "macros dikhao" ||
            clean == "mere macros" ||
            clean == "saved macros" ||
            clean == "all macros" ||
            clean.contains("macro list") ||
            clean.contains("macros batao")
    }

    fun isDeleteMacroCommand(lower: String): Boolean =
        DELETE_MACRO_PREFIX_REGEX.containsMatchIn(lower.trim())

    /**
     * Parses voice/text macro definitions such as:
     * - "macro save karo Morning open chrome, wait 1000, copy link"
     * - "save macro work: open youtube aur scroll down"
     * - "macro save karo Gaming" (saves default preset if name matches or returns null with hint)
     */
    fun saveMacroFromCommand(rawCommand: String): JarvishMacro? {
        val match = SAVE_MACRO_PREFIX_REGEX.find(rawCommand.trim()) ?: return null
        val remainder = rawCommand.trim().substring(match.range.last + 1).trim()
        if (remainder.isEmpty()) return null

        val explicitSplit = remainder.split(Regex("[:=-]|\\b(?:steps|actions|karo|mein)\\b", RegexOption.IGNORE_CASE), limit = 2)
        val candidateName: String
        val rawStepsText: String

        if (explicitSplit.size == 2 && explicitSplit[1].trim().isNotEmpty() && parseStepsText(explicitSplit[1]).isNotEmpty()) {
            candidateName = explicitSplit[0].trim()
            rawStepsText = explicitSplit[1].trim()
        } else {
            val actionSplit = FIRST_ACTION_REGEX.find(remainder)
            if (actionSplit != null && actionSplit.range.first > 0) {
                candidateName = remainder.substring(0, actionSplit.range.first).trim()
                rawStepsText = remainder.substring(actionSplit.range.first).trim()
            } else {
                val lowerName = normalizeTrigger(remainder)
                val preset = when {
                    lowerName.contains("work") -> startWorkPreset()
                    lowerName.contains("gam") -> gamingSetupPreset()
                    else -> null
                } ?: return null
                return saveMacro(remainder, preset)
            }
        }

        val steps = parseStepsText(rawStepsText)
        if (candidateName.isBlank() || steps.isEmpty()) return null
        return saveMacro(candidateName, steps)
    }

    fun deleteMacroFromCommand(rawCommand: String): String? {
        val match = DELETE_MACRO_PREFIX_REGEX.find(rawCommand.trim()) ?: return null
        val target = rawCommand.trim().substring(match.range.last + 1).trim()
            .removeSuffix("hatao")
            .removeSuffix("delete karo")
            .trim()
        if (target.isEmpty()) return null
        return if (deleteMacro(target)) target else null
    }

    fun formatMacrosSummary(voiceMode: Boolean): String {
        val macros = getAllMacros()
        if (macros.isEmpty()) {
            return "Sir, abhi koi macro saved nahi hai. Boliye: \"macro save karo Morning open chrome, scroll down\"."
        }
        return if (voiceMode) {
            val names = macros.take(4).joinToString(", ") { it.trigger }
            "Sir, ${macros.size} macros saved hain: $names."
        } else {
            buildString {
                append("Sir, aapke saved macros (${macros.size}):\n")
                macros.forEach { append("• ${it.trigger}: ${it.summary()}\n") }
            }.trim()
        }
    }

    private fun parseStepsText(rawSteps: String): List<MacroStep> {
        val chunks = rawSteps.split(STEP_SEPARATOR_REGEX)
            .map { it.trim() }
            .filter { it.isNotEmpty() }

        return chunks.mapNotNull { chunk ->
            val lower = chunk.lowercase(Locale.ROOT).trim()
            when {
                lower.startsWith("open link") || lower.contains("link kholo") ->
                    MacroStep(MacroActionType.OPEN_LINK)
                lower.startsWith("copy link") || lower.contains("link copy") ->
                    MacroStep(MacroActionType.COPY_LINK)
                lower.startsWith("scroll down") || lower.contains("niche scroll") || lower.contains("neeche scroll") ->
                    MacroStep(MacroActionType.SCROLL_DOWN)
                lower.startsWith("scroll up") || lower.contains("upar scroll") ->
                    MacroStep(MacroActionType.SCROLL_UP)
                lower == "back" || lower == "go back" || lower == "piche jao" || lower == "peeche jao" ->
                    MacroStep(MacroActionType.BACK)
                lower == "home" || lower == "go home" || lower == "home jao" ->
                    MacroStep(MacroActionType.HOME)
                lower.startsWith("build") ->
                    MacroStep(MacroActionType.BUILD_WORKSPACE, JarvishAppAndBuildHelper.TEMPLATE_COMPOSE)
                lower.startsWith("wait ") || lower.startsWith("ruko ") || lower.startsWith("delay ") -> {
                    val num = Regex("(\\d+)").find(lower)?.groupValues?.getOrNull(1)?.toLongOrNull() ?: 1000L
                    val ms = if (lower.contains("sec") || lower.contains(" s")) num * 1000L else num
                    MacroStep(MacroActionType.WAIT_MS, ms.coerceIn(50L, 10_000L).toString())
                }
                lower.startsWith("tap ") -> {
                    val coords = Regex("(\\d+(?:\\.\\d+)?)\\s*[, ]\\s*(\\d+(?:\\.\\d+)?)").find(lower)
                    if (coords != null) {
                        MacroStep(MacroActionType.TAP_COORDS, "${coords.groupValues[1]},${coords.groupValues[2]}")
                    } else null
                }
                lower.startsWith("click ") || lower.startsWith("press ") -> {
                    val target = chunk.substringAfter(' ').trim()
                    if (target.isNotEmpty()) MacroStep(MacroActionType.CLICK_TEXT, target) else null
                }
                lower.startsWith("type ") || lower.startsWith("likho ") -> {
                    val target = chunk.substringAfter(' ').trim()
                    if (target.isNotEmpty()) MacroStep(MacroActionType.TYPE_TEXT, target) else null
                }
                lower.startsWith("open ") || lower.startsWith("launch ") || lower.startsWith("start ") -> {
                    val target = chunk.substringAfter(' ').trim()
                    if (target.isNotEmpty()) MacroStep(MacroActionType.OPEN_APP, target) else null
                }
                lower.endsWith(" kholo") -> {
                    val target = chunk.dropLast(" kholo".length).trim()
                    if (target.isNotEmpty()) MacroStep(MacroActionType.OPEN_APP, target) else null
                }
                else -> null
            }
        }.take(MAX_STEPS_PER_MACRO)
    }

    private fun parseMacro(trigger: String, rawJson: String): JarvishMacro? = runCatching {
        val arr = JSONArray(rawJson)
        val steps = (0 until arr.length()).mapNotNull { i ->
            arr.optJSONObject(i)?.let(MacroStep::fromJson)
        }
        if (steps.isEmpty()) null else JarvishMacro(trigger = trigger, steps = steps)
    }.getOrNull()

    private fun parsePoint(raw: String): Pair<Float, Float>? {
        val parts = raw.split(',').map { it.trim() }
        if (parts.size != 2) return null
        val x = parts[0].toFloatOrNull() ?: return null
        val y = parts[1].toFloatOrNull() ?: return null
        return x to y
    }

    private fun normalizeTrigger(input: String): String =
        input.trim().lowercase(Locale.ROOT).replace(MULTI_SPACE_REGEX, " ")

    companion object {
        const val PREF_NAME = "jarvish_macros"
        private const val MAX_STEPS_PER_MACRO = 12
        private val MULTI_SPACE_REGEX = Regex("\\s+")
        private val SAVE_MACRO_PREFIX_REGEX = Regex(
            "^(?:macro\\s+save\\s+karo|save\\s+macro|new\\s+macro|create\\s+macro|naya\\s+macro\\s+banao|macro\\s+banao)\\b",
            RegexOption.IGNORE_CASE,
        )
        private val DELETE_MACRO_PREFIX_REGEX = Regex(
            "^(?:macro\\s+delete\\s+karo|delete\\s+macro|remove\\s+macro|macro\\s+hatao)\\b",
            RegexOption.IGNORE_CASE,
        )
        private val FIRST_ACTION_REGEX = Regex(
            "\\b(?:open|launch|start|wait|delay|ruko|tap|click|press|type|likho|scroll|copy\\s+link|open\\s+link|back|home|build)\\b",
            RegexOption.IGNORE_CASE,
        )
        private val STEP_SEPARATOR_REGEX = Regex(",|;|\\s+(?:aur|and|phir|then)\\s+|\\s*->\\s*", RegexOption.IGNORE_CASE)

        @JvmStatic
        fun startWorkPreset(): List<MacroStep> = listOf(
            MacroStep(MacroActionType.OPEN_APP, "Chrome"),
            MacroStep(MacroActionType.WAIT_MS, "1000"),
            MacroStep(MacroActionType.BUILD_WORKSPACE, JarvishAppAndBuildHelper.TEMPLATE_COMPOSE),
        )

        @JvmStatic
        fun gamingSetupPreset(): List<MacroStep> = listOf(
            MacroStep(MacroActionType.OPEN_APP, "BGMI"),
            MacroStep(MacroActionType.WAIT_MS, "1000"),
            MacroStep(MacroActionType.HOME),
        )
    }
}
