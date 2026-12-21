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
) {
    private val appContext = context.applicationContext

    init {
        masterOrchestrator.setLocalTaskRunner { rawSubCommand, _ ->
            val screenStep = smartBrain.tryHandleOutsideScreenCommand(rawSubCommand, ResponseMode.TEXT)
            if (screenStep is SmartBrainStep.Reply) {
                return@setLocalTaskRunner screenStep.response
            }
            val daily = dailyActionsHelper.tryHandleCommand(rawSubCommand)
            if (daily.handled) {
                return@setLocalTaskRunner daily.replyText
            }
            val exec = kotlinx.coroutines.runBlocking { systemExecutor.execute(rawSubCommand) }
            if (exec.executed) exec.label ?: "Done" else null
        }
    }

    suspend fun testWindowsPcConnection(): com.example.automation.PcLinkResult =
        pcLink.sendToWindowsPcSuspend("ping")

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

        // Real offline ML Kit Vision for Photo / Camera captures (never search "Camera capture" on the web!)
        if (skillDepth == 0 && !attachmentUri.isNullOrBlank() &&
            (attachmentType == "photo" || attachmentType == "camera")
        ) {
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
                    val status = appFactoryClient.checkAppBuildStatus(appFactoryClient.extractJobId(trimmed))
                    return@withContext finalizeResult(
                        HybridBrainResult(replyText = status.message, executedDeviceCommand = status.success),
                        recordTopic = "App Factory",
                        recordIntent = BrainIntent.ACTION,
                    )
                }
            }
        }

        // Multi-Project Hub, Offline Queue Sync & Biometric Vault Guidance
        if (skillDepth == 0) {
            val lowerForQueue = trimmed.lowercase(Locale.ROOT)
            if (isVaultCommand(lowerForQueue)) {
                val count = screenActionPipeline.vaultEntryCount()
                val bioReady = if (screenActionPipeline.isBiometricAvailable()) "Biometric ready" else "Device credential"
                val reply = "Sir, aapka Security Vault encrypted aur locked hai ($count entries, $bioReady). Unlock karke dekhne ya save karne ke liye Settings -> Security Vault kholiye."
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
                    HybridBrainResult(
                        replyText = JarvishAccessibilityService.ACCESSIBILITY_PERMISSION_PROMPT,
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

        // Route conversational queries through Firebase AI Logic (Gemini) first,
        // keeping local smartBrain as an offline / transient-network fallback.
        if (geminiBrain.isFirebaseReady()) {
            when (
                val geminiRes = geminiBrain.generateReply(
                    userPrompt = query,
                    isVoiceMode = isVoiceMode,
                    preferHindi = preferHindi,
                    onPartialChunk = onPartialChunk,
                )
            ) {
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
                    if (!geminiRes.isTransientNetwork) {
                        return@withContext HybridBrainResult(
                            replyText = geminiRes.message,
                            executedDeviceCommand = false,
                            isPlaceholderAi = false,
                        )
                    }
                }
            }
        }

        // 4-Layer JarvishSmartBrain.ask() fallback with 6-turn context, 4-way intent & mode formatting
        val (smartReply, actionToRun) = smartBrain.askSuspend(query, responseMode)
        val ranAction = if (!actionToRun.isNullOrBlank()) {
            systemExecutor.execute(actionToRun).executed
        } else {
            false
        }
        return@withContext HybridBrainResult(
            replyText = smartReply,
            executedDeviceCommand = ranAction,
            isPlaceholderAi = false,
        )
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
            lower.contains("ye kya likha hai") ||
            lower.contains("yeh kya likha hai") ||
            lower.contains("yahan kya likha hai") ||
            lower.contains("is screen par kya hai") ||
            lower.contains("what is on my screen") ||
            lower.contains("summarize my screen") ||
            lower.contains("screen summarize")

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
                )
            ) {
                is com.example.core.GeminiResult.Success -> {
                    return HybridBrainResult(
                        replyText = visionRes.text,
                        executedDeviceCommand = true,
                        isPlaceholderAi = false,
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

        if (snapshot.frameJpegBytes != null) {
            val kb = (snapshot.frameJpegBytes.size / 1024).coerceAtLeast(1)
            val reply = if (preferHindi) {
                "स्क्रीन का लाइव फ्रेम ($kb KB) कैप्चर हो गया है। टेक्स्ट पढ़ने के लिए Accessibility चालू करें।"
            } else {
                "Captured the live screen frame ($kb KB). Enable Screen Control Accessibility to read on-screen text directly."
            }
            return HybridBrainResult(
                replyText = reply,
                executedDeviceCommand = true,
                isPlaceholderAi = false,
            )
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
        return appAndBuildHelper.launchAppByFuzzyName(query)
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
