package com.example.training

import android.content.Context
import android.util.Log
import com.example.ai.JarvishDataEngine
import com.example.brain.JarvishKnowledgeBase
import com.example.brain.JarvishUnifiedCore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale

/**
 * Unified self-training orchestrator for Jarvish.
 *
 * Connects:
 *  - [JarvishAdvancedKnowledgePack] (Java, Python, C++, HTML/CSS/JS, Kotlin, Project Logic,
 *    Classic Books/Stories + Original Story Logic, Video Editing/2D Animation, World Facts)
 *  - [JarvishKnowledgeBase] (Room-backed 256-dim multilingual semantic RAG store)
 *  - [JarvishAppAtlasStore] (Per-app "Chappa-Chappa" UI Atlas & Auto-Pilot reinforcement memory)
 *  - [JarvishDataEngine] (Live zero-API-key web enrichment permanently cached into Room)
 */
class JarvishTrainingEngine private constructor(context: Context) {

    private val appContext = context.applicationContext
    private val prefs = appContext.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
    private val knowledgeBase = JarvishKnowledgeBase(appContext)
    private val appAtlas = JarvishAppAtlasStore.getInstance(appContext)
    private val dataEngine = JarvishDataEngine(appContext)
    private val internetPipeline = JarvishLiveInternetPipeline(appContext, dataEngine, knowledgeBase)
    private val unifiedCore = JarvishUnifiedCore.getInstance(appContext)
    private val bgScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @Volatile
    private var seedStarted = false

    fun getAppAtlas(): JarvishAppAtlasStore = appAtlas

    fun getUnifiedCore(): JarvishUnifiedCore = unifiedCore

    /**
     * Non-blocking silent first-launch seeding of the full advanced knowledge pack into Room RAG,
     * followed by a throttled (12h) background 5-step live internet data sync when online.
     * Idempotent via version guard + SHA-256 chunk deduplication.
     */
    fun ensureSeededAsync() {
        if (seedStarted) return
        seedStarted = true
        val needsSeed = prefs.getInt(KEY_SEEDED_VERSION, 0) < JarvishAdvancedKnowledgePack.PACK_VERSION
        bgScope.launch {
            if (needsSeed) {
                runCatching { seedPackNow() }
                    .onFailure { Log.w(TAG, "Background training pack seed skipped", it) }
            }
            if (internetPipeline.shouldAutoSync()) {
                runCatching { internetPipeline.runFull5StepSync(preferHindi = false) }
                    .onFailure { Log.w(TAG, "Background 5-step internet sync skipped", it) }
            }
            runCatching { unifiedCore.consolidateAllMemories() }
                .onFailure { Log.w(TAG, "Background core mind consolidation skipped", it) }
        }
    }

    suspend fun seedPackNow(): Int = withContext(Dispatchers.IO) {
        var added = 0
        for (doc in JarvishAdvancedKnowledgePack.docs) {
            added += knowledgeBase.learnText(
                topic = doc.topic,
                source = doc.source,
                text = doc.content,
            )
        }
        prefs.edit()
            .putInt(KEY_SEEDED_VERSION, JarvishAdvancedKnowledgePack.PACK_VERSION)
            .putLong(KEY_LAST_TRAIN_MS, System.currentTimeMillis())
            .apply()
        added
    }

    /**
     * Permanently caches any verified web answer into the Room semantic Knowledge Base
     * so every search makes Jarvish smarter offline as well.
     */
    fun cacheWebFactAsync(query: String, source: String, text: String) {
        if (text.length < 40 || source == "local" || source == "offline" || source == "none") return
        val topic = classifyTopic(query.lowercase(Locale.ROOT))
        bgScope.launch {
            runCatching {
                knowledgeBase.learnText(topic = topic, source = "web:$source", text = "$query: $text")
            }
        }
    }

    suspend fun trainTopicLive(
        rawTopic: String,
        preferHindi: Boolean = true,
    ): String = withContext(Dispatchers.IO) {
        ensurePackSeededBlocking()
        val topic = rawTopic.trim()
        if (topic.isEmpty()) return@withContext getTrainingStatusReport()

        val webRes = dataEngine.query(topic, preferHindi = preferHindi, isVoiceMode = false)
        if (webRes.isOffline || webRes.source == "none" || webRes.text.length < 25) {
            val recalled = knowledgeBase.recall(topic, topK = 2)
            return@withContext if (recalled.isNotEmpty()) {
                "Offline mode: '$topic' par pehle se saved training data ready hai:\n\n${recalled.first().take(520)}"
            } else {
                "Sir, '$topic' par live training ke liye internet chahiye. Local pack pehle se active hai."
            }
        }

        val topicKey = classifyTopic(topic.lowercase(Locale.ROOT))
        val added = knowledgeBase.learnText(
            topic = topicKey,
            source = "live_train:${webRes.source}",
            text = "$topic\n${webRes.text}",
        )
        unifiedCore.recordEpisodeAsync(
            domain = topicKey,
            intent = "Live trained $topic",
            targetAppOrSource = webRes.source,
            stepsSummary = "Fetched & saved +$added chunks into Room RAG",
            succeeded = added > 0,
        )
        prefs.edit().putLong(KEY_LAST_TRAIN_MS, System.currentTimeMillis()).apply()
        val total = runCatching { knowledgeBase.countFlow.first() }.getOrDefault(0)
        "Ji Sir, '$topic' ki live training complete! (+$added naye knowledge chunks · Total $total chunks · Source: ${webRes.source})\n\n${webRes.text.take(420)}"
    }

    suspend fun runLiveInternetSync(preferHindi: Boolean = false): String = withContext(Dispatchers.IO) {
        ensurePackSeededBlocking()
        val report = internetPipeline.runFull5StepSync(preferHindi)
        if (report.isOnline) {
            unifiedCore.recordEpisodeAsync(
                domain = "knowledge",
                intent = "5-Step Live Internet Data Sync",
                targetAppOrSource = "Gutendex/GitHub/StackOverflow/Wiki/HN",
                stepsSummary = "Completed ${report.stepsCompleted}/${report.totalSteps} steps (+${report.totalNewChunks} chunks)",
                succeeded = report.stepsCompleted > 0,
            )
            runCatching { unifiedCore.consolidateAllMemories() }
        }
        report.formattedReport
    }

    suspend fun runNextInternetStep(preferHindi: Boolean = false): String = withContext(Dispatchers.IO) {
        ensurePackSeededBlocking()
        if (!internetPipeline.hasInternet()) {
            return@withContext "Internet OFF hai, Sir. Wi-Fi ya Mobile Data ON karke 'aage badho' bolein."
        }
        val res = internetPipeline.runNextStep(preferHindi)
        unifiedCore.recordEpisodeAsync(
            domain = "knowledge",
            intent = "Internet Sync Step ${res.stepIndex}/5: ${res.title}",
            targetAppOrSource = res.sourceSummary,
            stepsSummary = "Saved +${res.chunksAdded} live chunks",
            succeeded = res.succeeded,
        )
        runCatching { unifiedCore.consolidateAllMemories() }
        val total = runCatching { knowledgeBase.countFlow.first() }.getOrDefault(0)
        val nextHint = if (res.stepIndex < JarvishLiveInternetPipeline.TOTAL_STEPS) {
            "Agla step (${res.stepIndex + 1}/5) chalane ke liye 'aage badho' bolein."
        } else {
            "Saare 5 live internet steps complete! Dubara fresh sync ke liye 'internet data step karo' bolein."
        }
        buildString {
            append("Step ${res.stepIndex}/5 Complete — ${res.title}\n")
            append("• Naye chunks saved: +${res.chunksAdded}\n")
            append("• Live sources: ${res.sourceSummary}\n")
            append("• Total Room RAG DB: $total chunks\n")
            append("• ${internetPipeline.getLastSyncSummary()}\n\n")
            append(nextHint)
        }
    }

    suspend fun trainFullCurriculum(preferHindi: Boolean = true): String = withContext(Dispatchers.IO) {
        val newlySeeded = seedPackNow()
        val syncReport = internetPipeline.runFull5StepSync(preferHindi = preferHindi)
        val coreReport = runCatching { unifiedCore.consolidateAllMemories() }.getOrNull()
        val totalChunks = runCatching { knowledgeBase.countFlow.first() }.getOrDefault(0)
        val topics = runCatching { knowledgeBase.topicsFlow.first() }.getOrDefault(emptyList())
        val atlas = appAtlas.getAppSummary()

        buildString {
            append("Jarvish Advanced Training Complete!\n\n")
            append("• Core Pack: +$newlySeeded naye chunks (Java, Python, C++, HTML, Kotlin, Project Logic, Books/Stories, 2D/3D/4K Animation, All Games, Upload & Settings, World Knowledge)\n")
            append("• ${syncReport.formattedReport}\n\n")
            if (coreReport != null) {
                append("• Unified Core Mind: ${coreReport.cohesionScore}/100 cohesion (${coreReport.nodeCount} concepts · ${coreReport.edgeCount} neural links)\n")
            }
            append("• Knowledge DB: $totalChunks total chunks · ${topics.size} topics (${topics.take(10).joinToString(", ")})\n")
            append("• App UI Atlas (Chappa-Chappa): ${atlas.mappedApps} apps · ${atlas.verifiedNodes} verified actions (${atlas.totalSuccessfulActions} learned hits)\n\n")
            append("Ab kuch bhi poochho — ya 'dimag dikhao' / 'aage badho' bolkar unified core mind dekho!")
        }
    }

    suspend fun getTrainingStatusReport(): String = withContext(Dispatchers.IO) {
        ensurePackSeededBlocking()
        val totalChunks = runCatching { knowledgeBase.countFlow.first() }.getOrDefault(0)
        val topics = runCatching { knowledgeBase.topicsFlow.first() }.getOrDefault(emptyList())
        val atlas = appAtlas.getAppSummary()

        buildString {
            append("Jarvish Training Status:\n")
            append("• Knowledge Memory: $totalChunks chunks across ${topics.size} topics\n")
            if (topics.isNotEmpty()) {
                append("• Topics: ${topics.joinToString(", ")}\n")
            }
            append("• ${internetPipeline.getLastSyncSummary()}\n")
            append("• App UI Atlas: ${atlas.mappedApps} apps mapped · ${atlas.verifiedNodes} verified actions (${atlas.totalSuccessfulActions} wins)\n")
            append("• Sample Apps: ${atlas.sampleApps.joinToString(", ")}\n")
            append("\nTip: Bol sakte ho 'internet data step karo', 'aage badho', 'jarvish ko train karo', 'python sikho', ya 'naya project logic'.")
        }
    }

    suspend fun recallRelevantChunks(query: String, topK: Int = 3): List<String> = withContext(Dispatchers.IO) {
        ensurePackSeededBlocking()
        runCatching { knowledgeBase.recall(query, topK = topK) }.getOrDefault(emptyList())
    }

    /**
     * Generates a structured, original-logic answer from the local trained vault
     * when the user asks about Java/Python/C++/HTML, project creation logic,
     * classic books/stories, editing/animation, or world "kya/kitna/kaisa/kyun" questions.
     */
    suspend fun tryAnswerFromTrainingVault(rawQuery: String): String? = withContext(Dispatchers.IO) {
        val lower = rawQuery.trim().lowercase(Locale.ROOT)
        if (lower.length < 3) return@withContext null
        ensurePackSeededBlocking()

        // No narrow keyword limits: semantically recall from the entire Room RAG vault for any topic!
        val recalled = knowledgeBase.recall(rawQuery, topK = 3)
        if (recalled.isEmpty()) return@withContext null

        // Special smart composition for "naya project kaise banaye"
        if (lower.contains("project") && (lower.contains("kaise") || lower.contains("kese") || lower.contains("logic") || lower.contains("lojic") || lower.contains("banao") || lower.contains("bnana"))) {
            return@withContext buildString {
                append("Naya Project Logic (Trained Blueprint):\n")
                append(recalled.first().take(760))
                append("\n\nAapka Next Step: Auto-Pilot mode me app name + goal bata do (jaise 'Acode me Java calculator banao' ya 'CapCut me Reel edit karo') — main live screen par start kar dunga.")
            }
        }

        // Special smart composition for story/book/kahani/2D script requests
        if (listOf(
                "kahani", "khani", "story", "book", "panchatantra", "birbal", "betal",
                "कहानी", "राघव", "माधव", "raghav", "madhav", "seekh", "सीख",
                "बाबूजी", "साइकिल", "रोहन", "babuji", "cycle", "saikil", "rohan", "स्क्रिप्ट", "script",
            ).any { lower.contains(it) }
        ) {
            return@withContext buildString {
                append("Story Books + Apna Logic:\n")
                append(recalled.first().take(2000))
                append("\n\nOriginal Idea Formula: [Hero ki khaas adat] + [Bada challenge] + [Chatur twist] + [Naya lesson/comedy]. Agar ek specific topic doge to main nayi kahani aur 2D cartoon scenes likh dunga!")
            }
        }

        // Dedicated full recall for 2D skill apps & settings guide
        if (listOf(
                "tweencraft", "flipaclip", "opentoonz", "krita", "vn editor", "capcut",
                "onion skin", "lip-sync", "lipsync", "bone rigging", "plastic tool",
                "2d skill", "2d app", "2d setting", "स्किल ऐप्स", "बोन रिगिंग", "लिप-सिंक",
            ).any { lower.contains(it) }
        ) {
            return@withContext recalled.first().take(2000)
        }

        recalled.joinToString("\n\n").take(950)
    }

    private suspend fun ensurePackSeededBlocking() {
        if (prefs.getInt(KEY_SEEDED_VERSION, 0) < JarvishAdvancedKnowledgePack.PACK_VERSION) {
            seedPackNow()
        }
    }

    private fun classifyTopic(lower: String): String = when {
        "java" in lower && "javascript" !in lower -> "java"
        "python" in lower || "paython" in lower -> "python"
        "c++" in lower || "cpp" in lower -> "cpp"
        "html" in lower || "css" in lower || "javascript" in lower || "sql" in lower -> "html"
        "kotlin" in lower || "android" in lower || "flutter" in lower || "unity" in lower -> "kotlin"
        listOf("upload", "youtube", "publish", "thumbnail", "heading", "seo").any { it in lower } -> "upload"
        listOf("setting", "graphics", "sensitivity", "battery", "dns", "developer").any { it in lower } -> "settings"
        listOf("pubg", "bgmi", "free fire", "rockstar", "gta", "game", "gem", "cod", "minecraft", "roblox").any { it in lower } -> "games"
        listOf(
            "2d", "3d", "4k", "human made", "stop motion", "edit", "capcut", "vn editor",
            "animation", "animesh", "cartoon", "flipaclip", "tweencraft", "opentoonz", "krita",
            "blender", "fps", "onion skin", "lip-sync", "bone rigging", "plastic tool",
        ).any { it in lower } -> "animation"
        "project" in lower || "architecture" in lower || "logic" in lower || "lojic" in lower -> "project_logic"
        listOf(
            "kahani", "khani", "story", "book", "panchatantra", "birbal", "betal", "tenali",
            "कहानी", "राघव", "माधव", "raghav", "madhav", "शॉर्टकट", "shortcut", "मेहनत", "mehnat",
            "धैर्य", "dhairya", "अभ्यास", "abhyas", "सीख", "seekh", "patience", "practice", "mastery",
            "बाबूजी", "साइकिल", "रोहन", "babuji", "cycle", "saikil", "rohan", "स्क्रिप्ट",
        ).any { it in lower } -> "stories"
        listOf("earth", "space", "duniya", "body", "science", "history", "india", "physics", "kyu", "kyon", "kitna").any { it in lower } -> "world"
        else -> "general"
    }

    companion object {
        private const val TAG = "JarvishTrainingEngine"
        private const val PREF_NAME = "jarvish_training_prefs"
        private const val KEY_SEEDED_VERSION = "pack_seeded_version"
        private const val KEY_LAST_TRAIN_MS = "last_train_timestamp"

        @Volatile
        private var instance: JarvishTrainingEngine? = null

        @JvmStatic
        fun getInstance(context: Context): JarvishTrainingEngine =
            instance ?: synchronized(this) {
                instance ?: JarvishTrainingEngine(context).also { instance = it }
            }

        fun isFullTrainCommand(lower: String): Boolean = listOf(
            "jarvish ko train", "jarvish train", "full training", "train karo",
            "tren karo", "trenig", "training start", "sab sikho", "advance data sikho",
        ).any { lower.contains(it) }

        fun isStatusCommand(lower: String): Boolean = listOf(
            "training status", "trenig status", "kya sikha", "kitna sikha",
            "atlas status", "app map dikhao", "chappa chappa",
        ).any { lower.contains(it) }

        fun extractSingleTopicToLearn(raw: String): String? {
            val lower = raw.trim().lowercase(Locale.ROOT)
            val m = Regex("^(.{2,36}?)\\s+(?:sikho|seekho|padho|learn\\s+karo|train\\s+karo)$", RegexOption.IGNORE_CASE)
                .find(raw.trim())
            if (m != null) return m.groupValues[1].trim()
            if (lower.startsWith("learn ") && lower.length in 8..42) return raw.trim().substring(6).trim()
            return null
        }
    }
}
