package com.example.neural

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.SharedPreferences
import com.example.automation.JarvishAutonomousWorkflowRunner
import com.example.automation.JarvishBackgroundProjectWorker
import com.example.services.JarvishAccessibilityService
import com.example.services.JarvishMultiTouchMapper
import com.example.services.JarvishNotifier
import com.example.services.JarvishScreenCaptureService
import com.example.services.JarvishServiceBridge
import com.example.util.JarvishClipboardHelper
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale
import java.util.concurrent.TimeUnit

enum class N8nNodeType(val badge: String) {
    TRIGGER("Trigger"),
    NEURAL_ROUTER("Neuron"),
    TAB2_PROJECT("Tab 2"),
    SLIDE_EXIT("Slide"),
    AUTO_WORKFLOW("Auto App"),
    MULTI_TOUCH("Touch"),
    VISION_SCAN("Vision"),
    CLIPBOARD("Copy"),
    WEBHOOK("Webhook"),
    NOTIFY("Notify"),
}

enum class N8nNodeStatus { IDLE, RUNNING, DONE, FAILED }

data class N8nWorkflowNode(
    val id: String,
    val type: N8nNodeType,
    val label: String,
    val param: String = "",
    val status: N8nNodeStatus = N8nNodeStatus.IDLE,
)

data class N8nWorkflow(
    val id: String,
    val name: String,
    val description: String,
    val triggerKeyword: String,
    val nodes: List<N8nWorkflowNode>,
    val isRunning: Boolean = false,
    val lastRunSummary: String = "",
    val lastRunAt: Long = 0L,
)

data class WebhookResult(val success: Boolean, val statusCode: Int, val message: String)

/**
 * On-Device n8n-Style Node-Graph Automation Engine + Real External n8n Webhook Client.
 *
 * Chains Trigger -> Neural Router -> Action Nodes (Tab 2 Background Project, Slide/Exit,
 * Multi-Touch, Auto App Workflow, Vision Scan, Clipboard, External n8n Webhook, Notify)
 * with live per-node status tracking and Hebbian feedback into [JarvishNeuralMesh].
 */
class JarvishN8nWorkflowEngine(
    context: Context,
    private val neuralMesh: JarvishNeuralMesh,
    private val backgroundWorker: JarvishBackgroundProjectWorker,
    private val workflowRunner: JarvishAutonomousWorkflowRunner,
) {
    private val appContext: Context = context.applicationContext
    private val prefs: SharedPreferences = appContext.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
    private val engineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lock = Any()

    private val httpClient = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .writeTimeout(15, TimeUnit.SECONDS)
        .build()

    private val _workflows = MutableStateFlow(loadOrSeedWorkflows())
    val workflows: StateFlow<List<N8nWorkflow>> = _workflows.asStateFlow()

    private val _webhookUrl = MutableStateFlow(prefs.getString(KEY_WEBHOOK_URL, "").orEmpty())
    val webhookUrl: StateFlow<String> = _webhookUrl.asStateFlow()

    fun saveWebhookUrl(rawUrl: String): Boolean {
        val trimmed = rawUrl.trim().trimEnd('/')
        if (trimmed.isEmpty()) {
            prefs.edit().remove(KEY_WEBHOOK_URL).apply()
            _webhookUrl.value = ""
            return true
        }
        if (!trimmed.startsWith("http://", ignoreCase = true) &&
            !trimmed.startsWith("https://", ignoreCase = true)
        ) {
            return false
        }
        prefs.edit().putString(KEY_WEBHOOK_URL, trimmed).apply()
        _webhookUrl.value = trimmed
        return true
    }

    fun hasWebhookConfigured(): Boolean = _webhookUrl.value.isNotBlank()

    fun runWorkflowAsync(workflowId: String, userPrompt: String = ""): Boolean {
        val exists = _workflows.value.any { it.id == workflowId }
        if (!exists) return false
        engineScope.launch {
            runWorkflow(workflowId, userPrompt)
        }
        return true
    }

    suspend fun runWorkflow(workflowId: String, userPrompt: String = ""): String {
        val flow = _workflows.value.firstOrNull { it.id == workflowId }
            ?: return "Sir, ye n8n workflow nahi mila."

        val startAt = System.currentTimeMillis()
        updateWorkflow(workflowId) { wf ->
            wf.copy(
                isRunning = true,
                nodes = wf.nodes.map { it.copy(status = N8nNodeStatus.IDLE) },
            )
        }

        val effectiveInput = userPrompt.ifBlank { flow.name }
        var latestScript: String? = null
        var anyFailed = false
        val summaries = mutableListOf<String>()

        for (node in flow.nodes) {
            val nodeStart = System.currentTimeMillis()
            setNodeStatus(workflowId, node.id, N8nNodeStatus.RUNNING)
            JarvishServiceBridge.publishDeviceAction(
                id = "n8n_${flow.id}",
                title = "n8n: ${flow.name}",
                stage = node.label,
                progressPercent = computeProgress(flow.nodes, node.id),
            )

            val (ok, note, neuronId) = when (node.type) {
                N8nNodeType.TRIGGER -> Triple(true, "triggered", NeuronId.WORKFLOW)
                N8nNodeType.NEURAL_ROUTER -> {
                    val decision = neuralMesh.route(
                        rawInput = effectiveInput,
                        isScreenSharing = JarvishServiceBridge.isScreenSharing.value,
                        isInsideExternalApp = JarvishAccessibilityService.instance
                            ?.isInsideExternalApp(appContext.packageName) == true,
                        hasWebhookConfigured = hasWebhookConfigured(),
                    )
                    Triple(true, "routed→${decision.primary.displayName}", decision.primary)
                }
                N8nNodeType.TAB2_PROJECT -> {
                    val kind = node.param.ifBlank {
                        JarvishBackgroundProjectWorker.detectProjectKind(effectiveInput)
                    }
                    val rec = backgroundWorker.startBackgroundProject(effectiveInput, kind = kind)
                    latestScript = backgroundWorker.getLatestCompletedScript()?.second
                        ?: "Project '${rec.title}' Tab 2 background mein ban raha hai."
                    Triple(true, "Tab2:${rec.title}", NeuronId.BACKGROUND_TAB2)
                }
                N8nNodeType.SLIDE_EXIT -> {
                    val svc = JarvishAccessibilityService.instance
                    val ok = svc?.exitCurrentAppAndSlideDrawer(openDrawer = node.param != "home_only") ?: false
                    Triple(ok, if (ok) "slide done" else "need Accessibility", NeuronId.GESTURE)
                }
                N8nNodeType.AUTO_WORKFLOW -> {
                    val targetApp = node.param.ifBlank { "flipaclip" }
                    val report = workflowRunner.runAutoWorkflow(
                        targetAppName = targetApp,
                        folderOrProjectName = effectiveInput.take(24),
                        textToType = latestScript ?: backgroundWorker.getLatestCompletedScript()?.second,
                        useSlideExit = true,
                        preferHindi = true,
                    )
                    Triple(report.executed, targetApp, NeuronId.WORKFLOW)
                }
                N8nNodeType.MULTI_TOUCH -> {
                    val res = JarvishMultiTouchMapper.getInstance(appContext).executeSavedMultiTouch()
                    Triple(res.executed, "${res.pointCount}pt tap", NeuronId.GESTURE)
                }
                N8nNodeType.VISION_SCAN -> {
                    val frame = JarvishScreenCaptureService.captureFrameNow(waitMs = 350L)
                    Triple(frame != null, if (frame != null) "frame ok" else "no share", NeuronId.VISION)
                }
                N8nNodeType.CLIPBOARD -> {
                    val text = latestScript ?: backgroundWorker.getLatestCompletedScript()?.second ?: effectiveInput
                    val copied = runCatching {
                        val cm = appContext.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                        JarvishClipboardHelper.markInternalCopy(text)
                        cm?.setPrimaryClip(ClipData.newPlainText("Jarvish n8n", text))
                        true
                    }.getOrDefault(false)
                    Triple(copied, if (copied) "copied" else "copy failed", NeuronId.MEMORY)
                }
                N8nNodeType.WEBHOOK -> {
                    val res = triggerWebhook(
                        eventName = flow.id,
                        payload = JSONObject()
                            .put("workflow", flow.name)
                            .put("input", effectiveInput)
                            .put("timestamp", System.currentTimeMillis()),
                    )
                    Triple(res.success, res.message, NeuronId.N8N_WEBHOOK)
                }
                N8nNodeType.NOTIFY -> {
                    JarvishNotifier.notifyTaskComplete(
                        context = appContext,
                        title = "n8n • ${flow.name}",
                        body = "Sir, workflow ke ${flow.nodes.size} nodes execute ho gaye hain.",
                        playReadySound = false,
                    )
                    Triple(true, "notified", NeuronId.VOICE)
                }
            }

            setNodeStatus(workflowId, node.id, if (ok) N8nNodeStatus.DONE else N8nNodeStatus.FAILED)
            neuralMesh.recordOutcome(
                neuronId = neuronId,
                label = "${flow.name}:${node.label}",
                success = ok,
                latencyMs = System.currentTimeMillis() - nodeStart,
            )
            summaries.add(note)
            if (!ok) anyFailed = true
        }

        val totalMs = System.currentTimeMillis() - startAt
        val summaryLine = "${if (anyFailed) "Partial" else "Done"} in ${totalMs}ms (${summaries.joinToString(" → ")})"
        updateWorkflow(workflowId) { wf ->
            wf.copy(
                isRunning = false,
                lastRunSummary = summaryLine,
                lastRunAt = System.currentTimeMillis(),
            )
        }
        JarvishServiceBridge.publishDeviceAction(
            id = "n8n_${flow.id}",
            title = "n8n: ${flow.name}",
            stage = if (anyFailed) "Finished with warnings" else "All nodes done",
            progressPercent = 100,
            isCompleted = !anyFailed,
            isFailed = anyFailed,
        )
        return "Ji Sir, n8n workflow '${flow.name}' complete ho gaya: $summaryLine"
    }

    fun triggerWebhook(eventName: String, payload: JSONObject = JSONObject()): WebhookResult {
        val url = _webhookUrl.value.trim()
        if (url.isBlank()) {
            return WebhookResult(
                success = false,
                statusCode = 0,
                message = "Webhook URL unset (optional)",
            )
        }
        return runCatching {
            val bodyJson = JSONObject(payload.toString())
                .put("source", "jarvish_android")
                .put("event", eventName)
            val request = Request.Builder()
                .url(url)
                .post(bodyJson.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))
                .build()
            httpClient.newCall(request).execute().use { resp ->
                if (resp.isSuccessful) {
                    neuralMesh.recordOutcome(NeuronId.N8N_WEBHOOK, "webhook:$eventName", true)
                    WebhookResult(true, resp.code, "HTTP ${resp.code}")
                } else {
                    neuralMesh.recordOutcome(NeuronId.N8N_WEBHOOK, "webhook:$eventName", false)
                    WebhookResult(false, resp.code, "HTTP ${resp.code}")
                }
            }
        }.getOrElse { err ->
            neuralMesh.recordOutcome(NeuronId.N8N_WEBHOOK, "webhook:$eventName", false)
            WebhookResult(false, -1, err.message?.take(40) ?: "Network error")
        }
    }

    fun matchWorkflowByVoice(lower: String): N8nWorkflow? {
        return _workflows.value.firstOrNull { wf ->
            val key = wf.triggerKeyword.lowercase(Locale.ROOT)
            key.isNotBlank() && lower.contains(key)
        }
    }

    fun formatWorkflowsSummary(preferHindi: Boolean = true): String {
        val list = _workflows.value
        val header = if (preferHindi) {
            "Sir, Jarvish n8n Engine mein ${list.size} node-workflows ready hain:"
        } else {
            "Jarvish n8n Engine has ${list.size} ready node-workflows, Sir:"
        }
        val lines = list.joinToString("\n") { wf ->
            val chain = wf.nodes.joinToString(" → ") { it.type.badge }
            "• ${wf.name} [$chain]"
        }
        val hookNote = if (hasWebhookConfigured()) {
            "\nExternal n8n Webhook: Connected"
        } else {
            "\nExternal n8n Webhook: Local mode (optional URL in Mission Control)"
        }
        return "$header\n$lines$hookNote"
    }

    private fun computeProgress(nodes: List<N8nWorkflowNode>, currentId: String): Int {
        val idx = nodes.indexOfFirst { it.id == currentId }
        if (idx < 0 || nodes.isEmpty()) return 15
        return (15 + ((idx * 80) / nodes.size)).coerceIn(15, 95)
    }

    private fun setNodeStatus(workflowId: String, nodeId: String, status: N8nNodeStatus) {
        updateWorkflow(workflowId) { wf ->
            wf.copy(
                nodes = wf.nodes.map { n ->
                    if (n.id == nodeId) n.copy(status = status) else n
                },
            )
        }
    }

    private fun updateWorkflow(workflowId: String, transform: (N8nWorkflow) -> N8nWorkflow) {
        synchronized(lock) {
            val next = _workflows.value.map { wf ->
                if (wf.id == workflowId) transform(wf) else wf
            }
            _workflows.value = next
            saveWorkflows(next)
        }
    }

    private fun seedDefaultWorkflows(): List<N8nWorkflow> = listOf(
        N8nWorkflow(
            id = "cartoon_studio",
            name = "Cartoon Studio Pipeline",
            description = "Tab 2 script + storyboard → Clipboard → Auto-Open FlipaClip → Notify",
            triggerKeyword = "cartoon pipeline",
            nodes = listOf(
                N8nWorkflowNode("c1", N8nNodeType.TRIGGER, "Voice/Manual"),
                N8nWorkflowNode("c2", N8nNodeType.NEURAL_ROUTER, "Neural Route"),
                N8nWorkflowNode("c3", N8nNodeType.TAB2_PROJECT, "Tab 2 Script", JarvishBackgroundProjectWorker.KIND_CARTOON),
                N8nWorkflowNode("c4", N8nNodeType.CLIPBOARD, "Copy Script"),
                N8nWorkflowNode("c5", N8nNodeType.NOTIFY, "Notify Done"),
            ),
        ),
        N8nWorkflow(
            id = "app_builder",
            name = "App Builder Pipeline",
            description = "Tab 2 architecture + Kotlin/Compose code + checklist",
            triggerKeyword = "app builder workflow",
            nodes = listOf(
                N8nWorkflowNode("a1", N8nNodeType.TRIGGER, "Voice/Manual"),
                N8nWorkflowNode("a2", N8nNodeType.NEURAL_ROUTER, "Neural Route"),
                N8nWorkflowNode("a3", N8nNodeType.TAB2_PROJECT, "Tab 2 Code", JarvishBackgroundProjectWorker.KIND_APP_DEV),
                N8nWorkflowNode("a4", N8nNodeType.NOTIFY, "Notify Done"),
            ),
        ),
        N8nWorkflow(
            id = "screen_assistant",
            name = "Smart Screen Assistant",
            description = "Check live Screen Share frame → Neural Route → Notify",
            triggerKeyword = "screen workflow",
            nodes = listOf(
                N8nWorkflowNode("s1", N8nNodeType.TRIGGER, "Live Trigger"),
                N8nWorkflowNode("s2", N8nNodeType.VISION_SCAN, "Vision Scan"),
                N8nWorkflowNode("s3", N8nNodeType.NEURAL_ROUTER, "Neural Route"),
                N8nWorkflowNode("s4", N8nNodeType.NOTIFY, "Notify Ready"),
            ),
        ),
        N8nWorkflow(
            id = "multi_touch_combo",
            name = "Multi-Touch Combo Flow",
            description = "Slide/Exit → Run saved multi-touch combo → Notify",
            triggerKeyword = "touch workflow",
            nodes = listOf(
                N8nWorkflowNode("m1", N8nNodeType.TRIGGER, "Combo Start"),
                N8nWorkflowNode("m2", N8nNodeType.SLIDE_EXIT, "Slide/Exit", "home_only"),
                N8nWorkflowNode("m3", N8nNodeType.MULTI_TOUCH, "Multi-Touch"),
                N8nWorkflowNode("m4", N8nNodeType.NOTIFY, "Notify Done"),
            ),
        ),
        N8nWorkflow(
            id = "n8n_cloud_sync",
            name = "External n8n Webhook",
            description = "Route locally and POST event JSON to your n8n server URL",
            triggerKeyword = "n8n webhook",
            nodes = listOf(
                N8nWorkflowNode("w1", N8nNodeType.TRIGGER, "Event Trigger"),
                N8nWorkflowNode("w2", N8nNodeType.NEURAL_ROUTER, "Neural Route"),
                N8nWorkflowNode("w3", N8nNodeType.WEBHOOK, "POST to n8n"),
                N8nWorkflowNode("w4", N8nNodeType.NOTIFY, "Notify Status"),
            ),
        ),
    )

    private fun loadOrSeedWorkflows(): List<N8nWorkflow> {
        val raw = prefs.getString(KEY_WORKFLOWS, null)
        if (raw.isNullOrBlank()) return seedDefaultWorkflows()
        val parsed = runCatching {
            val arr = JSONArray(raw)
            buildList {
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val id = o.optString("id").takeIf { it.isNotBlank() } ?: continue
                    val nodesArr = o.optJSONArray("nodes") ?: continue
                    val nodes = buildList {
                        for (j in 0 until nodesArr.length()) {
                            val no = nodesArr.optJSONObject(j) ?: continue
                            val type = runCatching { N8nNodeType.valueOf(no.optString("type")) }.getOrNull() ?: continue
                            add(
                                N8nWorkflowNode(
                                    id = no.optString("id", "n$j"),
                                    type = type,
                                    label = no.optString("label", type.badge),
                                    param = no.optString("param", ""),
                                    status = N8nNodeStatus.IDLE,
                                ),
                            )
                        }
                    }
                    if (nodes.isNotEmpty()) {
                        add(
                            N8nWorkflow(
                                id = id,
                                name = o.optString("name", id),
                                description = o.optString("description", ""),
                                triggerKeyword = o.optString("triggerKeyword", ""),
                                nodes = nodes,
                                lastRunSummary = o.optString("lastRunSummary", ""),
                                lastRunAt = o.optLong("lastRunAt", 0L),
                            ),
                        )
                    }
                }
            }
        }.getOrDefault(emptyList())
        return if (parsed.isNotEmpty()) parsed else seedDefaultWorkflows()
    }

    private fun saveWorkflows(items: List<N8nWorkflow>) {
        runCatching {
            val arr = JSONArray()
            items.forEach { wf ->
                val nodesArr = JSONArray()
                wf.nodes.forEach { n ->
                    nodesArr.put(
                        JSONObject()
                            .put("id", n.id)
                            .put("type", n.type.name)
                            .put("label", n.label)
                            .put("param", n.param),
                    )
                }
                arr.put(
                    JSONObject()
                        .put("id", wf.id)
                        .put("name", wf.name)
                        .put("description", wf.description)
                        .put("triggerKeyword", wf.triggerKeyword)
                        .put("nodes", nodesArr)
                        .put("lastRunSummary", wf.lastRunSummary)
                        .put("lastRunAt", wf.lastRunAt),
                )
            }
            prefs.edit().putString(KEY_WORKFLOWS, arr.toString()).apply()
        }
    }

    companion object {
        private const val PREF_NAME = "jarvish_n8n_workflows"
        private const val KEY_WORKFLOWS = "workflows_json"
        private const val KEY_WEBHOOK_URL = "external_n8n_webhook_url"
    }
}
