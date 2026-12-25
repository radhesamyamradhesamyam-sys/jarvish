package com.example.training

import android.content.Context
import android.util.Log
import com.example.ai.JarvishDataEngine
import com.example.brain.JarvishKnowledgeBase
import com.example.services.JarvishServiceBridge
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class InternetSyncStepResult(
    val stepIndex: Int,
    val title: String,
    val chunksAdded: Int,
    val sourceSummary: String,
    val succeeded: Boolean,
)

data class InternetPipelineReport(
    val isOnline: Boolean,
    val stepsCompleted: Int,
    val totalSteps: Int,
    val totalNewChunks: Int,
    val stepResults: List<InternetSyncStepResult>,
    val formattedReport: String,
)

/**
 * Real 5-Step Zero-API-Key Live Internet Data Pipeline for Jarvish.
 *
 * Pulls genuine live knowledge from open public internet APIs and permanently ingests
 * every fetched document into Room RAG ([JarvishKnowledgeBase]) so Jarvish keeps getting
 * smarter online AND remembers everything offline:
 *
 *  Step 1/5 — Books & Classic Literature (Project Gutenberg / Gutendex + Open Library)
 *  Step 2/5 — Real Code & Open-Source Projects (GitHub API + StackOverflow API)
 *  Step 3/5 — World, Science & "Kya/Kitna/Kaisa/Kyun" (Wikipedia REST & Search API)
 *  Step 4/5 — 2D/3D/4K Animation, All Games (PUBG/BGMI/GTA/FF), Settings & YouTube Upload
 *  Step 5/5 — Live Tech, AI & World News Pulse (Hacker News API + Google News RSS)
 */
class JarvishLiveInternetPipeline(
    context: Context,
    private val dataEngine: JarvishDataEngine,
    private val knowledgeBase: JarvishKnowledgeBase,
) {
    private val appContext = context.applicationContext
    private val prefs = appContext.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)

    fun hasInternet(): Boolean = dataEngine.hasActiveInternet()

    fun shouldAutoSync(): Boolean {
        if (!hasInternet()) return false
        val lastMs = prefs.getLong(KEY_LAST_SYNC_MS, 0L)
        return (System.currentTimeMillis() - lastMs) > AUTO_SYNC_INTERVAL_MS
    }

    fun getLastSyncSummary(): String {
        val lastMs = prefs.getLong(KEY_LAST_SYNC_MS, 0L)
        val total = prefs.getInt(KEY_LIFETIME_WEB_CHUNKS, 0)
        val lastStep = prefs.getInt(KEY_LAST_COMPLETED_STEP, 0)
        if (lastMs <= 0L) {
            return "Live Internet Sync: Abhi tak run nahi hua (0 web chunks)."
        }
        val ts = SimpleDateFormat("dd MMM, h:mm a", Locale.getDefault()).format(Date(lastMs))
        return "Live Internet Sync: Last $ts · Step $lastStep/5 · +$total lifetime live web chunks saved."
    }

    /**
     * Executes all 5 real internet ingestion steps sequentially, publishing live progress
     * to [JarvishServiceBridge] after every step so the user sees exact real data arriving.
     */
    suspend fun runFull5StepSync(preferHindi: Boolean = false): InternetPipelineReport = withContext(Dispatchers.IO) {
        if (!hasInternet()) {
            return@withContext InternetPipelineReport(
                isOnline = false,
                stepsCompleted = 0,
                totalSteps = TOTAL_STEPS,
                totalNewChunks = 0,
                stepResults = emptyList(),
                formattedReport = "Internet abhi OFF hai, Sir. Wi-Fi ya Mobile Data ON karke dubara 'internet data step karo' bolein — saare 5 live sources (Books, GitHub, StackOverflow, Wikipedia, Tech News) turant sync ho jayenge.",
            )
        }

        val results = mutableListOf<InternetSyncStepResult>()
        var totalAdded = 0

        for (step in 1..TOTAL_STEPS) {
            val stepRes = runSingleStep(step, preferHindi)
            results.add(stepRes)
            totalAdded += stepRes.chunksAdded
            if (stepRes.succeeded) {
                prefs.edit().putInt(KEY_LAST_COMPLETED_STEP, step).apply()
            }
            JarvishServiceBridge.publishDeviceAction(
                id = ACTION_ID,
                title = "Live Internet Data Sync",
                stage = "Step $step/$TOTAL_STEPS · ${stepRes.title} (+${stepRes.chunksAdded})",
                progressPercent = (step * 100) / TOTAL_STEPS,
                isCompleted = step == TOTAL_STEPS,
            )
        }

        val lifetime = prefs.getInt(KEY_LIFETIME_WEB_CHUNKS, 0) + totalAdded
        prefs.edit()
            .putLong(KEY_LAST_SYNC_MS, System.currentTimeMillis())
            .putInt(KEY_LIFETIME_WEB_CHUNKS, lifetime)
            .apply()

        val completed = results.count { it.succeeded }
        val report = buildString {
            append("Live Internet Data Sync Complete! ($completed/$TOTAL_STEPS steps · +$totalAdded naye chunks)\n\n")
            results.forEach { r ->
                val mark = if (r.succeeded) "✓" else "!"
                append("$mark Step ${r.stepIndex}/$TOTAL_STEPS — ${r.title}: +${r.chunksAdded} chunks (${r.sourceSummary})\n")
            }
            append("\nTotal Lifetime Web Knowledge: $lifetime chunks Room RAG DB me permanently save hain (ab offline bhi kaam karega)!")
        }

        InternetPipelineReport(
            isOnline = true,
            stepsCompleted = completed,
            totalSteps = TOTAL_STEPS,
            totalNewChunks = totalAdded,
            stepResults = results,
            formattedReport = report,
        )
    }

    /**
     * Runs only the next step (1 -> 2 -> 3 -> 4 -> 5 -> 1) when user says "aage badho" / "next step".
     */
    suspend fun runNextStep(preferHindi: Boolean = false): InternetSyncStepResult = withContext(Dispatchers.IO) {
        val last = prefs.getInt(KEY_LAST_COMPLETED_STEP, 0)
        val next = if (last >= TOTAL_STEPS || last < 0) 1 else last + 1
        val res = runSingleStep(next, preferHindi)
        val lifetime = prefs.getInt(KEY_LIFETIME_WEB_CHUNKS, 0) + res.chunksAdded
        prefs.edit()
            .putInt(KEY_LAST_COMPLETED_STEP, next)
            .putLong(KEY_LAST_SYNC_MS, System.currentTimeMillis())
            .putInt(KEY_LIFETIME_WEB_CHUNKS, lifetime)
            .apply()
        JarvishServiceBridge.publishDeviceAction(
            id = ACTION_ID,
            title = "Live Internet Data Sync",
            stage = "Step $next/$TOTAL_STEPS · ${res.title} (+${res.chunksAdded})",
            progressPercent = (next * 100) / TOTAL_STEPS,
            isCompleted = next == TOTAL_STEPS,
        )
        res
    }

    private suspend fun runSingleStep(step: Int, preferHindi: Boolean): InternetSyncStepResult {
        var added = 0
        val sourcesUsed = linkedSetOf<String>()

        try {
            when (step) {
                1 -> {
                    // Step 1: Classic Books & Stories (Gutendex / Project Gutenberg + Open Library)
                    val bookQueries = listOf("fables", "fairy tales", "sherlock holmes", "indian stories")
                    for (q in bookQueries) {
                        dataEngine.fetchGutendexBooks(q, false)?.let { res ->
                            added += knowledgeBase.learnText("stories", "internet:${res.source}", res.text)
                            sourcesUsed.add(res.source)
                        }
                    }
                    dataEngine.fetchOpenLibraryBooks("Panchatantra", false)?.let { res ->
                        added += knowledgeBase.learnText("stories", "internet:${res.source}", res.text)
                        sourcesUsed.add(res.source)
                    }
                    return InternetSyncStepResult(
                        1, "Books & Classic Stories", added,
                        sourcesUsed.joinToString(", ").ifBlank { "No response" },
                        added > 0 || sourcesUsed.isNotEmpty(),
                    )
                }

                2 -> {
                    // Step 2: Programming & Open-Source Code (GitHub API + StackOverflow API)
                    val ghQueries = listOf("java project", "python automation", "cpp game engine", "html css javascript", "kotlin android compose")
                    for (q in ghQueries) {
                        dataEngine.fetchGitHubRepos(q, false)?.let { res ->
                            val topic = when {
                                q.startsWith("java") -> "java"
                                q.startsWith("python") -> "python"
                                q.startsWith("cpp") -> "cpp"
                                q.startsWith("html") -> "html"
                                else -> "kotlin"
                            }
                            added += knowledgeBase.learnText(topic, "internet:${res.source}", res.text)
                            sourcesUsed.add(res.source)
                        }
                    }
                    val soQueries = listOf("java oop collections", "python async api", "c++ smart pointers")
                    for (q in soQueries) {
                        dataEngine.fetchStackOverflow(q, false)?.let { res ->
                            val topic = if (q.startsWith("java")) "java" else if (q.startsWith("python")) "python" else "cpp"
                            added += knowledgeBase.learnText(topic, "internet:${res.source}", res.text)
                            sourcesUsed.add(res.source)
                        }
                    }
                    return InternetSyncStepResult(
                        2, "Code (GitHub + StackOverflow)", added,
                        sourcesUsed.joinToString(", ").ifBlank { "No response" },
                        added > 0 || sourcesUsed.isNotEmpty(),
                    )
                }

                3 -> {
                    // Step 3: World, Science & "Kya/Kitna/Kaisa/Kyun" (Wikipedia Live)
                    val wikiTopics = listOf("Earth", "Solar System", "Human brain", "Artificial intelligence", "India", "Physics")
                    for (t in wikiTopics) {
                        dataEngine.fetchWikipediaSummaryLive(t, preferHindi = false)?.let { res ->
                            added += knowledgeBase.learnText("world", "internet:${res.source}", "$t\n${res.text}")
                            sourcesUsed.add(res.source)
                        }
                    }
                    return InternetSyncStepResult(
                        3, "World & Science (Wikipedia)", added,
                        sourcesUsed.joinToString(", ").ifBlank { "No response" },
                        added > 0 || sourcesUsed.isNotEmpty(),
                    )
                }

                4 -> {
                    // Step 4: 2D/3D/4K Animation, All Games (PUBG/GTA/FF), Settings & YouTube Upload
                    val creativeTopics = listOf(
                        "animation" to "2D 3D 4K animation stop motion",
                        "games" to "Battle royale open world Rockstar Games GTA PUBG",
                        "upload" to "YouTube SEO video upload metadata",
                        "settings" to "Android operating system settings",
                    )
                    for ((topic, q) in creativeTopics) {
                        dataEngine.fetchWikipediaSummaryLive(q, preferHindi = false)?.let { res ->
                            added += knowledgeBase.learnText(topic, "internet:${res.source}", res.text)
                            sourcesUsed.add(res.source)
                        }
                        dataEngine.query(q, preferHindi = false, isVoiceMode = false).takeIf { !it.isOffline && it.source != "none" }?.let { res ->
                            added += knowledgeBase.learnText(topic, "internet:${res.source}", res.text)
                            sourcesUsed.add(res.source)
                        }
                    }
                    return InternetSyncStepResult(
                        4, "2D/3D/4K, All Games, Upload & Settings", added,
                        sourcesUsed.joinToString(", ").ifBlank { "No response" },
                        added > 0 || sourcesUsed.isNotEmpty(),
                    )
                }

                else -> {
                    // Step 5: Live Tech, AI & World News Pulse (Hacker News API + Google News RSS)
                    dataEngine.fetchHackerNewsTop(limit = 5, isVoiceMode = false)?.let { res ->
                        added += knowledgeBase.learnText("news", "internet:${res.source}", res.text)
                        sourcesUsed.add(res.source)
                    }
                    dataEngine.fetchNewsHeadlines(preferHindi = preferHindi, isVoiceMode = false)?.let { res ->
                        added += knowledgeBase.learnText("news", "internet:${res.source}", res.text)
                        sourcesUsed.add(res.source)
                    }
                    return InternetSyncStepResult(
                        5, "Live Tech & World News", added,
                        sourcesUsed.joinToString(", ").ifBlank { "No response" },
                        added > 0 || sourcesUsed.isNotEmpty(),
                    )
                }
            }
        } catch (t: Throwable) {
            Log.w(TAG, "Internet sync step $step failed safely", t)
            return InternetSyncStepResult(step, "Step $step", added, "Retry later", false)
        }
    }

    companion object {
        private const val TAG = "JarvishInternetPipe"
        private const val ACTION_ID = "internet_data_sync"
        private const val PREF_NAME = "jarvish_internet_pipeline_prefs"
        private const val KEY_LAST_SYNC_MS = "last_sync_ms"
        private const val KEY_LAST_COMPLETED_STEP = "last_completed_step"
        private const val KEY_LIFETIME_WEB_CHUNKS = "lifetime_web_chunks"
        private const val AUTO_SYNC_INTERVAL_MS = 12L * 60L * 60L * 1000L // 12 hours
        const val TOTAL_STEPS = 5

        fun isFullSyncCommand(lower: String): Boolean = listOf(
            "internet data", "internet deta", "internet sync", "live sync",
            "step karo", "data step", "full sync", "web sync",
            "books download", "github sync", "stackoverflow sync",
        ).any { lower.contains(it) }

        fun isNextStepCommand(lower: String): Boolean = listOf(
            "aage badho", "next step", "agla step", "step aage",
        ).any { lower.contains(it) }
    }
}
