package com.example.automation

import android.content.Context
import android.content.SharedPreferences
import com.example.UshaSettingsManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.util.Locale
import java.util.concurrent.TimeUnit

data class FactoryBuildResult(
    val success: Boolean,
    val message: String,
    val jobId: String? = null,
)

data class FactoryStatusResult(
    val success: Boolean,
    val message: String,
    val status: String? = null,
    val repoUrl: String? = null,
    val actionsUrl: String? = null,
)

/**
 * Kotlin client for `server/app_factory.py` (`POST /build-app` and `GET /job-status/{job_id}`).
 * Reuses the user-configured Companion Server URL from [UshaSettingsManager] (no hardcoded URL).
 */
class JarvishAppFactoryClient(
    context: Context,
    private val settingsManager: UshaSettingsManager = UshaSettingsManager(context),
) {
    private val prefs: SharedPreferences = context.applicationContext
        .getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)

    private val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .writeTimeout(15, TimeUnit.SECONDS)
        .build()

    fun getLastJobId(): String? = prefs.getString(KEY_LAST_JOB_ID, null)?.takeIf { it.isNotBlank() }

    private fun saveLastJobId(jobId: String) {
        prefs.edit().putString(KEY_LAST_JOB_ID, jobId).apply()
    }

    private fun resolveBaseUrl(): String? {
        val raw = settingsManager.getFactoryUrl().trim().trimEnd('/')
            .ifEmpty { settingsManager.getServerUrl().trim().trimEnd('/') }
        if (raw.isEmpty()) return null
        return if (raw.startsWith("http://") || raw.startsWith("https://")) {
            raw
        } else {
            "https://$raw"
        }
    }

    suspend fun orderJarvisToBuildApp(
        appName: String,
        description: String,
        platform: String = "android-web",
    ): FactoryBuildResult = withContext(Dispatchers.IO) {
        val baseUrl = resolveBaseUrl()
            ?: return@withContext FactoryBuildResult(
                success = false,
                message = "Boss, pehle Settings → Companion Server mein apna App-Factory server URL set karein.",
            )

        val payload = JSONObject()
            .put("app_name", appName.trim())
            .put("description", description.trim())
            .put("platform", platform.trim().ifEmpty { "android-web" })
            .toString()

        val requestBuilder = Request.Builder()
            .url("$baseUrl/build-app")
            .post(payload.toRequestBody(JSON_MEDIA_TYPE))

        val token = settingsManager.getServerToken().trim()
        if (token.isNotEmpty()) {
            requestBuilder.addHeader("Authorization", "Bearer $token")
        }

        try {
            client.newCall(requestBuilder.build()).execute().use { response ->
                val body = response.body?.string().orEmpty()
                if (!response.isSuccessful) {
                    return@withContext FactoryBuildResult(
                        success = false,
                        message = "Boss, App-Factory server error (${response.code}). Server logs check karein.",
                    )
                }
                val json = runCatching { JSONObject(body) }.getOrNull()
                val jobId = json?.optString("job_id")?.takeIf { it.isNotBlank() }
                if (jobId != null) saveLastJobId(jobId)
                val msg = json?.optString("message")?.takeIf { it.isNotBlank() }
                    ?: "Boss, '$appName' ka background build start kar diya gaya hai."
                FactoryBuildResult(
                    success = true,
                    message = if (jobId != null) "$msg (Job ID: ${jobId.take(8)})" else msg,
                    jobId = jobId,
                )
            }
        } catch (_: Exception) {
            FactoryBuildResult(
                success = false,
                message = "Boss, App-Factory server se connection nahi ho paya. Server URL check karein.",
            )
        }
    }

    suspend fun checkAppBuildStatus(
        jobId: String? = null,
    ): FactoryStatusResult = withContext(Dispatchers.IO) {
        val baseUrl = resolveBaseUrl()
            ?: return@withContext FactoryStatusResult(
                success = false,
                message = "Boss, pehle Settings → Companion Server mein apna App-Factory server URL set karein.",
            )

        val resolvedJobId = jobId?.trim()?.takeIf { it.isNotEmpty() } ?: getLastJobId()
            ?: return@withContext FactoryStatusResult(
                success = false,
                message = "Boss, abhi koi App-Factory build job track nahi hui hai. Pehle \"build app <name>: <details>\" bolein.",
            )

        val requestBuilder = Request.Builder()
            .url("$baseUrl/job-status/$resolvedJobId")
            .get()

        val token = settingsManager.getServerToken().trim()
        if (token.isNotEmpty()) {
            requestBuilder.addHeader("Authorization", "Bearer $token")
        }

        try {
            client.newCall(requestBuilder.build()).execute().use { response ->
                val body = response.body?.string().orEmpty()
                if (!response.isSuccessful) {
                    return@withContext FactoryStatusResult(
                        success = false,
                        message = "Boss, job status fetch fail hua (${response.code}).",
                    )
                }
                val json = JSONObject(body)
                if (json.has("error") && !json.has("status")) {
                    return@withContext FactoryStatusResult(
                        success = false,
                        message = "Boss, job '$resolvedJobId' server par nahi mili.",
                    )
                }
                val status = json.optString("status", "UNKNOWN")
                val appName = json.optString("app_name", "app")
                val repoUrl = json.optString("repo_url").takeIf { it.isNotBlank() }
                val actionsUrl = json.optString("actions_url").takeIf { it.isNotBlank() }
                val err = json.optString("error").takeIf { it.isNotBlank() }

                val msg = when (status.uppercase(Locale.ROOT)) {
                    "COMPLETED" -> buildString {
                        append("Boss, '$appName' build complete ho gaya!")
                        if (repoUrl != null) append(" Repo: $repoUrl")
                        if (actionsUrl != null) append(" Actions: $actionsUrl")
                    }
                    "FAILED" -> "Boss, '$appName' build fail ho gaya: ${err ?: "unknown error"}"
                    else -> "Boss, '$appName' ka current status hai: $status."
                }
                FactoryStatusResult(
                    success = true,
                    message = msg,
                    status = status,
                    repoUrl = repoUrl,
                    actionsUrl = actionsUrl,
                )
            }
        } catch (_: Exception) {
            FactoryStatusResult(
                success = false,
                message = "Boss, App-Factory server se status nahi mil paya. Server URL check karein.",
            )
        }
    }

    fun isBuildAppCommand(lower: String): Boolean =
        BUILD_CMD_REGEX.containsMatchIn(lower.trim())

    fun isStatusCommand(lower: String): Boolean {
        val clean = lower.trim()
        return clean == "build status" ||
            clean == "app build status" ||
            clean == "factory status" ||
            clean.startsWith("job status") ||
            clean.startsWith("build status ")
    }

    fun extractJobId(raw: String): String? =
        UUID_REGEX.find(raw)?.value

    fun parseBuildRequest(raw: String): Triple<String, String, String>? {
        val match = BUILD_CMD_REGEX.find(raw.trim()) ?: return null
        val remainder = raw.trim().substring(match.range.last + 1).trim()
        if (remainder.isEmpty()) return null

        val platform = when {
            remainder.contains("react", ignoreCase = true) -> "react-app"
            remainder.contains("python", ignoreCase = true) || remainder.contains("fastapi", ignoreCase = true) -> "python-api"
            else -> "android-web"
        }

        val parts = remainder.split(Regex("[:=-]|\\bwith\\b|\\bjisme\\b", RegexOption.IGNORE_CASE), limit = 2)
        val appName = parts[0].trim().take(60)
        val description = if (parts.size == 2 && parts[1].trim().isNotEmpty()) {
            parts[1].trim()
        } else {
            "Complete production-ready $appName application"
        }
        return if (appName.isNotEmpty()) Triple(appName, description, platform) else null
    }

    companion object {
        private const val PREF_NAME = "jarvish_app_factory"
        private const val KEY_LAST_JOB_ID = "last_factory_job_id"
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
        private val BUILD_CMD_REGEX = Regex(
            "^(?:build\\s+app|create\\s+app|app\\s+factory|naya\\s+app\\s+banao|app\\s+banao)\\b",
            RegexOption.IGNORE_CASE,
        )
        private val UUID_REGEX = Regex(
            "[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}",
        )
    }
}
