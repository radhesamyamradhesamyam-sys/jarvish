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
import com.example.automation.JarvishMacroEngine
import com.example.automation.JarvishSystemExecutor
import com.example.background.JarvishTaskExecutor
import com.example.services.JarvishAccessibilityService
import com.example.services.JarvishScreenCaptureService
import com.example.services.JarvishServiceBridge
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
) {
    private val appContext = context.applicationContext

    suspend fun process(
        userInput: String,
        languageTag: String = "en-IN",
        skillDepth: Int = 0,
    ): HybridBrainResult = withContext(JarvishTaskExecutor.dispatcher) {
        val trimmed = userInput.trim()
        val preferHindi = languageTag.startsWith("hi") || trimmed.any { it in '\u0900'..'\u097F' }

        // 0. Check continuous self-learning memory, multi-turn clarification ("matlab ..."),
        //    0ms offline recall, and anti-confusion filter ("5", "d", "c", "um", etc.)
        if (skillDepth == 0) {
            when (val smartStep = smartBrain.evaluateLocalMemory(trimmed)) {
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

        // Check persistent chained workflow macros (e.g., "Start Work", "Gaming Setup")
        if (skillDepth == 0 && macroEngine != null) {
            val macroReport = macroEngine.runMacroIfMatched(trimmed)
            if (macroReport != null) {
                return@withContext HybridBrainResult(
                    replyText = macroReport.summary,
                    executedDeviceCommand = true,
                )
            }
        }

        // Direct autonomous actions: link copy/open, workspace builder, and multi-finger tap
        val lowerCmd = trimmed.lowercase(Locale.ROOT)
        when {
            lowerCmd == "copy link" || lowerCmd == "copy url" || lowerCmd == "link copy karo" -> {
                val url = JarvishAccessibilityService.instance?.copyFirstVisibleLinkToClipboard()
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
                val url = JarvishAccessibilityService.instance?.openFirstVisibleLink()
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
            lowerCmd == "build workspace" || lowerCmd == "create starter code" || lowerCmd == "code workspace" -> {
                val file = appAndBuildHelper.createStarterProjectFile(
                    templateType = JarvishAppAndBuildHelper.TEMPLATE_COMPOSE,
                    copyToClipboard = true,
                )
                return@withContext if (file != null) {
                    HybridBrainResult(
                        replyText = "Created ${file.name} in workspace and copied it to your clipboard, Sir.",
                        executedDeviceCommand = true,
                    )
                } else {
                    HybridBrainResult(
                        replyText = "Could not create starter code right now, Sir.",
                        executedDeviceCommand = false,
                    )
                }
            }
            lowerCmd == "two finger tap" || lowerCmd == "2 finger tap" ||
                lowerCmd == "3 finger tap" || lowerCmd == "multi touch tap" -> {
                val fingerCount = if (lowerCmd.startsWith("3")) 3 else 2
                val dm = appContext.resources.displayMetrics
                val cy = dm.heightPixels * 0.5f
                val step = dm.widthPixels / (fingerCount + 1).toFloat()
                val pts = (1..fingerCount).map { idx -> (step * idx) to cy }
                val ok = JarvishAccessibilityService.instance?.performMultiFingerTap(pts) == true
                return@withContext accessibilityResult(
                    ok = ok,
                    enDone = "Performed $fingerCount-finger simultaneous tap, Sir.",
                    hiDone = "$fingerCount-फिंगर मल्टी-टच टैप कर दिया, सर।",
                    preferHindi = preferHindi,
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
                val msg = if (preferHindi) {
                    payload.ifBlank { "जी सर, Jarvish ऑनलाइन है। बताइए क्या करना है?" }
                } else {
                    "Yes Sir, Jarvish is online. How can I assist you?"
                }
                return@withContext HybridBrainResult(replyText = msg, executedDeviceCommand = false)
            }

            "NATIVE_MATH" -> {
                val result = UshaBinaryBridge.safeEvalMath(payload)
                if (result.isFinite()) {
                    val formatted = formatMathValue(result)
                    val reply = if (preferHindi) {
                        "सर, $payload का उत्तर $formatted है।"
                    } else {
                        "$payload = $formatted, Sir."
                    }
                    return@withContext HybridBrainResult(replyText = reply, executedDeviceCommand = true)
                }
            }

            "SYS_TORCH" -> {
                val enable = payload.equals("ON", ignoreCase = true)
                val ok = setTorchEnabled(enable)
                val reply = when {
                    ok && enable -> if (preferHindi) "टॉर्च चालू कर दी है, सर।" else "Torch turned on, Sir."
                    ok && !enable -> if (preferHindi) "टॉर्च बंद कर दी है, सर।" else "Torch turned off, Sir."
                    else -> if (preferHindi) {
                        "सर, इस डिवाइस पर फ्लैशलाइट उपलब्ध नहीं मिली।"
                    } else {
                        "Flashlight control is not available on this device, Sir."
                    }
                }
                return@withContext HybridBrainResult(replyText = reply, executedDeviceCommand = ok)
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
                    replyText = if (preferHindi) "सर, अभी समय $timeStr हो रहा है।" else "It is currently $timeStr, Sir.",
                    executedDeviceCommand = true,
                )
            }

            "SYS_DATE" -> {
                val dateStr = SimpleDateFormat("EEEE, d MMMM yyyy", Locale.getDefault()).format(Date())
                return@withContext HybridBrainResult(
                    replyText = if (preferHindi) "सर, आज की तारीख $dateStr है।" else "Today is $dateStr, Sir.",
                    executedDeviceCommand = true,
                )
            }

            "SYS_BATTERY" -> {
                val level = readBatteryPercentage()
                return@withContext HybridBrainResult(
                    replyText = if (level >= 0) {
                        if (preferHindi) "सर, बैटरी इस समय $level प्रतिशत है।" else "Battery level is currently at $level percent, Sir."
                    } else {
                        if (preferHindi) "सर, अभी बैटरी स्तर पढ़ा नहीं जा सका।" else "Unable to read the battery level right now, Sir."
                    },
                    executedDeviceCommand = true,
                )
            }

            "SYS_CANVAS" -> {
                return@withContext HybridBrainResult(
                    replyText = if (preferHindi) "कोड और कैनवास खोल दिया है, सर।" else "Opening Code & Canvas, Sir.",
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
                return@withContext launchRequestedApp(targetName, preferHindi)
            }

            "SYS_SCREEN_READ" -> {
                val snapshot = screenContext ?: captureActiveScreenContext()
                return@withContext buildConciseScreenAnswer(snapshot, preferHindi)
            }

            "SRV_VIDEO_EDIT", "SRV_RUN_CODE", "SRV_N8N_WORKFLOW" -> {
                val taskType = opcode.removePrefix("SRV_")
                return@withContext dispatchRemoteTask(taskType, payload, preferHindi)
            }
        }

        // NET_QUERY: Catch unclear, single-character, or gibberish input naturally before web lookup
        val query = payload.ifBlank { trimmed }
        if (isUnclearInput(query)) {
            return@withContext HybridBrainResult(
                replyText = UNCLEAR_INPUT_REPLY,
                executedDeviceCommand = false,
                isPlaceholderAi = false,
            )
        }

        // Zero-API-key JarvishSmartBrain.ask() with permanent offline caching & automatic action execution
        val (smartReply, actionToRun) = smartBrain.askSuspend(query)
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

    private fun buildConciseScreenAnswer(
        snapshot: ScreenContextSnapshot,
        preferHindi: Boolean,
    ): HybridBrainResult {
        if (snapshot.textNodes.isNotEmpty()) {
            val readable = snapshot.textNodes
                .filter { it.length >= 2 }
                .take(8)
                .joinToString(", ")
                .take(200)
            val reply = if (preferHindi) {
                "सर, स्क्रीन पर मुख्य रूप से यह लिखा है: $readable।"
            } else {
                "On your screen, I can read: $readable."
            }
            return HybridBrainResult(
                replyText = reply,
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
        } else {
            HybridBrainResult(
                replyText = if (preferHindi) {
                    "सर, इसके लिए Screen Control (Accessibility) चालू करें या स्क्रीन पर लक्ष्य नहीं मिला।"
                } else {
                    "Enable Screen Control in Settings or check that the item is visible on screen, Sir."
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
                replyText = if (preferHindi) "$appHindi खोल दिया है, सर।" else "Opened $appEnglish, Sir.",
                executedDeviceCommand = true,
            )
        } else {
            HybridBrainResult(
                replyText = if (preferHindi) {
                    "सर, इस डिवाइस पर $appHindi उपलब्ध नहीं मिला।"
                } else {
                    "$appEnglish could not be launched on this device, Sir."
                },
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
        private const val UNCLEAR_INPUT_REPLY =
            "Maaf kijiye Sir, main samjha nahi—aap kya kehna chahte hain?"
        private const val NO_WEB_INFO_REPLY =
            "Sir, is baare mein mujhe exact jaankari nahi mili, kya aap thoda aur detail mein bata sakte hain?"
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
