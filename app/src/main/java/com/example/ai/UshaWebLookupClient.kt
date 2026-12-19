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

            when (val wiki = queryWikipediaOutcome(cleaned, preferHindi)) {
                is WebLookupOutcome.Found -> return@withContext wiki
                WebLookupOutcome.NetworkError -> sawNetworkError = true
                WebLookupOutcome.NotFound -> Unit
            }

            when (val ddg = queryDuckDuckGoOutcome(cleaned)) {
                is WebLookupOutcome.Found -> return@withContext ddg
                WebLookupOutcome.NetworkError -> sawNetworkError = true
                WebLookupOutcome.NotFound -> Unit
            }

            if (preferHindi) {
                when (val wikiEn = queryWikipediaOutcome(cleaned, preferHindi = false)) {
                    is WebLookupOutcome.Found -> return@withContext wikiEn
                    WebLookupOutcome.NetworkError -> sawNetworkError = true
                    WebLookupOutcome.NotFound -> Unit
                }
            }

            if (sawNetworkError) WebLookupOutcome.NetworkError else WebLookupOutcome.NotFound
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
                if (pageType == "disambiguation" || pageType == "no-extract") {
                    return WebLookupOutcome.NotFound
                }

                val extract = json.optString("extract").trim()
                if (extract.isBlank()) return WebLookupOutcome.NotFound

                val formatted = formatToTwoCleanSentences(extract)
                if (formatted.isBlank()) return WebLookupOutcome.NotFound
                val lower = formatted.lowercase(Locale.ROOT)
                if (lower.contains("may refer to:") || lower.contains("can refer to:")) {
                    return WebLookupOutcome.NotFound
                }

                WebLookupOutcome.Found(
                    WebLookupResult(
                        summary = formatted,
                        source = if (preferHindi) "Wikipedia (HI)" else "Wikipedia",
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
                val abstractText = json.optString("AbstractText").trim()
                if (abstractText.isNotEmpty()) {
                    val formatted = formatToTwoCleanSentences(abstractText)
                    if (formatted.isNotEmpty()) {
                        val source = json.optString("AbstractSource").ifBlank { "DuckDuckGo" }
                        return WebLookupOutcome.Found(WebLookupResult(summary = formatted, source = source))
                    }
                }
                val answer = json.optString("Answer").trim()
                if (answer.isNotEmpty()) {
                    val formatted = formatToTwoCleanSentences(answer)
                    if (formatted.isNotEmpty()) {
                        return WebLookupOutcome.Found(WebLookupResult(summary = formatted, source = "DuckDuckGo"))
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

    private fun extractCleanTopic(raw: String): String {
        var cleaned = raw.trim().trimEnd('?', '.', '!', '।')
        val lower = cleaned.lowercase(Locale.ROOT)
        val prefixes = listOf(
            "deep research:",
            "deep research ",
            "who is ",
            "who was ",
            "what is ",
            "what are ",
            "what was ",
            "where is ",
            "when was ",
            "tell me about ",
            "explain ",
            "define ",
            "search for ",
            "search ",
            "kya hai ",
            "kaun hai ",
        )
        for (p in prefixes) {
            if (lower.startsWith(p)) {
                cleaned = cleaned.substring(p.length).trim()
                break
            }
        }
        val suffixes = listOf(
            " kya hai",
            " kaun hai",
            " ke bare mein batao",
            " ke baare mein batao",
            " ke bare me batao",
            " ke baare me batao",
        )
        val cleanedLower = cleaned.lowercase(Locale.ROOT)
        for (s in suffixes) {
            if (cleanedLower.endsWith(s)) {
                cleaned = cleaned.substring(0, cleaned.length - s.length).trim()
                break
            }
        }
        return cleaned.ifBlank { raw.trim() }
    }

    private fun formatToTwoCleanSentences(raw: String): String {
        var text = decodeBasicHtmlEntities(raw)
        // Strip raw HTML tags
        text = HTML_TAG_REGEX.replace(text, " ")
        // Strip Wikipedia/DuckDuckGo citation brackets like [1], [a], [citation needed]
        text = CITATION_BRACKET_REGEX.replace(text, "")
        // Strip "(listen)" phonetic artifacts and empty parentheses
        text = LISTEN_NOTE_REGEX.replace(text, "")
        text = EMPTY_PARENS_REGEX.replace(text, "")
        // Strip leading robotic prefixes
        text = ROBOTIC_PREFIX_REGEX.replace(text, "")
        // Clean stray spaces around punctuation and collapse whitespace
        text = MULTI_SPACE_REGEX.replace(text, " ").trim()
        text = SPACE_BEFORE_PUNCT_REGEX.replace(text, "$1")
        if (text.isBlank()) return ""

        val sentences = splitIntoSentences(text)
        val picked = sentences.take(2).joinToString(" ").trim()
        return if (picked.length <= 360) {
            picked
        } else {
            picked.take(340).substringBeforeLast(' ').trimEnd(',', ';', ':') + "…"
        }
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
