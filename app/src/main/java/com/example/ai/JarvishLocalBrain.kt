package com.example.ai

import android.content.Context
import com.example.UshaSettingsManager
import com.example.actions.JarvishAppLauncher
import java.text.DecimalFormat
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.abs

/**
 * Tier 1 response from [JarvishLocalBrain].
 */
sealed interface LocalBrainResult {
    data class Handled(
        val reply: String,
        val emotion: String = "NEUTRAL",
        val executedDeviceCommand: Boolean = false,
        val modeChangedTo: Boolean? = null,
    ) : LocalBrainResult

    data object NotHandled : LocalBrainResult
}

/**
 * Tier 1: Zero-latency, zero-internet authentic JARVIS character & offline brain.
 *
 * Gives JARVIS a calm, respectful, warm, human-like Hindi/Hinglish/English personality
 * matching the bundled reference voice clips — so greetings, everyday casual chat,
 * feelings, jokes, motivation, time/date, math, and app launches work instantaneously
 * without ever needing internet or sounding robotic.
 */
class JarvishLocalBrain(
    context: Context,
    @Suppress("UNUSED_PARAMETER")
    private val settingsManager: UshaSettingsManager = UshaSettingsManager(context),
) {
    private val appContext: Context = context.applicationContext
    private val greetingCounter = AtomicInteger(0)
    private val jokeCounter = AtomicInteger(0)
    private val motivationCounter = AtomicInteger(0)
    private val ackCounter = AtomicInteger(0)

    fun handle(rawInput: String, preferHindi: Boolean = true): LocalBrainResult {
        val trimmed = rawInput.trim()
        if (trimmed.isEmpty()) return LocalBrainResult.NotHandled

        val lower = trimmed.lowercase(Locale.ROOT)
        val cleaned = lower.replace(NON_WORD_REGEX, " ")
            .replace(MULTI_SPACE_REGEX, " ")
            .trim()
        val hasDevanagari = trimmed.any { it in '\u0900'..'\u097F' }
        val useHindiTone = hasDevanagari || preferHindi || isHinglish(cleaned)

        // 1. Greetings — exact bundled MP3 signature lines rotate cleanly with 0ms latency!
        if (isGreeting(cleaned)) {
            val idx = greetingCounter.getAndIncrement() % 3
            val reply = when {
                !useHindiTone -> when (idx) {
                    0 -> "Hello Sir, I am JARVIS. How may I help you today?"
                    1 -> "What would you like to do today, Sir?"
                    else -> "Yes Sir, I am right here. Tell me calmly what you need."
                }
                idx == 0 -> "नमस्ते सर, मैं जार्विस हूँ।"
                idx == 1 -> "आज आप क्या करना पसंद करेंगे, सर?"
                else -> "जी सर, मैं यहीं हूँ। बिल्कुल आराम से बताइए, क्या मदद करूँ?"
            }
            return LocalBrainResult.Handled(reply = reply, emotion = "HAPPY")
        }

        // 2. Time-of-day greetings & farewells
        if (isGoodMorning(cleaned)) {
            return LocalBrainResult.Handled(
                reply = if (useHindiTone) "सुप्रभात सर! उम्मीद है आपकी शुरुआत अच्छी हुई होगी। आज आप क्या करना पसंद करेंगे, सर?"
                else "Good morning, Sir! What would you like to accomplish today?",
                emotion = "HAPPY",
            )
        }
        if (isGoodAfternoon(cleaned)) {
            return LocalBrainResult.Handled(
                reply = if (useHindiTone) "नमस्ते सर, शुभ दोपहर। बताइए, अभी किस काम में मदद करूँ?"
                else "Good afternoon, Sir. How can I assist you right now?",
                emotion = "HAPPY",
            )
        }
        if (isGoodEvening(cleaned)) {
            return LocalBrainResult.Handled(
                reply = if (useHindiTone) "शुभ संध्या सर। दिन कैसा रहा आपका? आराम से बताइए।"
                else "Good evening, Sir. How was your day?",
                emotion = "CARING",
            )
        }
        if (isGoodNight(cleaned)) {
            return LocalBrainResult.Handled(
                reply = if (useHindiTone) "शुभ रात्रि सर। आराम से सोइए, जब भी ज़रूरत हो मुझे बुला लीजिएगा।"
                else "Good night, Sir. Rest well — I'll be right here whenever you need me.",
                emotion = "CARING",
            )
        }
        if (isFarewell(cleaned)) {
            return LocalBrainResult.Handled(
                reply = if (useHindiTone) "जी सर, अलविदा। जब भी ज़रूरत हो, बस आवाज़ दीजिएगा।"
                else "Take care, Sir. Call me whenever you need anything.",
                emotion = "CARING",
            )
        }

        // 3. Well-being & everyday check-ins
        if (cleaned in HOW_ARE_YOU_PHRASES || HOW_ARE_YOU_SUBSTRINGS.any { cleaned.contains(it) }) {
            return LocalBrainResult.Handled(
                reply = if (useHindiTone) "मैं बिल्कुल ठीक और पूरी तरह तैयार हूँ, सर। आप बताइए, आज का दिन कैसा चल रहा है?"
                else "I'm doing great and ready to assist, Sir. How is your day going?",
                emotion = "HAPPY",
            )
        }

        if (WHAT_DOING_PHRASES.any { cleaned == it || cleaned.contains(it) }) {
            return LocalBrainResult.Handled(
                reply = if (useHindiTone) "बस आपके अगले हुक्म का इंतज़ार कर रहा हूँ, सर। आज आप क्या करना पसंद करेंगे, सर?"
                else "Just standing by for your next command, Sir. What would you like to do?",
                emotion = "NEUTRAL",
            )
        }

        // 4. Identity, Creator & Capabilities
        if (cleaned in IDENTITY_PHRASES || IDENTITY_SUBSTRINGS.any { cleaned.contains(it) }) {
            return LocalBrainResult.Handled(
                reply = if (useHindiTone) "मैं जार्विस हूँ, सर — आपका अपना पर्सनल असिस्टेंट। मुझे आपने अपने रोज़ के काम आसान और स्मार्ट बनाने के लिए तैयार किया है।"
                else "I'm JARVIS, Sir — your personal assistant, designed to make your everyday work smoother and smarter.",
                emotion = "NEUTRAL",
            )
        }

        if (CAPABILITY_PHRASES.any { cleaned == it || cleaned.contains(it) }) {
            return LocalBrainResult.Handled(
                reply = if (useHindiTone) "सर, मैं ऐप्स खोल सकता हूँ, स्क्रीन पर दिख रहे बटन या प्रोफ़ाइल पर टैप कर सकता हूँ, मौसम और ताज़ा खबरें बता सकता हूँ, सवालों के जवाब दे सकता हूँ और कोडिंग में भी मदद कर सकता हूँ।"
                else "I can open apps, tap buttons or profiles right on your screen, check live weather and news, answer questions, and help with code, Sir.",
                emotion = "NEUTRAL",
            )
        }

        // 5. Emotions, Empathy & Daily Life Chat
        if (EMPATHY_TIRED_KEYWORDS.any { cleaned.contains(it) }) {
            return LocalBrainResult.Handled(
                reply = if (useHindiTone) "लगता है आज काफ़ी मेहनत हो गई है, सर। थोड़ा आराम कर लीजिए और पानी पी लीजिए। बाकी काम मुझ पर छोड़ दीजिए।"
                else "Sounds like a long day, Sir. Take a short break and stay hydrated — I'll hold down the fort.",
                emotion = "CARING",
            )
        }
        if (EMPATHY_SAD_KEYWORDS.any { cleaned.contains(it) }) {
            return LocalBrainResult.Handled(
                reply = if (useHindiTone) "फ़िक्र मत कीजिए सर, मैं आपके साथ हूँ। आराम से बताइए क्या बात है — कभी-कभी मन हल्का करने से काफ़ी सुकून मिलता है।"
                else "Don't worry, Sir — I'm right here with you. Talk to me whenever you're ready.",
                emotion = "CARING",
            )
        }
        if (EMPATHY_BORED_KEYWORDS.any { cleaned.contains(it) }) {
            return LocalBrainResult.Handled(
                reply = if (useHindiTone) "चलिए सर, बोरियत दूर करते हैं। एक हल्का सा चुटकुला सुनाऊँ, कुछ दिलचस्प बात बताऊँ, या आपका पसंदीदा ऐप खोल दूँ?"
                else "Let's fix that, Sir. Want a quick joke, an interesting fact, or should I open your favorite app?",
                emotion = "HAPPY",
            )
        }
        if (EMPATHY_HAPPY_KEYWORDS.any { cleaned.contains(it) }) {
            return LocalBrainResult.Handled(
                reply = if (useHindiTone) "यह सुनकर वाकई बहुत अच्छा लगा, सर! आज की यह अच्छी एनर्जी बनाए रखिए।"
                else "That's wonderful to hear, Sir! Keep that great energy going.",
                emotion = "HAPPY",
            )
        }
        if (DAILY_LIFE_FOOD_KEYWORDS.any { cleaned.contains(it) }) {
            return LocalBrainResult.Handled(
                reply = if (useHindiTone) "मैं तो बिजली और डेटा से ही ख़ुश रहता हूँ, सर। आप अपना खाना और पानी समय पर ज़रूर लीजिएगा।"
                else "I run on battery and data, Sir — please make sure you eat and stay hydrated on time.",
                emotion = "CARING",
            )
        }

        // 6. Jokes, Shayari & Motivation
        if (JOKE_KEYWORDS.any { cleaned.contains(it) }) {
            val jokes = if (useHindiTone) HINDI_JOKES else ENGLISH_JOKES
            val picked = jokes[jokeCounter.getAndIncrement() % jokes.size]
            return LocalBrainResult.Handled(reply = picked, emotion = "HAPPY")
        }
        if (MOTIVATION_KEYWORDS.any { cleaned.contains(it) }) {
            val lines = if (useHindiTone) HINDI_MOTIVATION else ENGLISH_MOTIVATION
            val picked = lines[motivationCounter.getAndIncrement() % lines.size]
            return LocalBrainResult.Handled(reply = picked, emotion = "EXCITED")
        }

        // 7. Praise, Thanks, Apology, Friendship & Short Acknowledgements
        if (cleaned in THANKS_PHRASES || THANKS_SUBSTRINGS.any { cleaned.contains(it) }) {
            return LocalBrainResult.Handled(
                reply = if (useHindiTone) "हमेशा आपकी सेवा में हाज़िर हूँ, सर। कोई और काम हो तो बेझिझक बताइए।"
                else "Always at your service, Sir. Just say the word whenever you need me.",
                emotion = "HAPPY",
            )
        }
        if (SORRY_KEYWORDS.any { cleaned == it || cleaned.contains(it) }) {
            return LocalBrainResult.Handled(
                reply = if (useHindiTone) "अरे नहीं सर, माफ़ी की कोई बात नहीं है। आराम से बताइए, हम आगे बढ़ते हैं।"
                else "No need to apologize at all, Sir. Let's carry on whenever you're ready.",
                emotion = "CARING",
            )
        }
        if (FRIENDSHIP_KEYWORDS.any { cleaned == it || cleaned.contains(it) }) {
            return LocalBrainResult.Handled(
                reply = if (useHindiTone) "बिल्कुल सर, मैं हमेशा आपका भरोसेमंद साथी हूँ। बताइए, क्या बात करनी है?"
                else "Always by your side, Sir. What's on your mind?",
                emotion = "HAPPY",
            )
        }
        if (cleaned in SHORT_ACK_PHRASES) {
            val idx = ackCounter.getAndIncrement() % 3
            val reply = when {
                !useHindiTone -> when (idx) {
                    0 -> "Right away, Sir. What's next?"
                    1 -> "Understood, Sir. I'm listening."
                    else -> "Whenever you're ready, Sir."
                }
                idx == 0 -> "जी सर, मैं सुन रहा हूँ। आराम से बताइए।"
                idx == 1 -> "समझ गया सर। अगला कदम बताइए।"
                else -> "बिल्कुल सर, मैं तैयार हूँ।"
            }
            return LocalBrainResult.Handled(reply = reply, emotion = "NEUTRAL")
        }

        // 8. Generic Coding Prompt Clarification
        if (CODING_GENERIC_PHRASES.any { cleaned == it || cleaned.startsWith("$it ") } &&
            SPECIFIC_CODING_KEYWORDS.none { cleaned.contains(it) }
        ) {
            return LocalBrainResult.Handled(
                reply = if (useHindiTone) "बिल्कुल सर, किस भाषा या फ़ीचर का कोड तैयार करना है? पायथन, कोटलिन, या वेब?"
                else "Certainly, Sir. Which language or feature should I write code for — Python, Kotlin, or web?",
                emotion = "EXCITED",
            )
        }

        // 9. Time & Date queries
        if (isTimeQuery(cleaned)) {
            val timeStr = SimpleDateFormat("h:mm a", Locale.getDefault()).format(Date())
            return LocalBrainResult.Handled(
                reply = if (useHindiTone) "सर, अभी $timeStr हो रहे हैं।" else "It's $timeStr right now, Sir.",
                emotion = "NEUTRAL",
                executedDeviceCommand = true,
            )
        }
        if (isDateQuery(cleaned)) {
            val dateStr = SimpleDateFormat("EEEE, d MMMM yyyy", Locale.getDefault()).format(Date())
            return LocalBrainResult.Handled(
                reply = if (useHindiTone) "सर, आज $dateStr है।" else "Today is $dateStr, Sir.",
                emotion = "NEUTRAL",
                executedDeviceCommand = true,
            )
        }

        // 10. Safe Math Calculations
        tryEvaluateMath(trimmed)?.let { (exprLabel, value) ->
            val formatted = formatNumber(value)
            return LocalBrainResult.Handled(
                reply = if (useHindiTone) "जी सर, $exprLabel का जवाब $formatted है।"
                else "The answer to $exprLabel is $formatted, Sir.",
                emotion = "NEUTRAL",
                executedDeviceCommand = true,
            )
        }

        // 11. Instant Device App Commands ("Open YouTube", "YouTube kholo", etc.)
        if (isExplicitAppLaunchRequest(lower)) {
            JarvishAppLauncher.tryOpenAppFromCommand(appContext, trimmed, useHindiTone)?.let { launchMsg ->
                val ok = launchMsg.startsWith("Ji Sir", ignoreCase = true) ||
                    launchMsg.startsWith("जी सर") ||
                    launchMsg.startsWith("Opening ")
                return LocalBrainResult.Handled(
                    reply = launchMsg,
                    emotion = if (ok) "HAPPY" else "NEUTRAL",
                    executedDeviceCommand = ok,
                )
            }
        }

        return LocalBrainResult.NotHandled
    }

    private fun isGreeting(cleaned: String): Boolean {
        if (cleaned in GREETING_PHRASES) return true
        val words = cleaned.split(" ").filter { it.isNotBlank() }
        return words.size in 1..3 && words.all { it in GREETING_TOKENS }
    }

    private fun isGoodMorning(cleaned: String): Boolean =
        cleaned == "good morning" || cleaned == "gm" || cleaned == "suprabhat" ||
            cleaned.startsWith("good morning ") || cleaned == "सुप्रभात" || cleaned == "गुड मॉर्निंग"

    private fun isGoodAfternoon(cleaned: String): Boolean =
        cleaned == "good afternoon" || cleaned.startsWith("good afternoon ") || cleaned == "गुड आफ्टरनून"

    private fun isGoodEvening(cleaned: String): Boolean =
        cleaned == "good evening" || cleaned.startsWith("good evening ") || cleaned == "शुभ संध्या" || cleaned == "गुड इवनिंग"

    private fun isGoodNight(cleaned: String): Boolean =
        cleaned == "good night" || cleaned == "gn" || cleaned == "shubh ratri" ||
            cleaned.startsWith("good night ") || cleaned == "शुभ रात्रि" || cleaned == "गुड नाइट"

    private fun isFarewell(cleaned: String): Boolean =
        cleaned == "bye" || cleaned == "bye bye" || cleaned == "goodbye" ||
            cleaned == "alvida" || cleaned == "see you" || cleaned == "बाय" || cleaned == "अलविदा"

    private fun isTimeQuery(cleaned: String): Boolean =
        cleaned == "time" ||
            cleaned == "time kya hua" ||
            cleaned == "time kya hai" ||
            cleaned == "abhi kya time hai" ||
            cleaned == "samay kya hua" ||
            cleaned == "kitne baje hain" ||
            cleaned == "kitna baja hai" ||
            cleaned == "what time is it" ||
            cleaned == "whats the time" ||
            cleaned == "what is the time" ||
            cleaned == "tell me the time" ||
            cleaned == "समय क्या है" ||
            cleaned == "टाइम क्या हुआ" ||
            cleaned == "कितने बजे हैं"

    private fun isDateQuery(cleaned: String): Boolean =
        cleaned == "date" ||
            cleaned == "aaj ki date" ||
            cleaned == "aaj kya date hai" ||
            cleaned == "aaj kaunsi tarikh hai" ||
            cleaned == "aaj ki tarikh" ||
            cleaned == "what is the date" ||
            cleaned == "whats todays date" ||
            cleaned == "today date" ||
            cleaned == "todays date" ||
            cleaned == "aaj kaun sa din hai" ||
            cleaned == "what day is it" ||
            cleaned == "आज की तारीख" ||
            cleaned == "आज क्या तारीख है"

    private fun isExplicitAppLaunchRequest(lower: String): Boolean =
        lower.startsWith("open ") ||
            lower.startsWith("launch ") ||
            lower.startsWith("start ") ||
            lower.endsWith(" kholo") ||
            lower.endsWith(" open karo") ||
            lower.endsWith(" chalao") ||
            lower.endsWith(" chalu karo")

    private fun isHinglish(cleaned: String): Boolean {
        val signals = setOf(
            "kaise", "kese", "namaste", "namaskar", "kya", "haal", "hai", "hoon", "mujhe",
            "aap", "tum", "mera", "meri", "mere", "bhai", "yaar", "dost", "haan", "nahi",
            "theek", "thik", "acha", "accha", "karo", "batao", "sunao", "shukriya",
        )
        return cleaned.split(" ").any { it in signals }
    }

    private fun formatNumber(value: Double): String =
        if (abs(value - value.toLong().toDouble()) < 1e-10) {
            value.toLong().toString()
        } else {
            DecimalFormat("#.######").format(value)
        }

    /**
     * Parses and evaluates safe arithmetic expressions such as:
     * "25 * 4", "what is 120 + 45?", "1500 divided by 3", "(10 + 5) * 2"
     */
    fun tryEvaluateMath(raw: String): Pair<String, Double>? {
        var expr = raw.trim().lowercase(Locale.ROOT)
            .replace(Regex("^(?:what is|calculate|calc|solve|kitna hota hai|batao)\\s+"), "")
            .replace(Regex("\\s*(?:kitna hota hai|kitna hoga|equals|batao|\\?|=)+$"), "")
            .replace("×", "*")
            .replace("÷", "/")
            .replace("−", "-")
            .replace(Regex("\\bplus\\b"), "+")
            .replace(Regex("\\bminus\\b"), "-")
            .replace(Regex("\\b(?:multiplied by|times|into)\\b"), "*")
            .replace(Regex("\\b(?:divided by|divide by|by)\\b"), "/")
            .replace(Regex("\\bx\\b(?=\\s*\\d)"), "*")
            .replace(Regex("(?<=\\d)\\s*x\\s*(?=\\d)"), " * ")
            .trim()

        if (expr.isEmpty() || !MATH_EXPRESSION_REGEX.matches(expr)) return null
        if (!MATH_OPERATOR_REGEX.containsMatchIn(expr)) return null

        val result = SafeArithmeticParser(expr).parseOrNull() ?: return null
        if (!result.isFinite()) return null
        return expr.replace(MULTI_SPACE_REGEX, " ") to result
    }

    private class SafeArithmeticParser(private val input: String) {
        private var pos = 0

        fun parseOrNull(): Double? = runCatching {
            val value = parseExpression()
            skipWhitespace()
            if (pos != input.length) return null
            value
        }.getOrNull()

        private fun skipWhitespace() {
            while (pos < input.length && input[pos].isWhitespace()) pos++
        }

        private fun eat(ch: Char): Boolean {
            skipWhitespace()
            if (pos < input.length && input[pos] == ch) {
                pos++
                return true
            }
            return false
        }

        private fun parseExpression(): Double {
            var x = parseTerm()
            while (true) {
                x = when {
                    eat('+') -> x + parseTerm()
                    eat('-') -> x - parseTerm()
                    else -> return x
                }
            }
        }

        private fun parseTerm(): Double {
            var x = parseFactor()
            while (true) {
                x = when {
                    eat('*') -> x * parseFactor()
                    eat('/') -> {
                        val divisor = parseFactor()
                        if (abs(divisor) < 1e-12) throw ArithmeticException("Divide by zero")
                        x / divisor
                    }
                    eat('%') -> {
                        val divisor = parseFactor()
                        if (abs(divisor) < 1e-12) throw ArithmeticException("Modulo by zero")
                        x % divisor
                    }
                    else -> return x
                }
            }
        }

        private fun parseFactor(): Double {
            if (eat('+')) return parseFactor()
            if (eat('-')) return -parseFactor()
            skipWhitespace()
            val start = pos
            return if (eat('(')) {
                val x = parseExpression()
                if (!eat(')')) throw IllegalArgumentException("Missing closing parenthesis")
                x
            } else {
                while (pos < input.length && (input[pos].isDigit() || input[pos] == '.')) pos++
                if (start == pos) throw IllegalArgumentException("Unexpected token")
                input.substring(start, pos).toDouble()
            }
        }
    }

    companion object {
        private val NON_WORD_REGEX = Regex("[^\\p{L}\\p{N}\\s]")
        private val MULTI_SPACE_REGEX = Regex("\\s+")
        private val MATH_EXPRESSION_REGEX = Regex("^[0-9.+\\-*/()%\\s]+$")
        private val MATH_OPERATOR_REGEX = Regex("[+\\-*/%]")

        private val GREETING_TOKENS = setOf(
            "hi", "hii", "hiii", "hello", "helo", "hlo", "hey", "heyy",
            "namaste", "namaskar", "pranam", "jarvis", "jarvish", "sir", "boss", "ji",
            "हेलो", "हलो", "हाय", "हाई", "नमस्ते", "नमस्कार", "प्रणाम", "जार्विस", "जार्विश", "सर", "जी",
        )

        private val GREETING_PHRASES = setOf(
            "hi", "hii", "hiii", "hello", "helo", "hlo", "hey", "heyy",
            "namaste", "namaskar", "pranam", "jarvis", "jarvish",
            "hello jarvis", "hi jarvis", "hey jarvis", "hi hello", "hello hi",
            "are you there", "sun rahe ho", "sun raha hai", "can you hear me",
            "हेलो", "हाय", "नमस्ते", "नमस्कार", "जार्विस", "जार्विश", "सुन रहे हो", "सुन रहा है",
        )

        private val HOW_ARE_YOU_PHRASES = setOf(
            "kaise ho", "kese ho", "aap kaise ho", "aap kaise hain", "kya haal hai",
            "kya hal hai", "how are you", "how are u", "how r u", "kya chal raha hai",
            "sab theek", "sab thik", "theek ho", "thik ho",
            "कैसे हो", "आप कैसे हैं", "क्या हाल है", "ठीक हो", "सब ठीक है",
        )
        private val HOW_ARE_YOU_SUBSTRINGS = listOf("kaise ho", "kya haal", "how are you", "कैसे हो", "क्या हाल")

        private val WHAT_DOING_PHRASES = listOf(
            "kya kar rahe ho", "kya kr rhe ho", "what are you doing", "kya ho raha hai",
            "busy ho", "क्या कर रहे हो", "क्या हो रहा है",
        )

        private val IDENTITY_PHRASES = setOf(
            "who are you", "what is your name", "what are you", "kaun ho",
            "kaun ho tum", "tum kaun ho", "aap kaun ho", "tera naam kya hai",
            "tumhara naam kya hai", "who made you", "tumhe kisne banaya",
            "आप कौन हैं", "तुम कौन हो", "तुम्हारा नाम क्या है", "किसने बनाया",
        )
        private val IDENTITY_SUBSTRINGS = listOf("tumhara naam", "your name", "who made you", "kisne banaya", "नाम क्या है")

        private val CAPABILITY_PHRASES = listOf(
            "what can you do", "kya kar sakte ho", "tum kya kar sakte ho", "aap kya kar sakte ho",
            "help", "madad", "kaise use kare", "क्या कर सकते हो", "मदद करो", "मेरी मदद",
        )

        private val EMPATHY_TIRED_KEYWORDS = listOf("thak gaya", "thak gaye", "tired", "neend aa rahi", "sleepy", "थक गया", "नींद")
        private val EMPATHY_SAD_KEYWORDS = listOf("sad", "udaas", "dukhi", "tension", "pareshan", "mood off", "उदास", "दुखी", "टेंशन", "परेशान")
        private val EMPATHY_BORED_KEYWORDS = listOf("bore ho raha", "bor ho raha", "bored", "timepass", "बोर हो रहा", "बोर")
        private val EMPATHY_HAPPY_KEYWORDS = listOf("khush", "maza aa gaya", "bahut khush", "i am happy", "खुश", "मज़ा आ गया")
        private val DAILY_LIFE_FOOD_KEYWORDS = listOf("khana khaya", "chai", "coffee", "breakfast", "lunch", "dinner", "खाना खाया", "चाय", "कॉफी")

        private val JOKE_KEYWORDS = listOf("joke", "chutkula", "majak", "mazaak", "hasao", "funny", "चुटकुला", "मज़ाक", "मजाक")
        private val MOTIVATION_KEYWORDS = listOf("motivation", "motivate", "himmat", "shayari", "मोटिवेशन", "हिम्मत", "शायरी")

        private val THANKS_PHRASES = setOf(
            "thanks", "thank you", "thank u", "shukriya", "dhanyawad",
            "bahut badhiya", "good job", "well done", "badhiya", "badiya",
            "mast", "awesome", "great", "nice", "super", "amazing", "smart",
            "धन्यवाद", "शुक्रिया", "बढ़िया", "बहुत बढ़िया", "शाबाश",
        )
        private val THANKS_SUBSTRINGS = listOf("thank you", "shukriya", "dhanyawad", "धन्यवाद", "शुक्रिया")
        private val SORRY_KEYWORDS = listOf("sorry", "maaf karo", "maafi", "galti ho gayi", "सॉरी", "माफ़", "माफ")
        private val FRIENDSHIP_KEYWORDS = listOf("dost", "friend", "love you", "pyaar", "acche ho", "best assistant", "दोस्त", "अच्छे हो")

        private val SHORT_ACK_PHRASES = setOf(
            "ok", "okay", "k", "theek hai", "thik hai", "acha", "accha", "sahi hai",
            "haan", "ha", "yes", "ji", "nahi", "no", "hmm", "hm", "hanji", "haan ji",
            "अच्छा", "ठीक है", "हाँ", "हां", "जी", "नहीं", "हम्म", "ओके",
        )

        private val CODING_GENERIC_PHRASES = listOf(
            "mujhe code chahiye", "code chahiye", "code likho", "code likh do",
            "code banao", "give me code", "write code", "need code", "i need code",
            "coding karni hai", "मुझे कोड चाहिए", "कोड चाहिए",
        )

        private val SPECIFIC_CODING_KEYWORDS = listOf(
            "python", "kotlin", "java", "javascript", "typescript", "html", "css",
            "react", "flutter", "swift", "cpp", "c++", "sql", "php", "node", "rust",
            "android", "website", "api", "app", "login", "calculator", "game", "script",
        )

        private val HINDI_JOKES = listOf(
            "सर, एक प्रोग्रामर का सबसे बड़ा डर क्या होता है? काम पूरा होते ही लाइट चली जाना, और वह भी बिना सेव किए।",
            "सर, वाई-फाई और नींद में क्या एक जैसा होता है? दोनों ठीक ज़रूरत के वक्त ही ग़ायब होते हैं।",
            "एक फ़ोन दूसरे फ़ोन से बोला — भाई तुम इतना धीरे क्यों चलते हो? दूसरा बोला — क्या करूँ, दिमाग़ में कैश भर गया है।",
            "बग ने डेवलपर से बड़े आराम से कहा — सर, मुझे डिलीट मत कीजिए, अब तो मैं भी फ़ीचर बन गया हूँ।",
        )

        private val ENGLISH_JOKES = listOf(
            "Why do programmers prefer dark mode, Sir? Because light attracts bugs.",
            "My favorite exercise is running out of battery right before you need me — just kidding, Sir.",
            "I told a Wi-Fi joke once, Sir. Not sure if everyone got the connection.",
        )

        private val HINDI_MOTIVATION = listOf(
            "सर, बड़े काम हमेशा एक छोटे और शांत कदम से शुरू होते हैं। आप बस शुरू कीजिए, साथ देने के लिए मैं तैयार हूँ।",
            "याद रखिए सर, मुश्किल समय सिर्फ़ आपकी ताक़त निखारने आता है। आज एक कदम और आगे बढ़ते हैं।",
            "सफलता जल्दबाज़ी से नहीं, लगातार कोशिश से मिलती है सर। चलिए, आज कुछ शानदार बनाते हैं।",
        )

        private val ENGLISH_MOTIVATION = listOf(
            "Every great breakthrough starts with one calm, focused step, Sir. Let's take that step now.",
            "Consistency beats speed every time, Sir. You're doing better than you think.",
        )
    }
}
