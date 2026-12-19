package com.example.ai

import android.content.Context
import android.content.SharedPreferences
import com.example.background.JarvishTaskExecutor
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import java.util.Locale
import kotlin.coroutines.resume

sealed interface SmartBrainStep {
    data class Reply(val response: String, val actionToRun: String? = null, val memoryUpdated: Boolean = false) : SmartBrainStep
    data class RunActionNow(val actionToRun: String, val replyPrefix: String) : SmartBrainStep
    data object NotHandled : SmartBrainStep
}

/**
 * Continuous self-learning memory engine for Jarvish (`jarvish_continuous_memory`):
 *  1. Teaches explicit word/phrase meanings: `"seekho <key> matlab <value>"` / `"learn <key> means <value>"`
 *  2. Multi-turn clarification follow-up: after an unclear short input (like `"5"`, `"d"`, `"c"`),
 *     a follow-up `"matlab <meaning>"` or `"iska matlab <meaning>"` permanently teaches Jarvish.
 *  3. 0ms offline recall for both user-taught meanings and previously learned internet answers.
 *  4. Anti-confusion filter for single characters, 1–2 digit standalone numbers, and mic noise words.
 *  5. Auto-learns from real Wikipedia / DuckDuckGo lookups (via connection-pooled OkHttp) and caches
 *     the clean 2-sentence answer permanently offline.
 */
class JarvishSmartBrain(
    context: Context,
    private val webLookupClient: UshaWebLookupClient = UshaWebLookupClient(),
) {
    fun interface BrainCallback {
        fun onReply(response: String, actionToRun: String?)
    }

    private val memoryPrefs: SharedPreferences = context.applicationContext
        .getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)

    private val ioScope = CoroutineScope(SupervisorJob() + JarvishTaskExecutor.dispatcher)

    @Volatile
    private var lastUnclearInput: String? = null

    /**
     * Java-friendly asynchronous entry point matching `JarvishSmartBrain.ask(rawInput, callback)`.
     */
    fun ask(rawInput: String?, callback: BrainCallback) {
        if (rawInput.isNullOrBlank()) {
            callback.onReply("Ji Sir, main sun raha hoon—kahiye?", null)
            return
        }
        val trimmed = rawInput.trim()
        when (val local = evaluateLocalMemory(trimmed)) {
            is SmartBrainStep.Reply -> callback.onReply(local.response, local.actionToRun)
            is SmartBrainStep.RunActionNow -> callback.onReply(local.replyPrefix, local.actionToRun)
            SmartBrainStep.NotHandled -> {
                val lower = normalizeKey(trimmed)
                if (isExecutableAction(lower)) {
                    callback.onReply("Ji Sir, khol raha hoon.", lower)
                    return
                }
                ioScope.launch {
                    val fetched = learnFromInternet(trimmed, preferHindi = isHindiText(trimmed))
                    callback.onReply(fetched.response, fetched.actionToRun)
                }
            }
        }
    }

    /**
     * Coroutine bridge delegating directly through `ask(...)`.
     */
    suspend fun askSuspend(rawInput: String): Pair<String, String?> =
        suspendCancellableCoroutine { cont ->
            ask(rawInput) { response, actionToRun ->
                if (cont.isActive) {
                    cont.resume(response to actionToRun)
                }
            }
        }

    /**
     * Checks Stages 1–4 synchronously (0ms offline memory, teaching, follow-up clarification,
     * and anti-confusion filter) before native dispatch or web lookup.
     */
    fun evaluateLocalMemory(rawInput: String): SmartBrainStep {
        val input = rawInput.trim()
        if (input.isEmpty()) {
            return SmartBrainStep.Reply("Ji Sir, main sun raha hoon—kahiye?")
        }
        val lower = normalizeKey(input)

        // 1. Explicit teaching: "seekho <shabd> matlab <jawab/kaam>" or "learn <word> means <meaning>"
        if (lower.startsWith("seekho ") || lower.startsWith("sikho ") || lower.startsWith("learn ")) {
            val clean = lower.replaceFirst(TEACH_PREFIX_REGEX, "")
            val parts = clean.split(MEANING_SEPARATOR_REGEX, limit = 2)
            if (parts.size == 2) {
                val key = normalizeKey(parts[0])
                val value = parts[1].trim()
                if (key.isNotEmpty() && value.isNotEmpty() && key.length <= MAX_KEY_LEN && value.length <= MAX_VALUE_LEN) {
                    saveLearned(key, value)
                    lastUnclearInput = null
                    return SmartBrainStep.Reply(
                        response = "Samajh gaya Sir. Maine yaad kar liya hai ki '$key' ka matlab '$value' hai.",
                        memoryUpdated = true,
                    )
                }
            }
        }

        // 2. Multi-turn follow-up: user clarifying previous unclear input ("5", "d", "c", etc.)
        val pendingUnclear = lastUnclearInput
        if (pendingUnclear != null && (lower.startsWith("matlab ") || lower.startsWith("iska matlab "))) {
            val meaning = lower.replaceFirst(FOLLOWUP_MEANING_PREFIX_REGEX, "").trim()
            if (meaning.isNotEmpty() && meaning.length <= MAX_VALUE_LEN) {
                saveLearned(pendingUnclear, meaning)
                val savedWord = pendingUnclear
                lastUnclearInput = null
                val action = if (isExecutableAction(meaning)) meaning else null
                return SmartBrainStep.Reply(
                    response = "Shukriya Sir, ab se '$savedWord' bolne par main '$meaning' yaad rakhunga.",
                    actionToRun = action,
                    memoryUpdated = true,
                )
            }
        }

        // 3. 0ms offline recall from continuous memory (runs BEFORE anti-confusion filter
        //    so once the user teaches what "5" or "d" means, it recalls immediately!)
        val learned = getLearned(lower)
        if (!learned.isNullOrBlank()) {
            return if (isExecutableAction(learned)) {
                SmartBrainStep.RunActionNow(
                    actionToRun = learned,
                    replyPrefix = "Ji Sir, $learned kar raha hoon.",
                )
            } else {
                SmartBrainStep.Reply(response = learned)
            }
        }

        // 4. Anti-confusion filter ("5", "d", "c", "12", or mic noise words)
        if (isConfusingOrIncomplete(lower)) {
            lastUnclearInput = lower
            return SmartBrainStep.Reply(
                response = "Maaf kijiye Sir, '$input' se main poora samajh nahi paya. Kya aap batayenge iska kya matlab hai?",
            )
        }

        return SmartBrainStep.NotHandled
    }

    /**
     * Queries Wikipedia REST API & DuckDuckGo Instant Answer API using OkHttp connection pool,
     * caches the clean 2-sentence answer permanently into `jarvish_continuous_memory`, and returns
     * friendly Hinglish replies for missing answers or offline network conditions.
     */
    suspend fun learnFromInternet(originalQuery: String, preferHindi: Boolean = false): SmartBrainStep.Reply {
        val lowerKey = normalizeKey(originalQuery)
        return when (val outcome = webLookupClient.lookupWithStatus(originalQuery, preferHindi)) {
            is WebLookupOutcome.Found -> {
                val cleanSummary = outcome.result.summary.trim()
                if (cleanSummary.isNotEmpty() && lowerKey.length in 2..MAX_KEY_LEN) {
                    saveLearned(lowerKey, cleanSummary)
                }
                lastUnclearInput = null
                SmartBrainStep.Reply(response = cleanSummary)
            }
            WebLookupOutcome.NotFound -> {
                lastUnclearInput = lowerKey.takeIf { it.length in 1..MAX_KEY_LEN }
                SmartBrainStep.Reply(
                    response = "Sir, internet par iska seedha jawab nahi mila. Aap chahein toh 'Seekho $originalQuery matlab ...' bolkar mujhe sikha sakte hain.",
                )
            }
            WebLookupOutcome.NetworkError -> {
                SmartBrainStep.Reply(
                    response = "Sir, abhi network slow hai, lekin meri purani sikhi hui memory offline bhi kaam kar rahi hai.",
                )
            }
        }
    }

    fun getAllLearnedCount(): Int =
        memoryPrefs.all.keys.count { it.startsWith(KEY_PREFIX) }

    fun saveLearned(rawKey: String, rawValue: String) {
        val key = normalizeKey(rawKey)
        val value = rawValue.trim()
        if (key.isEmpty() || value.isEmpty()) return
        memoryPrefs.edit().putString(KEY_PREFIX + key, value).apply()
    }

    fun getLearned(rawKey: String): String? {
        val key = normalizeKey(rawKey)
        if (key.isEmpty()) return null
        return memoryPrefs.getString(KEY_PREFIX + key, null)
    }

    fun isConfusingOrIncomplete(rawLower: String): Boolean {
        val text = normalizeKey(rawLower)
        if (text.isEmpty()) return true
        // Single character ("d", "c", "?")
        if (text.length == 1) return true
        // Standalone 1- or 2-digit number ("5", "12")
        if (STANDALONE_SHORT_NUMBER_REGEX.matches(text)) return true
        // Common microphone noise filler words
        if (text in MIC_NOISE_WORDS) return true
        // Repeated single character ("aaa", "ddd", "??")
        if (text.toSet().size == 1 && text.length <= 5) return true
        // Obvious keyboard mash
        if (text in KNOWN_GIBBERISH_INPUTS) return true
        // Long consonant-only ASCII word
        if (!text.any { it.isWhitespace() } &&
            text.all { it in 'a'..'z' } &&
            text.length >= 5 &&
            text.none { it in ASCII_VOWELS }
        ) {
            return true
        }
        return false
    }

    private fun isExecutableAction(text: String): Boolean {
        val lower = text.lowercase(Locale.ROOT).trim()
        return lower.startsWith("open ") ||
            lower.endsWith(" kholo") ||
            lower.endsWith(" chalu karo") ||
            lower.contains("kholo")
    }

    private fun isHindiText(text: String): Boolean =
        text.any { it in '\u0900'..'\u097F' }

    private fun normalizeKey(input: String): String =
        input.lowercase(Locale.ROOT)
            .trim()
            .replace(MULTI_SPACE_REGEX, " ")

    companion object {
        const val PREF_NAME = "jarvish_continuous_memory"
        private const val KEY_PREFIX = "learned_"
        private const val MAX_KEY_LEN = 120
        private const val MAX_VALUE_LEN = 600
        private const val ASCII_VOWELS = "aeiouy"

        private val TEACH_PREFIX_REGEX = Regex("^(seekho|sikho|learn)\\s+")
        private val MEANING_SEPARATOR_REGEX = Regex("\\s+(matlab|ka matlab|means|is|=)\\s+")
        private val FOLLOWUP_MEANING_PREFIX_REGEX = Regex("^(iska\\s+)?matlab\\s+")
        private val STANDALONE_SHORT_NUMBER_REGEX = Regex("^[0-9]{1,2}$")
        private val MULTI_SPACE_REGEX = Regex("\\s+")

        private val MIC_NOISE_WORDS = setOf("uh", "um", "hmm", "hm", "aa", "ah", "er")
        private val KNOWN_GIBBERISH_INPUTS = setOf(
            "abc", "abcd", "abcde", "xyz", "qwer", "qwerty", "asdf", "asdfg", "asdfgh",
            "zxcv", "zxcvb", "hjkl", "fghj", "dfgh", "jkll",
        )
    }
}
