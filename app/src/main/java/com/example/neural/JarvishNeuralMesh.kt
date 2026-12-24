package com.example.neural

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

enum class NeuronId(val displayName: String, val roleLabel: String) {
    VOICE("Voice", "Speech, TTS & Hindi Character"),
    VISION("Vision", "Screen Share & Coord Map"),
    GESTURE("Gesture", "Tap, Multi-Touch & Slide"),
    WORKFLOW("Workflow", "Multi-Step App Automation"),
    BACKGROUND_TAB2("Tab 2 BG", "Screen-Off Project Worker"),
    KNOWLEDGE("Knowledge", "Local, Web & Firebase AI"),
    MEMORY("Memory", "Learned Skills & Recall"),
    N8N_WEBHOOK("n8n Link", "External Webhook & PC"),
}

data class NeuronState(
    val id: NeuronId,
    val weight: Float,
    val successCount: Int,
    val failCount: Int,
    val avgLatencyMs: Long,
    val lastActivation: Float,
    val lastTriggeredAt: Long,
) {
    val reliabilityPercent: Int
        get() {
            val total = successCount + failCount
            return if (total == 0) (weight * 100f).toInt().coerceIn(0, 100)
            else ((successCount.toFloat() / total.toFloat()) * 100f).toInt().coerceIn(0, 100)
        }
}

data class NeuralRouteDecision(
    val primary: NeuronId,
    val secondary: NeuronId?,
    val scores: Map<NeuronId, Float>,
    val confidence: Float,
)

data class NeuralPulseEvent(
    val timestamp: Long,
    val neuron: NeuronId,
    val label: String,
    val success: Boolean,
    val latencyMs: Long,
)

/**
 * Adaptive Neural Decision Mesh for Jarvish.
 *
 * Tracks weighted synapses for every subsystem (Voice, Vision, Gesture, Workflow,
 * Tab 2 Background Worker, Knowledge, Memory, n8n Webhook). Reinforces weights on
 * success and gently dampens on failure so routing adapts dynamically on-device.
 */
class JarvishNeuralMesh(context: Context) {

    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
    private val lock = Any()

    private val _neurons = MutableStateFlow(loadNeurons())
    val neurons: StateFlow<List<NeuronState>> = _neurons.asStateFlow()

    private val _recentPulses = MutableStateFlow<List<NeuralPulseEvent>>(emptyList())
    val recentPulses: StateFlow<List<NeuralPulseEvent>> = _recentPulses.asStateFlow()

    /**
     * Computes live activation scores for every neuron based on input intent,
     * current device context (screen sharing / foreground external app), and learned weights.
     */
    fun route(
        rawInput: String,
        isScreenSharing: Boolean,
        isInsideExternalApp: Boolean,
        hasWebhookConfigured: Boolean,
    ): NeuralRouteDecision {
        val lower = rawInput.trim().lowercase(Locale.ROOT)
        val currentMap = _neurons.value.associateBy { it.id }

        fun baseWeight(id: NeuronId): Float = currentMap[id]?.weight ?: DEFAULT_WEIGHT

        val rawSignals = linkedMapOf<NeuronId, Float>()
        rawSignals[NeuronId.VOICE] = scoreVoice(lower)
        rawSignals[NeuronId.VISION] = scoreVision(lower, isScreenSharing)
        rawSignals[NeuronId.GESTURE] = scoreGesture(lower, isInsideExternalApp)
        rawSignals[NeuronId.WORKFLOW] = scoreWorkflow(lower)
        rawSignals[NeuronId.BACKGROUND_TAB2] = scoreTab2(lower)
        rawSignals[NeuronId.KNOWLEDGE] = scoreKnowledge(lower)
        rawSignals[NeuronId.MEMORY] = scoreMemory(lower)
        rawSignals[NeuronId.N8N_WEBHOOK] = scoreWebhook(lower, hasWebhookConfigured)

        val weighted = rawSignals.mapValues { (id, signal) ->
            (signal * (0.65f + baseWeight(id) * 0.55f)).coerceIn(0f, 1.5f)
        }

        val sorted = weighted.entries.sortedByDescending { it.value }
        val primary = sorted.firstOrNull()?.key ?: NeuronId.KNOWLEDGE
        val secondary = sorted.getOrNull(1)?.takeIf { it.value >= 0.35f }?.key
        val topScore = sorted.firstOrNull()?.value ?: 0.5f
        val confidence = (topScore / 1.2f).coerceIn(0.15f, 1.0f)

        // Update live activation visual snapshot (non-persistent until outcome fires)
        synchronized(lock) {
            _neurons.value = _neurons.value.map { n ->
                n.copy(lastActivation = ((weighted[n.id] ?: 0f) / 1.15f).coerceIn(0.05f, 1.0f))
            }
        }

        return NeuralRouteDecision(
            primary = primary,
            secondary = secondary,
            scores = weighted,
            confidence = confidence,
        )
    }

    /**
     * Hebbian-style weight reinforcement after a neuron completes an action.
     */
    fun recordOutcome(
        neuronId: NeuronId,
        label: String,
        success: Boolean,
        latencyMs: Long = 0L,
    ) {
        val now = System.currentTimeMillis()
        val safeLatency = latencyMs.coerceIn(0L, 60_000L)
        synchronized(lock) {
            val updated = _neurons.value.map { state ->
                if (state.id != neuronId) return@map state
                val delta = if (success) WEIGHT_REINFORCE else -WEIGHT_DAMPEN
                val newWeight = (state.weight + delta).coerceIn(MIN_WEIGHT, MAX_WEIGHT)
                val newSuccess = state.successCount + if (success) 1 else 0
                val newFail = state.failCount + if (success) 0 else 1
                val total = newSuccess + newFail
                val newLatency = if (safeLatency <= 0L) {
                    state.avgLatencyMs
                } else if (state.avgLatencyMs <= 0L) {
                    safeLatency
                } else {
                    ((state.avgLatencyMs * (total - 1).coerceAtMost(9)) + safeLatency) /
                        total.coerceIn(1, 10)
                }
                state.copy(
                    weight = newWeight,
                    successCount = newSuccess,
                    failCount = newFail,
                    avgLatencyMs = newLatency,
                    lastActivation = if (success) 0.92f else 0.35f,
                    lastTriggeredAt = now,
                )
            }
            _neurons.value = updated
            saveNeurons(updated)

            val pulse = NeuralPulseEvent(
                timestamp = now,
                neuron = neuronId,
                label = label.take(42),
                success = success,
                latencyMs = safeLatency,
            )
            _recentPulses.value = (listOf(pulse) + _recentPulses.value).take(MAX_PULSES)
        }
    }

    fun formatStatusSummary(preferHindi: Boolean = true): String {
        val top = _neurons.value.sortedByDescending { it.weight }
        val header = if (preferHindi) {
            "Sir, Jarvish Neural Mesh ke sabhi ${top.size} neurons active hain:"
        } else {
            "All ${top.size} Neural Mesh neurons are active, Sir:"
        }
        val lines = top.joinToString("\n") { n ->
            val pct = (n.weight * 100f).toInt().coerceIn(0, 100)
            "• ${n.id.displayName}: ${pct}% (${n.successCount} ok / ${n.failCount} err)"
        }
        return "$header\n$lines"
    }

    fun resetWeights() {
        synchronized(lock) {
            val fresh = NeuronId.entries.map { defaultNeuronState(it) }
            _neurons.value = fresh
            _recentPulses.value = emptyList()
            saveNeurons(fresh)
        }
    }

    private fun scoreVoice(lower: String): Float = when {
        listOf("hello", "hi", "hey", "namaste", "kaise ho", "good morning", "good night", "thanks", "shukriya", "bye").any {
            lower == it || lower.contains(it)
        } -> 0.92f
        else -> 0.25f
    }

    private fun scoreVision(lower: String, isScreenSharing: Boolean): Float {
        val visualCue = listOf("screen", "dekh", "dikha", "kya likha", "kya hai", "button", "icon", "photo", "स्क्रीन").any {
            lower.contains(it)
        }
        return when {
            isScreenSharing && visualCue -> 1.0f
            visualCue -> 0.72f
            isScreenSharing -> 0.45f
            else -> 0.12f
        }
    }

    private fun scoreGesture(lower: String, isInsideExternalApp: Boolean): Float {
        val gestureCue = listOf("tap", "click", "dabao", "slide", "slaid", "slatyed", "swipe", "multi", "touch", "scroll", "टैप", "क्लिक", "स्लाइड").any {
            lower.contains(it)
        }
        return when {
            gestureCue && isInsideExternalApp -> 1.0f
            gestureCue -> 0.85f
            else -> 0.10f
        }
    }

    private fun scoreWorkflow(lower: String): Float {
        val cue = listOf("folder", "foldar", "new project", "naya project", "workflow", "macro", "pipeline", "script type", "n8n", "auto").any {
            lower.contains(it)
        }
        return if (cue) 0.95f else 0.15f
    }

    private fun scoreTab2(lower: String): Float {
        val cue = listOf("background", "peeche", "tab 2", "cartoon", "animation", "build app", "app develop", "script", "project").any {
            lower.contains(it)
        }
        return if (cue) 0.96f else 0.15f
    }

    private fun scoreKnowledge(lower: String): Float {
        val cue = listOf("who", "what", "why", "how", "kya", "kaun", "kab", "kahan", "news", "weather", "mausam", "batao", "explain").any {
            lower.contains(it)
        }
        return if (cue) 0.82f else 0.48f
    }

    private fun scoreMemory(lower: String): Float {
        val cue = listOf("yaad", "remember", "skill", "learn", "seekh", "pehle", "pichhla", "last time", "mera naam").any {
            lower.contains(it)
        }
        return if (cue) 0.88f else 0.18f
    }

    private fun scoreWebhook(lower: String, configured: Boolean): Float {
        val cue = listOf("webhook", "n8n", "pc", "windows", "server", "sync", "cloud").any { lower.contains(it) }
        return when {
            cue && configured -> 0.98f
            cue -> 0.62f
            else -> 0.08f
        }
    }

    private fun defaultNeuronState(id: NeuronId): NeuronState = NeuronState(
        id = id,
        weight = DEFAULT_WEIGHT,
        successCount = 0,
        failCount = 0,
        avgLatencyMs = 0L,
        lastActivation = 0.25f,
        lastTriggeredAt = 0L,
    )

    private fun loadNeurons(): List<NeuronState> {
        val raw = prefs.getString(KEY_NEURONS, null)
        val parsed = if (!raw.isNullOrBlank()) {
            runCatching {
                val arr = JSONArray(raw)
                val map = mutableMapOf<NeuronId, NeuronState>()
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val id = runCatching { NeuronId.valueOf(o.optString("id")) }.getOrNull() ?: continue
                    map[id] = NeuronState(
                        id = id,
                        weight = o.optDouble("weight", DEFAULT_WEIGHT.toDouble()).toFloat().coerceIn(MIN_WEIGHT, MAX_WEIGHT),
                        successCount = o.optInt("success", 0).coerceAtLeast(0),
                        failCount = o.optInt("fail", 0).coerceAtLeast(0),
                        avgLatencyMs = o.optLong("latency", 0L).coerceAtLeast(0L),
                        lastActivation = 0.25f,
                        lastTriggeredAt = o.optLong("lastAt", 0L),
                    )
                }
                map
            }.getOrDefault(emptyMap())
        } else {
            emptyMap()
        }
        return NeuronId.entries.map { id -> parsed[id] ?: defaultNeuronState(id) }
    }

    private fun saveNeurons(items: List<NeuronState>) {
        runCatching {
            val arr = JSONArray()
            items.forEach { s ->
                arr.put(
                    JSONObject()
                        .put("id", s.id.name)
                        .put("weight", s.weight.toDouble())
                        .put("success", s.successCount)
                        .put("fail", s.failCount)
                        .put("latency", s.avgLatencyMs)
                        .put("lastAt", s.lastTriggeredAt),
                )
            }
            prefs.edit().putString(KEY_NEURONS, arr.toString()).apply()
        }
    }

    companion object {
        private const val PREF_NAME = "jarvish_neural_mesh"
        private const val KEY_NEURONS = "neurons_json"
        private const val DEFAULT_WEIGHT = 0.72f
        private const val MIN_WEIGHT = 0.20f
        private const val MAX_WEIGHT = 1.0f
        private const val WEIGHT_REINFORCE = 0.03f
        private const val WEIGHT_DAMPEN = 0.02f
        private const val MAX_PULSES = 24
    }
}
