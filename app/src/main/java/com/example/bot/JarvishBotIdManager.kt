package com.example.bot

import android.content.Context
import android.content.SharedPreferences
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.util.Log
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import com.example.ai.JarvishDataEngine
import com.example.brain.JarvishKnowledgeBase
import com.example.neural.JarvishNeuralMesh
import com.example.neural.NeuronId
import com.example.server.JarvishMicroCluster
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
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
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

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
    val botName: String = "Jarvish Bot-Server",
    val autoSyncEnabled: Boolean = true,
    val isSyncing: Boolean = false,
    val isOnline: Boolean = false,
    val isServerLoopRunning: Boolean = false,
    val focusTopic: String = "",
    val lastSyncMs: Long = 0L,
    val totalSyncRuns: Long = 0L,
    val totalSavedItems: Long = 0L,
    val requestsServed: Long = 0L,
    val cacheServedCount: Long = 0L,
    val webServedCount: Long = 0L,
    val avgLatencyUs: Long = 0L,
    val lastServedQuery: String = "",
    val lastResultMessage: String = "Auto-server standing by",
    val lastError: String? = null,
    val recentEntries: List<BotSavedEntry> = emptyList(),
)

data class BotSyncReport(
    val success: Boolean,
    val addedEntries: Int,
    val addedChunks: Int,
    val message: String,
)

data class BotServeResult(
    val text: String,
    val source: String,
    val emotion: String,
    val servedFromCache: Boolean,
    val isOffline: Boolean,
    val latencyUs: Long,
)

/**
 * Single persistent, always-on autonomous **Bot-Server** (`BOT-JRV-XXXXXX`) for Jarvish.
 *
 * Strictly guarantees ONE Bot ID per app installation and operates automatically like a server:
 * 1. **Auto-serving queries** ([serveQuery]): checks microsecond RAM cache -> saved local Knowledge DB ->
 *    live HTTPS internet (`JarvishDataEngine`), and automatically saves every newly fetched answer back
 *    into the local DB & RAM cache so future replies resolve offline in microseconds.
 * 2. **Automatic network-reconnect sync**: watches [ConnectivityManager.NetworkCallback] and triggers
 *    an immediate refresh the moment internet comes back online.
 * 3. **Continuous heartbeat loop**: runs a gentle automatic refresh every 3 minutes while the app is
 *    alive, backed by a single unique 15-minute [WorkManager] job when the app is closed.
 */
class JarvishBotIdManager(
    context: Context,
    private val knowledgeBase: JarvishKnowledgeBase,
    private val neuralMesh: JarvishNeuralMesh,
    private val microClusterProvider: () -> JarvishMicroCluster? = { null },
    private val dataEngineProvider: () -> JarvishDataEngine? = { null },
) {
    private val appContext = context.applicationContext
    private val prefs: SharedPreferences =
        appContext.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
    private val feedFile = File(appContext.filesDir, FEED_FILE_NAME)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val syncMutex = Mutex()
    private val fileLock = Any()
    private val initialized = AtomicBoolean(false)
    private val networkCallbackRegistered = AtomicBoolean(false)

    private var heartbeatJob: Job? = null

    private val requestsServed = AtomicLong(prefs.getLong(KEY_REQUESTS_SERVED, 0L))
    private val cacheServed = AtomicLong(prefs.getLong(KEY_CACHE_SERVED, 0L))
    private val webServed = AtomicLong(prefs.getLong(KEY_WEB_SERVED, 0L))
    private val avgLatencyUs = AtomicLong(0L)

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

    private val networkCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            _state.value = _state.value.copy(isOnline = true, lastError = null)
            val snap = _state.value
            if (snap.autoSyncEnabled && !snap.isSyncing) {
                val ageMs = System.currentTimeMillis() - snap.lastSyncMs
                if (snap.lastSyncMs == 0L || ageMs >= RECONNECT_SYNC_COOLDOWN_MS) {
                    scope.launch { syncNow(reason = "network_up") }
                }
            }
        }

        override fun onLost(network: Network) {
            _state.value = _state.value.copy(isOnline = hasActiveInternet())
        }
    }

    /**
     * Automatically starts the Bot-Server: registers network auto-wake, schedules the unique
     * 15-minute WorkManager job, starts the 3-minute in-app heartbeat, and runs an initial sync.
     */
    fun initialize() {
        if (!initialized.compareAndSet(false, true)) return
        _state.value = _state.value.copy(isOnline = hasActiveInternet())
        registerNetworkWatcher()

        if (_state.value.autoSyncEnabled) {
            schedulePeriodicWorker()
            startServerHeartbeatLoop()
            val ageMs = System.currentTimeMillis() - _state.value.lastSyncMs
            if (_state.value.lastSyncMs == 0L || ageMs >= RECONNECT_SYNC_COOLDOWN_MS) {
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
            lastResultMessage = if (enabled) {
                "Bot-Server ON · auto-serving & syncing (3m live / 15m bg)"
            } else {
                "Bot-Server paused (manual Fetch still works)"
            },
        )
        if (enabled) {
            schedulePeriodicWorker()
            startServerHeartbeatLoop()
            if (hasActiveInternet()) {
                syncNowAsync(reason = "resume")
            }
        } else {
            stopServerHeartbeatLoop()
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
            lastResultMessage = "Saved feed log cleared (Knowledge DB preserved)",
        )
    }

    fun syncNowAsync(reason: String = "manual") {
        scope.launch { syncNow(reason = reason) }
    }

    /**
     * Serves a live Jarvish user/API query using this single Bot ID as an automatic server:
     *  1. RAM µCache hit (tens of µs)
     *  2. Saved local Knowledge DB hit (sub-ms to few ms, works offline!)
     *  3. Live HTTPS fetch via [JarvishDataEngine] -> automatically saved to DB, feed log & µCache
     */
    suspend fun serveQuery(
        rawQuery: String,
        preferHindi: Boolean = true,
        isVoiceMode: Boolean = false,
    ): BotServeResult = withContext(Dispatchers.IO) {
        val query = rawQuery.trim()
        val startNs = System.nanoTime()
        val volatile = isVolatileQuery(query)

        // 1. Microsecond RAM cache
        if (!volatile) {
            microClusterProvider()?.tryCacheLookup(query)?.let { hit ->
                val elapsedUs = ((System.nanoTime() - startNs) / 1_000L).coerceAtLeast(1L)
                recordServeMetrics(query, elapsedUs, fromCache = true)
                return@withContext BotServeResult(
                    text = hit.text,
                    source = "bot_cache:${hit.source}",
                    emotion = hit.emotion,
                    servedFromCache = true,
                    isOffline = false,
                    latencyUs = elapsedUs,
                )
            }
        }

        // 2. Saved local Knowledge DB (offline-capable RAG store populated by this Bot)
        if (!volatile && query.length >= 4) {
            val kbHits = runCatching {
                knowledgeBase.recall(query, topK = 1, minScore = BOT_DB_MIN_SCORE)
            }.getOrDefault(emptyList())
            val best = kbHits.firstOrNull()?.trim().orEmpty()
            if (best.length >= 24) {
                val cleanedBest = best.replace(TOPIC_PREFIX_REGEX, "").trim()
                val reply = if (preferHindi) {
                    "Sir, mere bot server database ke mutabik: $cleanedBest"
                } else {
                    cleanedBest
                }
                val elapsedUs = ((System.nanoTime() - startNs) / 1_000L).coerceAtLeast(1L)
                microClusterProvider()?.putCache(query, reply, "bot_db", "NEUTRAL")
                recordServeMetrics(query, elapsedUs, fromCache = true)
                neuralMesh.recordOutcome(NeuronId.MEMORY, "bot:serve_db", true, elapsedUs / 1_000L)
                return@withContext BotServeResult(
                    text = reply,
                    source = "bot_db",
                    emotion = "NEUTRAL",
                    servedFromCache = true,
                    isOffline = false,
                    latencyUs = elapsedUs,
                )
            }
        }

        // 3. Live internet fetch via DataEngine -> auto-save back into Bot DB & feed log!
        val engine = dataEngineProvider()
        val dataRes = if (engine != null) {
            runCatching {
                engine.query(rawQuery = query, preferHindi = preferHindi, isVoiceMode = isVoiceMode)
            }.getOrNull()
        } else {
            null
        }

        val elapsedUs = ((System.nanoTime() - startNs) / 1_000L).coerceAtLeast(1L)
        if (dataRes != null && dataRes.text.isNotBlank()) {
            val learned = !dataRes.isOffline && dataRes.source != "none" && !volatile
            if (learned) {
                microClusterProvider()?.putCache(query, dataRes.text, dataRes.source, dataRes.emotion)
                saveQueryAnswerAsync(query = query, answer = dataRes.text, source = dataRes.source)
            }
            recordServeMetrics(query, elapsedUs, fromCache = false)
            neuralMesh.recordOutcome(NeuronId.KNOWLEDGE, "bot:serve_web", !dataRes.isOffline, elapsedUs / 1_000L)
            return@withContext BotServeResult(
                text = dataRes.text,
                source = "bot_web:${dataRes.source}",
                emotion = dataRes.emotion,
                servedFromCache = false,
                isOffline = dataRes.isOffline,
                latencyUs = elapsedUs,
            )
        }

        val fallback = if (preferHindi) {
            "Sir, abhi internet ya bot database mein is sawal ka data nahi mila. Ek second baad dubara puchiye."
        } else {
            "Couldn't retrieve an answer from the bot server or web right now, Sir."
        }
        recordServeMetrics(query, elapsedUs, fromCache = false)
        BotServeResult(
            text = fallback,
            source = "bot_miss",
            emotion = "CARING",
            servedFromCache = false,
            isOffline = !hasActiveInternet(),
            latencyUs = elapsedUs,
        )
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
                message = "Bot-Server sync already running",
            )
        }
        val startNs = System.nanoTime()
        try {
            val online = hasActiveInternet()
            if (!online) {
                val msg = "Offline — auto-sync will fire the instant internet returns"
                _state.value = _state.value.copy(isOnline = false, isSyncing = false, lastError = msg)
                return@withContext BotSyncReport(false, 0, 0, msg)
            }

            _state.value = _state.value.copy(
                isOnline = true,
                isSyncing = true,
                lastError = null,
                lastResultMessage = "Auto-fetching live web data ($reason)...",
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

            // 4. Real Wikipedia Featured Article (UTC)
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
                "Checked live web ($reason) — no new data returned"
            } else if (addedEntries > 0) {
                "Auto-saved $addedEntries new items ($addedChunks KB chunks)"
            } else {
                "Live & current — verified ${fetched.size} web items"
            }

            prefs.edit()
                .putLong(KEY_LAST_SYNC_MS, nowMs)
                .putLong(KEY_TOTAL_RUNS, runs)
                .putLong(KEY_TOTAL_SAVED, totalSaved)
                .putString(KEY_LAST_MSG, resultMsg)
                .apply()

            _state.value = _state.value.copy(
                isSyncing = false,
                isOnline = true,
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
            snap.isSyncing -> if (preferHindi) "abhi live internet se sync kar raha hai" else "currently syncing"
            snap.autoSyncEnabled -> if (preferHindi) "automatic server mode mein active hai" else "active in auto-server mode"
            else -> if (preferHindi) "paused hai" else "paused"
        }
        return if (preferHindi) {
            "Sir, aapka single Bot-Server ${snap.botId} ($stateTxt). Isne ${snap.requestsServed} queries serve ki hain (${snap.cacheServedCount} fast cache/DB, ${snap.webServedCount} live web), avg ${snap.avgLatencyUs} µs, aur ${snap.totalSavedItems} real items auto-save kiye hain."
        } else {
            "Your single Bot-Server ${snap.botId} is $stateTxt: ${snap.requestsServed} queries served (${snap.cacheServedCount} cache/DB, ${snap.webServedCount} live web), avg ${snap.avgLatencyUs} µs, ${snap.totalSavedItems} saved items."
        }
    }

    fun schedulePeriodicWorker() {
        runCatching {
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
    }

    private fun cancelPeriodicWorker() {
        runCatching {
            WorkManager.getInstance(appContext).cancelUniqueWork(UNIQUE_WORK_NAME)
        }
    }

    private fun startServerHeartbeatLoop() {
        if (heartbeatJob?.isActive == true) return
        heartbeatJob = scope.launch {
            _state.value = _state.value.copy(isServerLoopRunning = true)
            try {
                while (isActive && _state.value.autoSyncEnabled) {
                    delay(HEARTBEAT_INTERVAL_MS)
                    if (!_state.value.autoSyncEnabled) break
                    if (hasActiveInternet() && !_state.value.isSyncing) {
                        syncNow(reason = "auto_heartbeat")
                    } else {
                        _state.value = _state.value.copy(isOnline = hasActiveInternet())
                    }
                }
            } finally {
                _state.value = _state.value.copy(isServerLoopRunning = false)
            }
        }
    }

    private fun stopServerHeartbeatLoop() {
        heartbeatJob?.cancel()
        heartbeatJob = null
        _state.value = _state.value.copy(isServerLoopRunning = false)
    }

    private fun registerNetworkWatcher() {
        if (!networkCallbackRegistered.compareAndSet(false, true)) return
        runCatching {
            val cm = appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
                ?: return
            val request = NetworkRequest.Builder()
                .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                .build()
            cm.registerNetworkCallback(request, networkCallback)
        }.onFailure {
            networkCallbackRegistered.set(false)
            Log.w(TAG, "Unable to register network watcher for Bot-Server", it)
        }
    }

    private fun saveQueryAnswerAsync(query: String, answer: String, source: String) {
        scope.launch {
            val cleanQuery = query.trim().take(120)
            val cleanAnswer = answer.trim().take(480)
            if (cleanQuery.length < 3 || cleanAnswer.length < 20) return@launch

            runCatching {
                knowledgeBase.learnText(
                    topic = "bot_learned",
                    source = "bot:${_state.value.botId}:$source",
                    text = "$cleanQuery: $cleanAnswer",
                )
            }

            val entry = BotSavedEntry(
                id = "learned_${System.currentTimeMillis()}",
                title = cleanQuery,
                summary = cleanAnswer,
                source = "Auto-Learned · $source",
                url = "",
                topic = "learned",
                fetchedAtMs = System.currentTimeMillis(),
            )
            val existing = loadEntriesFromDisk()
            val dedupKey = entryDedupKey(entry)
            if (existing.any { entryDedupKey(it) == dedupKey }) return@launch
            val merged = (listOf(entry) + existing).take(MAX_SAVED_ENTRIES)
            saveEntriesToDisk(merged)
            val totalSaved = prefs.getLong(KEY_TOTAL_SAVED, 0L) + 1L
            prefs.edit().putLong(KEY_TOTAL_SAVED, totalSaved).apply()
            _state.value = _state.value.copy(
                recentEntries = merged,
                totalSavedItems = totalSaved,
            )
        }
    }

    private fun recordServeMetrics(query: String, elapsedUs: Long, fromCache: Boolean) {
        val total = requestsServed.incrementAndGet()
        val cached = if (fromCache) cacheServed.incrementAndGet() else cacheServed.get()
        val web = if (!fromCache) webServed.incrementAndGet() else webServed.get()
        val prevAvg = avgLatencyUs.get()
        val nextAvg = if (prevAvg <= 0L) elapsedUs else ((prevAvg * 7L) + elapsedUs) / 8L
        avgLatencyUs.set(nextAvg.coerceAtLeast(1L))
        prefs.edit()
            .putLong(KEY_REQUESTS_SERVED, total)
            .putLong(KEY_CACHE_SERVED, cached)
            .putLong(KEY_WEB_SERVED, web)
            .apply()
        _state.value = _state.value.copy(
            requestsServed = total,
            cacheServedCount = cached,
            webServedCount = web,
            avgLatencyUs = nextAvg.coerceAtLeast(1L),
            lastServedQuery = query.take(48),
        )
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
            .header("User-Agent", "JarvishBotServer/1.0 (Android; ${_state.value.botId})")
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
        caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
    }.getOrDefault(false)

    // ───────────── Persistence Helpers ─────────────

    private fun loadInitialSnapshot(): BotStatusSnapshot {
        val id = loadOrCreateSingleBotId()
        return BotStatusSnapshot(
            botId = id,
            autoSyncEnabled = prefs.getBoolean(KEY_AUTO_SYNC, true),
            isOnline = hasActiveInternet(),
            focusTopic = prefs.getString(KEY_FOCUS_TOPIC, "").orEmpty(),
            lastSyncMs = prefs.getLong(KEY_LAST_SYNC_MS, 0L),
            totalSyncRuns = prefs.getLong(KEY_TOTAL_RUNS, 0L),
            totalSavedItems = prefs.getLong(KEY_TOTAL_SAVED, 0L),
            requestsServed = prefs.getLong(KEY_REQUESTS_SERVED, 0L),
            cacheServedCount = prefs.getLong(KEY_CACHE_SERVED, 0L),
            webServedCount = prefs.getLong(KEY_WEB_SERVED, 0L),
            lastResultMessage = prefs.getString(KEY_LAST_MSG, "Auto-server standing by").orEmpty(),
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

    private fun isVolatileQuery(raw: String): Boolean {
        val lower = raw.lowercase(Locale.ROOT)
        return VOLATILE_KEYWORDS.any { lower.contains(it) }
    }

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
        private const val TAG = "JarvishBotServer"
        private const val PREF_NAME = "jarvish_bot_id"
        private const val KEY_BOT_ID = "single_bot_id"
        private const val KEY_AUTO_SYNC = "auto_sync_enabled"
        private const val KEY_FOCUS_TOPIC = "focus_topic"
        private const val KEY_LAST_SYNC_MS = "last_sync_ms"
        private const val KEY_TOTAL_RUNS = "total_runs"
        private const val KEY_TOTAL_SAVED = "total_saved"
        private const val KEY_REQUESTS_SERVED = "requests_served"
        private const val KEY_CACHE_SERVED = "cache_served"
        private const val KEY_WEB_SERVED = "web_served"
        private const val KEY_LAST_MSG = "last_result_msg"
        private const val FEED_FILE_NAME = "bot_saved_feed.json"
        private const val MAX_SAVED_ENTRIES = 50
        private const val MAX_RESPONSE_BYTES = 1_200_000L
        private const val HEARTBEAT_INTERVAL_MS = 3L * 60L * 1_000L
        private const val RECONNECT_SYNC_COOLDOWN_MS = 2L * 60L * 1_000L
        private const val BOT_DB_MIN_SCORE = 0.28f
        const val UNIQUE_WORK_NAME = "jarvish_single_bot_sync"

        private val HTML_TAG_REGEX = Regex("<[^>]+>")
        private val MULTI_SPACE_REGEX = Regex("\\s+")
        private val TOPIC_PREFIX_REGEX = Regex("^\\[[^\\]]{1,36}\\]\\s*")
        private val VOLATILE_KEYWORDS = listOf(
            "time", "samay", "kitne baje", "baje hai", "date", "tarikh", "aaj kya din",
            "weather", "mausam", "news", "khabar", "score", "price", "stock",
            "समय", "बजे", "तारीख", "मौसम", "खबर",
        )
    }
}
