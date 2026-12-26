package com.example.autopilot

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.util.Log
import com.example.automation.JarvishAppAndBuildHelper
import com.example.core.AutoPilotActionPlan
import com.example.core.JarvishGeminiBrain
import com.example.floating.JarvishInstantOrbService
import com.example.services.JarvishAccessibilityService
import com.example.services.JarvishMultiTouchMapper
import com.example.services.JarvishScreenCaptureService
import com.example.services.JarvishServiceBridge
import com.example.util.JarvishClipboardHelper
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.Locale

enum class AutoPilotDomain(val label: String) {
    GAME("GAME"),
    UPLOAD("UPLOAD"),
    SETTINGS("SETTINGS"),
    CODING("CODING"),
    VIDEO_EDIT("VIDEO"),
    ANIMATION("ANIME"),
    GENERAL("AUTO"),
}

/**
 * Hands-free, self-improvising autonomous agent ("Auto-Pilot Mode").
 *
 * Give one goal (voice or text) -> Jarvish exits its own screen, opens the target app
 * (Free Fire, CapCut, FlipaClip, Acode, etc.), observes live UI + screenshots, plans
 * the next step with self-improvising recovery when stuck, and executes single or
 * simultaneous MULTI-TOUCH combos (joystick + fire/jump, drawing paths, typing, clicks)
 * scaled in real time by the user's 1x..5x speed multiplier.
 */
class JarvishAutoPilotEngine private constructor(context: Context) {

    private val appContext: Context = context.applicationContext
    private val appHelper = JarvishAppAndBuildHelper(appContext)
    private val geminiBrain = JarvishGeminiBrain(appContext)
    private val appAtlas = com.example.training.JarvishAppAtlasStore.getInstance(appContext)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private var loopJob: Job? = null

    @Volatile
    private var paused: Boolean = false

    @Volatile
    private var speedMultiplier: Int = 2

    private var activeGoal: String = ""
    private var activeDomain: AutoPilotDomain = AutoPilotDomain.GENERAL
    private var activeTargetApp: String? = null
    private var startTimeMs: Long = 0L

    init {
        JarvishServiceBridge.onAutoPilotStopRequested = { stop("User stopped Auto-Pilot") }
        JarvishServiceBridge.onAutoPilotPauseToggleRequested = { togglePause() }
        JarvishServiceBridge.onAutoPilotSpeedChanged = { mult ->
            speedMultiplier = mult.coerceIn(1, 5)
            JarvishMultiTouchMapper.getInstance(appContext).setSpeedMultiplier(speedMultiplier)
        }
    }

    fun isRunning(): Boolean = loopJob?.isActive == true

    fun setSpeed(multiplier: Int) {
        val clamped = multiplier.coerceIn(1, 5)
        speedMultiplier = clamped
        JarvishServiceBridge.setAutoPilotSpeedMultiplier(clamped)
        JarvishMultiTouchMapper.getInstance(appContext).setSpeedMultiplier(clamped)
    }

    fun togglePause() {
        if (!isRunning()) return
        paused = !paused
        publishState(
            step = if (paused) "Paused — tap Resume" else "Resuming (${speedMultiplier}x)…",
            stepCount = JarvishServiceBridge.autoPilotState.value.stepCount,
            lastAction = if (paused) "Paused" else "Resumed",
        )
    }

    fun stop(reason: String = "Auto-Pilot band kar diya.") {
        val ranSteps = JarvishServiceBridge.autoPilotState.value.stepCount
        if (activeGoal.isNotBlank() && ranSteps > 0) {
            runCatching {
                com.example.brain.JarvishUnifiedCore.getInstance(appContext).recordEpisodeAsync(
                    domain = activeDomain.name.lowercase(Locale.ROOT),
                    intent = activeGoal,
                    targetAppOrSource = activeTargetApp ?: activeDomain.label,
                    stepsSummary = "$ranSteps steps at ${speedMultiplier}x · $reason",
                    succeeded = ranSteps >= 2,
                )
            }
        }
        loopJob?.cancel()
        loopJob = null
        paused = false
        JarvishServiceBridge.updateAutoPilotState(
            JarvishServiceBridge.AutoPilotState(
                isRunning = false,
                isPaused = false,
                goal = activeGoal,
                domain = activeDomain.label,
                targetApp = activeTargetApp,
                currentStep = reason,
                stepCount = ranSteps,
                speedMultiplier = speedMultiplier,
                lastAction = "Stopped",
                elapsedSec = elapsedSeconds(),
            ),
        )
        JarvishInstantOrbService.liveModeState.value = "IDLE"
        JarvishServiceBridge.publishDeviceAction(
            id = ACTION_ID,
            title = "Auto-Pilot",
            stage = reason,
            progressPercent = 100,
            isCompleted = true,
        )
    }

    /**
     * Starts a fresh autonomous goal run. Immediately returns a clear confirmation message
     * for chat/TTS while the live agent exits Jarvish and takes over visibly on screen.
     */
    fun startGoal(rawGoal: String, requestedSpeed: Int? = null): String {
        val goal = rawGoal.trim()
        if (goal.isEmpty()) {
            return "Sir, pehle bataiye kaunsa kaam ya game Auto-Pilot par chalana hai."
        }
        // Cancel any previous run cleanly
        loopJob?.cancel()
        paused = false
        activeGoal = goal
        activeDomain = detectDomain(goal.lowercase(Locale.ROOT))
        activeTargetApp = extractTargetApp(goal.lowercase(Locale.ROOT), activeDomain)
        startTimeMs = System.currentTimeMillis()

        if (requestedSpeed != null) {
            setSpeed(requestedSpeed)
        } else {
            // Let the AI itself own execution speed (1x-5x) based on live task complexity & risk
            JarvishServiceBridge.setAutoPilotAutoSpeed(true)
            val initialAuto = initialSpeedForDomain(activeDomain)
            speedMultiplier = initialAuto
            JarvishServiceBridge.setAutoPilotSpeedMultiplier(initialAuto, manualOverride = false)
            JarvishMultiTouchMapper.getInstance(appContext).setSpeedMultiplier(initialAuto)
        }

        // Ensure floating orb + Auto-Pilot HUD pill show immediately over any app
        JarvishInstantOrbService.start(
            context = appContext,
            mode = "THINKING",
            screenSharing = JarvishServiceBridge.isScreenSharing.value,
            amplitude = 0.45f,
        )
        JarvishServiceBridge.setOperatingMode(JarvishServiceBridge.JarvishOperatingMode.AUTOPILOT)

        val speedTag = if (JarvishServiceBridge.autoPilotAutoSpeed.value) "AI Auto ${speedMultiplier}x" else "${speedMultiplier}x"
        publishState(
            step = "Planning ${activeDomain.label}…",
            stepCount = 0,
            lastAction = "Starting ($speedTag)",
        )

        loopJob = scope.launch {
            runAutonomousLoop(goal, activeDomain, activeTargetApp)
        }

        val targetPhrase = activeTargetApp?.takeIf { it.isNotBlank() }?.let { "$it khol kar" } ?: "active screen par"
        return "Ji Sir, Auto-Pilot start! Speed control mere paas hai ($speedTag — kaam ke hisab se main khud 1x–5x adjust karunga). Main $targetPhrase step-by-step aur multi-touch se kaam shuru kar raha hoon."
    }

    private suspend fun runAutonomousLoop(
        goal: String,
        domain: AutoPilotDomain,
        targetApp: String?,
    ) {
        val recentActions = ArrayDeque<String>(12)
        var stepCount = 0
        var lastSignature = ""
        var stuckCount = 0
        var characterTried = false
        var playTried = false
        var scriptCopied = false

        try {
            // Prepare starter script on clipboard for coding/editing/animation domains
            val starterScript = buildStarterScript(domain, goal)
            if (starterScript != null && !scriptCopied) {
                copyToClipboard(starterScript)
                scriptCopied = true
            }

            // Wait briefly for Accessibility if already ON in Settings (avoids false Settings redirect)
            val initialService = JarvishAccessibilityService.awaitConnected(appContext, 1000L)

            // Phase 1: Exit Jarvish cleanly & launch the target app visibly
            publishState(
                step = targetApp?.let { "Opening $it…" } ?: "Exiting to Home…",
                stepCount = ++stepCount,
                lastAction = "Launching",
            )
            if (initialService != null && !initialService.isInsideExternalApp(appContext.packageName)) {
                initialService.performHome()
                delay(scaleDelay(320L))
            }

            if (!targetApp.isNullOrBlank()) {
                val launchedName = appHelper.launchAppByFuzzyName(targetApp)
                if (launchedName == null && initialService != null) {
                    initialService.exitCurrentAppAndSlideDrawer(openDrawer = true)
                    delay(scaleDelay(650L))
                    initialService.clickNodeByText(targetApp)
                }
                val settleMs = if (domain == AutoPilotDomain.GAME) 2_200L else 1_100L
                delay(scaleDelay(settleMs))
                recentActions.addLast("OPEN:$targetApp")
            }

            // Check Accessibility availability once after opening app
            val liveService = JarvishAccessibilityService.awaitConnected(appContext, 1000L)
            if (liveService == null) {
                val enabledInSettings = JarvishAccessibilityService.isEnabledInSettings(appContext)
                if (!enabledInSettings) {
                    stop("Auto-tap ke liye Accessibility optional hai (Settings se ON karein). Chat, voice aur Screen Share bina iske chalte hain.")
                    return
                }
            }

            // Phase 2: Continuous Observe -> Plan -> Self-Improvise -> Multi-Touch Act loop
            // High ceiling so games & full editing/upload workflows never cut off prematurely; user Stop ends anytime.
            val maxSteps = when (domain) {
                AutoPilotDomain.GAME -> 5_000
                AutoPilotDomain.UPLOAD, AutoPilotDomain.VIDEO_EDIT, AutoPilotDomain.ANIMATION, AutoPilotDomain.CODING -> 160
                else -> 120
            }
            var gameHudPhase = false

            while (scope.isActive && stepCount < maxSteps) {
                // Honor Pause cleanly
                while (paused && scope.isActive) {
                    delay(200L)
                }
                if (!scope.isActive) break

                val service = JarvishAccessibilityService.instance
                if (service == null) {
                    if (!JarvishAccessibilityService.isEnabledInSettings(appContext)) {
                        stop("Accessibility band ho gayi — Auto-Pilot paused")
                        return
                    }
                    publishState(
                        step = "Accessibility reconnect ho rahi hai…",
                        stepCount = stepCount,
                        lastAction = "Waiting",
                    )
                    delay(450L)
                    continue
                }

                val (liveW, liveH) = service.currentRealScreenBounds()

                // Request a fresh frame when Screen Share is active so Vision sees live games/canvases
                val capturedNow = if (JarvishServiceBridge.isScreenSharing.value) {
                    runCatching { JarvishScreenCaptureService.captureFrameNow(waitMs = scaleDelay(320L)) }.getOrNull()
                } else {
                    null
                }

                val currentPkg = service.getCurrentForegroundPackage().orEmpty()
                val screenMap = runCatching { service.formatInteractiveScreenMap(42) }.getOrDefault("")
                val latestFrame = JarvishServiceBridge.latestFrameJpeg.value
                val frameAgeMs = System.currentTimeMillis() - JarvishServiceBridge.lastFrameTimestamp.value
                val freshFrame = capturedNow ?: latestFrame?.takeIf { frameAgeMs in 0L..6_000L }

                val sig = "${currentPkg}|${screenMap.take(260)}|${freshFrame?.size ?: 0}"
                if (sig == lastSignature) {
                    stuckCount++
                } else {
                    stuckCount = 0
                    lastSignature = sig
                }

                // Decide next step: Learned App Atlas (0ms) -> AI Vision/Planner -> smart domain self-improviser
                val failedTokens = recentActions
                    .filter { it.startsWith("FAIL:") }
                    .map { it.removePrefix("FAIL:").lowercase(Locale.ROOT) }
                    .toSet()
                val learnedPlan = if (stuckCount < 2) {
                    appAtlas.findBestLearnedAction(
                        packageName = currentPkg,
                        domain = domain.label,
                        screenSignature = sig,
                        screenMap = screenMap,
                        excludeActions = failedTokens,
                    )
                } else {
                    null
                }

                JarvishInstantOrbService.liveModeState.value = "THINKING"
                val aiPlan = if (learnedPlan == null) {
                    geminiBrain.planAutoPilotStep(
                        goal = goal,
                        domain = domain.label,
                        currentPackage = currentPkg,
                        screenMap = screenMap,
                        jpegBytes = freshFrame,
                        recentActions = recentActions.toList(),
                        stuckCount = stuckCount,
                        speedMultiplier = speedMultiplier,
                        screenWidthPx = liveW.toInt().coerceAtLeast(1),
                        screenHeightPx = liveH.toInt().coerceAtLeast(1),
                    )
                } else {
                    null
                }

                val plan = learnedPlan ?: aiPlan ?: buildHeuristicPlan(
                    domain = domain,
                    screenMap = screenMap,
                    stepCount = stepCount,
                    stuckCount = stuckCount,
                    characterTried = characterTried,
                    playTried = playTried,
                    gameHudPhase = gameHudPhase,
                    starterScript = starterScript,
                ).also { fallback ->
                    if (fallback.targetText.equals("character", true)) characterTried = true
                    if (fallback.targetText.equals("start", true) || fallback.targetText.equals("play", true)) {
                        playTried = true
                        gameHudPhase = true
                    }
                    if (domain == AutoPilotDomain.GAME && stepCount >= 7) {
                        gameHudPhase = true
                    }
                }

                if (plan.isDone || plan.action == "DONE") {
                    stop(plan.reason.ifBlank { "Task complete ho gaya, Sir!" })
                    return
                }

                // AI-owned adaptive speed selection: adjusts 1x-5x automatically for precision vs turbo combat
                if (JarvishServiceBridge.autoPilotAutoSpeed.value) {
                    val chosenSpeed = chooseAdaptiveSpeed(domain, plan, stuckCount)
                    if (chosenSpeed != speedMultiplier) {
                        speedMultiplier = chosenSpeed
                        JarvishServiceBridge.setAutoPilotSpeedMultiplier(chosenSpeed, manualOverride = false)
                        JarvishMultiTouchMapper.getInstance(appContext).setSpeedMultiplier(chosenSpeed)
                    }
                }

                val speedBadge = if (JarvishServiceBridge.autoPilotAutoSpeed.value) "AI ${speedMultiplier}x" else "${speedMultiplier}x"
                JarvishInstantOrbService.liveModeState.value = "SPEAKING"
                val stepLabel = plan.reason.ifBlank { formatActionLabel(plan) }
                publishState(
                    step = stepLabel,
                    stepCount = ++stepCount,
                    lastAction = "${plan.action} ($speedBadge)",
                )
                JarvishServiceBridge.publishDeviceAction(
                    id = ACTION_ID,
                    title = "Auto-Pilot $speedBadge • ${domain.label}",
                    stage = "[$stepCount] $stepLabel",
                    progressPercent = ((stepCount * 100) / maxSteps.coerceAtLeast(1)).coerceIn(8, 96),
                )

                val ok = executePlan(service, plan, liveW, liveH)
                // Learn from real outcome immediately (reinforces winning buttons/multi-touch combos, demotes stuck ones)
                val actionSucceeded = ok && (stuckCount < 2)
                appAtlas.recordOutcome(
                    packageName = currentPkg,
                    domain = domain.label,
                    screenSignature = sig,
                    plan = plan,
                    succeeded = actionSucceeded,
                )
                val token = "${plan.action}:${plan.targetText.ifBlank { "xy" }}"
                recentActions.addLast(if (actionSucceeded) token else "FAIL:${plan.action}:${plan.targetText.lowercase(Locale.ROOT)}")
                if (recentActions.size > 10) recentActions.removeFirst()

                // Self-improvise briefly if action failed repeatedly
                if (!ok && stuckCount >= 2 && domain != AutoPilotDomain.GAME) {
                    service.scrollScreen(forward = true)
                }

                delay(cycleDelayMs(domain, plan.action))
            }

            if (scope.isActive) {
                stop("Auto-Pilot cycle complete ($stepCount steps)")
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            Log.e(TAG, "Auto-Pilot loop error", t)
            stop("Auto-Pilot ruk gaya: ${t.message ?: "error"}")
        }
    }

    private fun executePlan(
        service: JarvishAccessibilityService,
        plan: AutoPilotActionPlan,
        w: Float,
        h: Float,
    ): Boolean {
        val px = plan.x.coerceIn(0.02f, 0.98f) * w
        val py = plan.y.coerceIn(0.02f, 0.98f) * h
        val px2 = plan.x2.coerceIn(0.02f, 0.98f) * w
        val py2 = plan.y2.coerceIn(0.02f, 0.98f) * h
        val pts = plan.points.map { (nx, ny) ->
            (nx.coerceIn(0.02f, 0.98f) * w) to (ny.coerceIn(0.02f, 0.98f) * h)
        }
        val tapDur = scaledTapDuration()
        val swipeDur = scaledSwipeDuration(plan.durationMs)

        return runCatching {
            when (plan.action) {
                "TAP" -> service.performTap(px, py, tapDur)
                "LONG_PRESS" -> service.performMultiFingerHold(listOf(px to py), scaleDuration(plan.durationMs.coerceAtLeast(450L)))
                "SWIPE" -> service.performMultiFingerSwipe(
                    startPoints = listOf(px to py),
                    endPoints = listOf(px2 to py2),
                    durationMs = swipeDur,
                )
                "MULTI_TAP" -> {
                    val multi = if (pts.size >= 2) pts else listOf(px to py, (w * 0.78f) to (h * 0.72f))
                    service.performMultiFingerTap(multi, tapDur)
                }
                "MULTI_HOLD" -> {
                    val multi = if (pts.size >= 2) pts else listOf(px to py, (w * 0.78f) to (h * 0.72f))
                    service.performMultiFingerHold(multi, scaleDuration(plan.durationMs.coerceAtLeast(420L)))
                }
                "COMBO_SWIPE_TAP" -> {
                    val actionPts = if (pts.isNotEmpty()) pts else listOf((w * 0.84f) to (h * 0.68f))
                    service.performComboSwipeAndTap(
                        swipeStart = px to py,
                        swipeEnd = px2 to py2,
                        tapPoints = actionPts,
                        durationMs = swipeDur.coerceAtLeast(160L),
                    )
                }
                "DRAW_PATH" -> {
                    val pathPts = if (pts.size >= 2) pts else listOf(
                        (w * 0.30f) to (h * 0.45f),
                        (w * 0.50f) to (h * 0.36f),
                        (w * 0.68f) to (h * 0.50f),
                        (w * 0.48f) to (h * 0.62f),
                    )
                    service.performDrawPath(pathPts, scaleDuration(plan.durationMs.coerceAtLeast(360L)))
                }
                "CLICK_TEXT" -> {
                    if (plan.targetText.isNotBlank()) service.clickNodeByText(plan.targetText)
                    else service.performTap(px, py, tapDur)
                }
                "TYPE_TEXT" -> {
                    val txt = plan.inputText.ifBlank { plan.targetText }
                    if (txt.isNotBlank()) service.typeTextInFocusedOrMatchingField(txt) else false
                }
                "SCROLL_DOWN" -> service.scrollScreen(true)
                "SCROLL_UP" -> service.scrollScreen(false)
                "PINCH_IN" -> service.performPinchGesture(true)
                "PINCH_OUT" -> service.performPinchGesture(false)
                "BACK" -> service.performBack()
                "HOME" -> service.performHome()
                "WAIT" -> true
                else -> false
            }
        }.getOrDefault(false)
    }

    /**
     * Fast, reliable offline/fallback self-improviser when Gemini Vision is unavailable
     * or no screenshot is active yet. Handles popups, lobby selection, multi-touch gaming
     * joystick+fire combos, coding/editing project creation, and 2D animation strokes.
     */
    private fun buildHeuristicPlan(
        domain: AutoPilotDomain,
        screenMap: String,
        stepCount: Int,
        stuckCount: Int,
        characterTried: Boolean,
        playTried: Boolean,
        gameHudPhase: Boolean,
        starterScript: String?,
    ): AutoPilotActionPlan {
        val mapLower = screenMap.lowercase(Locale.ROOT)

        // 1. Universal popup/ad/dialog dismissal
        val popupTerms = listOf("skip", "close", "later", "not now", "cancel", "no thanks", "dismiss", "got it", "allow", "confirm", "ok")
        for (term in popupTerms) {
            if (mapLower.contains(term)) {
                return AutoPilotActionPlan(
                    action = "CLICK_TEXT",
                    targetText = term,
                    reason = "Popup close: $term",
                )
            }
        }

        // 2. Domain-specific smart autonomy
        return when (domain) {
            AutoPilotDomain.GAME -> when {
                !characterTried && mapLower.contains("character") -> AutoPilotActionPlan(
                    action = "CLICK_TEXT",
                    targetText = "character",
                    reason = "Character chun raha hoon",
                )
                !playTried && listOf("start", "play", "match", "battle", "go").any { mapLower.contains(it) } -> {
                    val matchTerm = listOf("start", "play", "match", "battle", "go").first { mapLower.contains(it) }
                    AutoPilotActionPlan(
                        action = "CLICK_TEXT",
                        targetText = matchTerm,
                        reason = "Match start kar raha hoon",
                    )
                }
                gameHudPhase || stepCount >= 5 -> {
                    // Simultaneous multi-touch gaming combo: left joystick move + right fire/jump/ability!
                    val pattern = stepCount % 4
                    when (pattern) {
                        0 -> AutoPilotActionPlan(
                            action = "COMBO_SWIPE_TAP",
                            x = 0.18f, y = 0.72f, x2 = 0.25f, y2 = 0.56f,
                            points = listOf(0.84f to 0.70f, 0.74f to 0.80f),
                            durationMs = 340L,
                            reason = "Multi-touch: Move + Fire",
                        )
                        1 -> AutoPilotActionPlan(
                            action = "COMBO_SWIPE_TAP",
                            x = 0.18f, y = 0.72f, x2 = 0.28f, y2 = 0.68f,
                            points = listOf(0.88f to 0.56f),
                            durationMs = 280L,
                            reason = "Multi-touch: Strafe + Jump",
                        )
                        2 -> AutoPilotActionPlan(
                            action = "SWIPE",
                            x = 0.62f, y = 0.45f, x2 = 0.42f, y2 = 0.43f,
                            durationMs = 220L,
                            reason = "Camera aim scan",
                        )
                        else -> AutoPilotActionPlan(
                            action = "MULTI_TAP",
                            points = listOf(0.84f to 0.70f, 0.78f to 0.55f),
                            durationMs = 110L,
                            reason = "Multi-touch: Fire + Scope",
                        )
                    }
                }
                stuckCount >= 2 -> AutoPilotActionPlan(
                    action = "TAP",
                    x = 0.50f, y = 0.84f,
                    reason = "Self-improvise: Continue tap",
                )
                else -> AutoPilotActionPlan(
                    action = "TAP",
                    x = 0.82f, y = 0.85f,
                    reason = "Start / lobby check",
                )
            }

            AutoPilotDomain.CODING -> when {
                mapLower.contains("new file") || mapLower.contains("new project") || mapLower.contains("create") -> AutoPilotActionPlan(
                    action = "CLICK_TEXT",
                    targetText = if (mapLower.contains("new file")) "new file" else "create",
                    reason = "New code file khol raha hoon",
                )
                stepCount <= 4 && !starterScript.isNullOrBlank() && mapLower.contains("edit") -> AutoPilotActionPlan(
                    action = "TYPE_TEXT",
                    inputText = starterScript,
                    reason = "Starter code type kar raha hoon",
                )
                mapLower.contains("run") -> AutoPilotActionPlan(
                    action = "CLICK_TEXT",
                    targetText = "run",
                    reason = "Code run kar raha hoon",
                )
                stuckCount >= 3 -> AutoPilotActionPlan(action = "DONE", reason = "Coding workspace ready hai!", isDone = true)
                else -> AutoPilotActionPlan(action = "TAP", x = 0.88f, y = 0.88f, reason = "New/Add button tap")
            }

            AutoPilotDomain.VIDEO_EDIT -> when {
                mapLower.contains("new project") -> AutoPilotActionPlan(
                    action = "CLICK_TEXT",
                    targetText = "new project",
                    reason = "New video project bana raha hoon",
                )
                mapLower.contains("add") || mapLower.contains("next") -> AutoPilotActionPlan(
                    action = "CLICK_TEXT",
                    targetText = if (mapLower.contains("next")) "next" else "add",
                    reason = "Clip add/next kar raha hoon",
                )
                stuckCount >= 3 -> AutoPilotActionPlan(action = "DONE", reason = "Video timeline ready hai!", isDone = true)
                else -> AutoPilotActionPlan(action = "SCROLL_DOWN", reason = "Options scan kar raha hoon")
            }

            AutoPilotDomain.ANIMATION -> when {
                mapLower.contains("new project") || mapLower.contains("create project") || mapLower.contains("canvas") -> AutoPilotActionPlan(
                    action = "CLICK_TEXT",
                    targetText = if (mapLower.contains("canvas")) "canvas" else "create",
                    reason = "Animation canvas bana raha hoon",
                )
                stepCount >= 3 -> {
                    val offset = ((stepCount % 5) - 2) * 0.04f
                    AutoPilotActionPlan(
                        action = "DRAW_PATH",
                        points = listOf(
                            (0.32f + offset) to 0.48f,
                            (0.46f + offset) to 0.36f,
                            (0.62f + offset) to 0.46f,
                            (0.50f + offset) to 0.60f,
                            (0.34f + offset) to 0.50f,
                        ),
                        durationMs = 480L,
                        reason = "2D keyframe stroke draw",
                    )
                }
                else -> AutoPilotActionPlan(action = "TAP", x = 0.50f, y = 0.85f, reason = "Create/Add tap")
            }

            AutoPilotDomain.UPLOAD -> when {
                mapLower.contains("upload a video") -> AutoPilotActionPlan(action = "CLICK_TEXT", targetText = "upload a video", reason = "Upload video option")
                mapLower.contains("no, it's not made for kids") -> AutoPilotActionPlan(action = "CLICK_TEXT", targetText = "no, it's not made for kids", reason = "Audience set")
                mapLower.contains("create a title") || mapLower.contains("title") || mapLower.contains("heading") -> AutoPilotActionPlan(
                    action = "TYPE_TEXT",
                    inputText = starterScript ?: activeGoal.take(65),
                    reason = "Heading / title likh raha hoon",
                )
                mapLower.contains("description") -> AutoPilotActionPlan(
                    action = "TYPE_TEXT",
                    inputText = "$activeGoal\n\n#viral #tutorial #4k",
                    reason = "Description likh raha hoon",
                )
                mapLower.contains("publish") || mapLower.contains("upload") -> AutoPilotActionPlan(
                    action = "CLICK_TEXT",
                    targetText = if (mapLower.contains("publish")) "publish" else "upload",
                    reason = "Project upload/publish",
                )
                mapLower.contains("next") -> AutoPilotActionPlan(action = "CLICK_TEXT", targetText = "next", reason = "Next upload step")
                mapLower.contains("create") -> AutoPilotActionPlan(action = "CLICK_TEXT", targetText = "create", reason = "Create/+ button tap")
                stuckCount >= 4 -> AutoPilotActionPlan(action = "DONE", reason = "Upload screen ready hai!", isDone = true)
                else -> AutoPilotActionPlan(action = "SCROLL_DOWN", reason = "Upload settings check")
            }

            AutoPilotDomain.SETTINGS -> when {
                listOf("graphics", "display", "controls", "sensitivity", "sound", "battery", "network", "settings").any { mapLower.contains(it) } -> {
                    val term = listOf("graphics", "display", "controls", "sensitivity", "sound", "battery", "network", "settings").first { mapLower.contains(it) }
                    AutoPilotActionPlan(action = "CLICK_TEXT", targetText = term, reason = "Setting open: $term")
                }
                stuckCount >= 3 -> AutoPilotActionPlan(action = "DONE", reason = "Settings check complete!", isDone = true)
                else -> AutoPilotActionPlan(action = "SCROLL_DOWN", reason = "Settings scan")
            }

            AutoPilotDomain.GENERAL -> when {
                stuckCount >= 3 -> AutoPilotActionPlan(action = "DONE", reason = "Action complete hua, Sir!", isDone = true)
                else -> AutoPilotActionPlan(action = "SCROLL_DOWN", reason = "Next screen item search")
            }
        }
    }

    private fun cycleDelayMs(domain: AutoPilotDomain, action: String): Long {
        if (action == "WAIT") return scaleDelay(900L)
        val base = when (domain) {
            AutoPilotDomain.GAME -> 760L
            AutoPilotDomain.ANIMATION -> 880L
            else -> 1_150L
        }
        return scaleDelay(base)
    }

    private fun scaleDelay(baseMs: Long): Long {
        val factor = when (speedMultiplier.coerceIn(1, 5)) {
            1 -> 1.35f
            2 -> 0.85f
            3 -> 0.55f
            4 -> 0.35f
            else -> 0.18f // 5x turbo!
        }
        return (baseMs * factor).toLong().coerceAtLeast(110L)
    }

    private fun scaleDuration(baseMs: Long): Long {
        val factor = when (speedMultiplier.coerceIn(1, 5)) {
            1 -> 1.15f
            2 -> 0.90f
            3 -> 0.70f
            4 -> 0.52f
            else -> 0.38f
        }
        return (baseMs * factor).toLong().coerceIn(35L, 2_500L)
    }

    private fun scaledTapDuration(): Long = when (speedMultiplier.coerceIn(1, 5)) {
        1 -> 95L
        2 -> 75L
        3 -> 55L
        4 -> 45L
        else -> 35L
    }

    private fun scaledSwipeDuration(requestedMs: Long): Long =
        scaleDuration(requestedMs.coerceIn(140L, 900L))

    private fun elapsedSeconds(): Int =
        if (startTimeMs <= 0L) 0 else ((System.currentTimeMillis() - startTimeMs) / 1000L).toInt().coerceAtLeast(0)

    private fun publishState(step: String, stepCount: Int, lastAction: String) {
        JarvishServiceBridge.updateAutoPilotState(
            JarvishServiceBridge.AutoPilotState(
                isRunning = true,
                isPaused = paused,
                goal = activeGoal,
                domain = activeDomain.label,
                targetApp = activeTargetApp,
                currentStep = step,
                stepCount = stepCount,
                speedMultiplier = speedMultiplier,
                lastAction = lastAction,
                elapsedSec = elapsedSeconds(),
            ),
        )
    }

    private fun formatActionLabel(plan: AutoPilotActionPlan): String = when (plan.action) {
        "COMBO_SWIPE_TAP" -> "Multi-touch move + action"
        "MULTI_TAP" -> "Multi-finger tap"
        "MULTI_HOLD" -> "Multi-finger hold"
        "DRAW_PATH" -> "Drawing path stroke"
        "CLICK_TEXT" -> "Tap '${plan.targetText.take(18)}'"
        "TYPE_TEXT" -> "Typing script"
        else -> plan.action.lowercase(Locale.ROOT).replace('_', ' ')
    }

    private fun copyToClipboard(text: String) {
        runCatching {
            val cm = appContext.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
            JarvishClipboardHelper.markInternalCopy(text)
            cm?.setPrimaryClip(ClipData.newPlainText("Jarvish Auto-Pilot Script", text))
        }
    }

    private fun detectDomain(lower: String): AutoPilotDomain = when {
        UPLOAD_KEYWORDS.any { lower.contains(it) } -> AutoPilotDomain.UPLOAD
        SETTINGS_KEYWORDS.any { lower.contains(it) } && !GAME_KEYWORDS.any { lower.contains(it) } -> AutoPilotDomain.SETTINGS
        GAME_KEYWORDS.any { lower.contains(it) } -> AutoPilotDomain.GAME
        ANIMATION_KEYWORDS.any { lower.contains(it) } -> AutoPilotDomain.ANIMATION
        VIDEO_KEYWORDS.any { lower.contains(it) } -> AutoPilotDomain.VIDEO_EDIT
        CODING_KEYWORDS.any { lower.contains(it) } -> AutoPilotDomain.CODING
        else -> AutoPilotDomain.GENERAL
    }

    /**
     * Dynamically resolves ANY installed app/game on the user's phone with zero single-game limit.
     * Supports PUBG, BGMI, Free Fire, COD, Rockstar/GTA, Minecraft, Roblox, YouTube Studio,
     * editors, 2D/3D/4K apps, IDEs, or any custom installed app by label match.
     */
    private fun extractTargetApp(lower: String, domain: AutoPilotDomain): String? {
        // 1. Dynamic scan across ALL installed launchable apps on this device first
        findInstalledAppMentioned(lower)?.let { return it }

        // 2. Common short aliases / brand names
        val aliases = listOf(
            "youtube studio" to "YT Studio",
            "yt studio" to "YT Studio",
            "youtube" to "YouTube",
            "free fire max" to "Free Fire MAX",
            "free fire" to "Free Fire",
            "bgmi" to "BGMI",
            "battlegrounds" to "BGMI",
            "pubg" to "PUBG",
            "call of duty" to "Call of Duty",
            "cod mobile" to "Call of Duty",
            "gta san andreas" to "San Andreas",
            "san andreas" to "San Andreas",
            "vice city" to "Vice City",
            "rockstar" to "GTA",
            "gta" to "GTA",
            "minecraft" to "Minecraft",
            "roblox" to "Roblox",
            "clash of clans" to "Clash of Clans",
            "clash royale" to "Clash Royale",
            "asphalt" to "Asphalt",
            "flipaclip" to "FlipaClip",
            "ibispaint" to "ibisPaint",
            "prisma3d" to "Prisma3D",
            "alight motion" to "Alight Motion",
            "capcut" to "CapCut",
            "kinemaster" to "KineMaster",
            "inshot" to "InShot",
            "acode" to "Acode",
            "termux" to "Termux",
            "spck" to "Spck",
            "sketchware" to "Sketchware",
            "canva" to "Canva",
            "picsart" to "PicsArt",
            "instagram" to "Instagram",
            "whatsapp" to "WhatsApp",
            "chrome" to "Chrome",
            "telegram" to "Telegram",
        )
        aliases.firstOrNull { (k, _) -> lower.contains(k) }?.let { return it.second }

        return when (domain) {
            AutoPilotDomain.UPLOAD -> "YouTube"
            AutoPilotDomain.SETTINGS -> "Settings"
            else -> null // Stay flexible — never force Free Fire when user meant another game/app!
        }
    }

    private fun findInstalledAppMentioned(lower: String): String? = runCatching {
        val pm = appContext.packageManager
        val launchIntent = android.content.Intent(android.content.Intent.ACTION_MAIN).apply {
            addCategory(android.content.Intent.CATEGORY_LAUNCHER)
        }
        val apps = pm.queryIntentActivities(launchIntent, 0)
        val ignoredGeneric = setOf("auto", "app", "apps", "home", "main", "screen", "search", "help", "file", "files", "data", "game", "play", "news", "talk", "chat", "call", "info")
        var bestLabel: String? = null
        var bestLen = 0
        for (ri in apps) {
            if (ri.activityInfo.packageName == appContext.packageName) continue
            val label = ri.loadLabel(pm).toString().trim()
            val lblLower = label.lowercase(Locale.ROOT)
            if (lblLower.length < 4 || lblLower in ignoredGeneric) continue
            val matchedWord = Regex("\\b${Regex.escape(lblLower)}\\b").containsMatchIn(lower)
            if (matchedWord && lblLower.length > bestLen) {
                bestLabel = label
                bestLen = lblLower.length
            }
        }
        bestLabel
    }.getOrNull()

    private fun initialSpeedForDomain(domain: AutoPilotDomain): Int = when (domain) {
        AutoPilotDomain.GAME -> 4
        AutoPilotDomain.ANIMATION, AutoPilotDomain.VIDEO_EDIT -> 3
        AutoPilotDomain.UPLOAD, AutoPilotDomain.SETTINGS -> 1
        AutoPilotDomain.CODING, AutoPilotDomain.GENERAL -> 2
    }

    /**
     * AI-owned adaptive speed selector (1x-5x).
     * Precision work & recovery drop to 1x; normal navigation runs 2x; editing/scroll runs 3x;
     * drawing & combat taps run 4x; simultaneous multi-touch gaming combos jump to 5x.
     */
    private fun chooseAdaptiveSpeed(
        domain: AutoPilotDomain,
        plan: AutoPilotActionPlan,
        stuckCount: Int,
    ): Int {
        if (stuckCount >= 2) return 1
        if (plan.action == "TYPE_TEXT" || domain == AutoPilotDomain.UPLOAD || domain == AutoPilotDomain.SETTINGS) {
            return if (plan.action == "SCROLL_DOWN" || plan.action == "SCROLL_UP") 2 else 1
        }
        if (domain == AutoPilotDomain.GAME) {
            return when (plan.action) {
                "COMBO_SWIPE_TAP", "MULTI_TAP", "MULTI_HOLD" -> 5
                "TAP", "SWIPE" -> 4
                "WAIT" -> 2
                else -> 3
            }
        }
        if (domain == AutoPilotDomain.ANIMATION || domain == AutoPilotDomain.VIDEO_EDIT) {
            return when (plan.action) {
                "DRAW_PATH" -> 4
                "SCROLL_DOWN", "SCROLL_UP", "SWIPE", "PINCH_IN", "PINCH_OUT" -> 3
                else -> 2
            }
        }
        return when (plan.action) {
            "SCROLL_DOWN", "SCROLL_UP" -> 3
            "CLICK_TEXT", "BACK", "HOME", "WAIT" -> 2
            else -> 2
        }
    }

    private fun buildStarterScript(domain: AutoPilotDomain, goal: String): String? = when (domain) {
        AutoPilotDomain.CODING -> "// Jarvish Auto-Pilot Code\n// Goal: $goal\nfun main() {\n    println(\"Ready!\")\n}"
        AutoPilotDomain.ANIMATION -> "2D/3D/4K Animation Plan: $goal\nFrame 1: Setup & Entry\nFrame 2: Main Action\nFrame 3: Climax & Resolution"
        AutoPilotDomain.UPLOAD -> goal.replace(Regex("(?i)(youtube|upload|par|pe|karo|video|heading|title|likho|auto pilot|autopilot)"), "").trim().take(65).ifBlank { "New Video Upload | Full Guide 4K" }
        else -> null
    }

    companion object {
        private const val TAG = "JarvishAutoPilot"
        private const val ACTION_ID = "autopilot_live"

        private val UPLOAD_KEYWORDS = listOf(
            "upload", "publish", "yt studio", "youtube studio", "heading likh",
            "title likh", "description likh", "thumbnail", "channel par dal", "youtube par dal",
        )
        private val SETTINGS_KEYWORDS = listOf(
            "settings setup", "setting setup", "multiple setting", "bash seting",
            "graphics setting", "sensitivity", "display setting", "battery setting", "configure",
        )
        private val GAME_KEYWORDS = listOf(
            "free fire", "freefire", "ff ", "bgmi", "pubg", "battlegrounds", "cod", "call of duty",
            "gta", "rockstar", "san andreas", "vice city", "rdr", "roblox", "minecraft",
            "asphalt", "carx", "ludo", "subway", "clash", "game", "gem",
            "khel", "khelna", "play", "match", "character", "crecter", "mission",
        )
        private val ANIMATION_KEYWORDS = listOf(
            "flipaclip", "animation", "animesh", "anime", "cartoon", "kartune",
            "2d", "3d", "4k", "human made", "stop motion", "blender", "maya",
            "ibispaint", "prisma", "draw", "sketch", "cgi", "vfx",
        )
        private val VIDEO_KEYWORDS = listOf(
            "capcut", "kinemaster", "alight motion", "inshot", "vn ",
            "video edit", "editing", "edit kar", "reel", "montage", "color grade", "export",
        )
        private val CODING_KEYWORDS = listOf(
            "acode", "termux", "spck", "sketchware", "coding", "koding",
            "code", "kod", "program", "script", "python", "kotlin", "html", "java",
            "c++", "cpp", "flutter", "dart", "sql", "javascript", "typescript",
        )

        @Volatile
        private var instance: JarvishAutoPilotEngine? = null

        @JvmStatic
        fun getInstance(context: Context): JarvishAutoPilotEngine =
            instance ?: synchronized(this) {
                instance ?: JarvishAutoPilotEngine(context).also { instance = it }
            }

        /** Extracts explicit speed like "speed 5x", "5x", "3 x", "spid 4" from any user prompt. */
        fun extractSpeedMultiplier(raw: String): Int? {
            val m = Regex("(?:speed|spid)?\\s*([1-5])\\s*x\\b", RegexOption.IGNORE_CASE).find(raw)
                ?: Regex("(?:speed|spid)\\s*([1-5])\\b", RegexOption.IGNORE_CASE).find(raw)
            return m?.groupValues?.getOrNull(1)?.toIntOrNull()?.coerceIn(1, 5)
        }

        fun isStopCommand(lower: String): Boolean =
            lower.contains("auto pilot band") || lower.contains("autopilot band") ||
                lower.contains("auto pilot stop") || lower.contains("autopilot stop") ||
                lower.contains("stop autopilot") || lower.contains("stop auto pilot") ||
                lower.contains("auto mode band") || lower.contains("ऑटो पायलट बंद")

        fun isExplicitAutoPilotTrigger(lower: String): Boolean {
            if (isStopCommand(lower)) return false
            return listOf(
                "auto pilot", "autopilot", "auto mode", "ek bar bol", "ek baar bol",
                "khud khelo", "khud khel", "khud karo", "khud edit", "khud code",
                "khud upload", "youtube par upload", "video upload karo", "project upload",
                "free fire khel", "bgmi khel", "pubg khel", "gta khel", "rockstar khel",
                "gem khel", "game khel", "self improv", "bina chhue", "na chu",
            ).any { lower.contains(it) }
        }

        /**
         * Distinguishes real hands-free goals ("Free Fire khelo", "YouTube par upload karo")
         * from conversational questions ("kya aapko skrin dikha", "हेलो", "kaise ho", "what is Java").
         * Questions MUST be answered by the Intelligence AI Brain even when Auto-Pilot tab is selected!
         */
        fun isActionableGoal(raw: String): Boolean {
            val lower = raw.trim().lowercase(Locale.ROOT)
            if (lower.isEmpty()) return false
            if (isExplicitAutoPilotTrigger(lower)) return true
            // Questions / greetings / screen checks / status requests are NEVER Auto-Pilot goals
            val questionStarts = listOf(
                "kya ", "क्या ", "kaun ", "कौन ", "kaise ", "kese ", "कैसे ", "kyu ", "kyun ", "kyon ", "क्यों ",
                "kab ", "कब ", "kaha ", "kahan ", "कहाँ ", "kitna ", "kitne ", "kitni ", "कितना ",
                "what ", "who ", "why ", "how ", "when ", "where ", "can you ", "do you ", "is ", "are ",
                "hello", "helo", "hlo", "hi", "hey", "namaste", "हेलो", "हैलो", "हाय", "नमस्ते",
            )
            if (lower.endsWith("?") || questionStarts.any { lower.startsWith(it) }) return false
            if (listOf("dikha", "dikh raha", "dikh rahi", "skrin", "screen par kya", "batao", "bataiye", "explain", "samjhao", "status").any { lower.contains(it) } &&
                !listOf("khel", "upload", "edit", "draw", "code", "banao", "setup", "install").any { lower.contains(it) }
            ) {
                return false
            }
            // Must contain a genuine task/app verb or domain target
            return (GAME_KEYWORDS + UPLOAD_KEYWORDS + SETTINGS_KEYWORDS + ANIMATION_KEYWORDS + VIDEO_KEYWORDS + CODING_KEYWORDS)
                .any { lower.contains(it) } ||
                listOf("kholo", "open ", "start ", "run ", "chala", "banao", "karo", "upload", "edit").any { lower.contains(it) }
        }
    }
}
