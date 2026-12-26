package com.example.training

import android.content.Context
import android.net.Uri
import android.util.Log
import com.example.ai.JarvishDataEngine
import com.example.brain.JarvishKnowledgeBase
import com.example.brain.JarvishUnifiedCore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.URI
import java.nio.charset.StandardCharsets
import java.util.Locale

data class WebHarvestResult(
    val sourceLabel: String,
    val urlsProcessed: Int,
    val chunksAdded: Int,
    val totalDbChunks: Int,
    val summary: String,
)

/**
 * Privacy-safe, zero-API-key Browser & Web Data Harvester for Jarvish.
 *
 * Lets the user genuinely bring 70–90% of *their useful* browser & web knowledge into
 * Jarvish's offline Room RAG + Unified Core Mind — without violating Android privacy
 * rules or scraping private Chrome databases:
 *  1. Share-to-Jarvish (`ACTION_SEND` text/plain from Chrome/Google/YouTube/Wikipedia).
 *  2. Zero-permission file import (`OpenDocument`): Chrome/Edge/Firefox `bookmarks.html`,
 *     Google Takeout `BrowserHistory.json` / `MyActivity.json`, `.txt`, `.md`, `.csv`, `.json`.
 *  3. Live multi-source Deep Topic Crawl (Wikipedia + DuckDuckGo + GitHub/StackOverflow + Books).
 *  4. Direct URL reading & permanent offline caching.
 */
class JarvishWebHarvester private constructor(context: Context) {

    private val appContext = context.applicationContext
    private val knowledgeBase = JarvishKnowledgeBase(appContext)
    private val unifiedCore = JarvishUnifiedCore.getInstance(appContext)
    private val dataEngine = JarvishDataEngine(appContext)

    /**
     * Harvests a single public HTTP/HTTPS webpage safely into Room RAG and links it in Core Mind.
     */
    suspend fun harvestUrl(rawUrl: String, topicHint: String? = null): WebHarvestResult = withContext(Dispatchers.IO) {
        val cleanUrl = extractFirstUrl(rawUrl) ?: rawUrl.trim()
        val uri = runCatching { URI(cleanUrl) }.getOrNull()
        val scheme = uri?.scheme?.lowercase(Locale.ROOT)
        if (uri == null || (scheme != "http" && scheme != "https")) {
            val total = runCatching { knowledgeBase.countFlow.first() }.getOrDefault(0)
            return@withContext WebHarvestResult(
                sourceLabel = "Invalid URL",
                urlsProcessed = 0,
                chunksAdded = 0,
                totalDbChunks = total,
                summary = "Sir, valid http/https link bhejein (jaise https://en.wikipedia.org/...).",
            )
        }

        val host = uri.host.orEmpty().removePrefix("www.")
        val topic = (topicHint?.takeIf { it.isNotBlank() } ?: inferTopicFromText("$host ${uri.path}")).lowercase(Locale.ROOT)
        val added = knowledgeBase.learnUrl(topic = topic, url = cleanUrl)
        val total = runCatching { knowledgeBase.countFlow.first() }.getOrDefault(0)

        if (added > 0) {
            unifiedCore.recordEpisodeAsync(
                domain = topic,
                intent = "Saved webpage from $host",
                targetAppOrSource = cleanUrl.take(72),
                stepsSummary = "Read & indexed +$added chunks into offline Core Memory",
                succeeded = true,
            )
            runCatching { unifiedCore.consolidateAllMemories() }
        }

        val msg = if (added > 0) {
            "Web page memory mein save ho gaya!\n• Site: $host\n• Topic: $topic\n• Naye chunks: +$added\n• Total offline Knowledge DB: $total chunks\n\nAb yeh jankari offline bhi yaad rahegi!"
        } else {
            "Sir, '$host' se readable text nahi mil paya (site login/JS-only ho sakti hai ya internet slow hai). Text copy karke bhejoge to main turant yaad kar lunga."
        }
        WebHarvestResult(host, 1, added, total, msg)
    }

    /**
     * Handles Chrome / Google "Share -> Jarvish" text or pasted notes containing links/articles.
     */
    suspend fun ingestSharedText(rawText: String, topicHint: String? = null): WebHarvestResult = withContext(Dispatchers.IO) {
        val text = rawText.trim()
        if (text.isBlank()) {
            val total = runCatching { knowledgeBase.countFlow.first() }.getOrDefault(0)
            return@withContext WebHarvestResult("Empty", 0, 0, total, "Share kiya hua text khaali tha, Sir.")
        }

        val urls = URL_REGEX.findAll(text).map { it.value.trimEnd('.', ',', ')', ']') }.distinct().take(MAX_SHARED_URLS).toList()
        var added = 0
        var urlsRead = 0
        val topic = (topicHint ?: inferTopicFromText(text)).lowercase(Locale.ROOT)

        // Save any accompanying title/summary text right away (works even offline)
        if (text.length >= 25) {
            added += knowledgeBase.learnText(topic = topic, source = "browser_share", text = text.take(MAX_IMPORT_TEXT_CHARS))
        }

        // Safely fetch readable webpage body for up to 3 shared URLs if internet is active
        if (dataEngine.hasActiveInternet()) {
            for (u in urls) {
                val c = runCatching { knowledgeBase.learnUrl(topic = inferTopicFromText(u).ifBlank { topic }, url = u) }.getOrDefault(0)
                if (c > 0) {
                    added += c
                    urlsRead++
                }
            }
        }

        val total = runCatching { knowledgeBase.countFlow.first() }.getOrDefault(0)
        if (added > 0) {
            unifiedCore.recordEpisodeAsync(
                domain = topic,
                intent = "Chrome/Browser Share (${urls.size} link)",
                targetAppOrSource = urls.firstOrNull()?.take(70) ?: "shared_text",
                stepsSummary = "Ingested +$added chunks (pages read: $urlsRead)",
                succeeded = true,
            )
            runCatching { unifiedCore.consolidateAllMemories() }
        }

        val summary = buildString {
            append("Browser Share → Jarvish Core Memory Save!\n")
            append("• Topic: $topic\n")
            if (urls.isNotEmpty()) append("• Links read: $urlsRead/${urls.size}\n")
            append("• Naye chunks saved: +$added\n")
            append("• Total offline Knowledge DB: $total chunks")
        }
        WebHarvestResult("Browser Share", urlsRead, added, total, summary)
    }

    /**
     * Imports user-exported browser & knowledge files via Android SAF `OpenDocument` URI:
     * - Chrome / Firefox / Edge `bookmarks.html`
     * - Google Takeout `BrowserHistory.json` / `MyActivity.json`
     * - Plain `.txt`, `.md`, `.csv`, `.json`
     */
    suspend fun importBrowserExportFromUri(uri: Uri, displayNameHint: String = ""): WebHarvestResult = withContext(Dispatchers.IO) {
        val raw = readTextFromUri(uri, MAX_FILE_READ_CHARS)
        if (raw.isBlank()) {
            val total = runCatching { knowledgeBase.countFlow.first() }.getOrDefault(0)
            return@withContext WebHarvestResult(
                sourceLabel = displayNameHint.ifBlank { "File" },
                urlsProcessed = 0,
                chunksAdded = 0,
                totalDbChunks = total,
                summary = "File padhi nahi ja saki ya khaali hai, Sir.",
            )
        }

        val lowerName = displayNameHint.lowercase(Locale.ROOT)
        val trimmedStart = raw.trimStart().take(300).lowercase(Locale.ROOT)

        val (label, urls, addedChunks) = when {
            lowerName.endsWith(".html") || lowerName.endsWith(".htm") || "netscape-bookmark-file" in trimmedStart || "<a href=" in raw.lowercase(Locale.ROOT).take(4000) ->
                parseBookmarksHtml(raw)
            lowerName.endsWith(".json") || trimmedStart.startsWith("{") || trimmedStart.startsWith("[") ->
                parseTakeoutOrJson(raw, displayNameHint)
            else -> {
                val topic = inferTopicFromText("$displayNameHint ${raw.take(600)}")
                val c = knowledgeBase.learnText(topic = topic, source = "file_import:${displayNameHint.take(40)}", text = raw)
                Triple("Text/Notes Import", emptyList(), c)
            }
        }

        var totalAdded = addedChunks
        var fetchedPages = 0
        // Fetch top public bookmark/history URLs safely when online so Jarvish learns full pages, not just titles
        if (urls.isNotEmpty() && dataEngine.hasActiveInternet()) {
            for (u in urls.take(MAX_IMPORT_FETCH_URLS)) {
                val c = runCatching { knowledgeBase.learnUrl(topic = inferTopicFromText(u), url = u) }.getOrDefault(0)
                if (c > 0) {
                    totalAdded += c
                    fetchedPages++
                }
            }
        }

        val totalDb = runCatching { knowledgeBase.countFlow.first() }.getOrDefault(0)
        if (totalAdded > 0) {
            unifiedCore.recordEpisodeAsync(
                domain = "knowledge",
                intent = "$label ($displayNameHint)",
                targetAppOrSource = displayNameHint.ifBlank { label },
                stepsSummary = "Imported +$totalAdded chunks · ${urls.size} links found · $fetchedPages pages fetched",
                succeeded = true,
            )
            runCatching { unifiedCore.consolidateAllMemories() }
        }

        val summary = buildString {
            append("$label Complete!\n\n")
            if (urls.isNotEmpty()) {
                append("• Links extracted: ${urls.size} (top $fetchedPages full pages downloaded & saved)\n")
            }
            append("• Naye knowledge chunks: +$totalAdded\n")
            append("• Total offline Room RAG DB: $totalDb chunks\n\n")
            append("Ab yeh saari browser/notes knowledge aapke offline Core Mind mein permanently jud chuki hai!")
        }
        WebHarvestResult(label, fetchedPages, totalAdded, totalDb, summary)
    }

    /**
     * Multi-source live deep topic crawl across Wikipedia, DuckDuckGo, GitHub, StackOverflow & Books.
     * Permanently caches everything found into Room RAG + Unified Core Mind.
     */
    suspend fun deepCrawlTopic(rawTopic: String, preferHindi: Boolean = false): WebHarvestResult = withContext(Dispatchers.IO) {
        val topic = rawTopic.trim()
        if (topic.isBlank()) {
            val total = runCatching { knowledgeBase.countFlow.first() }.getOrDefault(0)
            return@withContext WebHarvestResult("Deep Crawl", 0, 0, total, "Sir, kaunsa topic browser/web se deep crawl karna hai?")
        }
        if (!dataEngine.hasActiveInternet()) {
            val total = runCatching { knowledgeBase.countFlow.first() }.getOrDefault(0)
            return@withContext WebHarvestResult(
                "Offline",
                0,
                0,
                total,
                "Internet OFF hai, Sir. Wi-Fi/Data ON karke '$topic deep crawl karo' bolein.",
            )
        }

        val bucket = inferTopicFromText(topic)
        var added = 0
        val sources = linkedSetOf<String>()

        dataEngine.fetchWikipediaSummaryLive(topic, preferHindi = false)?.let {
            added += knowledgeBase.learnText(bucket, "crawl:${it.source}", "$topic\n${it.text}")
            sources.add(it.source)
        }
        dataEngine.query(topic, preferHindi = preferHindi, isVoiceMode = false)
            .takeIf { !it.isOffline && it.source != "none" && it.text.length > 35 }
            ?.let {
                added += knowledgeBase.learnText(bucket, "crawl:${it.source}", "$topic\n${it.text}")
                sources.add(it.source)
            }
        dataEngine.fetchGitHubRepos(topic, false)?.let {
            added += knowledgeBase.learnText(bucket, "crawl:${it.source}", it.text)
            sources.add(it.source)
        }
        dataEngine.fetchStackOverflow(topic, false)?.let {
            added += knowledgeBase.learnText(bucket, "crawl:${it.source}", it.text)
            sources.add(it.source)
        }
        dataEngine.fetchOpenLibraryBooks(topic, false)?.let {
            added += knowledgeBase.learnText(bucket, "crawl:${it.source}", it.text)
            sources.add(it.source)
        }

        val totalDb = runCatching { knowledgeBase.countFlow.first() }.getOrDefault(0)
        if (added > 0) {
            unifiedCore.recordEpisodeAsync(
                domain = bucket,
                intent = "Deep Web Crawl: $topic",
                targetAppOrSource = sources.joinToString(", "),
                stepsSummary = "Saved +$added multi-source chunks",
                succeeded = true,
            )
            runCatching { unifiedCore.consolidateAllMemories() }
        }

        val summary = buildString {
            append("Deep Web Crawl Complete — '$topic'\n")
            append("• Sources scanned: ${sources.joinToString(", ").ifBlank { "No live match" }}\n")
            append("• Naye chunks saved: +$added\n")
            append("• Total offline Knowledge DB: $totalDb chunks")
        }
        WebHarvestResult("Deep Crawl", sources.size, added, totalDb, summary)
    }

    private suspend fun parseBookmarksHtml(html: String): Triple<String, List<String>, Int> {
        val entries = mutableListOf<String>()
        val urls = linkedSetOf<String>()
        for (m in HTML_BOOKMARK_REGEX.findAll(html)) {
            val url = m.groupValues[1].trim()
            val title = m.groupValues[2].replace(HTML_TAG_REGEX, "").replace("&amp;", "&").trim()
            if (url.startsWith("http://") || url.startsWith("https://")) {
                urls.add(url)
                if (title.length >= 2) {
                    entries.add("• $title — $url")
                }
            }
            if (urls.size >= MAX_BOOKMARK_INDEX_ITEMS) break
        }
        val combined = entries.joinToString("\n")
        val added = if (combined.isNotBlank()) {
            knowledgeBase.learnText(topic = "browser_bookmarks", source = "chrome_bookmarks_html", text = combined)
        } else 0
        return Triple("Chrome/Browser Bookmarks Import", urls.toList(), added)
    }

    private suspend fun parseTakeoutOrJson(raw: String, fileName: String): Triple<String, List<String>, Int> {
        val urls = linkedSetOf<String>()
        val lines = mutableListOf<String>()
        runCatching {
            val trimmed = raw.trimStart()
            if (trimmed.startsWith("{")) {
                val obj = JSONObject(trimmed)
                val historyArr = obj.optJSONArray("Browser History")
                if (historyArr != null) {
                    for (i in 0 until minOf(historyArr.length(), MAX_BOOKMARK_INDEX_ITEMS)) {
                        val item = historyArr.optJSONObject(i) ?: continue
                        val title = item.optString("title").trim()
                        val url = item.optString("url").trim()
                        if (url.startsWith("http")) {
                            urls.add(url)
                            lines.add("• ${title.ifBlank { url }} — $url")
                        }
                    }
                } else {
                    extractUrlsAndTitlesFromText(raw, urls, lines)
                }
            } else {
                val arr = JSONArray(trimmed)
                for (i in 0 until minOf(arr.length(), MAX_BOOKMARK_INDEX_ITEMS)) {
                    val item = arr.optJSONObject(i) ?: continue
                    val title = item.optString("title").ifBlank { item.optString("header") }.trim()
                    val url = item.optString("titleUrl").ifBlank { item.optString("url") }.trim()
                    if (url.startsWith("http")) {
                        urls.add(url)
                        lines.add("• ${title.ifBlank { url }} — $url")
                    } else if (title.length >= 4) {
                        lines.add("• $title")
                    }
                }
            }
        }.onFailure {
            extractUrlsAndTitlesFromText(raw, urls, lines)
        }

        val payload = if (lines.isNotEmpty()) lines.joinToString("\n") else raw.take(MAX_IMPORT_TEXT_CHARS)
        val added = knowledgeBase.learnText(
            topic = "browser_history",
            source = "takeout:${fileName.take(40)}",
            text = payload,
        )
        return Triple("Google Takeout / JSON History Import", urls.toList(), added)
    }

    private fun extractUrlsAndTitlesFromText(raw: String, urls: MutableSet<String>, lines: MutableList<String>) {
        URL_REGEX.findAll(raw).take(MAX_BOOKMARK_INDEX_ITEMS).forEach { m ->
            val u = m.value.trimEnd('.', ',', ')', ']', '"')
            if (urls.add(u)) lines.add("• $u")
        }
    }

    private fun readTextFromUri(uri: Uri, maxChars: Int): String = try {
        appContext.contentResolver.openInputStream(uri)?.use { stream ->
            BufferedReader(InputStreamReader(stream, StandardCharsets.UTF_8)).use { reader ->
                val sb = StringBuilder()
                val buf = CharArray(4096)
                while (sb.length < maxChars) {
                    val n = reader.read(buf, 0, minOf(buf.size, maxChars - sb.length))
                    if (n <= 0) break
                    sb.append(buf, 0, n)
                }
                sb.toString()
            }
        }.orEmpty()
    } catch (t: Throwable) {
        Log.w(TAG, "Failed reading imported URI", t)
        ""
    }

    private fun inferTopicFromText(text: String): String {
        val lower = text.lowercase(Locale.ROOT)
        return when {
            "java" in lower && "javascript" !in lower -> "java"
            "python" in lower -> "python"
            "c++" in lower || "cpp" in lower -> "cpp"
            "html" in lower || "css" in lower || "javascript" in lower -> "html"
            "kotlin" in lower || "android" in lower -> "kotlin"
            listOf("youtube", "upload", "seo", "studio").any { it in lower } -> "upload"
            listOf("pubg", "bgmi", "free fire", "gta", "rockstar", "game").any { it in lower } -> "games"
            listOf("2d", "3d", "4k", "animation", "capcut", "blender", "video").any { it in lower } -> "animation"
            listOf("story", "kahani", "book", "gutenberg", "novel").any { it in lower } -> "stories"
            listOf("setting", "fps", "developer", "optimize").any { it in lower } -> "settings"
            listOf("news", "tech", "ai", "latest").any { it in lower } -> "news"
            else -> "web_research"
        }
    }

    companion object {
        private const val TAG = "JarvishWebHarvester"
        private const val MAX_FILE_READ_CHARS = 450_000
        private const val MAX_IMPORT_TEXT_CHARS = 120_000
        private const val MAX_BOOKMARK_INDEX_ITEMS = 500
        private const val MAX_IMPORT_FETCH_URLS = 8
        private const val MAX_SHARED_URLS = 3

        private val URL_REGEX = Regex("https?://[\\w\\-._~:/?#\\[\\]@!$&'()*+,;=%]+", RegexOption.IGNORE_CASE)
        private val HTML_BOOKMARK_REGEX = Regex("(?is)<a\\s+[^>]*href\\s*=\\s*[\"']([^\"']+)[\"'][^>]*>(.*?)</a>")
        private val HTML_TAG_REGEX = Regex("<[^>]+>")

        @Volatile
        private var instance: JarvishWebHarvester? = null

        @JvmStatic
        fun getInstance(context: Context): JarvishWebHarvester =
            instance ?: synchronized(this) {
                instance ?: JarvishWebHarvester(context).also { instance = it }
            }

        fun extractFirstUrl(text: String): String? =
            URL_REGEX.find(text)?.value?.trimEnd('.', ',', ')', ']', '"')

        fun isHarvestUrlCommand(raw: String): Boolean {
            val url = extractFirstUrl(raw) ?: return false
            val lower = raw.lowercase(Locale.ROOT)
            if (url.length >= raw.trim().length - 2) return true
            return listOf("yaad", "save", "padho", "learn", "sikho", "import", "crawl", "fetch", "memory", "store").any { lower.contains(it) }
        }

        fun extractDeepCrawlTopic(raw: String): String? {
            val lower = raw.trim().lowercase(Locale.ROOT)
            val triggers = listOf("deep crawl ", "web crawl ", "browser se sikho ", "google se lao ", "web se sikho ")
            for (prefix in triggers) {
                if (lower.startsWith(prefix)) {
                    return raw.trim().substring(prefix.length).trim().takeIf { it.length >= 2 }
                }
            }
            if (lower.endsWith(" deep crawl karo") || lower.endsWith(" web crawl karo")) {
                return raw.trim().replace(Regex("(?i)\\s+(deep|web)\\s+crawl\\s+karo$"), "").trim().takeIf { it.length >= 2 }
            }
            return null
        }

        fun isFileImportIntent(lower: String): Boolean = listOf(
            "import", "bookmark", "history", "takeout", "yaad", "sikho", "save", "memory", "learn", "padho", "train",
        ).any { lower.contains(it) }

        fun isBrowserDataHelpQuery(lower: String): Boolean {
            val mentionsWeb = listOf("browser", "google", "gogal", "chrome", "history", "bookmark", "takeout").any { lower.contains(it) }
            val mentionsGoal = listOf("data", "deta", "70", "80", "90", "madad", "help", "kaise laye", "kese laye", "import", "sync").any { lower.contains(it) }
            return mentionsWeb && mentionsGoal && !lower.contains("open ") && !lower.contains("kholo")
        }

        fun getBrowserDataHelpReport(): String = buildString {
            append("Google/Browser ka 70–90% USEFUL Data Jarvish mein laane ka Real Plan:\n\n")
            append("Poora Google internet lakhon GB ka hota hai jo phone mein nahi aa sakta — lekin **AAPKA 70–90% kaam ka web data** 3 tariko se seedha Jarvish ki Ek Memory mein aa sakta hai:\n\n")
            append("1. **Chrome → Share → Jarvish (Live ON!)**\n")
            append("   Google/Chrome/Wikipedia par koi bhi page kholein → **Share → Jarvish** dabayein. Jarvish us link ka poora readable text padh kar offline memory mein save kar lega!\n\n")
            append("2. **Bookmarks & Google Takeout Import (Live ON!)**\n")
            append("   • Chrome Bookmarks (`bookmarks.html`) ya Google Takeout (`BrowserHistory.json` / `MyActivity.json`) ya koi bhi `.txt`/`.md`/`.json` notes file **+ Attachment → File** se select karke **\"import karo\"** bolein.\n")
            append("   • Main saare links + top pages download karke Room RAG + Unified Core Mind mein jod dunga!\n\n")
            append("3. **Live Deep Crawl & Auto-Cache (Live ON!)**\n")
            append("   • **`\"deep crawl Python\"`** ya **`\"internet data step karo\"`** bolein — Wikipedia, GitHub, StackOverflow, Books aur Live News se naya data khud save hota rahega.\n")
            append("   • Aur live sawalon ke liye **Google Search grounding** pehle se active hai — jo poochhte ho woh hamesha ke liye phone mein save ho jaata hai!")
        }
    }
}
