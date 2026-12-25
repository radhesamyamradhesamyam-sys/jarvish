package com.example.ai

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.net.Uri
import android.os.BatteryManager
import android.provider.AlarmClock
import android.provider.MediaStore
import android.provider.Settings
import com.example.LearningResult
import com.example.UshaBinaryBridge
import com.example.UshaLearningAndServer
import com.example.UshaSettingsManager
import com.example.automation.JarvishAppAndBuildHelper
import com.example.automation.JarvishDailyActionsHelper
import com.example.automation.JarvishMacroEngine
import com.example.automation.JarvishSystemExecutor
import com.example.background.JarvishTaskExecutor
import com.example.services.JarvishAccessibilityService
import com.example.services.JarvishNotifier
import com.example.services.JarvishScreenCaptureService
import com.example.services.JarvishServiceBridge
import com.example.util.JarvishClipboardHelper
import kotlinx.coroutines.withContext
import java.text.DecimalFormat
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs

data class ScreenContextSnapshot(
    val textNodes: List<String> = emptyList(),
    val frameJpegBytes: ByteArray? = null,
) {
    val hasContent: Boolean
        get() = textNodes.isNotEmpty() || frameJpegBytes != null
}

data class HybridBrainResult(
    val replyText: String,
    val executedDeviceCommand: Boolean = false,
    val playDoneClipOnly: Boolean = false,
    val openCanvas: Boolean = false,
    val isPlaceholderAi: Boolean = false,
    val learnedSkillChanged: Boolean = false,
    val emotion: String = "NEUTRAL",
)

/**
 * Unified native-binary-first command router for 1Usha:
 * 1. Routes every query through `UshaBinaryBridge.safeDispatch(...)` (O(1) 64-bit FNV-1a
 *    native C++ dispatch in `lib1usha_engine.so`).
 * 2. Executes local device commands immediately (torch via CameraManager, math in C++,
 *    installed app launch, System Settings, Accessibility tap/type/swipe/multi-touch,
 *    and screen reading via MediaProjection + Accessibility nodes).
 * 3. Falls back on `NET_QUERY` to connection-pooled OkHttp DuckDuckGo / Wikipedia lookup
 *    (zero API key required), then local AiRepository if offline.
 */
class JarvishHybridBrain(
    private val context: Context,
    private val aiRepository: AiRepository,
    private val webLookupClient: UshaWebLookupClient = UshaWebLookupClient(),
    private val remoteServerClient: UshaRemoteServerClient = UshaRemoteServerClient(),
    private val settingsManager: UshaSettingsManager? = null,
    private val learningAndServer: UshaLearningAndServer? = null,
    private val appAndBuildHelper: JarvishAppAndBuildHelper = JarvishAppAndBuildHelper(context),
    private val macroEngine: JarvishMacroEngine? = null,
    private val smartBrain: JarvishSmartBrain = JarvishSmartBrain(context, webLookupClient),
    private val systemExecutor: JarvishSystemExecutor = JarvishSystemExecutor(context, appAndBuildHelper, macroEngine),
    private val visionAnalyzer: JarvishVisionAnalyzer = JarvishVisionAnalyzer(context),
    private val dailyActionsHelper: JarvishDailyActionsHelper = JarvishDailyActionsHelper(context),
    private val dailyBriefing: JarvishDailyBriefing = JarvishDailyBriefing(context, smartBrain),
    private val masterOrchestrator: com.example.automation.JarvishMasterOrchestrator =
        com.example.automation.JarvishMasterOrchestrator(
            context = context,
            settingsManager = settingsManager ?: UshaSettingsManager(context),
        ),
    private val pcLink: com.example.automation.JarvishPcLink =
        com.example.automation.JarvishPcLink(
            context = context,
            settingsManager = settingsManager ?: UshaSettingsManager(context),
        ),
    private val appFactoryClient: com.example.automation.JarvishAppFactoryClient =
        com.example.automation.JarvishAppFactoryClient(
            context = context,
            settingsManager = settingsManager ?: UshaSettingsManager(context),
        ),
    private val geminiBrain: com.example.core.JarvishGeminiBrain =
        com.example.core.JarvishGeminiBrain(context),
    private val biometricVault: com.example.security.JarvishBiometricVault =
        com.example.security.JarvishBiometricVault(context),
    private val projectHub: com.example.automation.JarvishProjectAndDeviceHub =
        com.example.automation.JarvishProjectAndDeviceHub(context, masterOrchestrator, pcLink),
    private val screenActionPipeline: com.example.automation.JarvishScreenActionPipeline =
        com.example.automation.JarvishScreenActionPipeline(
            context = context,
            appHelper = appAndBuildHelper,
            macroEngine = macroEngine,
            dailyActionsHelper = dailyActionsHelper,
            biometricVault = biometricVault,
        ),
    private val enterpriseMemoryHub: com.example.brain.JarvishEnterpriseMemoryHub? = null,
    private val localBrain: JarvishLocalBrain = JarvishLocalBrain(context, settingsManager ?: UshaSettingsManager(context)),
    private val dataEngine: JarvishDataEngine = JarvishDataEngine(context),
    private val backgroundProjectWorker: com.example.automation.JarvishBackgroundProjectWorker? = null,
    private val autonomousWorkflowRunner: com.example.automation.JarvishAutonomousWorkflowRunner? = null,
    private val neuralMesh: com.example.neural.JarvishNeuralMesh? = null,
    private val n8nEngine: com.example.neural.JarvishN8nWorkflowEngine? = null,
    private val microCluster: com.example.server.JarvishMicroCluster? = null,
    private val localApiServer: com.example.server.JarvishLocalApiServer? = null,
    private val botIdManager: com.example.bot.JarvishBotIdManager? = null,
    private val threeLayerEngine: com.example.automation.JarvishThreeLayerEngine? = null,
) {
    private val appContext = context.applicationContext

    private val trainingEngine: com.example.training.JarvishTrainingEngine =
        com.example.training.JarvishTrainingEngine.getInstance(context)

    init {
        // Silently seed Java/Python/C++/HTML/Project-Logic/Books/Editing/World pack into Room RAG once
        trainingEngine.ensureSeededAsync()
        // Permanently cache every live web search result so Jarvish learns from real usage
        dataEngine.onWebResult = { query, text, source, _ ->
            trainingEngine.cacheWebFactAsync(query, source, text)
        }
        masterOrchestrator.setLocalTaskRunner { rawSubCommand, _ ->
            val screenStep = smartBrain.tryHandleOutsideScreenCommand(rawSubCommand, ResponseMode.TEXT)
            if (screenStep is SmartBrainStep.Reply) {
                return@setLocalTaskRunner screenStep.response
            }
            val daily = dailyActionsHelper.tryHandleCommand(rawSubCommand)
            if (daily.handled) {
                return@setLocalTaskRunner daily.replyText
            }
            val exec = runCatching {
                kotlinx.coroutines.runBlocking { systemExecutor.execute(rawSubCommand) }
            }.getOrNull()
            if (exec?.executed == true) exec.label ?: "Done" else null
        }
    }

    suspend fun testWindowsPcConnection(): com.example.automation.PcLinkResult =
        pcLink.sendToWindowsPcSuspend("ping")

    private fun handleAutonomousSystemControl(raw: String): Pair<String, String>? {
        val lower = raw.trim().lowercase(Locale.ROOT)
        if (lower.isEmpty()) return null

        // Theme switching (Pearl Light / Obsidian Dark)
        when {
            lower.contains("dark mode") || lower.contains("dark theme") || lower.contains("obsidian mode") ||
                lower.contains("obsidian theme") || lower.contains("night mode") -> {
                JarvishServiceBridge.onThemeChangeRequested?.invoke(true)
                settingsManager?.setHudDarkMode(true)
                return "Ji Boss, Obsidian Dark HUD theme active kar diya hai." to "SERIOUS"
            }
            lower.contains("light mode") || lower.contains("light theme") || lower.contains("white mode") ||
                lower.contains("pearl mode") || lower.contains("day mode") -> {
                JarvishServiceBridge.onThemeChangeRequested?.invoke(false)
                settingsManager?.setHudDarkMode(false)
                return "Ji Boss, Clean Pearl White theme active kar diya hai." to "HAPPY"
            }
            lower == "toggle theme" || lower.contains("theme change") || lower.contains("theme badlo") ||
                lower.contains("switch theme") -> {
                JarvishServiceBridge.onThemeChangeRequested?.invoke(null)
                return "Ji Boss, theme switch kar diya hai." to "HAPPY"
            }
        }

        // Clear conversation history
        if (lower == "clear chat" || lower == "clear chats" || lower == "clear history" ||
            lower.contains("delete all chat") || lower.contains("sab chat delete") ||
            lower.contains("saare chat") || lower.contains("chat saaf karo") ||
            lower.contains("history clear karo") || lower.contains("clear all conversation")
        ) {
            JarvishServiceBridge.onClearChatsRequested?.invoke()
            return "Ji Boss, saari saved conversations clear kar di hain." to "SERIOUS"
        }

        // Autonomous voice speed, pitch, and language adjustments
        val currentSpeed = settingsManager?.getVoiceSpeed() ?: UshaSettingsManager.DEFAULT_SPEED
        val currentPitch = settingsManager?.getVoicePitch() ?: UshaSettingsManager.DEFAULT_PITCH
        when {
            lower.contains("speak faster") || lower.contains("talk faster") || lower.contains("tez bolo") ||
                lower.contains("fast bolo") || lower.contains("speed badhao") -> {
                val next = (currentSpeed + 0.15f).coerceIn(UshaSettingsManager.MIN_SPEED, UshaSettingsManager.MAX_SPEED)
                JarvishServiceBridge.onVoiceTuningRequested?.invoke(null, next, null)
                settingsManager?.setVoiceSpeed(next)
                return "Ji Boss, meri voice speed tez kar di hai (${String.format(Locale.US, "%.2f", next)}x)." to "EXCITED"
            }
            lower.contains("speak slower") || lower.contains("talk slower") || lower.contains("dheere bolo") ||
                lower.contains("slow bolo") || lower.contains("speed kam") -> {
                val next = (currentSpeed - 0.15f).coerceIn(UshaSettingsManager.MIN_SPEED, UshaSettingsManager.MAX_SPEED)
                JarvishServiceBridge.onVoiceTuningRequested?.invoke(null, next, null)
                settingsManager?.setVoiceSpeed(next)
                return "Ji Boss, ab main dheere aur clear bolunga (${String.format(Locale.US, "%.2f", next)}x)." to "CARING"
            }
            lower.contains("deep voice") || lower.contains("bhaari aawaz") || lower.contains("bhari aawaz") ||
                lower.contains("lower pitch") -> {
                val next = (currentPitch - 0.10f).coerceIn(UshaSettingsManager.MIN_PITCH, UshaSettingsManager.MAX_PITCH)
                JarvishServiceBridge.onVoiceTuningRequested?.invoke(next, null, null)
                settingsManager?.setVoicePitch(next)
                return "Ji Boss, voice pitch aur deep set kar di hai." to "SERIOUS"
            }
            lower.contains("reset voice") || lower.contains("normal voice") || lower.contains("normal speed") -> {
                val defPitch = UshaSettingsManager.DEFAULT_PITCH
                val defSpeed = UshaSettingsManager.DEFAULT_SPEED
                JarvishServiceBridge.onVoiceTuningRequested?.invoke(defPitch, defSpeed, null)
                settingsManager?.setVoicePitch(defPitch)
                settingsManager?.setVoiceSpeed(defSpeed)
                return "Ji Boss, voice pitch aur speed default autonomous mode par reset kar di hai." to "NEUTRAL"
            }
            lower.contains("hindi mein bolo") || lower.contains("switch to hindi") ||
                lower.contains("speak in hindi") || lower == "hindi mode" -> {
                JarvishServiceBridge.onVoiceTuningRequested?.invoke(null, null, "hi-IN")
                settingsManager?.setVoiceLanguage("hi-IN")
                return "जी बॉस, अब मैं हिन्दी में बात करूँगा।" to "HAPPY"
            }
            lower.contains("english mein bolo") || lower.contains("switch to english") ||
                lower.contains("speak in english") || lower == "english mode" -> {
                JarvishServiceBridge.onVoiceTuningRequested?.invoke(null, null, "en-IN")
                settingsManager?.setVoiceLanguage("en-IN")
                return "Yes Boss, switching to English voice mode." to "HAPPY"
            }
        }
        return null
    }

    suspend fun process(
        userInput: String,
        languageTag: String = "en-IN",
        skillDepth: Int = 0,
        attachmentUri: String? = null,
        attachmentType: String? = null,
        isVoiceMode: Boolean = false,
        onPartialChunk: ((com.example.core.JarvishResponseChunk) -> Unit)? = null,
    ): HybridBrainResult = withContext(JarvishTaskExecutor.dispatcher) {
        val trimmed = userInput.trim()
        val responseMode = if (isVoiceMode) ResponseMode.VOICE else ResponseMode.TEXT
        val preferHindi = languageTag.startsWith("hi") || trimmed.any { it in '\u0900'..'\u097F' }

        fun finalizeResult(
            result: HybridBrainResult,
            recordTopic: String? = null,
            recordIntent: BrainIntent? = null,
            recordActionHint: String? = null,
        ): HybridBrainResult {
            val formattedText = if (isVoiceMode) {
                JarvishResponseFormatter.formatForVoice(result.replyText, JarvishSmartBrain.MAX_VOICE_WORDS)
                    .ifBlank { result.replyText }
            } else {
                JarvishResponseFormatter.cleanTextKeepingLines(result.replyText)
                    .ifBlank { result.replyText }
            }
            if (skillDepth == 0 && recordIntent != null) {
                smartBrain.recordTurn(
                    userInput = trimmed,
                    assistantReply = formattedText,
                    topic = recordTopic,
                    intent = recordIntent,
                    actionHint = recordActionHint,
                )
            }
            return result.copy(replyText = formattedText)
        }

        // Dual-Mode Auto-Pilot router (Mode 2: one prompt -> hands-free autonomous execution)
        if (skillDepth == 0 && trimmed.isNotBlank() && attachmentUri.isNullOrBlank()) {
            val lowerAuto = trimmed.lowercase(Locale.ROOT)
            val autoPilotEngine = com.example.autopilot.JarvishAutoPilotEngine.getInstance(appContext)
            val requestedSpeed = com.example.autopilot.JarvishAutoPilotEngine.extractSpeedMultiplier(trimmed)

            if (com.example.autopilot.JarvishAutoPilotEngine.isStopCommand(lowerAuto)) {
                autoPilotEngine.stop("Auto-Pilot band kar diya, Sir.")
                return@withContext finalizeResult(
                    HybridBrainResult(
                        replyText = "Ji Sir, Auto-Pilot band kar diya hai.",
                        executedDeviceCommand = true,
                        emotion = "SERIOUS",
                    ),
                    recordTopic = "Auto-Pilot",
                    recordIntent = BrainIntent.ACTION,
                )
            }

            // Pure speed command like "speed 5x" or "spid 3"
            val isPureSpeedCmd = requestedSpeed != null &&
                lowerAuto.length <= 18 &&
                (lowerAuto.contains("speed") || lowerAuto.contains("spid") || lowerAuto.endsWith("x"))
            if (isPureSpeedCmd) {
                autoPilotEngine.setSpeed(requestedSpeed!!)
                return@withContext finalizeResult(
                    HybridBrainResult(
                        replyText = "Ji Sir, Auto-Pilot aur multi-touch speed ${requestedSpeed}x set kar di hai.",
                        executedDeviceCommand = true,
                        emotion = "EXCITED",
                    ),
                    recordTopic = "Auto-Pilot",
                    recordIntent = BrainIntent.ACTION,
                )
            }

            val inAutoPilotMode = JarvishServiceBridge.operatingMode.value ==
                JarvishServiceBridge.JarvishOperatingMode.AUTOPILOT
            val explicitTrigger = com.example.autopilot.JarvishAutoPilotEngine.isExplicitAutoPilotTrigger(lowerAuto)
            if (inAutoPilotMode || explicitTrigger) {
                val reply = autoPilotEngine.startGoal(trimmed, requestedSpeed)
                return@withContext finalizeResult(
                    HybridBrainResult(
                        replyText = reply,
                        executedDeviceCommand = true,
                        emotion = "EXCITED",
                    ),
                    recordTopic = "Auto-Pilot",
                    recordIntent = BrainIntent.ACTION,
                )
            }

            // Unified Core Mind ("One Single Mind" — movie-style connected memory graph + Dream Consolidation)
            if (com.example.brain.JarvishUnifiedCore.isConsolidateCommand(lowerAuto)) {
                val report = trainingEngine.getUnifiedCore().consolidateAllMemories()
                return@withContext finalizeResult(
                    HybridBrainResult(
                        replyText = report.formattedSummary,
                        executedDeviceCommand = true,
                        emotion = "EXCITED",
                    ),
                    recordTopic = "Unified Core Mind",
                    recordIntent = BrainIntent.ACTION,
                )
            }
            if (com.example.brain.JarvishUnifiedCore.isStatusCommand(lowerAuto)) {
                val report = trainingEngine.getUnifiedCore().getCoreMindReport()
                return@withContext finalizeResult(
                    HybridBrainResult(
                        replyText = report,
                        executedDeviceCommand = false,
                        emotion = "HAPPY",
                    ),
                    recordTopic = "Unified Core Mind",
                    recordIntent = BrainIntent.FACTUAL,
                )
            }

            // Live 5-Step Internet Data Sync commands ("internet data step karo", "aage badho", "next step")
            if (com.example.training.JarvishLiveInternetPipeline.isFullSyncCommand(lowerAuto)) {
                val report = trainingEngine.runLiveInternetSync(preferHindi = preferHindi)
                return@withContext finalizeResult(
                    HybridBrainResult(
                        replyText = report,
                        executedDeviceCommand = true,
                        emotion = "EXCITED",
                    ),
                    recordTopic = "Live Internet Sync",
                    recordIntent = BrainIntent.ACTION,
                )
            }
            if (com.example.training.JarvishLiveInternetPipeline.isNextStepCommand(lowerAuto)) {
                val stepReport = trainingEngine.runNextInternetStep(preferHindi = preferHindi)
                return@withContext finalizeResult(
                    HybridBrainResult(
                        replyText = stepReport,
                        executedDeviceCommand = true,
                        emotion = "EXCITED",
                    ),
                    recordTopic = "Live Internet Sync",
                    recordIntent = BrainIntent.ACTION,
                )
            }

            // Explicit Training & App UI Atlas commands ("jarvish ko train karo", "python sikho", "training status", "free fire map dikhao")
            if (com.example.training.JarvishTrainingEngine.isFullTrainCommand(lowerAuto)) {
                val report = trainingEngine.trainFullCurriculum(preferHindi = preferHindi)
                return@withContext finalizeResult(
                    HybridBrainResult(
                        replyText = report,
                        executedDeviceCommand = true,
                        emotion = "EXCITED",
                    ),
                    recordTopic = "Training",
                    recordIntent = BrainIntent.ACTION,
                )
            }
            if (com.example.training.JarvishTrainingEngine.isStatusCommand(lowerAuto)) {
                val status = trainingEngine.getTrainingStatusReport()
                return@withContext finalizeResult(
                    HybridBrainResult(
                        replyText = status,
                        executedDeviceCommand = false,
                        emotion = "HAPPY",
                    ),
                    recordTopic = "Training",
                    recordIntent = BrainIntent.FACTUAL,
                )
            }
            if (lowerAuto.contains("map dikhao") || lowerAuto.contains("atlas ")) {
                val filter = lowerAuto
                    .replace("map dikhao", "")
                    .replace("app map", "")
                    .replace("atlas", "")
                    .trim()
                val report = trainingEngine.getAppAtlas().getAtlasReport(filter.ifBlank { null })
                return@withContext finalizeResult(
                    HybridBrainResult(
                        replyText = report,
                        executedDeviceCommand = false,
                        emotion = "HAPPY",
                    ),
                    recordTopic = "App Atlas",
                    recordIntent = BrainIntent.FACTUAL,
                )
            }
            com.example.training.JarvishTrainingEngine.extractSingleTopicToLearn(trimmed)?.let { topicToLearn ->
                val learnedReply = trainingEngine.trainTopicLive(topicToLearn, preferHindi = preferHindi)
                return@withContext finalizeResult(
                    HybridBrainResult(
                        replyText = learnedReply,
                        executedDeviceCommand = true,
                        emotion = "HAPPY",
                    ),
                    recordTopic = "Training",
                    recordIntent = BrainIntent.ACTION,
                )
            }

            // Fast grounded recall for Java/Python/C++/HTML, project logic, classic books/story logic,
            // editing/animation mastery, and "kya/kitna/kaisa/kyun" world knowledge when offline or directly asked
            if (!geminiBrain.hasActiveInternet() || !geminiBrain.isFirebaseReady()) {
                trainingEngine.tryAnswerFromTrainingVault(trimmed)?.let { vaultAnswer ->
                    val mindPacket = trainingEngine.getUnifiedCore().buildUnifiedRecallPacket(trimmed)
                    val combinedReply = if (mindPacket != null) {
                        "$vaultAnswer\n\n$mindPacket"
                    } else {
                        vaultAnswer
                    }
                    return@withContext finalizeResult(
                        HybridBrainResult(
                            replyText = combinedReply,
                            executedDeviceCommand = false,
                            emotion = "HAPPY",
                        ),
                        recordTopic = "Trained Vault",
                        recordIntent = BrainIntent.FACTUAL,
                    )
                }
            }
        }

        // Dedicated offline Camera OCR + Hindi-English Translator flow
        if (skillDepth == 0 && !attachmentUri.isNullOrBlank() && attachmentType == "ocr_translate") {
            val targetOverride = when {
                trimmed.lowercase(Locale.ROOT).contains("english") -> "en"
                trimmed.lowercase(Locale.ROOT).contains("hindi") -> "hi"
                else -> null
            }
            val ocrReply = visionAnalyzer.scanAndTranslate(attachmentUri, targetOverride)
            return@withContext finalizeResult(
                HybridBrainResult(
                    replyText = ocrReply,
                    executedDeviceCommand = false,
                    isPlaceholderAi = false,
                ),
                recordTopic = "OCR Translation",
                recordIntent = BrainIntent.FACTUAL,
            )
        }

        // Real Gemini Multimodal Vision for Photo / Camera captures (offline ML Kit fallback only if unavailable)
        if (skillDepth == 0 && !attachmentUri.isNullOrBlank() &&
            (attachmentType == "photo" || attachmentType == "camera")
        ) {
            if (geminiBrain.isFirebaseReady()) {
                when (
                    val visionRes = geminiBrain.analyzeImageUri(
                        uriString = attachmentUri,
                        userPrompt = trimmed,
                        isVoiceMode = isVoiceMode,
                        preferHindi = preferHindi,
                    )
                ) {
                    is com.example.core.GeminiResult.Success -> {
                        return@withContext finalizeResult(
                            HybridBrainResult(
                                replyText = visionRes.text,
                                executedDeviceCommand = false,
                                isPlaceholderAi = false,
                                emotion = visionRes.emotion,
                            ),
                            recordTopic = "Photo analysis",
                            recordIntent = BrainIntent.FACTUAL,
                        )
                    }
                    is com.example.core.GeminiResult.Error -> {
                        if (!visionRes.isTransientNetwork) {
                            return@withContext finalizeResult(
                                HybridBrainResult(
                                    replyText = visionRes.message,
                                    executedDeviceCommand = false,
                                    isPlaceholderAi = false,
                                ),
                                recordTopic = "Photo analysis",
                                recordIntent = BrainIntent.FACTUAL,
                            )
                        }
                    }
                }
            }
            val visionReply = visionAnalyzer.analyzePhoto(attachmentUri, trimmed)
            return@withContext finalizeResult(
                HybridBrainResult(
                    replyText = visionReply,
                    executedDeviceCommand = false,
                    isPlaceholderAi = false,
                ),
                recordTopic = "Photo analysis",
                recordIntent = BrainIntent.FACTUAL,
            )
        }

        // Real Gemini Multimodal Vision for attached Screen Share frames when user asks to read/explain the screen
        // (allow voice/text device commands, vision gestures, app builds & cartoon orders to execute first)
        if (skillDepth == 0 && attachmentType == "screen" &&
            (trimmed.isBlank() || isScreenReadRequest(trimmed.lowercase(Locale.ROOT)))
        ) {
            val snapshot = captureActiveScreenContext()
            return@withContext finalizeResult(
                buildConciseScreenAnswer(
                    snapshot = snapshot,
                    preferHindi = preferHindi,
                    responseMode = responseMode,
                    userPrompt = trimmed.ifBlank {
                        if (preferHindi) {
                            "Is screen ko dekho aur Hindi/Hinglish mein samjhao."
                        } else {
                            "Look at this screen and explain what is visible."
                        }
                    },
                ),
                recordTopic = "Screen content",
                recordIntent = BrainIntent.ACTION,
            )
        }

        // Autonomous AI System Control: theme, clear chats, voice speed/pitch/language via voice or chat
        if (skillDepth == 0) {
            val sysCmdReply = handleAutonomousSystemControl(trimmed)
            if (sysCmdReply != null) {
                return@withContext finalizeResult(
                    HybridBrainResult(
                        replyText = sysCmdReply.first,
                        executedDeviceCommand = true,
                        emotion = sysCmdReply.second,
                    ),
                    recordTopic = "System Control",
                    recordIntent = BrainIntent.ACTION,
                )
            }
        }

        // 0. Check rolling 6-turn context follow-ups ("ise kholo"), continuous memory,
        //    multi-turn clarification ("matlab ..."), 4-way CHAT, and AMBIGUOUS routes
        if (skillDepth == 0) {
            when (val smartStep = smartBrain.evaluateLocalMemory(trimmed, responseMode)) {
                is SmartBrainStep.Reply -> {
                    val action = smartStep.actionToRun
                    if (action != null) {
                        val exec = systemExecutor.execute(action)
                        return@withContext HybridBrainResult(
                            replyText = smartStep.response,
                            executedDeviceCommand = exec.executed,
                            learnedSkillChanged = smartStep.memoryUpdated,
                        )
                    }
                    return@withContext HybridBrainResult(
                        replyText = smartStep.response,
                        executedDeviceCommand = false,
                        learnedSkillChanged = smartStep.memoryUpdated,
                    )
                }
                is SmartBrainStep.RunActionNow -> {
                    val exec = systemExecutor.execute(smartStep.actionToRun)
                    return@withContext HybridBrainResult(
                        replyText = smartStep.replyPrefix,
                        executedDeviceCommand = exec.executed,
                    )
                }
                SmartBrainStep.NotHandled -> Unit
            }
        }

        // Check self-learned shortcuts before dispatch (depth limit prevents recursive loops)
        if (skillDepth == 0 && learningAndServer != null) {
            when (val learned = learningAndServer.evaluate(trimmed, preferHindi)) {
                is LearningResult.Learned -> {
                    return@withContext HybridBrainResult(
                        replyText = learned.reply,
                        executedDeviceCommand = true,
                        learnedSkillChanged = true,
                    )
                }
                is LearningResult.Forgotten -> {
                    return@withContext HybridBrainResult(
                        replyText = learned.reply,
                        executedDeviceCommand = true,
                        learnedSkillChanged = true,
                    )
                }
                is LearningResult.Invalid -> {
                    return@withContext HybridBrainResult(
                        replyText = learned.reply,
                        executedDeviceCommand = false,
                    )
                }
                is LearningResult.Recalled -> {
                    val executed = process(
                        userInput = learned.skill.action,
                        languageTag = languageTag,
                        skillDepth = 1,
                    )
                    return@withContext executed.copy(
                        replyText = "${learned.reply}\n${executed.replyText}",
                    )
                }
                LearningResult.NotMatched -> Unit
            }
        }

        // Voice-trained workflow macros: save ("macro save karo ..."), list, delete, or execute
        if (skillDepth == 0 && macroEngine != null) {
            val lowerMacro = trimmed.lowercase(Locale.ROOT)
            when {
                screenActionPipeline.isSaveMacroCommand(lowerMacro) -> {
                    val saved = screenActionPipeline.saveMacroFromCommand(trimmed)
                    val reply = if (saved != null) {
                        "Ji Sir, macro '${saved.trigger}' save ho gaya (${saved.steps.size} steps): ${saved.summary()}"
                    } else {
                        "Sir, macro ka naam aur steps bataiye, jaise: \"macro save karo Morning open chrome, scroll down\"."
                    }
                    return@withContext finalizeResult(
                        HybridBrainResult(replyText = reply, executedDeviceCommand = saved != null),
                        recordTopic = "Macros",
                        recordIntent = BrainIntent.ACTION,
                    )
                }
                screenActionPipeline.isListMacrosCommand(lowerMacro) -> {
                    val reply = screenActionPipeline.listMacrosSummary(isVoiceMode)
                    return@withContext finalizeResult(
                        HybridBrainResult(replyText = reply, executedDeviceCommand = true),
                        recordTopic = "Macros",
                        recordIntent = BrainIntent.ACTION,
                    )
                }
                screenActionPipeline.isDeleteMacroCommand(lowerMacro) -> {
                    val removed = screenActionPipeline.deleteMacroFromCommand(trimmed)
                    val reply = if (removed != null) {
                        "Ji Sir, macro '$removed' delete kar diya gaya hai."
                    } else {
                        "Sir, is naam ka koi saved macro nahi mila."
                    }
                    return@withContext finalizeResult(
                        HybridBrainResult(replyText = reply, executedDeviceCommand = removed != null),
                        recordTopic = "Macros",
                        recordIntent = BrainIntent.ACTION,
                    )
                }
                else -> {
                    val macroReport = screenActionPipeline.runMacro(trimmed)
                    if (macroReport != null) {
                        return@withContext HybridBrainResult(
                            replyText = macroReport.summary,
                            executedDeviceCommand = true,
                        )
                    }
                }
            }
        }

        // Direct Windows PC Link ("set pc ip ...", "pc status", "pc par ...", "windows par ...")
        if (skillDepth == 0) {
            val lowerPc = trimmed.lowercase(Locale.ROOT)
            when {
                pcLink.isSetIpCommand(lowerPc) -> {
                    val rawAddr = pcLink.extractIpAddress(trimmed)
                    val saved = pcLink.savePcAddress(rawAddr)
                    val reply = if (saved != null) {
                        "Ji Sir, Windows PC Link save ho gaya: $saved"
                    } else {
                        "Sir, valid IP ya URL bataiye, jaise: set pc ip 192.168.1.10"
                    }
                    return@withContext finalizeResult(
                        HybridBrainResult(replyText = reply, executedDeviceCommand = saved != null),
                        recordTopic = "Windows PC",
                        recordIntent = BrainIntent.ACTION,
                    )
                }
                pcLink.isStatusCommand(lowerPc) -> {
                    val res = pcLink.sendToWindowsPcSuspend("ping")
                    return@withContext finalizeResult(
                        HybridBrainResult(replyText = res.reply, executedDeviceCommand = res.success),
                        recordTopic = "Windows PC",
                        recordIntent = BrainIntent.ACTION,
                    )
                }
                pcLink.isSendCommand(lowerPc) -> {
                    val pcCmd = pcLink.extractPcCommand(trimmed)
                    val res = pcLink.sendToWindowsPcSuspend(pcCmd)
                    return@withContext finalizeResult(
                        HybridBrainResult(replyText = res.reply, executedDeviceCommand = res.success),
                        recordTopic = "Windows PC",
                        recordIntent = BrainIntent.ACTION,
                    )
                }
                appFactoryClient.isBuildAppCommand(lowerPc) -> {
                    val hasRemoteServer = !appFactoryClient.getConfiguredBaseUrl().isNullOrBlank()
                    val wantsBgOnly = lowerPc.contains("background") || lowerPc.contains("peeche") || lowerPc.contains("tab 2")
                    if ((!hasRemoteServer || wantsBgOnly) && backgroundProjectWorker != null) {
                        val started = backgroundProjectWorker.startBackgroundProject(
                            rawPrompt = trimmed,
                            kind = com.example.automation.JarvishBackgroundProjectWorker.KIND_APP_DEV,
                            preferHindi = preferHindi,
                        )
                        neuralMesh?.recordOutcome(com.example.neural.NeuronId.BACKGROUND_TAB2, "Tab2:app", true)
                        return@withContext finalizeResult(
                            HybridBrainResult(
                                replyText = if (preferHindi) {
                                    "Ji Sir, Tab 2 (background) mein '${started.title}' ka app project start kar diya hai. Aap phone par kuch bhi chala sakte hain — kaam poora hone par notification aa jayega."
                                } else {
                                    "Started '${started.title}' in Tab 2 background mode, Sir. Keep using your phone freely — I'll notify you when done."
                                },
                                executedDeviceCommand = true,
                            ),
                            recordTopic = "Tab 2 App Project",
                            recordIntent = BrainIntent.ACTION,
                        )
                    }
                    val parsed = appFactoryClient.parseBuildRequest(trimmed)
                    val reply = if (parsed != null) {
                        val (appName, desc, platform) = parsed
                        appFactoryClient.orderJarvisToBuildApp(appName, desc, platform)
                    } else {
                        com.example.automation.FactoryBuildResult(
                            success = false,
                            message = "Boss, app ka naam aur detail batayein, jaise: \"build app ExpenseTracker: react-app with charts\".",
                        )
                    }
                    return@withContext finalizeResult(
                        HybridBrainResult(replyText = reply.message, executedDeviceCommand = reply.success),
                        recordTopic = "App Factory",
                        recordIntent = BrainIntent.ACTION,
                    )
                }
                appFactoryClient.isStatusCommand(lowerPc) -> {
                    val bgSummary = backgroundProjectWorker?.formatStatusSummary(preferHindi)
                    val status = appFactoryClient.checkAppBuildStatus(appFactoryClient.extractJobId(trimmed))
                    val merged = if (!bgSummary.isNullOrBlank() && appFactoryClient.getConfiguredBaseUrl().isNullOrBlank()) {
                        bgSummary
                    } else {
                        status.message
                    }
                    return@withContext finalizeResult(
                        HybridBrainResult(replyText = merged, executedDeviceCommand = true),
                        recordTopic = "App Factory",
                        recordIntent = BrainIntent.ACTION,
                    )
                }
                appFactoryClient.isCartoonStudioCommand(lowerPc) -> {
                    val hasRemoteServer = !appFactoryClient.getConfiguredBaseUrl().isNullOrBlank()
                    val wantsBgOnly = lowerPc.contains("background") || lowerPc.contains("peeche") || lowerPc.contains("tab 2")
                    if ((!hasRemoteServer || wantsBgOnly) && backgroundProjectWorker != null) {
                        val started = backgroundProjectWorker.startBackgroundProject(
                            rawPrompt = trimmed,
                            kind = com.example.automation.JarvishBackgroundProjectWorker.KIND_CARTOON,
                            preferHindi = preferHindi,
                        )
                        neuralMesh?.recordOutcome(com.example.neural.NeuronId.BACKGROUND_TAB2, "Tab2:cartoon", true)
                        return@withContext finalizeResult(
                            HybridBrainResult(
                                replyText = if (preferHindi) {
                                    "Ji Sir, Tab 2 (background) mein cartoon project '${started.title}' shuru kar diya hai — script, scenes aur animation guide save ho rahi hain. Aap doosra app aaram se chala sakte hain."
                                } else {
                                    "Started cartoon project '${started.title}' in Tab 2 background mode, Sir. Script, scenes, and app steps are being saved while you use your phone."
                                },
                                executedDeviceCommand = true,
                            ),
                            recordTopic = "Tab 2 Cartoon Studio",
                            recordIntent = BrainIntent.ACTION,
                        )
                    }
                    val parsed = appFactoryClient.parseCartoonRequest(trimmed)
                    val reply = if (parsed != null) {
                        val (title, storyIdea, style) = parsed
                        appFactoryClient.orderCartoonProduction(
                            title = title,
                            storyIdea = storyIdea,
                            style = style,
                            publishYouTube = true,
                        )
                    } else {
                        com.example.automation.FactoryBuildResult(
                            success = false,
                            message = "Boss, cartoon story idea batayein, jaise: \"cartoon banao Mowgli aur sher ki kahani\".",
                        )
                    }
                    return@withContext finalizeResult(
                        HybridBrainResult(replyText = reply.message, executedDeviceCommand = reply.success),
                        recordTopic = "2D Cartoon Studio",
                        recordIntent = BrainIntent.ACTION,
                    )
                }
                // Explicit Tab 2 / background project trigger for any general prompt
                (lowerPc.contains("tab 2") || lowerPc.contains("background mein") || lowerPc.contains("peeche kaam")) &&
                    backgroundProjectWorker != null -> {
                    val isStatusQuery = lowerPc.contains("status") || lowerPc.contains("kya hua") || lowerPc.contains("dikhao") || lowerPc.contains("check")
                    val replyText = if (isStatusQuery) {
                        backgroundProjectWorker.formatStatusSummary(preferHindi)
                    } else {
                        val started = backgroundProjectWorker.startBackgroundProject(
                            rawPrompt = trimmed,
                            preferHindi = preferHindi,
                        )
                        if (preferHindi) {
                            "Ji Sir, '${started.title}' Tab 2 background mein chalu hai. Screen lock hone ya doosra app chalane par bhi kaam jaari rahega."
                        } else {
                            "Started '${started.title}' in Tab 2 background mode, Sir. It continues even when you switch apps or lock your screen."
                        }
                    }
                    return@withContext finalizeResult(
                        HybridBrainResult(replyText = replyText, executedDeviceCommand = true),
                        recordTopic = "Tab 2 Background Worker",
                        recordIntent = BrainIntent.ACTION,
                    )
                }
                // Slide / SLATYED exit & app-drawer navigation commands
                com.example.automation.JarvishAutonomousWorkflowRunner.isSlideOrSwitchCommand(lowerPc) -> {
                    val svc = JarvishAccessibilityService.awaitConnected(appContext, 1000L)
                    if (svc == null) {
                        val msg = if (screenActionPipeline.isAccessibilityEnabledInSettings()) {
                            JarvishAccessibilityService.ACCESSIBILITY_RECONNECTING_PROMPT
                        } else {
                            screenActionPipeline.promptAccessibilityIfMissing()
                            JarvishAccessibilityService.ACCESSIBILITY_PERMISSION_PROMPT
                        }
                        return@withContext finalizeResult(
                            HybridBrainResult(
                                replyText = msg,
                                executedDeviceCommand = false,
                            ),
                            recordTopic = "Slide Navigation",
                            recordIntent = BrainIntent.ACTION,
                        )
                    }
                    val ok = when {
                        lowerPc.contains("app cut") || lowerPc.contains("app kat") || lowerPc.contains("app drawer") ->
                            svc.exitCurrentAppAndSlideDrawer(openDrawer = true)
                        lowerPc.contains("recents") -> svc.slideDirection("recents")
                        lowerPc.contains("left") || lowerPc.contains("baye") -> svc.slideDirection("left")
                        lowerPc.contains("right") || lowerPc.contains("daye") -> svc.slideDirection("right")
                        lowerPc.contains("down") || lowerPc.contains("niche") -> svc.slideDirection("down")
                        else -> svc.slideDirection("drawer")
                    }
                    val reply = if (ok) {
                        if (preferHindi) "Ji Sir, slide karke screen switch kar di hai." else "Done, Sir — slid the screen."
                    } else {
                        if (preferHindi) "Sir, abhi slide action complete nahi ho paya." else "Couldn't complete the slide gesture right now, Sir."
                    }
                    neuralMesh?.recordOutcome(com.example.neural.NeuronId.GESTURE, "slide", ok)
                    return@withContext finalizeResult(
                        HybridBrainResult(replyText = reply, executedDeviceCommand = ok),
                        recordTopic = "Slide Navigation",
                        recordIntent = BrainIntent.ACTION,
                    )
                }
                // Neural Mesh & n8n Node Workflow voice commands
                (lowerPc.contains("neuron status") || lowerPc.contains("neural status") || lowerPc == "neurons" || lowerPc.contains("neurons status") || lowerPc.contains("neuron dikhao")) &&
                    neuralMesh != null -> {
                    val reply = neuralMesh.formatStatusSummary(preferHindi)
                    return@withContext finalizeResult(
                        HybridBrainResult(replyText = reply, executedDeviceCommand = true),
                        recordTopic = "Neural Mesh",
                        recordIntent = BrainIntent.ACTION,
                    )
                }
                (lowerPc.contains("n8n status") || lowerPc.contains("workflow dikhao") || lowerPc == "workflows" || lowerPc.contains("n8n workflows") || lowerPc == "n8n") &&
                    n8nEngine != null -> {
                    val reply = n8nEngine.formatWorkflowsSummary(preferHindi)
                    return@withContext finalizeResult(
                        HybridBrainResult(replyText = reply, executedDeviceCommand = true),
                        recordTopic = "n8n Workflows",
                        recordIntent = BrainIntent.ACTION,
                    )
                }
                (lowerPc.contains("server status") || lowerPc.contains("cluster status") || lowerPc.contains("micro server") || lowerPc.contains("api status")) &&
                    (microCluster != null || localApiServer != null) -> {
                    val parts = buildList {
                        microCluster?.let { add(it.formatStatusSummary(preferHindi)) }
                        localApiServer?.status?.value?.let { st ->
                            if (preferHindi) {
                                val stateTxt = if (st.isRunning) "running hai" else "paused hai"
                                add("Local API (${st.baseUrl}) $stateTxt aur ${st.requestsServed} requests serve hui hain.")
                            } else {
                                val stateTxt = if (st.isRunning) "is running" else "is paused"
                                add("Local API (${st.baseUrl}) $stateTxt with ${st.requestsServed} requests served.")
                            }
                        }
                    }
                    return@withContext finalizeResult(
                        HybridBrainResult(replyText = parts.joinToString(" "), executedDeviceCommand = true),
                        recordTopic = "Micro-Server & API",
                        recordIntent = BrainIntent.ACTION,
                    )
                }
                (lowerPc.contains("api key") || lowerPc.contains("mera api")) && localApiServer != null -> {
                    val st = localApiServer.status.value
                    val reply = if (preferHindi) {
                        "Sir, aapka local loopback API ${st.baseUrl} par ${if (st.isRunning) "active" else "paused"} hai. Security ke liye main secret API key bolkar nahi sunata — aap Mission Control (Settings) mein jaakar key copy ya regenerate kar sakte hain."
                    } else {
                        "Your local loopback API is ${if (st.isRunning) "active" else "paused"} at ${st.baseUrl}. For security, I won't read the secret key aloud — open Mission Control to copy or rotate it."
                    }
                    return@withContext finalizeResult(
                        HybridBrainResult(replyText = reply, executedDeviceCommand = true),
                        recordTopic = "Local API Key",
                        recordIntent = BrainIntent.ACTION,
                    )
                }
                (lowerPc.contains("bot sync") || lowerPc.contains("bot data lao") || lowerPc.contains("bot fetch") || lowerPc.contains("bot update")) &&
                    botIdManager != null -> {
                    botIdManager.syncNowAsync(reason = "voice")
                    val reply = if (preferHindi) {
                        "Ji Sir, aapka single bot (${botIdManager.botId}) abhi internet se taaza data la kar local database mein save kar raha hai. Mission Control mein open karke dekh sakte hain."
                    } else {
                        "Got it, Sir — bot ${botIdManager.botId} is now fetching fresh live web data into the local database."
                    }
                    return@withContext finalizeResult(
                        HybridBrainResult(replyText = reply, executedDeviceCommand = true),
                        recordTopic = "Bot Sync",
                        recordIntent = BrainIntent.ACTION,
                    )
                }
                (lowerPc.contains("bot band") || lowerPc.contains("bot pause") || lowerPc.contains("bot roko")) &&
                    botIdManager != null -> {
                    botIdManager.setAutoSyncEnabled(false)
                    val reply = if (preferHindi) {
                        "Ji Sir, bot ${botIdManager.botId} ka background auto-sync pause kar diya hai."
                    } else {
                        "Paused background auto-sync for bot ${botIdManager.botId}, Sir."
                    }
                    return@withContext finalizeResult(
                        HybridBrainResult(replyText = reply, executedDeviceCommand = true),
                        recordTopic = "Bot Pause",
                        recordIntent = BrainIntent.ACTION,
                    )
                }
                (lowerPc.contains("bot chalu") || lowerPc.contains("bot start") || lowerPc.contains("bot on")) &&
                    botIdManager != null -> {
                    botIdManager.setAutoSyncEnabled(true)
                    botIdManager.syncNowAsync(reason = "voice_enable")
                    val reply = if (preferHindi) {
                        "Ji Sir, bot ${botIdManager.botId} ko 24×7 background sync par chalu kar diya hai — har 15 minute mein internet se real data save karega."
                    } else {
                        "Enabled 24×7 background sync for bot ${botIdManager.botId}, Sir."
                    }
                    return@withContext finalizeResult(
                        HybridBrainResult(replyText = reply, executedDeviceCommand = true),
                        recordTopic = "Bot Start",
                        recordIntent = BrainIntent.ACTION,
                    )
                }
                (lowerPc.contains("bot id") || lowerPc.contains("bot status") || lowerPc.contains("mera bot") || lowerPc.contains("bot info") || lowerPc.contains("bot data")) &&
                    botIdManager != null -> {
                    val reply = botIdManager.formatStatusSummary(preferHindi)
                    return@withContext finalizeResult(
                        HybridBrainResult(replyText = reply, executedDeviceCommand = true),
                        recordTopic = "Bot ID",
                        recordIntent = BrainIntent.ACTION,
                    )
                }
                (lowerPc.contains("webhook set karo") || lowerPc.contains("set webhook")) && n8nEngine != null -> {
                    val url = Regex("https?://\\S+", RegexOption.IGNORE_CASE).find(trimmed)?.value.orEmpty()
                    val ok = url.isNotBlank() && n8nEngine.saveWebhookUrl(url)
                    val reply = if (ok) {
                        "Ji Sir, external n8n Webhook URL save ho gaya: $url"
                    } else {
                        "Sir, valid http:// ya https:// Webhook URL bataiye, ya Mission Control mein paste kar dijiye."
                    }
                    neuralMesh?.recordOutcome(com.example.neural.NeuronId.N8N_WEBHOOK, "webhook:set", ok)
                    return@withContext finalizeResult(
                        HybridBrainResult(replyText = reply, executedDeviceCommand = ok),
                        recordTopic = "n8n Webhook",
                        recordIntent = BrainIntent.ACTION,
                    )
                }
                n8nEngine?.matchWorkflowByVoice(lowerPc) != null -> {
                    val matched = n8nEngine.matchWorkflowByVoice(lowerPc)!!
                    val outcome = runCatching { n8nEngine.runWorkflow(matched.id, trimmed) }
                    val ok = outcome.isSuccess
                    val reply = outcome.getOrElse {
                        if (preferHindi) "Sir, '${matched.name}' workflow run karte waqt dikkat aayi — ek baar Mission Control se check kijiye."
                        else "Couldn't finish '${matched.name}', Sir — please check Mission Control."
                    }
                    neuralMesh?.recordOutcome(com.example.neural.NeuronId.WORKFLOW, "n8n:${matched.id}", ok)
                    return@withContext finalizeResult(
                        HybridBrainResult(replyText = reply, executedDeviceCommand = ok),
                        recordTopic = "n8n: ${matched.name}",
                        recordIntent = BrainIntent.ACTION,
                    )
                }
                // 3-Layer Visible On-Screen Execution Engine (Layer 1: Plan -> Layer 2: Route -> Layer 3: High-Speed Live Screen)
                com.example.automation.JarvishThreeLayerEngine.shouldHandlePrompt(lowerPc) &&
                    threeLayerEngine != null -> {
                    val latestScript = backgroundProjectWorker?.getLatestCompletedScript()?.second
                    val plan = threeLayerEngine.buildPlan(
                        rawPrompt = trimmed,
                        preparedScriptText = latestScript,
                        preferHindi = preferHindi,
                    )
                    val execRes = threeLayerEngine.executeOnScreen(
                        plan = plan,
                        preferHindi = preferHindi,
                    )
                    neuralMesh?.recordOutcome(com.example.neural.NeuronId.WORKFLOW, "3layer:${plan.goalTitle}", execRes.executed)
                    return@withContext finalizeResult(
                        HybridBrainResult(replyText = execRes.replyText, executedDeviceCommand = execRes.executed),
                        recordTopic = plan.goalTitle,
                        recordIntent = BrainIntent.ACTION,
                    )
                }
                // Autonomous multi-step app workflow (exit Jarvish -> open app -> New/Folder -> type script)
                com.example.automation.JarvishAutonomousWorkflowRunner.isMultiStepCreatePrompt(lowerPc) &&
                    autonomousWorkflowRunner != null -> {
                    val knownApps = listOf("flipaclip", "capcut", "alight motion", "kinemaster", "canva", "notes", "keep", "whatsapp", "docs", "chrome")
                    val targetApp = knownApps.firstOrNull { lowerPc.contains(it) } ?: "notes"
                    val latestScript = backgroundProjectWorker?.getLatestCompletedScript()
                    val folderName = Regex("(?:folder|foldar|project|नाम)\\s+([A-Za-z0-9_\\- ]{2,28})", RegexOption.IGNORE_CASE)
                        .find(trimmed)?.groupValues?.getOrNull(1)?.trim()
                        ?: latestScript?.first
                    val report = autonomousWorkflowRunner.runAutoWorkflow(
                        targetAppName = targetApp,
                        folderOrProjectName = folderName,
                        textToType = latestScript?.second,
                        useSlideExit = lowerPc.contains("slide") || lowerPc.contains("slatyed") || lowerPc.contains("slaid"),
                        preferHindi = preferHindi,
                    )
                    neuralMesh?.recordOutcome(com.example.neural.NeuronId.WORKFLOW, "auto:$targetApp", report.executed)
                    return@withContext finalizeResult(
                        HybridBrainResult(replyText = report.replyText, executedDeviceCommand = report.executed),
                        recordTopic = "Autonomous Workflow",
                        recordIntent = BrainIntent.ACTION,
                    )
                }
            }
        }

        // Autonomous post-screen-share Human-Like Tap/Click, Account Navigation & Vision Gestures
        if (skillDepth == 0) {
            val lowerDevice = trimmed.lowercase(Locale.ROOT)
            val insideExternalApp = screenActionPipeline.isInsideExternalApp() ||
                (JarvishServiceBridge.isScreenSharing.value && !JarvishServiceBridge.isAppInForeground.value)
            val explicitDeviceSettings = screenActionPipeline.isExplicitDeviceSettingsCommand(lowerDevice)
            val isInAppAccountSwitch = (lowerDevice.contains("switch account") ||
                lowerDevice.contains("account switch") ||
                lowerDevice.contains("account badlo")) &&
                (JarvishServiceBridge.isScreenSharing.value || JarvishServiceBridge.latestFrameJpeg.value != null || insideExternalApp)
            val isInAppSettings = insideExternalApp && screenActionPipeline.isInAppSettingsCommand(lowerDevice)

            if (!isInAppAccountSwitch && !isInAppSettings && !insideExternalApp) {
                val accountNav = screenActionPipeline.tryOpenAccountSettings(lowerDevice)
                if (accountNav != null) {
                    return@withContext finalizeResult(
                        HybridBrainResult(
                            replyText = accountNav.second,
                            executedDeviceCommand = accountNav.first,
                        ),
                        recordTopic = "Account Navigation",
                        recordIntent = BrainIntent.ACTION,
                    )
                }
            }

            val wantsScreenInteraction = isInAppAccountSwitch ||
                isInAppSettings ||
                (insideExternalApp && screenActionPipeline.isDirectVisibleItemCommand(lowerDevice)) ||
                (!explicitDeviceSettings && screenActionPipeline.isVisionGestureCommand(lowerDevice))

            if (wantsScreenInteraction) {
                val connected = screenActionPipeline.awaitAccessibilityConnected(maxWaitMs = 1000L)
                if (!connected) {
                    if (isInAppSettings) {
                        // Fall through cleanly to Android Settings if Accessibility isn't connected yet
                    } else if (screenActionPipeline.isAccessibilityEnabledInSettings()) {
                        return@withContext finalizeResult(
                            HybridBrainResult(
                                replyText = JarvishAccessibilityService.ACCESSIBILITY_RECONNECTING_PROMPT,
                                executedDeviceCommand = false,
                            ),
                            recordTopic = "Accessibility Reconnecting",
                            recordIntent = BrainIntent.ACTION,
                        )
                    } else {
                        screenActionPipeline.promptAccessibilityIfMissing()
                        return@withContext finalizeResult(
                            HybridBrainResult(
                                replyText = JarvishAccessibilityService.ACCESSIBILITY_PERMISSION_PROMPT,
                                executedDeviceCommand = false,
                            ),
                            recordTopic = "Accessibility Permission",
                            recordIntent = BrainIntent.ACTION,
                        )
                    }
                } else {
                    // Stage A: 0ms instant human-like Accessibility node + bilingual synonym click
                    // (works cleanly even when Screen Share is OFF, and passes through the Cloud Orb!)
                    val quickClick = screenActionPipeline.tryClickVisibleElement(trimmed, preferHindi)
                    if (quickClick != null) {
                        neuralMesh?.recordOutcome(com.example.neural.NeuronId.GESTURE, "tap:node", quickClick.first)
                        return@withContext finalizeResult(
                            HybridBrainResult(
                                replyText = quickClick.second,
                                executedDeviceCommand = quickClick.first,
                            ),
                            recordTopic = "Human Screen Tap",
                            recordIntent = BrainIntent.ACTION,
                        )
                    }
                    // If user specifically asked to open a link and node match failed, try direct visible link handler
                    if (lowerDevice.contains("link") || lowerDevice.contains("url") || lowerDevice.contains("लिंक")) {
                        val openedUrl = screenActionPipeline.openVisibleLink()
                        if (!openedUrl.isNullOrBlank()) {
                            return@withContext finalizeResult(
                                HybridBrainResult(
                                    replyText = if (preferHindi) "Ji Sir, link khol diya." else "Opened the link, Sir.",
                                    executedDeviceCommand = true,
                                ),
                                recordTopic = "Open Visible Link",
                                recordIntent = BrainIntent.ACTION,
                            )
                        }
                    }

                    // Stage B: Gemini Vision + live interactive element coordinate map
                    // (handles unlabeled avatars, gear/search/bell icons, video cards, ads, colored buttons, and game controls)
                    JarvishServiceBridge.publishDeviceAction(
                        id = "device_gesture",
                        title = trimmed.take(38),
                        stage = "Vision Scanning Screen",
                        progressPercent = 30,
                    )
                    val frame = JarvishScreenCaptureService.captureFrameNow(waitMs = 350L)
                        ?: JarvishServiceBridge.latestFrameJpeg.value
                    val screenMap = screenActionPipeline.getInteractiveScreenMap(45)
                    if (frame != null && geminiBrain.isFirebaseReady()) {
                        val visibleNodes = screenActionPipeline.readScreen(45)
                        val dm = appContext.resources.displayMetrics
                        val plan = geminiBrain.locateScreenAction(
                            jpegBytes = frame,
                            instruction = trimmed,
                            accessibilityNodes = visibleNodes,
                            screenWidthPx = dm.widthPixels,
                            screenHeightPx = dm.heightPixels,
                            screenMap = screenMap,
                        )
                        if (plan != null && (plan.action != "NONE" || !isInAppSettings)) {
                            val (ok, msg) = screenActionPipeline.executeVisionGesture(plan, trimmed)
                            neuralMesh?.recordOutcome(com.example.neural.NeuronId.VISION, "vision:${plan.action}", ok)
                            return@withContext finalizeResult(
                                HybridBrainResult(
                                    replyText = msg,
                                    executedDeviceCommand = ok,
                                ),
                                recordTopic = "Vision Gesture",
                                recordIntent = BrainIntent.ACTION,
                            )
                        }
                    }

                    // Stage C: Clear feedback when target isn't found and no Screen Share frame is available
                    // (allow "setting kholo" to fall through to Android system Settings if not found inside app)
                    if (!isInAppSettings && !isInAppAccountSwitch && screenActionPipeline.isVisionGestureCommand(lowerDevice)) {
                        val targetLabel = screenActionPipeline.extractClickTargetLabel(trimmed)
                        if (targetLabel.isNotBlank() && frame == null) {
                            return@withContext finalizeResult(
                                HybridBrainResult(
                                    replyText = if (preferHindi) {
                                        "Sir, screen par '$targetLabel' abhi nahi mila. Icons ya photos par tap karne ke liye Screen Share on kijiye."
                                    } else {
                                        "I couldn't find '$targetLabel' on this screen, Sir. Turn on Screen Share so I can visually locate icons and images."
                                    },
                                    executedDeviceCommand = false,
                                ),
                                recordTopic = "Human Screen Tap",
                                recordIntent = BrainIntent.ACTION,
                            )
                        }
                    }
                }
            }
        }

        // Multi-Project Hub, Offline Queue Sync & Biometric Vault Guidance
        if (skillDepth == 0) {
            val lowerForQueue = trimmed.lowercase(Locale.ROOT)
            if (isVaultCommand(lowerForQueue)) {
                val count = screenActionPipeline.vaultEntryCount()
                val bioReady = if (screenActionPipeline.isBiometricAvailable()) "Biometric ready" else "Device credential"
                val reply = "Sir, aapka Security Vault encrypted aur locked hai ($count entries, $bioReady). Sabhi system controls ab mere AI brain se managed hain."
                return@withContext finalizeResult(
                    HybridBrainResult(replyText = reply, executedDeviceCommand = false),
                    recordTopic = "Security Vault",
                    recordIntent = BrainIntent.ACTION,
                )
            }
            if (projectHub.isProjectCommand(lowerForQueue)) {
                val (ok, reply) = projectHub.handleCommand(trimmed, isVoiceMode)
                return@withContext finalizeResult(
                    HybridBrainResult(replyText = reply, executedDeviceCommand = ok),
                    recordTopic = "Projects Hub",
                    recordIntent = BrainIntent.ACTION,
                )
            }
            com.example.brain.JarvishAgencySyncClient.parseMultiDayOrder(trimmed)?.let { order ->
                val baseUrl = appFactoryClient.getConfiguredBaseUrl().orEmpty()
                val token = settingsManager?.getServerToken().orEmpty()
                val agencyClient = com.example.brain.JarvishAgencySyncClient(baseUrl, token)
                val agencyReply = agencyClient.startMultiDayOrder(
                    title = order.title,
                    instructions = order.instructions,
                    agentRole = order.agentRole,
                    durationDays = order.durationDays,
                )
                val started = baseUrl.isNotBlank() &&
                    !agencyReply.startsWith("माफ़ कीजिए") &&
                    !agencyReply.startsWith("Boss, server")
                com.example.services.JarvishServiceBridge.publishDeviceAction(
                    id = "agency_order",
                    title = order.title,
                    stage = "Day 0/${order.durationDays} • ${order.agentRole}",
                    progressPercent = if (started) 10 else 0,
                    isFailed = !started,
                    isCompleted = false,
                )
                return@withContext finalizeResult(
                    HybridBrainResult(
                        replyText = agencyReply,
                        executedDeviceCommand = started,
                        isPlaceholderAi = false,
                    ),
                    recordTopic = order.title,
                    recordIntent = BrainIntent.ACTION,
                )
            }
            if (!masterOrchestrator.isCompoundCommand(trimmed)) {
                com.example.actions.JarvishOnlineActionEngine
                    .executeOnlineCommand(appContext, trimmed, preferHindi)
                    ?.let { actionReply ->
                        com.example.services.JarvishServiceBridge.publishDeviceAction(
                            id = "online_action",
                            title = "Online Action",
                            stage = actionReply,
                            progressPercent = 100,
                            isFailed = false,
                            isCompleted = true,
                        )
                        return@withContext finalizeResult(
                            HybridBrainResult(
                                replyText = actionReply,
                                executedDeviceCommand = true,
                                isPlaceholderAi = false,
                            ),
                            recordTopic = trimmed.take(40),
                            recordIntent = BrainIntent.ACTION,
                        )
                    }
            }
            if (masterOrchestrator.isSyncCommand(lowerForQueue)) {
                val pendingBefore = masterOrchestrator.getQueuedOfflineJobs().size
                val synced = masterOrchestrator.flushOfflineQueue()
                val reply = if (pendingBefore == 0) {
                    "Ji Sir, offline queue pehle se khaali thi."
                } else {
                    "Ji Sir, $pendingBefore mein se $synced queued tasks sync kar diye hain."
                }
                return@withContext finalizeResult(
                    HybridBrainResult(replyText = reply, executedDeviceCommand = synced > 0),
                    recordTopic = "Task Queue Sync",
                    recordIntent = BrainIntent.ACTION,
                )
            }
            if (masterOrchestrator.isQueueQuery(lowerForQueue)) {
                return@withContext finalizeResult(
                    HybridBrainResult(
                        replyText = masterOrchestrator.formatOfflineQueueSummary(),
                        executedDeviceCommand = true,
                    ),
                    recordTopic = "Task Queue",
                    recordIntent = BrainIntent.ACTION,
                )
            }
            if (masterOrchestrator.isCompoundCommand(trimmed)) {
                val summary = masterOrchestrator.executeMultiCommandSuspend(trimmed)
                return@withContext finalizeResult(
                    HybridBrainResult(
                        replyText = summary.formatSummary(isVoiceMode),
                        executedDeviceCommand = true,
                    ),
                    recordTopic = "Parallel Tasks",
                    recordIntent = BrainIntent.ACTION,
                )
            }
            // Tier 1: Zero-latency local intent brain (greetings, kaise ho, time/date, math, app launch, Advance Mode)
            when (val local = localBrain.handle(trimmed, preferHindi)) {
                is LocalBrainResult.Handled -> {
                    return@withContext finalizeResult(
                        HybridBrainResult(
                            replyText = local.reply,
                            executedDeviceCommand = local.executedDeviceCommand,
                            emotion = local.emotion,
                        ),
                        recordTopic = if (local.executedDeviceCommand) trimmed.take(40) else null,
                        recordIntent = if (local.executedDeviceCommand) BrainIntent.ACTION else BrainIntent.CHAT,
                    )
                }
                LocalBrainResult.NotHandled -> Unit
            }
        }

        // Direct daily-use actions: Contacts call/WhatsApp, Alarm/Timer, Volume/Brightness
        if (skillDepth == 0) {
            val daily = screenActionPipeline.handleDailyCommand(trimmed)
            if (daily.handled) {
                return@withContext finalizeResult(
                    HybridBrainResult(
                        replyText = daily.replyText,
                        executedDeviceCommand = daily.executed,
                    ),
                    recordTopic = daily.topic,
                    recordIntent = BrainIntent.ACTION,
                )
            }
        }

        // Direct smart assistant features: Daily Briefing, Notes, Notifications & Quick-Reply,
        // Offline Translation, and Smart Clipboard Helper
        val lowerCmd = trimmed.lowercase(Locale.ROOT)
        if (skillDepth == 0) {
            when {
                dailyBriefing.isBriefingCommand(lowerCmd) -> {
                    return@withContext finalizeResult(
                        HybridBrainResult(
                            replyText = dailyBriefing.buildBriefing(isVoiceMode),
                            executedDeviceCommand = true,
                        ),
                        recordTopic = "Daily Briefing",
                        recordIntent = BrainIntent.ACTION,
                    )
                }

                isSaveNoteCommand(lowerCmd) -> {
                    val noteBody = extractNoteBody(trimmed)
                    return@withContext if (noteBody.isNotBlank()) {
                        smartBrain.saveNote(noteBody)
                        finalizeResult(
                            HybridBrainResult(
                                replyText = "Ji Sir, note save kar liya: \"$noteBody\".",
                                executedDeviceCommand = true,
                            ),
                            recordTopic = "Saved note",
                            recordIntent = BrainIntent.ACTION,
                        )
                    } else {
                        finalizeResult(
                            HybridBrainResult(
                                replyText = "Sir, kaunsa note save karna hai?",
                                executedDeviceCommand = false,
                            ),
                            recordIntent = BrainIntent.AMBIGUOUS,
                        )
                    }
                }

                isShowNotesCommand(lowerCmd) -> {
                    val notes = smartBrain.getSavedNotes(limit = 5)
                    val reply = if (notes.isEmpty()) {
                        "Sir, abhi koi saved note nahi hai. \"note save karo ...\" ya clipboard se save karein."
                    } else if (isVoiceMode) {
                        "Sir, aapke ${notes.size} saved notes hain. Latest: ${notes.first().text.take(80)}."
                    } else {
                        buildString {
                            append("Sir, aapke saved notes:\n")
                            notes.forEach { append("• ${it.text}\n") }
                        }.trim()
                    }
                    return@withContext finalizeResult(
                        HybridBrainResult(replyText = reply, executedDeviceCommand = true),
                        recordTopic = "Saved notes",
                        recordIntent = BrainIntent.ACTION,
                    )
                }

                isReadMessagesCommand(lowerCmd) -> {
                    val whatsAppOnly = lowerCmd.contains("whatsapp")
                    val smsOnly = lowerCmd.contains("sms") || lowerCmd.contains("text message")
                    val reply = screenActionPipeline.readIncomingMessages(
                        preferHindi = preferHindi,
                        voiceMode = isVoiceMode,
                        whatsAppOnly = whatsAppOnly,
                        smsOnly = smsOnly,
                    )
                    return@withContext finalizeResult(
                        HybridBrainResult(replyText = reply, executedDeviceCommand = true),
                        recordTopic = "Messages",
                        recordIntent = BrainIntent.ACTION,
                    )
                }

                isQuickReplyCommand(lowerCmd) -> {
                    val (targetSender, replyBody) = parseQuickReply(trimmed)
                    val res = screenActionPipeline.replyToIncomingMessage(
                        replyText = replyBody,
                        targetSender = targetSender,
                    )
                    return@withContext finalizeResult(
                        HybridBrainResult(replyText = res.message, executedDeviceCommand = res.success),
                        recordTopic = targetSender ?: "Message reply",
                        recordIntent = BrainIntent.ACTION,
                    )
                }

                isClipboardCommand(lowerCmd) -> {
                    val snippet = JarvishClipboardHelper.readCurrentSnippet(
                        context = appContext,
                        ignoreDismissed = true,
                    )
                    val reply = when {
                        snippet == null -> "Sir, clipboard abhi khali hai."
                        lowerCmd.contains("open") && snippet.isUrl && snippet.extractedUrl != null -> {
                            val ok = JarvishClipboardHelper.openUrl(appContext, snippet.extractedUrl)
                            if (ok) "Ji Sir, link khol diya: ${snippet.extractedUrl}" else "Sir, link nahi khul paya."
                        }
                        lowerCmd.contains("save") -> {
                            smartBrain.saveNote(snippet.rawText)
                            "Ji Sir, clipboard text memory mein save kar liya."
                        }
                        lowerCmd.contains("summar") -> {
                            smartBrain.summarizeClipboardText(snippet.rawText, responseMode)
                        }
                        snippet.isUrl -> {
                            "Sir, clipboard mein link hai: ${snippet.extractedUrl}. Open, summarize ya save karoon?"
                        }
                        else -> {
                            smartBrain.summarizeClipboardText(snippet.rawText, responseMode)
                        }
                    }
                    return@withContext finalizeResult(
                        HybridBrainResult(replyText = reply, executedDeviceCommand = snippet != null),
                        recordTopic = "Clipboard",
                        recordIntent = BrainIntent.ACTION,
                    )
                }

                isTranslateTextCommand(lowerCmd) -> {
                    val (textToTranslate, targetLang) = parseTranslateRequest(trimmed)
                    val reply = if (textToTranslate.isBlank()) {
                        "Sir, jis text ko translate karna hai woh bataiye ya camera se Scan & Translate use karein."
                    } else {
                        val tr = JarvishOfflineTranslator.translateAuto(textToTranslate, targetLang)
                        if (tr.success) {
                            "${tr.targetLangLabel}: ${tr.translatedText}"
                        } else {
                            tr.errorMessage ?: "Sir, offline translation abhi available nahi hai."
                        }
                    }
                    return@withContext finalizeResult(
                        HybridBrainResult(replyText = reply, executedDeviceCommand = false),
                        recordTopic = "Translation",
                        recordIntent = BrainIntent.FACTUAL,
                    )
                }
            }
        }

        // Direct autonomous actions: screen read/summarize, link copy/open, workspace builder, and multi-finger tap
        when {
            isScreenReadRequest(lowerCmd) -> {
                val snapshot = captureActiveScreenContext()
                return@withContext buildConciseScreenAnswer(snapshot, preferHindi, responseMode, trimmed)
            }
            lowerCmd == "copy link" || lowerCmd == "copy url" || lowerCmd == "link copy karo" -> {
                val url = screenActionPipeline.copyVisibleLink()
                return@withContext if (url != null) {
                    HybridBrainResult(
                        replyText = if (preferHindi) "लिंक क्लिपबोर्ड पर कॉपी हो गया, सर: $url" else "Copied link to clipboard, Sir: $url",
                        executedDeviceCommand = true,
                    )
                } else {
                    accessibilityResult(
                        ok = false,
                        enDone = "",
                        hiDone = "",
                        preferHindi = preferHindi,
                    )
                }
            }
            lowerCmd == "open link" || lowerCmd == "open url" || lowerCmd == "link kholo" -> {
                val url = screenActionPipeline.openVisibleLink()
                return@withContext if (url != null) {
                    HybridBrainResult(
                        replyText = if (preferHindi) "लिंक खोल दिया, सर: $url" else "Opened link, Sir: $url",
                        executedDeviceCommand = true,
                    )
                } else {
                    accessibilityResult(
                        ok = false,
                        enDone = "",
                        hiDone = "",
                        preferHindi = preferHindi,
                    )
                }
            }
            lowerCmd == "build workspace" || lowerCmd == "create starter code" ||
                lowerCmd == "code workspace" || lowerCmd.contains("starter code") ||
                lowerCmd == "kotlin code" || lowerCmd == "python code" || lowerCmd == "html code" -> {
                val template = when {
                    lowerCmd.contains("python") -> JarvishAppAndBuildHelper.TEMPLATE_PYTHON
                    lowerCmd.contains("html") || lowerCmd.contains("web") -> JarvishAppAndBuildHelper.TEMPLATE_WEB
                    else -> JarvishAppAndBuildHelper.TEMPLATE_COMPOSE
                }
                val langTag = when (template) {
                    JarvishAppAndBuildHelper.TEMPLATE_PYTHON -> "python"
                    JarvishAppAndBuildHelper.TEMPLATE_WEB -> "html"
                    else -> "kotlin"
                }
                val file = appAndBuildHelper.createStarterProjectFile(
                    templateType = template,
                    copyToClipboard = true,
                )
                val (_, snippet) = appAndBuildHelper.getStarterSnippet(template)
                return@withContext if (file != null) {
                    JarvishNotifier.notifyTaskComplete(
                        context = appContext,
                        title = JarvishNotifier.DEFAULT_TITLE,
                        body = JarvishNotifier.DEFAULT_BODY,
                        playReadySound = true,
                    )
                    val reply = if (isVoiceMode) {
                        "Ji Sir, ${file.name} workspace mein save kar diya."
                    } else {
                        "Created ${file.name} in your workspace:\n\n```$langTag\n$snippet\n```"
                    }
                    HybridBrainResult(
                        replyText = reply,
                        executedDeviceCommand = true,
                    )
                } else {
                    HybridBrainResult(
                        replyText = "Could not create starter code right now, Sir.",
                        executedDeviceCommand = false,
                    )
                }
            }
            lowerCmd == "recents" || lowerCmd == "recent apps" || lowerCmd == "open recents" ||
                lowerCmd == "recents kholo" || lowerCmd == "recent apps kholo" -> {
                val ok = screenActionPipeline.openRecents()
                return@withContext accessibilityResult(
                    ok = ok,
                    enDone = "Opened recent apps, Sir.",
                    hiDone = "रीसेंट ऐप्स खोल दिए, सर।",
                    preferHindi = preferHindi,
                )
            }
            lowerCmd == "auto touch chalu karo" || lowerCmd == "touch loop start" ||
                lowerCmd == "start touch loop" || lowerCmd == "auto tap chalu karo" -> {
                val started = screenActionPipeline.startTouchLoop()
                return@withContext if (started) {
                    HybridBrainResult(
                        replyText = "Ji Sir, multi-touch loop chalu kar diya hai.",
                        executedDeviceCommand = true,
                    )
                } else {
                    val msg = if (screenActionPipeline.isAccessibilityEnabledInSettings()) {
                        JarvishAccessibilityService.ACCESSIBILITY_RECONNECTING_PROMPT
                    } else {
                        screenActionPipeline.promptAccessibilityIfMissing()
                        JarvishAccessibilityService.ACCESSIBILITY_PERMISSION_PROMPT
                    }
                    HybridBrainResult(
                        replyText = msg,
                        executedDeviceCommand = false,
                    )
                }
            }
            lowerCmd == "touch band karo" || lowerCmd == "auto touch band karo" ||
                lowerCmd == "stop touch loop" || lowerCmd == "stop auto touch" ||
                lowerCmd == "stop loop" -> {
                val stopped = screenActionPipeline.stopTouchLoop()
                return@withContext HybridBrainResult(
                    replyText = if (stopped) {
                        "Ji Sir, multi-touch loop band kar diya gaya hai."
                    } else {
                        "Sir, abhi koi multi-touch loop chal nahi raha hai."
                    },
                    executedDeviceCommand = true,
                )
            }
            lowerCmd == "open touch mapper" || lowerCmd == "touch map kholo" ||
                lowerCmd == "show touch mapper" -> {
                val shown = screenActionPipeline.showTouchMapper()
                return@withContext HybridBrainResult(
                    replyText = if (shown) {
                        "Ji Sir, Touch Mapper overlay khol diya hai."
                    } else {
                        "Sir, Touch Mapper ke liye Display Over Other Apps permission on kijiye."
                    },
                    executedDeviceCommand = shown,
                )
            }
            lowerCmd == "two finger tap" || lowerCmd == "2 finger tap" ||
                lowerCmd == "3 finger tap" || lowerCmd == "multi touch tap" ||
                lowerCmd == "multi touch" || lowerCmd == "touch chalao" -> {
                if (!screenActionPipeline.awaitAccessibilityConnected(1000L)) {
                    val msg = if (screenActionPipeline.isAccessibilityEnabledInSettings()) {
                        JarvishAccessibilityService.ACCESSIBILITY_RECONNECTING_PROMPT
                    } else {
                        screenActionPipeline.promptAccessibilityIfMissing()
                        JarvishAccessibilityService.ACCESSIBILITY_PERMISSION_PROMPT
                    }
                    return@withContext HybridBrainResult(
                        replyText = msg,
                        executedDeviceCommand = false,
                    )
                }
                val runResult = screenActionPipeline.runMultiTouch()
                return@withContext HybridBrainResult(
                    replyText = runResult.message,
                    executedDeviceCommand = runResult.executed,
                )
            }
        }

        // Automatically capture screen context when Floating Orb or Screen Share is active
        val screenContext = if (JarvishServiceBridge.isScreenSharing.value ||
            JarvishServiceBridge.isOverlayVisible.value
        ) {
            captureActiveScreenContext()
        } else {
            null
        }

        // 0ms Native C++ O(1) FNV-1a Binary Dispatch
        val route = UshaBinaryBridge.safeDispatch(trimmed)
        val opcode = route.substringBefore('|')
        val payload = route.substringAfter('|', missingDelimiterValue = "").trim()

        when (opcode) {
            "LOCAL_REPLY" -> {
                return@withContext finalizeResult(
                    HybridBrainResult(
                        replyText = JarvishSmartBrain.GREETING_REPLY,
                        executedDeviceCommand = false,
                    ),
                    recordIntent = BrainIntent.CHAT,
                )
            }

            "NATIVE_MATH" -> {
                val result = UshaBinaryBridge.safeEvalMath(payload)
                if (result.isFinite()) {
                    val formatted = formatMathValue(result)
                    return@withContext finalizeResult(
                        HybridBrainResult(
                            replyText = "Sir, $payload = $formatted.",
                            executedDeviceCommand = true,
                        ),
                        recordTopic = payload,
                        recordIntent = BrainIntent.ACTION,
                    )
                }
            }

            "SYS_TORCH" -> {
                val enable = payload.equals("ON", ignoreCase = true)
                val ok = setTorchEnabled(enable)
                val reply = when {
                    ok && enable -> "Ji Sir, torch on."
                    ok && !enable -> "Ji Sir, torch off."
                    else -> "Sir, torch unavailable hai."
                }
                return@withContext finalizeResult(
                    HybridBrainResult(replyText = reply, executedDeviceCommand = ok),
                    recordTopic = "torch",
                    recordIntent = BrainIntent.ACTION,
                )
            }

            "SYS_SETTINGS" -> {
                val intent = when (payload.uppercase(Locale.ROOT)) {
                    "WIFI" -> Intent(Settings.ACTION_WIFI_SETTINGS)
                    "BLUETOOTH" -> Intent(Settings.ACTION_BLUETOOTH_SETTINGS)
                    else -> Intent(Settings.ACTION_SETTINGS)
                }
                val labelEn = when (payload.uppercase(Locale.ROOT)) {
                    "WIFI" -> "Wi-Fi Settings"
                    "BLUETOOTH" -> "Bluetooth Settings"
                    else -> "Settings"
                }
                val labelHi = when (payload.uppercase(Locale.ROOT)) {
                    "WIFI" -> "वाई-फाई सेटिंग्स"
                    "BLUETOOTH" -> "ब्लूटूथ सेटिंग्स"
                    else -> "सेटिंग्स"
                }
                return@withContext commandResult(tryStartIntent(intent), labelEn, labelHi, preferHindi)
            }

            "SYS_TIME" -> {
                val timeStr = SimpleDateFormat("h:mm a", Locale.getDefault()).format(Date())
                return@withContext HybridBrainResult(
                    replyText = "Sir, abhi $timeStr hai.",
                    executedDeviceCommand = true,
                )
            }

            "SYS_DATE" -> {
                val dateStr = SimpleDateFormat("d MMMM yyyy", Locale.getDefault()).format(Date())
                return@withContext HybridBrainResult(
                    replyText = "Sir, aaj $dateStr hai.",
                    executedDeviceCommand = true,
                )
            }

            "SYS_BATTERY" -> {
                val level = readBatteryPercentage()
                return@withContext HybridBrainResult(
                    replyText = if (level >= 0) {
                        "Sir, battery $level% hai."
                    } else {
                        "Sir, battery read nahi ho payi."
                    },
                    executedDeviceCommand = true,
                )
            }

            "SYS_CANVAS" -> {
                return@withContext HybridBrainResult(
                    replyText = "Ji Sir, Canvas khol raha hoon.",
                    executedDeviceCommand = true,
                    openCanvas = true,
                )
            }

            "SYS_NAV" -> {
                return@withContext if (payload.equals("BACK", ignoreCase = true)) {
                    val ok = JarvishAccessibilityService.instance?.performBack() == true
                    accessibilityResult(ok, "Going back, Sir.", "पीछे जा रहा हूँ, सर।", preferHindi)
                } else {
                    val ok = JarvishAccessibilityService.instance?.performHome() == true
                    accessibilityResult(ok, "Returning home, Sir.", "होम स्क्रीन पर जा रहा हूँ, सर।", preferHindi)
                }
            }

            "SYS_SWIPE" -> {
                val forward = !payload.contains("up", ignoreCase = true)
                val ok = JarvishAccessibilityService.instance?.scrollScreen(forward) == true
                return@withContext if (forward) {
                    accessibilityResult(ok, "Scrolled down, Sir.", "नीचे स्क्रॉल कर दिया, सर।", preferHindi)
                } else {
                    accessibilityResult(ok, "Scrolled up, Sir.", "ऊपर स्क्रॉल कर दिया, सर।", preferHindi)
                }
            }

            "SYS_MULTITOUCH" -> {
                val zoomIn = !payload.contains("OUT", ignoreCase = true)
                val ok = JarvishAccessibilityService.instance?.performPinchGesture(zoomIn) == true
                return@withContext if (zoomIn) {
                    accessibilityResult(ok, "Performed multi-touch zoom in, Sir.", "मल्टी-टच ज़ूम इन कर दिया, सर।", preferHindi)
                } else {
                    accessibilityResult(ok, "Performed multi-touch zoom out, Sir.", "मल्टी-टच ज़ूम आउट कर दिया, सर।", preferHindi)
                }
            }

            "SYS_TAP" -> {
                val label = payload.ifBlank { trimmed.substringAfter(" ").trim() }
                val ok = label.isNotEmpty() &&
                    JarvishAccessibilityService.instance?.clickNodeByText(label) == true
                return@withContext accessibilityResult(ok, "Tapped $label, Sir.", "$label पर टैप कर दिया, सर।", preferHindi)
            }

            "SYS_TYPE" -> {
                val textToType = payload.ifBlank { trimmed.substringAfter(" ").trim() }
                val ok = textToType.isNotEmpty() &&
                    JarvishAccessibilityService.instance?.typeTextInFocusedOrMatchingField(textToType) == true
                return@withContext accessibilityResult(ok, "Typed $textToType, Sir.", "$textToType टाइप कर दिया, सर।", preferHindi)
            }

            "SYS_OPEN_APP" -> {
                val targetName = payload.ifBlank { trimmed }
                val res = launchRequestedApp(targetName, preferHindi)
                return@withContext finalizeResult(
                    res,
                    recordTopic = targetName.replaceFirstChar {
                        if (it.isLowerCase()) it.titlecase(Locale.ROOT) else it.toString()
                    },
                    recordIntent = BrainIntent.ACTION,
                    recordActionHint = "open $targetName",
                )
            }

            "SYS_SCREEN_READ" -> {
                val snapshot = screenContext ?: captureActiveScreenContext()
                return@withContext finalizeResult(
                    buildConciseScreenAnswer(snapshot, preferHindi, responseMode, trimmed),
                    recordTopic = "Screen content",
                    recordIntent = BrainIntent.ACTION,
                )
            }

            "SRV_VIDEO_EDIT", "SRV_RUN_CODE", "SRV_N8N_WORKFLOW" -> {
                val taskType = opcode.removePrefix("SRV_")
                return@withContext finalizeResult(
                    dispatchRemoteTask(taskType, payload, preferHindi),
                    recordTopic = taskType,
                    recordIntent = BrainIntent.ACTION,
                )
            }
        }

        // NET_QUERY: Catch unclear, single-character, or gibberish input naturally
        // (unless a rolling 6-turn follow-up like "aur" or "more" resolves it).
        val query = payload.ifBlank { trimmed }
        if (skillDepth == 0 && attachmentType == "screen" &&
            isScreenReadRequest(query.lowercase(Locale.ROOT)) &&
            (screenContext?.hasContent == true || JarvishServiceBridge.latestFrameJpeg.value != null)
        ) {
            val snapshot = screenContext ?: captureActiveScreenContext()
            if (snapshot.hasContent) {
                return@withContext finalizeResult(
                    buildConciseScreenAnswer(
                        snapshot = snapshot,
                        preferHindi = preferHindi,
                        responseMode = responseMode,
                        userPrompt = query,
                    ),
                    recordTopic = "Screen Vision Q&A",
                    recordIntent = BrainIntent.ACTION,
                )
            }
        }
        if (!smartBrain.hasFollowUpContext(query) && isUnclearInput(query)) {
            return@withContext finalizeResult(
                HybridBrainResult(
                    replyText = UNCLEAR_INPUT_REPLY,
                    executedDeviceCommand = false,
                    isPlaceholderAi = false,
                ),
                recordIntent = BrainIntent.AMBIGUOUS,
            )
        }

        // Instant Hindi/Hinglish voice/text app launcher before calling cloud Gemini
        if (skillDepth == 0) {
            com.example.actions.JarvishAppLauncher
                .tryOpenAppFromCommand(appContext, query, preferHindi)
                ?.let { launchReply ->
                    val opened = launchReply.startsWith("जी सर,") || launchReply.startsWith("Opening ")
                    com.example.services.JarvishServiceBridge.publishDeviceAction(
                        id = "app_launch",
                        title = "App Launcher",
                        stage = launchReply,
                        progressPercent = if (opened) 100 else 0,
                        isFailed = !opened,
                        isCompleted = opened,
                    )
                    return@withContext finalizeResult(
                        HybridBrainResult(
                            replyText = launchReply,
                            executedDeviceCommand = opened,
                            isPlaceholderAi = false,
                        ),
                        recordTopic = query.take(40),
                        recordIntent = BrainIntent.ACTION,
                    )
                }
        }

        // Tier 2 & 3 routing: When Screen Share is active and a live frame is available,
        // attach the live screen + accessibility labels to Gemini Vision so Jarvish actually sees the screen.
        val activeScreenFrame = if (attachmentType == "screen" || JarvishServiceBridge.isScreenSharing.value) {
            screenContext?.frameJpegBytes
                ?: JarvishScreenCaptureService.captureFrameNow(waitMs = 350L)
                ?: JarvishServiceBridge.latestFrameJpeg.value
        } else {
            null
        }
        val geminiRes = if (activeScreenFrame != null && geminiBrain.isFirebaseReady()) {
            val nodes = screenContext?.textNodes
                ?: JarvishAccessibilityService.instance?.readScreenText(maxItems = 30).orEmpty()
            val visionResult = geminiBrain.analyzeImageBytes(
                jpegBytes = activeScreenFrame,
                userPrompt = query,
                isVoiceMode = isVoiceMode,
                preferHindi = preferHindi,
                accessibilityNodes = nodes,
            )
            if (visionResult is com.example.core.GeminiResult.Success) {
                visionResult
            } else if (enterpriseMemoryHub != null) {
                enterpriseMemoryHub.askAndLearn(
                    userQuery = query,
                    isVoiceMode = isVoiceMode,
                    preferHindi = preferHindi,
                    onPartialChunk = onPartialChunk,
                )
            } else {
                geminiBrain.generateReply(
                    userPrompt = query,
                    isVoiceMode = isVoiceMode,
                    preferHindi = preferHindi,
                    onPartialChunk = onPartialChunk,
                )
            }
        } else if (enterpriseMemoryHub != null) {
            enterpriseMemoryHub.askAndLearn(
                userQuery = query,
                isVoiceMode = isVoiceMode,
                preferHindi = preferHindi,
                onPartialChunk = onPartialChunk,
            )
        } else {
            geminiBrain.generateReply(
                userPrompt = query,
                isVoiceMode = isVoiceMode,
                preferHindi = preferHindi,
                onPartialChunk = onPartialChunk,
            )
        }

        when (geminiRes) {
            is com.example.core.GeminiResult.Success -> {
                smartBrain.recordTurn(
                    userInput = query,
                    assistantReply = geminiRes.text,
                    intent = BrainIntent.CHAT,
                )
                return@withContext HybridBrainResult(
                    replyText = geminiRes.text,
                    executedDeviceCommand = false,
                    isPlaceholderAi = false,
                    emotion = geminiRes.emotion,
                )
            }
            is com.example.core.GeminiResult.Error -> {
                if (botIdManager != null) {
                    val served = botIdManager.serveQuery(
                        rawQuery = query,
                        preferHindi = preferHindi,
                        isVoiceMode = isVoiceMode,
                    )
                    smartBrain.recordTurn(
                        userInput = query,
                        assistantReply = served.text,
                        intent = BrainIntent.CHAT,
                    )
                    return@withContext HybridBrainResult(
                        replyText = served.text,
                        executedDeviceCommand = false,
                        isPlaceholderAi = false,
                        emotion = served.emotion,
                    )
                }
                microCluster?.tryCacheLookup(query)?.let { cached ->
                    smartBrain.recordTurn(
                        userInput = query,
                        assistantReply = cached.text,
                        intent = BrainIntent.CHAT,
                    )
                    return@withContext HybridBrainResult(
                        replyText = cached.text,
                        executedDeviceCommand = false,
                        isPlaceholderAi = false,
                        emotion = cached.emotion,
                    )
                }
                val dataRes = dataEngine.query(
                    rawQuery = query,
                    preferHindi = preferHindi,
                    isVoiceMode = isVoiceMode,
                )
                if (!dataRes.isOffline && dataRes.text.isNotBlank()) {
                    microCluster?.putCache(query, dataRes.text, dataRes.source, dataRes.emotion)
                }
                smartBrain.recordTurn(
                    userInput = query,
                    assistantReply = dataRes.text,
                    intent = BrainIntent.CHAT,
                )
                return@withContext HybridBrainResult(
                    replyText = dataRes.text,
                    executedDeviceCommand = false,
                    isPlaceholderAi = false,
                    emotion = dataRes.emotion,
                )
            }
        }
    }

    fun clearConversationContext() {
        smartBrain.clearConversationContext()
        geminiBrain.clearHistory()
    }

    private fun isUnclearInput(raw: String): Boolean {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return true

        val lower = trimmed.lowercase(Locale.ROOT)
        // Allow short conversational/common words and acronyms
        if (lower in KNOWN_SHORT_VALID_INPUTS) return false

        val meaningful = trimmed.filter { it.isLetterOrDigit() || it in '\u0900'..'\u097F' }
        if (meaningful.length < 2) return true

        val lowerMeaningful = meaningful.lowercase(Locale.ROOT)
        // All repeated characters (e.g., "aaa", "ddd", "??")
        if (lowerMeaningful.toSet().size == 1) return true

        // Obvious placeholder / keyboard-mash strings
        if (lower in KNOWN_GIBBERISH_INPUTS || lowerMeaningful in KNOWN_GIBBERISH_INPUTS) return true

        // Single long ASCII-only word with zero vowels (e.g., "asdfg" already caught, "bcdfgh", "xqzpw")
        val isSingleAsciiWord = !trimmed.any { it.isWhitespace() } &&
            lowerMeaningful.all { it in 'a'..'z' }
        if (isSingleAsciiWord &&
            lowerMeaningful.length >= 5 &&
            lowerMeaningful.none { it in ASCII_VOWELS }
        ) {
            return true
        }

        return false
    }

    private suspend fun dispatchRemoteTask(
        taskType: String,
        payload: String,
        preferHindi: Boolean,
    ): HybridBrainResult {
        val serverUrl = settingsManager?.getServerUrl().orEmpty()
        val serverToken = settingsManager?.getServerToken().orEmpty()
        if (serverUrl.isBlank()) {
            return HybridBrainResult(
                replyText = if (preferHindi) {
                    "सर, इसके लिए Settings में Companion Server URL दर्ज करें।"
                } else {
                    "Set your Companion Server URL in Settings to run $taskType tasks, Sir."
                },
                executedDeviceCommand = false,
            )
        }
        val response = remoteServerClient.sendTask(
            serverUrl = serverUrl,
            token = serverToken,
            taskType = taskType,
            payload = payload,
        )
        if (!response.isError) {
            JarvishNotifier.notifyTaskComplete(
                context = appContext,
                title = JarvishNotifier.DEFAULT_TITLE,
                body = JarvishNotifier.DEFAULT_BODY,
                playReadySound = true,
            )
        }
        return HybridBrainResult(
            replyText = response.reply,
            executedDeviceCommand = !response.isError,
        )
    }

    private fun setTorchEnabled(enabled: Boolean): Boolean = runCatching {
        val cm = appContext.getSystemService(Context.CAMERA_SERVICE) as? CameraManager ?: return false
        val torchCameraId = cm.cameraIdList.firstOrNull { id ->
            val chars = cm.getCameraCharacteristics(id)
            val hasFlash = chars.get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
            val lensFacing = chars.get(CameraCharacteristics.LENS_FACING)
            hasFlash && lensFacing == CameraCharacteristics.LENS_FACING_BACK
        } ?: cm.cameraIdList.firstOrNull { id ->
            cm.getCameraCharacteristics(id).get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
        } ?: return false
        cm.setTorchMode(torchCameraId, enabled)
        true
    }.getOrDefault(false)

    private fun formatMathValue(value: Double): String {
        return if (abs(value - value.toLong().toDouble()) < 1e-10) {
            value.toLong().toString()
        } else {
            DecimalFormat("#.######").format(value)
        }
    }

    private fun captureActiveScreenContext(): ScreenContextSnapshot {
        val frame = JarvishScreenCaptureService.captureFrameNow()
        val nodes = JarvishAccessibilityService.instance?.readScreenText(maxItems = 30).orEmpty()
        return ScreenContextSnapshot(textNodes = nodes, frameJpegBytes = frame)
    }

    private fun isVaultCommand(lower: String): Boolean =
        lower == "vault" ||
            lower == "open vault" ||
            lower == "unlock vault" ||
            lower == "vault dikhao" ||
            lower == "security vault" ||
            lower.contains("saved password") ||
            lower.contains("my credentials") ||
            lower.contains("vault kholo")

    private fun isScreenReadRequest(lower: String): Boolean =
        lower.contains("read my screen") ||
            lower.contains("read screen") ||
            lower.contains("screen padho") ||
            lower.contains("screen read") ||
            lower.contains("screen dekho") ||
            lower.contains("screen dekh") ||
            lower.contains("screen par") ||
            lower.contains("screen pe") ||
            lower.contains("mera screen") ||
            lower.contains("on screen") ||
            lower.contains("ye kya likha hai") ||
            lower.contains("yeh kya likha hai") ||
            lower.contains("yahan kya likha hai") ||
            lower.contains("yahan kya hai") ||
            lower.contains("yaha kya hai") ||
            lower.contains("is screen par kya hai") ||
            lower.contains("kya dikh raha") ||
            lower.contains("kya dikh rha") ||
            lower.contains("samne kya hai") ||
            lower.contains("dekh kar batao") ||
            lower.contains("dekhke batao") ||
            lower.contains("ye kya hai") ||
            lower.contains("yeh kya hai") ||
            lower.contains("kaun sa app") ||
            lower.contains("kaunse app") ||
            lower.contains("kitne app") ||
            lower.contains("what is on my screen") ||
            lower.contains("what do you see") ||
            lower.contains("describe my screen") ||
            lower.contains("describe the screen") ||
            lower.contains("look at my screen") ||
            lower.contains("see my screen") ||
            lower.contains("summarize my screen") ||
            lower.contains("screen summarize") ||
            lower.contains("what is this") ||
            lower.contains("which app is") ||
            lower.contains("explain this") ||
            lower.contains("read this") ||
            lower.contains("स्क्रीन") ||
            lower.contains("दिख रहा") ||
            lower.contains("देखो") ||
            lower.contains("पढ़ो") ||
            lower.contains("ये क्या है") ||
            lower.contains("यह क्या है") ||
            lower.contains("सामने क्या")

    private fun isSaveNoteCommand(lower: String): Boolean =
        lower.startsWith("save note ") ||
            lower.startsWith("add note ") ||
            lower.startsWith("note save karo ") ||
            lower.startsWith("note likho ") ||
            lower.startsWith("remember that ") ||
            lower.startsWith("remember ") ||
            lower.startsWith("yaad rakhna ")

    private fun extractNoteBody(raw: String): String {
        val prefixes = listOf(
            "note save karo ", "save note ", "add note ", "note likho ",
            "remember that ", "remember ", "yaad rakhna ",
        )
        val lower = raw.lowercase(Locale.ROOT)
        val match = prefixes.firstOrNull { lower.startsWith(it) } ?: return raw.trim()
        return raw.substring(match.length).trim()
    }

    private fun isShowNotesCommand(lower: String): Boolean =
        lower == "my notes" ||
            lower == "show notes" ||
            lower == "read notes" ||
            lower == "saved notes" ||
            lower.contains("mere notes") ||
            lower.contains("notes dikhao") ||
            lower.contains("notes padho")

    private fun isReadMessagesCommand(lower: String): Boolean =
        lower.contains("mere messages padho") ||
            lower.contains("mere message padho") ||
            lower.contains("messages padho") ||
            lower.contains("message padho") ||
            lower.contains("read my messages") ||
            lower.contains("read messages") ||
            lower.contains("read notifications") ||
            lower.contains("notification padho") ||
            lower.contains("notifications padho") ||
            lower.contains("kiska message") ||
            lower.contains("koi message aaya") ||
            lower.contains("check messages") ||
            lower.contains("check notifications") ||
            lower.contains("मेरे मैसेज पढ़ो") ||
            lower.contains("मैसेज पढ़ो")

    private fun isQuickReplyCommand(lower: String): Boolean =
        lower.startsWith("reply to ") ||
            lower.startsWith("reply karo ") ||
            lower.startsWith("reply ") ||
            lower.startsWith("jawab do ") ||
            lower.startsWith("usse reply karo ") ||
            lower.contains(" ko reply karo ") ||
            lower.contains(" ko reply bhejo ")

    private fun parseQuickReply(raw: String): Pair<String?, String> {
        val lower = raw.lowercase(Locale.ROOT).trim()
        val koIdx = lower.indexOf(" ko reply karo ")
        if (koIdx > 0) {
            return raw.substring(0, koIdx).trim() to raw.substring(koIdx + " ko reply karo ".length).trim()
        }
        val bhejoIdx = lower.indexOf(" ko reply bhejo ")
        if (bhejoIdx > 0) {
            return raw.substring(0, bhejoIdx).trim() to raw.substring(bhejoIdx + " ko reply bhejo ".length).trim()
        }
        if (lower.startsWith("reply to ")) {
            val rest = raw.substring("reply to ".length).trim()
            val colonIdx = rest.indexOf(':')
            if (colonIdx > 0) {
                return rest.substring(0, colonIdx).trim() to rest.substring(colonIdx + 1).trim()
            }
            val spaceIdx = rest.indexOf(' ')
            if (spaceIdx > 0) {
                return rest.substring(0, spaceIdx).trim() to rest.substring(spaceIdx + 1).trim()
            }
            return rest to ""
        }
        val simplePrefixes = listOf("usse reply karo ", "reply karo ", "jawab do ", "reply ")
        val matched = simplePrefixes.firstOrNull { lower.startsWith(it) }
        val body = if (matched != null) raw.substring(matched.length).trim() else raw.trim()
        return null to body
    }

    private fun isClipboardCommand(lower: String): Boolean =
        lower.contains("clipboard") ||
            lower.contains("copied text") ||
            lower.contains("copied link") ||
            lower == "summarize copied"

    private fun isTranslateTextCommand(lower: String): Boolean =
        lower.startsWith("translate ") ||
            lower.contains("hindi mein translate") ||
            lower.contains("english mein translate") ||
            lower.contains("ka translation") ||
            lower.contains("translate karo ")

    private fun parseTranslateRequest(raw: String): Pair<String, String?> {
        val lower = raw.lowercase(Locale.ROOT).trim()
        val target = when {
            lower.contains("english") -> "en"
            lower.contains("hindi") -> "hi"
            else -> null
        }
        var cleaned = raw.trim()
        cleaned = cleaned.replace(Regex("^(please\\s+)?translate\\s+", RegexOption.IGNORE_CASE), "")
        cleaned = cleaned.replace(Regex("\\s*(in|to|into|mein)\\s+(hindi|english)\\s*$", RegexOption.IGNORE_CASE), "")
        cleaned = cleaned.replace(Regex("^(hindi|english)\\s+mein\\s+translate\\s+karo\\s*", RegexOption.IGNORE_CASE), "")
        cleaned = cleaned.replace(Regex("^translate\\s+karo\\s*", RegexOption.IGNORE_CASE), "")
        cleaned = cleaned.replace(Regex("\\s*ka\\s+translation\\s*$", RegexOption.IGNORE_CASE), "")
        return cleaned.trim().trim('"', '\'') to target
    }

    private suspend fun buildConciseScreenAnswer(
        snapshot: ScreenContextSnapshot,
        preferHindi: Boolean,
        responseMode: ResponseMode = ResponseMode.VOICE,
        userPrompt: String = "read my screen",
    ): HybridBrainResult {
        if (snapshot.frameJpegBytes != null && geminiBrain.isFirebaseReady()) {
            val visionPrompt = if (userPrompt.isBlank() || userPrompt.equals("read my screen", ignoreCase = true)) {
                if (preferHindi) {
                    "Is screen par jo dikh raha hai uska crisp, accurate 2-sentence Hinglish summary batayein."
                } else {
                    "Briefly describe what is visible on this screen and highlight any key text or action."
                }
            } else {
                userPrompt
            }
            when (
                val visionRes = geminiBrain.analyzeImageBytes(
                    jpegBytes = snapshot.frameJpegBytes,
                    userPrompt = visionPrompt,
                    isVoiceMode = responseMode == ResponseMode.VOICE,
                    preferHindi = preferHindi,
                    accessibilityNodes = snapshot.textNodes,
                )
            ) {
                is com.example.core.GeminiResult.Success -> {
                    return HybridBrainResult(
                        replyText = visionRes.text,
                        executedDeviceCommand = true,
                        isPlaceholderAi = false,
                        emotion = visionRes.emotion,
                    )
                }
                is com.example.core.GeminiResult.Error -> {
                    if (!visionRes.isTransientNetwork && snapshot.textNodes.isEmpty()) {
                        return HybridBrainResult(
                            replyText = visionRes.message,
                            executedDeviceCommand = false,
                            isPlaceholderAi = false,
                        )
                    }
                }
            }
        }

        if (snapshot.textNodes.isNotEmpty()) {
            val summary = smartBrain.summarizeScreenText(
                rawNodes = snapshot.textNodes,
                responseMode = responseMode,
                userPrompt = userPrompt,
            )
            return HybridBrainResult(
                replyText = summary,
                executedDeviceCommand = true,
            )
        }

        // No accessibility text or vision output available -> answer directly via Gemini (with Google Search grounding)
        if (geminiBrain.isFirebaseReady() && userPrompt.isNotBlank()) {
            val directRes = geminiBrain.generateReply(
                userPrompt = userPrompt,
                isVoiceMode = responseMode == ResponseMode.VOICE,
                preferHindi = preferHindi,
            )
            if (directRes is com.example.core.GeminiResult.Success) {
                return HybridBrainResult(
                    replyText = directRes.text,
                    executedDeviceCommand = false,
                    isPlaceholderAi = false,
                    emotion = directRes.emotion,
                )
            }
        }

        return HybridBrainResult(
            replyText = if (preferHindi) {
                "सर, स्क्रीन पढ़ने के लिए कृपया Screen Share या Screen Control (Accessibility) चालू करें।"
            } else {
                "Please enable Screen Share or Screen Control in Settings so I can read what is on your screen, Sir."
            },
            executedDeviceCommand = false,
        )
    }

    private fun launchRequestedApp(rawName: String, preferHindi: Boolean): HybridBrainResult {
        val q = rawName.lowercase(Locale.ROOT)
        return when {
            matchesAny(q, "settings", "सेटिंग्स") ->
                commandResult(tryStartIntent(Intent(Settings.ACTION_SETTINGS)), "Settings", "सेटिंग्स", preferHindi)
            matchesAny(q, "camera", "कैमरा") ->
                commandResult(tryStartIntent(Intent(MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA)), "Camera", "कैमरा", preferHindi)
            matchesAny(q, "youtube", "यूट्यूब") ->
                commandResult(
                    tryLaunchPackage("com.google.android.youtube") ||
                        tryStartIntent(Intent(Intent.ACTION_VIEW, Uri.parse("https://www.youtube.com"))),
                    "YouTube",
                    "यूट्यूब",
                    preferHindi,
                )
            matchesAny(q, "chrome", "browser", "क्रोम") ->
                commandResult(
                    tryLaunchPackage("com.android.chrome") ||
                        tryStartIntent(Intent(Intent.ACTION_VIEW, Uri.parse("https://www.google.com"))),
                    "Chrome",
                    "क्रोम",
                    preferHindi,
                )
            matchesAny(q, "phone", "dialer", "फ़ोन") ->
                commandResult(tryStartIntent(Intent(Intent.ACTION_DIAL)), "Phone", "फ़ोन", preferHindi)
            matchesAny(q, "clock", "alarm", "घड़ी", "अलार्म") ->
                commandResult(tryStartIntent(Intent(AlarmClock.ACTION_SHOW_ALARMS)), "Clock", "घड़ी", preferHindi)
            matchesAny(q, "maps", "मैप्स") ->
                commandResult(
                    tryLaunchPackage("com.google.android.apps.maps") ||
                        tryStartIntent(Intent(Intent.ACTION_VIEW, Uri.parse("geo:0,0?q="))),
                    "Maps",
                    "मैप्स",
                    preferHindi,
                )
            else -> {
                val matched = findAndLaunchInstalledAppByLabel(q)
                if (matched != null) {
                    commandResult(true, matched, matched, preferHindi)
                } else {
                    commandResult(false, rawName, rawName, preferHindi)
                }
            }
        }
    }

    private fun findAndLaunchInstalledAppByLabel(query: String): String? {
        return com.example.actions.JarvishAppLauncher.launchByAliasOrName(appContext, query)
            ?: appAndBuildHelper.launchAppByFuzzyName(query)
    }

    private fun accessibilityResult(
        ok: Boolean,
        enDone: String,
        hiDone: String,
        preferHindi: Boolean,
    ): HybridBrainResult {
        return if (ok) {
            HybridBrainResult(
                replyText = if (preferHindi) hiDone else enDone,
                executedDeviceCommand = true,
            )
        } else if (!JarvishAccessibilityService.isConnected && JarvishAccessibilityService.isEnabledInSettings(appContext)) {
            HybridBrainResult(
                replyText = JarvishAccessibilityService.ACCESSIBILITY_RECONNECTING_PROMPT,
                executedDeviceCommand = false,
            )
        } else if (JarvishAccessibilityService.promptPermissionIfMissing(appContext)) {
            HybridBrainResult(
                replyText = JarvishAccessibilityService.ACCESSIBILITY_PERMISSION_PROMPT,
                executedDeviceCommand = false,
            )
        } else {
            HybridBrainResult(
                replyText = if (preferHindi) {
                    "सर, स्क्रीन पर लक्ष्य नहीं मिला या यह एक्शन अभी उपलब्ध नहीं है।"
                } else {
                    "Sir, screen par target nahi mila ya yeh action abhi available nahi hai."
                },
                executedDeviceCommand = false,
            )
        }
    }

    private fun commandResult(
        launched: Boolean,
        appEnglish: String,
        appHindi: String,
        preferHindi: Boolean,
    ): HybridBrainResult {
        JarvishServiceBridge.publishDeviceAction(
            id = "device_launch",
            title = "Open $appEnglish",
            stage = if (launched) "Launched" else "Not Found",
            progressPercent = if (launched) 100 else 20,
            isCompleted = launched,
            isFailed = !launched,
        )
        return if (launched) {
            HybridBrainResult(
                replyText = "Ji Sir, $appEnglish khol raha hoon.",
                executedDeviceCommand = true,
            )
        } else {
            HybridBrainResult(
                replyText = "Sir, $appEnglish nahi mila.",
                executedDeviceCommand = false,
            )
        }
    }

    private fun readBatteryPercentage(): Int {
        val filter = IntentFilter(Intent.ACTION_BATTERY_CHANGED)
        val status = appContext.registerReceiver(null, filter) ?: return -1
        val level = status.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
        val scale = status.getIntExtra(BatteryManager.EXTRA_SCALE, -1)
        return if (level >= 0 && scale > 0) ((level * 100f) / scale).toInt() else -1
    }

    private fun tryLaunchPackage(packageName: String): Boolean {
        val launchIntent = appContext.packageManager.getLaunchIntentForPackage(packageName) ?: return false
        return tryStartIntent(launchIntent)
    }

    private fun tryStartIntent(intent: Intent): Boolean {
        return runCatching {
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            appContext.startActivity(intent)
            true
        }.getOrDefault(false)
    }

    private fun matchesAny(text: String, vararg keywords: String): Boolean =
        keywords.any { text.contains(it) }

    companion object {
        private const val UNCLEAR_INPUT_REPLY = JarvishSmartBrain.CLARIFY_PROMPT
        private const val NO_WEB_INFO_REPLY = JarvishSmartBrain.EXACT_INFO_NOT_FOUND_REPLY
        private const val ASCII_VOWELS = "aeiouy"
        private val KNOWN_SHORT_VALID_INPUTS = setOf(
            "hi", "ok", "yo", "ji", "ha", "no", "ai", "ml", "tv", "pc", "uk", "us", "un", "go", "up",
        )
        private val KNOWN_GIBBERISH_INPUTS = setOf(
            "abc", "abcd", "abcde", "xyz", "qwer", "qwerty", "asdf", "asdfg", "asdfgh",
            "zxcv", "zxcvb", "hjkl", "fghj", "dfgh", "jkll",
        )
    }
}
