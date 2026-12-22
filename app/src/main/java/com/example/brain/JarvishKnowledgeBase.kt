package com.example.brain

import android.content.Context
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.nio.ByteBuffer
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import kotlin.math.sqrt

/**
 * Local Room-backed semantic Knowledge Base (RAG store) for JARVIS.
 *
 * Uses zero hardcoded API keys and zero deprecated SDKs:
 * - Chunks text with smart sentence/newline overlap (`size = 800`, `overlap = 100`).
 * - Deduplicates every chunk via unique SHA-256 hash index in `jarvish_knowledge.db`.
 * - Embeds text into L2-normalized 256-dim multilingual float vectors using fast signed
 *   feature hashing over Unicode word unigrams, bigrams, and character 3-4 grams (works
 *   offline across Hindi, Hinglish, and English). An optional [embeddingProvider] can be
 *   supplied later to plug in a dense cloud embedding endpoint without changing callers.
 * - Safely ingests `http`/`https` web pages via [learnUrl] with capped body size.
 */
class JarvishKnowledgeBase(
    context: Context,
    private val embeddingProvider: (suspend (String) -> FloatArray?)? = null,
) {
    private val dao = KnowledgeDb.getInstance(context.applicationContext).dao()
    private val cacheMutex = Mutex()
    private var cache: List<Pair<KnowledgeChunk, FloatArray>>? = null

    val topicsFlow: Flow<List<String>> = dao.observeTopics()
    val countFlow: Flow<Int> = dao.observeCount()

    suspend fun learnText(
        topic: String,
        source: String,
        text: String,
    ): Int = withContext(Dispatchers.IO) {
        val cleanTopic = topic.lowercase().trim().ifBlank { "general" }
        var added = 0
        for (piece in chunk(text)) {
            val hash = sha256(piece)
            val vec = embed(piece) ?: continue
            val rowId = dao.insert(
                KnowledgeChunk(
                    topic = cleanTopic,
                    source = source.trim().take(240),
                    text = piece,
                    hash = hash,
                    embedding = toBytes(vec),
                    createdAt = System.currentTimeMillis(),
                ),
            )
            if (rowId != -1L) added++
        }
        if (added > 0) {
            cacheMutex.withLock { cache = null }
        }
        added
    }

    suspend fun learnUrl(
        topic: String,
        url: String,
    ): Int = withContext(Dispatchers.IO) {
        val safeUri = runCatching { URI(url.trim()) }.getOrNull() ?: return@withContext 0
        val scheme = safeUri.scheme?.lowercase()
        if (scheme != "http" && scheme != "https") {
            Log.w(TAG, "Refused non-http(s) URL scheme for knowledge ingestion")
            return@withContext 0
        }

        var conn: HttpURLConnection? = null
        val html = try {
            conn = (URL(safeUri.toString()).openConnection() as HttpURLConnection).apply {
                connectTimeout = 10_000
                readTimeout = 15_000
                instanceFollowRedirects = true
                setRequestProperty("User-Agent", "JarvishApp/1.0")
            }
            if (conn.responseCode !in 200..299) {
                return@withContext 0
            }
            readBoundedUtf8(conn, MAX_HTML_BYTES)
        } catch (e: Exception) {
            Log.w(TAG, "Failed to fetch URL for knowledge base", e)
            return@withContext 0
        } finally {
            runCatching { conn?.disconnect() }
        }

        val clean = html
            .replace(SCRIPT_STYLE_REGEX, " ")
            .replace(HTML_TAG_REGEX, " ")
            .replace(HTML_ENTITY_REGEX, " ")
            .replace(WHITESPACE_REGEX, " ")
            .trim()

        if (clean.length <= MIN_CHUNK_CHARS) return@withContext 0
        learnText(topic = topic, source = "url:${safeUri}", text = clean)
    }

    suspend fun recall(
        query: String,
        topK: Int = DEFAULT_TOP_K,
        minScore: Float = if (embeddingProvider != null) DENSE_MIN_SCORE else HASHED_MIN_SCORE,
    ): List<String> = withContext(Dispatchers.IO) {
        val trimmedQuery = query.trim()
        if (trimmedQuery.isEmpty()) return@withContext emptyList()
        val queryVec = embed(trimmedQuery) ?: return@withContext emptyList()

        val data = cacheMutex.withLock {
            cache ?: dao.load(MAX_CACHED_CHUNKS)
                .map { chunk -> chunk to fromBytes(chunk.embedding) }
                .also { cache = it }
        }
        if (data.isEmpty()) return@withContext emptyList()

        data.asSequence()
            .map { (chunk, vec) -> chunk to dot(queryVec, vec) }
            .filter { it.second >= minScore }
            .sortedByDescending { it.second }
            .take(topK.coerceIn(1, 20))
            .map { "[${it.first.topic}] ${it.first.text}" }
            .toList()
    }

    suspend fun topics(): List<String> = withContext(Dispatchers.IO) { dao.topics() }

    suspend fun size(): Int = withContext(Dispatchers.IO) { dao.count() }

    suspend fun forgetTopic(topic: String) = withContext(Dispatchers.IO) {
        val cleanTopic = topic.lowercase().trim()
        if (cleanTopic.isEmpty()) return@withContext
        dao.deleteTopic(cleanTopic)
        cacheMutex.withLock { cache = null }
    }

    private suspend fun embed(text: String): FloatArray? {
        val custom = embeddingProvider
        if (custom != null) {
            val external = runCatching { custom(text) }.getOrNull()
            if (external != null && external.isNotEmpty()) {
                return normalize(external)
            }
        }
        return localHashedEmbedding(text)
    }

    /**
     * Multilingual deterministic L2-normalized feature-hashing vector (256 dims).
     * Captures word unigrams, word bigrams, and character 3-4 grams for Hindi, Hinglish,
     * and English without network calls or API keys.
     */
    private fun localHashedEmbedding(text: String): FloatArray? {
        val words = text.lowercase()
            .split(TOKEN_SPLIT_REGEX)
            .filter { it.length >= 2 }
        if (words.isEmpty()) return null

        val vec = FloatArray(LOCAL_EMBEDDING_DIM)
        for (i in words.indices) {
            val w = words[i]
            addFeature(vec, "u:$w", 2.0f)
            if (i + 1 < words.size) {
                addFeature(vec, "b:${w}_${words[i + 1]}", 1.5f)
            }
            if (w.length >= 3) {
                val capped = w.take(24)
                for (j in 0..capped.length - 3) {
                    addFeature(vec, "c3:${capped.substring(j, j + 3)}", 0.55f)
                }
                if (capped.length >= 4) {
                    for (j in 0..capped.length - 4) {
                        addFeature(vec, "c4:${capped.substring(j, j + 4)}", 0.65f)
                    }
                }
            }
        }
        return normalize(vec)
    }

    private fun addFeature(vec: FloatArray, feature: String, weight: Float) {
        val h = fnv1a32(feature)
        val idx = (h and 0x7FFF_FFFF) % vec.size
        val sign = if ((h and 1) == 0) 1f else -1f
        vec[idx] += sign * weight
    }

    private fun fnv1a32(s: String): Int {
        var hash = -0x7ee3623b // 0x811c9dc5
        for (i in s.indices) {
            hash = hash xor s[i].code
            hash *= 0x01000193
        }
        return hash
    }

    private fun chunk(
        text: String,
        size: Int = DEFAULT_CHUNK_SIZE,
        overlap: Int = DEFAULT_CHUNK_OVERLAP,
    ): List<String> {
        val t = text.trim()
        if (t.length <= size) {
            return if (t.length > MIN_CHUNK_CHARS) listOf(t) else emptyList()
        }
        val out = mutableListOf<String>()
        var start = 0
        while (start < t.length) {
            var end = (start + size).coerceAtMost(t.length)
            if (end < t.length) {
                val brk = t.lastIndexOfAny(charArrayOf('\n', '.', ';', '।'), end)
                    .takeIf { it > start + size / 2 }
                if (brk != null) end = brk + 1
            }
            val piece = t.substring(start, end).trim()
            if (piece.length > MIN_CHUNK_CHARS) out.add(piece)
            if (end >= t.length) break
            start = (end - overlap).coerceAtLeast(start + 1)
        }
        return out
    }

    private fun readBoundedUtf8(conn: HttpURLConnection, maxBytes: Int): String {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(8 * 1024)
        conn.inputStream.use { input ->
            var total = 0
            while (total < maxBytes) {
                val read = input.read(buf, 0, minOf(buf.size, maxBytes - total))
                if (read <= 0) break
                out.write(buf, 0, read)
                total += read
            }
        }
        return out.toString(StandardCharsets.UTF_8.name())
    }

    private fun normalize(v: FloatArray): FloatArray {
        var sumSq = 0f
        for (x in v) sumSq += x * x
        val norm = sqrt(sumSq).takeIf { it > 0f } ?: 1f
        return FloatArray(v.size) { v[it] / norm }
    }

    private fun dot(a: FloatArray, b: FloatArray): Float {
        if (a.size != b.size) return 0f
        var sum = 0f
        for (i in a.indices) sum += a[i] * b[i]
        return sum
    }

    private fun toBytes(v: FloatArray): ByteArray =
        ByteBuffer.allocate(v.size * 4).also { bb -> v.forEach { bb.putFloat(it) } }.array()

    private fun fromBytes(b: ByteArray): FloatArray {
        val bb = ByteBuffer.wrap(b)
        return FloatArray(b.size / 4) { bb.getFloat() }
    }

    private fun sha256(s: String): String =
        MessageDigest.getInstance("SHA-256")
            .digest(s.toByteArray(StandardCharsets.UTF_8))
            .joinToString("") { "%02x".format(it) }

    companion object {
        private const val TAG = "JarvishKnowledgeBase"
        private const val MAX_CACHED_CHUNKS = 15_000
        private const val MAX_HTML_BYTES = 1_500_000
        private const val LOCAL_EMBEDDING_DIM = 256
        private const val DEFAULT_CHUNK_SIZE = 800
        private const val DEFAULT_CHUNK_OVERLAP = 100
        private const val MIN_CHUNK_CHARS = 20
        private const val DEFAULT_TOP_K = 5
        private const val DENSE_MIN_SCORE = 0.55f
        private const val HASHED_MIN_SCORE = 0.18f

        private val SCRIPT_STYLE_REGEX = Regex("(?is)<(script|style)[^>]*>.*?</\\1>")
        private val HTML_TAG_REGEX = Regex("<[^>]+>")
        private val HTML_ENTITY_REGEX = Regex("&(nbsp|amp|quot|lt|gt|#39);")
        private val WHITESPACE_REGEX = Regex("\\s+")
        private val TOKEN_SPLIT_REGEX = Regex("[^\\p{L}\\p{N}]+")
    }
}
