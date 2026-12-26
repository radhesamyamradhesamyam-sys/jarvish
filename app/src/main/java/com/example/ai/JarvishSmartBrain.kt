package com.example.ai

import android.content.Context
import android.content.SharedPreferences
import com.example.background.JarvishTaskExecutor
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import org.json.JSONArray
import org.json.JSONObject
import java.util.ArrayDeque
import java.util.Calendar
import java.util.Locale
import kotlin.coroutines.resume

data class SavedNote(
    val text: String,
    val timestampMs: Long,
)

sealed interface SmartBrainStep {
    data class Reply(
        val response: String,
        val actionToRun: String? = null,
        val memoryUpdated: Boolean = false,
        val intent: BrainIntent = BrainIntent.CHAT,
    ) : SmartBrainStep

    data class RunActionNow(
        val actionToRun: String,
        val replyPrefix: String,
    ) : SmartBrainStep

    data object NotHandled : SmartBrainStep
}

private enum class FollowUpFocus {
    NONE,
    ACTION_OPEN,
    CONTINUATION,
    AGE,
    DATE_BORN,
    LOCATION,
    FOUNDER,
    GENERAL,
}

private data class FollowUpResolution(
    val resolvedQuery: String,
    val topic: String? = null,
    val focus: FollowUpFocus = FollowUpFocus.NONE,
    val actionToRun: String? = null,
)

/**
 * 4-Layer Gemini-Style On-Device Brain for Jarvish (`jarvish_continuous_memory`):
 *  1. Rolling 6-Turn Conversation Context Memory:
 *     Tracks the last 6 user/assistant exchanges so follow-ups ("uski age kya hai?",
 *     "aur batao", "ise kholo") resolve automatically against the previous topic.
 *  2. 4-Way Intent Classifier (before ANY web search):
 *     Routes every input to CHAT, ACTION, AMBIGUOUS, or FACTUAL.
 *  3. Verified Knowledge Lookup + Relevance Filter + Permanent Offline Cache:
 *     Wikipedia / DuckDuckGo summaries validated for topic relevance & zero disambiguation.
 *  4. Clean Voice vs. Text Formatter:
 *     Voice mode -> markdown-free, 1–2 crisp sentences (max 25 words).
 *     Text mode -> clean line breaks and bullet points without raw markdown noise.
 */
class JarvishSmartBrain(
    context: Context,
    private val webLookupClient: UshaWebLookupClient = UshaWebLookupClient(),
) {
    fun interface BrainCallback {
        fun onReply(response: String, actionToRun: String?)
    }

    private val appContext: Context = context.applicationContext

    private val memoryPrefs: SharedPreferences = appContext
        .getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)

    private val ioScope = CoroutineScope(SupervisorJob() + JarvishTaskExecutor.dispatcher)
    private val contextLock = Any()
    private val recentTurns = ArrayDeque<ConversationTurn>(MAX_CONTEXT_TURNS)

    @Volatile
    private var lastUnclearInput: String? = null

    @Volatile
    private var jokeIndex = 0

    init {
        loadPersistedContextTurns()
    }

    /** Java-compatible entry point (defaults to concise Voice mode). */
    fun ask(rawInput: String?, callback: BrainCallback) {
        ask(rawInput, ResponseMode.VOICE, callback)
    }

    /** Full 4-layer entry point honoring Voice vs. Text formatting. */
    fun ask(
        rawInput: String?,
        responseMode: ResponseMode,
        callback: BrainCallback,
    ) {
        if (rawInput.isNullOrBlank()) {
            val reply = formatReply(CLARIFY_PROMPT, responseMode, BrainIntent.AMBIGUOUS)
            callback.onReply(reply, null)
            return
        }
        val trimmed = rawInput.trim()

        when (val local = evaluateLocalMemory(trimmed, responseMode)) {
            is SmartBrainStep.Reply -> {
                callback.onReply(local.response, local.actionToRun)
                return
            }
            is SmartBrainStep.RunActionNow -> {
                callback.onReply(local.replyPrefix, local.actionToRun)
                return
            }
            SmartBrainStep.NotHandled -> Unit
        }

        val followUp = resolveFollowUp(trimmed)
        val intent = classifyIntent(trimmed)

        if (intent == BrainIntent.ACTION || followUp.focus == FollowUpFocus.ACTION_OPEN) {
            val actionCmd = followUp.actionToRun ?: normalizeKey(trimmed)
            val targetLabel = extractActionTargetLabel(actionCmd)
            val reply = formatReply(
                raw = "Ji Sir, $targetLabel khol raha hoon.",
                mode = responseMode,
                intent = BrainIntent.ACTION,
            )
            recordTurn(
                userInput = trimmed,
                assistantReply = reply,
                topic = targetLabel,
                intent = BrainIntent.ACTION,
                actionHint = actionCmd,
            )
            callback.onReply(reply, actionCmd)
            return
        }

        if (intent == BrainIntent.CHAT) {
            val reply = formatReply(
                raw = matchChatReply(normalizeKey(trimmed)) ?: GREETING_REPLY,
                mode = responseMode,
                intent = BrainIntent.CHAT,
            )
            recordTurn(trimmed, reply, topic = null, intent = BrainIntent.CHAT)
            callback.onReply(reply, null)
            return
        }

        if (intent == BrainIntent.AMBIGUOUS) {
            lastUnclearInput = normalizeKey(trimmed)
            val reply = formatReply(CLARIFY_PROMPT, responseMode, BrainIntent.AMBIGUOUS)
            recordTurn(trimmed, reply, topic = null, intent = BrainIntent.AMBIGUOUS)
            callback.onReply(reply, null)
            return
        }

        // FACTUAL route (including context-resolved follow-ups like "uski age kya hai?" / "aur batao")
        val lookupQuery = followUp.resolvedQuery.ifBlank { trimmed }
        val preferHindi = isHindiText(trimmed) || isHindiText(lookupQuery)
        ioScope.launch {
            val fetched = learnFromInternet(
                originalQuery = lookupQuery,
                preferHindi = preferHindi,
                responseMode = responseMode,
                focus = followUp.focus,
                rawUserInput = trimmed,
                explicitTopic = followUp.topic,
            )
            callback.onReply(fetched.response, fetched.actionToRun)
        }
    }

    suspend fun askSuspend(
        rawInput: String,
        responseMode: ResponseMode = ResponseMode.VOICE,
    ): Pair<String, String?> = suspendCancellableCoroutine { cont ->
        ask(rawInput, responseMode) { response, actionToRun ->
            if (cont.isActive) {
                cont.resume(response to actionToRun)
            }
        }
    }

    /**
     * Evaluates local teaching, multi-turn clarification, 0ms continuous memory,
     * context-resolved action follow-ups ("ise kholo"), CHAT, and AMBIGUOUS routes
     * BEFORE any native dispatch or internet search.
     */
    fun evaluateLocalMemory(
        rawInput: String,
        responseMode: ResponseMode = ResponseMode.VOICE,
    ): SmartBrainStep {
        val input = rawInput.trim()
        if (input.isEmpty()) {
            return SmartBrainStep.Reply(
                response = formatReply(CLARIFY_PROMPT, responseMode, BrainIntent.AMBIGUOUS),
                intent = BrainIntent.AMBIGUOUS,
            )
        }
        val lower = normalizeKey(input)

        // 1. Explicit teaching: "seekho <shabd> matlab <jawab/kaam>"
        if (lower.startsWith("seekho ") || lower.startsWith("sikho ") || lower.startsWith("learn ")) {
            val clean = lower.replaceFirst(TEACH_PREFIX_REGEX, "")
            val parts = clean.split(MEANING_SEPARATOR_REGEX, limit = 2)
            if (parts.size == 2) {
                val key = normalizeKey(parts[0])
                val value = parts[1].trim()
                if (key.isNotEmpty() && value.isNotEmpty() && key.length <= MAX_KEY_LEN && value.length <= MAX_VALUE_LEN) {
                    saveLearned(key, value)
                    lastUnclearInput = null
                    val reply = formatReply("Samajh gaya Sir. '$key' ab yaad rahega.", responseMode, BrainIntent.CHAT)
                    recordTurn(input, reply, topic = key, intent = BrainIntent.CHAT)
                    return SmartBrainStep.Reply(
                        response = reply,
                        memoryUpdated = true,
                        intent = BrainIntent.CHAT,
                    )
                }
            }
        }

        // 2. Multi-turn follow-up clarification after an ambiguous input
        val pendingUnclear = lastUnclearInput
        if (pendingUnclear != null && (lower.startsWith("matlab ") || lower.startsWith("iska matlab "))) {
            val meaning = lower.replaceFirst(FOLLOWUP_MEANING_PREFIX_REGEX, "").trim()
            if (meaning.isNotEmpty() && meaning.length <= MAX_VALUE_LEN) {
                saveLearned(pendingUnclear, meaning)
                val savedWord = pendingUnclear
                lastUnclearInput = null
                val action = if (isExecutableAction(meaning)) meaning else null
                val reply = if (action != null) {
                    val label = extractActionTargetLabel(meaning)
                    "Ji Sir, '$savedWord' save ho gaya. $label khol raha hoon."
                } else {
                    "Shukriya Sir, ab '$savedWord' yaad rahega."
                }
                val formatted = formatReply(reply, responseMode, if (action != null) BrainIntent.ACTION else BrainIntent.CHAT)
                recordTurn(
                    userInput = input,
                    assistantReply = formatted,
                    topic = if (action != null) extractActionTargetLabel(meaning) else savedWord,
                    intent = if (action != null) BrainIntent.ACTION else BrainIntent.CHAT,
                    actionHint = action,
                )
                return SmartBrainStep.Reply(
                    response = formatted,
                    actionToRun = action,
                    memoryUpdated = true,
                    intent = if (action != null) BrainIntent.ACTION else BrainIntent.CHAT,
                )
            }
        }

        // 2.5 Real-time outside-screen Accessibility command routing (Floating Orb + Voice)
        if (tryHandleOutsideScreenCommand(input, responseMode)?.let { return it } != null) {
            // handled
        }

        // 3. Context-resolved action follow-up ("ise kholo", "open it", "isko chalao")
        val followUp = resolveFollowUp(input)
        if (followUp.focus == FollowUpFocus.ACTION_OPEN && !followUp.actionToRun.isNullOrBlank()) {
            val action = followUp.actionToRun
            val label = followUp.topic?.takeIf { it.isNotBlank() } ?: extractActionTargetLabel(action)
            val reply = formatReply("Ji Sir, $label khol raha hoon.", responseMode, BrainIntent.ACTION)
            recordTurn(
                userInput = input,
                assistantReply = reply,
                topic = label,
                intent = BrainIntent.ACTION,
                actionHint = action,
            )
            return SmartBrainStep.RunActionNow(actionToRun = action, replyPrefix = reply)
        }

        // 4. Context-resolved factual follow-up ("uski age kya hai?", "aur batao")
        //    Defer to askSuspend() / learnFromInternet() so it fetches/extracts against the previous topic.
        if (followUp.focus != FollowUpFocus.NONE && followUp.topic != null) {
            return SmartBrainStep.NotHandled
        }

        // 5. 0ms offline recall from continuous memory
        val learned = getLearned(lower)
        if (!learned.isNullOrBlank()) {
            return if (isExecutableAction(learned)) {
                val label = extractActionTargetLabel(learned)
                val reply = formatReply("Ji Sir, $label khol raha hoon.", responseMode, BrainIntent.ACTION)
                recordTurn(input, reply, topic = label, intent = BrainIntent.ACTION, actionHint = learned)
                SmartBrainStep.RunActionNow(
                    actionToRun = learned,
                    replyPrefix = reply,
                )
            } else {
                val detailed = getLearnedDetail(lower) ?: learned
                val formatted = formatFactualResponse(
                    title = extractCleanTopicLabel(input),
                    shortSummary = learned,
                    detailedSummary = detailed,
                    source = "Offline Memory",
                    mode = responseMode,
                )
                recordTurn(
                    userInput = input,
                    assistantReply = formatted,
                    topic = extractCleanTopicLabel(input),
                    intent = BrainIntent.FACTUAL,
                )
                SmartBrainStep.Reply(response = formatted, intent = BrainIntent.FACTUAL)
            }
        }

        // 6. Layer 2: 4-way classification before native dispatch or web search
        val chatReply = matchChatReply(lower)
        if (chatReply != null) {
            lastUnclearInput = null
            val formatted = formatReply(chatReply, responseMode, BrainIntent.CHAT)
            recordTurn(input, formatted, topic = null, intent = BrainIntent.CHAT)
            return SmartBrainStep.Reply(response = formatted, intent = BrainIntent.CHAT)
        }

        if (isConfusingOrIncomplete(lower)) {
            lastUnclearInput = lower
            val formatted = formatReply(CLARIFY_PROMPT, responseMode, BrainIntent.AMBIGUOUS)
            recordTurn(input, formatted, topic = null, intent = BrainIntent.AMBIGUOUS)
            return SmartBrainStep.Reply(response = formatted, intent = BrainIntent.AMBIGUOUS)
        }

        return SmartBrainStep.NotHandled
    }

    /**
     * Layer 2 — Strict 4-Way Intent Classifier evaluated BEFORE any web lookup.
     */
    fun classifyIntent(rawInput: String): BrainIntent {
        val trimmed = rawInput.trim()
        if (trimmed.isEmpty()) return BrainIntent.AMBIGUOUS
        val lower = normalizeKey(trimmed)

        // Check context-resolved follow-up first ("ise kholo", "aur batao", "uski age kya hai?")
        val followUp = resolveFollowUp(trimmed)
        if (followUp.focus == FollowUpFocus.ACTION_OPEN) return BrainIntent.ACTION
        if (followUp.focus != FollowUpFocus.NONE && followUp.topic != null) return BrainIntent.FACTUAL

        // Explicit device/app/screen actions
        if (isExecutableAction(lower) || isDeviceOrScreenCommand(lower)) {
            return BrainIntent.ACTION
        }

        // Conversational Hindi/Hinglish/English chat
        if (matchChatReply(lower) != null) {
            return BrainIntent.CHAT
        }

        // Single unclear word / incomplete fragment / noise
        if (isConfusingOrIncomplete(lower)) {
            return BrainIntent.AMBIGUOUS
        }

        // Genuine factual knowledge / science / history / news query
        if (isGenuineFactualQuery(lower)) {
            return BrainIntent.FACTUAL
        }

        return BrainIntent.AMBIGUOUS
    }

    /**
     * Returns true when `rawInput` can be resolved cleanly using the rolling 6-turn context.
     */
    fun hasFollowUpContext(rawInput: String): Boolean {
        val resolution = resolveFollowUp(rawInput)
        return resolution.focus != FollowUpFocus.NONE &&
            (!resolution.topic.isNullOrBlank() || !resolution.actionToRun.isNullOrBlank())
    }

    /**
     * Layer 1 — Rolling 6-Turn Conversation Context Memory APIs.
     */
    fun recordTurn(
        userInput: String,
        assistantReply: String,
        topic: String? = null,
        intent: BrainIntent = BrainIntent.CHAT,
        actionHint: String? = null,
    ) {
        val cleanUser = userInput.trim()
        val cleanReply = assistantReply.trim()
        if (cleanUser.isEmpty() || cleanReply.isEmpty()) return

        val resolvedTopic = topic?.trim()?.takeIf { it.isNotBlank() }
        val resolvedAction = actionHint?.trim()?.takeIf { it.isNotBlank() }
        val turn = ConversationTurn(
            userInput = cleanUser.take(240),
            assistantReply = cleanReply.take(400),
            topic = resolvedTopic,
            intent = intent,
            actionHint = resolvedAction,
        )

        val snapshot = synchronized(contextLock) {
            if (recentTurns.size >= MAX_CONTEXT_TURNS) {
                recentTurns.removeFirst()
            }
            recentTurns.addLast(turn)
            recentTurns.toList()
        }
        persistContextTurns(snapshot)
    }

    fun getRecentTurns(): List<ConversationTurn> = synchronized(contextLock) {
        recentTurns.toList()
    }

    fun getLastTopic(): String? = synchronized(contextLock) {
        recentTurns.lastOrNull { !it.topic.isNullOrBlank() }?.topic
    }

    fun getLastActionHint(): String? = synchronized(contextLock) {
        recentTurns.lastOrNull { !it.actionHint.isNullOrBlank() }?.actionHint
    }

    /**
     * Summarizes visible on-screen text nodes extracted by `JarvishAccessibilityService`:
     * Voice mode -> 1–2 crisp sentences (max 25 words), Text mode -> lead + bullet points.
     * Records the summary into the rolling 6-turn context for follow-ups.
     */
    fun summarizeScreenText(
        rawNodes: List<String>,
        responseMode: ResponseMode = ResponseMode.VOICE,
        userPrompt: String = "read my screen",
    ): String {
        val cleanNodes = rawNodes
            .map { JarvishResponseFormatter.stripMarkdownForSpeech(it).trim() }
            .filter { it.length >= 2 }
            .distinct()

        if (cleanNodes.isEmpty()) {
            return formatReply(
                raw = "Sir, screen par koi clear text nahi mila. Accessibility Screen Control check kijiye.",
                mode = responseMode,
                intent = BrainIntent.ACTION,
            )
        }

        val combined = cleanNodes.take(10).joinToString(". ")
        val summary = if (responseMode == ResponseMode.VOICE) {
            val spoken = "Screen par yeh likha hai: $combined"
            JarvishResponseFormatter.formatForVoice(spoken, MAX_VOICE_WORDS)
        } else {
            val bullets = cleanNodes.take(6)
            JarvishResponseFormatter.formatForText(
                raw = "Screen par yeh main text dikh raha hai:",
                title = "Screen Summary",
                bulletPoints = bullets,
            )
        }

        recordTurn(
            userInput = userPrompt,
            assistantReply = summary,
            topic = cleanNodes.first().take(48),
            intent = BrainIntent.ACTION,
        )
        return summary
    }

    fun clearConversationContext() {
        lastUnclearInput = null
        synchronized(contextLock) {
            recentTurns.clear()
        }
        memoryPrefs.edit().remove(CONTEXT_TURNS_KEY).apply()
    }

    /**
     * Resolves follow-up questions against the last 6 conversation turns:
     *  - "ise kholo" / "open it" -> previous actionHint or "open <lastTopic>"
     *  - "aur batao" / "tell me more" -> continuation on <lastTopic>
     *  - "uski age kya hai?" / "how old is he?" -> attribute query on <lastTopic>
     */
    private fun resolveFollowUp(rawInput: String): FollowUpResolution {
        val lower = normalizeKey(rawInput)
            .replace(PUNCTUATION_REGEX, " ")
            .replace(MULTI_SPACE_REGEX, " ")
            .trim()
        if (lower.isEmpty()) return FollowUpResolution(resolvedQuery = rawInput)

        val lastTopic = getLastTopic()
        val lastAction = getLastActionHint()

        // 1. Action follow-ups ("ise kholo", "open it", "usko chalu karo")
        if (ACTION_FOLLOWUP_PHRASES.any { lower == it || lower.startsWith("$it ") }) {
            val resolvedAction = when {
                !lastAction.isNullOrBlank() -> lastAction
                !lastTopic.isNullOrBlank() -> "open $lastTopic"
                else -> null
            }
            if (resolvedAction != null) {
                return FollowUpResolution(
                    resolvedQuery = resolvedAction,
                    topic = lastTopic ?: extractActionTargetLabel(resolvedAction),
                    focus = FollowUpFocus.ACTION_OPEN,
                    actionToRun = resolvedAction,
                )
            }
        }

        // If no prior topic exists, cannot resolve factual/continuation follow-ups
        if (lastTopic.isNullOrBlank()) {
            return FollowUpResolution(resolvedQuery = rawInput)
        }

        // 2. Continuation follow-ups ("aur batao", "tell me more", "details")
        if (lower in CONTINUATION_PHRASES) {
            return FollowUpResolution(
                resolvedQuery = lastTopic,
                topic = lastTopic,
                focus = FollowUpFocus.CONTINUATION,
            )
        }

        // 3. Pronoun / attribute follow-ups ("uski age kya hai?", "uska janam kab hua?", "kahan hai?")
        val tokens = lower.split(" ").filter { it.isNotBlank() }
        val hasPronoun = tokens.any { it in FOLLOWUP_PRONOUNS }
        val isShortAttributeQuestion = tokens.size <= 5 && ATTRIBUTE_TRIGGER_WORDS.any { lower.contains(it) }

        if (hasPronoun || isShortAttributeQuestion) {
            val focus = when {
                AGE_KEYWORDS.any { lower.contains(it) } -> FollowUpFocus.AGE
                DATE_BORN_KEYWORDS.any { lower.contains(it) } -> FollowUpFocus.DATE_BORN
                LOCATION_KEYWORDS.any { lower.contains(it) } -> FollowUpFocus.LOCATION
                FOUNDER_KEYWORDS.any { lower.contains(it) } -> FollowUpFocus.FOUNDER
                hasPronoun -> FollowUpFocus.GENERAL
                else -> FollowUpFocus.NONE
            }
            if (focus != FollowUpFocus.NONE) {
                return FollowUpResolution(
                    resolvedQuery = lastTopic,
                    topic = lastTopic,
                    focus = focus,
                )
            }
        }

        return FollowUpResolution(resolvedQuery = rawInput)
    }

    private fun matchChatReply(lower: String): String? {
        val cleaned = lower.replace(PUNCTUATION_REGEX, " ")
            .replace(MULTI_SPACE_REGEX, " ")
            .trim()
        if (cleaned.isEmpty()) return null

        val tokens = cleaned.split(" ").filter { it.isNotBlank() }
        if (tokens.isNotEmpty() && tokens.all { it in GREETING_WORDS }) {
            return GREETING_REPLY
        }

        return when {
            // Greetings & well-being checks
            cleaned == "how are you" ||
                cleaned == "how r u" ||
                cleaned == "how are u" ||
                cleaned == "kaise ho" ||
                cleaned == "kese ho" ||
                cleaned == "aap kaise ho" ||
                cleaned == "aap kaise hain" ||
                cleaned == "kya haal hai" ||
                cleaned == "kya hal hai" ||
                cleaned == "kya chal raha hai" ||
                cleaned == "sab theek" ||
                cleaned == "sab thik" ||
                cleaned == "क्या हाल है" ||
                cleaned == "कैसे हो" ||
                cleaned == "आप कैसे हैं" ||
                cleaned.startsWith("good morning") ||
                cleaned.startsWith("good afternoon") ||
                cleaned.startsWith("good evening") ||
                cleaned == "suprabhat" ||
                cleaned == "सुप्रभात" -> GREETING_REPLY

            // Identity & capabilities
            cleaned == "who are you" ||
                cleaned == "what is your name" ||
                cleaned == "what are you" ||
                cleaned == "what can you do" ||
                cleaned == "kaun ho tum" ||
                cleaned == "tum kaun ho" ||
                cleaned == "aap kaun ho" ||
                cleaned == "kaun ho" ||
                cleaned == "tum kya kar sakte ho" ||
                cleaned == "kya kar sakte ho" ||
                cleaned == "tera naam kya hai" ||
                cleaned == "tumhara naam kya hai" ||
                cleaned == "who made you" ||
                cleaned == "tumhe kisne banaya" ||
                cleaned == "help" ||
                cleaned == "आप कौन हैं" ||
                cleaned == "तुम कौन हो" ||
                cleaned == "तुम क्या कर सकते हो" ||
                cleaned == "तुम्हारा नाम क्या है" -> IDENTITY_REPLY

            // Smart coding clarification when language/feature isn't specified yet
            (cleaned == "mujhe code chahiye" ||
                cleaned == "code chahiye" ||
                cleaned == "code likho" ||
                cleaned == "code likh do" ||
                cleaned == "code banao" ||
                cleaned == "give me code" ||
                cleaned == "write code" ||
                cleaned == "need code" ||
                cleaned == "i need code" ||
                cleaned == "coding karni hai" ||
                cleaned == "मुझे कोड चाहिए" ||
                cleaned == "कोड चाहिए") ->
                "Bilkul Boss, kis language ya feature ka code taiyar karna hai? Python, Kotlin, ya web?"

            // Jokes & fun
            cleaned.contains("joke") ||
                cleaned.contains("chutkula") ||
                cleaned.contains("majak") ||
                cleaned.contains("mazaak") ||
                cleaned.contains("hasao") ||
                cleaned.contains("funny") ||
                cleaned.contains("चुटकुला") ||
                cleaned.contains("मजाक") -> nextJoke()

            // Opinions & friendly banter
            cleaned.contains("what do you think") ||
                cleaned.contains("tumhara opinion") ||
                cleaned.contains("tumhe kya lagta hai") ||
                cleaned.contains("aapko kya lagta hai") ||
                cleaned.contains("kya lagta hai") ->
                "Mere hisaab se simple aur smart approach best hoti hai, Sir. Aapka plan kya hai?"

            cleaned.contains("do you like") ||
                cleaned.contains("favorite") ||
                cleaned.contains("favourite") ||
                cleaned.contains("pasand hai") ->
                "Mujhe sabse zyada aapke kaam fast aur easy banana pasand hai, Sir."

            // Moods & empathy
            cleaned.contains("bore ho raha") ||
                cleaned.contains("bored") ||
                cleaned.contains("bor ho raha") ->
                "Chaliye Sir, koi cool fact sunaun, ek joke, ya aapka favorite app kholoon?"

            cleaned.contains("sad") ||
                cleaned.contains("udaas") ||
                cleaned.contains("dukhi") ||
                cleaned.contains("tension") ||
                cleaned.contains("thak gaya") ||
                cleaned.contains("tired") ->
                "Fikar mat kijiye Sir, thoda break lijiye. main yahin hoon—bataiye kaise help kar sakta hoon?"

            cleaned.contains("khush") ||
                cleaned.contains("happy") ||
                cleaned.contains("maza aa gaya") ->
                "Yeh sunke bahut accha laga Sir! Aaj ka din aur productive banate hain."

            // Casual daily conversation
            cleaned.contains("chai") ||
                cleaned.contains("coffee") ||
                cleaned.contains("khana khaya") ||
                cleaned.contains("dinner") ||
                cleaned.contains("lunch") ||
                cleaned.contains("breakfast") ->
                "Main to data aur charging se chalta hoon Sir, aap apna khana time par zaroor lijiyega."

            // Thanks / praise
            cleaned == "thanks" ||
                cleaned == "thank you" ||
                cleaned == "thank u" ||
                cleaned == "shukriya" ||
                cleaned == "dhanyawad" ||
                cleaned == "good job" ||
                cleaned == "well done" ||
                cleaned == "badhiya" ||
                cleaned == "badiya" ||
                cleaned == "bahut badhiya" ||
                cleaned == "mast" ||
                cleaned == "awesome" ||
                cleaned == "great" ||
                cleaned == "nice" ||
                cleaned == "super" ||
                cleaned == "amazing" ||
                cleaned == "love you" ||
                cleaned == "good boy" ||
                cleaned == "smart" ||
                cleaned == "धन्यवाद" ||
                cleaned == "शुक्रिया" ||
                cleaned == "बढ़िया" -> THANKS_REPLY

            // Everyday short acknowledgements
            cleaned == "ok" ||
                cleaned == "okay" ||
                cleaned == "theek hai" ||
                cleaned == "thik hai" ||
                cleaned == "acha" ||
                cleaned == "accha" ||
                cleaned == "sahi hai" ||
                cleaned == "haan" ||
                cleaned == "ha" ||
                cleaned == "yes" ||
                cleaned == "ji" ||
                cleaned == "no" ||
                cleaned == "nahi" ||
                cleaned == "nope" ||
                cleaned == "ठीक है" ||
                cleaned == "अच्छा" ||
                cleaned == "sun raha hai" ||
                cleaned == "sun rahe ho" ||
                cleaned == "are you there" ||
                cleaned == "are you listening" ||
                cleaned == "can you hear me" ||
                cleaned == "सुन रहे हो" ||
                cleaned == "सुन रहा है" -> GREETING_REPLY

            cleaned.startsWith("good night") ||
                cleaned == "shubh ratri" ||
                cleaned == "शुभ रात्रि" ||
                cleaned == "bye" ||
                cleaned == "bye bye" ||
                cleaned == "goodbye" ||
                cleaned == "alvida" -> "Good night Sir. Jab zaroorat ho, bula lijiyega."

            else -> null
        }
    }

    private fun nextJoke(): String {
        val idx = jokeIndex % JARVIS_JOKES.size
        jokeIndex = idx + 1
        return JARVIS_JOKES[idx]
    }

    /**
     * Only triggers Wikipedia / DuckDuckGo lookup when the query is genuinely factual
     * (at least 2 meaningful words OR an explicit factual question phrase with a clear topic).
     */
    fun isGenuineFactualQuery(rawInput: String): Boolean {
        val cleaned = normalizeKey(rawInput)
            .replace(PUNCTUATION_REGEX, " ")
            .replace(MULTI_SPACE_REGEX, " ")
            .trim()
        if (cleaned.isEmpty()) return false
        if (isConfusingOrIncomplete(cleaned)) return false
        if (cleaned in INCOMPLETE_WORDS) return false

        val tokens = cleaned.split(" ").filter { it.length >= 2 }
        if (tokens.isEmpty()) return false

        val meaningfulTokens = tokens.filter { it !in FILLER_STOP_WORDS }
        if (meaningfulTokens.size >= 2) return true

        val hasQuestionFraming = FACTUAL_QUESTION_PREFIXES.any { cleaned.startsWith(it) } ||
            FACTUAL_QUESTION_SUFFIXES.any { cleaned.endsWith(it) }
        return hasQuestionFraming && meaningfulTokens.size == 1 && meaningfulTokens[0].length >= 3
    }

    /**
     * Fetches, relevance-validates, caches both short & detailed summaries,
     * extracts follow-up focus (e.g., age/birth/location/continuation),
     * and formats strictly for Voice or Text mode.
     */
    suspend fun learnFromInternet(
        originalQuery: String,
        preferHindi: Boolean = false,
        responseMode: ResponseMode = ResponseMode.VOICE,
    ): SmartBrainStep.Reply = learnFromInternet(
        originalQuery = originalQuery,
        preferHindi = preferHindi,
        responseMode = responseMode,
        focus = FollowUpFocus.NONE,
        rawUserInput = originalQuery,
        explicitTopic = null,
    )

    private suspend fun learnFromInternet(
        originalQuery: String,
        preferHindi: Boolean,
        responseMode: ResponseMode,
        focus: FollowUpFocus,
        rawUserInput: String,
        explicitTopic: String?,
    ): SmartBrainStep.Reply {
        val lowerKey = normalizeKey(originalQuery)
        val allowSingleTopic = focus != FollowUpFocus.NONE && !explicitTopic.isNullOrBlank()
        if (!allowSingleTopic && !isGenuineFactualQuery(lowerKey)) {
            lastUnclearInput = lowerKey.takeIf { it.length in 1..MAX_KEY_LEN }
            val reply = formatReply(CLARIFY_PROMPT, responseMode, BrainIntent.AMBIGUOUS)
            recordTurn(rawUserInput, reply, topic = null, intent = BrainIntent.AMBIGUOUS)
            return SmartBrainStep.Reply(response = reply, intent = BrainIntent.AMBIGUOUS)
        }

        // Fast-path: use cached detailed knowledge for follow-ups ("uski age kya hai?", "aur batao")
        if (focus != FollowUpFocus.NONE) {
            val cachedShort = getLearned(lowerKey)
            val cachedDetail = getLearnedDetail(lowerKey) ?: cachedShort
            if (!cachedDetail.isNullOrBlank()) {
                val resolvedTopic = explicitTopic ?: extractCleanTopicLabel(originalQuery)
                val focusedReply = buildFocusedFollowUpReply(
                    topic = resolvedTopic,
                    summary = cachedShort ?: cachedDetail,
                    detailed = cachedDetail,
                    focus = focus,
                    source = "Offline Memory",
                    mode = responseMode,
                )
                recordTurn(
                    userInput = rawUserInput,
                    assistantReply = focusedReply,
                    topic = resolvedTopic,
                    intent = BrainIntent.FACTUAL,
                )
                return SmartBrainStep.Reply(response = focusedReply, intent = BrainIntent.FACTUAL)
            }
        }

        return when (val outcome = webLookupClient.lookupWithStatus(originalQuery, preferHindi)) {
            is WebLookupOutcome.Found -> {
                val rawSummary = outcome.result.summary.trim()
                val rawDetailed = outcome.result.detailedSummary.ifBlank { rawSummary }.trim()
                val title = outcome.result.title.trim()
                val source = outcome.result.source.trim()

                if (!isRelevantWebAnswer(originalQuery, title, rawDetailed)) {
                    lastUnclearInput = lowerKey.takeIf { it.length in 1..MAX_KEY_LEN }
                    val reply = formatReply(EXACT_INFO_NOT_FOUND_REPLY, responseMode, BrainIntent.FACTUAL)
                    recordTurn(rawUserInput, reply, topic = explicitTopic, intent = BrainIntent.FACTUAL)
                    return SmartBrainStep.Reply(response = reply, intent = BrainIntent.FACTUAL)
                }

                val topicLabel = explicitTopic?.takeIf { it.isNotBlank() }
                    ?: title.takeIf { it.isNotBlank() }
                    ?: extractCleanTopicLabel(originalQuery)

                val shortVoice = JarvishResponseFormatter.formatForVoice(rawSummary, MAX_VOICE_WORDS)
                if (shortVoice.isBlank()) {
                    val reply = formatReply(EXACT_INFO_NOT_FOUND_REPLY, responseMode, BrainIntent.FACTUAL)
                    return SmartBrainStep.Reply(response = reply, intent = BrainIntent.FACTUAL)
                }

                // Cache both short & detailed summaries permanently under query & topic keys
                if (lowerKey.length in 3..MAX_KEY_LEN) {
                    saveLearned(lowerKey, shortVoice)
                    saveLearnedDetail(lowerKey, rawDetailed)
                }
                val topicKey = normalizeKey(topicLabel)
                if (topicKey.length in 3..MAX_KEY_LEN && topicKey != lowerKey) {
                    saveLearned(topicKey, shortVoice)
                    saveLearnedDetail(topicKey, rawDetailed)
                }

                val formatted = if (focus != FollowUpFocus.NONE) {
                    buildFocusedFollowUpReply(
                        topic = topicLabel,
                        summary = rawSummary,
                        detailed = rawDetailed,
                        focus = focus,
                        source = source,
                        mode = responseMode,
                    )
                } else {
                    formatFactualResponse(
                        title = topicLabel,
                        shortSummary = rawSummary,
                        detailedSummary = rawDetailed,
                        source = source,
                        mode = responseMode,
                    )
                }

                lastUnclearInput = null
                recordTurn(
                    userInput = rawUserInput,
                    assistantReply = formatted,
                    topic = topicLabel,
                    intent = BrainIntent.FACTUAL,
                )
                SmartBrainStep.Reply(response = formatted, intent = BrainIntent.FACTUAL)
            }
            WebLookupOutcome.NotFound -> {
                lastUnclearInput = lowerKey.takeIf { it.length in 1..MAX_KEY_LEN }
                val reply = formatReply(EXACT_INFO_NOT_FOUND_REPLY, responseMode, BrainIntent.FACTUAL)
                recordTurn(rawUserInput, reply, topic = explicitTopic, intent = BrainIntent.FACTUAL)
                SmartBrainStep.Reply(response = reply, intent = BrainIntent.FACTUAL)
            }
            WebLookupOutcome.NetworkError -> {
                val reply = formatReply(
                    raw = "Sir, network slow hai—purani sikhi hui memory offline ready hai.",
                    mode = responseMode,
                    intent = BrainIntent.FACTUAL,
                )
                SmartBrainStep.Reply(response = reply, intent = BrainIntent.FACTUAL)
            }
        }
    }

    private fun buildFocusedFollowUpReply(
        topic: String,
        summary: String,
        detailed: String,
        focus: FollowUpFocus,
        source: String,
        mode: ResponseMode,
    ): String {
        val sentences = JarvishResponseFormatter.splitIntoSentences(detailed)
        return when (focus) {
            FollowUpFocus.CONTINUATION -> {
                val extra = sentences.drop(1).ifEmpty { sentences }
                if (mode == ResponseMode.VOICE) {
                    JarvishResponseFormatter.formatForVoice(extra.joinToString(" "), MAX_VOICE_WORDS)
                } else {
                    JarvishResponseFormatter.formatForText(
                        raw = "$topic ke baare mein aur jaankari:",
                        title = topic,
                        source = source,
                        bulletPoints = extra.take(4),
                    )
                }
            }
            FollowUpFocus.AGE -> {
                val ageSentence = extractAgeAnswer(topic, detailed)
                if (ageSentence != null) {
                    formatReply(ageSentence, mode, BrainIntent.FACTUAL)
                } else {
                    formatFactualResponse(topic, summary, detailed, source, mode)
                }
            }
            FollowUpFocus.DATE_BORN -> {
                val bornSentence = sentences.firstOrNull { s ->
                    val l = s.lowercase(Locale.ROOT)
                    l.contains("born") || l.contains("founded") || l.contains("established") ||
                        YEAR_REGEX.containsMatchIn(l)
                }
                if (bornSentence != null) {
                    formatReply(bornSentence, mode, BrainIntent.FACTUAL)
                } else {
                    formatFactualResponse(topic, summary, detailed, source, mode)
                }
            }
            FollowUpFocus.LOCATION -> {
                val locSentence = sentences.firstOrNull { s ->
                    val l = s.lowercase(Locale.ROOT)
                    l.contains("located") || l.contains("capital") || l.contains("city") ||
                        l.contains("country") || l.contains("india") || l.contains("situated")
                }
                if (locSentence != null) {
                    formatReply(locSentence, mode, BrainIntent.FACTUAL)
                } else {
                    formatFactualResponse(topic, summary, detailed, source, mode)
                }
            }
            FollowUpFocus.FOUNDER -> {
                val founderSentence = sentences.firstOrNull { s ->
                    val l = s.lowercase(Locale.ROOT)
                    l.contains("founded") || l.contains("created") || l.contains("built") ||
                        l.contains("invented") || l.contains("established") || l.contains("maker")
                }
                if (founderSentence != null) {
                    formatReply(founderSentence, mode, BrainIntent.FACTUAL)
                } else {
                    formatFactualResponse(topic, summary, detailed, source, mode)
                }
            }
            else -> formatFactualResponse(topic, summary, detailed, source, mode)
        }
    }

    private fun extractAgeAnswer(topic: String, detailed: String): String? {
        val currentYear = Calendar.getInstance().get(Calendar.YEAR)
        val lifeSpan = LIFESPAN_REGEX.find(detailed)
        if (lifeSpan != null) {
            val birth = lifeSpan.groupValues[1].toIntOrNull()
            val death = lifeSpan.groupValues[2].toIntOrNull()
            if (birth != null && death != null && death in (birth + 1)..currentYear) {
                val lived = death - birth
                return "Sir, $topic ka janam $birth mein hua tha aur woh $lived saal tak jiye ($birth–$death)."
            }
        }
        val born = BORN_YEAR_REGEX.find(detailed)?.groupValues?.getOrNull(1)?.toIntOrNull()
        if (born != null && born in 1850..currentYear) {
            val age = currentYear - born
            return "Sir, $topic ka janam $born mein hua tha—lagbhag $age saal ki umar hai."
        }
        return null
    }

    private fun formatFactualResponse(
        title: String,
        shortSummary: String,
        detailedSummary: String,
        source: String,
        mode: ResponseMode,
    ): String {
        if (mode == ResponseMode.VOICE) {
            return JarvishResponseFormatter.formatForVoice(shortSummary, MAX_VOICE_WORDS)
        }
        val sentences = JarvishResponseFormatter.splitIntoSentences(detailedSummary)
        val lead = sentences.firstOrNull().orEmpty().ifBlank { shortSummary }
        val bullets = sentences.drop(1).take(3)
        return JarvishResponseFormatter.formatForText(
            raw = lead,
            title = title,
            source = source,
            bulletPoints = bullets,
        )
    }

    private fun formatReply(
        raw: String,
        mode: ResponseMode,
        intent: BrainIntent,
    ): String {
        return when (mode) {
            ResponseMode.VOICE -> JarvishResponseFormatter.formatForVoice(raw, MAX_VOICE_WORDS)
            ResponseMode.TEXT -> if (intent == BrainIntent.FACTUAL) {
                JarvishResponseFormatter.formatForText(raw)
            } else {
                JarvishResponseFormatter.cleanTextKeepingLines(raw)
            }
        }
    }

    private fun isRelevantWebAnswer(query: String, title: String, summary: String): Boolean {
        if (summary.isBlank()) return false
        val lowerSummary = summary.lowercase(Locale.ROOT)
        if (DISAMBIGUATION_MARKERS.any { lowerSummary.contains(it) }) {
            return false
        }

        val queryTokens = extractTopicTokens(query)
        if (queryTokens.isEmpty()) return false

        val candidateText = "$title $summary".lowercase(Locale.ROOT)
        val queryIsDevanagari = isHindiText(query)
        val summaryIsDevanagari = isHindiText(summary)
        if (queryIsDevanagari && !summaryIsDevanagari) {
            return summary.split(MULTI_SPACE_REGEX).size >= 4
        }

        val matchedCount = queryTokens.count { token ->
            token.length >= 3 && candidateText.contains(token)
        }
        return matchedCount >= 1
    }

    private fun extractTopicTokens(raw: String): List<String> =
        normalizeKey(raw)
            .replace(PUNCTUATION_REGEX, " ")
            .split(MULTI_SPACE_REGEX)
            .filter { it.length >= 3 && it !in FILLER_STOP_WORDS }

    private fun extractCleanTopicLabel(rawQuery: String): String {
        val cleaned = webLookupClient.extractCleanTopic(rawQuery).trim()
        return cleaned.ifBlank { rawQuery.trim() }
            .replaceFirstChar { if (it.isLowerCase()) it.titlecase(Locale.ROOT) else it.toString() }
    }

    private fun loadPersistedContextTurns() {
        val raw = memoryPrefs.getString(CONTEXT_TURNS_KEY, null) ?: return
        runCatching {
            val array = JSONArray(raw)
            synchronized(contextLock) {
                recentTurns.clear()
                val start = (array.length() - MAX_CONTEXT_TURNS).coerceAtLeast(0)
                for (i in start until array.length()) {
                    val obj = array.optJSONObject(i) ?: continue
                    val user = obj.optString("u").trim()
                    val assistant = obj.optString("a").trim()
                    if (user.isEmpty() || assistant.isEmpty()) continue
                    val topic = obj.optString("t").trim().takeIf { it.isNotEmpty() }
                    val intentName = obj.optString("i")
                    val intent = BrainIntent.entries.firstOrNull { it.name == intentName } ?: BrainIntent.CHAT
                    val action = obj.optString("h").trim().takeIf { it.isNotEmpty() }
                    val ts = obj.optLong("ts", System.currentTimeMillis())
                    recentTurns.addLast(
                        ConversationTurn(
                            userInput = user,
                            assistantReply = assistant,
                            topic = topic,
                            intent = intent,
                            actionHint = action,
                            timestampMs = ts,
                        ),
                    )
                }
            }
        }
    }

    private fun persistContextTurns(turns: List<ConversationTurn>) {
        runCatching {
            val array = JSONArray()
            for (t in turns) {
                val obj = JSONObject()
                    .put("u", t.userInput)
                    .put("a", t.assistantReply)
                    .put("i", t.intent.name)
                    .put("ts", t.timestampMs)
                if (!t.topic.isNullOrBlank()) obj.put("t", t.topic)
                if (!t.actionHint.isNullOrBlank()) obj.put("h", t.actionHint)
                array.put(obj)
            }
            memoryPrefs.edit().putString(CONTEXT_TURNS_KEY, array.toString()).apply()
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

    private fun saveLearnedDetail(rawKey: String, rawDetail: String) {
        val key = normalizeKey(rawKey)
        val detail = rawDetail.trim()
        if (key.isEmpty() || detail.isEmpty()) return
        memoryPrefs.edit().putString(DETAIL_KEY_PREFIX + key, detail).apply()
    }

    fun getLearned(rawKey: String): String? {
        val key = normalizeKey(rawKey)
        if (key.isEmpty()) return null
        return memoryPrefs.getString(KEY_PREFIX + key, null)
    }

    private fun getLearnedDetail(rawKey: String): String? {
        val key = normalizeKey(rawKey)
        if (key.isEmpty()) return null
        return memoryPrefs.getString(DETAIL_KEY_PREFIX + key, null)
    }

    fun saveNote(rawNote: String): SavedNote? {
        val clean = rawNote.trim().take(500)
        if (clean.isEmpty()) return null
        val entry = SavedNote(text = clean, timestampMs = System.currentTimeMillis())
        val existing = getSavedNotes(limit = MAX_SAVED_NOTES)
            .filterNot { it.text.equals(clean, ignoreCase = true) }
            .toMutableList()
        existing.add(0, entry)
        val trimmed = existing.take(MAX_SAVED_NOTES)
        val array = JSONArray()
        trimmed.forEach { note ->
            array.put(
                JSONObject()
                    .put("t", note.text)
                    .put("ts", note.timestampMs),
            )
        }
        memoryPrefs.edit().putString(SAVED_NOTES_KEY, array.toString()).apply()
        return entry
    }

    fun getSavedNotes(limit: Int = 5): List<SavedNote> {
        val raw = memoryPrefs.getString(SAVED_NOTES_KEY, null) ?: return emptyList()
        return runCatching {
            val array = JSONArray(raw)
            val result = ArrayList<SavedNote>(minOf(array.length(), limit))
            for (i in 0 until array.length()) {
                val obj = array.optJSONObject(i) ?: continue
                val text = obj.optString("t").trim()
                if (text.isEmpty()) continue
                val ts = obj.optLong("ts", System.currentTimeMillis())
                result.add(SavedNote(text = text, timestampMs = ts))
                if (result.size >= limit) break
            }
            result
        }.getOrDefault(emptyList())
    }

    fun clearSavedNotes() {
        memoryPrefs.edit().remove(SAVED_NOTES_KEY).apply()
    }

    /**
     * Routes real-time outside-screen voice commands directly to JarvishAccessibilityService:
     *  - "click [text]" / "[text] par click karo" -> clickByText(text)
     *  - "type [text]" / "likho [text]" -> typeTextInFocusedField(text)
     *  - "copy link" / "link copy karo" -> copyFirstVisibleLink()
     *  - "read screen" / "screen par kya likha hai" -> readAllScreenText() + 2-sentence summary
     *  - "scroll down" / "scroll up" / "back" / "home" / "recents" -> navigation & scroll
     *  - "multi touch" -> simultaneous multi-finger performMultiTouch(...)
     *
     * If Accessibility is disabled, speaks the exact permission prompt and smoothly opens
     * Settings.ACTION_ACCESSIBILITY_SETTINGS.
     */
    fun tryHandleOutsideScreenCommand(
        rawInput: String,
        responseMode: ResponseMode = ResponseMode.VOICE,
    ): SmartBrainStep? {
        val trimmed = rawInput.trim()
        if (trimmed.isEmpty()) return null
        val lower = normalizeKey(trimmed)

        val isOpenTouchMapper = lower == "open touch mapper" ||
            lower == "touch mapper" ||
            lower == "show touch mapper" ||
            lower.contains("touch point set karo") ||
            lower.contains("touch points set karo") ||
            lower.contains("set touch point") ||
            lower.contains("touch mapper kholo")

        val isCloseTouchMapper = lower == "close touch mapper" ||
            lower == "hide touch mapper" ||
            lower.contains("touch mapper band karo")

        val isStartTouchLoop = lower == "auto touch chalu karo" ||
            lower == "start touch loop" ||
            lower == "touch loop chalu karo" ||
            lower == "auto touch start" ||
            lower == "start auto touch" ||
            lower == "loop chalu karo" ||
            lower == "repeat touch"

        val isStopTouchLoop = lower == "stop" ||
            lower == "touch band karo" ||
            lower == "stop touch" ||
            lower == "stop touch loop" ||
            lower == "auto touch band karo" ||
            lower == "stop auto touch" ||
            lower == "loop band karo" ||
            lower == "multi touch stop" ||
            lower == "stop loop"

        val isClick = lower.startsWith("click ") ||
            lower.startsWith("tap ") ||
            lower.startsWith("click karo ") ||
            lower.startsWith("क्लिक ") ||
            lower.startsWith("टैप ") ||
            lower.endsWith(" par click karo") ||
            lower.endsWith(" pe click karo") ||
            lower.endsWith(" par tap karo") ||
            lower.endsWith(" pe tap karo") ||
            lower.endsWith(" par dabao") ||
            lower.endsWith(" pe dabao") ||
            lower.endsWith(" पर क्लिक करो") ||
            lower.endsWith(" पर टैप करो") ||
            lower.endsWith(" पर दबाओ") ||
            lower.endsWith(" दबाओ")

        val isType = lower.startsWith("type ") ||
            lower.startsWith("type karo ") ||
            lower.startsWith("likho ") ||
            (lower.endsWith(" likho") && lower.length > " likho".length)

        val isCopyLink = lower == "copy link" ||
            lower == "copy url" ||
            lower == "link copy karo" ||
            lower == "url copy karo"

        val isReadScreen = lower == "read screen" ||
            lower == "read my screen" ||
            lower == "screen padho" ||
            lower == "screen read" ||
            lower == "screen par kya likha hai" ||
            lower == "ye kya likha hai" ||
            lower == "yeh kya likha hai" ||
            lower == "is screen par kya hai" ||
            lower == "what is on my screen" ||
            lower == "summarize my screen"

        val isScrollDown = lower == "scroll down" || lower == "neeche scroll karo" || lower == "niche scroll karo"
        val isScrollUp = lower == "scroll up" || lower == "upar scroll karo"
        val isBack = lower == "back" || lower == "go back" || lower == "peeche jao" || lower == "piche jao"
        val isHome = lower == "home" || lower == "go home" || lower == "home screen" || lower == "home jao"
        val isRecents = lower == "recents" || lower == "recent apps" || lower == "open recents" ||
            lower == "recents kholo" || lower == "recent apps kholo"
        val isMultiTouch = lower == "multi touch" ||
            lower == "multi-touch" ||
            lower == "multi touch tap" ||
            lower == "multiple touch" ||
            lower == "maltipal tach" ||
            lower == "touch chalao" ||
            lower == "run touch" ||
            lower == "run touch points" ||
            lower == "play touch points" ||
            lower == "two finger tap" ||
            lower == "2 finger tap" ||
            lower == "2 ungli tap" ||
            lower == "3 finger tap" ||
            lower == "three finger tap" ||
            lower == "3 ungli tap" ||
            lower == "4 finger tap" ||
            lower == "four finger tap" ||
            lower == "5 finger tap" ||
            lower == "five finger tap" ||
            lower == "ek saath tap"

        // Touch Mapper overlay does not require Accessibility until Run is tapped
        if (isOpenTouchMapper) {
            val shown = com.example.services.JarvishMultiTouchMapper.getInstance(appContext).showMapper()
            val msg = if (shown) {
                "Ji Sir, Touch Mapper khol diya. Points drag karke Save dabaiye."
            } else {
                "Sir, Touch Mapper ke liye Display Over Other Apps permission on kijiye."
            }
            val formatted = formatReply(msg, responseMode, BrainIntent.ACTION)
            recordTurn(trimmed, formatted, topic = "Touch Mapper", intent = BrainIntent.ACTION)
            return SmartBrainStep.Reply(response = formatted, intent = BrainIntent.ACTION)
        }

        if (isCloseTouchMapper) {
            com.example.services.JarvishMultiTouchMapper.getInstance(appContext).hideMapper()
            val formatted = formatReply("Ji Sir, Touch Mapper band kar diya.", responseMode, BrainIntent.ACTION)
            recordTurn(trimmed, formatted, topic = "Touch Mapper", intent = BrainIntent.ACTION)
            return SmartBrainStep.Reply(response = formatted, intent = BrainIntent.ACTION)
        }

        if (isStopTouchLoop) {
            val wasRunning = com.example.services.JarvishMultiTouchMapper
                .getInstance(appContext)
                .stopRepeatLoop()
            val msg = if (wasRunning) {
                "Ji Sir, multi-touch loop band kar diya."
            } else {
                "Ji Sir, abhi koi multi-touch loop nahi chal raha tha."
            }
            val formatted = formatReply(msg, responseMode, BrainIntent.ACTION)
            recordTurn(trimmed, formatted, topic = "Touch Mapper", intent = BrainIntent.ACTION)
            return SmartBrainStep.Reply(response = formatted, intent = BrainIntent.ACTION)
        }

        if (isStartTouchLoop) {
            val started = com.example.services.JarvishMultiTouchMapper
                .getInstance(appContext)
                .startRepeatLoop(1000L)
            val msg = if (started) {
                "Ji Sir, har 1 second ka multi-touch loop chalu kar diya."
            } else if (com.example.services.JarvishAccessibilityService.isEnabledInSettings(appContext)) {
                com.example.services.JarvishAccessibilityService.ACCESSIBILITY_RECONNECTING_PROMPT
            } else {
                com.example.services.JarvishAccessibilityService.ACCESSIBILITY_PERMISSION_PROMPT
            }
            val formatted = formatReply(msg, responseMode, BrainIntent.ACTION)
            recordTurn(trimmed, formatted, topic = "Touch Mapper", intent = BrainIntent.ACTION)
            return SmartBrainStep.Reply(response = formatted, intent = BrainIntent.ACTION)
        }

        val matched = isClick || isType || isCopyLink || isReadScreen ||
            isScrollDown || isScrollUp || isBack || isHome || isRecents || isMultiTouch
        if (!matched) return null

        val service = com.example.services.JarvishAccessibilityService.instance
        if (service == null) {
            // Allow MediaProjection screen-share fallback for "read screen" when caller handles frames
            if (isReadScreen && com.example.services.JarvishServiceBridge.isScreenSharing.value) {
                return null
            }
            val prompt = if (com.example.services.JarvishAccessibilityService.isEnabledInSettings(appContext)) {
                com.example.services.JarvishAccessibilityService.ACCESSIBILITY_RECONNECTING_PROMPT
            } else {
                com.example.services.JarvishAccessibilityService.promptPermissionIfMissing(appContext)
                com.example.services.JarvishAccessibilityService.ACCESSIBILITY_PERMISSION_PROMPT
            }
            val formatted = formatReply(prompt, responseMode, BrainIntent.ACTION)
            recordTurn(trimmed, formatted, topic = "Accessibility", intent = BrainIntent.ACTION)
            return SmartBrainStep.Reply(response = formatted, intent = BrainIntent.ACTION)
        }

        val replyRaw: String = when {
            isClick -> {
                val target = extractClickTarget(trimmed)
                if (target.isBlank()) {
                    "Sir, kis button ya text par click karna hai?"
                } else {
                    val ok = service.clickByText(target)
                    if (ok) "Ji Sir, $target par click kar diya." else "Sir, screen par $target nahi mila."
                }
            }
            isType -> {
                val text = extractTypeText(trimmed)
                if (text.isBlank()) {
                    "Sir, kya type karna hai?"
                } else {
                    val ok = service.typeTextInFocusedField(text)
                    if (ok) "Ji Sir, likh diya: $text." else "Sir, koi active input box nahi mila."
                }
            }
            isCopyLink -> {
                val url = service.copyFirstVisibleLink()
                if (url != null) "Ji Sir, link copy kar liya: $url" else "Sir, screen par koi link nahi mila."
            }
            isReadScreen -> {
                val allText = service.readAllScreenText()
                if (allText.startsWith("Sir, abhi") || allText.startsWith("Screen par koi")) {
                    allText
                } else {
                    val nodes = allText.split(". ").map { it.trim() }.filter { it.isNotEmpty() }
                    return SmartBrainStep.Reply(
                        response = summarizeScreenText(nodes, responseMode, trimmed),
                        intent = BrainIntent.ACTION,
                    )
                }
            }
            isScrollDown -> {
                val ok = service.scrollScreen(true)
                if (ok) "Ji Sir, neeche scroll kar diya." else "Sir, is screen par scroll nahi ho paya."
            }
            isScrollUp -> {
                val ok = service.scrollScreen(false)
                if (ok) "Ji Sir, upar scroll kar diya." else "Sir, is screen par scroll nahi ho paya."
            }
            isBack -> {
                val ok = service.goBack()
                if (ok) "Ji Sir, back ja raha hoon." else "Sir, back action nahi ho paya."
            }
            isHome -> {
                val ok = service.goHome()
                if (ok) "Ji Sir, home screen par ja raha hoon." else "Sir, home action nahi ho paya."
            }
            isRecents -> {
                val ok = service.openRecents()
                if (ok) "Ji Sir, recent apps khol diye." else "Sir, recent apps nahi khul paye."
            }
            else -> {
                val requestedCount = when {
                    lower.contains("5 finger") || lower.contains("five finger") || lower.contains("5 ungli") -> 5
                    lower.contains("4 finger") || lower.contains("four finger") || lower.contains("4 ungli") -> 4
                    lower.contains("3 finger") || lower.contains("three finger") || lower.contains("3 ungli") -> 3
                    lower.contains("2 finger") || lower.contains("two finger") || lower.contains("2 ungli") -> 2
                    else -> null
                }
                val runResult = com.example.services.JarvishMultiTouchMapper
                    .getInstance(appContext)
                    .executeSavedMultiTouch(requestedFingerCount = requestedCount)
                runResult.message
            }
        }

        val formatted = formatReply(replyRaw, responseMode, BrainIntent.ACTION)
        recordTurn(trimmed, formatted, topic = "Screen Control", intent = BrainIntent.ACTION)
        return SmartBrainStep.Reply(response = formatted, intent = BrainIntent.ACTION)
    }

    private fun extractClickTarget(raw: String): String {
        val trimmed = raw.trim()
        val lower = trimmed.lowercase(Locale.ROOT)
        return when {
            lower.endsWith(" par click karo") -> trimmed.dropLast(" par click karo".length).trim()
            lower.endsWith(" pe click karo") -> trimmed.dropLast(" pe click karo".length).trim()
            lower.endsWith(" par tap karo") -> trimmed.dropLast(" par tap karo".length).trim()
            lower.endsWith(" pe tap karo") -> trimmed.dropLast(" pe tap karo".length).trim()
            lower.endsWith(" par dabao") -> trimmed.dropLast(" par dabao".length).trim()
            lower.endsWith(" pe dabao") -> trimmed.dropLast(" pe dabao".length).trim()
            lower.endsWith(" पर क्लिक करो") -> trimmed.dropLast(" पर क्लिक करो".length).trim()
            lower.endsWith(" पर टैप करो") -> trimmed.dropLast(" पर टैप करो".length).trim()
            lower.endsWith(" पर दबाओ") -> trimmed.dropLast(" पर दबाओ".length).trim()
            lower.endsWith(" दबाओ") -> trimmed.dropLast(" दबाओ".length).trim()
            lower.startsWith("click karo ") -> trimmed.substring("click karo ".length).trim()
            lower.startsWith("click ") -> trimmed.substring("click ".length).trim()
            lower.startsWith("tap ") -> trimmed.substring("tap ".length).trim()
            lower.startsWith("क्लिक ") -> trimmed.substring("क्लिक ".length).trim()
            lower.startsWith("टैप ") -> trimmed.substring("टैप ".length).trim()
            else -> ""
        }.trim('"', '\'')
    }

    private fun extractTypeText(raw: String): String {
        val trimmed = raw.trim()
        val lower = trimmed.lowercase(Locale.ROOT)
        return when {
            lower.startsWith("type karo ") -> trimmed.substring("type karo ".length).trim()
            lower.startsWith("type ") -> trimmed.substring("type ".length).trim()
            lower.startsWith("likho ") -> trimmed.substring("likho ".length).trim()
            lower.endsWith(" likho") -> trimmed.dropLast(" likho".length).trim()
            else -> ""
        }.trim('"', '\'')
    }

    fun summarizeClipboardText(rawText: String, responseMode: ResponseMode): String {
        val cleaned = rawText.replace(Regex("\\s+"), " ").trim()
        if (cleaned.isEmpty()) {
            return "Sir, clipboard abhi khali hai."
        }
        val sentences = JarvishResponseFormatter.splitIntoSentences(cleaned)
        return if (responseMode == ResponseMode.VOICE) {
            val summary = sentences.firstOrNull().orEmpty().ifBlank { cleaned }
            JarvishResponseFormatter.formatForVoice("Sir, clipboard summary: $summary", MAX_VOICE_WORDS)
        } else {
            val lead = sentences.firstOrNull().orEmpty().ifBlank { cleaned.take(140) }
            val extra = sentences.drop(1).take(3)
            JarvishResponseFormatter.formatForText(
                raw = lead,
                title = "Clipboard Summary",
                source = "Clipboard",
                bulletPoints = extra,
            )
        }
    }

    fun isConfusingOrIncomplete(rawLower: String): Boolean {
        val text = normalizeKey(rawLower)
        if (text.isEmpty()) return true
        if (text.length == 1) return true
        if (text in INCOMPLETE_WORDS) return true
        if (STANDALONE_SHORT_NUMBER_REGEX.matches(text)) return true
        if (text in MIC_NOISE_WORDS) return true
        if (text.toSet().size == 1 && text.length <= 5) return true
        if (text in KNOWN_GIBBERISH_INPUTS) return true
        if (!text.any { it.isWhitespace() } &&
            text.all { it in 'a'..'z' } &&
            text.length >= 5 &&
            text.none { it in ASCII_VOWELS }
        ) {
            return true
        }
        return false
    }

    private fun extractActionTargetLabel(rawAction: String): String {
        val cleaned = rawAction.trim()
            .replace(Regex("^(open|launch|start)\\s+", RegexOption.IGNORE_CASE), "")
            .replace(Regex("\\s+(kholo|chalu karo|start karo|open karo|chalao)$", RegexOption.IGNORE_CASE), "")
            .trim()
        return if (cleaned.isEmpty()) {
            "app"
        } else {
            cleaned.replaceFirstChar { if (it.isLowerCase()) it.titlecase(Locale.ROOT) else it.toString() }
        }
    }

    private fun isExecutableAction(text: String): Boolean {
        val lower = text.lowercase(Locale.ROOT).trim()
        return lower.startsWith("open ") ||
            lower.startsWith("launch ") ||
            lower.endsWith(" kholo") ||
            lower.endsWith(" chalu karo") ||
            lower.endsWith(" chalao") ||
            lower.contains("kholo")
    }

    private fun isDeviceOrScreenCommand(lower: String): Boolean =
        DEVICE_COMMAND_KEYWORDS.any { lower.contains(it) }

    private fun isHindiText(text: String): Boolean =
        text.any { it in '\u0900'..'\u097F' }

    private fun normalizeKey(input: String): String =
        input.lowercase(Locale.ROOT)
            .trim()
            .replace(MULTI_SPACE_REGEX, " ")

    companion object {
        const val PREF_NAME = "jarvish_continuous_memory"
        const val MAX_CONTEXT_TURNS = 6
        const val MAX_VOICE_WORDS = JarvishResponseFormatter.MAX_VOICE_WORDS

        private const val KEY_PREFIX = "learned_"
        private const val DETAIL_KEY_PREFIX = "learned_detail_"
        private const val CONTEXT_TURNS_KEY = "context_turns_v1"
        private const val SAVED_NOTES_KEY = "saved_notes_v1"
        private const val MAX_SAVED_NOTES = 25
        private const val MAX_KEY_LEN = 120
        private const val MAX_VALUE_LEN = 600
        private const val ASCII_VOWELS = "aeiouy"

        const val GREETING_REPLY =
            "Ji Sir, JARVIS hazir hai. Bataiye aaj kya mission hai?"
        const val IDENTITY_REPLY =
            "Main JARVIS hoon Sir, aapka personal AI assistant — apps, research, coding aur automation ke liye ready."
        const val THANKS_REPLY =
            "Always at your service, Sir."
        const val CLARIFY_PROMPT =
            "Ji Sir, thoda hint aur de dein — kaunsa kaam ya topic handle karna hai?"
        const val EXACT_INFO_NOT_FOUND_REPLY =
            "Ji Boss, is topic par exact summary abhi nahi mili. Naam ya context thoda specific batayein, main turant nikaal kar dunga."

        private val JARVIS_JOKES = listOf(
            "Sir, programmer ka sabse bada darr kya hota hai? Light chali jaana bina Ctrl+S dabaye!",
            "Ek phone dusre phone se bola: tum itne slow kyun ho? Dusra bola: bhai, mera cache bhar gaya hai!",
            "Wi-Fi aur neend mein kya common hai Sir? Dono zaroorat ke waqt hi disconnect hote hain!",
            "Bug ne developer se kaha: main feature hoon Sir, delete mat karna!",
            "Teacher ne pucha: Cloud kya hota hai? Student bola: wahi jahan mummy ke photos backup hote hain!",
        )

        private val TEACH_PREFIX_REGEX = Regex("^(seekho|sikho|learn)\\s+")
        private val MEANING_SEPARATOR_REGEX = Regex("\\s+(matlab|ka matlab|means|is|=)\\s+")
        private val FOLLOWUP_MEANING_PREFIX_REGEX = Regex("^(iska\\s+)?matlab\\s+")
        private val STANDALONE_SHORT_NUMBER_REGEX = Regex("^[0-9]{1,2}$")
        private val MULTI_SPACE_REGEX = Regex("\\s+")
        private val PUNCTUATION_REGEX = Regex("[^\\p{L}\\p{N}\\s]")
        private val LIFESPAN_REGEX = Regex("\\b(1[89]\\d{2}|20[0-2]\\d)\\s*[–—-]\\s*(1[89]\\d{2}|20[0-2]\\d)\\b")
        private val BORN_YEAR_REGEX = Regex("(?:born|janam|b\\.)[^\\d]{0,28}(1[89]\\d{2}|20[0-2]\\d)", RegexOption.IGNORE_CASE)
        private val YEAR_REGEX = Regex("\\b(1[0-9]{3}|20[0-2]\\d)\\b")

        private val ACTION_FOLLOWUP_PHRASES = setOf(
            "ise kholo", "isko kholo", "usko kholo", "yeh kholo", "ye kholo", "woh kholo",
            "ise chalao", "isko chalao", "usko chalao", "ise chalu karo", "isko chalu karo",
            "open it", "open that", "open this", "launch it", "launch that", "start it",
        )

        private val CONTINUATION_PHRASES = setOf(
            "aur batao", "aur bataiye", "aur", "more", "tell me more", "tell more",
            "details", "detail", "detail mein batao", "detail me batao", "explain more",
            "keep going", "continue", "aage batao", "phir kya hua", "and more",
            "और बताओ", "और बताइए", "आगे बताओ", "और",
        )

        private val FOLLOWUP_PRONOUNS = setOf(
            "uski", "uska", "uske", "usko", "unki", "unka", "unke", "unhe",
            "iski", "iska", "iske", "isko", "ise", "isne", "yeh", "ye", "woh", "wo",
            "he", "she", "it", "his", "her", "its", "their", "this", "that",
            "उनकी", "उनका", "उनके", "उसकी", "उसका", "उसके", "वह", "ये", "इसकी",
        )

        private val AGE_KEYWORDS = setOf("age", "umar", "umr", "how old", "kitne saal", "kitni umar", "उम्र")
        private val DATE_BORN_KEYWORDS = setOf("born", "birth", "janam", "janm", "kab paida", "founded", "kab bana", "जन्म")
        private val LOCATION_KEYWORDS = setOf("where", "kahan", "kaha", "location", "located", "city", "country", "capital", "कहाँ", "कहां")
        private val FOUNDER_KEYWORDS = setOf("founder", "founded", "who made", "kisne banaya", "creator", "owner", "inventor")
        private val ATTRIBUTE_TRIGGER_WORDS = AGE_KEYWORDS + DATE_BORN_KEYWORDS + LOCATION_KEYWORDS + FOUNDER_KEYWORDS

        private val DEVICE_COMMAND_KEYWORDS = listOf(
            "torch", "flashlight", "wifi settings", "bluetooth settings", "settings kholo",
            "copy link", "copy url", "open link", "open url", "scroll down", "scroll up",
            "zoom in", "zoom out", "two finger tap", "3 finger tap", "multi touch",
            "build workspace", "code workspace", "battery", "go back", "go home",
        )

        private val GREETING_WORDS = setOf(
            "hello", "helo", "hlo", "hi", "hii", "hiii", "hey", "heyy",
            "namaste", "namaskar", "pranam", "jarvish", "jarvis", "sir", "ji",
            "हेलो", "हलो", "हाय", "हाई", "नमस्ते", "नमस्कार", "जार्विस", "जार्विश",
        )

        private val INCOMPLETE_WORDS = setOf(
            "how", "what", "why", "when", "where", "who", "which", "whose", "whom",
            "kya", "kaise", "kese", "kyun", "kyu", "kab", "kahan", "kaha", "kaun", "kon", "kis",
            "can", "could", "will", "would", "is", "are", "the", "a", "an", "and", "or", "but",
            "tell", "show", "give", "open", "play", "search", "find", "batao", "bataiye",
            "क्या", "कैसे", "क्यों", "कब", "कहाँ", "कहां", "कौन", "किस", "बताओ",
        )

        private val FILLER_STOP_WORDS = INCOMPLETE_WORDS + setOf(
            "of", "in", "on", "at", "to", "for", "with", "about", "me", "my", "you", "your",
            "was", "were", "has", "have", "do", "does", "did", "from", "by", "as", "it", "this", "that",
            "ke", "ki", "ka", "ko", "se", "hai", "hain", "ho", "tha", "thi", "the", "mein", "me", "par",
            "bare", "baare", "deep", "research", "explain", "define", "meaning",
        )

        private val FACTUAL_QUESTION_PREFIXES = listOf(
            "who is ", "who was ", "what is ", "what are ", "what was ",
            "where is ", "when was ", "tell me about ", "explain ", "define ",
            "deep research ", "meaning of ", "capital of ", "history of ",
        )

        private val FACTUAL_QUESTION_SUFFIXES = listOf(
            " kya hai", " kaun hai", " kahan hai", " kab hua", " ke bare mein batao",
            " ke baare mein batao", " ke bare me batao", " ke baare me batao",
        )

        private val DISAMBIGUATION_MARKERS = listOf(
            "may refer to", "can refer to", "refer to:", "disambiguation",
            "is a list of", "multiple meanings", "topics referred to by the same term",
        )

        private val MIC_NOISE_WORDS = setOf("uh", "um", "hmm", "hm", "aa", "ah", "er")
        private val KNOWN_GIBBERISH_INPUTS = setOf(
            "abc", "abcd", "abcde", "xyz", "qwer", "qwerty", "asdf", "asdfg", "asdfgh",
            "zxcv", "zxcvb", "hjkl", "fghj", "dfgh", "jkll",
        )
    }
}
