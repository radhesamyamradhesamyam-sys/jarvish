package com.example.brain

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.nio.charset.StandardCharsets
import java.util.Locale

data class DailyDeliverable(
    val day: Int,
    val summary: String,
    val deliverableContent: String,
    val nextDayPlan: String,
)

data class AgencyProjectItem(
    val projectId: String,
    val title: String,
    val agentRole: String,
    val durationDays: Int,
    val currentDay: Int,
    val progressPercent: Int,
    val status: String,
    val deliverables: List<DailyDeliverable>,
)

data class ParsedAgencyOrder(
    val title: String,
    val instructions: String,
    val agentRole: String,
    val durationDays: Int,
)

/**
 * Sync client for the JARVIS 24x7 Multi-Day Autonomous Agency server
 * (`POST /start-multi-day-project` and `GET /all-projects`).
 */
class JarvishAgencySyncClient(
    private val serverBaseUrl: String,
    private val serverToken: String = "",
) {
    private fun normalizeHttpBaseUrl(): String? {
        val trimmed = serverBaseUrl.trim().trimEnd('/')
        if (trimmed.isEmpty()) return null
        val uri = runCatching { URI(trimmed) }.getOrNull() ?: return null
        val scheme = uri.scheme?.lowercase(Locale.ROOT)
        return if (scheme == "http" || scheme == "https") trimmed else null
    }

    /**
     * Dispatches a multi-day autonomous project order to the Cloud Agency backend.
     */
    suspend fun startMultiDayOrder(
        title: String,
        instructions: String,
        agentRole: String = "ALL",
        durationDays: Int = 7,
    ): String = withContext(Dispatchers.IO) {
        val baseUrl = normalizeHttpBaseUrl()
            ?: return@withContext "माफ़ कीजिए सर, क्लाउड एजेंसी सर्वर का URL अभी सेट नहीं है।"
        var conn: HttpURLConnection? = null
        try {
            val url = URL("$baseUrl/start-multi-day-project")
            conn = (url.openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 8_000
                readTimeout = 8_000
                setRequestProperty("Content-Type", "application/json; charset=UTF-8")
                val token = serverToken.trim()
                if (token.isNotEmpty()) {
                    setRequestProperty("Authorization", "Bearer $token")
                }
                doOutput = true
            }
            val payload = JSONObject().apply {
                put("title", title.trim().ifEmpty { "Autonomous Agency Project" }.take(120))
                put("instructions", instructions.trim().take(4000))
                put("agent_role", agentRole.trim().uppercase(Locale.ROOT).ifEmpty { "ALL" })
                put("duration_days", durationDays.coerceIn(1, 90))
            }.toString()
            OutputStreamWriter(conn.outputStream, StandardCharsets.UTF_8).use { writer ->
                writer.write(payload)
                writer.flush()
            }
            val code = conn.responseCode
            val responseText = if (code in 200..299) {
                conn.inputStream.bufferedReader(StandardCharsets.UTF_8).use { it.readText() }
            } else {
                return@withContext "माफ़ कीजिए सर, एजेंसी सर्वर से त्रुटि ($code) मिली है।"
            }
            val json = runCatching { JSONObject(responseText) }.getOrNull()
            json?.optString("message")?.takeIf { it.isNotBlank() }
                ?: "जी सर, '$title' ($agentRole) को $durationDays दिन के ऑटोनॉमस मोड पर शुरू कर दिया गया है।"
        } catch (e: Exception) {
            "माफ़ कीजिए सर, एजेंसी सर्वर से कनेक्शन नहीं हो पाया: ${e.localizedMessage ?: "नेटवर्क त्रुटि"}"
        } finally {
            runCatching { conn?.disconnect() }
        }
    }

    /**
     * Fetches all persistent multi-day projects and their daily deliverables
     * for the Settings "Live Project & Mission Monitor" dashboard.
     */
    suspend fun fetchLiveMissionProjects(): List<AgencyProjectItem> = withContext(Dispatchers.IO) {
        val baseUrl = normalizeHttpBaseUrl() ?: return@withContext emptyList()
        var conn: HttpURLConnection? = null
        try {
            val url = URL("$baseUrl/all-projects")
            conn = (url.openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 8_000
                readTimeout = 8_000
                val token = serverToken.trim()
                if (token.isNotEmpty()) {
                    setRequestProperty("Authorization", "Bearer $token")
                }
            }
            if (conn.responseCode !in 200..299) return@withContext emptyList()
            val raw = conn.inputStream.bufferedReader(StandardCharsets.UTF_8).use { it.readText() }
            val arr = JSONArray(raw)
            buildList {
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    val pid = obj.optString("project_id").takeIf { it.isNotBlank() } ?: continue
                    val delivArr = obj.optJSONArray("deliverables") ?: JSONArray()
                    val deliverables = buildList {
                        for (j in 0 until delivArr.length()) {
                            val d = delivArr.optJSONObject(j) ?: continue
                            add(
                                DailyDeliverable(
                                    day = d.optInt("day", j + 1),
                                    summary = d.optString("summary", ""),
                                    deliverableContent = d.opt("deliverable_content")?.toString().orEmpty(),
                                    nextDayPlan = d.optString("next_day_plan", ""),
                                ),
                            )
                        }
                    }
                    add(
                        AgencyProjectItem(
                            projectId = pid,
                            title = obj.optString("title", "Agency Project"),
                            agentRole = obj.optString("agent_role", "ALL"),
                            durationDays = obj.optInt("duration_days", 1).coerceAtLeast(1),
                            currentDay = obj.optInt("current_day", 0).coerceAtLeast(0),
                            progressPercent = obj.optInt("progress_percent", 0).coerceIn(0, 100),
                            status = obj.optString("status", "ACTIVE"),
                            deliverables = deliverables,
                        ),
                    )
                }
            }
        } catch (_: Exception) {
            emptyList()
        } finally {
            runCatching { conn?.disconnect() }
        }
    }

    companion object {
        private val DURATION_REGEX = Regex(
            "(\\d{1,2})\\s*(?:days?|din|dino|dinon|दिन|दिनों|दिवस)\\b",
            RegexOption.IGNORE_CASE,
        )
        private val AGENCY_TRIGGER_REGEX = Regex(
            "\\b(?:agency\\s+project|multi[-\\s]?day|autonomous\\s+mode|daily\\s+(?:posts?|blogs?|scripts?|thumbnails?|posters?|episodes?|updates?|content)|social\\s+media\\s+manage|handle\\s+(?:instagram|linkedin|twitter|x|social))\\b|(?:रोज़|रोजाना|डेली)\\s*(?:पोस्ट|ब्लॉग|स्क्रिप्ट|थंबनेल|पोस्टर|एपिसोड|अपडेट|कंटेंट)|(?:एजेंसी\\s+प्रोजेक्ट|ऑटोनॉमस\\s+मोड)",
            RegexOption.IGNORE_CASE,
        )
        private val SOCIAL_ROLE_REGEX = Regex(
            "\\b(?:instagram|insta|linkedin|twitter|social\\s+media|social\\s+manager|hashtags?|x\\s+posts?)\\b|सोशल\\s+मीडिया|इंस्टाग्राम|लिंक्डइन",
            RegexOption.IGNORE_CASE,
        )
        private val WRITER_ROLE_REGEX = Regex(
            "\\b(?:blog|blogs|script|scripts|ad\\s+copy|copywriting|content\\s+writer|articles?)\\b|ब्लॉग|स्क्रिप्ट|कंटेंट\\s+राइट",
            RegexOption.IGNORE_CASE,
        )
        private val DESIGN_ROLE_REGEX = Regex(
            "\\b(?:thumbnail|thumbnails|poster|posters|banner|graphic|graphics|logo|visual\\s+design)\\b|थंबनेल|पोस्टर|ग्राफिक|बैनर",
            RegexOption.IGNORE_CASE,
        )
        private val DEV_ROLE_REGEX = Regex(
            "\\b(?:web\\s+app|website|maintain\\s+app|app\\s+dev|android\\s+app|software|deployment|bug\\s+fix)\\b|वेबसाइट|वेब\\s+ऐप",
            RegexOption.IGNORE_CASE,
        )
        private val ANIMATOR_ROLE_REGEX = Regex(
            "\\b(?:2d\\s+animation|3d\\s+animation|animator|animation\\s+episodes?|cartoon\\s+series|cartoon\\s+episodes?|animated\\s+series)\\b|एनीमेशन|कार्टून\\s+एपिसोड",
            RegexOption.IGNORE_CASE,
        )
        private val QUESTION_GUARD_REGEX = Regex(
            "(?i)\\b(?:kya\\s+hai|what\\s+is|how\\s+to|kaise\\s+hota|meaning|explain)\\b|क्या\\s+है|कैसे\\s+होता",
        )
        private val WHITESPACE_REGEX = Regex("\\s+")

        /**
         * Detects a multi-day autonomous agency command from voice or chat text and
         * extracts `title`, `agentRole`, and `durationDays`. Returns null for normal queries.
         */
        fun parseMultiDayOrder(rawInput: String): ParsedAgencyOrder? {
            val cleaned = rawInput.trim()
            if (cleaned.length < 8) return null
            if (QUESTION_GUARD_REGEX.containsMatchIn(cleaned)) return null

            val durationMatch = DURATION_REGEX.find(cleaned)
            val hasAgencyTrigger = AGENCY_TRIGGER_REGEX.containsMatchIn(cleaned)

            val matchedRoles = buildList {
                if (SOCIAL_ROLE_REGEX.containsMatchIn(cleaned)) add("SOCIAL_MANAGER")
                if (WRITER_ROLE_REGEX.containsMatchIn(cleaned)) add("CONTENT_WRITER")
                if (DESIGN_ROLE_REGEX.containsMatchIn(cleaned)) add("GRAPHIC_DESIGNER")
                if (DEV_ROLE_REGEX.containsMatchIn(cleaned)) add("WEB_APP_DEV")
                if (ANIMATOR_ROLE_REGEX.containsMatchIn(cleaned)) add("ANIMATOR")
            }

            // Require either explicit agency trigger or explicit N-day duration paired with a division role
            if (!hasAgencyTrigger && (durationMatch == null || matchedRoles.isEmpty())) {
                return null
            }

            val durationDays = durationMatch?.groupValues?.get(1)?.toIntOrNull()?.coerceIn(1, 90) ?: 7
            val agentRole = when {
                matchedRoles.size == 1 -> matchedRoles.first()
                matchedRoles.size > 1 -> "ALL"
                else -> "ALL"
            }

            val roleTitle = when (agentRole) {
                "SOCIAL_MANAGER" -> "Social Media Campaign"
                "CONTENT_WRITER" -> "Daily Content Series"
                "GRAPHIC_DESIGNER" -> "Graphic Design Pack"
                "WEB_APP_DEV" -> "App Development & Maintenance"
                "ANIMATOR" -> "2D/3D Animation Series"
                else -> "Autonomous Agency Mission"
            }

            val conciseTitle = cleaned
                .replace(DURATION_REGEX, "")
                .replace(Regex("(?i)\\b(?:jarvis|jarvish|please|boss|sir|ke\\s+liye|for|start|run|handle|manage|banao|karo|shuru)\\b"), " ")
                .replace(WHITESPACE_REGEX, " ")
                .trim(' ', ':', '-', ',', '.')
                .take(56)
                .ifBlank { "$roleTitle ($durationDays Days)" }

            return ParsedAgencyOrder(
                title = conciseTitle,
                instructions = cleaned,
                agentRole = agentRole,
                durationDays = durationDays,
            )
        }
    }
}
