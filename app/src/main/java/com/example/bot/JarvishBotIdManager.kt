package com.example.bot

import android.content.Context
import android.content.SharedPreferences
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.util.Log
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import com.example.brain.JarvishKnowledgeBase
import com.example.neural.JarvishNeuralMesh
import com.example.neural.NeuronId
import com.example.server.JarvishMicroCluster
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext
import okhttp3.ConnectionPool
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserFactory
import java.io.File
import java.io.StringReader
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.security.SecureRandom
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.TimeUnit

data class BotSavedEntry(
    val id: String,
    val title: String,
    val summary: String,
    val source: String,
    val url: String,
    val topic: String,
    val fetchedAtMs: Long,
)

data class BotStatusSnapshot(
    val botId: String,
    val botName: String = "Jarvish Live Scout",
    val autoSyncEnabled: Boolean = true,
    val isSyncing: Boolean = false,
    val focusTopic: String = "",
    val lastSyncMs: Long = 0L,
    val totalSyncRuns: Long = 0L,
    val totalSavedItems: Long = 0L,
    val lastResultMessage: String = "Ready to gather live internet data",
    val lastError: String? = null,
    val recentEntries: List<BotSavedEntry> = emptyList(),
)

data class BotSyncReport(
    val success: Boolean,
    val addedEntries: Int,
    val addedChunks: Int,
    val message: String,
)

/**
 * Single, persistent autonomous internet Bot ID for Jarvish.
 *
 * Strictly guarantees ONE Bot ID (`BOT-JRV-XXXXXX`) per app installation:
 * - Periodically fetches real HTTPS data (Google News RSS India/HI, Wikipedia Featured/On-This-Day,
 *   Open-Meteo weather, and optional user focus topic) with zero API keys required.
 * - Persists every real item into the Room-backed semantic [JarvishKnowledgeBase] (SHA-256 deduplicated)
 *   AND a local JSON feed (`bot_saved_feed.json`) so the user can open/inspect saved items anytime.
 * - Runs reliably in the background via a single unique [WorkManager] periodic job (`15 min`, connected network).
 */
class JarvishBotIdManager(
    context: Context,
    private val knowledgeBase: JarvishKnowledgeBase,
    private val neuralMesh: JarvishNeuralMesh,
    private val microClusterProvider: () -> JarvishMicroCluster? = { null },
) {
    private val appContext = context.applicationContext
    private val prefs: SharedPreferences =
        appContext.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
    private val feedFile = File(appContext.filesDir, FEED_FILE_NAME)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val syncMutex = Mutex()
    private val fileLock = Any()

    private val client: OkHttpClient = OkHttpClient.Builder()
        .connectionPool(ConnectionPool(4, 5, TimeUnit.MINUTES))
        .connectTimeout(6, TimeUnit.SECONDS)
        .readTimeout(10, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    private val _state = MutableStateFlow(loadInitialSnapshot())
    val state: StateFlow<BotStatusSnapshot> = _state.asStateFlow()

    val botId: String
        get() = _state.value.botId

    /**
     * Ensures the single unique background sync worker is scheduled (if enabled) and kicks off
     * an initial real fetch if the bot has never synced or is stale (> 15 minutes).
     */
    fun initialize() {
        val snap = _state.value
        if (snap.autoSyncEnabled) {
            schedulePeriodicWorker()
            val ageMs = System.currentTimeMillis() - snap.lastSyncMs
            if (snap.lastSyncMs == 0L || ageMs >= STALE_STARTUP_SYNC_MS) {
                scope.launch {
                    if (hasActiveInternet()) {
                        syncNow(reason = "startup")
                    }
                }
            }
        }
    }

    fun setAutoSyncEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_AUTO_SYNC, enabled).apply()
        _state.value = _state.value.copy(
            autoSyncEnabled = enabled,
            lastResultMessage = if (enabled) "24×7 background sync enabled (every 15m online)" else "Background sync paused",
        )
        if (enabled) {
            schedulePeriodicWorker()
        } else {
            cancelPeriodicWorker()
        }
    }

    fun setFocusTopic(rawTopic: String): String {
        val clean = rawTopic.trim().take(64)
        prefs.edit().putString(KEY_FOCUS_TOPIC, clean).apply()
        _state.value = _state.value.copy(
            focusTopic = clean,
            lastResultMessage = if (clean.isNotEmpty()) "Focus topic saved: $clean" else "Default multi-source live sweep active",
        )
        return clean
    }

    fun clearSavedFeed() {
        synchronized(fileLock) {
            runCatching { if (feedFile.exists()) feedFile.delete() }
        }
        prefs.edit().putLong(KEY_TOTAL_SAVED, 0L).apply()
        _state.value = _state.value.copy(
            recentEntries = emptyList(),
            totalSavedItems = 0L,
            lastResultMessage = "Saved bot feed log cleared (Knowledge DB preserved)",
        )
    }

    fun syncNowAsync(reason: String = "manual") {
        scope.launch { syncNow(reason = reason) }
    }

    /**
     * Runs one real HTTPS fetch cycle across live sources, deduplicates, stores into
     * [JarvishKnowledgeBase] + `bot_saved_feed.json`, and updates live status.
     */
    suspend fun syncNow(reason: String = "manual"): BotSyncReport = withContext(Dispatchers.IO) {
        if (!syncMutex.tryLock()) {
            return@withContext BotSyncReport(
                success = true,
                addedEntries = 0,
                addedChunks = 0,
                message = "Bot sync already running",
            )
        }
        val startNs = System.nanoTime()
        try {
            if (!hasActiveInternet()) {
                val msg = "Offline — will sync automatically when internet returns"
                _state.value = _state.value.copy(isSyncing = false, lastError = msg)
                return@withContext BotSyncReport(false, 0, 0, msg)
            }

            _state.value = _state.value.copy(
                isSyncing = true,
                lastError = null,
                lastResultMessage = "Fetching live internet data...",
            )

            val focus = _state.value.focusTopic.trim()
            val fetched = mutableListOf<BotSavedEntry>()

            // 1. Real Google News RSS — India (Hindi)
            fetched += fetchGoogleNewsRss(
                url = "https://news.google.com/rss?hl=hi&gl=IN&ceid=IN:hi",
                source = "Google News (HI)",
                topic = "india_news",
                maxItems = 5,
            )

            // 2. Real Google News RSS — India (English Tech/World)
            fetched += fetchGoogleNewsRss(
                url = "https://news.google.com/rss?hl=en-IN&gl=IN&ceid=IN:en",
                source = "Google News (IN)",
                topic = "top_news",
                maxItems = 4,
            )

            // 3. Real User Focus Topic (if configured)
            if (focus.length >= 2) {
                val encoded = encodeParam(focus)
                fetched += fetchGoogleNewsRss(
                    url = "https://news.google.com/rss/search?q=$encoded&hl=en-IN&gl=IN&ceid=IN:en",
                    source = "Topic: $focus",
                    topic = focus.lowercase(Locale.ROOT),
                    maxItems = 4,
                )
                fetchWikipediaSummary(focus, lang = "en")?.let { fetched.add(it) }
            }

            // 4. Real Wikipedia Featured Article / On This Day (UTC)
            fetchWikipediaFeatured()?.let { fetched.add(it) }

            // 5. Real Open-Meteo Weather snapshot (New Delhi)
            fetchDelhiWeather()?.let { fetched.add(it) }

            val existing = loadEntriesFromDisk()
            val seenKeys = existing.map { entryDedupKey(it) }.toMutableSet()

            var addedEntries = 0
            var addedChunks = 0
            val newItems = mutableListOf<BotSavedEntry>()

            for (entry in fetched) {
                val dedupKey = entryDedupKey(entry)
                val kbText = buildString {
                    append(entry.title)
                    if (entry.summary.isNotBlank() && entry.summary != entry.title) {
                        append(": ")
                        append(entry.summary)
                    }
                    append(" (Source: ")
                    append(entry.source)
                    append(")")
                }
                val chunks = runCatching {
                    knowledgeBase.learnText(
                        topic = "bot_${entry.topic.take(24)}",
                        source = "bot:${_state.value.botId}:${entry.source}",
                        text = kbText,
                    )
                }.getOrDefault(0)
                addedChunks += chunks

                if (seenKeys.add(dedupKey)) {
                    newItems.add(entry)
                    addedEntries++
                }
            }

            val merged = (newItems + existing).take(MAX_SAVED_ENTRIES)
            saveEntriesToDisk(merged)

            val nowMs = System.currentTimeMillis()
            val runs = prefs.getLong(KEY_TOTAL_RUNS, 0L) + 1L
            val totalSaved = prefs.getLong(KEY_TOTAL_SAVED, 0L) + addedEntries
            val resultMsg = if (fetched.isEmpty()) {
                "No live items returned right now ($reason)"
            } else if (addedEntries > 0) {
                "Saved $addedEntries new items ($addedChunks KB chunks) from web"
            } else {
                "Up to date — checked ${fetched.size} live items"
            }

            prefs.edit()
                .putLong(KEY_LAST_SYNC_MS, nowMs)
                .putLong(KEY_TOTAL_RUNS, runs)
                .putLong(KEY_TOTAL_SAVED, totalSaved)
                .putString(KEY_LAST_MSG, resultMsg)
                .apply()

            _state.value = _state.value.copy(
                isSyncing = false,
                lastSyncMs = nowMs,
                totalSyncRuns = runs,
                totalSavedItems = totalSaved,
                lastResultMessage = resultMsg,
                lastError = null,
                recentEntries = merged,
            )

            val elapsedUs = ((System.nanoTime() - startNs) / 1_000L).coerceAtLeast(1L)
            val ok = fetched.isNotEmpty()
            neuralMesh.recordOutcome(NeuronId.KNOWLEDGE, "bot:$reason", ok, elapsedUs / 1_000L)
            microClusterProvider()?.recordActionJob("bot:sync", elapsedUs, ok)

            Log.i(TAG, "[${_state.value.botId}] Sync ($reason): $resultMsg in ${elapsedUs / 1_000L}ms")
            BotSyncReport(ok, addedEntries, addedChunks, resultMsg)
        } catch (t: Throwable) {
            val errMsg = t.message?.take(60) ?: "Sync failed"
            _state.value = _state.value.copy(isSyncing = false, lastError = errMsg)
            Log.w(TAG, "Bot sync failed", t)
            BotSyncReport(false, 0, 0, errMsg)
        } finally {
            syncMutex.unlock()
        }
    }

    fun formatStatusSummary(preferHindi: Boolean = true): String {
        val snap = _state.value
        val stateTxt = when {
            snap.isSyncing -> if (preferHindi) "abhi internet se data la raha hai" else "currently syncing"
            snap.autoSyncEnabled -> if (preferHindi) "active hai" else "active"
            else -> if (preferHindi) "paused hai" else "paused"
        }
        return if (preferHindi) {
            "Sir, aapka single bot ID ${snap.botId} ($stateTxt). Isne ab tak ${snap.totalSavedItems} real web items save kiye hain (${snap.recentEntries.size} recent list mein). Last status: ${snap.lastResultMessage}."
        } else {
            "Your single Bot ID ${snap.botId} is $stateTxt with ${snap.totalSavedItems} real web items saved. Latest status: ${snap.lastResultMessage}."
        }
    }

    fun schedulePeriodicWorker() {
        val constraints = Constraints.Builder()
            .setRequiredNetworkType(NetworkType.CONNECTED)
            .build()
        val request = PeriodicWorkRequestBuilder<JarvishBotSyncWorker>(15, TimeUnit.MINUTES)
            .setConstraints(constraints)
            .addTag(UNIQUE_WORK_NAME)
            .build()
        WorkManager.getInstance(appContext).enqueueUniquePeriodicWork(
            UNIQUE_WORK_NAME,
            ExistingPeriodicWorkPolicy.KEEP,
            request,
        )
    }

    private fun cancelPeriodicWorker() {
        WorkManager.getInstance(appContext).cancelUniqueWork(UNIQUE_WORK_NAME)
    }

    // ───────────── Real Zero-Key HTTPS Fetchers ─────────────

    private fun fetchGoogleNewsRss(
        url: String,
        source: String,
        topic: String,
        maxItems: Int,
    ): List<BotSavedEntry> {
        val xml = executeBoundedGet(url, accept = "application/rss+xml,application/xml,text/xml;q=0.9")
            ?: return emptyList()
        val head = xml.take(8192).lowercase(Locale.ROOT)
        if ("<!entity" in head) return emptyList()

        return runCatching {
            val factory = XmlPullParserFactory.newInstance().apply {
                isNamespaceAware = false
                runCatching { setFeature("http://xml.org/sax/features/external-general-entities", false) }
                runCatching { setFeature("http://xml.org/sax/features/external-parameter-entities", false) }
                runCatching { setFeature("http://apache.org/xml/features/disallow-doctype-decl", true) }
            }
            val parser = factory.newPullParser()
            parser.setInput(StringReader(xml))

            val out = mutableListOf<BotSavedEntry>()
            var inItem = false
            var currentTag = ""
            var title = ""
            var link = ""
            val now = System.currentTimeMillis()
            var event = parser.eventType

            while (event != XmlPullParser.END_DOCUMENT && out.size < maxItems) {
                when (event) {
                    XmlPullParser.START_TAG -> {
                        val name = parser.name.orEmpty().lowercase(Locale.ROOT)
                        if (name == "item") {
                            inItem = true
                            title = ""
                            link = ""
                        }
                        if (inItem) currentTag = name
                    }
                    XmlPullParser.TEXT -> {
                        if (inItem) {
                            when (currentTag) {
                                "title" -> title += parser.text.orEmpty()
                                "link" -> link += parser.text.orEmpty()
                            }
                        }
                    }
                    XmlPullParser.END_TAG -> {
                        val name = parser.name.orEmpty().lowercase(Locale.ROOT)
                        if (inItem && name == "item") {
                            val cleanTitle = cleanText(title)
                            val safeUrl = sanitizeHttpsUrl(link.trim())
                            if (cleanTitle.length >= 10) {
                                out.add(
                                    BotSavedEntry(
                                        id = "rss_${now}_${out.size}",
                                        title = cleanTitle.take(180),
                                        summary = cleanTitle.take(280),
                                        source = source,
                                        url = safeUrl,
                                        topic = topic,
                                        fetchedAtMs = now,
                                    ),
                                )
                            }
                            inItem = false
                        }
                        if (currentTag == name) currentTag = ""
                    }
                }
                event = parser.next()
            }
            out
        }.getOrDefault(emptyList())
    }

    private fun fetchWikipediaFeatured(): BotSavedEntry? {
        val cal = Calendar.getInstance(TimeZone.getTimeZone("UTC"))
        val yyyy = cal.get(Calendar.YEAR)
        val mm = String.format(Locale.US, "%02d", cal.get(Calendar.MONTH) + 1)
        val dd = String.format(Locale.US, "%02d", cal.get(Calendar.DAY_OF_MONTH))
        val url = "https://en.wikipedia.org/api/rest_v1/feed/featured/$yyyy/$mm/$dd"
        val body = executeBoundedGet(url) ?: return null
        return runCatching {
            val json = JSONObject(body)
            val tfa = json.optJSONObject("tfa") ?: return null
            val titles = tfa.optJSONObject("titles")
            val title = cleanText(titles?.optString("normalized").orEmpty().ifBlank { tfa.optString("title") })
            val extract = cleanText(tfa.optString("extract"))
            val pageUrl = tfa.optJSONObject("content_urls")
                ?.optJSONObject("mobile")
                ?.optString("page")
                .orEmpty()
            if (title.length < 3 || extract.length < 25) return null
            BotSavedEntry(
                id = "wiki_tfa_${yyyy}${mm}${dd}",
                title = title.take(160),
                summary = extract.take(360),
                source = "Wikipedia Featured",
                url = sanitizeHttpsUrl(pageUrl),
                topic = "knowledge",
                fetchedAtMs = System.currentTimeMillis(),
            )
        }.getOrNull()
    }

    private fun fetchWikipediaSummary(topic: String, lang: String): BotSavedEntry? {
        val encoded = URLEncoder.encode(topic.trim().replace(' ', '_'), StandardCharsets.UTF_8.name())
            .replace("+", "%20")
        val url = "https://$lang.wikipedia.org/api/rest_v1/page/summary/$encoded"
        val body = executeBoundedGet(url) ?: return null
        return runCatching {
            val json = JSONObject(body)
            if (json.optString("type").equals("disambiguation", ignoreCase = true)) return null
            val title = cleanText(json.optString("title"))
            val extract = cleanText(json.optString("extract"))
            val pageUrl = json.optJSONObject("content_urls")
                ?.optJSONObject("mobile")
                ?.optString("page")
                .orEmpty()
            if (title.length < 2 || extract.length < 20) return null
            BotSavedEntry(
                id = "wiki_topic_${System.currentTimeMillis()}",
                title = title.take(160),
                summary = extract.take(360),
                source = "Wikipedia (${lang.uppercase(Locale.ROOT)})",
                url = sanitizeHttpsUrl(pageUrl),
                topic = topic.lowercase(Locale.ROOT),
                fetchedAtMs = System.currentTimeMillis(),
            )
        }.getOrNull()
    }

    private fun fetchDelhiWeather(): BotSavedEntry? {
        val url = "https://api.open-meteo.com/v1/forecast?latitude=28.6139&longitude=77.2090&current=temperature_2m,relative_humidity_2m,wind_speed_10m&timezone=auto"
        val body = executeBoundedGet(url) ?: return null
        return runCatching {
            val current = JSONObject(body).optJSONObject("current") ?: return null
            val temp = current.optDouble("temperature_2m", Double.NaN)
            val humidity = current.optInt("relative_humidity_2m", -1)
            val wind = current.optDouble("wind_speed_10m", Double.NaN)
            if (!temp.isFinite()) return null
            val stamp = SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date())
            val summary = buildString {
                append("New Delhi live weather ($stamp): ${String.format(Locale.US, "%.1f", temp)}°C")
                if (humidity in 0..100) append(", humidity $humidity%")
                if (wind.isFinite()) append(", wind ${String.format(Locale.US, "%.1f", wind)} km/h")
            }
            BotSavedEntry(
                id = "weather_delhi_${stamp}",
                title = "Delhi Live Weather · ${String.format(Locale.US, "%.1f", temp)}°C",
                summary = summary,
                source = "Open-Meteo",
                url = "https://open-meteo.com/",
                topic = "weather",
                fetchedAtMs = System.currentTimeMillis(),
            )
        }.getOrNull()
    }

    private fun executeBoundedGet(
        url: String,
        accept: String = "application/json",
    ): String? = runCatching {
        val request = Request.Builder()
            .url(url)
            .header("User-Agent", "JarvishLiveScoutBot/1.0 (Android; ${_state.value.botId})")
            .header("Accept", accept)
            .build()
        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) return null
            val body = response.body ?: return null
            val bytes = body.source().use { source ->
                source.request(MAX_RESPONSE_BYTES + 1)
                val size = minOf(source.buffer.size, MAX_RESPONSE_BYTES)
                source.buffer.readByteArray(size)
            }
            String(bytes, StandardCharsets.UTF_8)
        }
    }.getOrNull()

    private fun hasActiveInternet(): Boolean = runCatching {
        val cm = appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            ?: return false
        val network = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(network) ?: return false
        caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
    }.getOrDefault(false)

    // ───────────── Persistence Helpers ─────────────

    private fun loadInitialSnapshot(): BotStatusSnapshot {
        val id = loadOrCreateSingleBotId()
        return BotStatusSnapshot(
            botId = id,
            autoSyncEnabled = prefs.getBoolean(KEY_AUTO_SYNC, true),
            focusTopic = prefs.getString(KEY_FOCUS_TOPIC, "").orEmpty(),
            lastSyncMs = prefs.getLong(KEY_LAST_SYNC_MS, 0L),
            totalSyncRuns = prefs.getLong(KEY_TOTAL_RUNS, 0L),
            totalSavedItems = prefs.getLong(KEY_TOTAL_SAVED, 0L),
            lastResultMessage = prefs.getString(KEY_LAST_MSG, "Ready to gather live internet data")
                .orEmpty(),
            recentEntries = loadEntriesFromDisk(),
        )
    }

    private fun loadOrCreateSingleBotId(): String {
        val existing = prefs.getString(KEY_BOT_ID, null)?.trim()
        if (!existing.isNullOrBlank()) return existing
        val bytes = ByteArray(3)
        SecureRandom().nextBytes(bytes)
        val hex = bytes.joinToString("") { "%02X".format(it) }
        val created = "BOT-JRV-$hex"
        prefs.edit().putString(KEY_BOT_ID, created).apply()
        return created
    }

    private fun loadEntriesFromDisk(): List<BotSavedEntry> = synchronized(fileLock) {
        if (!feedFile.exists()) return emptyList()
        runCatching {
            val arr = JSONArray(feedFile.readText(StandardCharsets.UTF_8))
            buildList {
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    add(
                        BotSavedEntry(
                            id = o.optString("id"),
                            title = o.optString("title"),
                            summary = o.optString("summary"),
                            source = o.optString("source"),
                            url = sanitizeHttpsUrl(o.optString("url")),
                            topic = o.optString("topic"),
                            fetchedAtMs = o.optLong("fetchedAtMs"),
                        ),
                    )
                }
            }
        }.getOrDefault(emptyList())
    }

    private fun saveEntriesToDisk(entries: List<BotSavedEntry>) = synchronized(fileLock) {
        runCatching {
            val arr = JSONArray()
            entries.forEach { e ->
                arr.put(
                    JSONObject()
                        .put("id", e.id)
                        .put("title", e.title)
                        .put("summary", e.summary)
                        .put("source", e.source)
                        .put("url", e.url)
                        .put("topic", e.topic)
                        .put("fetchedAtMs", e.fetchedAtMs),
                )
            }
            feedFile.writeText(arr.toString(), StandardCharsets.UTF_8)
        }
    }

    private fun entryDedupKey(entry: BotSavedEntry): String =
        entry.title.trim().lowercase(Locale.ROOT).take(80)

    private fun cleanText(raw: String): String =
        raw.replace(HTML_TAG_REGEX, " ")
            .replace(MULTI_SPACE_REGEX, " ")
            .trim()

    private fun sanitizeHttpsUrl(raw: String): String {
        val trimmed = raw.trim()
        return if (trimmed.startsWith("https://", ignoreCase = true)) trimmed else ""
    }

    private fun encodeParam(value: String): String =
        URLEncoder.encode(value.trim(), StandardCharsets.UTF_8.name())

    companion object {
        private const val TAG = "JarvishBotId"
        private const val PREF_NAME = "jarvish_bot_id"
        private const val KEY_BOT_ID = "single_bot_id"
        private const val KEY_AUTO_SYNC = "auto_sync_enabled"
        private const val KEY_FOCUS_TOPIC = "focus_topic"
        private const val KEY_LAST_SYNC_MS = "last_sync_ms"
        private const val KEY_TOTAL_RUNS = "total_runs"
        private const val KEY_TOTAL_SAVED = "total_saved"
        private const val KEY_LAST_MSG = "last_result_msg"
        private const val FEED_FILE_NAME = "bot_saved_feed.json"
        private const val MAX_SAVED_ENTRIES = 40
        private const val MAX_RESPONSE_BYTES = 1_200_000L
        private const val STALE_STARTUP_SYNC_MS = 15L * 60L * 1_000L
        const val UNIQUE_WORK_NAME = "jarvish_single_bot_sync"

        private val HTML_TAG_REGEX = Regex("<[^>]+>")
        private val MULTI_SPACE_REGEX = Regex("\\s+")
    }
}
