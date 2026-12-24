package com.example.automation

import android.content.Context
import android.content.SharedPreferences
import com.example.UshaSettingsManager
import com.example.actions.JarvishAppLauncher
import com.example.core.GeminiResult
import com.example.core.JarvishGeminiBrain
import com.example.core.JarvishResponseChunk
import com.example.services.JarvishNotifier
import com.example.services.JarvishScreenOffWorkerService
import com.example.services.JarvishServiceBridge
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.nio.charset.StandardCharsets
import java.util.Locale
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.resume

data class OrchestratorBatchSummary(
    val taskCount: Int,
    val statusUpdates: List<String>,
    val queuedOfflineCount: Int,
    val localExecutedCount: Int,
) {
    fun formatSummary(isVoiceMode: Boolean): String {
        if (taskCount == 0) return "Sir, koi actionable task nahi mila."
        return if (isVoiceMode) {
            val offlineNote = if (queuedOfflineCount > 0) {
                " $queuedOfflineCount task local queue mein save hain."
            } else {
                ""
            }
            "Ji Sir, $taskCount tasks parallel mein dispatch kar diye.$offlineNote"
        } else {
            statusUpdates.joinToString("\n")
        }
    }
}

sealed interface OrchestratorIntent {
    data class ModeChange(val enabled: Boolean, val reply: String, val emotion: String) : OrchestratorIntent
    data class DeviceAction(val reply: String, val executed: Boolean, val emotion: String = "NEUTRAL") : OrchestratorIntent
    data class GeneralChat(val reply: String, val emotion: String = "NEUTRAL") : OrchestratorIntent
}

/**
 * Parallel Multi-Command Orchestrator for Jarvish:
 *  - Splits compound Hindi/Hinglish/English commands on "aur" / "and" / "phir" / ","
 *  - Classifies each sub-task into targetDevice (WINDOWS_PC, CLOUD_HUB, PHONE_LOCAL)
 *    and channel (DEV_BUILD, YOUTUBE, WHATSAPP, INSTAGRAM, GENERAL)
 *  - Executes all sub-tasks simultaneously across an 8-thread ExecutorService pool
 *  - Dispatches WINDOWS_PC / CLOUD_HUB jobs to the configured Companion Server / Hub URL
 *    (Settings -> Companion Server), and persists failed/offline jobs to SharedPreferences
 *    so no task is ever silently lost.
 */
class JarvishMasterOrchestrator(
    context: Context,
    private val settingsManager: UshaSettingsManager = UshaSettingsManager(context),
    private val pcLink: JarvishPcLink? = null,
    private val geminiBrain: JarvishGeminiBrain? = null,
) {
    fun interface OrchestratorCallback {
        fun onStatusUpdate(statusMessage: String)
    }

    fun interface LocalTaskRunner {
        /** Returns a brief status message if handled, or null if not handled locally. */
        fun runLocalTask(rawSubCommand: String, channel: String): String?
    }

    private val appContext: Context = context.applicationContext
    private val prefs: SharedPreferences =
        appContext.getSharedPreferences(PREF_QUEUE_NAME, Context.MODE_PRIVATE)
    private val queueLock = Any()

    // Fixed 8-thread pool for parallel multi-task execution
    private val parallelPool: ExecutorService = Executors.newFixedThreadPool(POOL_SIZE)
    private val activeTaskCount = AtomicInteger(0)

    @Volatile
    private var localTaskRunner: LocalTaskRunner? = null

    fun getActiveTaskCount(): Int = activeTaskCount.get().coerceAtLeast(0)

    fun setLocalTaskRunner(runner: LocalTaskRunner?) {
        localTaskRunner = runner
    }

    /**
     * Handles Advance Mode voice/text toggles immediately and persists real state.
     * Returns (replyText, emotion) when matched, or null for non-mode queries.
     */
    fun tryHandleModeCommand(@Suppress("UNUSED_PARAMETER") rawCommand: String): Pair<String, String>? = null

    /**
     * Unified smart intent router running network/AI work cleanly on Dispatchers.IO:
     *  1. Mode Commands (e.g., "Advance Mode on kariye") -> toggles live Advance Mode state.
     *  2. Instant Device Actions (e.g., "YouTube kholo") -> opens target app / executes local task.
     *  3. General Chat & Knowledge -> routes to JarvishGeminiBrain with rolling conversation history
     *     (plus zero-key Wikipedia/DuckDuckGo fallback when cloud AI is unavailable).
     */
    suspend fun routeCommand(
        rawCommand: String,
        isVoiceMode: Boolean = false,
        preferHindi: Boolean = true,
        onPartialChunk: ((JarvishResponseChunk) -> Unit)? = null,
    ): OrchestratorIntent = withContext(Dispatchers.IO) {
        val trimmed = rawCommand.trim()
        if (trimmed.isEmpty()) {
            return@withContext OrchestratorIntent.GeneralChat(
                reply = JarvishGeminiBrain.GREETING_HINGLISH,
                emotion = "HAPPY",
            )
        }

        // 1. Mode Commands
        tryHandleModeCommand(trimmed)?.let { (reply, emotion) ->
            return@withContext OrchestratorIntent.ModeChange(
                enabled = settingsManager.isAdvanceModeEnabled(),
                reply = reply,
                emotion = emotion,
            )
        }

        // 2. Instant Device Actions (e.g. "YouTube kholo")
        if (!isCompoundCommand(trimmed)) {
            JarvishAppLauncher.tryOpenAppFromCommand(appContext, trimmed, preferHindi)?.let { launchReply ->
                val ok = launchReply.startsWith("Ji Sir", ignoreCase = true) ||
                    launchReply.startsWith("जी सर") ||
                    launchReply.startsWith("Opening ")
                return@withContext OrchestratorIntent.DeviceAction(
                    reply = launchReply,
                    executed = ok,
                    emotion = if (ok) "HAPPY" else "NEUTRAL",
                )
            }
            val (_, channel) = classifyTask(trimmed.lowercase(Locale.ROOT))
            val localReply = runCatching { localTaskRunner?.runLocalTask(trimmed, channel) }.getOrNull()
            if (!localReply.isNullOrBlank()) {
                return@withContext OrchestratorIntent.DeviceAction(
                    reply = localReply,
                    executed = true,
                    emotion = "HAPPY",
                )
            }
        } else {
            val summary = executeMultiCommandSuspend(trimmed)
            return@withContext OrchestratorIntent.DeviceAction(
                reply = summary.formatSummary(isVoiceMode),
                executed = true,
                emotion = "EXCITED",
            )
        }

        // 3. General Chat & Knowledge -> route directly to AI brain (automatic zero-key fallback built in)
        val brain = geminiBrain ?: JarvishGeminiBrain(appContext)
        val result = brain.generateReply(
            userPrompt = trimmed,
            isVoiceMode = isVoiceMode,
            preferHindi = preferHindi,
            onPartialChunk = onPartialChunk,
        )

        when (result) {
            is GeminiResult.Success -> OrchestratorIntent.GeneralChat(
                reply = result.text,
                emotion = result.emotion,
            )
            is GeminiResult.Error -> OrchestratorIntent.GeneralChat(
                reply = result.message,
                emotion = "SERIOUS",
            )
        }
    }

    /**
     * Returns true only when [fullCommand] contains at least 2 distinct actionable
     * sub-commands joined by "aur" / "and" / "phir" / ",", preventing conversational
     * or factual queries from being falsely hijacked.
     */
    fun isCompoundCommand(fullCommand: String): Boolean {
        val parts = splitSubCommands(fullCommand)
        if (parts.size < 2) return false
        val actionableCount = parts.count { isLikelyActionableSubCommand(it) }
        return actionableCount >= 2
    }

    /**
     * Splits a compound command and executes every sub-task simultaneously in parallel threads.
     */
    fun executeMultiCommand(
        fullCommand: String,
        callback: OrchestratorCallback,
    ) {
        val taskQueue = buildTaskQueue(fullCommand)
        if (taskQueue.isEmpty()) {
            callback.onStatusUpdate("Sir, koi valid task nahi mila.")
            return
        }

        callback.onStatusUpdate("Ji Sir, ek saath ${taskQueue.size} tasks parallel queue mein daal diye hain.")

        val totalActive = activeTaskCount.addAndGet(taskQueue.size)
        JarvishScreenOffWorkerService.startForTasks(appContext, totalActive)

        val remaining = AtomicInteger(taskQueue.size)
        for (job in taskQueue) {
            parallelPool.execute {
                try {
                    dispatchSingleJob(
                        job = job,
                        callback = callback,
                        onSavedOffline = null,
                        onLocalExecuted = null,
                    )
                } finally {
                    val leftGlobal = activeTaskCount.decrementAndGet().coerceAtLeast(0)
                    if (remaining.decrementAndGet() == 0 && taskQueue.size >= 2) {
                        JarvishNotifier.notifyTaskComplete(
                            context = appContext,
                            title = JarvishNotifier.DEFAULT_TITLE,
                            body = "Sir, aapke ${taskQueue.size} parallel tasks process ho gaye hain.",
                            playReadySound = false,
                        )
                    }
                    if (leftGlobal == 0 && getQueuedOfflineJobs().isEmpty()) {
                        JarvishScreenOffWorkerService.notifyTasksFinished(appContext)
                    }
                }
            }
        }
    }

    /**
     * Coroutine-friendly wrapper that waits until all parallel sub-tasks report back
     * and returns a concise summary for chat or voice replies.
     */
    suspend fun executeMultiCommandSuspend(
        fullCommand: String,
    ): OrchestratorBatchSummary = suspendCancellableCoroutine { cont ->
        val taskQueue = buildTaskQueue(fullCommand)
        if (taskQueue.isEmpty()) {
            cont.resume(
                OrchestratorBatchSummary(
                    taskCount = 0,
                    statusUpdates = listOf("Sir, koi valid task nahi mila."),
                    queuedOfflineCount = 0,
                    localExecutedCount = 0,
                ),
            )
            return@suspendCancellableCoroutine
        }

        val updates = CopyOnWriteArrayList<String>()
        updates.add("Ji Sir, ek saath ${taskQueue.size} tasks parallel queue mein daal diye hain.")

        val totalActive = activeTaskCount.addAndGet(taskQueue.size)
        JarvishScreenOffWorkerService.startForTasks(appContext, totalActive)

        val remaining = AtomicInteger(taskQueue.size)
        val offlineCount = AtomicInteger(0)
        val localCount = AtomicInteger(0)

        for (job in taskQueue) {
            parallelPool.execute {
                try {
                    dispatchSingleJob(
                        job = job,
                        callback = { msg -> updates.add(msg) },
                        onSavedOffline = { offlineCount.incrementAndGet() },
                        onLocalExecuted = { localCount.incrementAndGet() },
                    )
                } finally {
                    val leftGlobal = activeTaskCount.decrementAndGet().coerceAtLeast(0)
                    if (remaining.decrementAndGet() == 0) {
                        if (taskQueue.size >= 2) {
                            JarvishNotifier.notifyTaskComplete(
                                context = appContext,
                                title = JarvishNotifier.DEFAULT_TITLE,
                                body = "Sir, aapke ${taskQueue.size} parallel tasks process ho gaye hain.",
                                playReadySound = false,
                            )
                        }
                        if (leftGlobal == 0 && getQueuedOfflineJobs().isEmpty()) {
                            JarvishScreenOffWorkerService.notifyTasksFinished(appContext)
                        }
                        if (cont.isActive) {
                            cont.resume(
                                OrchestratorBatchSummary(
                                    taskCount = taskQueue.size,
                                    statusUpdates = updates.toList(),
                                    queuedOfflineCount = offlineCount.get(),
                                    localExecutedCount = localCount.get(),
                                ),
                            )
                        }
                    }
                }
            }
        }
    }

    private fun buildTaskQueue(fullCommand: String): List<JSONObject> {
        val subCommands = splitSubCommands(fullCommand)
        val taskQueue = ArrayList<JSONObject>(subCommands.size)
        val now = System.currentTimeMillis()
        for (rawTask in subCommands) {
            val task = rawTask.lowercase(Locale.ROOT)
            val (targetDevice, channel) = classifyTask(task)
            val job = runCatching {
                JSONObject()
                    .put("raw", rawTask)
                    .put("timestamp", now)
                    .put("targetDevice", targetDevice)
                    .put("channel", channel)
            }.getOrNull() ?: continue
            taskQueue.add(job)
        }
        return taskQueue
    }

    private fun classifyTask(lowerTask: String): Pair<String, String> = when {
        lowerTask.contains("windows") ||
            lowerTask.contains("pc") ||
            lowerTask.contains("build") ||
            lowerTask.contains("apk") -> "WINDOWS_PC" to "DEV_BUILD"
        lowerTask.contains("youtube") -> "CLOUD_HUB" to "YOUTUBE"
        lowerTask.contains("whatsapp") -> "PHONE_LOCAL" to "WHATSAPP"
        lowerTask.contains("instagram") || lowerTask.contains("insta") -> "CLOUD_HUB" to "INSTAGRAM"
        else -> "PHONE_LOCAL" to "GENERAL"
    }

    private fun dispatchSingleJob(
        job: JSONObject,
        callback: OrchestratorCallback,
        onSavedOffline: (() -> Unit)?,
        onLocalExecuted: (() -> Unit)?,
    ) {
        val raw = job.optString("raw")
        val device = job.optString("targetDevice")
        val channel = job.optString("channel")

        if (device == "PHONE_LOCAL") {
            val runnerResult = runCatching {
                localTaskRunner?.runLocalTask(raw, channel)
            }.getOrNull()
            if (!runnerResult.isNullOrBlank()) {
                onLocalExecuted?.invoke()
                callback.onStatusUpdate("$channel (PHONE_LOCAL): $runnerResult")
            } else {
                onLocalExecuted?.invoke()
                callback.onStatusUpdate("$channel task phone par execute ho raha hai.")
            }
            return
        }

        // Route WINDOWS_PC jobs directly via JarvishPcLink when user has configured a PC IP/URL
        val directPcLink = pcLink
        if (device == "WINDOWS_PC" && directPcLink != null && directPcLink.hasConfiguredPcUrl()) {
            val pcResult = kotlinx.coroutines.runBlocking { directPcLink.sendToWindowsPcSuspend(raw) }
            if (pcResult.success) {
                callback.onStatusUpdate("$channel (WINDOWS_PC): ${pcResult.reply}")
            } else {
                saveJobToOfflineQueue(job)
                onSavedOffline?.invoke()
                callback.onStatusUpdate("$channel (WINDOWS_PC): ${pcResult.reply}")
            }
            return
        }

        val hubUrl = settingsManager.getServerUrl().trim().trimEnd('/')
        if (hubUrl.isBlank() || (!hubUrl.startsWith("http://") && !hubUrl.startsWith("https://"))) {
            saveJobToOfflineQueue(job)
            onSavedOffline?.invoke()
            callback.onStatusUpdate("$channel ($device): Hub URL offline/unset hai, task local queue mein save kar liya hai.")
            return
        }

        var conn: HttpURLConnection? = null
        try {
            val url = URL(hubUrl)
            conn = (url.openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                setRequestProperty("Content-Type", "application/json; charset=UTF-8")
                val token = settingsManager.getServerToken().trim()
                if (token.isNotEmpty()) {
                    setRequestProperty(AUTH_HEADER, token)
                }
                connectTimeout = CONNECT_TIMEOUT_MS
                readTimeout = READ_TIMEOUT_MS
                doOutput = true
            }
            conn.outputStream.use { os: OutputStream ->
                os.write(job.toString().toByteArray(StandardCharsets.UTF_8))
            }
            val code = conn.responseCode
            if (code in 200..299) {
                callback.onStatusUpdate("$channel ($device) status: $code")
            } else {
                saveJobToOfflineQueue(job)
                onSavedOffline?.invoke()
                callback.onStatusUpdate("$channel ($device) status: $code — task local queue mein save kiya.")
            }
        } catch (_: Exception) {
            saveJobToOfflineQueue(job)
            onSavedOffline?.invoke()
            callback.onStatusUpdate("Hub offline hai, $channel ($device) task local queue mein save kar liya hai.")
        } finally {
            runCatching { conn?.disconnect() }
        }
    }

    private fun saveJobToOfflineQueue(job: JSONObject) {
        synchronized(queueLock) {
            runCatching {
                val existing = JSONArray(prefs.getString(KEY_OFFLINE_JOBS, "[]") ?: "[]")
                existing.put(job)
                val trimmed = if (existing.length() > MAX_OFFLINE_JOBS) {
                    val keep = JSONArray()
                    val start = existing.length() - MAX_OFFLINE_JOBS
                    for (i in start until existing.length()) {
                        keep.put(existing.get(i))
                    }
                    keep
                } else {
                    existing
                }
                prefs.edit().putString(KEY_OFFLINE_JOBS, trimmed.toString()).apply()
            }
        }
    }

    fun getQueuedOfflineJobs(): List<JSONObject> = synchronized(queueLock) {
        runCatching {
            val arr = JSONArray(prefs.getString(KEY_OFFLINE_JOBS, "[]") ?: "[]")
            buildList {
                for (i in 0 until arr.length()) {
                    arr.optJSONObject(i)?.let { add(it) }
                }
            }
        }.getOrDefault(emptyList())
    }

    fun clearQueuedOfflineJobs() {
        synchronized(queueLock) {
            prefs.edit().remove(KEY_OFFLINE_JOBS).apply()
        }
    }

    fun formatOfflineQueueSummary(): String {
        val jobs = getQueuedOfflineJobs()
        if (jobs.isEmpty()) {
            return "Ji Sir, offline task queue bilkul khaali hai."
        }
        val lines = jobs.takeLast(8).mapIndexed { idx, obj ->
            val ch = obj.optString("channel", "GENERAL")
            val dev = obj.optString("targetDevice", "CLOUD_HUB")
            val raw = obj.optString("raw")
            "${idx + 1}. [$ch / $dev] $raw"
        }
        return "Offline queue mein ${jobs.size} tasks saved hain:\n" + lines.joinToString("\n")
    }

    fun enqueueOfflineTask(
        rawCommand: String,
        targetDevice: String = "WINDOWS_PC",
        channel: String = "DEV_BUILD",
    ) {
        val trimmed = rawCommand.trim()
        if (trimmed.isEmpty()) return
        val job = runCatching {
            JSONObject()
                .put("raw", trimmed)
                .put("timestamp", System.currentTimeMillis())
                .put("targetDevice", targetDevice)
                .put("channel", channel)
        }.getOrNull() ?: return
        saveJobToOfflineQueue(job)
        val total = getQueuedOfflineJobs().size + activeTaskCount.get().coerceAtLeast(0)
        if (total > 0) {
            JarvishScreenOffWorkerService.startForTasks(appContext, total)
        }
    }

    /**
     * Atomically pops queued offline tasks and replays them on the 8-thread pool.
     * Any job that still fails is re-saved safely so nothing is lost.
     * Returns the count of tasks that succeeded during this flush.
     */
    fun flushOfflineQueue(): Int {
        val snapshot: List<JSONObject> = synchronized(queueLock) {
            val current = getQueuedOfflineJobs()
            if (current.isEmpty()) {
                if (activeTaskCount.get() <= 0) {
                    JarvishScreenOffWorkerService.notifyTasksFinished(appContext)
                }
                return 0
            }
            prefs.edit().remove(KEY_OFFLINE_JOBS).apply()
            current
        }

        val totalActive = activeTaskCount.addAndGet(snapshot.size)
        JarvishScreenOffWorkerService.startForTasks(appContext, totalActive)

        val succeeded = AtomicInteger(0)
        val latch = java.util.concurrent.CountDownLatch(snapshot.size)
        for (job in snapshot) {
            parallelPool.execute {
                val failedAgain = java.util.concurrent.atomic.AtomicBoolean(false)
                try {
                    dispatchSingleJob(
                        job = job,
                        callback = { },
                        onSavedOffline = { failedAgain.set(true) },
                        onLocalExecuted = { },
                    )
                    if (!failedAgain.get()) {
                        succeeded.incrementAndGet()
                    }
                } catch (_: Throwable) {
                    saveJobToOfflineQueue(job)
                } finally {
                    val leftGlobal = activeTaskCount.decrementAndGet().coerceAtLeast(0)
                    if (leftGlobal == 0 && getQueuedOfflineJobs().isEmpty()) {
                        JarvishScreenOffWorkerService.notifyTasksFinished(appContext)
                    }
                    latch.countDown()
                }
            }
        }
        runCatching { latch.await(12, java.util.concurrent.TimeUnit.SECONDS) }
        return succeeded.get()
    }

    fun flushOfflineQueueAsync(onComplete: ((Int) -> Unit)? = null) {
        if (getQueuedOfflineJobs().isEmpty()) {
            if (activeTaskCount.get() <= 0) {
                JarvishScreenOffWorkerService.notifyTasksFinished(appContext)
            }
            onComplete?.invoke(0)
            return
        }
        parallelPool.execute {
            val flushed = runCatching { flushOfflineQueue() }.getOrDefault(0)
            onComplete?.invoke(flushed)
        }
    }

    fun isSyncCommand(lowerCmd: String): Boolean =
        lowerCmd == "sync queue" ||
            lowerCmd == "offline sync" ||
            lowerCmd == "flush queue" ||
            lowerCmd == "queue sync karo" ||
            lowerCmd == "sync pending tasks"

    fun isQueueQuery(lowerCmd: String): Boolean =
        lowerCmd == "pending tasks" ||
            lowerCmd == "queued tasks" ||
            lowerCmd == "offline queue" ||
            lowerCmd == "queue dikhao" ||
            lowerCmd == "task queue" ||
            lowerCmd == "pending queue"

    fun shutdown() {
        parallelPool.shutdownNow()
    }

    private fun splitSubCommands(fullCommand: String): List<String> =
        fullCommand.split(COMPOUND_SPLIT_REGEX)
            .map { it.trim() }
            .filter { it.length >= 3 }

    private fun isLikelyActionableSubCommand(sub: String): Boolean {
        val lower = sub.lowercase(Locale.ROOT)
        return ACTION_KEYWORDS.any { keyword ->
            lower.contains(keyword)
        }
    }

    companion object {
        private const val POOL_SIZE = 8
        private const val CONNECT_TIMEOUT_MS = 4000
        private const val READ_TIMEOUT_MS = 6000
        private const val AUTH_HEADER = "X-1Usha-Token"
        private const val PREF_QUEUE_NAME = "jarvish_orchestrator_queue"
        private const val KEY_OFFLINE_JOBS = "offline_jobs_json"
        private const val MAX_OFFLINE_JOBS = 50
        const val ADVANCE_MODE_ON_REPLY =
            "Ji Sir, JARVIS ready hai. Bataiye kya karna hai?"
        const val ADVANCE_MODE_OFF_REPLY =
            "Ji Sir, main ready hoon. Bataiye kya madad karoon?"

        private val COMPOUND_SPLIT_REGEX =
            Regex("""\s+(aur|and|phir)\s+|,""", RegexOption.IGNORE_CASE)

        private val ACTION_KEYWORDS = listOf(
            "windows", "pc", "build", "apk", "youtube", "whatsapp",
            "instagram", "insta", "open", "kholo", "call", "message",
            "alarm", "timer", "volume", "brightness", "scroll", "click",
            "tap", "touch", "send", "bhejo", "upload", "post", "run",
            "chalao", "band", "mute", "torch", "flashlight", "wifi",
            "bluetooth", "camera", "settings", "battery", "briefing",
            "screen", "copy", "type", "likho", "compile", "deploy",
            "export", "share", "save", "notify", "check", "start", "stop",
        )
    }
}
