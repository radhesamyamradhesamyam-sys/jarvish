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
import org.json.JSONArray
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

data class FactoryJobRecord(
    val jobId: String,
    val appName: String,
    val status: String,
    val stageLabel: String,
    val progressPercent: Int,
    val repoUrl: String? = null,
    val actionsUrl: String? = null,
    val error: String? = null,
    val updatedAt: Long = System.currentTimeMillis(),
    val jobKind: String = JarvishAppFactoryClient.JOB_KIND_APP_BUILD,
)

data class AgencyProjectRecord(
    val projectId: String,
    val title: String,
    val agentRole: String,
    val durationDays: Int,
    val currentDay: Int,
    val progressPercent: Int,
    val status: String,
    val deliverablesCount: Int,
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

    fun getConfiguredBaseUrl(): String? = resolveBaseUrl()

    fun listJobs(): List<FactoryJobRecord> {
        val raw = prefs.getString(KEY_JOB_HISTORY, null).orEmpty()
        if (raw.isBlank()) return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            buildList {
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    val jobId = obj.optString("jobId").takeIf { it.isNotBlank() } ?: continue
                    val status = obj.optString("status", "QUEUED").ifBlank { "QUEUED" }
                    val (mappedStage, mappedProgress) = mapStatusToStageAndProgress(status)
                    add(
                        FactoryJobRecord(
                            jobId = jobId,
                            appName = obj.optString("appName", "App").ifBlank { "App" },
                            status = status,
                            stageLabel = obj.optString("stageLabel").ifBlank { mappedStage },
                            progressPercent = obj.optInt("progressPercent", mappedProgress).coerceIn(0, 100),
                            repoUrl = obj.optString("repoUrl").takeIf { it.isNotBlank() },
                            actionsUrl = obj.optString("actionsUrl").takeIf { it.isNotBlank() },
                            error = obj.optString("error").takeIf { it.isNotBlank() },
                            updatedAt = obj.optLong("updatedAt", System.currentTimeMillis()),
                            jobKind = obj.optString("jobKind", JOB_KIND_APP_BUILD).ifBlank { JOB_KIND_APP_BUILD },
                        ),
                    )
                }
            }.sortedByDescending { it.updatedAt }
        }.getOrDefault(emptyList())
    }

    private fun upsertJob(record: FactoryJobRecord) {
        val existing = listJobs().filterNot { it.jobId == record.jobId }
        val updated = (listOf(record) + existing).take(MAX_STORED_JOBS)
        val arr = JSONArray()
        updated.forEach { item ->
            arr.put(
                JSONObject()
                    .put("jobId", item.jobId)
                    .put("appName", item.appName)
                    .put("status", item.status)
                    .put("stageLabel", item.stageLabel)
                    .put("progressPercent", item.progressPercent)
                    .put("repoUrl", item.repoUrl.orEmpty())
                    .put("actionsUrl", item.actionsUrl.orEmpty())
                    .put("error", item.error.orEmpty())
                    .put("updatedAt", item.updatedAt)
                    .put("jobKind", item.jobKind),
            )
        }
        prefs.edit()
            .putString(KEY_LAST_JOB_ID, record.jobId)
            .putString(KEY_JOB_HISTORY, arr.toString())
            .apply()
    }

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
                message = "Boss, App-Factory Cloud Server URL abhi configured nahi hai.",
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
                if (jobId != null) {
                    val (stage, pct) = mapStatusToStageAndProgress("QUEUED")
                    upsertJob(
                        FactoryJobRecord(
                            jobId = jobId,
                            appName = appName.trim().ifEmpty { "App" },
                            status = "QUEUED",
                            stageLabel = stage,
                            progressPercent = pct,
                            updatedAt = System.currentTimeMillis(),
                        ),
                    )
                }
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

    suspend fun orderCartoonProduction(
        title: String,
        storyIdea: String,
        style: String = "chhota-bheem-2d",
        publishYouTube: Boolean = true,
    ): FactoryBuildResult = withContext(Dispatchers.IO) {
        val baseUrl = resolveBaseUrl()
            ?: return@withContext FactoryBuildResult(
                success = false,
                message = "Boss, Cloud Cartoon Studio server URL abhi configured nahi hai.",
            )

        val payload = JSONObject()
            .put("title", title.trim().ifEmpty { "JARVIS Cartoon Episode" })
            .put("story_idea", storyIdea.trim())
            .put("style", style.trim().ifEmpty { "chhota-bheem-2d" })
            .put("publish_youtube", publishYouTube)
            .toString()

        val requestBuilder = Request.Builder()
            .url("$baseUrl/cartoon-studio")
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
                        message = "Boss, 2D Cartoon Studio server error (${response.code}). Server logs check karein.",
                    )
                }
                val json = runCatching { JSONObject(body) }.getOrNull()
                val jobId = json?.optString("job_id")?.takeIf { it.isNotBlank() }
                if (jobId != null) {
                    val (stage, pct) = mapStatusToStageAndProgress("STORYBOARDING")
                    upsertJob(
                        FactoryJobRecord(
                            jobId = jobId,
                            appName = title.trim().ifEmpty { "2D Cartoon" },
                            status = "STORYBOARDING",
                            stageLabel = stage,
                            progressPercent = pct,
                            updatedAt = System.currentTimeMillis(),
                            jobKind = JOB_KIND_CARTOON_2D,
                        ),
                    )
                }
                val msg = json?.optString("message")?.takeIf { it.isNotBlank() }
                    ?: "Boss, '$title' 2D cartoon production background mein shuru kar diya gaya hai."
                FactoryBuildResult(
                    success = true,
                    message = if (jobId != null) "$msg (Job ID: ${jobId.take(8)})" else msg,
                    jobId = jobId,
                )
            }
        } catch (_: Exception) {
            FactoryBuildResult(
                success = false,
                message = "Boss, Cloud Cartoon Studio server se connection nahi ho paya. Server URL check karein.",
            )
        }
    }

    /**
     * Dispatches a persistent 24x7 multi-day project to `POST /start-multi-day-project`
     * on the configured Cloud Agency / App-Factory server.
     */
    suspend fun orderMultiDayAgencyProject(
        title: String,
        instructions: String,
        agentRole: String = "ALL",
        durationDays: Int = 7,
    ): FactoryBuildResult = withContext(Dispatchers.IO) {
        val baseUrl = resolveBaseUrl()
            ?: return@withContext FactoryBuildResult(
                success = false,
                message = "माफ़ कीजिए सर, अभी क्लाउड एजेंसी सर्वर का URL सेट नहीं है।",
            )

        val payload = JSONObject()
            .put("title", title.trim().ifEmpty { "Autonomous Agency Project" }.take(120))
            .put("instructions", instructions.trim().take(4000))
            .put("agent_role", agentRole.trim().uppercase(Locale.ROOT).ifEmpty { "ALL" })
            .put("duration_days", durationDays.coerceIn(1, 90))
            .toString()

        val requestBuilder = Request.Builder()
            .url("$baseUrl/start-multi-day-project")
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
                        message = "माफ़ कीजिए सर, एजेंसी सर्वर त्रुटि (${response.code}) आई है।",
                    )
                }
                val json = runCatching { JSONObject(body) }.getOrNull()
                val projectId = json?.optString("project_id")?.takeIf { it.isNotBlank() }
                if (projectId != null) {
                    upsertJob(
                        FactoryJobRecord(
                            jobId = projectId,
                            appName = title.trim().ifEmpty { "Agency Project" },
                            status = "ACTIVE",
                            stageLabel = "Day 0/$durationDays • ${agentRole.uppercase(Locale.ROOT)}",
                            progressPercent = 0,
                            updatedAt = System.currentTimeMillis(),
                            jobKind = JOB_KIND_AGENCY,
                        ),
                    )
                }
                val msg = json?.optString("message")?.takeIf { it.isNotBlank() }
                    ?: "जी सर, '$title' को $durationDays दिन के ऑटोनॉमस मोड पर शुरू कर दिया गया है।"
                FactoryBuildResult(
                    success = true,
                    message = if (projectId != null) "$msg (ID: $projectId)" else msg,
                    jobId = projectId,
                )
            }
        } catch (_: Exception) {
            FactoryBuildResult(
                success = false,
                message = "माफ़ कीजिए सर, क्लाउड एजेंसी सर्वर से कनेक्शन नहीं हो पाया।",
            )
        }
    }

    /**
     * Fetches all persistent multi-day agency projects from `GET /all-projects`
     * and mirrors them into local job history for the Mission Monitor dashboard.
     */
    suspend fun fetchAgencyProjects(): List<AgencyProjectRecord> = withContext(Dispatchers.IO) {
        val baseUrl = resolveBaseUrl() ?: return@withContext emptyList()
        val requestBuilder = Request.Builder()
            .url("$baseUrl/all-projects")
            .get()
        val token = settingsManager.getServerToken().trim()
        if (token.isNotEmpty()) {
            requestBuilder.addHeader("Authorization", "Bearer $token")
        }
        runCatching {
            client.newCall(requestBuilder.build()).execute().use { response ->
                if (!response.isSuccessful) return@use emptyList()
                val arr = JSONArray(response.body?.string().orEmpty())
                buildList {
                    for (i in 0 until arr.length()) {
                        val obj = arr.optJSONObject(i) ?: continue
                        val pid = obj.optString("project_id").takeIf { it.isNotBlank() } ?: continue
                        val title = obj.optString("title", "Agency Project")
                        val role = obj.optString("agent_role", "ALL")
                        val totalDays = obj.optInt("duration_days", 1).coerceAtLeast(1)
                        val currDay = obj.optInt("current_day", 0).coerceAtLeast(0)
                        val pct = obj.optInt("progress_percent", 0).coerceIn(0, 100)
                        val status = obj.optString("status", "ACTIVE")
                        val deliverablesCount = obj.optJSONArray("deliverables")?.length() ?: 0
                        val rec = AgencyProjectRecord(
                            projectId = pid,
                            title = title,
                            agentRole = role,
                            durationDays = totalDays,
                            currentDay = currDay,
                            progressPercent = pct,
                            status = status,
                            deliverablesCount = deliverablesCount,
                        )
                        add(rec)
                        upsertJob(
                            FactoryJobRecord(
                                jobId = pid,
                                appName = title,
                                status = status,
                                stageLabel = "Day $currDay/$totalDays • $role",
                                progressPercent = pct,
                                updatedAt = System.currentTimeMillis(),
                                jobKind = JOB_KIND_AGENCY,
                            ),
                        )
                    }
                }
            }
        }.getOrDefault(emptyList())
    }

    suspend fun checkAppBuildStatus(
        jobId: String? = null,
    ): FactoryStatusResult = withContext(Dispatchers.IO) {
        val baseUrl = resolveBaseUrl()
            ?: return@withContext FactoryStatusResult(
                success = false,
                message = "Boss, App-Factory Cloud Server URL abhi configured nahi hai.",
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
                val previous = listJobs().firstOrNull { it.jobId == resolvedJobId }
                val jobKind = json.optString("job_kind").takeIf { it.isNotBlank() }
                    ?: previous?.jobKind
                    ?: JOB_KIND_APP_BUILD

                val (stageLabel, mappedProgress) = mapStatusToStageAndProgress(status)
                val previousProgress = previous?.progressPercent ?: 0
                val finalProgress = if (status.equals("FAILED", ignoreCase = true)) {
                    previousProgress.coerceAtLeast(15)
                } else {
                    mappedProgress
                }
                saveLastJobId(resolvedJobId)
                upsertJob(
                    FactoryJobRecord(
                        jobId = resolvedJobId,
                        appName = appName.ifBlank { "App" },
                        status = status,
                        stageLabel = stageLabel,
                        progressPercent = finalProgress,
                        repoUrl = repoUrl,
                        actionsUrl = actionsUrl,
                        error = err,
                        updatedAt = System.currentTimeMillis(),
                        jobKind = jobKind,
                    ),
                )

                val msg = when (status.uppercase(Locale.ROOT)) {
                    "COMPLETED", "APK_READY", "PUBLISHED" -> buildString {
                        if (jobKind == JOB_KIND_CARTOON_2D) {
                            append("Boss, 2D cartoon '$appName' ready hai!")
                        } else {
                            append("Boss, '$appName' build complete ho gaya!")
                        }
                        if (repoUrl != null) append(" Repo: $repoUrl")
                        if (actionsUrl != null) append(" Build: $actionsUrl")
                    }
                    "FAILED" -> "Boss, '$appName' job fail ho gaya: ${err ?: "unknown error"}"
                    else -> "Boss, '$appName' ka current status hai: $stageLabel ($finalProgress%)."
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

    fun isCartoonStudioCommand(lower: String): Boolean =
        CARTOON_CMD_REGEX.containsMatchIn(lower.trim())

    fun parseCartoonRequest(raw: String): Triple<String, String, String>? {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return null
        val lower = trimmed.lowercase(Locale.ROOT)
        val style = when {
            lower.contains("mowgli") || lower.contains("jungle book") -> "mowgli-jungle-2d"
            lower.contains("motu") || lower.contains("patlu") -> "motu-patlu-2d"
            lower.contains("bheem") || lower.contains("dholakpur") -> "chhota-bheem-2d"
            else -> "chhota-bheem-2d"
        }
        val cleanedIdea = CARTOON_CMD_REGEX.replace(trimmed, "").trim().trim(':', '-', ' ')
        val storyIdea = cleanedIdea.ifEmpty { trimmed }
        val title = when {
            storyIdea.contains(":") -> storyIdea.substringBefore(':').trim().take(52)
            else -> storyIdea.split(" ").take(5).joinToString(" ").trim().take(52)
        }.ifEmpty { "2D Cartoon Episode" }
        return Triple(title, storyIdea, style)
    }

    companion object {
        const val JOB_KIND_APP_BUILD = "APP_BUILD"
        const val JOB_KIND_CARTOON_2D = "CARTOON_2D"
        const val JOB_KIND_AGENCY = "AGENCY_24X7"
        private const val PREF_NAME = "jarvish_app_factory"
        private const val KEY_LAST_JOB_ID = "last_factory_job_id"
        private const val KEY_JOB_HISTORY = "factory_job_history_v1"
        private const val MAX_STORED_JOBS = 25
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
        private val BUILD_CMD_REGEX = Regex(
            "^(?:build\\s+app|create\\s+app|app\\s+factory|naya\\s+app\\s+banao|app\\s+banao)\\b",
            RegexOption.IGNORE_CASE,
        )
        private val CARTOON_CMD_REGEX = Regex(
            "\\b(?:2d\\s+cartoon|cartoon\\s+banao|cartoon\\s+video|animated\\s+video|cartoon\\s+story|mowgli\\s+(?:cartoon|video|episode)|chhota\\s+bheem\\s+(?:cartoon|video|episode)|motu\\s+patlu\\s+(?:cartoon|video|episode)|youtube\\s+(?:par|ke\\s+liye)\\s+cartoon)\\b",
            RegexOption.IGNORE_CASE,
        )
        private val UUID_REGEX = Regex(
            "[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}",
        )

        fun mapStatusToStageAndProgress(status: String?): Pair<String, Int> {
            val normalized = status?.trim()?.uppercase(Locale.ROOT).orEmpty()
            return when {
                normalized == "PUBLISHED" ->
                    "Published" to 100
                normalized == "COMPLETED" || normalized == "APK_READY" || normalized == "DONE" ->
                    "APK Ready" to 100
                normalized == "ACTIVE" ->
                    "Running 24x7" to 35
                normalized == "PAUSED" ->
                    "Paused" to 25
                normalized.contains("YOUTUBE") || normalized.contains("UPLOAD") || normalized.contains("PUBLISH") ->
                    "YouTube Publishing" to 92
                normalized.contains("RENDER") ->
                    "Rendering Video" to 80
                normalized.contains("VOICE") || normalized.contains("SFX") || normalized.contains("AUDIO") ->
                    "Hindi Voice & SFX" to 60
                normalized.contains("SCENE") || normalized.contains("ANIMAT") ->
                    "2D Character Scenes" to 40
                normalized.contains("STORYBOARD") ->
                    "Storyboard & Script" to 20
                normalized.contains("HEAL") || normalized.contains("BUILD") || normalized.contains("COMPILE") ->
                    "Self-Healing" to 85
                normalized.contains("PUSH") || normalized.contains("GITHUB") || normalized.contains("REPO") ->
                    "Pushing to GitHub" to 70
                normalized.contains("CODE") || normalized.contains("COD") || normalized.contains("GENERAT") ->
                    "Coding" to 50
                normalized.contains("ARCHITECT") || normalized.contains("PLAN") ->
                    "Architecting" to 30
                normalized.contains("QUEUE") || normalized.contains("START") || normalized.contains("INIT") ->
                    "Architecting" to 15
                normalized == "FAILED" || normalized == "ERROR" ->
                    "Failed" to 15
                else -> "In Progress" to 25
            }
        }
    }
}
