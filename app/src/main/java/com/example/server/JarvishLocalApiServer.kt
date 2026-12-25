package com.example.server

import android.content.Context
import android.content.SharedPreferences
import android.util.Log
import com.example.automation.JarvishBackgroundProjectWorker
import com.example.neural.JarvishN8nWorkflowEngine
import com.example.neural.JarvishNeuralMesh
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

data class ApiServerStatus(
    val isRunning: Boolean = false,
    val baseUrl: String = "http://127.0.0.1:8787",
    val port: Int = 8787,
    val requestsServed: Long = 0L,
    val apiKey: String = "",
    val lastPingSummary: String = "",
    val lastError: String? = null,
)

data class ApiPingResult(
    val success: Boolean,
    val statusCode: Int,
    val latencyUs: Long,
    val message: String,
)

/**
 * Real in-process loopback HTTP/1.1 REST API Gateway for Jarvish.
 *
 * Security guarantees:
 * - Binds strictly to `127.0.0.1` (never exposed to public Wi-Fi / LAN).
 * - Uses a randomly generated `X-Jarvish-Key` (SecureRandom, persisted locally, rotatable)
 *   verified in constant time on all private/mutating routes.
 * - Bounds header (16KB), body (64KB), and socket timeout (4s) to prevent hangs/OOMs.
 */
class JarvishLocalApiServer(
    context: Context,
    private val microCluster: JarvishMicroCluster,
    private val neuralMesh: JarvishNeuralMesh,
    private val n8nEngine: JarvishN8nWorkflowEngine,
    private val backgroundWorker: JarvishBackgroundProjectWorker,
    private val botIdManager: com.example.bot.JarvishBotIdManager? = null,
) {
    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
    private val serverScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val running = AtomicBoolean(false)
    private val servedCount = AtomicLong(0L)
    private val secureRandom = SecureRandom()

    @Volatile
    private var serverSocket: ServerSocket? = null

    private val _status = MutableStateFlow(
        ApiServerStatus(
            isRunning = false,
            port = DEFAULT_PORT,
            baseUrl = "http://127.0.0.1:$DEFAULT_PORT",
            apiKey = loadOrGenerateApiKey(),
        ),
    )
    val status: StateFlow<ApiServerStatus> = _status.asStateFlow()

    fun start() {
        if (!running.compareAndSet(false, true)) return
        serverScope.launch {
            val socket = bindLoopbackSocket()
            if (socket == null) {
                running.set(false)
                _status.value = _status.value.copy(
                    isRunning = false,
                    lastError = "Unable to bind local loopback port",
                )
                return@launch
            }
            serverSocket = socket
            val boundPort = socket.localPort
            _status.value = _status.value.copy(
                isRunning = true,
                port = boundPort,
                baseUrl = "http://127.0.0.1:$boundPort",
                lastError = null,
            )
            Log.i(TAG, "Jarvish Local API listening on http://127.0.0.1:$boundPort")

            try {
                while (running.get() && !socket.isClosed) {
                    val client = runCatching { socket.accept() }.getOrNull() ?: continue
                    serverScope.launch {
                        handleClient(client)
                    }
                }
            } finally {
                runCatching { socket.close() }
                serverSocket = null
                running.set(false)
                _status.value = _status.value.copy(isRunning = false)
            }
        }
    }

    fun stop() {
        running.set(false)
        runCatching { serverSocket?.close() }
        serverSocket = null
        _status.value = _status.value.copy(isRunning = false)
    }

    fun regenerateApiKey(): String {
        val next = generateApiKey()
        prefs.edit().putString(KEY_API_SECRET, next).apply()
        _status.value = _status.value.copy(apiKey = next)
        return next
    }

    /**
     * Performs a real loopback HTTP GET `/v1/health` round-trip and measures exact latency in µs.
     */
    suspend fun selfTestPing(): ApiPingResult = withContext(Dispatchers.IO) {
        if (!_status.value.isRunning) {
            return@withContext ApiPingResult(false, 0, 0L, "Server is stopped")
        }
        val port = _status.value.port
        val startNs = System.nanoTime()
        runCatching {
            Socket().use { sock ->
                sock.connect(InetSocketAddress("127.0.0.1", port), 1500)
                sock.soTimeout = 2000
                val req = "GET /v1/health HTTP/1.1\r\nHost: 127.0.0.1:$port\r\nConnection: close\r\n\r\n"
                sock.getOutputStream().apply {
                    write(req.toByteArray(StandardCharsets.UTF_8))
                    flush()
                }
                val raw = sock.getInputStream().bufferedReader(StandardCharsets.UTF_8).readText()
                val elapsedUs = ((System.nanoTime() - startNs) / 1_000L).coerceAtLeast(1L)
                val firstLine = raw.lineSequence().firstOrNull().orEmpty()
                val code = firstLine.split(" ").getOrNull(1)?.toIntOrNull() ?: 0
                val ok = code in 200..299
                val label = if (elapsedUs >= 1000L) {
                    "HTTP $code · ${elapsedUs} µs (${String.format("%.2f", elapsedUs / 1000.0)} ms)"
                } else {
                    "HTTP $code · ${elapsedUs} µs"
                }
                _status.value = _status.value.copy(lastPingSummary = label)
                ApiPingResult(ok, code, elapsedUs, label)
            }
        }.getOrElse { err ->
            val msg = err.message?.take(48) ?: "Loopback ping failed"
            _status.value = _status.value.copy(lastPingSummary = msg)
            ApiPingResult(false, 0, 0L, msg)
        }
    }

    private fun bindLoopbackSocket(): ServerSocket? {
        val loopback = InetAddress.getByName("127.0.0.1")
        return runCatching {
            ServerSocket().apply {
                reuseAddress = true
                bind(InetSocketAddress(loopback, DEFAULT_PORT), 32)
            }
        }.getOrElse {
            runCatching {
                ServerSocket().apply {
                    reuseAddress = true
                    bind(InetSocketAddress(loopback, 0), 32)
                }
            }.getOrNull()
        }
    }

    private suspend fun handleClient(socket: Socket) {
        try {
            socket.use { sock ->
                sock.soTimeout = 4000
                val req = readHttpRequest(BufferedInputStream(sock.getInputStream())) ?: run {
                    writeJson(sock.getOutputStream(), 400, "Bad Request", errJson("Malformed HTTP request"))
                    return
                }

                val startNs = System.nanoTime()
                val path = req.path.substringBefore('?')
                val isProtected = path != "/v1/health" && path != "/"
                if (isProtected && !isValidApiKey(req.headers["x-jarvish-key"])) {
                    writeJson(sock.getOutputStream(), 401, "Unauthorized", errJson("Invalid or missing X-Jarvish-Key"))
                    return
                }

                val (code, reason, body) = routeRequest(req.method, path, req.body)
                val served = servedCount.incrementAndGet()
                val elapsedUs = ((System.nanoTime() - startNs) / 1_000L).coerceAtLeast(1L)
                microCluster.recordActionJob("$path", elapsedUs, code in 200..299)
                _status.value = _status.value.copy(requestsServed = served)
                writeJson(sock.getOutputStream(), code, reason, body)
            }
        } catch (t: Throwable) {
            Log.w(TAG, "Local API request error", t)
        }
    }

    private suspend fun routeRequest(method: String, path: String, body: String): Triple<Int, String, String> {
        return when {
            (method == "GET" && (path == "/" || path == "/v1/health")) -> {
                val snap = microCluster.snapshot.value
                val json = JSONObject()
                    .put("ok", true)
                    .put("service", "jarvish_local_api")
                    .put("host", "127.0.0.1")
                    .put("port", _status.value.port)
                    .put("workers", snap.activeWorkers)
                    .put("requestsServed", servedCount.get())
                    .put("cacheHitPercent", snap.cacheHitPercent)
                    .put("cacheEntries", snap.cacheEntries)
                    .put("avgLatencyUs", snap.avgLatencyUs)
                    .put("uptimeSec", snap.uptimeSec)
                Triple(200, "OK", json.toString())
            }
            method == "GET" && path == "/v1/workers" -> {
                val snap = microCluster.snapshot.value
                val arr = JSONArray()
                snap.workers.forEach { w ->
                    arr.put(
                        JSONObject()
                            .put("id", w.id)
                            .put("name", w.name)
                            .put("role", w.role.name)
                            .put("handled", w.handledCount)
                            .put("avgLatencyUs", w.avgLatencyUs)
                            .put("lastTask", w.lastTask),
                    )
                }
                Triple(200, "OK", JSONObject().put("ok", true).put("workers", arr).toString())
            }
            method == "GET" && path == "/v1/cache" -> {
                val snap = microCluster.snapshot.value
                val keys = JSONArray().apply { snap.recentCacheKeys.forEach { put(it) } }
                val json = JSONObject()
                    .put("ok", true)
                    .put("entries", snap.cacheEntries)
                    .put("hits", snap.cacheHits)
                    .put("misses", snap.cacheMisses)
                    .put("hitPercent", snap.cacheHitPercent)
                    .put("recentKeys", keys)
                Triple(200, "OK", json.toString())
            }
            method == "GET" && path == "/v1/neurons" -> {
                val arr = JSONArray()
                neuralMesh.neurons.value.forEach { n ->
                    arr.put(
                        JSONObject()
                            .put("id", n.id.name)
                            .put("weight", n.weight.toDouble())
                            .put("ok", n.successCount)
                            .put("err", n.failCount),
                    )
                }
                Triple(200, "OK", JSONObject().put("ok", true).put("neurons", arr).toString())
            }
            method == "GET" && path == "/v1/projects" -> {
                val arr = JSONArray()
                backgroundWorker.activeProjects.value.forEach { p ->
                    arr.put(
                        JSONObject()
                            .put("id", p.id)
                            .put("title", p.title)
                            .put("kind", p.kind)
                            .put("status", p.status)
                            .put("progress", p.progressPercent)
                            .put("files", JSONArray(p.files)),
                    )
                }
                Triple(200, "OK", JSONObject().put("ok", true).put("projects", arr).toString())
            }
            method == "GET" && path == "/v1/bot" -> {
                val mgr = botIdManager ?: return Triple(404, "Not Found", errJson("Bot manager unavailable"))
                val st = mgr.state.value
                val entries = JSONArray()
                st.recentEntries.take(20).forEach { e ->
                    entries.put(
                        JSONObject()
                            .put("title", e.title)
                            .put("source", e.source)
                            .put("topic", e.topic)
                            .put("url", e.url)
                            .put("fetchedAtMs", e.fetchedAtMs),
                    )
                }
                val json = JSONObject()
                    .put("ok", true)
                    .put("botId", st.botId)
                    .put("name", st.botName)
                    .put("autoSyncEnabled", st.autoSyncEnabled)
                    .put("isOnline", st.isOnline)
                    .put("isServerLoopRunning", st.isServerLoopRunning)
                    .put("isSyncing", st.isSyncing)
                    .put("requestsServed", st.requestsServed)
                    .put("cacheServedCount", st.cacheServedCount)
                    .put("webServedCount", st.webServedCount)
                    .put("avgLatencyUs", st.avgLatencyUs)
                    .put("lastServedQuery", st.lastServedQuery)
                    .put("totalSavedItems", st.totalSavedItems)
                    .put("lastSyncMs", st.lastSyncMs)
                    .put("lastResult", st.lastResultMessage)
                    .put("recentEntries", entries)
                Triple(200, "OK", json.toString())
            }
            method == "POST" && path == "/v1/bot/query" -> {
                val mgr = botIdManager ?: return Triple(404, "Not Found", errJson("Bot-Server unavailable"))
                val query = runCatching { JSONObject(body).optString("query") }.getOrDefault("").trim()
                if (query.isEmpty()) {
                    return Triple(400, "Bad Request", errJson("Missing 'query' field"))
                }
                val served = mgr.serveQuery(query, preferHindi = true, isVoiceMode = false)
                val json = JSONObject()
                    .put("ok", true)
                    .put("botId", mgr.botId)
                    .put("answer", served.text)
                    .put("source", served.source)
                    .put("servedFromCache", served.servedFromCache)
                    .put("latencyUs", served.latencyUs)
                Triple(200, "OK", json.toString())
            }
            method == "POST" && path == "/v1/ask" -> {
                val query = runCatching { JSONObject(body).optString("query") }.getOrDefault("").trim()
                if (query.isEmpty()) {
                    return Triple(400, "Bad Request", errJson("Missing 'query' field"))
                }
                val answer = microCluster.resolveFast(query, preferHindi = true, isVoiceMode = false)
                val json = JSONObject()
                    .put("ok", true)
                    .put("answer", answer.text)
                    .put("source", answer.source)
                    .put("servedBy", answer.servedBy)
                    .put("cacheHit", answer.cacheHit)
                    .put("latencyUs", answer.latencyUs)
                Triple(200, "OK", json.toString())
            }
            method == "POST" && path == "/v1/workflow" -> {
                val reqObj = runCatching { JSONObject(body) }.getOrNull()
                    ?: return Triple(400, "Bad Request", errJson("Invalid JSON body"))
                val wfId = reqObj.optString("id").trim()
                val prompt = reqObj.optString("prompt").trim()
                val started = wfId.isNotEmpty() && n8nEngine.runWorkflowAsync(wfId, prompt)
                if (!started) {
                    Triple(404, "Not Found", errJson("Workflow '$wfId' not found"))
                } else {
                    Triple(202, "Accepted", JSONObject().put("ok", true).put("started", wfId).toString())
                }
            }
            else -> Triple(404, "Not Found", errJson("Unknown route: $method $path"))
        }
    }

    private data class ParsedHttpRequest(
        val method: String,
        val path: String,
        val headers: Map<String, String>,
        val body: String,
    )

    private fun readHttpRequest(input: BufferedInputStream): ParsedHttpRequest? {
        val headerBytes = ByteArrayOutputStream()
        var matched = 0
        while (headerBytes.size() < MAX_HEADER_BYTES) {
            val b = input.read()
            if (b == -1) return null
            headerBytes.write(b)
            matched = when {
                (matched == 0 || matched == 2) && b == '\r'.code -> matched + 1
                (matched == 1 || matched == 3) && b == '\n'.code -> matched + 1
                b == '\r'.code -> 1
                else -> 0
            }
            if (matched == 4) break
        }
        val headerText = headerBytes.toString(StandardCharsets.UTF_8.name())
        val lines = headerText.split("\r\n").filter { it.isNotEmpty() }
        if (lines.isEmpty()) return null
        val reqParts = lines.first().split(" ")
        if (reqParts.size < 2) return null
        val method = reqParts[0].uppercase()
        val path = reqParts[1]

        val headers = HashMap<String, String>()
        for (i in 1 until lines.size) {
            val sep = lines[i].indexOf(':')
            if (sep > 0) {
                headers[lines[i].substring(0, sep).trim().lowercase()] = lines[i].substring(sep + 1).trim()
            }
        }

        val contentLength = (headers["content-length"]?.toIntOrNull() ?: 0).coerceIn(0, MAX_BODY_BYTES)
        val bodyText = if (contentLength > 0) {
            val buf = ByteArray(contentLength)
            var totalRead = 0
            while (totalRead < contentLength) {
                val n = input.read(buf, totalRead, contentLength - totalRead)
                if (n <= 0) break
                totalRead += n
            }
            String(buf, 0, totalRead, StandardCharsets.UTF_8)
        } else {
            ""
        }
        return ParsedHttpRequest(method, path, headers, bodyText)
    }

    private fun writeJson(out: OutputStream, statusCode: Int, reason: String, jsonBody: String) {
        val bytes = jsonBody.toByteArray(StandardCharsets.UTF_8)
        val header = buildString {
            append("HTTP/1.1 $statusCode $reason\r\n")
            append("Content-Type: application/json; charset=utf-8\r\n")
            append("Content-Length: ${bytes.size}\r\n")
            append("Cache-Control: no-store\r\n")
            append("X-Content-Type-Options: nosniff\r\n")
            append("Connection: close\r\n\r\n")
        }
        out.write(header.toByteArray(StandardCharsets.UTF_8))
        out.write(bytes)
        out.flush()
    }

    private fun isValidApiKey(provided: String?): Boolean {
        val expected = _status.value.apiKey
        if (expected.isBlank() || provided.isNullOrBlank()) return false
        return MessageDigest.isEqual(
            expected.toByteArray(StandardCharsets.UTF_8),
            provided.trim().toByteArray(StandardCharsets.UTF_8),
        )
    }

    private fun loadOrGenerateApiKey(): String {
        val existing = prefs.getString(KEY_API_SECRET, null)
        if (!existing.isNullOrBlank()) return existing
        val created = generateApiKey()
        prefs.edit().putString(KEY_API_SECRET, created).apply()
        return created
    }

    private fun generateApiKey(): String {
        val bytes = ByteArray(12)
        secureRandom.nextBytes(bytes)
        return "jrv_" + bytes.joinToString("") { "%02x".format(it) }
    }

    private fun errJson(msg: String): String =
        JSONObject().put("ok", false).put("error", msg).toString()

    companion object {
        private const val TAG = "JarvishLocalApi"
        private const val PREF_NAME = "jarvish_local_api"
        private const val KEY_API_SECRET = "api_key"
        private const val DEFAULT_PORT = 8787
        private const val MAX_HEADER_BYTES = 16 * 1024
        private const val MAX_BODY_BYTES = 64 * 1024
    }
}
