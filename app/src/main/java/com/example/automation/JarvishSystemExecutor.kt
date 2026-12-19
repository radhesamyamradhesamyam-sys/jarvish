package com.example.automation

import android.content.Context
import android.content.Intent
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.net.Uri
import android.provider.AlarmClock
import android.provider.MediaStore
import android.provider.Settings
import com.example.background.JarvishTaskExecutor
import com.example.services.JarvishAccessibilityService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.util.Locale

data class ExecutionResult(
    val executed: Boolean,
    val label: String? = null,
)

/**
 * Central device-action executor invoked whenever `JarvishSmartBrain.ask(...)` returns an
 * `actionToRun` (e.g., `"open youtube"`, `"camera kholo"`, `"torch on"`, `"scroll down"`,
 * `"copy link"`), or directly from `JarvishHybridBrain`.
 */
class JarvishSystemExecutor(
    context: Context,
    private val appAndBuildHelper: JarvishAppAndBuildHelper = JarvishAppAndBuildHelper(context),
    private val macroEngine: JarvishMacroEngine? = null,
) {
    private val appContext = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + JarvishTaskExecutor.dispatcher)

    /**
     * Runs [rawAction] off the Main thread (safe for Java/UI callers).
     */
    @JvmOverloads
    fun executeAsync(rawAction: String?, onDone: ((ExecutionResult) -> Unit)? = null) {
        scope.launch {
            val result = execute(rawAction)
            onDone?.invoke(result)
        }
    }

    suspend fun execute(rawAction: String?): ExecutionResult {
        val cleaned = rawAction?.trim().orEmpty()
        if (cleaned.isEmpty()) {
            return ExecutionResult(executed = false)
        }
        val lower = cleaned.lowercase(Locale.ROOT)

        // 1. Check saved multi-step macros first
        val macroReport = macroEngine?.runMacroIfMatched(cleaned)
        if (macroReport != null) {
            return ExecutionResult(executed = true, label = macroReport.summary)
        }

        // 2. Flashlight / Torch
        when {
            lower == "torch on" || lower == "flashlight on" || lower == "flash on" ||
                lower == "torch chalu karo" || lower == "light chalu karo" -> {
                val ok = setTorchEnabled(true)
                return ExecutionResult(executed = ok, label = "Torch On")
            }
            lower == "torch off" || lower == "flashlight off" || lower == "flash off" ||
                lower == "torch band karo" || lower == "light band karo" -> {
                val ok = setTorchEnabled(false)
                return ExecutionResult(executed = ok, label = "Torch Off")
            }
        }

        // 3. System Navigation & Accessibility Actions
        when {
            lower == "back" || lower == "go back" || lower == "piche jao" || lower == "peeche jao" -> {
                val ok = JarvishAccessibilityService.instance?.performBack() == true
                return ExecutionResult(executed = ok, label = "Back")
            }
            lower == "home" || lower == "go home" || lower == "home screen" -> {
                val ok = JarvishAccessibilityService.instance?.performHome() == true
                return ExecutionResult(executed = ok, label = "Home")
            }
            lower == "scroll down" || lower == "niche scroll karo" -> {
                val ok = JarvishAccessibilityService.instance?.scrollScreen(forward = true) == true
                return ExecutionResult(executed = ok, label = "Scroll Down")
            }
            lower == "scroll up" || lower == "upar scroll karo" -> {
                val ok = JarvishAccessibilityService.instance?.scrollScreen(forward = false) == true
                return ExecutionResult(executed = ok, label = "Scroll Up")
            }
            lower == "copy link" || lower == "copy url" || lower == "link copy karo" -> {
                val url = JarvishAccessibilityService.instance?.copyFirstVisibleLinkToClipboard()
                return ExecutionResult(executed = url != null, label = url)
            }
            lower == "open link" || lower == "open url" || lower == "link kholo" -> {
                val url = JarvishAccessibilityService.instance?.openFirstVisibleLink()
                return ExecutionResult(executed = url != null, label = url)
            }
            lower.startsWith("tap ") || lower.startsWith("click ") -> {
                val target = cleaned.substringAfter(' ').trim()
                val ok = target.isNotEmpty() &&
                    JarvishAccessibilityService.instance?.clickNodeByText(target) == true
                return ExecutionResult(executed = ok, label = target)
            }
            lower.startsWith("type ") -> {
                val text = cleaned.substringAfter(' ').trim()
                val ok = text.isNotEmpty() &&
                    JarvishAccessibilityService.instance?.typeTextInFocusedOrMatchingField(text) == true
                return ExecutionResult(executed = ok, label = text)
            }
        }

        // 4. App Launches ("open youtube", "camera kholo", "wifi settings", "bgmi chalu karo", etc.)
        val appTarget = extractAppTarget(cleaned)
        return launchAppOrSetting(appTarget)
    }

    private fun extractAppTarget(raw: String): String {
        val trimmed = raw.trim()
        val lower = trimmed.lowercase(Locale.ROOT)
        return when {
            lower.startsWith("open ") -> trimmed.substring(5).trim()
            lower.startsWith("launch ") -> trimmed.substring(7).trim()
            lower.startsWith("start ") -> trimmed.substring(6).trim()
            lower.endsWith(" chalu karo") -> trimmed.dropLast(11).trim()
            lower.endsWith(" open karo") -> trimmed.dropLast(10).trim()
            lower.endsWith(" kholo") -> trimmed.dropLast(6).trim()
            else -> trimmed
        }
    }

    fun launchAppOrSetting(rawTarget: String): ExecutionResult {
        val target = rawTarget.trim()
        if (target.isEmpty()) return ExecutionResult(executed = false)
        val q = target.lowercase(Locale.ROOT)

        return when {
            matchesAny(q, "wifi", "wi-fi", "वाई-फाई") ->
                ExecutionResult(tryStartIntent(Intent(Settings.ACTION_WIFI_SETTINGS)), "Wi-Fi Settings")
            matchesAny(q, "bluetooth", "ब्लूटूथ") ->
                ExecutionResult(tryStartIntent(Intent(Settings.ACTION_BLUETOOTH_SETTINGS)), "Bluetooth Settings")
            matchesAny(q, "settings", "सेटिंग्स") ->
                ExecutionResult(tryStartIntent(Intent(Settings.ACTION_SETTINGS)), "Settings")
            matchesAny(q, "camera", "कैमरा") ->
                ExecutionResult(tryStartIntent(Intent(MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA)), "Camera")
            matchesAny(q, "youtube", "यूट्यूब") ->
                ExecutionResult(
                    tryLaunchPackage("com.google.android.youtube") ||
                        tryStartIntent(Intent(Intent.ACTION_VIEW, Uri.parse("https://www.youtube.com"))),
                    "YouTube",
                )
            matchesAny(q, "chrome", "browser", "क्रोम") ->
                ExecutionResult(
                    tryLaunchPackage("com.android.chrome") ||
                        tryStartIntent(Intent(Intent.ACTION_VIEW, Uri.parse("https://www.google.com"))),
                    "Chrome",
                )
            matchesAny(q, "phone", "dialer", "फ़ोन") ->
                ExecutionResult(tryStartIntent(Intent(Intent.ACTION_DIAL)), "Phone")
            matchesAny(q, "clock", "alarm", "घड़ी", "अलार्म") ->
                ExecutionResult(tryStartIntent(Intent(AlarmClock.ACTION_SHOW_ALARMS)), "Clock")
            matchesAny(q, "maps", "मैप्स") ->
                ExecutionResult(
                    tryLaunchPackage("com.google.android.apps.maps") ||
                        tryStartIntent(Intent(Intent.ACTION_VIEW, Uri.parse("geo:0,0?q="))),
                    "Maps",
                )
            else -> {
                val matched = appAndBuildHelper.launchAppByFuzzyName(q)
                ExecutionResult(executed = matched != null, label = matched ?: target)
            }
        }
    }

    fun setTorchEnabled(enabled: Boolean): Boolean = runCatching {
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
        @JvmStatic
        fun executeAction(context: Context, actionToRun: String?) {
            JarvishSystemExecutor(context).executeAsync(actionToRun)
        }
    }
}
