package com.example.ai

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.ConnectionPool
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserFactory
import java.io.StringReader
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.util.Locale
import java.util.concurrent.TimeUnit

data class DataEngineResponse(
    val text: String,
    val source: String,
    val emotion: String = "NEUTRAL",
    val isOffline: Boolean = false,
)

/**
 * Tier 2: Self-contained zero-API-key live internet data engine for JARVIS.
 *
 * Uses OkHttp + Coroutines (Dispatchers.IO) to answer real-time queries without any key:
 *  1. Live Weather via Open-Meteo Geocoding + Forecast API
 *  2. Live News Headlines via Google News RSS feed (safe XmlPullParser)
 *  3. Knowledge & People Search via Hindi/English Wikipedia REST API (+ Search API fallback)
 *  4. General Fallback Search via DuckDuckGo Instant Answer API
 *  5. ConnectivityManager check so offline replies appear ONLY when truly offline
 */
class JarvishDataEngine(
    context: Context,
) {
    private val appContext: Context = context.applicationContext

    private val client: OkHttpClient = OkHttpClient.Builder()
        .connectionPool(ConnectionPool(6, 5, TimeUnit.MINUTES))
        .connectTimeout(5, TimeUnit.SECONDS)
        .readTimeout(8, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    private val webLookupHelper = UshaWebLookupClient()

    fun hasActiveInternet(): Boolean = runCatching {
        val cm = appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            ?: return false
        val network = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(network) ?: return false
        caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
    }.getOrDefault(false)

    suspend fun query(
        rawQuery: String,
        preferHindi: Boolean = true,
        isVoiceMode: Boolean = false,
    ): DataEngineResponse = withContext(Dispatchers.IO) {
        val trimmed = rawQuery.trim()
        if (trimmed.isEmpty()) {
            return@withContext DataEngineResponse(
                text = "Ji Sir, JARVIS hazir hai. Bataiye aaj kya mission hai?",
                source = "local",
                emotion = "HAPPY",
            )
        }

        if (!hasActiveInternet()) {
            return@withContext DataEngineResponse(
                text = if (preferHindi) {
                    "Sir, abhi phone mein internet connection band hai. Connection on hote hi main live data la dunga."
                } else {
                    "Sir, your device is currently offline. I'll fetch live data once internet connectivity returns."
                },
                source = "offline",
                emotion = "SERIOUS",
                isOffline = true,
            )
        }

        val lower = trimmed.lowercase(Locale.ROOT)

        // 1. Live Weather (Open-Meteo, zero API key)
        if (isWeatherQuery(lower)) {
            val city = extractCityFromWeatherQuery(trimmed)
            fetchWeather(city, isVoiceMode)?.let { return@withContext it }
        }

        // 2. Live News (Google News RSS, zero API key)
        if (isNewsQuery(lower)) {
            fetchNewsHeadlines(preferHindi = preferHindi, isVoiceMode = isVoiceMode)?.let {
                return@withContext it
            }
        }

        // 3. Wikipedia REST API (HI -> EN -> Search API fallback) + 4. DuckDuckGo Instant Answer
        val topic = webLookupHelper.extractCleanTopic(trimmed)
        fetchWikipediaOrSearch(topic, preferHindi = preferHindi, isVoiceMode = isVoiceMode)?.let {
            return@withContext it
        }

        fetchDuckDuckGo(topic, isVoiceMode = isVoiceMode)?.let { return@withContext it }

        DataEngineResponse(
            text = if (preferHindi) {
                "जी सर, आपकी बात समझ रहा हूँ। इस पर थोड़ा और बताइए, ताकि मैं बिल्कुल सटीक जानकारी या मदद दे सकूँ।"
            } else {
                "I hear you, Sir. Give me a little more context so I can give you the exact answer you need."
            },
            source = "none",
            emotion = "CARING",
        )
    }

    // ───────────── Live Weather (Open-Meteo) ─────────────

    suspend fun fetchWeather(cityQuery: String?, isVoiceMode: Boolean = false): DataEngineResponse? =
        withContext(Dispatchers.IO) {
            val targetCity = cityQuery?.trim()?.takeIf { it.length >= 2 } ?: DEFAULT_CITY
            val coords = geocodeCity(targetCity) ?: return@withContext null

            val url =
                "https://api.open-meteo.com/v1/forecast" +
                    "?latitude=${coords.latitude}&longitude=${coords.longitude}" +
                    "&current=temperature_2m,relative_humidity_2m,apparent_temperature,weather_code,wind_speed_10m" +
                    "&timezone=auto"
            val body = executeBoundedGet(url) ?: return@withContext null
            val json = runCatching { JSONObject(body) }.getOrNull() ?: return@withContext null
            val current = json.optJSONObject("current") ?: return@withContext null

            val temp = current.optDouble("temperature_2m", Double.NaN)
            val feelsLike = current.optDouble("apparent_temperature", Double.NaN)
            val humidity = current.optInt("relative_humidity_2m", -1)
            val wind = current.optDouble("wind_speed_10m", Double.NaN)
            val code = current.optInt("weather_code", -1)
            if (!temp.isFinite()) return@withContext null

            val condition = describeWmoCode(code)
            val reply = if (isVoiceMode) {
                "Sir, ${coords.displayName} mein abhi ${formatTemp(temp)} degree Celsius hai aur mausam $condition hai."
            } else {
                buildString {
                    append("Sir, ${coords.displayName} ka live mausam update:\n")
                    append("• Temperature: ${formatTemp(temp)}°C")
                    if (feelsLike.isFinite()) append(" (feels like ${formatTemp(feelsLike)}°C)")
                    append('\n')
                    append("• Condition: $condition")
                    if (humidity in 0..100) append("\n• Humidity: $humidity%")
                    if (wind.isFinite()) append("\n• Wind: ${formatTemp(wind)} km/h")
                }
            }
            DataEngineResponse(text = reply, source = "Open-Meteo", emotion = "NEUTRAL")
        }

    private data class GeoLocation(val displayName: String, val latitude: Double, val longitude: Double)

    private fun geocodeCity(city: String): GeoLocation? {
        val encoded = encodeParam(city)
        val url = "https://geocoding-api.open-meteo.com/v1/search?name=$encoded&count=1&language=en&format=json"
        val body = executeBoundedGet(url) ?: return null
        val json = runCatching { JSONObject(body) }.getOrNull() ?: return null
        val results = json.optJSONArray("results") ?: return null
        if (results.length() == 0) return null
        val first = results.optJSONObject(0) ?: return null
        val lat = first.optDouble("latitude", Double.NaN)
        val lon = first.optDouble("longitude", Double.NaN)
        if (!lat.isFinite() || !lon.isFinite()) return null
        val name = first.optString("name", city).trim().ifBlank { city }
        val country = first.optString("country", "").trim()
        val label = if (country.isNotEmpty() && !name.equals(country, ignoreCase = true)) "$name, $country" else name
        return GeoLocation(displayName = label, latitude = lat, longitude = lon)
    }

    // ───────────── Live News (Google News RSS) ─────────────

    suspend fun fetchNewsHeadlines(
        preferHindi: Boolean = true,
        isVoiceMode: Boolean = false,
        maxItems: Int = 5,
    ): DataEngineResponse? = withContext(Dispatchers.IO) {
        val rssUrl = if (preferHindi) {
            "https://news.google.com/rss?hl=hi&gl=IN&ceid=IN:hi"
        } else {
            "https://news.google.com/rss?hl=en-IN&gl=IN&ceid=IN:en"
        }
        val xml = executeBoundedGet(rssUrl, accept = "application/rss+xml,application/xml,text/xml;q=0.9")
            ?: return@withContext null

        val headlines = parseRssTitlesSafe(xml, maxItems.coerceIn(1, 8))
        if (headlines.isEmpty()) return@withContext null

        val reply = if (isVoiceMode) {
            val spoken = headlines.take(3).joinToString(". ")
            "Sir, aaj ki taaza headlines: $spoken."
        } else {
            buildString {
                append("Sir, aaj ki top headlines:\n")
                headlines.forEachIndexed { idx, title ->
                    append("${idx + 1}. $title\n")
                }
            }.trim()
        }
        DataEngineResponse(text = reply, source = "Google News RSS", emotion = "NEUTRAL")
    }

    private fun parseRssTitlesSafe(xml: String, limit: Int): List<String> {
        // Reject entity declarations before parsing to guard against XML expansion attacks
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

            val results = mutableListOf<String>()
            var insideItem = false
            var insideTitle = false
            var event = parser.eventType
            while (event != XmlPullParser.END_DOCUMENT && results.size < limit) {
                when (event) {
                    XmlPullParser.START_TAG -> {
                        val name = parser.name.orEmpty().lowercase(Locale.ROOT)
                        if (name == "item") insideItem = true
                        if (insideItem && name == "title") insideTitle = true
                    }
                    XmlPullParser.TEXT -> {
                        if (insideItem && insideTitle) {
                            val title = parser.text.orEmpty()
                                .replace(HTML_TAG_REGEX, " ")
                                .replace(MULTI_SPACE_REGEX, " ")
                                .trim()
                            if (title.length >= 6) {
                                results.add(title)
                            }
                            insideTitle = false
                        }
                    }
                    XmlPullParser.END_TAG -> {
                        val name = parser.name.orEmpty().lowercase(Locale.ROOT)
                        if (name == "title") insideTitle = false
                        if (name == "item") insideItem = false
                    }
                }
                event = parser.next()
            }
            results
        }.getOrDefault(emptyList())
    }

    // ───────────── Knowledge & People Search (Wikipedia + Search API) ─────────────

    private fun fetchWikipediaOrSearch(
        topic: String,
        preferHindi: Boolean,
        isVoiceMode: Boolean,
    ): DataEngineResponse? {
        if (topic.length < 2) return null
        val langs = if (preferHindi) listOf("hi", "en") else listOf("en", "hi")

        for (lang in langs) {
            fetchWikipediaSummary(topic, lang, isVoiceMode)?.let { return it }
        }
        for (lang in langs) {
            val matchedTitle = searchWikipediaTopTitle(topic, lang) ?: continue
            fetchWikipediaSummary(matchedTitle, lang, isVoiceMode)?.let { return it }
        }
        return null
    }

    private fun fetchWikipediaSummary(
        titleOrTopic: String,
        lang: String,
        isVoiceMode: Boolean,
    ): DataEngineResponse? {
        val encoded = encodePathSegment(titleOrTopic.replace(' ', '_'))
        val url = "https://$lang.wikipedia.org/api/rest_v1/page/summary/$encoded"
        val body = executeBoundedGet(url) ?: return null
        val json = runCatching { JSONObject(body) }.getOrNull() ?: return null
        val pageType = json.optString("type").lowercase(Locale.ROOT)
        if (pageType == "disambiguation" || pageType == "no-extract") return null

        val title = json.optString("title").trim().ifBlank { titleOrTopic }
        val extract = json.optString("extract").trim()
        if (extract.length < 20) return null

        val formatted = formatSummary(title, extract, isVoiceMode)
        return DataEngineResponse(
            text = formatted,
            source = if (lang == "hi") "Wikipedia (HI)" else "Wikipedia (EN)",
            emotion = "NEUTRAL",
        )
    }

    private fun searchWikipediaTopTitle(query: String, lang: String): String? {
        val encoded = encodeParam(query)
        val url = "https://$lang.wikipedia.org/w/api.php?action=query&list=search&srsearch=$encoded&srlimit=1&utf8=1&format=json"
        val body = executeBoundedGet(url) ?: return null
        val json = runCatching { JSONObject(body) }.getOrNull() ?: return null
        val results = json.optJSONObject("query")?.optJSONArray("search") ?: return null
        if (results.length() == 0) return null
        return results.optJSONObject(0)?.optString("title")?.trim()?.takeIf { it.length >= 2 }
    }

    // ───────────── Fallback Search (DuckDuckGo Instant Answer) ─────────────

    private fun fetchDuckDuckGo(query: String, isVoiceMode: Boolean): DataEngineResponse? {
        if (query.length < 2) return null
        val encoded = encodeParam(query)
        val url = "https://api.duckduckgo.com/?q=$encoded&format=json&no_html=1&skip_disambig=1"
        val body = executeBoundedGet(url) ?: return null
        val json = runCatching { JSONObject(body) }.getOrNull() ?: return null

        val heading = json.optString("Heading").trim().ifBlank { query }
        val abstractText = json.optString("AbstractText").trim()
        if (abstractText.length >= 20) {
            return DataEngineResponse(
                text = formatSummary(heading, abstractText, isVoiceMode),
                source = json.optString("AbstractSource").ifBlank { "DuckDuckGo" },
                emotion = "NEUTRAL",
            )
        }
        val answer = json.optString("Answer").trim()
        if (answer.isNotEmpty()) {
            return DataEngineResponse(
                text = "Sir, mere database ke mutabik: $answer",
                source = "DuckDuckGo",
                emotion = "NEUTRAL",
            )
        }
        return null
    }

    // ───────────── Helpers ─────────────

    private fun executeBoundedGet(
        url: String,
        accept: String = "application/json",
    ): String? = runCatching {
        val request = Request.Builder()
            .url(url)
            .header("User-Agent", USER_AGENT)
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

    private fun formatSummary(title: String, rawExtract: String, isVoiceMode: Boolean): String {
        val cleaned = rawExtract
            .replace(HTML_TAG_REGEX, " ")
            .replace(CITATION_REGEX, "")
            .replace(MULTI_SPACE_REGEX, " ")
            .trim()
        val sentences = JarvishResponseFormatter.splitIntoSentences(cleaned)
        val picked = if (isVoiceMode) {
            JarvishResponseFormatter.formatForVoice(sentences.take(2).joinToString(" "), MAX_VOICE_WORDS)
        } else {
            sentences.take(3).joinToString(" ").trim()
        }
        return "Sir, mere database ke mutabik $title: $picked"
    }

    private fun isWeatherQuery(lower: String): Boolean =
        WEATHER_KEYWORDS.any { lower.contains(it) }

    private fun isNewsQuery(lower: String): Boolean =
        NEWS_KEYWORDS.any { lower.contains(it) }

    private fun extractCityFromWeatherQuery(raw: String): String? {
        val match = CITY_EXTRACT_REGEX.find(raw.trim().trimEnd('?', '.', '!', '।'))
        val rawCity = match?.groupValues?.getOrNull(1)?.takeIf { it.isNotBlank() }
            ?: match?.groupValues?.getOrNull(2)
        val candidate = rawCity
            ?.replace(Regex("\\b(?:ka|ki|ke|mein|me|aaj|today|now|live|please|batao|bataiye)\\b", RegexOption.IGNORE_CASE), "")
            ?.replace(MULTI_SPACE_REGEX, " ")
            ?.trim()
        return candidate?.takeIf { it.length >= 2 }
    }

    private fun encodeParam(value: String): String =
        URLEncoder.encode(value.trim(), StandardCharsets.UTF_8.name())

    private fun encodePathSegment(value: String): String =
        URLEncoder.encode(value.trim(), StandardCharsets.UTF_8.name()).replace("+", "%20")

    private fun formatTemp(value: Double): String =
        if (value == value.toLong().toDouble()) value.toLong().toString() else String.format(Locale.US, "%.1f", value)

    private fun describeWmoCode(code: Int): String = when (code) {
        0 -> "saaf aasmaan (Clear)"
        1, 2 -> "halke badal (Partly cloudy)"
        3 -> "badal chhaye hue (Overcast)"
        45, 48 -> "kohra (Foggy)"
        51, 53, 55, 56, 57 -> "halki boonda-baandi (Drizzle)"
        61, 63, 65, 66, 67 -> "barish (Rain)"
        71, 73, 75, 77 -> "barf-bari (Snow)"
        80, 81, 82 -> "tez barish ke jhonke (Rain showers)"
        95, 96, 99 -> "aandhi-toofan aur bijli (Thunderstorm)"
        else -> "normal"
    }

    companion object {
        private const val USER_AGENT = "JarvishAssistant/1.0 (Android; zero-key-data-engine)"
        private const val DEFAULT_CITY = "New Delhi"
        private const val MAX_RESPONSE_BYTES = 1_500_000L
        private const val MAX_VOICE_WORDS = 36

        private val HTML_TAG_REGEX = Regex("<[^>]+>")
        private val CITATION_REGEX = Regex("\\[[^\\]]{1,24}\\]")
        private val MULTI_SPACE_REGEX = Regex("\\s+")

        private val WEATHER_KEYWORDS = listOf(
            "weather", "mausam", "mosam", "temperature", "temp ", "forecast",
            "barish", "rain today", "garmi", "sardi", "मौसम", "तापमान", "बारिश",
        )
        private val NEWS_KEYWORDS = listOf(
            "news", "khabar", "samachar", "headline", "headlines",
            "breaking", "taaza khabar", "aaj ki khabar", "समाचार", "खबर", "न्यूज़",
        )
        private val CITY_EXTRACT_REGEX = Regex(
            "(?:in|at|for|of)\\s+([\\p{L}\\s]{2,32})$|^([\\p{L}\\s]{2,28})\\s+(?:ka|ki|ke|mein|me)\\s+(?:weather|mausam|mosam|temperature)",
            RegexOption.IGNORE_CASE,
        )
    }
}
