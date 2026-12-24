package com.example.server

import com.example.ai.JarvishDataEngine
import com.example.ai.JarvishLocalBrain
import com.example.ai.LocalBrainResult
import com.example.brain.JarvishKnowledgeBase
import com.example.neural.JarvishNeuralMesh
import com.example.neural.NeuronId
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.selects.select
import java.util.Locale
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

enum class MicroClusterRole(val displayName: String) {
    CACHE("µCache"),
    LOGIC("Logic"),
    FETCHER("Fetcher"),
    ACTION("Action"),
}

data class MicroWorkerState(
    val id: String,
    val name: String,
    val role: MicroClusterRole,
    val isBusy: Boolean = false,
    val handledCount: Long = 0L,
    val avgLatencyUs: Long = 0L,
    val lastTask: String = "Standby",
)

data class MicroClusterSnapshot(
    val workers: List<MicroWorkerState>,
    val totalRequests: Long = 0L,
    val cacheHits: Long = 0L,
    val cacheMisses: Long = 0L,
    val cacheEntries: Int = 0,
    val avgLatencyUs: Long = 0L,
    val fastestLatencyUs: Long = 0L,
    val uptimeSec: Long = 0L,
    val recentCacheKeys: List<String> = emptyList(),
) {
    val cacheHitPercent: Int
        get() {
            val total = cacheHits + cacheMisses
            return if (total <= 0L) 0 else ((cacheHits * 100L) / total).toInt().coerceIn(0, 100)
        }
    val activeWorkers: Int
        get() = workers.size
}

data class SwarmAnswer(
    val text: String,
    val source: String,
    val servedBy: String,
    val emotion: String,
    val cacheHit: Boolean,
    val latencyUs: Long,
    val isOffline: Boolean = false,
)

/**
 * High-speed on-device logical micro-server cluster for Jarvish.
 *
 * Uses 16 lightweight coroutine worker lanes across 4 roles (µCache, Logic, Fetcher, Action)
 * backed by a microsecond-latency LRU RAM cache (measured via [System.nanoTime]) so repeated
 * queries resolve in tens of microseconds without overloading Android threads or RAM.
 */
class JarvishMicroCluster(
    private val localBrain: JarvishLocalBrain,
    private val dataEngine: JarvishDataEngine,
    private val knowledgeBase: JarvishKnowledgeBase,
    private val neuralMesh: JarvishNeuralMesh,
) {
    private val clusterScope = CoroutineScope(SupervisorJob() + Dispatchers.Default.limitedParallelism(8))
    private val startedAtMs = System.currentTimeMillis()
    private val cacheLock = Any()
    private val workersLock = Any()

    private val roundRobin = Array(MicroClusterRole.entries.size) { AtomicInteger(0) }
    private val totalRequests = AtomicLong(0L)
    private val cacheHits = AtomicLong(0L)
    private val cacheMisses = AtomicLong(0L)
    private val totalLatencyUs = AtomicLong(0L)
    private val fastestLatencyUs = AtomicLong(0L)

    private data class CacheEntry(
        val text: String,
        val source: String,
        val emotion: String,
        val storedAtMs: Long,
    )

    // Access-ordered LRU cache in RAM (max 512 entries, 30 min TTL)
    private val ramCache = object : LinkedHashMap<String, CacheEntry>(128, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, CacheEntry>?): Boolean =
            size > MAX_CACHE_ENTRIES
    }

    private val workerStates: MutableList<MicroWorkerState> = buildInitialWorkers()

    private val _snapshot = MutableStateFlow(buildSnapshot())
    val snapshot: StateFlow<MicroClusterSnapshot> = _snapshot.asStateFlow()

    /**
     * Sub-millisecond exact RAM cache lookup measured in microseconds (µs).
     */
    fun tryCacheLookup(rawQuery: String): SwarmAnswer? {
        val key = normalizeKey(rawQuery)
        if (key.isEmpty() || isVolatileQuery(key)) return null
        val startNs = System.nanoTime()
        val entry = synchronized(cacheLock) {
            val found = ramCache[key] ?: return@synchronized null
            if (System.currentTimeMillis() - found.storedAtMs > CACHE_TTL_MS) {
                ramCache.remove(key)
                null
            } else {
                found
            }
        }
        val elapsedUs = ((System.nanoTime() - startNs) / 1_000L).coerceAtLeast(1L)
        if (entry == null) {
            cacheMisses.incrementAndGet()
            return null
        }
        val worker = pickWorker(MicroClusterRole.CACHE)
        cacheHits.incrementAndGet()
        totalRequests.incrementAndGet()
        recordLatency(elapsedUs)
        updateWorkerMetric(worker.id, elapsedUs, "HIT: ${key.take(22)}")
        publishSnapshot()
        return SwarmAnswer(
            text = entry.text,
            source = "ram_cache:${entry.source}",
            servedBy = worker.name,
            emotion = entry.emotion,
            cacheHit = true,
            latencyUs = elapsedUs,
        )
    }

    /**
     * Stores a factual, non-volatile answer in the microsecond RAM cache.
     */
    fun putCache(rawQuery: String, text: String, source: String, emotion: String = "NEUTRAL") {
        val key = normalizeKey(rawQuery)
        val cleanText = text.trim()
        if (key.length < 2 || cleanText.isEmpty() || cleanText.length > MAX_ENTRY_CHARS) return
        if (isVolatileQuery(key)) return
        synchronized(cacheLock) {
            ramCache[key] = CacheEntry(
                text = cleanText,
                source = source,
                emotion = emotion,
                storedAtMs = System.currentTimeMillis(),
            )
        }
        publishSnapshot()
    }

    /**
     * Records a completed external action/workflow request inside the ACTION worker lane.
     */
    fun recordActionJob(label: String, latencyUs: Long, success: Boolean) {
        val worker = pickWorker(MicroClusterRole.ACTION)
        val safeUs = latencyUs.coerceAtLeast(1L)
        totalRequests.incrementAndGet()
        recordLatency(safeUs)
        updateWorkerMetric(worker.id, safeUs, if (success) "OK: ${label.take(20)}" else "ERR: ${label.take(19)}")
        publishSnapshot()
    }

    /**
     * Logical parallel answer resolution:
     *  1. µCache Finder (tens of microseconds)
     *  2. Local Logic & Math Worker (sub-millisecond)
     *  3. Parallel Fan-Out across Local Vector Memory + Live Web Fetcher (returns first valid answer)
     */
    suspend fun resolveFast(
        rawQuery: String,
        preferHindi: Boolean = true,
        isVoiceMode: Boolean = false,
    ): SwarmAnswer {
        val trimmed = rawQuery.trim()
        if (trimmed.isEmpty()) {
            return SwarmAnswer(
                text = "Ji Sir, JARVIS cluster ready hai. Bataiye kya search ya task karna hai?",
                source = "local",
                servedBy = "Logic-1",
                emotion = "HAPPY",
                cacheHit = false,
                latencyUs = 1L,
            )
        }

        // Lane 1: µCache Hit (microseconds)
        tryCacheLookup(trimmed)?.let { return it }

        // Lane 2: Local Logic / Greetings / Math / Time-Date
        val logicStartNs = System.nanoTime()
        val logicWorker = pickWorker(MicroClusterRole.LOGIC)
        val localRes = localBrain.handle(trimmed, preferHindi)
        if (localRes is LocalBrainResult.Handled) {
            val elapsedUs = ((System.nanoTime() - logicStartNs) / 1_000L).coerceAtLeast(1L)
            totalRequests.incrementAndGet()
            recordLatency(elapsedUs)
            updateWorkerMetric(logicWorker.id, elapsedUs, "LOGIC: ${trimmed.take(20)}")
            if (!isVolatileQuery(normalizeKey(trimmed))) {
                putCache(trimmed, localRes.reply, "local_logic", localRes.emotion)
            }
            neuralMesh.recordOutcome(NeuronId.VOICE, "swarm:logic", true, elapsedUs / 1_000L)
            publishSnapshot()
            return SwarmAnswer(
                text = localRes.reply,
                source = "local_logic",
                servedBy = logicWorker.name,
                emotion = localRes.emotion,
                cacheHit = false,
                latencyUs = elapsedUs,
            )
        }

        // Lane 3: Parallel Fan-Out (Memory Vector Recall + Live Web Fetcher)
        val fetchStartNs = System.nanoTime()
        val memoryWorker = pickWorker(MicroClusterRole.LOGIC)
        val fetchWorker = pickWorker(MicroClusterRole.FETCHER)

        val winner = coroutineScope {
            val memJob = async(clusterScope.coroutineContext) {
                val hits = runCatching { knowledgeBase.recall(trimmed, topK = 2) }.getOrDefault(emptyList())
                val best = hits.firstOrNull()?.trim().orEmpty()
                if (best.isNotEmpty()) {
                    SwarmCandidate(
                        text = if (preferHindi) "Sir, meri local memory ke mutabik: $best" else best,
                        source = "memory_kb",
                        workerId = memoryWorker.id,
                        workerName = memoryWorker.name,
                        neuron = NeuronId.MEMORY,
                        emotion = "NEUTRAL",
                        cacheable = true,
                    )
                } else {
                    null
                }
            }

            val webJob = async(Dispatchers.IO) {
                val res = runCatching {
                    dataEngine.query(trimmed, preferHindi = preferHindi, isVoiceMode = isVoiceMode)
                }.getOrNull() ?: return@async null
                if (res.text.isBlank()) return@async null
                SwarmCandidate(
                    text = res.text,
                    source = res.source,
                    workerId = fetchWorker.id,
                    workerName = fetchWorker.name,
                    neuron = NeuronId.KNOWLEDGE,
                    emotion = res.emotion,
                    isOffline = res.isOffline,
                    cacheable = !res.isOffline,
                )
            }

            // Pick fastest valid answer; if the first completes null, await the second.
            val first = select<SwarmCandidate?> {
                memJob.onAwait { it }
                webJob.onAwait { it }
            }
            val chosen = if (first != null) {
                if (memJob.isActive) memJob.cancel()
                if (webJob.isActive) webJob.cancel()
                first
            } else {
                val memFallback = runCatching { if (memJob.isActive) memJob.await() else null }.getOrNull()
                val webFallback = runCatching { if (webJob.isActive) webJob.await() else null }.getOrNull()
                memFallback ?: webFallback
            }
            chosen
        }

        val elapsedUs = ((System.nanoTime() - fetchStartNs) / 1_000L).coerceAtLeast(1L)
        totalRequests.incrementAndGet()
        recordLatency(elapsedUs)

        if (winner == null) {
            updateWorkerMetric(fetchWorker.id, elapsedUs, "MISS: ${trimmed.take(20)}")
            neuralMesh.recordOutcome(NeuronId.KNOWLEDGE, "swarm:miss", false, elapsedUs / 1_000L)
            publishSnapshot()
            return SwarmAnswer(
                text = if (preferHindi) {
                    "Sir, abhi is sawal ka instant data nahi mila. Ek second baad dubara puchiye."
                } else {
                    "Couldn't retrieve an instant answer for that right now, Sir."
                },
                source = "none",
                servedBy = fetchWorker.name,
                emotion = "CARING",
                cacheHit = false,
                latencyUs = elapsedUs,
            )
        }

        updateWorkerMetric(winner.workerId, elapsedUs, "${winner.source}: ${trimmed.take(16)}")
        neuralMesh.recordOutcome(winner.neuron, "swarm:${winner.source}", !winner.isOffline, elapsedUs / 1_000L)
        if (winner.cacheable) {
            putCache(trimmed, winner.text, winner.source, winner.emotion)
        } else {
            publishSnapshot()
        }
        return SwarmAnswer(
            text = winner.text,
            source = winner.source,
            servedBy = winner.workerName,
            emotion = winner.emotion,
            cacheHit = false,
            latencyUs = elapsedUs,
            isOffline = winner.isOffline,
        )
    }

    fun clearCache() {
        synchronized(cacheLock) {
            ramCache.clear()
        }
        publishSnapshot()
    }

    fun formatStatusSummary(preferHindi: Boolean = true): String {
        val snap = buildSnapshot()
        return if (preferHindi) {
            "Sir, Jarvish Micro-Server Cluster online hai: ${snap.activeWorkers} logical workers active, ${snap.totalRequests} requests served, avg latency ${snap.avgLatencyUs} µs, cache hit ${snap.cacheHitPercent}% (${snap.cacheEntries} cached answers)."
        } else {
            "Jarvish Micro-Server Cluster is online: ${snap.activeWorkers} logical workers, ${snap.totalRequests} requests, avg ${snap.avgLatencyUs} µs, cache hit ${snap.cacheHitPercent}% (${snap.cacheEntries} cached)."
        }
    }

    private data class SwarmCandidate(
        val text: String,
        val source: String,
        val workerId: String,
        val workerName: String,
        val neuron: NeuronId,
        val emotion: String,
        val isOffline: Boolean = false,
        val cacheable: Boolean = true,
    )

    private fun buildInitialWorkers(): MutableList<MicroWorkerState> = buildList {
        MicroClusterRole.entries.forEach { role ->
            repeat(WORKERS_PER_ROLE) { idx ->
                val num = idx + 1
                add(
                    MicroWorkerState(
                        id = "${role.name.lowercase(Locale.ROOT)}_$num",
                        name = "${role.displayName}-$num",
                        role = role,
                    ),
                )
            }
        }
    }.toMutableList()

    private fun pickWorker(role: MicroClusterRole): MicroWorkerState {
        val idx = roundRobin[role.ordinal].getAndIncrement().let { kotlin.math.abs(it) % WORKERS_PER_ROLE }
        val targetId = "${role.name.lowercase(Locale.ROOT)}_${idx + 1}"
        return synchronized(workersLock) {
            workerStates.firstOrNull { it.id == targetId } ?: workerStates.first()
        }
    }

    private fun updateWorkerMetric(workerId: String, latencyUs: Long, lastTask: String) {
        synchronized(workersLock) {
            val idx = workerStates.indexOfFirst { it.id == workerId }
            if (idx < 0) return
            val cur = workerStates[idx]
            val newCount = cur.handledCount + 1L
            val newAvg = if (cur.avgLatencyUs <= 0L) {
                latencyUs
            } else {
                ((cur.avgLatencyUs * 7L) + latencyUs) / 8L
            }
            workerStates[idx] = cur.copy(
                handledCount = newCount,
                avgLatencyUs = newAvg.coerceAtLeast(1L),
                lastTask = lastTask,
            )
        }
    }

    private fun recordLatency(latencyUs: Long) {
        totalLatencyUs.addAndGet(latencyUs)
        while (true) {
            val cur = fastestLatencyUs.get()
            if (cur != 0L && cur <= latencyUs) break
            if (fastestLatencyUs.compareAndSet(cur, latencyUs)) break
        }
    }

    private fun buildSnapshot(): MicroClusterSnapshot {
        val workersCopy = synchronized(workersLock) { workerStates.toList() }
        val (size, recent) = synchronized(cacheLock) {
            ramCache.size to ramCache.keys.toList().takeLast(6).reversed()
        }
        val reqs = totalRequests.get()
        val avg = if (reqs <= 0L) 0L else (totalLatencyUs.get() / reqs).coerceAtLeast(1L)
        return MicroClusterSnapshot(
            workers = workersCopy,
            totalRequests = reqs,
            cacheHits = cacheHits.get(),
            cacheMisses = cacheMisses.get(),
            cacheEntries = size,
            avgLatencyUs = avg,
            fastestLatencyUs = fastestLatencyUs.get(),
            uptimeSec = ((System.currentTimeMillis() - startedAtMs) / 1_000L).coerceAtLeast(0L),
            recentCacheKeys = recent,
        )
    }

    private fun publishSnapshot() {
        _snapshot.value = buildSnapshot()
    }

    private fun normalizeKey(raw: String): String =
        raw.trim().lowercase(Locale.ROOT).replace(SPACE_REGEX, " ").take(120)

    private fun isVolatileQuery(key: String): Boolean =
        VOLATILE_KEYWORDS.any { key.contains(it) }

    companion object {
        private const val WORKERS_PER_ROLE = 4 // 4 roles x 4 workers = 16 logical micro-servers
        private const val MAX_CACHE_ENTRIES = 512
        private const val MAX_ENTRY_CHARS = 4_000
        private const val CACHE_TTL_MS = 30L * 60L * 1_000L
        private val SPACE_REGEX = Regex("\\s+")
        private val VOLATILE_KEYWORDS = listOf(
            "time", "samay", "kitne baje", "baje hai", "date", "tarikh", "aaj kya din",
            "weather", "mausam", "news", "khabar", "score", "price", "stock",
            "समय", "बजे", "तारीख", "मौसम", "खबर",
        )
    }
}
