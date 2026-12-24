package com.example.automation

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.util.Log
import com.example.services.JarvishAccessibilityService
import com.example.services.JarvishServiceBridge
import com.example.util.JarvishClipboardHelper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.util.Locale

data class WorkflowReport(
    val executed: Boolean,
    val completedSteps: Int,
    val replyText: String,
)

/**
 * Autonomous multi-step UI workflow runner for Jarvish.
 *
 * Unlike a one-shot app launcher, this runner:
 *  1. Exits Jarvish cleanly (Home) or uses Slide/SLATYED drawer/recents swipes when needed.
 *  2. Launches the target app and waits for its UI tree to stabilize.
 *  3. Automatically creates a new project/folder (+ / New / Create / Folder),
 *     focuses the input field, and types/pastes the requested name or script.
 *  4. Always copies any prepared script/text to the clipboard as a zero-failure backup
 *     for custom canvas animation apps.
 */
class JarvishAutonomousWorkflowRunner(
    context: Context,
    private val appHelper: JarvishAppAndBuildHelper,
) {
    private val appContext: Context = context.applicationContext

    suspend fun runAutoWorkflow(
        targetAppName: String,
        folderOrProjectName: String? = null,
        textToType: String? = null,
        useSlideExit: Boolean = false,
        preferHindi: Boolean = true,
    ): WorkflowReport = withContext(Dispatchers.IO) {
        val service = JarvishAccessibilityService.instance
        val stepsDone = mutableListOf<String>()
        val actionId = "auto_workflow"

        // Always put ready script/text on clipboard so even custom canvas apps can paste instantly
        if (!textToType.isNullOrBlank()) {
            runCatching {
                val cm = appContext.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                JarvishClipboardHelper.markInternalCopy(textToType)
                cm?.setPrimaryClip(ClipData.newPlainText("Jarvish Script", textToType))
            }
        }

        JarvishServiceBridge.publishDeviceAction(
            id = actionId,
            title = "Auto: $targetAppName",
            stage = "Exiting current screen",
            progressPercent = 18,
        )

        // Step 1: Exit Jarvish cleanly (or slide drawer/recents if direct tap/switch failed)
        if (service != null) {
            if (useSlideExit) {
                service.exitCurrentAppAndSlideDrawer(openDrawer = true)
                delay(750L)
                stepsDone.add("slide drawer")
            } else if (!service.isInsideExternalApp(appContext.packageName)) {
                service.performHome()
                delay(450L)
                stepsDone.add("exited Jarvish")
            }
        }

        // Step 2: Launch target app via fuzzy PackageManager match
        JarvishServiceBridge.publishDeviceAction(
            id = actionId,
            title = "Auto: $targetAppName",
            stage = "Opening $targetAppName",
            progressPercent = 40,
        )
        val launched = appHelper.launchAppByFuzzyName(targetAppName)
        if (launched == null) {
            if (service != null) {
                // Slide fallback: open app drawer and try tapping app icon label directly
                service.exitCurrentAppAndSlideDrawer(openDrawer = true)
                delay(850L)
                val tapped = service.clickNodeByText(targetAppName)
                if (!tapped) {
                    JarvishServiceBridge.publishDeviceAction(
                        id = actionId,
                        title = "Auto: $targetAppName",
                        stage = "App not found",
                        progressPercent = 20,
                        isFailed = true,
                    )
                    return@withContext WorkflowReport(
                        executed = false,
                        completedSteps = stepsDone.size,
                        replyText = if (preferHindi) {
                            "Sir, '$targetAppName' app device mein nahi mila. Slide karke app drawer khol diya hai, aap naam check karke bataiye."
                        } else {
                            "Couldn't find '$targetAppName' installed, Sir. I slid open your app drawer so you can pick it."
                        },
                    )
                }
                stepsDone.add("opened via slide")
            } else {
                return@withContext WorkflowReport(
                    executed = false,
                    completedSteps = stepsDone.size,
                    replyText = if (preferHindi) {
                        "Sir, '$targetAppName' app install nahi mila. Auto-touch aur slide ke liye Accessibility bhi on rakhiye."
                    } else {
                        "App '$targetAppName' wasn't found, Sir."
                    },
                )
            }
        } else {
            stepsDone.add("opened $launched")
        }

        if (service == null) {
            return@withContext WorkflowReport(
                executed = true,
                completedSteps = stepsDone.size,
                replyText = if (preferHindi) {
                    "Ji Sir, $targetAppName khol diya hai. Andar folder banane aur auto-type karne ke liye Accessibility permission on kijiye."
                } else {
                    "Opened $targetAppName, Sir. Enable Accessibility so I can tap, create folders, and type automatically."
                },
            )
        }

        // Wait for app UI tree to load
        delay(1450L)

        // Step 3: Optionally tap "New / Create / + / Folder" inside the target app
        if (!folderOrProjectName.isNullOrBlank() || !textToType.isNullOrBlank()) {
            JarvishServiceBridge.publishDeviceAction(
                id = actionId,
                title = "Auto: $targetAppName",
                stage = "Creating new project/folder",
                progressPercent = 65,
            )
            val createTargets = listOf(
                "new project", "create project", "new folder", "create folder",
                "new", "create", "add", "plus", "compose", "start creating",
            )
            var tappedCreate = false
            for (term in createTargets) {
                if (service.clickNodeByText(term)) {
                    tappedCreate = true
                    stepsDone.add("tapped '$term'")
                    delay(950L)
                    break
                }
            }
            if (!tappedCreate) {
                Log.i(TAG, "No direct create button found on first screen of $targetAppName")
            }
        }

        // Step 4: Type folder/project name or script into focused/first editable box
        val valueToEnter = folderOrProjectName?.takeIf { it.isNotBlank() } ?: textToType?.takeIf { it.isNotBlank() }
        if (!valueToEnter.isNullOrBlank()) {
            JarvishServiceBridge.publishDeviceAction(
                id = actionId,
                title = "Auto: $targetAppName",
                stage = "Typing into field",
                progressPercent = 85,
            )
            val typed = service.typeTextInFocusedOrMatchingField(valueToEnter)
            if (typed) {
                stepsDone.add("typed text")
                delay(400L)
                // Try confirming name dialog if one is open
                if (!folderOrProjectName.isNullOrBlank()) {
                    if (service.clickNodeByText("create") || service.clickNodeByText("ok") || service.clickNodeByText("save")) {
                        stepsDone.add("confirmed")
                    }
                }
            }
        }

        JarvishServiceBridge.publishDeviceAction(
            id = actionId,
            title = "Auto: $targetAppName",
            stage = "Completed (${stepsDone.size} steps)",
            progressPercent = 100,
            isCompleted = true,
        )

        val clipNote = if (!textToType.isNullOrBlank()) " Script clipboard mein ready hai." else ""
        val reply = if (preferHindi) {
            "Ji Sir, ${stepsDone.joinToString(" → ")} complete ho gaya.$clipNote"
        } else {
            "Done, Sir: ${stepsDone.joinToString(" → ")}.$clipNote"
        }
        WorkflowReport(
            executed = true,
            completedSteps = stepsDone.size,
            replyText = reply,
        )
    }

    companion object {
        private const val TAG = "JarvishAutoWorkflow"

        fun isSlideOrSwitchCommand(lower: String): Boolean =
            lower.contains("slide") ||
                lower.contains("slaid") ||
                lower.contains("slatyed") ||
                lower.contains("slided") ||
                lower.contains("edge swipe") ||
                lower.contains("recents kholo") ||
                lower.contains("app drawer") ||
                lower.contains("app cut") ||
                lower.contains("app kat") ||
                lower.contains("स्लाइड") ||
                lower.contains("स्वाइप")

        fun isMultiStepCreatePrompt(lower: String): Boolean {
            val hasCreateVerb = lower.contains("folder") ||
                lower.contains("foldar") ||
                lower.contains("new project") ||
                lower.contains("naya project") ||
                lower.contains("script type") ||
                lower.contains("taip karo") ||
                lower.contains("type karo") ||
                lower.contains("auto") ||
                lower.contains("फोल्डर") ||
                lower.contains("प्रोजेक्ट बनाओ")
            val hasAppCue = lower.contains("kholo") || lower.contains("open") || lower.contains("app") ||
                lower.contains("flipaclip") || lower.contains("capcut") || lower.contains("alight") ||
                lower.contains("kinemaster") || lower.contains("canva") || lower.contains("notes") ||
                lower.contains("खोलो") || lower.contains("ऐप")
            return hasCreateVerb && hasAppCue
        }
    }
}
