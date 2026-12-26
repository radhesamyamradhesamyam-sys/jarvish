package com.example.ai

import java.util.Locale

/**
 * 4-way intent classification routes evaluated BEFORE any web lookup.
 */
enum class BrainIntent {
    CHAT,
    ACTION,
    AMBIGUOUS,
    FACTUAL,
}

/**
 * Controls output formatting for spoken voice replies vs. readable text chat bubbles.
 */
enum class ResponseMode {
    VOICE,
    TEXT,
}

/**
 * Single exchange stored in Jarvish's rolling 6-turn conversation context memory.
 */
data class ConversationTurn(
    val userInput: String,
    val assistantReply: String,
    val topic: String? = null,
    val intent: BrainIntent = BrainIntent.CHAT,
    val actionHint: String? = null,
    val timestampMs: Long = System.currentTimeMillis(),
)

/**
 * Layer 4 Formatter: clean separation between Voice playback and Text Chat display.
 *  - Strips all markdown (`**`, `##`, backticks, brackets, raw URLs, HTML) before TTS.
 *  - Voice mode: compresses replies to 1–2 crisp, natural sentences (max 25 words).
 *  - Text mode: keeps clean line breaks and bullet points (`• ...`) with no raw markdown noise.
 */
object JarvishResponseFormatter {

    const val MAX_VOICE_WORDS = 25

    private val FENCED_CODE_REGEX = Regex("```[\\s\\S]*?```")
    private val OPEN_FENCED_CODE_REGEX = Regex("```[A-Za-z0-9_+#.-]*\\s*\\n[\\s\\S]+$")
    private val INLINE_CODE_REGEX = Regex("`([^`]+)`")
    private val MARKDOWN_LINK_REGEX = Regex("\\[([^\\]]+)\\]\\((?:https?://|www\\.)[^)]+\\)", RegexOption.IGNORE_CASE)
    private val RAW_URL_REGEX = Regex("(?:https?://|www\\.)\\S+", RegexOption.IGNORE_CASE)
    private val HTML_TAG_REGEX = Regex("<[^>]+>")
    private val CITATION_BRACKET_REGEX = Regex("\\[[^\\]]{1,32}\\]")
    private val SQUARE_BRACKETS_REGEX = Regex("[\\[\\]]")
    private val HEADING_PREFIX_REGEX = Regex("(?m)^\\s{0,3}#{1,6}\\s*")
    private val BULLET_PREFIX_REGEX = Regex("(?m)^\\s*(?:[•*\\-–—]+|\\d+\\.)\\s+")
    private val MARKDOWN_EMPHASIS_REGEX = Regex("(\\*\\*\\*|\\*\\*|___|__|~~|\\*)")
    private val EMPTY_PARENS_REGEX = Regex("\\(\\s*[,;:\\-–—]*\\s*\\)")
    private val MULTI_SPACE_REGEX = Regex("[ \\t]+")
    private val MULTI_NEWLINE_REGEX = Regex("\\n{3,}")
    private val SPACE_BEFORE_PUNCT_REGEX = Regex("\\s+([,.!?;:।])")
    private val ANY_WHITESPACE_REGEX = Regex("\\s+")
    private val SOURCE_LINE_REGEX = Regex("(?im)^\\s*source\\s*:.*$")
    private val COMMON_ABBREVIATIONS = setOf(
        "dr", "mr", "mrs", "ms", "prof", "sr", "jr", "st", "vs", "etc", "e.g", "i.e", "no", "inc", "ltd",
    )

    /**
     * Strips all markdown symbols (`**`, `##`, brackets, backticks, raw URLs, HTML)
     * so `JarvishTextToSpeech` always speaks clean, natural language.
     */
    fun stripMarkdownForSpeech(raw: String): String {
        if (raw.isBlank()) return ""
        var text = raw
        text = FENCED_CODE_REGEX.replace(text, " ")
        text = MARKDOWN_LINK_REGEX.replace(text, "$1")
        text = INLINE_CODE_REGEX.replace(text, "$1")
        text = RAW_URL_REGEX.replace(text, " ")
        text = HTML_TAG_REGEX.replace(text, " ")
        text = CITATION_BRACKET_REGEX.replace(text, "")
        text = SQUARE_BRACKETS_REGEX.replace(text, "")
        text = SOURCE_LINE_REGEX.replace(text, "")
        text = HEADING_PREFIX_REGEX.replace(text, "")
        text = BULLET_PREFIX_REGEX.replace(text, "")
        text = MARKDOWN_EMPHASIS_REGEX.replace(text, "")
        text = text.replace("##", "").replace("#", "").replace("**", "")
        text = text.replace("\n", ". ")
        text = EMPTY_PARENS_REGEX.replace(text, "")
        text = text.replace(Regex("\\.\\s*\\."), ".")
        text = text.replace(Regex("([!?।])\\s*\\."), "$1")
        text = ANY_WHITESPACE_REGEX.replace(text, " ").trim()
        text = SPACE_BEFORE_PUNCT_REGEX.replace(text, "$1")
        return text.trim()
    }

    /**
     * Compresses any reply for Voice mode: markdown-free, 1–2 crisp natural sentences, max 25 words.
     */
    fun formatForVoice(raw: String, maxWords: Int = MAX_VOICE_WORDS): String {
        val clean = stripMarkdownForSpeech(raw)
        if (clean.isEmpty()) return ""

        val sentences = splitIntoSentences(clean)
        val firstTwo = sentences.take(2).joinToString(" ").trim()
        val words = firstTwo.split(ANY_WHITESPACE_REGEX).filter { it.isNotBlank() }
        val chosen = when {
            words.size <= maxWords -> firstTwo
            else -> {
                val first = sentences.firstOrNull().orEmpty().trim()
                val firstWords = first.split(ANY_WHITESPACE_REGEX).filter { it.isNotBlank() }
                if (firstWords.size in 4..maxWords) {
                    first
                } else {
                    words.take(maxWords).joinToString(" ").trimEnd(',', ';', ':', '—', '-') + "."
                }
            }
        }
        return ensureEndingPunctuation(chosen)
    }

    /**
     * Formats replies cleanly for Text Chat display with tidy line breaks and bullet points
     * (without raw `**` or `##` markdown noise).
     */
    fun formatForText(
        raw: String,
        title: String? = null,
        source: String? = null,
        bulletPoints: List<String> = emptyList(),
    ): String {
        val sanitizedRaw = cleanTextKeepingLines(raw)
        if (sanitizedRaw.isEmpty() && bulletPoints.isEmpty()) return ""

        val cleanTitle = title?.let { cleanTextKeepingLines(it).trim() }.orEmpty()
        val cleanSource = source?.trim().orEmpty()
        val cleanBullets = bulletPoints
            .map { cleanTextKeepingLines(it).trim().trimStart('•', '-', '*').trim() }
            .filter { it.isNotBlank() }

        // If caller provided structured bullets (or factual multi-sentence summary), build structured text
        if (cleanBullets.isNotEmpty()) {
            val sb = StringBuilder()
            if (cleanTitle.isNotEmpty()) {
                sb.append(cleanTitle).append("\n\n")
            }
            if (sanitizedRaw.isNotEmpty()) {
                sb.append(ensureEndingPunctuation(sanitizedRaw)).append("\n")
            }
            for (point in cleanBullets) {
                if (sb.isNotEmpty()) sb.append("\n")
                sb.append("• ").append(ensureEndingPunctuation(point))
            }
            if (cleanSource.isNotEmpty()) {
                sb.append("\n\nSource: ").append(cleanSource)
            }
            return MULTI_NEWLINE_REGEX.replace(sb.toString(), "\n\n").trim()
        }

        // Auto-structure long single-paragraph factual replies (3+ sentences) into lead + bullets
        val hasLineBreaks = sanitizedRaw.contains('\n')
        val sentences = if (!hasLineBreaks) splitIntoSentences(sanitizedRaw) else emptyList()
        if (sentences.size >= 3) {
            val sb = StringBuilder()
            if (cleanTitle.isNotEmpty()) {
                sb.append(cleanTitle).append("\n\n")
            }
            sb.append(ensureEndingPunctuation(sentences.first())).append("\n")
            sentences.drop(1).take(4).forEach { extra ->
                sb.append("\n• ").append(ensureEndingPunctuation(extra))
            }
            if (cleanSource.isNotEmpty()) {
                sb.append("\n\nSource: ").append(cleanSource)
            }
            return sb.toString().trim()
        }

        // Short conversational or action reply: keep natural & uncluttered
        val sb = StringBuilder()
        if (cleanTitle.isNotEmpty() && !sanitizedRaw.startsWith(cleanTitle, ignoreCase = true)) {
            sb.append(cleanTitle).append("\n\n")
        }
        sb.append(sanitizedRaw)
        if (cleanSource.isNotEmpty()) {
            sb.append("\n\nSource: ").append(cleanSource)
        }
        return MULTI_NEWLINE_REGEX.replace(sb.toString(), "\n\n").trim()
    }

    fun formatByMode(
        raw: String,
        mode: ResponseMode,
        title: String? = null,
        source: String? = null,
        bulletPoints: List<String> = emptyList(),
    ): String = when (mode) {
        ResponseMode.VOICE -> formatForVoice(raw, MAX_VOICE_WORDS)
        ResponseMode.TEXT -> formatForText(raw, title = title, source = source, bulletPoints = bulletPoints)
    }

    fun cleanTextKeepingLines(raw: String): String {
        if (raw.isBlank()) return ""
        val normalized = raw.replace("\r\n", "\n").replace('\r', '\n')
        if (!normalized.contains("```")) {
            return cleanProseKeepingLines(normalized)
        }
        val out = StringBuilder()
        var cursor = 0
        for (match in FENCED_CODE_REGEX.findAll(normalized)) {
            if (match.range.first > cursor) {
                val prose = cleanProseKeepingLines(normalized.substring(cursor, match.range.first))
                if (prose.isNotEmpty()) {
                    if (out.isNotEmpty()) out.append("\n\n")
                    out.append(prose)
                }
            }
            if (out.isNotEmpty()) out.append("\n\n")
            out.append(match.value.trim())
            cursor = match.range.last + 1
        }
        if (cursor < normalized.length) {
            val remaining = normalized.substring(cursor)
            val openMatch = OPEN_FENCED_CODE_REGEX.find(remaining)
            if (openMatch != null) {
                if (openMatch.range.first > 0) {
                    val prose = cleanProseKeepingLines(remaining.substring(0, openMatch.range.first))
                    if (prose.isNotEmpty()) {
                        if (out.isNotEmpty()) out.append("\n\n")
                        out.append(prose)
                    }
                }
                if (out.isNotEmpty()) out.append("\n\n")
                out.append(openMatch.value.trimEnd())
            } else {
                val tail = cleanProseKeepingLines(remaining)
                if (tail.isNotEmpty()) {
                    if (out.isNotEmpty()) out.append("\n\n")
                    out.append(tail)
                }
            }
        }
        return out.toString().trim()
    }

    private fun cleanProseKeepingLines(raw: String): String {
        if (raw.isBlank()) return ""
        var text = raw
        text = MARKDOWN_LINK_REGEX.replace(text, "$1")
        text = HTML_TAG_REGEX.replace(text, " ")
        text = CITATION_BRACKET_REGEX.replace(text, "")
        text = HEADING_PREFIX_REGEX.replace(text, "")
        text = MARKDOWN_EMPHASIS_REGEX.replace(text, "")
        text = text.lines().joinToString("\n") { line ->
            val trimmed = line.trim()
            val normalizedBullet = when {
                trimmed.startsWith("- ") -> "• " + trimmed.removePrefix("- ").trim()
                trimmed.startsWith("* ") -> "• " + trimmed.removePrefix("* ").trim()
                else -> trimmed
            }
            MULTI_SPACE_REGEX.replace(normalizedBullet, " ")
        }
        text = SPACE_BEFORE_PUNCT_REGEX.replace(text, "$1")
        text = MULTI_NEWLINE_REGEX.replace(text, "\n\n")
        return text.trim()
    }

    fun splitIntoSentences(text: String): List<String> {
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
        if (token.length == 1 && token[0].isLetter()) return true
        return token in COMMON_ABBREVIATIONS
    }

    private fun ensureEndingPunctuation(text: String): String {
        val t = text.trim()
        if (t.isEmpty()) return ""
        val last = t.last()
        return if (last == '.' || last == '!' || last == '?' || last == '।') t else "$t."
    }
}
