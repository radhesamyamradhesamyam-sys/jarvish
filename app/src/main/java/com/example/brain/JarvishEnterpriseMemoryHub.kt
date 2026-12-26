package com.example.brain

import android.content.Context
import android.net.Uri
import android.util.Log
import com.example.core.GeminiResult
import com.example.core.JarvishGeminiBrain
import com.example.core.JarvishResponseChunk
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL
import java.nio.charset.StandardCharsets
import java.security.MessageDigest

/**
 * Room-backed persistent self-learning memory hub and optional Firestore REST sync queue.
 *
 * Uses the existing App-Check-secured [JarvishGeminiBrain] (`Firebase.ai` + `Tool.googleSearch()`)
 * with zero hardcoded API keys, zero deprecated SDK imports, and zero login screens.
 *
 * Features:
 * - Structured Room storage (`jarvish.db`): `chat_turns` (trimmed to 500) and `memories`
 *   with unique SHA-256 deduplication index and automatic pruning (>1500 -> drop 300 lowest).
 * - Smart relevance recall: top 5 core memories (importance >= 5) + top 10 scored by
 *   token overlap, importance, and recency; reinforces `useCount` and `lastUsedAt`.
 * - Background structured self-learning loop extracting durable Boss facts (category + importance 1..5).
 * - Reliable pending-row Firestore REST sync (`synced = false -> true`) guarded by a [Mutex]
 *   whenever [firebaseProjectId] is configured (never blocks or crashes if blank or offline).
 */
class JarvishEnterpriseMemoryHub(
    context: Context,
    private val geminiBrain: JarvishGeminiBrain,
    private val firebaseProjectId: String = "",
    private val firebaseWebApiKey: String = "",
    private val knowledgeBase: JarvishKnowledgeBase? = null,
) {
    private val appContext: Context = context.applicationContext
    private val prefs = appContext.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
    private val db = JarvishDb.getInstance(appContext)
    private val dao = db.dao()

    private val syncMutex = Mutex()
    private val migrationMutex = Mutex()
    @Volatile
    private var migrationChecked = false

    private val exceptionHandler = CoroutineExceptionHandler { _, throwable ->
        Log.d(TAG, "Background memory task failed safely", throwable)
    }
    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob() + exceptionHandler)

    // Unique per-install device ID (zero login / sign-in required)
    private val bossDeviceId: String by lazy {
        prefs.getString(KEY_BOSS_UID, null) ?: "boss_${System.currentTimeMillis()}".also { id ->
            prefs.edit().putString(KEY_BOSS_UID, id).apply()
        }
    }

    val memoriesFlow: Flow<List<Memory>> = dao.observeMemories()
    val memoryCountFlow: Flow<Int> = dao.observeMemoryCount()

    /**
     * Retrieves relevant learned memories + recent chat turns from Room, invokes the live
     * Google-Search-grounded Gemini brain, persists both turns into Room, trims old turns,
     * and launches background structured self-learning + pending cloud sync.
     */
    suspend fun askAndLearn(
        userQuery: String,
        isVoiceMode: Boolean = false,
        preferHindi: Boolean = true,
        extraContext: String = "",
        onPartialChunk: ((JarvishResponseChunk) -> Unit)? = null,
    ): GeminiResult = withContext(Dispatchers.IO) {
        val cleanedQuery = userQuery.trim()
        if (cleanedQuery.isEmpty()) {
            return@withContext GeminiResult.Error("Boss, kripya apna sawal likhein ya bolein.")
        }

        ensureLegacyMigration()

        val facts = relevantMemories(cleanedQuery)
        val kbSnippets = knowledgeBase?.recall(cleanedQuery).orEmpty()
        val history = dao.recentTurns(RECENT_CONTEXT_TURNS)
            .joinToString("\n") { "${it.role}: ${it.text.take(MAX_CONTEXT_TURN_CHARS)}" }

        val learnedBlock = if (facts.isNotEmpty()) {
            facts.joinToString("\n") { "- ${it.text}" }
        } else {
            DEFAULT_LEARNED_KNOWLEDGE
        }

        val enrichedPrompt = buildString {
            append("[LEARNED KNOWLEDGE ABOUT BOSS & PAST LESSONS]:\n")
            append(learnedBlock)
            if (kbSnippets.isNotEmpty()) {
                append("\n\n[KNOWLEDGE BASE REFERENCE]:\n")
                kbSnippets.forEach { snippet -> append("- ").append(snippet.take(650)).append('\n') }
            }
            if (history.isNotBlank()) {
                append("\n\n[RECENT CONVERSATION CONTEXT]:\n")
                append(history)
            }
            if (extraContext.isNotBlank()) {
                append("\n\n[EXTRA LIVE CONTEXT]:\n")
                append(extraContext.trim())
            }
            append("\n\n[BOSS CURRENT QUESTION]:\n")
            append(cleanedQuery)
            append("\n\n[Always verify current facts/news/tech via live Google Search grounding — never guess.]")
        }

        val result = geminiBrain.generateReply(
            userPrompt = enrichedPrompt,
            isVoiceMode = isVoiceMode,
            preferHindi = preferHindi,
            onPartialChunk = onPartialChunk,
        )

        if (result is GeminiResult.Success) {
            val savedReply = if (isVoiceMode) {
                result.text.replace(MARKDOWN_SYMBOLS_REGEX, "").trim().ifBlank { result.text }
            } else {
                result.text
            }
            persistTurn("user", cleanedQuery)
            persistTurn("jarvish", savedReply)
            dao.trimTurns(MAX_STORED_TURNS)

            scope.launch {
                learnFromTurn(cleanedQuery, savedReply)
                syncPending()
            }
            GeminiResult.Success(text = savedReply, emotion = result.emotion)
        } else {
            result
        }
    }

    /**
     * Records a locally executed turn without calling the cloud model so future answers
     * keep recent conversation context intact.
     */
    fun recordExternalTurn(userText: String, jarvishReply: String) {
        val u = userText.trim()
        val j = jarvishReply.trim()
        if (u.isEmpty() && j.isEmpty()) return
        scope.launch {
            ensureLegacyMigration()
            if (u.isNotEmpty()) persistTurn("user", u)
            if (j.isNotEmpty()) persistTurn("jarvish", j)
            dao.trimTurns(MAX_STORED_TURNS)
        }
    }

    private suspend fun persistTurn(role: String, text: String) {
        dao.insertTurn(
            ChatTurn(
                role = role,
                text = text.take(MAX_STORED_MESSAGE_CHARS),
                ts = System.currentTimeMillis(),
                synced = false,
            ),
        )
    }

    private suspend fun relevantMemories(query: String): List<Memory> {
        val all = dao.candidateMemories()
        if (all.isEmpty()) return emptyList()
        val qTokens = tokens(query)
        val now = System.currentTimeMillis()
        val core = all.filter { it.importance >= 5 }.take(MAX_CORE_MEMORIES)
        val coreIds = core.map { it.id }.toHashSet()
        val scored = all.asSequence()
            .filter { it.id !in coreIds }
            .map { m ->
                val overlap = tokens(m.text).count { it in qTokens }
                val ageDays = (now - m.lastUsedAt).coerceAtLeast(0L) / MILLIS_PER_DAY
                val score = overlap * 3.0 + m.importance - (ageDays / 30.0).coerceAtMost(2.0)
                Triple(m, overlap, score)
            }
            .filter { it.second > 0 }
            .sortedByDescending { it.third }
            .take(MAX_SCORED_MEMORIES)
            .map { it.first }
            .toList()

        val picked = core + scored
        if (picked.isNotEmpty()) {
            dao.markUsed(picked.map { it.id }, now)
        }
        return picked
    }

    private fun tokens(s: String): Set<String> =
        s.lowercase()
            .split(TOKEN_SPLIT_REGEX)
            .filter { it.length > 2 }
            .toSet()

    private suspend fun learnFromTurn(userMsg: String, reply: String) {
        try {
            val drafts = geminiBrain.extractStructuredMemories(userMsg, reply)
            if (drafts.isEmpty()) return
            val now = System.currentTimeMillis()
            for (draft in drafts) {
                val fact = draft.fact.trim()
                if (fact.length < 6) continue
                dao.insertMemory(
                    Memory(
                        text = fact,
                        hash = sha256(fact.lowercase().replace(WHITESPACE_REGEX, " ")),
                        category = draft.category,
                        importance = draft.importance.coerceIn(1, 5),
                        createdAt = now,
                        lastUsedAt = now,
                        synced = false,
                    ),
                )
            }
            if (dao.memoryCount() > MAX_MEMORIES_BEFORE_PRUNE) {
                dao.pruneMemories(PRUNE_BATCH_SIZE)
            }
        } catch (e: Exception) {
            Log.d(TAG, "Background learning skipped safely", e)
        }
    }

    suspend fun getLearnedKnowledge(): String = withContext(Dispatchers.IO) {
        ensureLegacyMigration()
        val items = dao.candidateMemories().take(MAX_SUMMARY_MEMORIES)
        if (items.isEmpty()) {
            DEFAULT_LEARNED_KNOWLEDGE
        } else {
            items.joinToString("\n") { "- ${it.text}" }
        }
    }

    suspend fun getRecentChatSummary(limit: Int = RECENT_CONTEXT_TURNS): String =
        withContext(Dispatchers.IO) {
            ensureLegacyMigration()
            dao.recentTurns(limit.coerceAtLeast(1))
                .joinToString("\n") { "${it.role}: ${it.text.take(MAX_CONTEXT_TURN_CHARS)}" }
        }

    suspend fun clearConversations() = withContext(Dispatchers.IO) {
        dao.clearAllTurns()
    }

    suspend fun learnText(topic: String, source: String, text: String): Int =
        knowledgeBase?.learnText(topic, source, text) ?: 0

    suspend fun learnUrl(topic: String, url: String): Int =
        knowledgeBase?.learnUrl(topic, url) ?: 0

    suspend fun recallKnowledge(query: String, topK: Int = 5): List<String> =
        knowledgeBase?.recall(query, topK = topK).orEmpty()

    suspend fun knowledgeTopics(): List<String> =
        knowledgeBase?.topics().orEmpty()

    suspend fun knowledgeSize(): Int =
        knowledgeBase?.size() ?: 0

    suspend fun forgetTopic(topic: String) {
        knowledgeBase?.forgetTopic(topic)
    }

    /**
     * Reliably pushes unsynced Room rows to Firebase Firestore REST API in batches of 20.
     * Skips cleanly when [firebaseProjectId] is blank or network is unavailable.
     */
    suspend fun syncPending() = withContext(Dispatchers.IO) {
        val projectId = firebaseProjectId.trim()
        if (projectId.isEmpty()) return@withContext
        if (!syncMutex.tryLock()) return@withContext
        try {
            val apiKey = firebaseWebApiKey.trim()
            dao.unsyncedMemories().forEach { m ->
                val ok = postDoc(
                    projectId = projectId,
                    apiKey = apiKey,
                    collection = "memories",
                    data = mapOf(
                        "text" to m.text,
                        "category" to m.category,
                        "importance" to m.importance.toLong(),
                        "createdAt" to m.createdAt,
                        "useCount" to m.useCount.toLong(),
                    ),
                )
                if (ok) dao.markMemorySynced(m.id)
            }
            dao.unsyncedTurns().forEach { t ->
                val ok = postDoc(
                    projectId = projectId,
                    apiKey = apiKey,
                    collection = "conversations",
                    data = mapOf(
                        "role" to t.role,
                        "text" to t.text,
                        "ts" to t.ts,
                    ),
                )
                if (ok) dao.markTurnSynced(t.id)
            }
        } finally {
            syncMutex.unlock()
        }
    }

    private fun postDoc(
        projectId: String,
        apiKey: String,
        collection: String,
        data: Map<String, Any>,
    ): Boolean {
        var conn: HttpURLConnection? = null
        return try {
            val encodedProject = Uri.encode(projectId)
            val encodedDevice = Uri.encode(bossDeviceId)
            val encodedCollection = Uri.encode(collection)
            val keySuffix = if (apiKey.isNotEmpty()) "?key=${Uri.encode(apiKey)}" else ""
            val endpoint =
                "https://firestore.googleapis.com/v1/projects/$encodedProject" +
                    "/databases/(default)/documents/jarvish_memory/$encodedDevice/$encodedCollection$keySuffix"

            conn = (URL(endpoint).openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 8_000
                readTimeout = 8_000
                setRequestProperty("Content-Type", "application/json; charset=UTF-8")
                doOutput = true
            }

            val fields = JSONObject()
            data.forEach { (key, value) ->
                when (value) {
                    is String -> fields.put(key, JSONObject().put("stringValue", value))
                    is Long, is Int -> fields.put(key, JSONObject().put("integerValue", value.toString()))
                    is Boolean -> fields.put(key, JSONObject().put("booleanValue", value))
                }
            }
            val payload = JSONObject().put("fields", fields).toString()
            OutputStreamWriter(conn.outputStream, StandardCharsets.UTF_8).use { writer ->
                writer.write(payload)
                writer.flush()
            }
            val code = conn.responseCode
            if (code !in 200..299) {
                Log.d(TAG, "Optional Firestore REST sync returned HTTP $code for $collection")
            }
            code in 200..299
        } catch (e: Exception) {
            Log.d(TAG, "Optional Firestore REST sync skipped safely", e)
            false
        } finally {
            runCatching { conn?.disconnect() }
        }
    }

    /**
     * One-time safe migration from legacy SharedPreferences (`jarvish_google_grade_db`)
     * into Room (`jarvish.db`) so no previously saved facts or turns are lost.
     */
    private suspend fun ensureLegacyMigration() {
        if (migrationChecked) return
        migrationMutex.withLock {
            if (migrationChecked) return
            try {
                if (prefs.getBoolean(KEY_MIGRATED_TO_ROOM, false)) {
                    migrationChecked = true
                    return
                }
                val now = System.currentTimeMillis()
                val legacyKnowledge = prefs.getString(KEY_LEARNED_KNOWLEDGE, null).orEmpty()
                if (legacyKnowledge.isNotBlank()) {
                    legacyKnowledge.lines()
                        .map { it.removePrefix("-").trim() }
                        .filter { it.length >= 6 }
                        .forEach { fact ->
                            dao.insertMemory(
                                Memory(
                                    text = fact.take(240),
                                    hash = sha256(fact.lowercase().replace(WHITESPACE_REGEX, " ")),
                                    category = "preference",
                                    importance = 4,
                                    createdAt = now,
                                    lastUsedAt = now,
                                    synced = false,
                                ),
                            )
                        }
                }
                val legacyTurnsJson = prefs.getString(KEY_CONVERSATIONS_JSON, null)
                if (!legacyTurnsJson.isNullOrBlank() && dao.turnCount() == 0) {
                    runCatching {
                        val arr = JSONArray(legacyTurnsJson)
                        for (i in 0 until arr.length()) {
                            val obj = arr.optJSONObject(i) ?: continue
                            val role = obj.optString("role", "user")
                            val text = obj.optString("text", "").trim()
                            if (text.isEmpty()) continue
                            val ts = obj.optLong("timestamp", now)
                            dao.insertTurn(
                                ChatTurn(
                                    role = role,
                                    text = text.take(MAX_STORED_MESSAGE_CHARS),
                                    ts = ts,
                                    synced = false,
                                ),
                            )
                        }
                    }
                }
                prefs.edit()
                    .putBoolean(KEY_MIGRATED_TO_ROOM, true)
                    .remove(KEY_CONVERSATIONS_JSON)
                    .remove(KEY_LEARNED_KNOWLEDGE)
                    .apply()
                migrationChecked = true
            } catch (e: Exception) {
                Log.d(TAG, "Legacy memory migration skipped safely", e)
            }
        }
    }

    private fun sha256(s: String): String =
        MessageDigest.getInstance("SHA-256")
            .digest(s.toByteArray(StandardCharsets.UTF_8))
            .joinToString("") { "%02x".format(it) }

    fun shutdown() {
        scope.cancel()
    }

    companion object {
        private const val TAG = "JarvishMemoryHub"
        private const val PREF_NAME = "jarvish_google_grade_db"
        private const val KEY_BOSS_UID = "boss_uid"
        private const val KEY_CONVERSATIONS_JSON = "conversations_json"
        private const val KEY_LEARNED_KNOWLEDGE = "learned_knowledge_text"
        private const val KEY_MIGRATED_TO_ROOM = "migrated_to_room_v1"

        private const val MAX_STORED_TURNS = 500
        private const val RECENT_CONTEXT_TURNS = 6
        private const val MAX_CONTEXT_TURN_CHARS = 320
        private const val MAX_STORED_MESSAGE_CHARS = 2000
        private const val MAX_CORE_MEMORIES = 5
        private const val MAX_SCORED_MEMORIES = 10
        private const val MAX_SUMMARY_MEMORIES = 30
        private const val MAX_MEMORIES_BEFORE_PRUNE = 1500
        private const val PRUNE_BATCH_SIZE = 300
        private const val MILLIS_PER_DAY = 86_400_000.0

        private val MARKDOWN_SYMBOLS_REGEX = Regex("[*#_`]")
        private val TOKEN_SPLIT_REGEX = Regex("[^\\p{L}\\p{N}]+")
        private val WHITESPACE_REGEX = Regex("\\s+")

        private const val DEFAULT_LEARNED_KNOWLEDGE =
            "- Boss is the creator of JARVIS. Always give accurate, verified answers using live Google Search."
    }
}
