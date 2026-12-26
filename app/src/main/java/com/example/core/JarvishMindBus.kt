package com.example.core

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.Locale

/**
 * Single real reasoning/research step emitted by Jarvish while answering Boss's request.
 */
data class MindStep(
    val id: String,
    val label: String,
    val detail: String = "",
    val done: Boolean = false,
)

/**
 * Live autonomous mind snapshot consumed by the chat Thinking Card and the
 * collapsible Thought & Research trace beneath the latest assistant reply.
 */
data class LiveMindSnapshot(
    val isActive: Boolean = false,
    val currentPhase: String = "",
    val detectedMode: String = "",
    val steps: List<MindStep> = emptyList(),
    val searchQueries: List<String> = emptyList(),
    val sourceCount: Int = 0,
    val followUpSuggestions: List<String> = emptyList(),
    val startedAtMs: Long = 0L,
    val elapsedMs: Long = 0L,
    val queryKey: String = "",
)

/**
 * Real-time event bus publishing Jarvish's actual reasoning, memory checks,
 * Google Search grounding queries, and source counts (zero mock timers).
 */
object JarvishMindBus {

    private val lock = Any()
    private val _state = MutableStateFlow(LiveMindSnapshot())
    val state: StateFlow<LiveMindSnapshot> = _state.asStateFlow()

    fun begin(query: String, modeLabel: String) {
        val now = System.currentTimeMillis()
        val firstStep = MindStep(
            id = "understand",
            label = "Sawal samajh raha hoon",
            detail = modeLabel,
            done = true,
        )
        synchronized(lock) {
            _state.value = LiveMindSnapshot(
                isActive = true,
                currentPhase = "Soch raha hoon…",
                detectedMode = modeLabel,
                steps = listOf(firstStep),
                searchQueries = emptyList(),
                sourceCount = 0,
                followUpSuggestions = emptyList(),
                startedAtMs = now,
                elapsedMs = 0L,
                queryKey = query.trim().take(80),
            )
        }
    }

    fun recordStep(
        id: String,
        label: String,
        detail: String = "",
        done: Boolean = false,
        phase: String = label,
    ) {
        synchronized(lock) {
            val cur = _state.value
            if (!cur.isActive) return
            val updated = cur.steps.map { step ->
                if (step.id == id) step else step.copy(done = true)
            }.toMutableList()
            val existingIdx = updated.indexOfFirst { it.id == id }
            if (existingIdx >= 0) {
                updated[existingIdx] = MindStep(id = id, label = label, detail = detail, done = done)
            } else {
                updated.add(MindStep(id = id, label = label, detail = detail, done = done))
            }
            _state.value = cur.copy(
                currentPhase = phase,
                steps = updated.takeLast(6),
                elapsedMs = (System.currentTimeMillis() - cur.startedAtMs).coerceAtLeast(0L),
            )
        }
    }

    fun recordSearchActivity(
        queries: List<String>,
        sourceCount: Int,
    ) {
        synchronized(lock) {
            val cur = _state.value
            if (!cur.isActive) return
            val mergedQueries = (cur.searchQueries + queries.map { it.trim() }.filter { it.length >= 2 })
                .distinct()
                .take(4)
            val totalSources = maxOf(cur.sourceCount, sourceCount)
            val updated = cur.steps.map {
                if (it.id == "search") it else it.copy(done = true)
            }.toMutableList()
            val detail = when {
                totalSources > 0 -> "$totalSources sources mile"
                mergedQueries.isNotEmpty() -> "Web se verify ho raha hai"
                else -> "Google Search active"
            }
            val searchIdx = updated.indexOfFirst { it.id == "search" }
            val step = MindStep(
                id = "search",
                label = "Google Search se jankari le raha hoon",
                detail = detail,
                done = totalSources > 0,
            )
            if (searchIdx >= 0) updated[searchIdx] = step else updated.add(step)
            _state.value = cur.copy(
                currentPhase = if (totalSources > 0) "$totalSources sources verify kar raha hoon" else "Web par dhoondh raha hoon…",
                steps = updated.takeLast(6),
                searchQueries = mergedQueries,
                sourceCount = totalSources,
                elapsedMs = (System.currentTimeMillis() - cur.startedAtMs).coerceAtLeast(0L),
            )
        }
    }

    fun finish(
        userQuery: String,
        assistantReply: String,
        showFollowUps: Boolean = true,
    ) {
        synchronized(lock) {
            val cur = _state.value
            if (cur.startedAtMs == 0L) return
            val finalSteps = cur.steps.map { it.copy(done = true) }
            val suggestions = if (showFollowUps && assistantReply.length >= 24) {
                buildSmartFollowUps(userQuery, assistantReply, cur.detectedMode)
            } else {
                emptyList()
            }
            _state.value = cur.copy(
                isActive = false,
                currentPhase = "Tayyar hai",
                steps = finalSteps,
                followUpSuggestions = suggestions,
                elapsedMs = (System.currentTimeMillis() - cur.startedAtMs).coerceAtLeast(100L),
            )
        }
    }

    fun clear() {
        synchronized(lock) {
            _state.value = LiveMindSnapshot()
        }
    }

    private fun buildSmartFollowUps(
        userQuery: String,
        reply: String,
        modeLabel: String,
    ): List<String> {
        val lowQ = userQuery.lowercase(Locale.ROOT)
        val hasCode = reply.contains("```") || modeLabel.contains("Code", ignoreCase = true)
        val isStory = listOf("script", "story", "kahani", "कहानी", "dialogue", "scene").any { lowQ.contains(it) }
        val isNewsOrSearch = modeLabel.contains("Search", ignoreCase = true) ||
            listOf("news", "khabar", "latest", "aaj", "price", "weather", "app", "update").any { lowQ.contains(it) }
        val isHindi = userQuery.any { it in '\u0900'..'\u097F' }

        return when {
            hasCode -> if (isHindi) {
                listOf("इस कोड को लाइन-बाय-लाइन समझाओ", "इसमें error handling जोड़ो", "इसका छोटा उदाहरण दो")
            } else {
                listOf("Is code ko line-by-line samjhao", "Error handling add karo", "Isse aur fast banao")
            }
            isStory -> if (isHindi) {
                listOf("इसका अगला सीन लिखो", "Shorts के लिए 30s हुक बनाओ", "डायलॉग और असरदार करो")
            } else {
                listOf("Agla scene likho", "30 sec Reels/Shorts hook banao", "Dialogues aur crisp karo")
            }
            isNewsOrSearch -> if (isHindi) {
                listOf("इसका मुख्य सार बताओ", "ताज़ा अपडेट फिर से चेक करो", "आसान शब्दों में समझाओ")
            } else {
                listOf("Short summary do", "Aage kya hoga? Logic batao", "Iske pros aur cons batao")
            }
            else -> if (isHindi) {
                listOf("और विस्तार से समझाओ", "स्टेप-बाय-स्टेप प्लान दो", "एक असली उदाहरण दो")
            } else {
                listOf("Aur detail mein samjhao", "Step-by-step plan do", "Ek real example do")
            }
        }
    }
}
