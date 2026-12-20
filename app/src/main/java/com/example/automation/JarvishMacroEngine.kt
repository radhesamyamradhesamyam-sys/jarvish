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
