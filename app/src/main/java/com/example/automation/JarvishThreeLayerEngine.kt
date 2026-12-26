package com.example.automation

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.provider.Settings
import android.util.Log
import com.example.services.JarvishAccessibilityService
import com.example.services.JarvishServiceBridge
import com.example.util.JarvishClipboardHelper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.util.Locale

enum class ExitStrategy(val label: String) {
    EXIT_HOME("Home button (exit current app)"),
    EXIT_SLIDE_DRAWER("Slide swipe → App Drawer"),
    EXIT_BACK("Back step"),
    STAY_ON_SCREEN("Stay on current open screen"),
}

sealed interface Layer3Step {
    val label: String

    data class ExitScreen(val strategy: ExitStrategy, override val label: String) : Layer3Step
    data class OpenSystemFunction(val functionKey: String, override val label: String) : Layer3Step
    data class LaunchTargetApp(val appQuery: String, val fallbackApps: List<String>, override val label: String) : Layer3Step
    data class WaitForUiChange(val previousPackage: String?, override val label: String) : Layer3Step
    data class TapVisibleTarget(val synonyms: List<String>, override val label: String) : Layer3Step
    data class TypeOnScreen(val text: String, override val label: String) : Layer3Step
    data class ScrollOnce(val forward: Boolean, override val label: String) : Layer3Step
}

data class ThreeLayerPlan(
    val goalTitle: String,
    val layer1Tasks: List<String>,
    val exitStrategy: ExitStrategy,
    val destinationLabel: String,
    val functionsToOpen: List<String>,
    val steps: List<Layer3Step>,
    val scriptToCopy: String? = null,
)

data class ThreeLayerExecutionResult(
    val executed: Boolean,
    val completedSteps: Int,
    val totalSteps: Int,
    val replyText: String,
    val plan: ThreeLayerPlan,
)

/**
 * Jarvish 3-Layer Visible On-Screen Automation Engine:
 *
 *  - **Layer 1 (Planner — What to do):** Converts any Hindi/Hinglish/English prompt
 *    into a clear, visible step-by-step action script shown directly to the user.
 *  - **Layer 2 (Router — How/Where/Functions):** Decides how to exit the current app
 *    (Home / Back / Slide Drawer), which app/screen to open, and which Android functions
 *    need to be toggled or launched.
 *  - **Layer 3 (High-Speed Visible Executor):** Runs every step LIVE on the open screen
 *    via [JarvishAccessibilityService] with fast reactive window polling (no hidden background
 *    simulation, no blind 1.5s sleeps).
 */
class JarvishThreeLayerEngine(
    context: Context,
    private val appHelper: JarvishAppAndBuildHelper,
) {
    private val appContext: Context = context.applicationContext

    /**
     * Layer 1 + Layer 2: Builds the visible plan and navigation route from any user prompt.
     */
    fun buildPlan(
        rawPrompt: String,
        preparedScriptText: String? = null,
        preferHindi: Boolean = true,
    ): ThreeLayerPlan {
        val trimmed = rawPrompt.trim()
        val lower = trimmed.lowercase(Locale.ROOT)
        val service = JarvishAccessibilityService.instance
        val insideExternal = service?.isInsideExternalApp(appContext.packageName) == true

        // Detect exit strategy (Layer 2)
        val exitStrategy = when {
            lower.contains("slide") || lower.contains("slaid") || lower.contains("slatyed") -> ExitStrategy.EXIT_SLIDE_DRAWER
            lower.contains("back") || lower.contains("piche") || lower.contains("पीछे") -> ExitStrategy.EXIT_BACK
            insideExternal && !lower.contains("app khol") && !lower.contains("dusra app") && !lower.contains("open ") ->
                ExitStrategy.STAY_ON_SCREEN
            else -> ExitStrategy.EXIT_HOME
        }

        // Detect system functions requested (Layer 2)
        val functions = detectSystemFunctions(lower)

        // Detect destination app / workflow category (Layer 2)
        val category = detectCategory(lower)
        val explicitApp = extractExplicitAppName(lower)
        val fallbackApps = when (category) {
            TaskCategory.CARTOON_2D -> listOf("FlipaClip", "CapCut", "Alight Motion", "KineMaster", "Canva", "Notes")
            TaskCategory.CODING -> listOf("Acode", "Spck", "Termux", "Notes", "Keep", "Docs")
            TaskCategory.STORY -> listOf("Notes", "Keep", "Docs", "Word")
            TaskCategory.VIDEO -> listOf("CapCut", "VN", "KineMaster", "YouTube")
            TaskCategory.PHOTO -> listOf("Canva", "PicsArt", "Snapseed", "Gallery")
            TaskCategory.GENERAL -> emptyList()
        }
        val targetApp = explicitApp ?: fallbackApps.firstOrNull()

        // Extract folder / project / search query if present
        val projectName = extractProjectName(trimmed, category)
        val textToType = preparedScriptText?.takeIf { it.isNotBlank() }
            ?: if (category == TaskCategory.CARTOON_2D || category == TaskCategory.CODING || category == TaskCategory.STORY) {
                buildStarterScript(category, projectName ?: trimmed)
            } else {
                null
            }

        val steps = mutableListOf<Layer3Step>()
        val layer1Tasks = mutableListOf<String>()
        val currentPkg = service?.getCurrentForegroundPackage()

        // Step A: Exit current screen visibly (if leaving Jarvish or switching apps)
        if (exitStrategy != ExitStrategy.STAY_ON_SCREEN) {
            val exitLabel = when (exitStrategy) {
                ExitStrategy.EXIT_SLIDE_DRAWER -> "Slide swipe karke current screen se bahar & App Drawer kholna"
                ExitStrategy.EXIT_BACK -> "Back gesture se piche jaana"
                else -> "Current app se Home par bahar nikalna"
            }
            steps.add(Layer3Step.ExitScreen(exitStrategy, exitLabel))
            layer1Tasks.add(exitLabel)
        }

        // Step B: Open/activate requested Android system functions visibly
        for (fn in functions) {
            val fnLabel = "Function open/chalu karna: $fn"
            steps.add(Layer3Step.OpenSystemFunction(fn, fnLabel))
            layer1Tasks.add(fnLabel)
        }

        // Step C: Launch target app visibly on screen
        if (!targetApp.isNullOrBlank()) {
            val launchLabel = "Target app open karna: $targetApp"
            steps.add(
                Layer3Step.LaunchTargetApp(
                    appQuery = targetApp,
                    fallbackApps = fallbackApps.filter { !it.equals(targetApp, ignoreCase = true) },
                    label = launchLabel,
                ),
            )
            steps.add(Layer3Step.WaitForUiChange(currentPkg, "App screen open hone ka fast wait"))
            layer1Tasks.add(launchLabel)
        }

        // Step D: Navigate inside the open screen (Create / New / Folder / Profile / Settings / Search)
        if (lower.contains("profile") || lower.contains("account") || lower.contains("प्रोफाइल")) {
            val lbl = "Screen par Profile / Account par tap"
            steps.add(Layer3Step.TapVisibleTarget(listOf("profile", "you", "account", "me"), lbl))
            layer1Tasks.add(lbl)
        }
        if (lower.contains("setting") || lower.contains("सेटिंग")) {
            val lbl = "Screen par Settings par tap"
            steps.add(Layer3Step.TapVisibleTarget(listOf("settings", "setting", "options", "more options"), lbl))
            layer1Tasks.add(lbl)
        }
        if (lower.contains("search") || lower.contains("khoj") || lower.contains("सर्च")) {
            val lbl = "Screen par Search icon/bar par tap"
            steps.add(Layer3Step.TapVisibleTarget(listOf("search", "find"), lbl))
            layer1Tasks.add(lbl)
        }
        if (category != TaskCategory.GENERAL || lower.contains("folder") || lower.contains("foldar") ||
            lower.contains("project") || lower.contains("new") || lower.contains("naya")
        ) {
            val lbl = "Screen par New / Create / + button par tap"
            steps.add(
                Layer3Step.TapVisibleTarget(
                    synonyms = listOf("new project", "create project", "new folder", "create", "new", "add", "plus", "compose"),
                    label = lbl,
                ),
            )
            layer1Tasks.add(lbl)
        }

        // Step E: Type project name or starter script visibly on screen
        val typeValue = projectName?.takeIf { it.isNotBlank() } ?: textToType?.take(600)
        if (!typeValue.isNullOrBlank() && (lower.contains("folder") || lower.contains("foldar") ||
                lower.contains("project") || lower.contains("type") || lower.contains("taip") ||
                lower.contains("likh") || category != TaskCategory.GENERAL)
        ) {
            val lbl = "Open screen box mein script/naam type karna"
            steps.add(Layer3Step.TypeOnScreen(typeValue, lbl))
            layer1Tasks.add(lbl)
            if (projectName != null) {
                steps.add(
                    Layer3Step.TapVisibleTarget(
                        synonyms = listOf("create", "save", "ok", "done", "next"),
                        label = "Create / Save button confirm tap",
                    ),
                )
            }
        }

        // Ensure at least one visible step exists
        if (steps.isEmpty()) {
            steps.add(
                Layer3Step.TapVisibleTarget(
                    synonyms = listOf(trimmed.take(30)),
                    label = "Open screen par '$trimmed' dhoondh kar tap",
                ),
            )
            layer1Tasks.add("Open screen par requested item par tap")
        }

        val goalTitle = when {
            category == TaskCategory.CARTOON_2D -> "2D Cartoon Visible Workflow"
            category == TaskCategory.CODING -> "App Coding Visible Workflow"
            category == TaskCategory.STORY -> "Story Script Visible Workflow"
            category == TaskCategory.VIDEO -> "Video Editing Visible Workflow"
            category == TaskCategory.PHOTO -> "Photo Editing Visible Workflow"
            !targetApp.isNullOrBlank() -> "Live Action: $targetApp"
            functions.isNotEmpty() -> "System Functions: ${functions.joinToString(", ")}"
            else -> "Live Screen Script"
        }

        val destLabel = targetApp
            ?: if (functions.isNotEmpty()) functions.joinToString(" + ") else "Current Open Screen"

        return ThreeLayerPlan(
            goalTitle = goalTitle,
            layer1Tasks = layer1Tasks,
            exitStrategy = exitStrategy,
            destinationLabel = destLabel,
            functionsToOpen = functions,
            steps = steps,
            scriptToCopy = textToType,
        )
    }

    /**
     * Layer 3: Executes the planned script **visibly on the open screen** at high speed.
     */
    suspend fun executeOnScreen(
        plan: ThreeLayerPlan,
        preferHindi: Boolean = true,
    ): ThreeLayerExecutionResult = withContext(Dispatchers.IO) {
        val service = JarvishAccessibilityService.instance
        val actionId = "three_layer_exec"
        val logs = mutableListOf<String>()
        var completed = 0

        // Copy script to clipboard as backup so custom canvas apps can paste immediately
        if (!plan.scriptToCopy.isNullOrBlank()) {
            runCatching {
                val cm = appContext.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                JarvishClipboardHelper.markInternalCopy(plan.scriptToCopy)
                cm?.setPrimaryClip(ClipData.newPlainText("Jarvish 3-Layer Script", plan.scriptToCopy))
            }
        }

        val total = plan.steps.size.coerceAtLeast(1)
        for ((index, step) in plan.steps.withIndex()) {
            val pct = (((index + 1) * 100) / total).coerceIn(5, 99)
            JarvishServiceBridge.publishDeviceAction(
                id = actionId,
                title = plan.goalTitle,
                stage = "L3 [${index + 1}/$total] ${step.label}",
                progressPercent = pct,
            )

            val ok = when (step) {
                is Layer3Step.ExitScreen -> executeExit(service, step.strategy)
                is Layer3Step.OpenSystemFunction -> openSystemFunction(step.functionKey)
                is Layer3Step.LaunchTargetApp -> launchWithFallback(service, step.appQuery, step.fallbackApps)
                is Layer3Step.WaitForUiChange -> waitForWindowReady(service, step.previousPackage)
                is Layer3Step.TapVisibleTarget -> tapWithFastRetry(service, step.synonyms)
                is Layer3Step.TypeOnScreen -> typeVisibly(service, step.text)
                is Layer3Step.ScrollOnce -> service?.scrollScreen(step.forward) ?: false
            }

            if (ok) completed++
            val mark = if (ok) "✓" else "!"
            logs.add("$mark ${step.label}")
            Log.i(TAG, "L3 [${index + 1}/$total] $mark ${step.label}")
        }

        JarvishServiceBridge.publishDeviceAction(
            id = actionId,
            title = plan.goalTitle,
            stage = "Done ($completed/$total live steps)",
            progressPercent = 100,
            isCompleted = true,
        )

        val needsAccessibility = service == null &&
            plan.steps.any { it is Layer3Step.TapVisibleTarget || it is Layer3Step.TypeOnScreen || it is Layer3Step.ExitScreen }

        val reply = buildFormattedReport(
            plan = plan,
            stepLogs = logs,
            completed = completed,
            total = total,
            needsAccessibility = needsAccessibility,
            preferHindi = preferHindi,
        )

        ThreeLayerExecutionResult(
            executed = completed > 0,
            completedSteps = completed,
            totalSteps = total,
            replyText = reply,
            plan = plan,
        )
    }

    private suspend fun executeExit(service: JarvishAccessibilityService?, strategy: ExitStrategy): Boolean {
        if (service == null) return false
        val ok = when (strategy) {
            ExitStrategy.EXIT_HOME -> service.performHome()
            ExitStrategy.EXIT_SLIDE_DRAWER -> service.exitCurrentAppAndSlideDrawer(openDrawer = true)
            ExitStrategy.EXIT_BACK -> service.performBack()
            ExitStrategy.STAY_ON_SCREEN -> true
        }
        delay(220L)
        return ok
    }

    private suspend fun openSystemFunction(key: String): Boolean {
        val action = when (key.lowercase(Locale.ROOT)) {
            "wifi" -> Settings.ACTION_WIFI_SETTINGS
            "bluetooth" -> Settings.ACTION_BLUETOOTH_SETTINGS
            "accessibility" -> Settings.ACTION_ACCESSIBILITY_SETTINGS
            "display" -> Settings.ACTION_DISPLAY_SETTINGS
            "sound" -> Settings.ACTION_SOUND_SETTINGS
            "battery" -> Settings.ACTION_BATTERY_SAVER_SETTINGS
            "location" -> Settings.ACTION_LOCATION_SOURCE_SETTINGS
            "overlay" -> Settings.ACTION_MANAGE_OVERLAY_PERMISSION
            "airplane" -> Settings.ACTION_AIRPLANE_MODE_SETTINGS
            else -> Settings.ACTION_SETTINGS
        }
        val launched = runCatching {
            val intent = Intent(action).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            appContext.startActivity(intent)
            true
        }.getOrDefault(false)
        if (launched) delay(280L)
        return launched
    }

    private suspend fun launchWithFallback(
        service: JarvishAccessibilityService?,
        primary: String,
        fallbacks: List<String>,
    ): Boolean {
        val candidates = listOf(primary) + fallbacks
        for (name in candidates) {
            if (appHelper.launchAppByFuzzyName(name) != null) {
                return true
            }
        }
        // Final visible fallback: slide open drawer and tap matching icon label
        if (service != null) {
            service.exitCurrentAppAndSlideDrawer(openDrawer = true)
            delay(450L)
            for (name in candidates) {
                if (service.clickNodeByText(name)) return true
            }
        }
        return false
    }

    /**
     * High-speed reactive UI polling (120ms ticks up to 1.8s) instead of slow fixed sleeps.
     */
    private suspend fun waitForWindowReady(
        service: JarvishAccessibilityService?,
        previousPackage: String?,
    ): Boolean {
        if (service == null) {
            delay(250L)
            return true
        }
        val deadline = System.currentTimeMillis() + 1_800L
        while (System.currentTimeMillis() < deadline) {
            val nowPkg = service.getCurrentForegroundPackage()
            if (!nowPkg.isNullOrBlank() && nowPkg != previousPackage && nowPkg != appContext.packageName) {
                delay(180L)
                return true
            }
            delay(120L)
        }
        return true
    }

    private suspend fun tapWithFastRetry(
        service: JarvishAccessibilityService?,
        synonyms: List<String>,
    ): Boolean {
        if (service == null) return false
        // Pass 1: immediate high-speed scan
        for (term in synonyms) {
            if (term.isNotBlank() && service.clickNodeByText(term)) {
                delay(240L)
                return true
            }
        }
        // Pass 2: brief settle + one scroll if item is below fold
        delay(220L)
        service.scrollScreen(forward = true)
        delay(240L)
        for (term in synonyms) {
            if (term.isNotBlank() && service.clickNodeByText(term)) {
                delay(240L)
                return true
            }
        }
        return false
    }

    private suspend fun typeVisibly(
        service: JarvishAccessibilityService?,
        text: String,
    ): Boolean {
        if (service == null) return false
        val typed = service.typeTextInFocusedOrMatchingField(text)
        if (typed) delay(180L)
        return typed
    }

    private fun buildFormattedReport(
        plan: ThreeLayerPlan,
        stepLogs: List<String>,
        completed: Int,
        total: Int,
        needsAccessibility: Boolean,
        preferHindi: Boolean,
    ): String = buildString {
        append("⚡ ${plan.goalTitle}\n\n")
        append("Layer 1 · Kya karna hai (Script):\n")
        plan.layer1Tasks.forEachIndexed { idx, task ->
            append("${idx + 1}. $task\n")
        }
        append("\nLayer 2 · Route & Functions:\n")
        append("• Exit: ${plan.exitStrategy.label}\n")
        append("• Destination: ${plan.destinationLabel}\n")
        if (plan.functionsToOpen.isNotEmpty()) {
            append("• Functions: ${plan.functionsToOpen.joinToString(", ")}\n")
        }
        append("\nLayer 3 · Open Screen Live ($completed/$total):\n")
        stepLogs.forEach { append("$it\n") }
        if (!plan.scriptToCopy.isNullOrBlank()) {
            append("\nReady script clipboard mein copy hai.")
        }
        if (needsAccessibility) {
            append(
                if (preferHindi) "\n\nNote: Live taps aur auto-typing ke liye Settings → Accessibility mein Jarvish ON kijiye."
                else "\n\nNote: Enable Jarvish in Accessibility Settings for live visible screen taps and typing.",
            )
        }
    }.trim()

    private enum class TaskCategory {
        CARTOON_2D,
        CODING,
        STORY,
        VIDEO,
        PHOTO,
        GENERAL,
    }

    private fun detectCategory(lower: String): TaskCategory = when {
        listOf("cartoon", "kartune", "kartun", "cartun", "2d", "animation", "animesh", "flipaclip").any { it in lower } ->
            TaskCategory.CARTOON_2D
        listOf("code", "kod", "cod", "coding", "koding", "script", "python", "kotlin", "html", "java").any { it in lower } ->
            TaskCategory.CODING
        listOf("kahani", "story", "katha", "novel").any { it in lower } ->
            TaskCategory.STORY
        listOf("video", "vidio", "reel", "capcut", "kinemaster", "editing").any { it in lower } ->
            TaskCategory.VIDEO
        listOf("photo", "foto", "poster", "thumbnail", "canva", "picsart").any { it in lower } ->
            TaskCategory.PHOTO
        else -> TaskCategory.GENERAL
    }

    private fun detectSystemFunctions(lower: String): List<String> = buildList {
        if ("wifi" in lower || "wi-fi" in lower) add("wifi")
        if ("bluetooth" in lower || "bt " in lower) add("bluetooth")
        if ("accessibility" in lower) add("accessibility")
        if ("overlay" in lower) add("overlay")
        if ("location" in lower || "gps" in lower) add("location")
        if ("battery" in lower) add("battery")
        if ("sound" in lower || "volume" in lower) add("sound")
        if ("display" in lower || "brightness" in lower) add("display")
        if ("airplane" in lower || "flight mode" in lower) add("airplane")
    }

    private fun extractExplicitAppName(lower: String): String? {
        val knownApps = listOf(
            "flipaclip", "capcut", "alight motion", "kinemaster", "canva",
            "notes", "keep", "docs", "whatsapp", "youtube", "chrome",
            "instagram", "picsart", "snapseed", "acode", "termux", "gallery",
        )
        return knownApps.firstOrNull { lower.contains(it) }
    }

    private fun extractProjectName(raw: String, category: TaskCategory): String? {
        val m = Regex("(?:folder|foldar|project|naam|name)\\s+([A-Za-z0-9_\\- ]{2,28})", RegexOption.IGNORE_CASE)
            .find(raw)
        return m?.groupValues?.getOrNull(1)?.trim()
            ?: when (category) {
                TaskCategory.CARTOON_2D -> "Jarvish_2D_Cartoon"
                TaskCategory.CODING -> "Jarvish_Code_Project"
                TaskCategory.STORY -> "Jarvish_Story"
                else -> null
            }
    }

    private fun buildStarterScript(category: TaskCategory, title: String): String = when (category) {
        TaskCategory.CARTOON_2D ->
            "2D Cartoon Plan ($title)\nScene 1: Opening shot + Hero entry\nScene 2: Main dialogue & motion keyframes (12 fps)\nScene 3: Ending punchline + background music"
        TaskCategory.CODING ->
            "// Starter code outline for $title\n// 1. Setup main UI\n// 2. Add button & click handler\n// 3. Test live on device"
        TaskCategory.STORY ->
            "Kahani Title: $title\nShuruaat: Character intro\nMod: Main challenge\nAnt: Inspiring ending"
        else -> title
    }

    companion object {
        private const val TAG = "JarvishThreeLayer"

        fun shouldHandlePrompt(lower: String): Boolean {
            if (lower.length < 3) return false
            // Writing scripts, stories, code, or explaining logic belongs to Gemini AI — NOT a 3-line stub!
            val isWritingOnly = listOf("likho", "likh do", "likh kar", "likhne", "write ", "samjhao", "explain", "logic", "lojik", "kahani", "story")
                .any { lower.contains(it) } &&
                !listOf("3 layer", "3 leyar", "three layer", "screen par", "scrin par", "type karo", "taip karo", "app khol", "bahar nikal").any { lower.contains(it) }
            if (isWritingOnly) return false

            val explicitTriggers = listOf(
                "3 layer", "3 leyar", "three layer", "layer plan",
                "script chala",
                "open screen", "khula screen", "screen par", "scrin par",
                "hay spid", "high speed",
                "app se bahar", "bahar nikal", "bahar nikl",
                "folder bana", "foldar bana",
            )
            if (explicitTriggers.any { lower.contains(it) }) return true

            val hasMultiStepIntent = (lower.contains("khol") || lower.contains("open")) &&
                (lower.contains("setting") || lower.contains("profile") || lower.contains("wifi") ||
                    lower.contains("bluetooth") || lower.contains("folder") ||
                    lower.contains("type") || lower.contains("taip") ||
                    lower.contains("slide") || lower.contains("slaid"))
            return hasMultiStepIntent && (lower.contains("aur") || lower.contains("ur ") || lower.contains("phir") || lower.contains("then") || lower.contains("and "))
        }
    }
}
