package com.example.automation

import android.content.Context
import android.content.SharedPreferences
import android.util.Log
import com.example.core.GeminiResult
import com.example.core.JarvishGeminiBrain
import com.example.services.JarvishNotifier
import com.example.services.JarvishScreenOffWorkerService
import com.example.services.JarvishServiceBridge
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.Locale
import java.util.concurrent.atomic.AtomicInteger

data class BackgroundProjectRecord(
    val id: String,
    val title: String,
    val kind: String, // CARTOON, APP_DEV, GENERAL
    val status: String, // RUNNING, COMPLETED, FAILED
    val stageLabel: String,
    val progressPercent: Int,
    val folderPath: String,
    val files: List<String>,
    val latestScriptPreview: String = "",
    val updatedAt: Long = System.currentTimeMillis(),
)

/**
 * Dual-Lane Background Project Engine ("Virtual Tab 2") for Jarvish.
 *
 * Lets the user continue using any app (YouTube, WhatsApp, games) OR turn the screen off
 * while Jarvish autonomously plans, writes scripts/code, creates project folders & files
 * in `filesDir/jarvish_workspace/<project_folder>/`, and posts live progress notifications.
 *
 * Note: Works completely on-device via Firebase AI Logic (no separate remote server URL needed).
 * While screen-OFF (locked sleep) works via PARTIAL_WAKE_LOCK + Foreground Service, no Android app
 * can run when the phone is completely powered OFF (shutdown).
 */
class JarvishBackgroundProjectWorker(
    context: Context,
    private val geminiBrain: JarvishGeminiBrain,
) {
    private val appContext: Context = context.applicationContext
    private val prefs: SharedPreferences = appContext.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
    private val workerScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val runningCount = AtomicInteger(0)
    private val listLock = Any()

    private val _activeProjects = MutableStateFlow<List<BackgroundProjectRecord>>(loadHistory())
    val activeProjects: StateFlow<List<BackgroundProjectRecord>> = _activeProjects.asStateFlow()

    fun getRunningCount(): Int = runningCount.get().coerceAtLeast(0)

    fun getLatestCompletedScript(): Pair<String, String>? {
        val latest = synchronized(listLock) {
            _activeProjects.value.firstOrNull { it.status == STATUS_COMPLETED && it.latestScriptPreview.isNotBlank() }
        } ?: return null
        return latest.title to latest.latestScriptPreview
    }

    fun startBackgroundProject(
        rawPrompt: String,
        kind: String = detectProjectKind(rawPrompt),
        preferHindi: Boolean = true,
    ): BackgroundProjectRecord {
        val title = deriveProjectTitle(rawPrompt, kind)
        val projectId = "bg_${System.currentTimeMillis()}"
        val folderName = sanitizeFolderName("${kind.lowercase(Locale.ROOT)}_${title}_${projectId.takeLast(4)}")
        val projectDir = File(File(appContext.filesDir, ROOT_WORKSPACE_DIR), folderName).apply { mkdirs() }

        val initialRecord = BackgroundProjectRecord(
            id = projectId,
            title = title,
            kind = kind,
            status = STATUS_RUNNING,
            stageLabel = "Tab 2 • Starting plan",
            progressPercent = 10,
            folderPath = projectDir.absolutePath,
            files = emptyList(),
        )
        upsertRecord(initialRecord)

        val nowRunning = runningCount.incrementAndGet()
        JarvishScreenOffWorkerService.startForTasks(appContext, nowRunning)
        JarvishServiceBridge.publishDeviceAction(
            id = projectId,
            title = "Tab 2: $title",
            stage = "Planning in background",
            progressPercent = 12,
        )

        workerScope.launch {
            runProjectPipeline(
                record = initialRecord,
                projectDir = projectDir,
                rawPrompt = rawPrompt,
                preferHindi = preferHindi,
            )
        }
        return initialRecord
    }

    private suspend fun runProjectPipeline(
        record: BackgroundProjectRecord,
        projectDir: File,
        rawPrompt: String,
        preferHindi: Boolean,
    ) {
        val createdFiles = mutableListOf<String>()
        var scriptPreview = ""
        try {
            val phases = buildPhases(record.kind, rawPrompt, preferHindi)
            val total = phases.size

            for ((index, phase) in phases.withIndex()) {
                val pct = 15 + ((index * 75) / total.coerceAtLeast(1))
                updateProgress(record.id, "Tab 2 • ${phase.stageLabel} (${index + 1}/$total)", pct, createdFiles)

                val content = generatePhaseContent(phase.prompt, phase.fallbackContent)
                val targetFile = File(projectDir, phase.fileName)
                runCatching {
                    targetFile.writeText(content, Charsets.UTF_8)
                    createdFiles.add(phase.fileName)
                }
                if (phase.isMainScript) {
                    scriptPreview = content.take(1200)
                }
            }

            val completedRecord = record.copy(
                status = STATUS_COMPLETED,
                stageLabel = "Completed (${createdFiles.size} files saved)",
                progressPercent = 100,
                files = createdFiles.toList(),
                latestScriptPreview = scriptPreview,
                updatedAt = System.currentTimeMillis(),
            )
            upsertRecord(completedRecord)
            JarvishServiceBridge.publishDeviceAction(
                id = record.id,
                title = "Tab 2: ${record.title}",
                stage = "Done • ${createdFiles.size} files",
                progressPercent = 100,
                isCompleted = true,
            )
            JarvishNotifier.notifyTaskComplete(
                context = appContext,
                title = "Jarvish • Project Ready",
                body = "${record.title}: ${createdFiles.size} files background mein save ho gayi hain, Sir.",
                playReadySound = false,
            )
        } catch (t: Throwable) {
            Log.e(TAG, "Background project failed: ${record.title}", t)
            upsertRecord(
                record.copy(
                    status = STATUS_FAILED,
                    stageLabel = "Paused safely (${createdFiles.size} saved)",
                    progressPercent = 50,
                    files = createdFiles.toList(),
                    latestScriptPreview = scriptPreview,
                    updatedAt = System.currentTimeMillis(),
                ),
            )
            JarvishServiceBridge.publishDeviceAction(
                id = record.id,
                title = "Tab 2: ${record.title}",
                stage = "Error — partial saved",
                progressPercent = 50,
                isFailed = true,
            )
        } finally {
            val left = runningCount.decrementAndGet().coerceAtLeast(0)
            if (left == 0) {
                JarvishScreenOffWorkerService.notifyTasksFinished(appContext)
            }
        }
    }

    private suspend fun generatePhaseContent(prompt: String, fallback: String): String {
        if (!geminiBrain.isFirebaseReady()) return fallback
        val result = runCatching {
            geminiBrain.generateReply(
                userPrompt = prompt,
                isVoiceMode = false,
                preferHindi = true,
            )
        }.getOrNull()
        return when (result) {
            is GeminiResult.Success -> result.text.trim().ifBlank { fallback }
            else -> fallback
        }
    }

    private data class ProjectPhase(
        val fileName: String,
        val stageLabel: String,
        val prompt: String,
        val fallbackContent: String,
        val isMainScript: Boolean = false,
    )

    private fun buildPhases(kind: String, rawPrompt: String, preferHindi: Boolean): List<ProjectPhase> {
        val langNote = if (preferHindi) "Hindi/Hinglish" else "English"
        return when (kind) {
            KIND_CARTOON -> listOf(
                ProjectPhase(
                    fileName = "01_story_outline.md",
                    stageLabel = "Story & Characters",
                    prompt = "Create a concise cartoon story outline, main characters, visual style, and 5 short scenes in $langNote for: $rawPrompt",
                    fallbackContent = "# Cartoon Outline\n\nIdea: $rawPrompt\n\n- Scene 1: Opening hook\n- Scene 2: Problem setup\n- Scene 3: Fun twist\n- Scene 4: Resolution\n- Scene 5: Moral & outro\n",
                ),
                ProjectPhase(
                    fileName = "02_script_dialogues.txt",
                    stageLabel = "Writing Script",
                    prompt = "Write a ready-to-record, short cartoon voiceover script with clear character dialogues in $langNote for: $rawPrompt",
                    fallbackContent = "CARTOON SCRIPT\nTopic: $rawPrompt\n\n[Scene 1]\nNarrator: Ek baar ki baat hai...\n[Scene 2]\nHero: Chalo milkar isse solve karte hain!\n",
                    isMainScript = true,
                ),
                ProjectPhase(
                    fileName = "03_animation_guide.md",
                    stageLabel = "Animation Steps",
                    prompt = "List exact practical step-by-step actions to create this cartoon inside a mobile animation app (FlipaClip/CapCut/Alight Motion): folder name, frames, audio, export settings. Topic: $rawPrompt",
                    fallbackContent = "# Animation App Steps\n1. Open FlipaClip / CapCut\n2. Create New Project folder\n3. Paste dialogues from 02_script_dialogues.txt\n4. Record/add voiceover & export 1080p\n",
                ),
            )
            KIND_APP_DEV -> listOf(
                ProjectPhase(
                    fileName = "01_architecture.md",
                    stageLabel = "App Architecture",
                    prompt = "Create a concise Android/app architecture plan (screens, data models, user flow, folder layout) in $langNote for: $rawPrompt",
                    fallbackContent = "# App Plan\n\nGoal: $rawPrompt\n\n- Screens: Home, Detail, Settings\n- Architecture: MVVM + StateFlow\n- Storage: Local/Cloud\n",
                ),
                ProjectPhase(
                    fileName = "02_core_code.kt",
                    stageLabel = "Generating Code",
                    prompt = "Write clean, ready-to-use Kotlin Jetpack Compose starter code for the main screen of: $rawPrompt. Keep it focused and compilable.",
                    fallbackContent = "// Starter template for: $rawPrompt\n// Customize UI & ViewModel state inside your project.\n",
                    isMainScript = true,
                ),
                ProjectPhase(
                    fileName = "03_build_checklist.md",
                    stageLabel = "Build Checklist",
                    prompt = "Give a short practical build, testing, and APK release checklist for: $rawPrompt",
                    fallbackContent = "# Build Checklist\n1. Review 01_architecture.md\n2. Paste 02_core_code.kt into app module\n3. Verify permissions & compile\n4. Test on device\n",
                ),
            )
            else -> listOf(
                ProjectPhase(
                    fileName = "01_plan.md",
                    stageLabel = "Planning Steps",
                    prompt = "Create a clear, structured step-by-step action plan in $langNote for: $rawPrompt",
                    fallbackContent = "# Action Plan\n\nTask: $rawPrompt\n\n1. Prepare materials\n2. Execute core steps\n3. Review and finalize\n",
                ),
                ProjectPhase(
                    fileName = "02_deliverable.txt",
                    stageLabel = "Creating Content",
                    prompt = "Produce the main useful deliverable content in $langNote for: $rawPrompt",
                    fallbackContent = "Deliverable for: $rawPrompt\n",
                    isMainScript = true,
                ),
            )
        }
    }

    private fun updateProgress(id: String, stage: String, percent: Int, files: List<String>) {
        val current = synchronized(listLock) { _activeProjects.value.firstOrNull { it.id == id } } ?: return
        val updated = current.copy(
            stageLabel = stage,
            progressPercent = percent.coerceIn(0, 99),
            files = files.toList(),
            updatedAt = System.currentTimeMillis(),
        )
        upsertRecord(updated)
        JarvishServiceBridge.publishDeviceAction(
            id = id,
            title = "Tab 2: ${current.title}",
            stage = stage,
            progressPercent = percent,
        )
    }

    private fun upsertRecord(record: BackgroundProjectRecord) {
        synchronized(listLock) {
            val updated = (listOf(record) + _activeProjects.value.filterNot { it.id == record.id })
                .sortedByDescending { it.updatedAt }
                .take(MAX_HISTORY)
            _activeProjects.value = updated
            saveHistory(updated)
        }
    }

    private fun saveHistory(items: List<BackgroundProjectRecord>) {
        runCatching {
            val arr = JSONArray()
            items.forEach { r ->
                val filesArr = JSONArray().apply { r.files.forEach { put(it) } }
                arr.put(
                    JSONObject()
                        .put("id", r.id)
                        .put("title", r.title)
                        .put("kind", r.kind)
                        .put("status", r.status)
                        .put("stageLabel", r.stageLabel)
                        .put("progressPercent", r.progressPercent)
                        .put("folderPath", r.folderPath)
                        .put("files", filesArr)
                        .put("latestScriptPreview", r.latestScriptPreview)
                        .put("updatedAt", r.updatedAt),
                )
            }
            prefs.edit().putString(KEY_HISTORY, arr.toString()).apply()
        }
    }

    private fun loadHistory(): List<BackgroundProjectRecord> {
        val raw = prefs.getString(KEY_HISTORY, null).orEmpty()
        if (raw.isBlank()) return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            buildList {
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val id = o.optString("id").takeIf { it.isNotBlank() } ?: continue
                    val filesArr = o.optJSONArray("files")
                    val filesList = if (filesArr != null) {
                        List(filesArr.length()) { idx -> filesArr.optString(idx) }.filter { it.isNotBlank() }
                    } else emptyList()
                    add(
                        BackgroundProjectRecord(
                            id = id,
                            title = o.optString("title", "Project"),
                            kind = o.optString("kind", KIND_GENERAL),
                            status = o.optString("status", STATUS_COMPLETED),
                            stageLabel = o.optString("stageLabel", "Saved"),
                            progressPercent = o.optInt("progressPercent", 100),
                            folderPath = o.optString("folderPath", ""),
                            files = filesList,
                            latestScriptPreview = o.optString("latestScriptPreview", ""),
                            updatedAt = o.optLong("updatedAt", 0L),
                        ),
                    )
                }
            }
        }.getOrDefault(emptyList())
    }

    fun formatStatusSummary(preferHindi: Boolean = true): String {
        val items = _activeProjects.value
        if (items.isEmpty()) {
            return if (preferHindi) {
                "Sir, abhi Tab 2 (background) mein koi project nahi chal raha. Boliye jaise: \"background mein cartoon script banao\" ya \"background mein app plan banao\"."
            } else {
                "No background projects yet, Sir. Try: \"build a cartoon script in background\"."
            }
        }
        return items.take(4).joinToString("\n") { p ->
            val icon = when (p.status) {
                STATUS_RUNNING -> "⏳"
                STATUS_COMPLETED -> "✅"
                else -> "⚠️"
            }
            "$icon ${p.title} (${p.progressPercent}%) — ${p.stageLabel}"
        }
    }

    private fun deriveProjectTitle(rawPrompt: String, kind: String): String {
        val cleaned = rawPrompt
            .replace(Regex("(?i)(background\\s+mein|peeche|tab\\s*2|cartoon\\s+banao|app\\s+banao|project\\s+banao|script\\s+banao)"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
        if (cleaned.length >= 3) return cleaned.take(36)
        return when (kind) {
            KIND_CARTOON -> "Cartoon Studio Project"
            KIND_APP_DEV -> "Android App Project"
            else -> "Jarvish Background Task"
        }
    }

    private fun sanitizeFolderName(name: String): String =
        name.lowercase(Locale.ROOT)
            .replace(Regex("[^a-z0-9_]+"), "_")
            .trim('_')
            .take(42)
            .ifBlank { "project" }

    companion object {
        private const val TAG = "JarvishBgProject"
        private const val PREF_NAME = "jarvish_bg_projects"
        private const val KEY_HISTORY = "history_json"
        private const val ROOT_WORKSPACE_DIR = "jarvish_workspace"
        private const val MAX_HISTORY = 15

        const val KIND_CARTOON = "CARTOON"
        const val KIND_APP_DEV = "APP_DEV"
        const val KIND_GENERAL = "GENERAL"

        const val STATUS_RUNNING = "RUNNING"
        const val STATUS_COMPLETED = "COMPLETED"
        const val STATUS_FAILED = "FAILED"

        fun detectProjectKind(rawPrompt: String): String {
            val lower = rawPrompt.lowercase(Locale.ROOT)
            return when {
                lower.contains("cartoon") || lower.contains("animation") || lower.contains("anime") ||
                    lower.contains("story") || lower.contains("script") || lower.contains("kahani") ||
                    lower.contains("कार्टून") || lower.contains("एनिमेशन") -> KIND_CARTOON
                lower.contains("app") || lower.contains("kotlin") || lower.contains("code") ||
                    lower.contains("website") || lower.contains("develop") || lower.contains("apk") ||
                    lower.contains("ऐप") || lower.contains("कोड") -> KIND_APP_DEV
                else -> KIND_GENERAL
            }
        }
    }
}
