package com.example.core

import android.content.Context
import android.graphics.BitmapFactory
import android.util.Log
import com.example.ai.JarvishResponseFormatter
import com.google.firebase.Firebase
import com.google.firebase.FirebaseApp
import com.google.firebase.ai.GenerativeModel
import com.google.firebase.ai.ai
import com.google.firebase.ai.type.Content
import com.google.firebase.ai.type.QuotaExceededException
import com.google.firebase.ai.type.RequestTimeoutException
import com.google.firebase.ai.type.ServerException
import com.google.firebase.ai.type.ThinkingLevel
import com.google.firebase.ai.type.content
import com.google.firebase.ai.type.generationConfig
import com.google.firebase.ai.type.thinkingConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.withTimeout

enum class JarvishEmotion {
    HAPPY,
    CARING,
    EXCITED,
    SERIOUS,
    NEUTRAL;

    companion object {
        fun fromTag(raw: String?): JarvishEmotion {
            val normalized = raw?.trim()?.uppercase().orEmpty()
            return entries.firstOrNull { it.name == normalized } ?: NEUTRAL
        }
    }
}

data class JarvishResponseChunk(
    val emotion: String, // HAPPY, CARING, EXCITED, SERIOUS, NEUTRAL
    val cleanText: String,
)

sealed interface GeminiResult {
    data class Success(val text: String, val emotion: String = JarvishEmotion.NEUTRAL.name) : GeminiResult
    data class Error(val message: String, val isTransientNetwork: Boolean = false) : GeminiResult
}

/**
 * Firebase AI Logic brain for Jarvish (no API key required — secured via App Check).
 * - Uses gemini-4-hydrogen (ThinkingLevel.LOW) with automatic failover to
 *   gemini-3.5-flash-lite (ThinkingLevel.MINIMAL) on timeouts / 429 / 503 / 504.
 * - Uses streaming (generateContentStream / sendMessageStream) for low time-to-first-token.
 * - Emits emotionally aware [JarvishResponseChunk]s (`HAPPY`, `CARING`, `EXCITED`, `SERIOUS`, `NEUTRAL`)
 *   with clean Hinglish / Hindi / English text stripped of raw tags and markdown symbols.
 * - Maintains rolling multi-turn conversation memory (last 8 exchanges).
 */
class JarvishGeminiBrain(context: Context) {

    private val appContext = context.applicationContext
    private val historyLock = Any()
    private val chatHistory = ArrayList<Content>(MAX_HISTORY_MESSAGES)

    private fun createModel(
        modelName: String,
        level: ThinkingLevel,
        instructionText: String,
    ): GenerativeModel = Firebase.ai.generativeModel(
        modelName = modelName,
        systemInstruction = content { text(instructionText) },
        generationConfig = generationConfig {
            temperature = 0.85f
            topP = 0.95f
            thinkingConfig = thinkingConfig {
                thinkingLevel = level
            }
        },
    )

    private val primaryTextModel by lazy {
        createModel(PRIMARY_MODEL, ThinkingLevel.LOW, TEXT_SYSTEM_INSTRUCTION)
    }
    private val fallbackTextModel by lazy {
        createModel(FALLBACK_MODEL, ThinkingLevel.MINIMAL, TEXT_SYSTEM_INSTRUCTION)
    }
    private val primaryVoiceModel by lazy {
        createModel(PRIMARY_MODEL, ThinkingLevel.LOW, VOICE_SYSTEM_INSTRUCTION)
    }
    private val fallbackVoiceModel by lazy {
        createModel(FALLBACK_MODEL, ThinkingLevel.MINIMAL, VOICE_SYSTEM_INSTRUCTION)
    }

    fun isFirebaseReady(): Boolean = runCatching {
        FirebaseApp.getApps(appContext).isNotEmpty()
    }.getOrDefault(false)

    fun clearHistory() {
        synchronized(historyLock) {
            chatHistory.clear()
        }
    }

    /**
     * Streaming emotion-aware response flow so Jarvish starts speaking immediately
     * without waiting for the full completion.
     */
    fun askJarvishStream(
        userQuery: String,
        isVoiceMode: Boolean = true,
        preferHindi: Boolean = true,
    ): Flow<JarvishResponseChunk> = flow {
        val cleanedPrompt = userQuery.trim()
        if (cleanedPrompt.isEmpty() || !isFirebaseReady()) {
            return@flow
        }

        val promptWithHint = buildPromptWithHint(cleanedPrompt, preferHindi)
        val primary = if (isVoiceMode) primaryVoiceModel else primaryTextModel
        val fallback = if (isVoiceMode) fallbackVoiceModel else fallbackTextModel
        val snapshotHistory = synchronized(historyLock) { chatHistory.toList() }

        val emittedChunks = StringBuilder()
        var activeEmotion = JarvishEmotion.NEUTRAL.name
        val rawBuffer = StringBuilder()
        var tagResolved = false

        val collectFromModel: suspend (GenerativeModel) -> Unit = { model ->
            val chat = model.startChat(history = snapshotHistory)
            chat.sendMessageStream(promptWithHint).collect { chunk ->
                val delta = chunk.text
                if (delta.isNullOrEmpty()) return@collect
                rawBuffer.append(delta)
                val current = rawBuffer.toString()

                if (!tagResolved) {
                    val trimmedStart = current.trimStart()
                    if (trimmedStart.startsWith("[")) {
                        val endIdx = trimmedStart.indexOf(']')
                        if (endIdx != -1) {
                            val rawTag = trimmedStart.substring(1, endIdx)
                            activeEmotion = JarvishEmotion.fromTag(rawTag).name
                            tagResolved = true
                        } else if (trimmedStart.length <= 16) {
                            // Wait for closing bracket of emotion tag before emitting text
                            return@collect
                        } else {
                            tagResolved = true
                        }
                    } else if (trimmedStart.isNotEmpty()) {
                        tagResolved = true
                    }
                }

                val cleanRaw = stripLeadingEmotionTag(current)
                val displayText = if (isVoiceMode) {
                    JarvishResponseFormatter.stripMarkdownForSpeech(cleanRaw)
                } else {
                    cleanRaw
                }
                if (displayText.isNotBlank()) {
                    emittedChunks.setLength(0)
                    emittedChunks.append(displayText)
                    emit(JarvishResponseChunk(emotion = activeEmotion, cleanText = displayText))
                }
            }
        }

        try {
            withTimeout(PRIMARY_TIMEOUT_MS) { collectFromModel(primary) }
        } catch (e: TimeoutCancellationException) {
            currentCoroutineContext().ensureActive()
            if (emittedChunks.isNotEmpty()) throw e
            Log.w(TAG, "Primary stream timed out after ${PRIMARY_TIMEOUT_MS}ms; falling back", e)
            rawBuffer.setLength(0)
            tagResolved = false
            withTimeout(FALLBACK_TIMEOUT_MS) { collectFromModel(fallback) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (!isTransientAiFailure(e) || emittedChunks.isNotEmpty()) {
                throw e
            }
            Log.w(TAG, "Primary stream hit transient error; falling back to $FALLBACK_MODEL", e)
            rawBuffer.setLength(0)
            tagResolved = false
            withTimeout(FALLBACK_TIMEOUT_MS) { collectFromModel(fallback) }
        }

        val finalText = emittedChunks.toString().trim()
        if (finalText.isNotBlank()) {
            recordTurn(cleanedPrompt, finalText)
        }
    }

    /**
     * Multi-turn streaming chat through Firebase AI Logic with split-timeout failover
     * and real-time emotion chunk callback.
     */
    suspend fun generateReply(
        userPrompt: String,
        isVoiceMode: Boolean,
        preferHindi: Boolean,
        onPartialChunk: ((JarvishResponseChunk) -> Unit)? = null,
    ): GeminiResult {
        val cleanedPrompt = userPrompt.trim()
        if (cleanedPrompt.isEmpty()) {
            return GeminiResult.Error("Sir, कृपया अपना सवाल लिखें या बोलें।")
        }
        if (!isFirebaseReady()) {
            Log.w(TAG, "FirebaseApp not initialized — cannot call Firebase AI Logic.")
            return GeminiResult.Error(
                message = "Firebase AI Logic is not initialized yet.",
                isTransientNetwork = true,
            )
        }

        val promptWithHint = buildPromptWithHint(cleanedPrompt, preferHindi)
        val primary = if (isVoiceMode) primaryVoiceModel else primaryTextModel
        val fallback = if (isVoiceMode) fallbackVoiceModel else fallbackTextModel
        val snapshotHistory = synchronized(historyLock) { chatHistory.toList() }

        return try {
            val rawFullText = runWithFallback(primary, fallback) { model ->
                val chat = model.startChat(history = snapshotHistory)
                val buffer = StringBuilder()
                chat.sendMessageStream(promptWithHint).collect { chunk ->
                    val delta = chunk.text
                    if (!delta.isNullOrEmpty()) {
                        buffer.append(delta)
                        if (onPartialChunk != null) {
                            val current = buffer.toString()
                            val trimmedStart = current.trimStart()
                            // Hold partial tag until ']' arrives so raw "[HAP" never flickers in UI
                            if (!(trimmedStart.startsWith("[") && !trimmedStart.contains(']') && trimmedStart.length <= 16)) {
                                val (emotion, clean) = extractEmotionAndCleanText(current)
                                val safeClean = if (isVoiceMode) {
                                    JarvishResponseFormatter.stripMarkdownForSpeech(clean)
                                } else {
                                    clean
                                }
                                if (safeClean.isNotBlank()) {
                                    onPartialChunk(JarvishResponseChunk(emotion, safeClean))
                                }
                            }
                        }
                    }
                }
                buffer.toString().trim()
            }

            if (rawFullText.isBlank()) {
                GeminiResult.Error("Gemini returned an empty response. Please try again.")
            } else {
                val (emotion, strippedText) = extractEmotionAndCleanText(rawFullText)
                val formatted = if (isVoiceMode) {
                    JarvishResponseFormatter.formatForVoice(strippedText, MAX_VOICE_WORDS)
                        .ifBlank { JarvishResponseFormatter.stripMarkdownForSpeech(strippedText) }
                } else {
                    JarvishResponseFormatter.cleanTextKeepingLines(strippedText)
                }

                recordTurn(cleanedPrompt, formatted)
                GeminiResult.Success(text = formatted, emotion = emotion)
            }
        } catch (e: TimeoutCancellationException) {
            Log.e(TAG, "Gemini chat timed out after fallback attempt", e)
            GeminiResult.Error(
                message = "Sir, jawab aane mein zyada waqt lag gaya. Kripya dobara koshish karein.",
                isTransientNetwork = true,
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "Gemini chat failed", e)
            val msg = e.localizedMessage?.takeIf { it.isNotBlank() }
                ?: "Unable to reach Gemini right now."
            GeminiResult.Error(
                message = msg,
                isTransientNetwork = isConnectivityError(e),
            )
        }
    }

    /**
     * Multimodal Screen Share / Camera frame analysis using Firebase AI Logic.
     */
    suspend fun analyzeImageBytes(
        jpegBytes: ByteArray,
        userPrompt: String,
        isVoiceMode: Boolean,
    ): GeminiResult {
        if (!isFirebaseReady()) {
            return GeminiResult.Error(
                message = "Firebase AI Logic is not initialized yet.",
                isTransientNetwork = true,
            )
        }
        val bitmap = runCatching {
            BitmapFactory.decodeByteArray(jpegBytes, 0, jpegBytes.size)
        }.getOrNull() ?: return GeminiResult.Error("Could not decode screen image.")

        val primary = if (isVoiceMode) primaryVoiceModel else primaryTextModel
        val fallback = if (isVoiceMode) fallbackVoiceModel else fallbackTextModel

        val prompt = content {
            image(bitmap)
            text(
                userPrompt.ifBlank {
                    "Describe what is visible on this screen briefly and clearly in Hinglish/English."
                },
            )
        }

        return try {
            val reply = runWithFallback(primary, fallback) { model ->
                val buffer = StringBuilder()
                model.generateContentStream(prompt).collect { chunk ->
                    val delta = chunk.text
                    if (!delta.isNullOrEmpty()) {
                        buffer.append(delta)
                    }
                }
                buffer.toString().trim()
            }
            if (reply.isBlank()) {
                GeminiResult.Error("No visual description returned.")
            } else {
                val (emotion, stripped) = extractEmotionAndCleanText(reply)
                val formatted = if (isVoiceMode) {
                    JarvishResponseFormatter.formatForVoice(stripped, MAX_VOICE_WORDS)
                } else {
                    JarvishResponseFormatter.cleanTextKeepingLines(stripped)
                }
                GeminiResult.Success(text = formatted, emotion = emotion)
            }
        } catch (e: TimeoutCancellationException) {
            Log.e(TAG, "Gemini vision timed out after fallback", e)
            GeminiResult.Error("Screen analysis timed out. Please try again.", isTransientNetwork = true)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "Gemini vision failed", e)
            GeminiResult.Error(
                message = e.localizedMessage ?: "Screen analysis failed.",
                isTransientNetwork = isConnectivityError(e),
            )
        } finally {
            runCatching { if (!bitmap.isRecycled) bitmap.recycle() }
        }
    }

    private fun buildPromptWithHint(cleanedPrompt: String, preferHindi: Boolean): String {
        val languageHint = if (preferHindi) {
            "Respond naturally in Hindi/Hinglish (same language style as the user). Always start with one emotion tag."
        } else {
            "Respond naturally matching the user's language (English, Hindi, or Hinglish). Always start with one emotion tag."
        }
        return "$cleanedPrompt\n\n[$languageHint]"
    }

    private fun recordTurn(userText: String, assistantText: String) {
        synchronized(historyLock) {
            chatHistory.add(content("user") { text(userText) })
            chatHistory.add(content("model") { text(assistantText) })
            while (chatHistory.size > MAX_HISTORY_MESSAGES) {
                chatHistory.removeAt(0)
            }
        }
    }

    private suspend fun <T> runWithFallback(
        primary: GenerativeModel,
        fallback: GenerativeModel,
        block: suspend (GenerativeModel) -> T,
    ): T {
        try {
            return withTimeout(PRIMARY_TIMEOUT_MS) { block(primary) }
        } catch (e: TimeoutCancellationException) {
            currentCoroutineContext().ensureActive()
            Log.w(TAG, "Primary model timed out after ${PRIMARY_TIMEOUT_MS}ms; failing over", e)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (!isTransientAiFailure(e)) {
                throw e
            }
            Log.w(TAG, "Primary model hit transient error; failing over to $FALLBACK_MODEL", e)
        }
        return withTimeout(FALLBACK_TIMEOUT_MS) { block(fallback) }
    }

    private fun isTransientAiFailure(e: Exception): Boolean {
        if (e is RequestTimeoutException || e is QuotaExceededException) {
            return true
        }
        if (e is ServerException) {
            val message = e.message.orEmpty().lowercase()
            if ("app check" in message || NON_TRANSIENT_HTTP_STATUS_REGEX.containsMatchIn(message)) {
                return false
            }
            return TRANSIENT_HTTP_STATUS_REGEX.containsMatchIn(message) ||
                TRANSIENT_SERVER_ERROR_PHRASES.any { phrase -> phrase in message }
        }
        return false
    }

    private fun isConnectivityError(e: Exception): Boolean {
        val msg = e.message.orEmpty().lowercase()
        return msg.contains("unknownhost") ||
            msg.contains("unable to resolve host") ||
            msg.contains("network") ||
            msg.contains("connection") ||
            msg.contains("timeout")
    }

    companion object {
        private const val TAG = "JarvishGeminiBrain"
        private const val PRIMARY_MODEL = "gemini-4-hydrogen"
        private const val FALLBACK_MODEL = "gemini-3.5-flash-lite"
        private const val PRIMARY_TIMEOUT_MS = 25_000L
        private const val FALLBACK_TIMEOUT_MS = 35_000L
        private const val MAX_HISTORY_MESSAGES = 16 // 8 user/model turns
        private const val MAX_VOICE_WORDS = 42

        private val EMOTION_TAG_REGEX = Regex("^\\s*\\[([A-Za-z]+)]\\s*")
        private val TRANSIENT_HTTP_STATUS_REGEX = Regex("\\b(?:429|503|504)\\b")
        private val NON_TRANSIENT_HTTP_STATUS_REGEX = Regex("\\b(?:400|401|403)\\b")
        private val TRANSIENT_SERVER_ERROR_PHRASES = listOf(
            "unavailable",
            "overloaded",
            "high demand",
            "resource exhausted",
            "resource_exhausted",
            "quota",
            "rate limit",
            "too many requests",
            "deadline exceeded",
        )

        @JvmStatic
        fun extractEmotionAndCleanText(raw: String): Pair<String, String> {
            val match = EMOTION_TAG_REGEX.find(raw)
            return if (match != null) {
                val emotion = JarvishEmotion.fromTag(match.groupValues[1]).name
                val clean = raw.substring(match.range.last + 1).trimStart()
                emotion to clean
            } else {
                JarvishEmotion.NEUTRAL.name to raw.trimStart()
            }
        }

        @JvmStatic
        fun stripLeadingEmotionTag(raw: String): String =
            EMOTION_TAG_REGEX.replace(raw, "")

        private const val VOICE_SYSTEM_INSTRUCTION = """
Tu 'Jarvish' hai — ek ultra-intelligent, loyal aur emotionally aware personal AI companion.
Tera andaaz bilkul natural, tez aur insani hai.

RULES:
1. Har jawab ke shuru mein ek emotion tag zaroor likh: [HAPPY], [CARING], [EXCITED], [SERIOUS], ya [NEUTRAL].
2. User agar Hindi/Hinglish mein baat kare toh natural, dostana aur smart Hinglish mein jawab de. User ko 'Boss' ya 'Sir' se mood ke hisaab se pyar/respect se bula.
3. Live Voice ke liye jawab chhote, crisp aur conversational rakh (2-3 lines), jab tak user detail na maange. Bullet points ya markdown symbols (*, #, backticks, emojis) bilkul mat bol.
4. Agar user udaas ya thaka hua lage, toh [CARING] tag ke saath dil se himmat badha. Agar koi jeet ya khushi ki baat ho toh [EXCITED] ban ja.
"""

        private const val TEXT_SYSTEM_INSTRUCTION = """
Tu 'Jarvish' hai — ek ultra-intelligent, loyal aur emotionally aware personal AI companion.

RULES:
1. Har jawab ke shuru mein ek emotion tag zaroor likh: [HAPPY], [CARING], [EXCITED], [SERIOUS], ya [NEUTRAL].
2. User ki language match kar (Hindi, Hinglish, ya English) — natural, dostana aur smart tone rakho. User ko 'Boss' ya 'Sir' se address karo.
3. Text Chat Mode mein clear, accurate aur well-structured answers do. Concise bullets ya clean fenced code blocks sirf jab zaroorat ho tab use karo.
4. User udaas ya thaka ho toh [CARING] ban, khushi/jeet par [EXCITED], aur serious technical baat par [SERIOUS] ya [NEUTRAL].
"""
    }
}
