package com.example.ai

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.ConnectionPool
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.util.Locale
import java.util.concurrent.TimeUnit

data class WebLookupResult(
    val summary: String,
    val source: String,
    val title: String = "",
    val detailedSummary: String = "",
)

sealed interface WebLookupOutcome {
    data class Found(val result: WebLookupResult) : WebLookupOutcome
    data object NotFound : WebLookupOutcome
    data object NetworkError : WebLookupOutcome
}

/**
 * Connection-pooled zero-API-key web knowledge lookup using Wikipedia REST Summary API
 * and DuckDuckGo Instant Answer API. Cleans HTML, citation brackets, and robotic prefixes,
 * returning a direct 2-sentence summary suitable for chat and voice replies.
 */
class UshaWebLookupClient {

    private val client: OkHttpClient = OkHttpClient.Builder()
        .connectionPool(ConnectionPool(5, 5, TimeUnit.MINUTES))
        .connectTimeout(4, TimeUnit.SECONDS)
        .readTimeout(6, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    suspend fun lookup(rawQuery: String, preferHindi: Boolean): WebLookupResult? =
        (lookupWithStatus(rawQuery, preferHindi) as? WebLookupOutcome.Found)?.result

    suspend fun lookupWithStatus(rawQuery: String, preferHindi: Boolean): WebLookupOutcome =
        withContext(Dispatchers.IO) {
            val cleaned = rawQuery.trim()
            if (cleaned.length < 2) return@withContext WebLookupOutcome.NotFound

            var sawNetworkError = false
            val topic = extractCleanTopic(cleaned)

            // 1. Direct Wikipedia REST summary in preferred language
            when (val wiki = queryWikipediaOutcome(topic, preferHindi)) {
                is WebLookupOutcome.Found -> return@withContext wiki
                WebLookupOutcome.NetworkError -> sawNetworkError = true
                WebLookupOutcome.NotFound -> Unit
            }

            // 2. Direct Wikipedia REST summary in alternate language (natural Hinglish names match EN Wikipedia best)
            when (val wikiAlt = queryWikipediaOutcome(topic, preferHindi = !preferHindi)) {
                is WebLookupOutcome.Found -> return@withContext wikiAlt
                WebLookupOutcome.NetworkError -> sawNetworkError = true
                WebLookupOutcome.NotFound -> Unit
            }

            // 3. Wikipedia Search API -> resolve natural phrases (e.g. "Shahrukh Khan ko jante hain") to exact article
            when (val wikiSearch = queryWikipediaSearchOutcome(topic, preferHindi = preferHindi)) {
                is WebLookupOutcome.Found -> return@withContext wikiSearch
                WebLookupOutcome.NetworkError -> sawNetworkError = true
                WebLookupOutcome.NotFound -> Unit
            }
            when (val wikiSearchAlt = queryWikipediaSearchOutcome(topic, preferHindi = !preferHindi)) {
                is WebLookupOutcome.Found -> return@withContext wikiSearchAlt
                WebLookupOutcome.NetworkError -> sawNetworkError = true
                WebLookupOutcome.NotFound -> Unit
            }

            // 4. DuckDuckGo Instant Answer API fallback
            when (val ddg = queryDuckDuckGoOutcome(topic)) {
                is WebLookupOutcome.Found -> return@withContext ddg
                WebLookupOutcome.NetworkError -> sawNetworkError = true
                WebLookupOutcome.NotFound -> Unit
            }

            if (sawNetworkError) WebLookupOutcome.NetworkError else WebLookupOutcome.NotFound
        }

    private fun queryWikipediaSearchOutcome(query: String, preferHindi: Boolean): WebLookupOutcome {
        return try {
            val lang = if (preferHindi) "hi" else "en"
            val normalized = query.trim()
            if (normalized.length < 2) return WebLookupOutcome.NotFound

            val encoded = URLEncoder.encode(normalized, StandardCharsets.UTF_8.name())
            val url = "https://$lang.wikipedia.org/w/api.php?action=query&list=search&srsearch=$encoded&srlimit=1&utf8=1&format=json"
            val request = Request.Builder()
                .url(url)
                .header("User-Agent", USER_AGENT)
                .header("Accept", "application/json")
                .build()

            val bestTitle = client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) return WebLookupOutcome.NotFound
                val body = response.body?.string().orEmpty()
                if (body.isBlank()) return WebLookupOutcome.NotFound
                val results = JSONObject(body)
                    .optJSONObject("query")
                    ?.optJSONArray("search")
                if (results == null || results.length() == 0) return WebLookupOutcome.NotFound
                results.optJSONObject(0)?.optString("title")?.trim().orEmpty()
            }

            if (bestTitle.length < 2) return WebLookupOutcome.NotFound
            queryWikipediaOutcome(bestTitle, preferHindi = preferHindi)
        } catch (_: java.io.IOException) {
            WebLookupOutcome.NetworkError
        } catch (_: Exception) {
            WebLookupOutcome.NotFound
        }
    }

    private fun queryWikipediaOutcome(query: String, preferHindi: Boolean): WebLookupOutcome {
        return try {
            val lang = if (preferHindi) "hi" else "en"
            val normalizedTitle = extractCleanTopic(query)
            if (normalizedTitle.length < 2) return WebLookupOutcome.NotFound

            val encoded = URLEncoder.encode(normalizedTitle.replace(' ', '_'), StandardCharsets.UTF_8.name())
                .replace("+", "%20")
            val url = "https://$lang.wikipedia.org/api/rest_v1/page/summary/$encoded"
            val request = Request.Builder()
                .url(url)
                .header("User-Agent", USER_AGENT)
                .header("Accept", "application/json")
                .build()

            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) return WebLookupOutcome.NotFound
                val body = response.body?.string().orEmpty()
                if (body.isBlank()) return WebLookupOutcome.NotFound

                val json = JSONObject(body)
                val pageType = json.optString("type").lowercase(Locale.ROOT)
                val title = json.optString("title").trim()
                if (pageType == "disambiguation" || pageType == "no-extract") {
                    return WebLookupOutcome.NotFound
                }

                val extract = json.optString("extract").trim()
                if (extract.isBlank()) return WebLookupOutcome.NotFound

                val detailed = formatDetailedExtract(extract)
                val formatted = formatToTwoCleanSentences(extract)
                if (formatted.isBlank()) return WebLookupOutcome.NotFound
                if (looksLikeDisambiguation(extract) || looksLikeDisambiguation(formatted)) {
                    return WebLookupOutcome.NotFound
                }

                WebLookupOutcome.Found(
                    WebLookupResult(
                        summary = formatted,
                        source = if (preferHindi) "Wikipedia (HI)" else "Wikipedia",
                        title = title,
                        detailedSummary = detailed.ifBlank { formatted },
                    ),
                )
            }
        } catch (_: java.io.IOException) {
            WebLookupOutcome.NetworkError
        } catch (_: Exception) {
            WebLookupOutcome.NotFound
        }
    }

    private fun queryDuckDuckGoOutcome(query: String): WebLookupOutcome {
        return try {
            val cleaned = extractCleanTopic(query)
            if (cleaned.length < 2) return WebLookupOutcome.NotFound
            val encoded = URLEncoder.encode(cleaned, StandardCharsets.UTF_8.name())
            val url = "https://api.duckduckgo.com/?q=$encoded&format=json&no_html=1&skip_disambig=1"
            val request = Request.Builder()
                .url(url)
                .header("User-Agent", USER_AGENT)
                .header("Accept", "application/json")
                .build()

            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) return WebLookupOutcome.NotFound
                val body = response.body?.string().orEmpty()
                if (body.isBlank()) return WebLookupOutcome.NotFound

                val json = JSONObject(body)
                val heading = json.optString("Heading").trim()
                val abstractText = json.optString("AbstractText").trim()
                if (abstractText.isNotEmpty() && !looksLikeDisambiguation(abstractText)) {
                    val detailed = formatDetailedExtract(abstractText)
                    val formatted = formatToTwoCleanSentences(abstractText)
                    if (formatted.isNotEmpty()) {
                        val source = json.optString("AbstractSource").ifBlank { "DuckDuckGo" }
                        return WebLookupOutcome.Found(
                            WebLookupResult(
                                summary = formatted,
                                source = source,
                                title = heading,
                                detailedSummary = detailed.ifBlank { formatted },
                            ),
                        )
                    }
                }
                val answer = json.optString("Answer").trim()
                if (answer.isNotEmpty() && !looksLikeDisambiguation(answer)) {
                    val formatted = formatToTwoCleanSentences(answer)
                    if (formatted.isNotEmpty()) {
                        return WebLookupOutcome.Found(
                            WebLookupResult(
                                summary = formatted,
                                source = "DuckDuckGo",
                                title = heading,
                                detailedSummary = formatted,
                            ),
                        )
                    }
                }
                WebLookupOutcome.NotFound
            }
        } catch (_: java.io.IOException) {
            WebLookupOutcome.NetworkError
        } catch (_: Exception) {
            WebLookupOutcome.NotFound
        }
    }

    fun extractCleanTopic(raw: String): String {
        var cleaned = raw.trim().trimEnd('?', '.', '!', '।')
        val prefixes = listOf(
            "deep research:",
            "deep research ",
            "do you know about ",
            "do you know who ",
            "do you know ",
            "please tell me about ",
            "tell me about ",
            "can you tell me about ",
            "who is ",
            "who was ",
            "what is ",
            "what are ",
            "what was ",
            "where is ",
            "when was ",
            "explain ",
            "define ",
            "search for ",
            "search ",
            "kya aap jante hain ",
            "kya tum jante ho ",
            "aap jante hain ",
            "kya hai ",
            "kaun hai ",
            "kaun hain ",
            "batao ",
            "bataiye ",
            "please ",
        )
        val suffixes = listOf(
            " ko aap jante hain",
            " ko jante hain",
            " ko jante ho",
            " ko jaante hain",
            " ko jaante ho",
            " ko pehchante ho",
            " ko pehchante hain",
            " ke bare mein bataiye",
            " ke baare mein bataiye",
            " ke bare me bataiye",
            " ke baare me bataiye",
            " ke bare mein batao",
            " ke baare mein batao",
            " ke bare me batao",
            " ke baare me batao",
            " ke bare mein",
            " ke baare mein",
            " ke bare me",
            " ke baare me",
            " kaun hain",
            " kaun hai",
            " kaun the",
            " kaun tha",
            " kya hota hai",
            " kya hoti hai",
            " kya hote hain",
            " kya hai",
            " jante hain",
            " jante ho",
            " bataiye",
            " batao",
            " please",
            " को जानते हैं क्या",
            " को जानते हो क्या",
            " को जानते हैं",
            " को जानते हो",
            " को पहचानते हैं",
            " को पहचानते हो",
            " जानते हैं क्या",
            " जानते हो क्या",
            " जानते हैं",
            " जानते हो",
            " के बारे में बताइए",
            " के बारे में बताएं",
            " के बारे में बताओ",
            " के बारे में",
            " कौन हैं",
            " कौन है",
            " क्या है",
            " बताइए",
            " बताओ",
        )
        var changed = true
        var passes = 0
        while (changed && passes < 3) {
            changed = false
            val lower = cleaned.lowercase(Locale.ROOT)
            for (p in prefixes) {
                if (lower.startsWith(p)) {
                    cleaned = cleaned.substring(p.length).trim()
                    changed = true
                    break
                }
            }
            val lowerAfterPrefix = cleaned.lowercase(Locale.ROOT)
            for (s in suffixes) {
                if (lowerAfterPrefix.endsWith(s)) {
                    cleaned = cleaned.substring(0, cleaned.length - s.length).trim()
                    changed = true
                    break
                }
            }
            passes++
        }
        return cleaned.ifBlank { raw.trim() }
    }

    private fun formatDetailedExtract(raw: String): String {
        val cleaned = cleanRawExtract(raw)
        if (cleaned.isBlank()) return ""
        return JarvishResponseFormatter.splitIntoSentences(cleaned)
            .take(4)
            .joinToString(" ")
            .trim()
    }

    private fun cleanRawExtract(raw: String): String {
        var text = decodeBasicHtmlEntities(raw)
        text = HTML_TAG_REGEX.replace(text, " ")
        text = CITATION_BRACKET_REGEX.replace(text, "")
        text = LISTEN_NOTE_REGEX.replace(text, "")
        text = EMPTY_PARENS_REGEX.replace(text, "")
        text = ROBOTIC_PREFIX_REGEX.replace(text, "")
        text = MULTI_SPACE_REGEX.replace(text, " ").trim()
        text = SPACE_BEFORE_PUNCT_REGEX.replace(text, "$1")
        return text
    }

    private fun formatToTwoCleanSentences(raw: String): String {
        val text = cleanRawExtract(raw)
        if (text.isBlank()) return ""

        val sentences = JarvishResponseFormatter.splitIntoSentences(text)
        val picked = sentences.take(2).joinToString(" ").trim()
        return compressToMaxWords(picked, MAX_SUMMARY_WORDS)
    }

    private fun looksLikeDisambiguation(text: String): Boolean {
        val lower = text.lowercase(Locale.ROOT)
        return lower.contains("may refer to") ||
            lower.contains("can refer to") ||
            lower.contains("refer to:") ||
            lower.contains("disambiguation") ||
            lower.contains("is a list of") ||
            lower.contains("multiple meanings") ||
            lower.contains("topics referred to by the same term")
    }

    private fun compressToMaxWords(text: String, maxWords: Int): String {
        val words = text.split(MULTI_SPACE_REGEX).filter { it.isNotBlank() }
        if (words.size <= maxWords) return text.trim()
        val firstSentence = splitIntoSentences(text).firstOrNull().orEmpty().trim()
        val firstWords = firstSentence.split(MULTI_SPACE_REGEX).filter { it.isNotBlank() }
        val chosen = if (firstWords.size in 4..maxWords) {
            firstSentence
        } else {
            words.take(maxWords).joinToString(" ").trimEnd(',', ';', ':', '—', '-') + "."
        }
        return chosen
    }

    private fun splitIntoSentences(text: String): List<String> {
        val result = mutableListOf<String>()
        var start = 0
        var i = 0
        while (i < text.length) {
            val ch = text[i]
            val isEndPunct = ch == '.' || ch == '!' || ch == '?' || ch == '।'
            if (isEndPunct) {
                val atEnd = i == text.length - 1
                val nextIsSpace = !atEnd && text[i + 1].isWhitespace()
                val looksLikeAbbrev = ch == '.' && isCommonAbbreviation(text, i)
                if ((atEnd || nextIsSpace) && !looksLikeAbbrev) {
                    val segment = text.substring(start, i + 1).trim()
                    if (segment.isNotEmpty()) result.add(segment)
                    start = i + 1
                }
            }
            i++
        }
        if (start < text.length) {
            val tail = text.substring(start).trim()
            if (tail.isNotEmpty()) result.add(tail)
        }
        return result
    }

    private fun isCommonAbbreviation(text: String, dotIndex: Int): Boolean {
        val wordStart = (dotIndex - 1 downTo 0)
            .firstOrNull { text[it].isWhitespace() || text[it] == '(' }
            ?.let { it + 1 } ?: 0
        val token = text.substring(wordStart, dotIndex).lowercase(Locale.ROOT)
        // Single-letter initials (e.g., "A." in "A. P. J. Abdul Kalam")
        if (token.length == 1 && token[0].isLetter()) return true
        return token in COMMON_ABBREVIATIONS
    }

    private fun decodeBasicHtmlEntities(input: String): String {
        var out = input
            .replace("&amp;", "&")
            .replace("&quot;", "\"")
            .replace("&#39;", "'")
            .replace("&apos;", "'")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&nbsp;", " ")
            .replace("&ndash;", "–")
            .replace("&mdash;", "—")
            .replace("&hellip;", "…")
        out = NUMERIC_ENTITY_REGEX.replace(out) { match ->
            val code = match.groupValues[1].toIntOrNull()
            if (code != null && code in 32..0x10FFFF) {
                String(Character.toChars(code))
            } else {
                ""
            }
        }
        return out
    }

    companion object {
        private const val USER_AGENT = "JarvishAssistant/1.0 (Android)"
        private const val MAX_SUMMARY_WORDS = 24
        private val HTML_TAG_REGEX = Regex("<[^>]+>")
        private val CITATION_BRACKET_REGEX = Regex("\\[[^\\]]{1,24}\\]")
        private val LISTEN_NOTE_REGEX = Regex("\\(\\s*(?:listen|pronunciation|audio)\\s*\\)", RegexOption.IGNORE_CASE)
        private val EMPTY_PARENS_REGEX = Regex("\\(\\s*[,;:\\-–—]*\\s*\\)")
        private val ROBOTIC_PREFIX_REGEX = Regex(
            "^(?:according to wikipedia|from wikipedia|summary|answer|definition|result)\\s*[:\\-–—]\\s*",
            RegexOption.IGNORE_CASE,
        )
        private val MULTI_SPACE_REGEX = Regex("\\s+")
        private val SPACE_BEFORE_PUNCT_REGEX = Regex("\\s+([,.!?;:।])")
        private val NUMERIC_ENTITY_REGEX = Regex("&#(\\d+);")
        private val COMMON_ABBREVIATIONS = setOf(
            "dr", "mr", "mrs", "ms", "prof", "sr", "jr", "st", "vs", "etc", "e.g", "i.e", "no", "inc", "ltd",
        )
    }
}
