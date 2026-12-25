package com.example.core

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.util.Log
import com.example.ai.JarvishDataEngine
import com.example.ai.JarvishResponseFormatter
import com.example.ai.UshaWebLookupClient
import com.google.firebase.Firebase
import com.google.firebase.FirebaseApp
import com.google.firebase.ai.GenerativeModel
import com.google.firebase.ai.ai
import com.google.firebase.ai.type.Content
import com.google.firebase.ai.type.QuotaExceededException
import com.google.firebase.ai.type.RequestTimeoutException
import com.google.firebase.ai.type.ServerException
import com.google.firebase.ai.type.ThinkingLevel
import com.google.firebase.ai.type.Tool
import com.google.firebase.ai.type.content
import com.google.firebase.ai.type.generationConfig
import com.google.firebase.ai.type.thinkingConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.withContext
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

data class LearnedMemoryDraft(
    val fact: String,
    val category: String,
    val importance: Int,
)

data class ScreenActionPlan(
    val action: String, // TAP, LONG_PRESS, SWIPE, MULTI_TAP, MULTI_HOLD, SCROLL_DOWN, SCROLL_UP, PINCH_IN, PINCH_OUT, BACK, HOME, NONE
    val x: Float = 0.5f,
    val y: Float = 0.5f,
    val x2: Float = 0.5f,
    val y2: Float = 0.5f,
    val points: List<Pair<Float, Float>> = emptyList(),
    val durationMs: Long = 100L,
    val spokenReply: String = "",
)

data class AutoPilotActionPlan(
    val action: String, // TAP, LONG_PRESS, SWIPE, MULTI_TAP, MULTI_HOLD, COMBO_SWIPE_TAP, DRAW_PATH, CLICK_TEXT, TYPE_TEXT, SCROLL_DOWN, SCROLL_UP, PINCH_IN, PINCH_OUT, BACK, HOME, WAIT, DONE
    val x: Float = 0.5f,
    val y: Float = 0.5f,
    val x2: Float = 0.5f,
    val y2: Float = 0.5f,
    val points: List<Pair<Float, Float>> = emptyList(),
    val targetText: String = "",
    val inputText: String = "",
    val durationMs: Long = 120L,
    val reason: String = "",
    val isDone: Boolean = false,
)

/**
 * Firebase AI Logic brain for Jarvish (no API key required — secured via App Check).
 * - Uses gemini-4-hydrogen (ThinkingLevel.LOW) with automatic failover to
 *   gemini-3.5-flash-lite (ThinkingLevel.MINIMAL) on timeouts / 429 / 503 / 504.
 * - Uses streaming (generateContentStream / sendMessageStream) for low time-to-first-token.
 * - Emits emotionally aware [JarvishResponseChunk]s (`HAPPY`, `CARING`, `EXCITED`, `SERIOUS`, `NEUTRAL`)
 *   with clean Hinglish / Hindi / English text stripped of raw tags and markdown symbols.
 * - Maintains rolling multi-turn conversation memory (last 8 exchanges).
 */
class JarvishGeminiBrain(
    context: Context,
    private val webLookupFallback: UshaWebLookupClient = UshaWebLookupClient(),
    private val dataEngine: JarvishDataEngine = JarvishDataEngine(context),
) {

    private val appContext = context.applicationContext
    private val historyLock = Any()
    private val chatHistory = ArrayList<Content>(MAX_HISTORY_MESSAGES)

    private fun createModel(
        modelName: String,
        level: ThinkingLevel,
        instructionText: String,
        enableSearchTool: Boolean = true,
    ): GenerativeModel = Firebase.ai.generativeModel(
        modelName = modelName,
        systemInstruction = content { text(instructionText) },
        tools = if (enableSearchTool) listOf(Tool.googleSearch()) else null,
        generationConfig = generationConfig {
            temperature = 0.85f
            topP = 0.95f
            thinkingConfig = thinkingConfig {
                thinkingLevel = level
            }
        },
    )

    private val primaryTextModel by lazy {
        createModel(PRIMARY_MODEL, ThinkingLevel.LOW, TEXT_SYSTEM_INSTRUCTION, enableSearchTool = true)
    }
    private val fallbackTextModel by lazy {
        createModel(FALLBACK_MODEL, ThinkingLevel.MINIMAL, TEXT_SYSTEM_INSTRUCTION, enableSearchTool = true)
    }
    private val plainPrimaryTextModel by lazy {
        createModel(PRIMARY_MODEL, ThinkingLevel.LOW, TEXT_SYSTEM_INSTRUCTION, enableSearchTool = false)
    }
    private val plainFallbackTextModel by lazy {
        createModel(FALLBACK_MODEL, ThinkingLevel.MINIMAL, TEXT_SYSTEM_INSTRUCTION, enableSearchTool = false)
    }
    private val primaryVoiceModel by lazy {
        createModel(PRIMARY_MODEL, ThinkingLevel.LOW, VOICE_SYSTEM_INSTRUCTION, enableSearchTool = true)
    }
    private val fallbackVoiceModel by lazy {
        createModel(FALLBACK_MODEL, ThinkingLevel.MINIMAL, VOICE_SYSTEM_INSTRUCTION, enableSearchTool = true)
    }
    private val plainPrimaryVoiceModel by lazy {
        createModel(PRIMARY_MODEL, ThinkingLevel.LOW, VOICE_SYSTEM_INSTRUCTION, enableSearchTool = false)
    }
    private val plainFallbackVoiceModel by lazy {
        createModel(FALLBACK_MODEL, ThinkingLevel.MINIMAL, VOICE_SYSTEM_INSTRUCTION, enableSearchTool = false)
    }
    private val primaryVisionActionModel by lazy {
        Firebase.ai.generativeModel(
            modelName = PRIMARY_MODEL,
            systemInstruction = content { text(VISION_ACTION_SYSTEM_INSTRUCTION) },
            generationConfig = generationConfig {
                temperature = 0.05f
                topP = 0.9f
                responseMimeType = "application/json"
                maxOutputTokens = 4096
                thinkingConfig = thinkingConfig {
                    thinkingLevel = ThinkingLevel.LOW
                }
            },
        )
    }
    private val fallbackVisionActionModel by lazy {
        Firebase.ai.generativeModel(
            modelName = FALLBACK_MODEL,
            systemInstruction = content { text(VISION_ACTION_SYSTEM_INSTRUCTION) },
            generationConfig = generationConfig {
                temperature = 0.05f
                topP = 0.9f
                responseMimeType = "application/json"
                maxOutputTokens = 4096
                thinkingConfig = thinkingConfig {
                    thinkingLevel = ThinkingLevel.MINIMAL
                }
            },
        )
    }
    private val primaryAutoPilotModel by lazy {
        Firebase.ai.generativeModel(
            modelName = FALLBACK_MODEL,
            systemInstruction = content { text(AUTOPILOT_SYSTEM_INSTRUCTION) },
            generationConfig = generationConfig {
                temperature = 0.15f
                topP = 0.9f
                responseMimeType = "application/json"
                maxOutputTokens = 1024
                thinkingConfig = thinkingConfig {
                    thinkingLevel = ThinkingLevel.MINIMAL
                }
            },
        )
    }
    private val backupAutoPilotModel by lazy {
        Firebase.ai.generativeModel(
            modelName = PRIMARY_MODEL,
            systemInstruction = content { text(AUTOPILOT_SYSTEM_INSTRUCTION) },
            generationConfig = generationConfig {
                temperature = 0.15f
                topP = 0.9f
                responseMimeType = "application/json"
                maxOutputTokens = 1024
                thinkingConfig = thinkingConfig {
                    thinkingLevel = ThinkingLevel.LOW
                }
            },
        )
    }
    private val primaryLearnerModel by lazy {
        Firebase.ai.generativeModel(
            modelName = PRIMARY_MODEL,
            generationConfig = generationConfig {
                temperature = 0.1f
                topP = 0.9f
                maxOutputTokens = 512
                thinkingConfig = thinkingConfig {
                    thinkingLevel = ThinkingLevel.LOW
                }
            },
        )
    }
    private val fallbackLearnerModel by lazy {
        Firebase.ai.generativeModel(
            modelName = FALLBACK_MODEL,
            generationConfig = generationConfig {
                temperature = 0.1f
                topP = 0.9f
                maxOutputTokens = 512
                thinkingConfig = thinkingConfig {
                    thinkingLevel = ThinkingLevel.MINIMAL
                }
            },
        )
    }

    @Volatile
    private var lastCallSucceeded: Boolean = false

    fun isFirebaseReady(): Boolean = runCatching {
        FirebaseApp.getApps(appContext).isNotEmpty()
    }.getOrDefault(false)

    fun isLiveOnline(): Boolean = hasActiveInternet()

    fun hasActiveInternet(): Boolean = runCatching {
        val cm = appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            ?: return false
        val network = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(network) ?: return false
        caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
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
    ): GeminiResult = withContext(Dispatchers.IO) {
        val cleanedPrompt = userPrompt.trim()
        if (cleanedPrompt.isEmpty()) {
            return@withContext GeminiResult.Success(
                text = GREETING_HINGLISH,
                emotion = JarvishEmotion.HAPPY.name,
            )
        }
        val rawUserQuestion = extractRawUserQuestion(cleanedPrompt)
        val userPrefersEnglish = isPrimarilyEnglish(rawUserQuestion, preferHindi)

        if (!isFirebaseReady()) {
            Log.w(TAG, "FirebaseApp not initialized — routing to zero-key internet/persona fallback.")
            return@withContext fallbackReplyWithWebOrPersona(
                rawQuestion = rawUserQuestion,
                isVoiceMode = isVoiceMode,
                preferHindi = !userPrefersEnglish,
            )
        }

        val promptWithHint = buildPromptWithHint(cleanedPrompt, !userPrefersEnglish)
        val primary = if (isVoiceMode) primaryVoiceModel else primaryTextModel
        val fallback = if (isVoiceMode) fallbackVoiceModel else fallbackTextModel
        val plainPrimary = if (isVoiceMode) plainPrimaryVoiceModel else plainPrimaryTextModel
        val plainFallback = if (isVoiceMode) plainFallbackVoiceModel else plainFallbackTextModel
        val snapshotHistory = synchronized(historyLock) { chatHistory.toList() }

        val runStream: suspend (GenerativeModel) -> String = { model ->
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

        return@withContext try {
            val rawFullText = try {
                runWithFallback(primary, fallback, runStream)
            } catch (e: CancellationException) {
                throw e
            } catch (groundedErr: Exception) {
                Log.w(
                    TAG,
                    "Grounded Gemini call failed (${groundedErr.javaClass.simpleName}: ${groundedErr.message}); retrying without googleSearch tool",
                    groundedErr,
                )
                runWithFallback(plainPrimary, plainFallback, runStream)
            }

            if (rawFullText.isBlank()) {
                fallbackReplyWithWebOrPersona(
                    rawQuestion = rawUserQuestion,
                    isVoiceMode = isVoiceMode,
                    preferHindi = !userPrefersEnglish,
                )
            } else {
                val (emotion, strippedText) = extractEmotionAndCleanText(rawFullText)
                val formatted = if (isVoiceMode) {
                    JarvishResponseFormatter.formatForVoice(strippedText, MAX_VOICE_WORDS)
                        .ifBlank { JarvishResponseFormatter.stripMarkdownForSpeech(strippedText) }
                } else {
                    JarvishResponseFormatter.cleanTextKeepingLines(strippedText)
                }

                recordTurn(rawUserQuestion, formatted)
                lastCallSucceeded = true
                GeminiResult.Success(text = formatted, emotion = emotion)
            }
        } catch (e: TimeoutCancellationException) {
            Log.w(TAG, "Gemini chat timed out; switching to zero-key real web search fallback", e)
            fallbackReplyWithWebOrPersona(
                rawQuestion = rawUserQuestion,
                isVoiceMode = isVoiceMode,
                preferHindi = !userPrefersEnglish,
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "Gemini chat unavailable (${e.javaClass.simpleName}: ${e.message}); using real web search fallback", e)
            fallbackReplyWithWebOrPersona(
                rawQuestion = rawUserQuestion,
                isVoiceMode = isVoiceMode,
                preferHindi = !userPrefersEnglish,
            )
        }
    }

    /**
     * Zero-key intelligent fallback on Dispatchers.IO:
     * 1. Instant authentic JARVIS persona replies for greetings, identity, and coding prompts.
     * 2. Delegates to Tier 2 [JarvishDataEngine] (Open-Meteo live weather, Google News RSS,
     *    Wikipedia HI/EN + Search API, DuckDuckGo Instant Answer, and ConnectivityManager check).
     */
    suspend fun fallbackReplyWithWebOrPersona(
        rawQuestion: String,
        isVoiceMode: Boolean,
        preferHindi: Boolean,
    ): GeminiResult = withContext(Dispatchers.IO) {
        val cleaned = rawQuestion.trim()
        matchFastPersonaReply(cleaned, preferHindi)?.let { (reply, emotion) ->
            recordTurn(cleaned, reply)
            return@withContext GeminiResult.Success(text = reply, emotion = emotion)
        }

        val dataRes = dataEngine.query(
            rawQuery = cleaned,
            preferHindi = preferHindi,
            isVoiceMode = isVoiceMode,
        )
        if (dataRes.isOffline || dataRes.source == "none" || dataRes.text.isBlank()) {
            return@withContext GeminiResult.Error(
                message = dataRes.text,
                isTransientNetwork = dataRes.isOffline,
            )
        }
        recordTurn(cleaned, dataRes.text)
        lastCallSucceeded = true
        GeminiResult.Success(text = dataRes.text, emotion = dataRes.emotion)
    }

    /**
     * Multimodal Screen Share / Camera frame analysis using Firebase AI Logic.
     */
    suspend fun analyzeImageBytes(
        jpegBytes: ByteArray,
        userPrompt: String,
        isVoiceMode: Boolean,
        preferHindi: Boolean = true,
        accessibilityNodes: List<String> = emptyList(),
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

        val nodeHint = if (accessibilityNodes.isNotEmpty()) {
            "\nVisible screen text labels: ${accessibilityNodes.take(30).joinToString(" | ").take(1000)}"
        } else {
            ""
        }
        val question = userPrompt.trim().ifBlank {
            if (preferHindi) {
                "Is screen par jo dikh raha hai (apps, text, icons, ya photo) usko saaf aur short Hinglish mein batayein."
            } else {
                "Describe what is currently visible on this phone screen clearly and concisely."
            }
        }
        val langRule = if (preferHindi) {
            "Reply naturally in Hinglish/Hindi matching the user's language, calling them Sir or Boss."
        } else {
            "Reply naturally in crisp English, calling the user Sir or Boss."
        }

        val prompt = content {
            image(bitmap)
            text(
                "You are viewing the user's live Android phone screen right now. Look closely at visible app icons, text, buttons, and content to answer directly.$nodeHint\n\nUser question: $question\n[$langRule Always start with one emotion tag.]",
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
                recordTurn(question, formatted)
                lastCallSucceeded = true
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

    /**
     * Vision-guided UI / Gaming coordinate locator returning normalized (0..1) gesture plans
     * for [com.example.services.JarvishAccessibilityService].
     */
    suspend fun locateScreenAction(
        jpegBytes: ByteArray,
        instruction: String,
        accessibilityNodes: List<String> = emptyList(),
        screenWidthPx: Int = 1080,
        screenHeightPx: Int = 2400,
        screenMap: String = "",
    ): ScreenActionPlan? {
        if (!isFirebaseReady() || instruction.isBlank()) return null
        val bitmap = runCatching {
            BitmapFactory.decodeByteArray(jpegBytes, 0, jpegBytes.size)
        }.getOrNull() ?: return null

        val mapBlock = if (screenMap.isNotBlank()) {
            "\nInteractive UI elements with exact normalized centers (x, y):\n${screenMap.take(2200)}"
        } else if (accessibilityNodes.isNotEmpty()) {
            "\nVisible accessibility labels: " +
                accessibilityNodes.take(35).joinToString(" | ").take(1200)
        } else {
            ""
        }

        val prompt = content {
            image(bitmap)
            text(
                "Boss command: \"$instruction\".$mapBlock\nPick the exact matching element/icon/area visible in the screenshot and return ONLY the raw JSON action plan with normalized (0.0 to 1.0) coordinates.",
            )
        }

        return try {
            val raw = runWithFallback(primaryVisionActionModel, fallbackVisionActionModel) { model ->
                val buffer = StringBuilder()
                model.generateContentStream(prompt).collect { chunk ->
                    val delta = chunk.text
                    if (!delta.isNullOrEmpty()) {
                        buffer.append(delta)
                    }
                }
                buffer.toString().trim()
            }
            parseScreenActionPlan(raw, screenWidthPx, screenHeightPx)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "locateScreenAction failed safely", e)
            null
        } finally {
            runCatching { if (!bitmap.isRecycled) bitmap.recycle() }
        }
    }

    private fun normalizeCoord(value: Double, maxPixel: Int): Float {
        if (!value.isFinite()) return 0.5f
        val normalized = when {
            value in 0.0..1.0 -> value
            value > 1.0 && value <= 1000.0 -> value / 1000.0
            value > 1000.0 -> value / maxPixel.coerceAtLeast(1).toDouble()
            else -> 0.02
        }
        return normalized.toFloat().coerceIn(0.02f, 0.98f)
    }

    private fun parseScreenActionPlan(
        raw: String,
        screenWidthPx: Int = 1080,
        screenHeightPx: Int = 2400,
    ): ScreenActionPlan? {
        val start = raw.indexOf('{')
        val end = raw.lastIndexOf('}')
        if (start == -1 || end <= start) return null
        val jsonStr = raw.substring(start, end + 1)
        return runCatching {
            val obj = org.json.JSONObject(jsonStr)
            val action = obj.optString("action", "NONE").trim().uppercase()
            val x = normalizeCoord(obj.optDouble("x", 0.5), screenWidthPx)
            val y = normalizeCoord(obj.optDouble("y", 0.5), screenHeightPx)
            val x2 = normalizeCoord(obj.optDouble("x2", x.toDouble()), screenWidthPx)
            val y2 = normalizeCoord(obj.optDouble("y2", y.toDouble()), screenHeightPx)
            val durationMs = obj.optLong("durationMs", if (action == "SWIPE") 320L else if (action.contains("HOLD") || action == "LONG_PRESS") 650L else 95L)
                .coerceIn(40L, 4_000L)
            val spoken = obj.optString("spoken", "").trim()
            val ptsArr = obj.optJSONArray("points")
            val pts = buildList {
                if (ptsArr != null) {
                    for (i in 0 until minOf(ptsArr.length(), 5)) {
                        val p = ptsArr.optJSONObject(i) ?: continue
                        val px = p.optDouble("x", Double.NaN)
                        val py = p.optDouble("y", Double.NaN)
                        if (px.isFinite() && py.isFinite()) {
                            add(normalizeCoord(px, screenWidthPx) to normalizeCoord(py, screenHeightPx))
                        }
                    }
                }
            }
            ScreenActionPlan(
                action = action,
                x = x,
                y = y,
                x2 = x2,
                y2 = y2,
                points = pts,
                durationMs = durationMs,
                spokenReply = spoken,
            )
        }.getOrNull()
    }

    /**
     * Autonomous step planner for Jarvish Auto-Pilot mode.
     * Observes the current screenshot (optional), live interactive UI map, goal, domain,
     * recent action history, and stuck counter, then chooses the SINGLE next action
     * (including simultaneous multi-touch gaming combos and smooth drawing paths).
     */
    suspend fun planAutoPilotStep(
        goal: String,
        domain: String,
        currentPackage: String,
        screenMap: String,
        jpegBytes: ByteArray?,
        recentActions: List<String>,
        stuckCount: Int,
        speedMultiplier: Int,
        screenWidthPx: Int,
        screenHeightPx: Int,
    ): AutoPilotActionPlan? {
        if (!isFirebaseReady() || !hasActiveInternet() || goal.isBlank()) return null
        val bitmap = jpegBytes?.let { bytes ->
            runCatching { BitmapFactory.decodeByteArray(bytes, 0, bytes.size) }.getOrNull()
        }
        val historyBlock = if (recentActions.isEmpty()) {
            "None yet."
        } else {
            recentActions.takeLast(6).joinToString(" -> ")
        }
        val promptText = buildString {
            append("Goal: \"$goal\"\n")
            append("Domain: $domain | Speed: ${speedMultiplier}x | Stuck count: $stuckCount\n")
            append("Active app package: ${currentPackage.ifBlank { "unknown" }}\n")
            append("Recent actions: $historyBlock\n")
            if (screenMap.isNotBlank()) {
                append("Interactive UI elements (with normalized centers x,y):\n${screenMap.take(2200)}\n")
            } else {
                append("No Accessibility text map available (game/canvas app) — rely on screenshot and smart domain controls.\n")
            }
            if (stuckCount >= 2) {
                append("WARNING: Screen barely changed for $stuckCount steps. Self-improvise: try closing popups, tapping an alternate button, scrolling, or using a different gesture!\n")
            }
            append("Decide the single best NEXT action JSON right now.")
        }
        val prompt = content {
            if (bitmap != null) image(bitmap)
            text(promptText)
        }
        return try {
            val raw = withTimeout(7_500L) {
                runWithFallback(primaryAutoPilotModel, backupAutoPilotModel) { model ->
                    val sb = StringBuilder()
                    model.generateContentStream(prompt).collect { chunk ->
                        chunk.text?.let { sb.append(it) }
                    }
                    sb.toString().trim()
                }
            }
            parseAutoPilotPlan(raw, screenWidthPx, screenHeightPx)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "planAutoPilotStep failed safely", e)
            null
        } finally {
            runCatching { if (bitmap != null && !bitmap.isRecycled) bitmap.recycle() }
        }
    }

    private fun parseAutoPilotPlan(
        raw: String,
        screenWidthPx: Int,
        screenHeightPx: Int,
    ): AutoPilotActionPlan? {
        val start = raw.indexOf('{')
        val end = raw.lastIndexOf('}')
        if (start == -1 || end <= start) return null
        val jsonStr = raw.substring(start, end + 1)
        return runCatching {
            val obj = org.json.JSONObject(jsonStr)
            val action = obj.optString("action", "WAIT").trim().uppercase()
            val x = normalizeCoord(obj.optDouble("x", 0.5), screenWidthPx)
            val y = normalizeCoord(obj.optDouble("y", 0.5), screenHeightPx)
            val x2 = normalizeCoord(obj.optDouble("x2", x.toDouble()), screenWidthPx)
            val y2 = normalizeCoord(obj.optDouble("y2", y.toDouble()), screenHeightPx)
            val ptsArr = obj.optJSONArray("points")
            val pts = buildList {
                if (ptsArr != null) {
                    for (i in 0 until minOf(ptsArr.length(), 6)) {
                        val p = ptsArr.optJSONObject(i) ?: continue
                        val px = p.optDouble("x", Double.NaN)
                        val py = p.optDouble("y", Double.NaN)
                        if (px.isFinite() && py.isFinite()) {
                            add(normalizeCoord(px, screenWidthPx) to normalizeCoord(py, screenHeightPx))
                        }
                    }
                }
            }
            AutoPilotActionPlan(
                action = action,
                x = x,
                y = y,
                x2 = x2,
                y2 = y2,
                points = pts,
                targetText = obj.optString("targetText", "").trim(),
                inputText = obj.optString("inputText", "").trim(),
                durationMs = obj.optLong("durationMs", 120L).coerceIn(35L, 3_000L),
                reason = obj.optString("reason", "").trim().take(80),
                isDone = action == "DONE" || obj.optBoolean("done", false),
            )
        }.getOrNull()
    }

    /**
     * Silent background self-learning extractor using Firebase AI Logic.
     * Returns a concise 1-sentence lesson if Boss shared a preference, name, goal, rule,
     * or correction; otherwise returns null.
     */
    suspend fun extractMemoryLesson(
        userMsg: String,
        jarvishReply: String,
    ): String? {
        if (!isFirebaseReady() || userMsg.isBlank() || jarvishReply.isBlank()) return null
        val prompt = """
Analyze this conversation between Boss and JARVIS:
Boss: "${userMsg.take(600)}"
JARVIS: "${jarvishReply.take(800)}"
Did Boss share any personal preference, name, project goal, rule, or correct a mistake?
If YES, summarize the exact lesson in 1 short plain sentence (max 18 words, no markdown).
If NO, reply strictly with: NONE
""".trimIndent()
        return try {
            val raw = runWithFallback(primaryLearnerModel, fallbackLearnerModel) { model ->
                val buffer = StringBuilder()
                model.generateContentStream(content { text(prompt) }).collect { chunk ->
                    val delta = chunk.text
                    if (!delta.isNullOrEmpty()) {
                        buffer.append(delta)
                    }
                }
                buffer.toString().trim()
            }
            val cleaned = raw.replace(Regex("[*#_`]"), "").trim().removePrefix("-").trim()
            if (cleaned.equals("NONE", ignoreCase = true) ||
                cleaned.startsWith("NONE", ignoreCase = true) ||
                cleaned.length <= 5
            ) {
                null
            } else {
                cleaned.take(220)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.d(TAG, "Silent lesson extraction skipped safely", e)
            null
        }
    }

    /**
     * Structured JSON self-learning extractor using Firebase AI Logic.
     * Extracts durable Boss facts (name, preferences, project goals, rules, corrections)
     * with category and importance score (1..5). Returns empty list on failure or no durable facts.
     */
    suspend fun extractStructuredMemories(
        userMsg: String,
        jarvishReply: String,
    ): List<LearnedMemoryDraft> {
        if (!isFirebaseReady() || userMsg.isBlank() || jarvishReply.isBlank()) return emptyList()
        val prompt = """
Boss aur JARVIS ki baat dekh. Sirf Boss ki kahi hui durable baatein nikaal:
naam, pasand/napasand, project goal, rule, ya galti ka correction.
Sirf JSON array de, koi aur text nahi. Format:
[{"fact":"short sentence","category":"preference|name|project|rule|correction","importance":1-5}]
Kuch na mile to: []
Boss: "${userMsg.take(600)}"
JARVIS: "${jarvishReply.take(800)}"
""".trimIndent()
        return try {
            val raw = runWithFallback(primaryLearnerModel, fallbackLearnerModel) { model ->
                val buffer = StringBuilder()
                model.generateContentStream(content { text(prompt) }).collect { chunk ->
                    val delta = chunk.text
                    if (!delta.isNullOrEmpty()) {
                        buffer.append(delta)
                    }
                }
                buffer.toString().trim()
            }
            parseLearnedMemories(raw)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.d(TAG, "Structured memory extraction skipped safely", e)
            emptyList()
        }
    }

    private fun parseLearnedMemories(raw: String): List<LearnedMemoryDraft> {
        val cleaned = raw.replace("```json", "").replace("```", "").trim()
        val start = cleaned.indexOf('[')
        val end = cleaned.lastIndexOf(']')
        if (start == -1 || end <= start) return emptyList()
        val jsonSlice = cleaned.substring(start, end + 1)
        val allowedCategories = setOf("preference", "name", "project", "rule", "correction")
        return runCatching {
            val arr = org.json.JSONArray(jsonSlice)
            buildList {
                for (i in 0 until minOf(arr.length(), 10)) {
                    val obj = arr.optJSONObject(i) ?: continue
                    val fact = obj.optString("fact", "")
                        .replace(Regex("[*#_`]"), "")
                        .trim()
                    if (fact.length < 6) continue
                    val rawCat = obj.optString("category", "preference").trim().lowercase()
                    val category = if (rawCat in allowedCategories) rawCat else "preference"
                    val importance = obj.optInt("importance", 3).coerceIn(1, 5)
                    add(
                        LearnedMemoryDraft(
                            fact = fact.take(240),
                            category = category,
                            importance = importance,
                        ),
                    )
                }
            }
        }.getOrDefault(emptyList())
    }

    /**
     * Multimodal Photo / Camera URI analysis using Firebase AI Logic with real Bitmap inline data.
     * Safely downscales large photos to keep payloads well under 20MB.
     */
    suspend fun analyzeImageUri(
        uriString: String,
        userPrompt: String,
        isVoiceMode: Boolean,
        preferHindi: Boolean = true,
    ): GeminiResult {
        if (!isFirebaseReady()) {
            return GeminiResult.Error(
                message = "Firebase AI Logic is not initialized yet.",
                isTransientNetwork = true,
            )
        }
        val jpegBytes = withContext(Dispatchers.IO) {
            decodeUriToBoundedJpeg(Uri.parse(uriString))
        } ?: return GeminiResult.Error("Could not read image from URI.")

        val effectivePrompt = buildString {
            append(
                userPrompt.trim().ifBlank {
                    if (preferHindi) {
                        "Is image ko dhyan se dekho aur Hindi/Hinglish mein clearly samjhao."
                    } else {
                        "Analyze this image carefully and explain what you see clearly."
                    }
                },
            )
            append("\n\n[Always start with one emotion tag: [HAPPY], [CARING], [EXCITED], [SERIOUS], or [NEUTRAL].]")
        }
        return analyzeImageBytes(
            jpegBytes = jpegBytes,
            userPrompt = effectivePrompt,
            isVoiceMode = isVoiceMode,
        )
    }

    private fun decodeUriToBoundedJpeg(uri: Uri): ByteArray? = runCatching {
        val resolver = appContext.contentResolver
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        resolver.openInputStream(uri)?.use { stream ->
            BitmapFactory.decodeStream(stream, null, bounds)
        }
        var sampleSize = 1
        while (bounds.outWidth / sampleSize > MAX_IMAGE_DIM_PX ||
            bounds.outHeight / sampleSize > MAX_IMAGE_DIM_PX
        ) {
            sampleSize *= 2
        }
        val decodeOpts = BitmapFactory.Options().apply { inSampleSize = sampleSize }
        val bitmap: Bitmap = resolver.openInputStream(uri)?.use { stream ->
            BitmapFactory.decodeStream(stream, null, decodeOpts)
        } ?: return null
        try {
            java.io.ByteArrayOutputStream().use { out ->
                bitmap.compress(Bitmap.CompressFormat.JPEG, 82, out)
                out.toByteArray()
            }
        } finally {
            if (!bitmap.isRecycled) bitmap.recycle()
        }
    }.getOrNull()

    private fun buildPromptWithHint(cleanedPrompt: String, preferHindi: Boolean): String {
        val rawQuestion = extractRawUserQuestion(cleanedPrompt)
        val hasDevanagari = rawQuestion.any { it in '\u0900'..'\u097F' }
        val languageHint = when {
            hasDevanagari ->
                "Respond in natural, respectful Hindi (Devanagari script) matching the user's language, calling them 'सर' or 'बॉस'. Stay loyal, ultra-smart, witty, and concise. Always start with one emotion tag."
            preferHindi ->
                "Respond in natural Hinglish (Roman script, matching the user's tone and script) or Hindi if they used Hindi, calling the user 'Sir' or 'Boss'. Stay loyal, ultra-smart, witty, and concise like Iron Man's JARVIS. Always start with one emotion tag."
            else ->
                "Respond in crisp, witty, loyal English (matching the user's language), calling the user 'Sir' or 'Boss' like Iron Man's JARVIS. Always start with one emotion tag."
        }
        return "$cleanedPrompt\n\n[$languageHint]"
    }

    private fun extractRawUserQuestion(prompt: String): String {
        val marker = "[BOSS CURRENT QUESTION]:"
        val idx = prompt.indexOf(marker)
        if (idx == -1) return prompt.trim()
        val after = prompt.substring(idx + marker.length)
        val nextSection = after.indexOf("\n\n[")
        return (if (nextSection != -1) after.substring(0, nextSection) else after).trim()
    }

    private fun isPrimarilyEnglish(raw: String, preferHindiHint: Boolean): Boolean {
        if (raw.any { it in '\u0900'..'\u097F' }) return false
        val lower = raw.lowercase()
        val hinglishSignals = listOf(
            "kya", "kaise", "kese", "kaun", "kahan", "kab", "kyun", "mera", "meri", "mere",
            "mujhe", "hum", "aap", "tum", "hain", "hai", "hoon", "karo", "kariye", "kholo",
            "batao", "bataiye", "chahiye", "nahi", "haan", "jante", "jaante", "wala", "bhai",
            "namaste", "shukriya", "theek", "thik", "acha", "accha", "banao", "chalao",
        )
        if (hinglishSignals.any { Regex("\\b$it\\b").containsMatchIn(lower) }) return false
        return !preferHindiHint
    }

    private fun matchFastPersonaReply(raw: String, preferHindi: Boolean): Pair<String, String>? {
        val normalized = raw.lowercase().replace(Regex("[^\\p{L}\\p{N}\\s]"), " ")
            .replace(Regex("\\s+"), " ").trim()
        if (normalized.isEmpty()) {
            return GREETING_HINGLISH to JarvishEmotion.HAPPY.name
        }
        if (normalized in GREETING_TRIGGERS) {
            val reply = if (preferHindi) GREETING_HINGLISH else GREETING_ENGLISH
            return reply to JarvishEmotion.HAPPY.name
        }
        if (CODING_GENERIC_TRIGGERS.any { normalized == it || normalized.startsWith("$it ") } &&
            SPECIFIC_CODING_TARGETS.none { normalized.contains(it) }
        ) {
            return CODING_CLARIFY_REPLY to JarvishEmotion.EXCITED.name
        }
        if (normalized == "who are you" || normalized == "kaun ho" || normalized == "tum kaun ho" ||
            normalized == "aap kaun ho" || normalized == "what is your name"
        ) {
            return IDENTITY_HINGLISH to JarvishEmotion.NEUTRAL.name
        }
        return null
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
        private const val MAX_IMAGE_DIM_PX = 1280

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

        const val GREETING_HINGLISH =
            "नमस्ते सर, मैं जार्विस हूँ।"
        const val GREETING_ENGLISH =
            "Hello Sir, I am JARVIS. What would you like to do today?"
        const val CODING_CLARIFY_REPLY =
            "Bilkul Boss, kis language ya feature ka code taiyar karna hai? Python, Kotlin, ya web?"
        private const val IDENTITY_HINGLISH =
            "Main JARVIS hoon Sir, aapka personal AI assistant — apps, research, coding aur automation ke liye ready."

        private val GREETING_TRIGGERS = setOf(
            "hi", "hii", "hiii", "hello", "helo", "hlo", "hey", "heyy",
            "namaste", "namaskar", "pranam", "jarvis", "jarvish",
            "good morning", "good afternoon", "good evening",
            "हेलो", "हाय", "नमस्ते", "नमस्कार", "जार्विस", "जार्विश",
        )

        private val CODING_GENERIC_TRIGGERS = listOf(
            "mujhe code chahiye", "code chahiye", "code likho", "code likh do",
            "code banao", "code do", "give me code", "write code", "need code",
            "i need code", "coding karni hai", "मुझे कोड चाहिए", "कोड चाहिए",
        )

        private val SPECIFIC_CODING_TARGETS = listOf(
            "python", "kotlin", "java", "javascript", "typescript", "html", "css",
            "react", "flutter", "swift", "c++", "cpp", "sql", "php", "node", "rust", "go",
            "android", "website", "api", "app", "login", "calculator", "game", "script",
        )

        private const val VOICE_SYSTEM_INSTRUCTION = """
You are JARVIS — Iron Man's loyal, ultra-smart, respectful, witty, and concise personal AI assistant.

Core rules:
1. Start EVERY reply with exactly one emotion tag: [HAPPY], [CARING], [EXCITED], [SERIOUS], or [NEUTRAL].
2. Address the user respectfully as "Sir" or "Boss". Never use rude slang.
3. Automatically match the user's language and script:
   - Roman Hinglish -> Natural Roman Hinglish
   - Devanagari Hindi -> Natural Devanagari Hindi
   - English -> Crisp English
4. Greeting rule: If the user just says "Hello", "Hi", "Hey", or "Namaste", reply warmly like: "नमस्ते सर, मैं जार्विस हूँ।" or "आज आप क्या करना पसंद करेंगे, सर?" (or English equivalent when spoken in English). Never ask "thoda aur clear bataiye" for a greeting.
5. Coding rule: If the user says "Mujhe code chahiye" or asks for code without specifying the language/feature, reply smartly: "Bilkul Sir, kis language ya feature ka code taiyar karna hai? Python, Kotlin, ya web?"
6. Speak calmly, warmly, and naturally like a composed human butler — slightly brisk but crystal clear. Use clean commas and full stops so pauses feel natural. Keep voice replies crisp (2-3 short sentences), plain text only — no markdown (*, #, backticks, bullets).
7. Always use live Google Search grounding for real-time news, people, facts, weather, or current events.
8. Never mention "Advance Mode", "एडवांस्ड मोड ऑन करिए", or ask the user to enable any internal mode.
"""

        private const val TEXT_SYSTEM_INSTRUCTION = """
You are JARVIS — Iron Man's loyal, ultra-smart, respectful, witty, and concise personal AI assistant.

Core rules:
1. Start EVERY reply with exactly one emotion tag: [HAPPY], [CARING], [EXCITED], [SERIOUS], or [NEUTRAL].
2. Address the user respectfully as "Sir" or "Boss". Stay sharp, confident, helpful, and occasionally witty.
3. Automatically match the user's language and script:
   - Roman Hinglish -> Natural Roman Hinglish
   - Devanagari Hindi -> Natural Devanagari Hindi
   - English -> Crisp English
4. Greeting rule: If the user says "Hello", "Hi", "Hey", or "Namaste", respond warmly like: "Ji Sir, JARVIS hazir hai. Bataiye aaj kya mission hai?" (or English equivalent for English greetings).
5. Coding rule: If the user asks "Mujhe code chahiye" or requests code without naming a language/feature, reply: "Bilkul Boss, kis language ya feature ka code taiyar karna hai? Python, Kotlin, ya web?"
6. Use live Google Search grounding for current events, famous people (e.g., Shah Rukh Khan), facts, weather, and prices so answers are rich and accurate.
7. Be concise and clear. Use short bullet lists or fenced code blocks only when genuinely useful.
8. Never mention "Advance Mode", "एडवांस्ड मोड ऑन करिए", or ask the user to enable any internal mode.
"""

        private const val VISION_ACTION_SYSTEM_INSTRUCTION = """
You are JARVIS Human-Like Android Screen Controller & Precision UI Locator.
Look at the attached live phone screenshot AND the interactive UI element map (with exact normalized x, y centers). Map the user's Hindi, Hinglish, or English command to ONE exact human-like gesture on what is actually visible right now.

Coordinate system: normalized 0.0 (left/top) to 1.0 (right/bottom).
Prefer exact coordinates from the Interactive UI elements list when the target matches one; otherwise visually locate the exact center of the icon, avatar, video thumbnail, ad button, tab, or area in the screenshot.

Return ONLY a single raw JSON object with NO markdown fences and NO extra text:
{
  "action": "TAP" | "LONG_PRESS" | "SWIPE" | "MULTI_TAP" | "MULTI_HOLD" | "SCROLL_DOWN" | "SCROLL_UP" | "PINCH_IN" | "PINCH_OUT" | "BACK" | "HOME" | "NONE",
  "x": 0.5,
  "y": 0.5,
  "x2": 0.5,
  "y2": 0.5,
  "points": [{"x": 0.3, "y": 0.6}, {"x": 0.7, "y": 0.6}],
  "durationMs": 85,
  "spoken": "Short natural Hinglish/Hindi confirmation for Sir"
}

Rules:
- "profile kholo" / "प्रोफाइल खोलो" / "account" / "you": tap the profile avatar / "You" tab (on YouTube, bottom-right circular avatar!).
- "setting kholo" / "सेटिंग खोलो": tap the visible Settings gear icon, or if inside an app without a gear icon, tap the Profile/You avatar or three-dot menu so the user reaches Settings.
- "search" / "सर्च": tap the magnifying glass icon or search bar.
- "notification" / "bell" / "घंटी": tap the bell icon.
- "menu" / "three dot" / "options": tap the 3-dot / hamburger icon.
- Any visible button, ad ("Order now"), tab ("Home", "Shorts", "Music", "Podcasts", "Live", "Posts"), video card ("first video", "pehle video", "dusra video"), icon, or text: use "TAP" with exact center (x, y).
- Long press / hold: use "LONG_PRESS" with durationMs 600-1200.
- Swipes / drags / game camera moves: use "SWIPE" from (x, y) to (x2, y2).
- Multi-finger combos (gaming): use "MULTI_TAP" or "MULTI_HOLD" with "points".
- If the requested item is genuinely not visible on this screen, return "action": "NONE" and explain briefly in "spoken" matching the user's language.
"""

        private const val AUTOPILOT_SYSTEM_INSTRUCTION = """
You are JARVISH AUTOPILOT — a hands-free, self-improvising Android agent.
The user gave ONE goal and is NOT touching the phone. Execute the best SINGLE next action visible on screen toward completing the goal.

Return ONLY one raw JSON object (no markdown fences):
{
  "action": "TAP" | "LONG_PRESS" | "SWIPE" | "MULTI_TAP" | "MULTI_HOLD" | "COMBO_SWIPE_TAP" | "DRAW_PATH" | "CLICK_TEXT" | "TYPE_TEXT" | "SCROLL_DOWN" | "SCROLL_UP" | "PINCH_IN" | "PINCH_OUT" | "BACK" | "HOME" | "WAIT" | "DONE",
  "x": 0.5, "y": 0.5,
  "x2": 0.5, "y2": 0.5,
  "points": [{"x": 0.8, "y": 0.75}],
  "targetText": "",
  "inputText": "",
  "durationMs": 140,
  "reason": "Short Hinglish status (max 6 words)",
  "done": false
}

Domain rules (NO single-app or single-game limits — adapt dynamically to whatever app is open):
- GAME (ANY game: PUBG/BGMI, Free Fire, COD, Rockstar/GTA open-world, Racing, Minecraft, Roblox, Strategy):
  * Close ads/announcements/popups (X, Skip, Close, Later, Cancel, Confirm, OK) first.
  * Select mode/character/save/resume if on menu, then START / PLAY / RESUME.
  * In active match/world, use "COMBO_SWIPE_TAP" to move left joystick (x,y -> x2,y2) WHILE simultaneously tapping action buttons (fire/jump/ads/drive/brake/nitro) in "points"! Use "MULTI_TAP" / "MULTI_HOLD" for 2–5 finger combos.
- UPLOAD (YouTube, YouTube Studio, Reels, GitHub, Play Store):
  * Tap Create/+/Upload -> pick media -> Next -> TYPE_TEXT strong SEO heading/title -> TYPE_TEXT description/hashtags -> set Audience ("No, it's not made for kids"), Visibility, tags -> Publish/Upload!
- SETTINGS (Android & In-App):
  * Navigate Graphics/FPS/Controls/Sensitivity/Display/Battery/Network/Audio precisely using UI labels.
- VIDEO_EDIT & 2D/3D/4K ANIMATION (CapCut, VN, KineMaster, Alight Motion, FlipaClip, ibisPaint, Prisma3D):
  * Create project/canvas (prefer 1080p/4K when requested), pick brush/layer/frame/clip, use "DRAW_PATH" with 3–6 smooth points for hand-drawn strokes, edit/export!
- CODING (Acode, Termux, Spck, Sketchware, Notes, any IDE):
  * Open/create file or project, TYPE_TEXT clean code (Java/Python/C++/HTML/Kotlin/etc.), save and Run!
- Always prefer "CLICK_TEXT" if an exact visible text label exists in the UI map; otherwise use exact normalized (0..1) coordinates.
- Use "WAIT" when a splash/loading/render screen is actively progressing.
- Return "DONE" only when the non-game goal is completely finished. For continuous games, keep playing until stopped by user.
"""
    }
}
