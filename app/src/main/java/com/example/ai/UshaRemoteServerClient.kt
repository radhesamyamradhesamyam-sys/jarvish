package com.example.ai

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.ConnectionPool
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.util.concurrent.TimeUnit

data class RemoteServerResult(
    val status: String,
    val reply: String,
    val isError: Boolean = false,
)

/**
 * Connection-pooled OkHttp client for the optional 1Usha Python companion server
 * (`server/usha_binary_server.py`). Sends JSON task envelopes (`VIDEO_EDIT`, `RUN_CODE`,
 * `N8N_WORKFLOW`) with optional `X-1Usha-Token` authentication off the Main UI thread.
 */
class UshaRemoteServerClient {

    private val client: OkHttpClient = OkHttpClient.Builder()
        .connectionPool(ConnectionPool(4, 5, TimeUnit.MINUTES))
        .connectTimeout(4, TimeUnit.SECONDS)
        .readTimeout(8, TimeUnit.SECONDS)
        .writeTimeout(6, TimeUnit.SECONDS)
        .build()

    suspend fun checkHealth(serverUrl: String, token: String): RemoteServerResult =
        withContext(Dispatchers.IO) {
            val baseUrl = normalizeBaseUrl(serverUrl)
                ?: return@withContext RemoteServerResult(
                    status = "INVALID_URL",
                    reply = "Enter a valid http:// or https:// server address.",
                    isError = true,
                )

            val requestBuilder = Request.Builder()
                .url("$baseUrl/health")
                .get()
            if (token.isNotBlank()) {
                requestBuilder.header(AUTH_HEADER, token.trim())
            }

            runCatching {
                client.newCall(requestBuilder.build()).execute().use { response ->
                    val body = response.body?.string().orEmpty()
                    val json = runCatching { JSONObject(body) }.getOrNull()
                    val status = json?.optString("status").orEmpty().ifBlank { "HTTP_${response.code}" }
                    val reply = json?.optString("reply").orEmpty().ifBlank {
                        if (response.isSuccessful) "Jarvish server connected." else "Server returned HTTP ${response.code}."
                    }
                    RemoteServerResult(
                        status = status,
                        reply = reply,
                        isError = !response.isSuccessful,
                    )
                }
            }.getOrElse { err ->
                RemoteServerResult(
                    status = "OFFLINE",
                    reply = err.localizedMessage ?: "Unable to reach companion server.",
                    isError = true,
                )
            }
        }

    suspend fun sendTask(
        serverUrl: String,
        token: String,
        taskType: String,
        payload: String,
    ): RemoteServerResult = withContext(Dispatchers.IO) {
        val baseUrl = normalizeBaseUrl(serverUrl)
            ?: return@withContext RemoteServerResult(
                status = "INVALID_URL",
                reply = "Configure a valid companion server URL in Settings first, Sir.",
                isError = true,
            )

        val jsonBody = JSONObject()
            .put("type", taskType)
            .put("payload", payload)
            .toString()

        val requestBuilder = Request.Builder()
            .url(baseUrl)
            .post(jsonBody.toRequestBody(JSON_MEDIA_TYPE))
        if (token.isNotBlank()) {
            requestBuilder.header(AUTH_HEADER, token.trim())
        }

        runCatching {
            client.newCall(requestBuilder.build()).execute().use { response ->
                val body = response.body?.string().orEmpty()
                val json = runCatching { JSONObject(body) }.getOrNull()
                val status = json?.optString("status").orEmpty().ifBlank { "HTTP_${response.code}" }
                val reply = json?.optString("reply").orEmpty().ifBlank {
                    if (response.isSuccessful) "Task accepted by companion server." else "Server returned HTTP ${response.code}."
                }
                RemoteServerResult(
                    status = status,
                    reply = reply,
                    isError = !response.isSuccessful,
                )
            }
        }.getOrElse { err ->
            RemoteServerResult(
                status = "OFFLINE",
                reply = err.localizedMessage ?: "Unable to reach the Jarvish companion server.",
                isError = true,
            )
        }
    }

    private fun normalizeBaseUrl(raw: String): String? {
        val trimmed = raw.trim().trimEnd('/')
        if (trimmed.isEmpty()) return null
        val parsed = trimmed.toHttpUrlOrNull() ?: return null
        if (parsed.scheme != "http" && parsed.scheme != "https") return null
        return trimmed
    }

    companion object {
        private const val AUTH_HEADER = "X-1Usha-Token"
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
    }
}
