package com.example.brain

import android.content.Context
import android.util.Log
import com.example.training.JarvishAppAtlasStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.min

/**
 * A single node in Jarvish's unified movie-style core memory graph.
 * Bridges every silo — Boss facts, RAG knowledge, Books, Code, Games,
 * 2D/3D/4K Animation, YouTube Upload, Settings, and Per-App UI Atlas —
 * into ONE interconnected mind.
 */
data class CoreConceptNode(
    val id: String,
    val label: String,
    val domain: String,
    val strength: Int = 1,
    val hitCount: Int = 0,
    val lastActiveMs: Long = System.currentTimeMillis(),
)

data class CoreMemoryEdge(
    val fromId: String,
    val toId: String,
    val relation: String,
    val weight: Float = 1.0f,
    val lastReinforcedMs: Long = System.currentTimeMillis(),
)

data class SkillEpisode(
    val id: Long,
    val domain: String,
    val intent: String,
    val targetAppOrSource: String,
    val stepsSummary: String,
    val succeeded: Boolean,
    val timestampMs: Long,
)

data class CoreConsolidationReport(
    val nodeCount: Int,
    val edgeCount: Int,
    val episodeCount: Int,
    val newBridgesBuilt: Int,
    val totalRagChunks: Int,
    val totalBossMemories: Int,
    val totalAtlasApps: Int,
    val totalAtlasHits: Int,
    val cohesionScore: Int,
    val formattedSummary: String,
)

/**
 * Jarvish Unified Core Memory ("One Single Mind").
 *
 * Instead of leaving chat memories, Room RAG knowledge, App UI Atlas, and
 * Auto-Pilot skills inside disconnected silos, this engine merges them into a
 * single persistent neural concept graph + episodic skill log with automatic
 * cross-domain analogy bridges and "Dream Mode" consolidation.
 *
 * Storage: Atomic internal JSON snapshot (`jarvish_unified_core.json`) so it
 * requires zero destructive Room migrations, zero logins, and zero API keys.
 */
class JarvishUnifiedCore private constructor(context: Context) {

    private val appContext = context.applicationContext
    private val storeFile = File(appContext.filesDir, CORE_FILE_NAME)
    private val mutex = Mutex()
    private val bgScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val nodes = LinkedHashMap<String, CoreConceptNode>()
    private val edges = LinkedHashMap<String, CoreMemoryEdge>()
    private val episodes = ArrayDeque<SkillEpisode>()
    private var loaded = false
    private var lastConsolidatedMs = 0L
    private var nextEpisodeId = 1L

    /**
     * Records a completed or attempted skill episode (Auto-Pilot run, internet sync,
     * topic training, coding/story solution) and immediately strengthens concept bridges.
     */
    fun recordEpisodeAsync(
        domain: String,
        intent: String,
        targetAppOrSource: String,
        stepsSummary: String,
        succeeded: Boolean,
    ) {
        bgScope.launch {
            runCatching {
                mutex.withLock {
                    ensureLoadedLocked()
                    val cleanDomain = normalizeId(domain).ifBlank { "general" }
                    val cleanIntent = intent.trim().take(180)
                    val cleanTarget = targetAppOrSource.trim().take(80)
                    if (cleanIntent.isBlank()) return@withLock

                    val episode = SkillEpisode(
                        id = nextEpisodeId++,
                        domain = cleanDomain,
                        intent = cleanIntent,
                        targetAppOrSource = cleanTarget,
                        stepsSummary = stepsSummary.trim().take(260),
                        succeeded = succeeded,
                        timestampMs = System.currentTimeMillis(),
                    )
                    episodes.addLast(episode)
                    while (episodes.size > MAX_EPISODES) episodes.removeFirst()

                    val domainNodeId = upsertNodeLocked(cleanDomain, prettyLabel(cleanDomain), "domain", 2)
                    val extractedConcepts = extractConcepts("$cleanIntent $cleanTarget $stepsSummary")
                    val touched = mutableListOf(domainNodeId)
                    for (c in extractedConcepts.take(6)) {
                        touched.add(upsertNodeLocked(c, prettyLabel(c), cleanDomain, if (succeeded) 2 else 1))
                    }
                    // Link every co-occurring concept in this episode inside one unified web
                    for (i in touched.indices) {
                        for (j in i + 1 until touched.size) {
                            reinforceEdgeLocked(
                                touched[i],
                                touched[j],
                                if (succeeded) "solved_with" else "linked_to",
                                if (succeeded) 1.2f else 0.4f,
                            )
                        }
                    }
                    saveLocked()
                }
            }.onFailure { Log.w(TAG, "Episode record skipped safely", it) }
        }
    }

    /**
     * Traverses Jarvish's single unified memory graph for any query and returns:
     * - Connected cross-domain concepts (1-hop & 2-hop neighbors)
     * - Past similar skill episodes ("Maine pehle kaise kiya tha")
     * Returns null if nothing meaningful matches.
     */
    suspend fun buildUnifiedRecallPacket(rawQuery: String): String? = withContext(Dispatchers.IO) {
        val concepts = extractConcepts(rawQuery)
        if (concepts.isEmpty()) return@withContext null

        mutex.withLock {
            ensureLoadedLocked()
            val directMatches = concepts.filter { nodes.containsKey(it) }
            if (directMatches.isEmpty() && episodes.isEmpty()) return@withContext null

            val neighborScores = LinkedHashMap<String, Float>()
            val matchedDomains = linkedSetOf<String>()
            for (cid in directMatches) {
                nodes[cid]?.let { matchedDomains.add(it.domain) }
                for (edge in edges.values) {
                    val other = when (edge.fromId) {
                        cid -> edge.toId
                        else -> if (edge.toId == cid) edge.fromId else null
                    } ?: continue
                    if (other in directMatches) continue
                    neighborScores[other] = (neighborScores[other] ?: 0f) + edge.weight
                }
            }

            val topBridges = neighborScores.entries
                .sortedByDescending { it.value }
                .take(6)
                .mapNotNull { (id, w) -> nodes[id]?.let { "${it.label} (${formatWeight(w)})" } }

            val qTokens = concepts.toSet()
            val matchedEpisodes = episodes.asReversed()
                .map { ep ->
                    val epTokens = extractConcepts("${ep.domain} ${ep.intent} ${ep.targetAppOrSource}").toSet()
                    val overlap = epTokens.count { it in qTokens } + (if (ep.domain in matchedDomains) 1 else 0)
                    ep to overlap
                }
                .filter { it.second >= 1 }
                .sortedByDescending { it.second * 10 + (if (it.first.succeeded) 3 else 0) }
                .take(3)
                .map { it.first }

            if (topBridges.isEmpty() && matchedEpisodes.isEmpty()) return@withContext null

            buildString {
                if (topBridges.isNotEmpty()) {
                    append("Connected Mind Nodes: ").append(topBridges.joinToString(" · "))
                }
                if (matchedEpisodes.isNotEmpty()) {
                    if (isNotEmpty()) append('\n')
                    append("Past Experience:\n")
                    matchedEpisodes.forEach { ep ->
                        val icon = if (ep.succeeded) "✓" else "•"
                        append("$icon [${ep.domain}] ${ep.intent.take(90)} -> ${ep.stepsSummary.take(110)}\n")
                    }
                }
            }.trim()
        }
    }

    /**
     * "Dream Mode" consolidation: connects EVERY memory silo inside Jarvish into one
     * coherent graph (Boss Memories + Room RAG Knowledge + App UI Atlas + Skill Episodes),
     * strengthens cross-domain analogy bridges, prunes weak stale edges, and saves atomically.
     */
    suspend fun consolidateAllMemories(): CoreConsolidationReport = withContext(Dispatchers.IO) {
        val memoryDao = runCatching { JarvishDb.getInstance(appContext).dao() }.getOrNull()
        val knowledgeBase = runCatching { JarvishKnowledgeBase(appContext) }.getOrNull()
        val atlasSummary = runCatching { JarvishAppAtlasStore.getInstance(appContext).getAppSummary() }.getOrNull()

        val bossMemories = runCatching { memoryDao?.candidateMemories().orEmpty() }.getOrDefault(emptyList())
        val bossMemCount = runCatching { memoryDao?.memoryCount() ?: 0 }.getOrDefault(0)
        val ragTopics = runCatching { knowledgeBase?.topicsFlow?.first().orEmpty() }.getOrDefault(emptyList())
        val ragChunkCount = runCatching { knowledgeBase?.countFlow?.first() ?: 0 }.getOrDefault(0)

        mutex.withLock {
            ensureLoadedLocked()
            val edgeBefore = edges.size

            // 1. Seed canonical cross-domain analogy bridges (movie-style unified intelligence)
            seedCrossDomainBridgesLocked()

            // 2. Absorb all Room RAG knowledge topics as live hubs
            for (topic in ragTopics) {
                val tid = normalizeId(topic)
                if (tid.isBlank()) continue
                upsertNodeLocked(tid, prettyLabel(tid), "knowledge", 2)
                reinforceEdgeLocked("core_mind", tid, "knows", 1.0f)
            }

            // 3. Absorb Boss personal facts & preferences into the same graph
            for (mem in bossMemories.take(60)) {
                val catId = upsertNodeLocked("boss_${normalizeId(mem.category)}", "Boss ${prettyLabel(mem.category)}", "boss", mem.importance.coerceIn(1, 5))
                reinforceEdgeLocked("core_mind", catId, "remembers", 1.2f)
                for (c in extractConcepts(mem.text).take(4)) {
                    val cid = upsertNodeLocked(c, prettyLabel(c), "boss", 1)
                    reinforceEdgeLocked(catId, cid, "preference", 0.8f)
                }
            }

            // 4. Absorb Per-App "Chappa-Chappa" UI Atlas apps into the action branch
            val atlasApps = atlasSummary?.mappedApps ?: 0
            val atlasHits = atlasSummary?.totalSuccessfulActions ?: 0
            val atlasSamples = atlasSummary?.sampleApps.orEmpty()
            if (atlasApps > 0) {
                val atlasHub = upsertNodeLocked("app_atlas", "App UI Atlas", "action", 3)
                reinforceEdgeLocked("core_mind", atlasHub, "controls", 1.5f)
                for (appName in atlasSamples) {
                    val clean = normalizeId(appName.substringBefore('(').trim())
                    if (clean.isBlank()) continue
                    val aid = upsertNodeLocked(clean, appName.trim(), "action", 2)
                    reinforceEdgeLocked(atlasHub, aid, "mapped_app", 1.0f)
                    // Connect known app types directly to their skill domain
                    when {
                        listOf("free", "pubg", "bgmi", "gta", "rockstar", "cod", "minecraft", "roblox").any { clean.contains(it) } ->
                            reinforceEdgeLocked(aid, "games", "playable_via", 1.5f)
                        listOf("youtube", "studio", "instagram").any { clean.contains(it) } ->
                            reinforceEdgeLocked(aid, "upload", "publishes_to", 1.5f)
                        listOf("capcut", "vn", "kinemaster", "alight", "blender", "flipaclip").any { clean.contains(it) } ->
                            reinforceEdgeLocked(aid, "animation", "edits_with", 1.5f)
                        listOf("acode", "termux", "vscode", "github", "replit").any { clean.contains(it) } ->
                            reinforceEdgeLocked(aid, "project_logic", "builds_in", 1.5f)
                        clean.contains("setting") ->
                            reinforceEdgeLocked(aid, "settings", "configures", 1.5f)
                    }
                }
            }

            // 5. Prune stale ultra-weak edges if graph grows large (keep memory crisp & fast)
            if (edges.size > MAX_EDGES) {
                val staleKeys = edges.entries
                    .sortedWith(compareBy<Map.Entry<String, CoreMemoryEdge>> { it.value.weight }.thenBy { it.value.lastReinforcedMs })
                    .take(edges.size - MAX_EDGES)
                    .map { it.key }
                staleKeys.forEach { edges.remove(it) }
            }
            if (nodes.size > MAX_NODES) {
                val keepCore = setOf("core_mind", "app_atlas", "games", "upload", "settings", "animation", "project_logic", "stories", "world")
                val dropKeys = nodes.entries
                    .filter { it.key !in keepCore }
                    .sortedWith(compareBy<Map.Entry<String, CoreConceptNode>> { it.value.strength }.thenBy { it.value.lastActiveMs })
                    .take(nodes.size - MAX_NODES)
                    .map { it.key }
                dropKeys.forEach { nodes.remove(it) }
            }

            lastConsolidatedMs = System.currentTimeMillis()
            saveLocked()

            val newBridges = (edges.size - edgeBefore).coerceAtLeast(0)
            val cohesion = computeCohesionScore(
                nodeCount = nodes.size,
                edgeCount = edges.size,
                ragChunks = ragChunkCount,
                bossMems = bossMemCount,
                atlasApps = atlasApps,
                episodeCount = episodes.size,
            )

            val summary = buildString {
                append("Jarvish Unified Core Mind Consolidated!\n\n")
                append("• Brain Cohesion Score: $cohesion/100\n")
                append("• Single Graph: ${nodes.size} connected concepts · ${edges.size} neural links (+$newBridges new bridges)\n")
                append("• Unified Silos Merged:\n")
                append("   - Boss Memory: $bossMemCount facts\n")
                append("   - Knowledge RAG Vault: $ragChunkCount chunks (${ragTopics.size} topics)\n")
                append("   - App UI Atlas: $atlasApps apps ($atlasHits verified action wins)\n")
                append("   - Skill Episodes: ${episodes.size} remembered task runs\n\n")
                append("Cross-Domain Analogy Power ON: Ab coding logic -> project -> 2D/3D/4K animation -> game tuning -> YouTube upload sab ek hi dimag mein jude hain!")
            }

            CoreConsolidationReport(
                nodeCount = nodes.size,
                edgeCount = edges.size,
                episodeCount = episodes.size,
                newBridgesBuilt = newBridges,
                totalRagChunks = ragChunkCount,
                totalBossMemories = bossMemCount,
                totalAtlasApps = atlasApps,
                totalAtlasHits = atlasHits,
                cohesionScore = cohesion,
                formattedSummary = summary,
            )
        }
    }

    /**
     * Generates a readable status dashboard of Jarvish's single unified mind.
     */
    suspend fun getCoreMindReport(): String = withContext(Dispatchers.IO) {
        val memoryDao = runCatching { JarvishDb.getInstance(appContext).dao() }.getOrNull()
        val knowledgeBase = runCatching { JarvishKnowledgeBase(appContext) }.getOrNull()
        val atlas = runCatching { JarvishAppAtlasStore.getInstance(appContext).getAppSummary() }.getOrNull()

        val bossMems = runCatching { memoryDao?.memoryCount() ?: 0 }.getOrDefault(0)
        val ragChunks = runCatching { knowledgeBase?.countFlow?.first() ?: 0 }.getOrDefault(0)
        val ragTopics = runCatching { knowledgeBase?.topicsFlow?.first().orEmpty() }.getOrDefault(emptyList())

        mutex.withLock {
            ensureLoadedLocked()
            if (nodes.isEmpty()) seedCrossDomainBridgesLocked()

            val topHubs = nodes.values
                .filter { it.id != "core_mind" }
                .sortedByDescending { it.strength * 2 + it.hitCount }
                .take(8)
                .joinToString(", ") { it.label }

            val recentEps = episodes.asReversed().take(3)
            val syncLabel = if (lastConsolidatedMs > 0L) {
                SimpleDateFormat("dd MMM, h:mm a", Locale.getDefault()).format(Date(lastConsolidatedMs))
            } else {
                "Auto-ready"
            }

            val cohesion = computeCohesionScore(
                nodeCount = nodes.size,
                edgeCount = edges.size,
                ragChunks = ragChunks,
                bossMems = bossMems,
                atlasApps = atlas?.mappedApps ?: 0,
                episodeCount = episodes.size,
            )

            buildString {
                append("JARVISH UNIFIED CORE MIND (Ek Dimag)\n")
                append("• Brain Cohesion: $cohesion/100 · Last Sync: $syncLabel\n")
                append("• Neural Graph: ${nodes.size} concepts · ${edges.size} cross-domain links\n")
                append("• Merged Memories: $ragChunks knowledge chunks + $bossMems Boss facts + ${atlas?.mappedApps ?: 0} Atlas apps + ${episodes.size} skill episodes\n")
                if (ragTopics.isNotEmpty()) {
                    append("• Knowledge Hubs: ${ragTopics.take(10).joinToString(", ")}\n")
                }
                if (topHubs.isNotBlank()) {
                    append("• Strongest Mind Hubs: $topHubs\n")
                }
                if (recentEps.isNotEmpty()) {
                    append("\nRecent Skill Episodes:\n")
                    recentEps.forEach { ep ->
                        val mark = if (ep.succeeded) "✓" else "•"
                        append("$mark [${ep.domain}] ${ep.intent.take(70)} (${ep.targetAppOrSource})\n")
                    }
                }
                append("\nTip: Bol sakte ho 'dimag jodo' ya 'core consolidate' — main saare silo memories ko ek naye neural bridge mein jod dunga!")
            }
        }
    }

    private fun ensureLoadedLocked() {
        if (loaded) return
        loaded = true
        try {
            if (!storeFile.exists()) {
                seedCrossDomainBridgesLocked()
                return
            }
            val raw = storeFile.readText()
            if (raw.isBlank()) {
                seedCrossDomainBridgesLocked()
                return
            }
            val root = JSONObject(raw)
            lastConsolidatedMs = root.optLong("lastConsolidatedMs", 0L)
            nextEpisodeId = root.optLong("nextEpisodeId", 1L).coerceAtLeast(1L)

            val nArr = root.optJSONArray("nodes") ?: JSONArray()
            for (i in 0 until nArr.length()) {
                val o = nArr.optJSONObject(i) ?: continue
                val id = o.optString("id").trim()
                if (id.isEmpty()) continue
                nodes[id] = CoreConceptNode(
                    id = id,
                    label = o.optString("label", prettyLabel(id)),
                    domain = o.optString("domain", "general"),
                    strength = o.optInt("strength", 1),
                    hitCount = o.optInt("hitCount", 0),
                    lastActiveMs = o.optLong("lastActiveMs", System.currentTimeMillis()),
                )
            }

            val eArr = root.optJSONArray("edges") ?: JSONArray()
            for (i in 0 until eArr.length()) {
                val o = eArr.optJSONObject(i) ?: continue
                val from = o.optString("from").trim()
                val to = o.optString("to").trim()
                if (from.isEmpty() || to.isEmpty()) continue
                val edge = CoreMemoryEdge(
                    fromId = from,
                    toId = to,
                    relation = o.optString("rel", "linked"),
                    weight = o.optDouble("w", 1.0).toFloat(),
                    lastReinforcedMs = o.optLong("ts", System.currentTimeMillis()),
                )
                edges[edgeKey(from, to)] = edge
            }

            val epArr = root.optJSONArray("episodes") ?: JSONArray()
            for (i in 0 until epArr.length()) {
                val o = epArr.optJSONObject(i) ?: continue
                episodes.addLast(
                    SkillEpisode(
                        id = o.optLong("id", nextEpisodeId++),
                        domain = o.optString("domain", "general"),
                        intent = o.optString("intent"),
                        targetAppOrSource = o.optString("target"),
                        stepsSummary = o.optString("steps"),
                        succeeded = o.optBoolean("ok", true),
                        timestampMs = o.optLong("ts", System.currentTimeMillis()),
                    ),
                )
            }
            if (nodes.isEmpty()) seedCrossDomainBridgesLocked()
        } catch (t: Throwable) {
            Log.w(TAG, "Core memory load failed, rebuilding clean graph", t)
            nodes.clear()
            edges.clear()
            seedCrossDomainBridgesLocked()
        }
    }

    private fun seedCrossDomainBridgesLocked() {
        upsertNodeLocked("core_mind", "Jarvish Core Mind", "core", 10)
        val hubs = listOf(
            "java" to "Java",
            "python" to "Python",
            "cpp" to "C++",
            "html" to "HTML/CSS/JS",
            "kotlin" to "Kotlin & Android",
            "project_logic" to "Project Logic",
            "stories" to "Books & Story Logic",
            "animation" to "2D/3D/4K Animation",
            "games" to "All Games (PUBG/GTA/FF)",
            "upload" to "Upload & SEO",
            "settings" to "System & Game Settings",
            "world" to "World & Science",
            "news" to "Live Tech & News",
        )
        for ((id, label) in hubs) {
            upsertNodeLocked(id, label, id, 3)
            reinforceEdgeLocked("core_mind", id, "hub", 1.5f)
        }
        // Cross-domain movie-style analogy bridges
        val bridges = listOf(
            Triple("java", "project_logic", "builds"),
            Triple("python", "project_logic", "automates"),
            Triple("cpp", "games", "engine_power"),
            Triple("html", "upload", "web_showcase"),
            Triple("kotlin", "project_logic", "mobile_apps"),
            Triple("stories", "animation", "scripts_for"),
            Triple("animation", "upload", "publishes_as"),
            Triple("games", "settings", "fps_tuning"),
            Triple("games", "animation", "cutscenes_3d"),
            Triple("project_logic", "upload", "launches_to"),
            Triple("world", "stories", "inspires"),
            Triple("news", "project_logic", "trends_for"),
        )
        for ((a, b, rel) in bridges) {
            reinforceEdgeLocked(a, b, rel, 1.4f)
        }
    }

    private fun upsertNodeLocked(id: String, label: String, domain: String, deltaStrength: Int): String {
        val clean = normalizeId(id).ifBlank { "general" }
        val now = System.currentTimeMillis()
        val existing = nodes[clean]
        nodes[clean] = if (existing == null) {
            CoreConceptNode(clean, label.take(48), domain, deltaStrength.coerceAtLeast(1), 1, now)
        } else {
            existing.copy(
                strength = (existing.strength + deltaStrength).coerceAtMost(999),
                hitCount = existing.hitCount + 1,
                lastActiveMs = now,
            )
        }
        return clean
    }

    private fun reinforceEdgeLocked(a: String, b: String, relation: String, delta: Float) {
        if (a == b) return
        val key = edgeKey(a, b)
        val now = System.currentTimeMillis()
        val existing = edges[key]
        edges[key] = if (existing == null) {
            CoreMemoryEdge(a, b, relation, delta.coerceIn(0.2f, 20f), now)
        } else {
            existing.copy(
                weight = (existing.weight + delta).coerceAtMost(25f),
                lastReinforcedMs = now,
            )
        }
    }

    private fun saveLocked() {
        try {
            val root = JSONObject()
            root.put("lastConsolidatedMs", lastConsolidatedMs)
            root.put("nextEpisodeId", nextEpisodeId)

            val nArr = JSONArray()
            nodes.values.forEach { n ->
                nArr.put(
                    JSONObject()
                        .put("id", n.id)
                        .put("label", n.label)
                        .put("domain", n.domain)
                        .put("strength", n.strength)
                        .put("hitCount", n.hitCount)
                        .put("lastActiveMs", n.lastActiveMs),
                )
            }
            root.put("nodes", nArr)

            val eArr = JSONArray()
            edges.values.forEach { e ->
                eArr.put(
                    JSONObject()
                        .put("from", e.fromId)
                        .put("to", e.toId)
                        .put("rel", e.relation)
                        .put("w", e.weight.toDouble())
                        .put("ts", e.lastReinforcedMs),
                )
            }
            root.put("edges", eArr)

            val epArr = JSONArray()
            episodes.forEach { ep ->
                epArr.put(
                    JSONObject()
                        .put("id", ep.id)
                        .put("domain", ep.domain)
                        .put("intent", ep.intent)
                        .put("target", ep.targetAppOrSource)
                        .put("steps", ep.stepsSummary)
                        .put("ok", ep.succeeded)
                        .put("ts", ep.timestampMs),
                )
            }
            root.put("episodes", epArr)

            val tmp = File(appContext.filesDir, "$CORE_FILE_NAME.tmp")
            tmp.writeText(root.toString())
            if (storeFile.exists()) storeFile.delete()
            tmp.renameTo(storeFile)
        } catch (t: Throwable) {
            Log.w(TAG, "Core memory atomic save failed", t)
        }
    }

    private fun edgeKey(a: String, b: String): String = if (a < b) "$a|$b" else "$b|$a"

    private fun computeCohesionScore(
        nodeCount: Int,
        edgeCount: Int,
        ragChunks: Int,
        bossMems: Int,
        atlasApps: Int,
        episodeCount: Int,
    ): Int {
        val graphScore = min(30, nodeCount / 2 + edgeCount / 3)
        val knowledgeScore = min(30, ragChunks / 3)
        val actionScore = min(20, atlasApps * 2 + episodeCount * 2)
        val bossScore = min(20, bossMems * 2 + 5)
        return (graphScore + knowledgeScore + actionScore + bossScore).coerceIn(10, 100)
    }

    private fun extractConcepts(text: String): List<String> {
        val lower = text.lowercase(Locale.ROOT)
        val out = linkedSetOf<String>()
        // Canonical domain anchors first
        val anchors = mapOf(
            "java" to "java", "python" to "python", "paython" to "python",
            "c++" to "cpp", "cpp" to "cpp", "html" to "html", "css" to "html",
            "javascript" to "html", "kotlin" to "kotlin", "android" to "kotlin",
            "project" to "project_logic", "logic" to "project_logic", "lojic" to "project_logic",
            "story" to "stories", "kahani" to "stories", "book" to "stories", "panchatantra" to "stories",
            "animation" to "animation", "animesh" to "animation", "2d" to "animation", "3d" to "animation", "4k" to "animation", "edit" to "animation",
            "pubg" to "games", "bgmi" to "games", "free fire" to "games", "gta" to "games", "rockstar" to "games", "game" to "games",
            "youtube" to "upload", "upload" to "upload", "seo" to "upload", "heading" to "upload",
            "setting" to "settings", "fps" to "settings", "sensitivity" to "settings",
            "news" to "news", "world" to "world", "earth" to "world", "science" to "world",
        )
        anchors.forEach { (k, v) -> if (lower.contains(k)) out.add(v) }
        // Meaningful tokens for dynamic graph growth
        lower.split(TOKEN_SPLIT_REGEX)
            .filter { it.length >= 4 && it !in STOP_WORDS }
            .take(8)
            .forEach { out.add(normalizeId(it)) }
        return out.filter { it.isNotBlank() }
    }

    private fun normalizeId(raw: String): String =
        raw.lowercase(Locale.ROOT).replace(NON_ALNUM_REGEX, "_").trim('_').take(32)

    private fun prettyLabel(id: String): String =
        id.split('_').filter { it.isNotBlank() }.joinToString(" ") { part ->
            part.replaceFirstChar { if (it.isLowerCase()) it.titlecase(Locale.ROOT) else it.toString() }
        }

    private fun formatWeight(w: Float): String = String.format(Locale.US, "%.1f", w)

    companion object {
        private const val TAG = "JarvishUnifiedCore"
        private const val CORE_FILE_NAME = "jarvish_unified_core.json"
        private const val MAX_NODES = 220
        private const val MAX_EDGES = 600
        private const val MAX_EPISODES = 120

        private val TOKEN_SPLIT_REGEX = Regex("[^\\p{L}\\p{N}+]+")
        private val NON_ALNUM_REGEX = Regex("[^a-z0-9]+")
        private val STOP_WORDS = setOf(
            "this", "that", "with", "from", "have", "what", "when", "where", "your",
            "karo", "kese", "kaise", "mera", "meri", "mere", "hain", "nahi", "nhi",
            "wala", "wali", "wale", "bhi", "kuch", "sab", "ek", "aur", "liye", "raha",
            "karna", "hota", "hoti", "chahiye", "batao", "dikhao", "bolein", "step",
            "sir", "boss", "jarvish", "jarvis", "mode", "live", "data",
        )

        @Volatile
        private var instance: JarvishUnifiedCore? = null

        @JvmStatic
        fun getInstance(context: Context): JarvishUnifiedCore =
            instance ?: synchronized(this) {
                instance ?: JarvishUnifiedCore(context).also { instance = it }
            }

        fun isStatusCommand(lower: String): Boolean = listOf(
            "core memory", "ek memory", "dimag dikhao", "jarvish brain",
            "jarvis brain", "mind graph", "unified memory", "brain status",
            "memory graph", "neural graph",
        ).any { lower.contains(it) }

        fun isConsolidateCommand(lower: String): Boolean = listOf(
            "dimag jodo", "memory jodo", "core consolidate", "brain consolidate",
            "dimag sharp", "dream sync", "dream mode", "ek dimag", "sab jodo",
        ).any { lower.contains(it) }
    }
}
