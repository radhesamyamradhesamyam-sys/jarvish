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

    @Volatile
    var onWebResult: ((query: String, text: String, source: String, emotion: String) -> Unit)? = null

    @Volatile
    var lastHttpError: String? = null
        private set

    fun hasActiveInternet(): Boolean = runCatching {
        val cm = appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            ?: return false
        val network = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(network) ?: return false
        caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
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
        val normGreeting = trimmed.lowercase(Locale.ROOT)
            .replace(Regex("[^\\p{L}\\p{M}\\p{N}\\s]"), " ")
            .replace(Regex("\\s+"), " ").trim()
        val greetSet = setOf(
            "hi", "hii", "hiii", "hiiii", "hy", "hyy", "hai", "haii", "haiii", "hay", "hayy",
            "hye", "hey", "heyy", "hello", "helo", "hlo", "hloo", "heloo", "helloo",
            "hellow", "helow", "heloww", "hullo", "hellu",
            "namaste", "namaskar", "pranam", "ram ram", "salam", "jarvis", "jarvish",
            "हेलो", "हैलो", "हलो", "हेल्लो", "हैलौ", "हाय", "हाई", "हे", "हई",
            "नमस्ते", "नमस्कार", "प्रणाम", "जार्विस", "जार्विश",
        )
        if (normGreeting in greetSet) {
            val isHindiScript = trimmed.any { it in '\u0900'..'\u097F' }
            val isHelloStyle = normGreeting in setOf(
                "hello", "helo", "hlo", "hloo", "heloo", "helloo", "hellow", "helow", "heloww",
                "hullo", "hellu", "namaste", "namaskar", "pranam", "ram ram", "salam",
                "हेलो", "हैलो", "हलो", "हेल्लो", "हैलौ", "नमस्ते", "नमस्कार", "प्रणाम",
            )
            return@withContext DataEngineResponse(
                text = com.example.core.JarvishGeminiBrain.nextRespectfulGreeting(
                    isHelloStyle = isHelloStyle,
                    isHindiScript = isHindiScript,
                    isEnglish = !preferHindi && !isHindiScript,
                ),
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

        val emit: (DataEngineResponse) -> DataEngineResponse = { res ->
            if (!res.isOffline && res.source != "none" && res.source != "local" && res.text.isNotBlank()) {
                runCatching { onWebResult?.invoke(trimmed, res.text, res.source, res.emotion) }
            }
            res
        }

        val lower = trimmed.lowercase(Locale.ROOT)
        val normalizedQuery = normalizeSearchQuery(trimmed)

        // 1. Live Weather (Open-Meteo, zero API key)
        if (isWeatherQuery(lower)) {
            val city = extractCityFromWeatherQuery(trimmed)
            fetchWeather(city, isVoiceMode)?.let { return@withContext emit(it) }
        }

        // 2. Live News (Google News RSS + Hacker News tech pulse, zero API key)
        if (isNewsQuery(lower)) {
            if (listOf("tech", "ai", "coding", "programming", "startup", "software", "dev").any { it in lower }) {
                fetchHackerNewsTop(if (isVoiceMode) 3 else 5, isVoiceMode)?.let { return@withContext emit(it) }
            }
            fetchNewsHeadlines(preferHindi = preferHindi, isVoiceMode = isVoiceMode)?.let {
                return@withContext emit(it)
            }
        }

        // 2b. Live Classic Books & Stories (Gutendex / Project Gutenberg + Open Library, zero API key)
        if (isBookOrStoryQuery(lower)) {
            val bookTopic = normalizedQuery.replace(Regex("(?i)(book|books|kitab|story|stories|kahani|kahaniyan|khani|summary|author|novel)"), "").trim()
                .ifBlank { "fables" }
            fetchGutendexBooks(bookTopic, isVoiceMode)?.let { return@withContext emit(it) }
            fetchOpenLibraryBooks(bookTopic, isVoiceMode)?.let { return@withContext emit(it) }
        }

        // 2c. Live Programming & Open-Source Code (StackOverflow + GitHub, zero API key)
        if (isCodingQuery(lower)) {
            fetchStackOverflow(normalizedQuery, isVoiceMode)?.let { return@withContext emit(it) }
            fetchGitHubRepos(normalizedQuery, isVoiceMode)?.let { return@withContext emit(it) }
        }

        // 3. Real DuckDuckGo Web Search (works for how-to, coding, stories, tutorials & phonetic Hinglish!)
        val webSearchCandidates = linkedSetOf(normalizedQuery, trimmed).filter { it.length >= 2 }
        for (q in webSearchCandidates) {
            fetchDuckDuckGoWebSearch(q, isVoiceMode = isVoiceMode)?.let { return@withContext emit(it) }
        }

        // 4. Wikipedia REST API (HI -> EN -> Search API fallback) using cleaned/normalized topic
        val topic = webLookupHelper.extractCleanTopic(normalizedQuery.ifBlank { trimmed })
        fetchWikipediaOrSearch(topic, preferHindi = preferHindi, isVoiceMode = isVoiceMode)?.let {
            return@withContext emit(it)
        }
        val rawTopic = webLookupHelper.extractCleanTopic(trimmed)
        if (!rawTopic.equals(topic, ignoreCase = true)) {
            fetchWikipediaOrSearch(rawTopic, preferHindi = preferHindi, isVoiceMode = isVoiceMode)?.let {
                return@withContext emit(it)
            }
        }

        // 5. DuckDuckGo Instant Answer API
        fetchDuckDuckGo(topic, isVoiceMode = isVoiceMode)?.let { return@withContext emit(it) }

        // 6. Google News RSS targeted topic search (live web headlines on any query)
        fetchGoogleNewsSearch(normalizedQuery, isVoiceMode = isVoiceMode)?.let { return@withContext emit(it) }

        DataEngineResponse(
            text = if (preferHindi) {
                "Sir, '$normalizedQuery' par abhi web se direct jawab nahi mil paya. Ek baar thoda chhota keyword (jaise '2d cartoon app' ya 'kotlin code') likh kar check kijiye."
            } else {
                "Couldn't find a direct web result for '$normalizedQuery', Sir. Try a shorter keyword and I'll search again."
            },
            source = "none",
            emotion = "SERIOUS",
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

    // ───────────── Real Zero-Key Web Search (DuckDuckGo HTML / Lite) ─────────────

    private fun fetchDuckDuckGoWebSearch(
        query: String,
        isVoiceMode: Boolean,
    ): DataEngineResponse? {
        if (query.length < 2) return null
        val encoded = encodeParam(query)
        val urls = listOf(
            "https://html.duckduckgo.com/html/?q=$encoded",
            "https://lite.duckduckgo.com/lite/?q=$encoded",
        )
        for (url in urls) {
            val html = executeBoundedGet(
                url = url,
                accept = "text/html,application/xhtml+xml;q=0.9,*/*;q=0.8",
                userAgent = BROWSER_LIKE_UA,
            ) ?: continue
            val results = parseDuckDuckGoSearchResults(html, limit = if (isVoiceMode) 2 else 3)
            if (results.isEmpty()) continue

            val reply = if (isVoiceMode) {
                val spoken = results.take(2).joinToString(". ") { item ->
                    val desc = item.snippet.takeIf { it.length >= 16 } ?: item.title
                    JarvishResponseFormatter.formatForVoice(desc, 26)
                }
                "Sir, web search ke mutabik: $spoken"
            } else {
                buildString {
                    append("Sir, '$query' ke liye live web search results:\n")
                    results.forEachIndexed { idx, item ->
                        append("${idx + 1}. ${item.title}")
                        if (item.snippet.isNotBlank()) {
                            append("\n   ${item.snippet}")
                        }
                        append('\n')
                    }
                }.trim()
            }
            return DataEngineResponse(text = reply, source = "Web Search", emotion = "NEUTRAL")
        }
        return null
    }

    private data class WebSearchItem(val title: String, val snippet: String)

    private fun parseDuckDuckGoSearchResults(html: String, limit: Int): List<WebSearchItem> {
        val titles = ArrayList<String>(limit + 2)
        val snippets = ArrayList<String>(limit + 2)

        // html.duckduckgo.com pattern
        DDG_HTML_TITLE_REGEX.findAll(html).forEach { m ->
            if (titles.size < limit + 2) {
                val t = cleanHtmlText(m.groupValues[1])
                if (t.length >= 4 && !t.startsWith("http", ignoreCase = true)) {
                    titles.add(t)
                }
            }
        }
        DDG_HTML_SNIPPET_REGEX.findAll(html).forEach { m ->
            if (snippets.size < limit + 2) {
                val s = cleanHtmlText(m.groupValues[1])
                if (s.length >= 12) snippets.add(s)
            }
        }

        // lite.duckduckgo.com fallback pattern
        if (titles.isEmpty()) {
            DDG_LITE_TITLE_REGEX.findAll(html).forEach { m ->
                if (titles.size < limit + 2) {
                    val t = cleanHtmlText(m.groupValues[1])
                    if (t.length >= 4 && !t.startsWith("http", ignoreCase = true)) {
                        titles.add(t)
                    }
                }
            }
        }
        if (snippets.isEmpty()) {
            DDG_LITE_SNIPPET_REGEX.findAll(html).forEach { m ->
                if (snippets.size < limit + 2) {
                    val s = cleanHtmlText(m.groupValues[1])
                    if (s.length >= 12) snippets.add(s)
                }
            }
        }

        val count = minOf(limit, maxOf(titles.size, snippets.size))
        if (count == 0) return emptyList()
        return buildList {
            for (i in 0 until count) {
                val title = titles.getOrNull(i).orEmpty()
                val snippet = snippets.getOrNull(i).orEmpty()
                if (title.isNotBlank() || snippet.isNotBlank()) {
                    add(
                        WebSearchItem(
                            title = title.ifBlank { snippet.take(70) }.take(140),
                            snippet = snippet.take(260),
                        ),
                    )
                }
            }
        }
    }

    private fun fetchGoogleNewsSearch(query: String, isVoiceMode: Boolean): DataEngineResponse? {
        if (query.length < 2) return null
        val encoded = encodeParam(query)
        val url = "https://news.google.com/rss/search?q=$encoded&hl=en-IN&gl=IN&ceid=IN:en"
        val xml = executeBoundedGet(url, accept = "application/rss+xml,application/xml,text/xml;q=0.9")
            ?: return null
        val titles = parseRssTitlesSafe(xml, if (isVoiceMode) 2 else 3)
        if (titles.isEmpty()) return null
        val reply = if (isVoiceMode) {
            "Sir, '$query' par taaza updates: ${titles.joinToString(". ")}."
        } else {
            buildString {
                append("Sir, '$query' par live web updates:\n")
                titles.forEachIndexed { idx, t -> append("${idx + 1}. $t\n") }
            }.trim()
        }
        return DataEngineResponse(text = reply, source = "Google News Search", emotion = "NEUTRAL")
    }

    // ───────────── Open Live Knowledge APIs (Zero API Key) ─────────────

    suspend fun fetchStackOverflow(query: String, isVoiceMode: Boolean = false): DataEngineResponse? =
        withContext(Dispatchers.IO) {
            val q = encodeParam(query.take(120))
            val url = "https://api.stackexchange.com/2.3/search/advanced?order=desc&sort=votes&q=$q&site=stackoverflow&pagesize=4&filter=default"
            val body = executeBoundedGet(url) ?: return@withContext null
            runCatching {
                val items = JSONObject(body).optJSONArray("items") ?: return@runCatching null
                if (items.length() == 0) return@runCatching null
                val lines = buildList {
                    for (i in 0 until minOf(items.length(), if (isVoiceMode) 2 else 4)) {
                        val obj = items.optJSONObject(i) ?: continue
                        val title = cleanHtmlText(obj.optString("title", ""))
                        val score = obj.optInt("score", 0)
                        val answered = if (obj.optBoolean("is_answered", false)) "Answered" else "Open"
                        val tagsArr = obj.optJSONArray("tags")
                        val tags = buildList {
                            if (tagsArr != null) {
                                for (t in 0 until minOf(tagsArr.length(), 3)) {
                                    add(tagsArr.optString(t))
                                }
                            }
                        }.joinToString(", ")
                        if (title.isNotBlank()) {
                            add("$title (Score $score · $answered${if (tags.isNotBlank()) " · $tags" else ""})")
                        }
                    }
                }
                if (lines.isEmpty()) return@runCatching null
                val reply = if (isVoiceMode) {
                    "StackOverflow par '$query' ke top solutions: ${lines.joinToString(". ")}."
                } else {
                    buildString {
                        append("Live StackOverflow Code Solutions ('$query'):\n")
                        lines.forEachIndexed { idx, l -> append("${idx + 1}. $l\n") }
                    }.trim()
                }
                DataEngineResponse(text = reply, source = "StackOverflow API", emotion = "HAPPY")
            }.getOrNull()
        }

    suspend fun fetchGitHubRepos(query: String, isVoiceMode: Boolean = false): DataEngineResponse? =
        withContext(Dispatchers.IO) {
            val q = encodeParam(query.take(100))
            val url = "https://api.github.com/search/repositories?q=$q&sort=stars&order=desc&per_page=4"
            val body = executeBoundedGet(url, accept = "application/vnd.github+json") ?: return@withContext null
            runCatching {
                val items = JSONObject(body).optJSONArray("items") ?: return@runCatching null
                if (items.length() == 0) return@runCatching null
                val lines = buildList {
                    for (i in 0 until minOf(items.length(), if (isVoiceMode) 2 else 4)) {
                        val obj = items.optJSONObject(i) ?: continue
                        val name = obj.optString("full_name", "")
                        val desc = obj.optString("description", "").take(110)
                        val lang = obj.optString("language", "")
                        val stars = obj.optInt("stargazers_count", 0)
                        if (name.isNotBlank()) {
                            add("$name ($lang · ★$stars)${if (desc.isNotBlank()) " — $desc" else ""}")
                        }
                    }
                }
                if (lines.isEmpty()) return@runCatching null
                val reply = if (isVoiceMode) {
                    "GitHub ke top projects: ${lines.joinToString(". ")}."
                } else {
                    buildString {
                        append("Live GitHub Open-Source Projects ('$query'):\n")
                        lines.forEachIndexed { idx, l -> append("${idx + 1}. $l\n") }
                    }.trim()
                }
                DataEngineResponse(text = reply, source = "GitHub API", emotion = "EXCITED")
            }.getOrNull()
        }

    suspend fun fetchGutendexBooks(query: String, isVoiceMode: Boolean = false): DataEngineResponse? =
        withContext(Dispatchers.IO) {
            val q = encodeParam(query.take(80))
            val url = "https://gutendex.com/books/?search=$q"
            val body = executeBoundedGet(url) ?: return@withContext null
            runCatching {
                val results = JSONObject(body).optJSONArray("results") ?: return@runCatching null
                if (results.length() == 0) return@runCatching null
                val lines = buildList {
                    for (i in 0 until minOf(results.length(), if (isVoiceMode) 2 else 4)) {
                        val obj = results.optJSONObject(i) ?: continue
                        val title = obj.optString("title", "").trim()
                        val authorsArr = obj.optJSONArray("authors")
                        val author = authorsArr?.optJSONObject(0)?.optString("name", "").orEmpty()
                        val subjectsArr = obj.optJSONArray("subjects")
                        val subject = subjectsArr?.optString(0, "").orEmpty().take(70)
                        val downloads = obj.optInt("download_count", 0)
                        if (title.isNotBlank()) {
                            add("$title${if (author.isNotBlank()) " by $author" else ""} ($downloads reads${if (subject.isNotBlank()) " · $subject" else ""})")
                        }
                    }
                }
                if (lines.isEmpty()) return@runCatching null
                val reply = if (isVoiceMode) {
                    "Classic books mil gayi: ${lines.joinToString(". ")}."
                } else {
                    buildString {
                        append("Live Classic Books & Stories (Project Gutenberg — '$query'):\n")
                        lines.forEachIndexed { idx, l -> append("${idx + 1}. $l\n") }
                    }.trim()
                }
                DataEngineResponse(text = reply, source = "Gutendex Books", emotion = "HAPPY")
            }.getOrNull()
        }

    suspend fun fetchOpenLibraryBooks(query: String, isVoiceMode: Boolean = false): DataEngineResponse? =
        withContext(Dispatchers.IO) {
            val q = encodeParam(query.take(80))
            val url = "https://openlibrary.org/search.json?q=$q&limit=4"
            val body = executeBoundedGet(url) ?: return@withContext null
            runCatching {
                val docs = JSONObject(body).optJSONArray("docs") ?: return@runCatching null
                if (docs.length() == 0) return@runCatching null
                val lines = buildList {
                    for (i in 0 until minOf(docs.length(), if (isVoiceMode) 2 else 4)) {
                        val obj = docs.optJSONObject(i) ?: continue
                        val title = obj.optString("title", "").trim()
                        val authors = obj.optJSONArray("author_name")
                        val author = authors?.optString(0, "").orEmpty()
                        val year = obj.optInt("first_publish_year", 0)
                        if (title.isNotBlank()) {
                            add("$title${if (author.isNotBlank()) " — $author" else ""}${if (year > 0) " ($year)" else ""}")
                        }
                    }
                }
                if (lines.isEmpty()) return@runCatching null
                val reply = if (isVoiceMode) {
                    "Open Library books: ${lines.joinToString(". ")}."
                } else {
                    buildString {
                        append("Live Open Library Books ('$query'):\n")
                        lines.forEachIndexed { idx, l -> append("${idx + 1}. $l\n") }
                    }.trim()
                }
                DataEngineResponse(text = reply, source = "Open Library API", emotion = "HAPPY")
            }.getOrNull()
        }

    suspend fun fetchHackerNewsTop(limit: Int = 5, isVoiceMode: Boolean = false): DataEngineResponse? =
        withContext(Dispatchers.IO) {
            val idsBody = executeBoundedGet("https://hacker-news.firebaseio.com/v0/topstories.json") ?: return@withContext null
            runCatching {
                val arr = org.json.JSONArray(idsBody)
                val count = minOf(arr.length(), limit.coerceIn(1, 6))
                val titles = buildList {
                    for (i in 0 until count) {
                        val id = arr.optLong(i, -1L)
                        if (id <= 0L) continue
                        val itemBody = executeBoundedGet("https://hacker-news.firebaseio.com/v0/item/$id.json") ?: continue
                        val item = JSONObject(itemBody)
                        val title = item.optString("title", "").trim()
                        val score = item.optInt("score", 0)
                        if (title.isNotBlank()) add("$title (▲$score)")
                    }
                }
                if (titles.isEmpty()) return@runCatching null
                val reply = if (isVoiceMode) {
                    "Global tech top stories: ${titles.joinToString(". ")}."
                } else {
                    buildString {
                        append("Live Global Tech & AI Pulse (Hacker News):\n")
                        titles.forEachIndexed { idx, t -> append("${idx + 1}. $t\n") }
                    }.trim()
                }
                DataEngineResponse(text = reply, source = "Hacker News API", emotion = "EXCITED")
            }.getOrNull()
        }

    suspend fun fetchWikipediaSummaryLive(topic: String, preferHindi: Boolean = false): DataEngineResponse? =
        withContext(Dispatchers.IO) {
            fetchWikipediaOrSearch(topic, preferHindi = preferHindi, isVoiceMode = false)
        }

    private fun isBookOrStoryQuery(lower: String): Boolean = listOf(
        "book", "books", "kitab", "novel", "author", "classic story",
        "fable", "panchatantra", "gutenberg", "literature", "storybook",
    ).any { lower.contains(it) }

    private fun isCodingQuery(lower: String): Boolean = listOf(
        "java ", "python", "c++", "cpp", "kotlin", "html", "css", "javascript", "typescript",
        "flutter", "dart", "sql", "rust", "github", "repo", "open source", "bug", "error",
        "exception", "syntax", "algorithm", "dsa", "stackoverflow", "compile", "api code",
    ).any { lower.contains(it) }

    // ───────────── Helpers ─────────────

    private fun executeBoundedGet(
        url: String,
        accept: String = "application/json",
        userAgent: String = USER_AGENT,
    ): String? = runCatching {
        val request = Request.Builder()
            .url(url)
            .header("User-Agent", userAgent)
            .header("Accept", accept)
            .header("Accept-Language", "en-IN,en;q=0.9,hi;q=0.8")
            .build()
        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) {
                lastHttpError = "HTTP ${response.code} (${url.substringAfter("://").substringBefore("/")})"
                return null
            }
            val body = response.body ?: return null
            val bytes = body.source().use { source ->
                source.request(MAX_RESPONSE_BYTES + 1)
                val size = minOf(source.buffer.size, MAX_RESPONSE_BYTES)
                source.buffer.readByteArray(size)
            }
            lastHttpError = null
            String(bytes, StandardCharsets.UTF_8)
        }
    }.onFailure { err ->
        lastHttpError = "${err.javaClass.simpleName}: ${err.message?.take(60).orEmpty()}"
    }.getOrNull()

    private fun cleanHtmlText(raw: String): String =
        raw.replace(HTML_TAG_REGEX, " ")
            .replace("&amp;", "&")
            .replace("&quot;", "\"")
            .replace("&#39;", "'")
            .replace("&#x27;", "'")
            .replace("&apos;", "'")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&nbsp;", " ")
            .replace("&hellip;", "...")
            .replace("&ndash;", "-")
            .replace("&mdash;", "-")
            .replace(MULTI_SPACE_REGEX, " ")
            .trim()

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
        private const val BROWSER_LIKE_UA =
            "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0 Mobile Safari/537.36"
        private const val DEFAULT_CITY = "New Delhi"
        private const val MAX_RESPONSE_BYTES = 1_500_000L
        private const val MAX_VOICE_WORDS = 36

        private val HTML_TAG_REGEX = Regex("<[^>]+>")
        private val CITATION_REGEX = Regex("\\[[^\\]]{1,24}\\]")
        private val MULTI_SPACE_REGEX = Regex("\\s+")
        private val DDG_HTML_TITLE_REGEX = Regex(
            """class="result__a"[^>]*>(.*?)</a>""",
            setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL),
        )
        private val DDG_HTML_SNIPPET_REGEX = Regex(
            """class="result__snippet"[^>]*>(.*?)</(?:a|div)>""",
            setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL),
        )
        private val DDG_LITE_TITLE_REGEX = Regex(
            """class='result-link'[^>]*>(.*?)</a>""",
            setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL),
        )
        private val DDG_LITE_SNIPPET_REGEX = Regex(
            """class='result-snippet'[^>]*>(.*?)</td>""",
            setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL),
        )

        private val HINGLISH_SPELLING_MAP = mapOf(
            "kartune" to "cartoon",
            "kartun" to "cartoon",
            "cartun" to "cartoon",
            "cortoon" to "cartoon",
            "bnana" to "how to make",
            "banana" to "how to make",
            "banaye" to "how to make",
            "bnaye" to "how to make",
            "banao" to "make",
            "bna" to "make",
            "animesh" to "animation",
            "animeshan" to "animation",
            "animetion" to "animation",
            "vidio" to "video",
            "vedio" to "video",
            "edting" to "editing",
            "editig" to "editing",
            "foto" to "photo",
            "fotor" to "photo",
            "kahani" to "story",
            "kahaniya" to "stories",
            "kahanian" to "stories",
            "codsh" to "code",
            "kod" to "code",
            "cod" to "code",
            "koding" to "coding",
            "kese" to "how to",
            "kaise" to "how to",
            "kase" to "how to",
            "sikho" to "learn",
            "sikhna" to "learn",
            "jankari" to "information",
            "jankaari" to "information",
            "deta" to "data",
            "mobail" to "mobile",
            "fon" to "phone",
            "foun" to "phone",
            "yutube" to "youtube",
            "utube" to "youtube",
            "gem" to "game",
            "gemes" to "games",
            "ap" to "app",
            "eps" to "apps",
            "paise" to "money",
            "kamana" to "earn",
            "kamaye" to "earn",
            "batao" to "",
            "bataiye" to "",
            "hai" to "",
            "he" to "",
            "hain" to "",
            "mujhe" to "",
            "hame" to "",
            "chahiye" to "",
            "karna" to "",
            "krna" to "",
            "kya" to "",
            "pls" to "",
            "please" to "",
        )

        /**
         * Normalizes phonetic Hinglish spelling typos (e.g. "kartune bnana hai 2d" -> "how to make 2d cartoon")
         * so zero-key web search and Wikipedia return real, high-relevance results.
         */
        fun normalizeSearchQuery(raw: String): String {
            val cleaned = raw.trim().lowercase(Locale.ROOT)
                .replace(Regex("[^\\p{L}\\p{N}\\s]"), " ")
                .replace(MULTI_SPACE_REGEX, " ")
                .trim()
            if (cleaned.isEmpty()) return ""
            var sawHowTo = false
            val mapped = mutableListOf<String>()
            for (token in cleaned.split(" ")) {
                val repl = HINGLISH_SPELLING_MAP[token] ?: token
                if (repl.isBlank()) continue
                if (repl == "how to" || repl == "how to make") {
                    if (!sawHowTo) {
                        mapped.add(0, repl)
                        sawHowTo = true
                    }
                } else {
                    mapped.add(repl)
                }
            }
            return mapped.joinToString(" ").replace(MULTI_SPACE_REGEX, " ").trim().ifBlank { cleaned }
        }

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
