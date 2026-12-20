package com.example.automation

import android.content.Context
import com.example.UshaSettingsManager
import kotlinx.coroutines.suspendCancellableCoroutine
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.UnknownServiceException
import java.nio.charset.StandardCharsets
import java.util.Locale
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import kotlin.coroutines.resume

data class PcLinkResult(
    val success: Boolean,
    val reply: String,
    val statusCode: Int? = null,
    val isUnconfigured: Boolean = false,
)

/**
 * Direct local Wi-Fi client for sending voice/text commands to a Windows PC listener
 * (`POST http://<pc-ip>:9090` with `{"command":"..."}`, expecting `{"reply":"..."}`).
 *
 * The PC address is persisted in [UshaSettingsManager] (Settings -> Companion Server & PC Link)
 * or via voice command ("set pc ip 192.168.1.10") rather than hardcoding a fixed LAN IP.
 */
class JarvishPcLink(
    context: Context,
    private val settingsManager: UshaSettingsManager = UshaSettingsManager(context),
) {
    fun interface PcCallback {
        fun onPcReply(reply: String)
    }

    private val executor: ExecutorService = Executors.newSingleThreadExecutor()

    fun getConfiguredPcUrl(): String = settingsManager.getWindowsPcUrl().trim()

    fun hasConfiguredPcUrl(): Boolean = normalizePcUrl(getConfiguredPcUrl()) != null

    fun savePcAddress(rawAddress: String): String? {
        val normalized = normalizePcUrl(rawAddress) ?: return null
        settingsManager.setWindowsPcUrl(normalized)
        return normalized
    }

    fun sendToWindowsPc(command: String, callback: PcCallback) {
        executor.execute {
            val result = sendBlocking(command)
            callback.onPcReply(result.reply)
        }
    }

    suspend fun sendToWindowsPcSuspend(command: String): PcLinkResult =
        suspendCancellableCoroutine { cont ->
            executor.execute {
                val result = sendBlocking(command)
                if (cont.isActive) {
                    cont.resume(result)
                }
            }
        }

    private fun sendBlocking(command: String): PcLinkResult {
        val targetUrl = normalizePcUrl(settingsManager.getWindowsPcUrl())
            ?: return PcLinkResult(
                success = false,
                reply = UNCONFIGURED_MSG,
                isUnconfigured = true,
            )

        var conn: HttpURLConnection? = null
        return try {
            conn = (URL(targetUrl).openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                setRequestProperty("Content-Type", "application/json; charset=UTF-8")
                val token = settingsManager.getServerToken().trim()
                if (token.isNotEmpty()) {
                    setRequestProperty(AUTH_HEADER, token)
                }
                connectTimeout = CONNECT_TIMEOUT_MS
                readTimeout = READ_TIMEOUT_MS
                doOutput = true
            }

            val lowerCmd = command.lowercase(Locale.ROOT)
            val channel = if (lowerCmd.contains("build") || lowerCmd.contains("apk")) "DEV_BUILD" else "GENERAL"
            val payload = JSONObject()
                .put("command", command)
                .put("raw", command)
                .put("timestamp", System.currentTimeMillis())
                .put("targetDevice", "WINDOWS_PC")
                .put("channel", channel)
            conn.outputStream.use { os: OutputStream ->
                os.write(payload.toString().toByteArray(StandardCharsets.UTF_8))
            }

            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val body = stream?.use { input ->
                BufferedReader(InputStreamReader(input, StandardCharsets.UTF_8)).use { it.readText() }
            }.orEmpty()

            if (code in 200..299) {
                val parsedReply = runCatching {
                    JSONObject(body).optString("reply", DEFAULT_OK_REPLY)
                }.getOrDefault(DEFAULT_OK_REPLY).ifBlank { DEFAULT_OK_REPLY }
                PcLinkResult(
                    success = true,
                    reply = parsedReply,
                    statusCode = code,
                )
            } else {
                PcLinkResult(
                    success = false,
                    reply = "Sir, Windows PC ne HTTP $code return kiya.",
                    statusCode = code,
                )
            }
        } catch (e: UnknownServiceException) {
            val isCleartext = e.message?.contains("Cleartext", ignoreCase = true) == true
            PcLinkResult(
                success = false,
                reply = if (isCleartext) CLEARTEXT_BLOCKED_MSG else CONNECT_ERROR_MSG,
            )
        } catch (_: Exception) {
            PcLinkResult(
                success = false,
                reply = CONNECT_ERROR_MSG,
            )
        } finally {
            runCatching { conn?.disconnect() }
        }
    }

    fun isSetIpCommand(lowerCmd: String): Boolean =
        lowerCmd.startsWith("set pc ip ") ||
            lowerCmd.startsWith("pc ip set karo ") ||
            lowerCmd.startsWith("save pc ip ") ||
            lowerCmd.startsWith("connect pc ") ||
            lowerCmd.startsWith("set windows ip ")

    fun extractIpAddress(raw: String): String {
        val trimmed = raw.trim()
        val lower = trimmed.lowercase(Locale.ROOT)
        val prefixes = listOf(
            "set pc ip ",
            "pc ip set karo ",
            "save pc ip ",
            "connect pc ",
            "set windows ip ",
        )
        for (p in prefixes) {
            if (lower.startsWith(p)) {
                return trimmed.substring(p.length).trim()
            }
        }
        return ""
    }

    fun isStatusCommand(lowerCmd: String): Boolean =
        lowerCmd == "pc status" ||
            lowerCmd == "check pc connection" ||
            lowerCmd == "pc connect hai kya" ||
            lowerCmd == "test pc" ||
            lowerCmd == "windows pc status"

    fun isSendCommand(lowerCmd: String): Boolean =
        lowerCmd.startsWith("pc par ") ||
            lowerCmd.startsWith("windows par ") ||
            lowerCmd.startsWith("windows pc par ") ||
            lowerCmd.startsWith("laptop par ") ||
            lowerCmd.startsWith("send to pc ") ||
            lowerCmd.startsWith("pc command ") ||
            lowerCmd.startsWith("run on pc ")

    fun extractPcCommand(raw: String): String {
        val trimmed = raw.trim()
        val lower = trimmed.lowercase(Locale.ROOT)
        val prefixes = listOf(
            "windows pc par ",
            "windows par ",
            "send to pc ",
            "pc command ",
            "run on pc ",
            "laptop par ",
            "pc par ",
        )
        for (p in prefixes) {
            if (lower.startsWith(p)) {
                return trimmed.substring(p.length).trim()
            }
        }
        return trimmed
    }

    fun shutdown() {
        executor.shutdownNow()
    }

    companion object {
        const val DEFAULT_PORT = 9090
        private const val CONNECT_TIMEOUT_MS = 3000
        private const val READ_TIMEOUT_MS = 5000
        private const val AUTH_HEADER = "X-1Usha-Token"

        const val DEFAULT_OK_REPLY = "Windows PC ne kaam kar diya hai Sir."
        const val CONNECT_ERROR_MSG = "Sir, Windows PC se connect nahi ho paya. Wi-Fi aur IP check karein."
        const val UNCONFIGURED_MSG =
            "Sir, pehle Settings mein Windows PC IP set karein ya bolein: set pc ip 192.168.1.10"
        const val CLEARTEXT_BLOCKED_MSG =
            "Sir, Android security ne plain HTTP block kiya hai. HTTPS tunnel URL (e.g. https://...) ya local loopback use karein."

        /**
         * Normalizes a user-entered PC address:
         * - "192.168.1.10" -> "http://192.168.1.10:9090"
         * - "192.168.1.10:8080" -> "http://192.168.1.10:8080"
         * - "http://192.168.1.10:9090/" -> "http://192.168.1.10:9090"
         * - "https://my-pc.example.com" -> "https://my-pc.example.com"
         */
        @JvmStatic
        fun normalizePcUrl(raw: String): String? {
            val cleaned = raw.trim().trimEnd('/')
            if (cleaned.isEmpty()) return null
            if (cleaned.contains(' ')) return null
            val withScheme = when {
                cleaned.startsWith("http://", ignoreCase = true) ||
                    cleaned.startsWith("https://", ignoreCase = true) -> cleaned
                cleaned.contains("://") -> return null
                cleaned.contains(':') -> "http://$cleaned"
                else -> "http://$cleaned:$DEFAULT_PORT"
            }
            return runCatching {
                val parsed = URL(withScheme)
                if (parsed.host.isNullOrBlank()) null else withScheme
            }.getOrNull()
        }
    }
}
