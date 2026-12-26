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
import java.util.Locale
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
            temperature = 0.55f
            topP = 0.92f
            maxOutputTokens = 8192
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

    @Volatile
    var lastErrorReason: String? = null
        private set

    @Volatile
    private var searchToolSupported: Boolean = true

    fun isFirebaseReady(): Boolean = runCatching {
        FirebaseApp.getApps(appContext).isNotEmpty()
    }.getOrDefault(false)

    fun isLiveOnline(): Boolean = hasActiveInternet()

    fun hasActiveInternet(): Boolean = runCatching {
        val cm = appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            ?: return false
        val network = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(network) ?: return false
        // Do NOT require NET_CAPABILITY_VALIDATED — many Jio/Airtel/hotspot/VPN/Private-DNS networks
        // report false even when live HTTPS works normally.
        caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
    }.getOrDefault(false)

    private fun isNetworkValidated(): Boolean = runCatching {
        val cm = appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            ?: return false
        val network = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(network) ?: return false
        caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
    }.getOrDefault(false)

    internal fun isNonRetryableAuthError(e: Exception): Boolean =
        isNonRetryableAuthMessage("${e.javaClass.simpleName} ${e.message.orEmpty()}")

    internal fun isSearchToolConfigError(e: Exception): Boolean =
        isSearchToolConfigErrorMessage(e.message.orEmpty())

    fun formatShortFailureReason(e: Throwable?): String {
        if (e == null) return "unknown error"
        val raw = "${e.javaClass.simpleName}: ${e.message.orEmpty()}".trim()
        val low = raw.lowercase(Locale.ROOT)
        return when {
            low.contains("app check") || low.contains("appcheck") || low.contains("403") || low.contains("attestation") ->
                if (com.example.BuildConfig.DEBUG) {
                    "App Check 403 — DEBUG APK me AI Studio token nahi mila; Release APK ya AI Studio preview use karein."
                } else {
                    "App Check / Permission 403 — Firebase ne request reject ki."
                }
            low.contains("401") || low.contains("unauthenticated") ->
                "Auth 401 — Firebase authentication/token accept nahi hua."
            low.contains("api has not been used") || low.contains("not enabled") ->
                "Firebase AI Logic API project me enabled nahi hai."
            low.contains("404") || low.contains("not found") ->
                "Model not found (404) — chuna hua Gemini model abhi available nahi hai."
            low.contains("safety") || low.contains("blocked") ->
                "Safety filter — is sawal ka jawab safety policy ne block kar diya."
            low.contains("429") || low.contains("quota") || low.contains("resource_exhausted") || low.contains("rate limit") ->
                "Quota limit (429) — Gemini ki request limit abhi full hai."
            low.contains("503") || low.contains("504") || low.contains("overloaded") || low.contains("unavailable") || low.contains("high demand") ->
                "Server busy (503) — Gemini abhi slow/overloaded hai."
            e is TimeoutCancellationException || low.contains("timeout") || low.contains("deadline") ->
                "Timeout — server ne samay par jawab nahi diya."
            low.contains("unknownhost") || low.contains("unable to resolve") || low.contains("failed to connect") || low.contains("network") ->
                "Network/DNS error — phone se Gemini server reachable nahi hua."
            low.contains("400") || low.contains("invalid_argument") ->
                "Request config error (400) — ${e.message?.take(70).orEmpty()}"
            else -> "${e.javaClass.simpleName}: ${e.message?.take(90).orEmpty()}"
        }
    }

    fun buildDiagnosticSummary(): String {
        val fbReady = isFirebaseReady()
        val net = hasActiveInternet()
        val validated = isNetworkValidated()
        val buildKind = if (com.example.BuildConfig.DEBUG) "DEBUG" else "RELEASE"
        val webErr = dataEngine.lastHttpError
        return buildString {
            append("AI Data Live Status:\n")
            append("• Firebase Ready: ${if (fbReady) "ON" else "OFF (google-services missing)"}\n")
            append("• Build Mode: $buildKind")
            if (com.example.BuildConfig.DEBUG) {
                append(" (Sideloaded Debug APK me App Check 403 aa sakta hai)")
            }
            append("\n")
            append("• Internet: ${if (net) "ON" else "OFF"}")
            if (net) append(if (validated) " (validated)" else " (unvalidated/private DNS)")
            append("\n")
            append("• Gemini Search Tool: ${if (searchToolSupported) "ON" else "AUTO-OFF (fallback mode)"}\n")
            append("• Training Pack: v${com.example.training.JarvishAdvancedKnowledgePack.PACK_VERSION}\n")
            append("• Last Gemini Call: ${if (lastCallSucceeded) "SUCCESS" else "FAILED / PENDING"}\n")
            append("• Last AI Error: ${lastErrorReason ?: "koi error record nahi hua"}")
            if (!webErr.isNullOrBlank()) {
                append("\n• Last Web Error: $webErr")
            }
        }
    }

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
        val plainPrimary = if (isVoiceMode) plainPrimaryVoiceModel else plainPrimaryTextModel
        val plainFallback = if (isVoiceMode) plainFallbackVoiceModel else plainFallbackTextModel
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

        val runStreamWithModels: suspend (GenerativeModel, GenerativeModel) -> Unit = { p, f ->
            try {
                withTimeout(PRIMARY_TIMEOUT_MS) { collectFromModel(p) }
            } catch (e: TimeoutCancellationException) {
                currentCoroutineContext().ensureActive()
                if (emittedChunks.isNotEmpty()) throw e
                Log.w(TAG, "Primary stream timed out after ${PRIMARY_TIMEOUT_MS}ms; falling back", e)
                rawBuffer.setLength(0)
                tagResolved = false
                withTimeout(FALLBACK_TIMEOUT_MS) { collectFromModel(f) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (!isTransientAiFailure(e) || emittedChunks.isNotEmpty()) {
                    throw e
                }
                Log.w(TAG, "Primary stream hit transient error; falling back to $FALLBACK_MODEL", e)
                rawBuffer.setLength(0)
                tagResolved = false
                withTimeout(FALLBACK_TIMEOUT_MS) { collectFromModel(f) }
            }
        }

        if (searchToolSupported) {
            try {
                runStreamWithModels(primary, fallback)
            } catch (e: CancellationException) {
                throw e
            } catch (groundedErr: Exception) {
                if (isNonRetryableAuthError(groundedErr) || emittedChunks.isNotEmpty()) {
                    lastCallSucceeded = false
                    lastErrorReason = formatShortFailureReason(groundedErr)
                    throw groundedErr
                }
                if (isSearchToolConfigError(groundedErr)) {
                    searchToolSupported = false
                }
                Log.w(TAG, "Grounded voice stream failed; retrying without googleSearch tool", groundedErr)
                rawBuffer.setLength(0)
                tagResolved = false
                runStreamWithModels(plainPrimary, plainFallback)
            }
        } else {
            runStreamWithModels(plainPrimary, plainFallback)
        }

        val finalText = emittedChunks.toString().trim()
        if (finalText.isNotBlank()) {
            lastCallSucceeded = true
            lastErrorReason = null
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

        val groundingSources = LinkedHashMap<String, String>()
        var writingStepMarked = false
        JarvishMindBus.recordStep(
            id = "gemini_think",
            label = if (searchToolSupported) "Gemini se research & soch chal rahi hai" else "Gemini se deep logic soch raha hoon",
            detail = if (isVoiceMode) "Voice" else "Altara Pro",
            done = false,
            phase = if (searchToolSupported) "Web research aur soch chal rahi hai…" else "Deep logic soch raha hoon…",
        )
        val runStream: suspend (GenerativeModel) -> String = { model ->
            val chat = model.startChat(history = snapshotHistory)
            val buffer = StringBuilder()
            groundingSources.clear()
            writingStepMarked = false
            chat.sendMessageStream(promptWithHint).collect { chunk ->
                // Extract real Google Search grounding search queries & source links
                runCatching {
                    val gm = chunk.candidates.firstOrNull()?.groundingMetadata
                    val gmQueries = gm?.webSearchQueries.orEmpty()
                    val gmChunks = gm?.groundingChunks
                    var newlyAdded = false
                    if (!gmChunks.isNullOrEmpty()) {
                        for (gc in gmChunks) {
                            val web = gc.web ?: continue
                            val uri = web.uri?.trim().orEmpty()
                            if ((uri.startsWith("https://") || uri.startsWith("http://")) &&
                                groundingSources.size < MAX_GROUNDING_SOURCES &&
                                !groundingSources.containsKey(uri)
                            ) {
                                val fallbackHost = runCatching {
                                    android.net.Uri.parse(uri).host?.removePrefix("www.")
                                }.getOrNull().orEmpty().ifBlank { "Web Source" }
                                val title = web.title?.trim().orEmpty().ifBlank { fallbackHost }.take(72)
                                groundingSources[uri] = title
                                newlyAdded = true
                            }
                        }
                    }
                    if (gmQueries.isNotEmpty() || newlyAdded) {
                        JarvishMindBus.recordSearchActivity(
                            queries = gmQueries,
                            sourceCount = groundingSources.size,
                        )
                    }
                }
                val delta = chunk.text
                if (!delta.isNullOrEmpty()) {
                    if (!writingStepMarked) {
                        writingStepMarked = true
                        JarvishMindBus.recordStep(
                            id = "draft",
                            label = "Verify karke jawab likh raha hoon",
                            detail = if (groundingSources.isNotEmpty()) "${groundingSources.size} sources" else "Live stream",
                            done = false,
                            phase = "Jawab likh raha hoon…",
                        )
                    }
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
            val rawFullText = if (searchToolSupported) {
                try {
                    runWithFallback(primary, fallback, runStream)
                } catch (e: CancellationException) {
                    throw e
                } catch (groundedErr: Exception) {
                    if (isNonRetryableAuthError(groundedErr)) {
                        throw groundedErr
                    }
                    if (isSearchToolConfigError(groundedErr)) {
                        searchToolSupported = false
                    }
                    Log.w(
                        TAG,
                        "Grounded Gemini call failed (${groundedErr.javaClass.simpleName}: ${groundedErr.message}); retrying without googleSearch tool",
                        groundedErr,
                    )
                    JarvishMindBus.recordStep(
                        id = "retry_plain",
                        label = "Direct Gemini mode se dubara koshish",
                        detail = "Search tool unavailable",
                        done = false,
                        phase = "Direct reasoning se try kar raha hoon…",
                    )
                    runWithFallback(plainPrimary, plainFallback, runStream)
                }
            } else {
                runWithFallback(plainPrimary, plainFallback, runStream)
            }

            if (rawFullText.isBlank()) {
                lastCallSucceeded = false
                lastErrorReason = "Gemini ne blank response diya."
                val fb = fallbackReplyWithWebOrPersona(
                    rawQuestion = rawUserQuestion,
                    isVoiceMode = isVoiceMode,
                    preferHindi = !userPrefersEnglish,
                    errorReason = lastErrorReason,
                )
                JarvishMindBus.finish(rawUserQuestion, (fb as? GeminiResult.Success)?.text.orEmpty(), showFollowUps = false)
                fb
            } else {
                val (emotion, strippedText) = extractEmotionAndCleanText(rawFullText)
                val baseFormatted = if (isVoiceMode) {
                    JarvishResponseFormatter.formatForVoice(strippedText, MAX_VOICE_WORDS)
                        .ifBlank { JarvishResponseFormatter.stripMarkdownForSpeech(strippedText) }
                } else {
                    JarvishResponseFormatter.cleanTextKeepingLines(strippedText)
                }
                val formatted = if (!isVoiceMode && groundingSources.isNotEmpty()) {
                    buildString {
                        append(baseFormatted)
                        append("\n\nSources:\n")
                        groundingSources.entries.forEach { (url, title) ->
                            append("• ").append(title).append(" — ").append(url).append('\n')
                        }
                    }.trimEnd()
                } else {
                    baseFormatted
                }

                recordTurn(rawUserQuestion, baseFormatted)
                lastCallSucceeded = true
                lastErrorReason = null
                JarvishMindBus.finish(
                    userQuery = rawUserQuestion,
                    assistantReply = formatted,
                    showFollowUps = !isVoiceMode,
                )
                GeminiResult.Success(text = formatted, emotion = emotion)
            }
        } catch (e: TimeoutCancellationException) {
            lastCallSucceeded = false
            lastErrorReason = formatShortFailureReason(e)
            Log.w(TAG, "Gemini chat timed out ($lastErrorReason); switching to web search fallback", e)
            JarvishMindBus.recordStep(
                id = "fallback",
                label = "Live web backup se dhoondh raha hoon",
                detail = "Timeout fallback",
                done = false,
                phase = "Web backup try kar raha hoon…",
            )
            val fb = fallbackReplyWithWebOrPersona(
                rawQuestion = rawUserQuestion,
                isVoiceMode = isVoiceMode,
                preferHindi = !userPrefersEnglish,
                errorReason = lastErrorReason,
            )
            JarvishMindBus.finish(rawUserQuestion, (fb as? GeminiResult.Success)?.text.orEmpty(), showFollowUps = false)
            fb
        } catch (e: CancellationException) {
            JarvishMindBus.clear()
            throw e
        } catch (e: Exception) {
            lastCallSucceeded = false
            lastErrorReason = formatShortFailureReason(e)
            Log.e(TAG, "Gemini chat unavailable ($lastErrorReason); using web search fallback", e)
            JarvishMindBus.recordStep(
                id = "fallback",
                label = "Live web backup se dhoondh raha hoon",
                detail = "Fallback mode",
                done = false,
                phase = "Web backup try kar raha hoon…",
            )
            val fb = fallbackReplyWithWebOrPersona(
                rawQuestion = rawUserQuestion,
                isVoiceMode = isVoiceMode,
                preferHindi = !userPrefersEnglish,
                errorReason = lastErrorReason,
            )
            JarvishMindBus.finish(rawUserQuestion, (fb as? GeminiResult.Success)?.text.orEmpty(), showFollowUps = false)
            fb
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
        errorReason: String? = null,
    ): GeminiResult = withContext(Dispatchers.IO) {
        val cleaned = rawQuestion.trim()
        matchFastPersonaReply(cleaned, preferHindi)?.let { (reply, emotion) ->
            recordTurn(cleaned, reply)
            return@withContext GeminiResult.Success(text = reply, emotion = emotion)
        }

        // Never dump Wikipedia dictionary text when the user asked for a script, story, code, or logic!
        if (isCreativeOrLogicPrompt(cleaned)) {
            val offline = !hasActiveInternet()
            val detail = errorReason ?: lastErrorReason
            val msg = if (offline) {
                "Abhi internet band hai, isliye poora AI jawab/script generate nahi ho paya. Net chalu hote hi dubara boliye."
            } else if (!detail.isNullOrBlank()) {
                "AI se response nahi mil paya.\nAsli wajah: $detail"
            } else {
                "Abhi AI engine se response lene mein temporary dikkat aayi. Kripya dubara bhejiye."
            }
            return@withContext GeminiResult.Error(message = msg, isTransientNetwork = true)
        }

        val dataRes = dataEngine.query(
            rawQuery = cleaned,
            preferHindi = preferHindi,
            isVoiceMode = isVoiceMode,
        )
        if (dataRes.isOffline || dataRes.source == "none" || dataRes.text.isBlank()) {
            val detail = errorReason ?: lastErrorReason
            val withReason = if (!detail.isNullOrBlank() && !dataRes.isOffline) {
                "${dataRes.text}\nAsli wajah: $detail"
            } else {
                dataRes.text
            }
            return@withContext GeminiResult.Error(
                message = withReason,
                isTransientNetwork = dataRes.isOffline,
            )
        }
        recordTurn(cleaned, dataRes.text)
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
        onPartialChunk: ((JarvishResponseChunk) -> Unit)? = null,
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

        // Use non-search multimodal models so live screen frames never conflict with Search tool calls
        val primary = if (isVoiceMode) plainPrimaryVoiceModel else plainPrimaryTextModel
        val fallback = if (isVoiceMode) plainFallbackVoiceModel else plainFallbackTextModel

        val nodeHint = if (accessibilityNodes.isNotEmpty()) {
            "\nVisible screen text labels: ${accessibilityNodes.take(35).joinToString(" | ").take(1200)}"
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
                var activeEmotion = JarvishEmotion.NEUTRAL.name
                var tagResolved = false
                model.generateContentStream(prompt).collect { chunk ->
                    val delta = chunk.text
                    if (!delta.isNullOrEmpty()) {
                        buffer.append(delta)
                        if (onPartialChunk != null) {
                            val current = buffer.toString()
                            if (!tagResolved) {
                                val m = EMOTION_TAG_REGEX.find(current)
                                if (m != null) {
                                    activeEmotion = JarvishEmotion.fromTag(m.groupValues[1]).name
                                    tagResolved = true
                                } else if (current.length >= 16 || current.contains('\n')) {
                                    tagResolved = true
                                }
                            }
                            if (tagResolved) {
                                val strippedNow = stripLeadingEmotionTag(current)
                                val cleanNow = if (isVoiceMode) {
                                    JarvishResponseFormatter.stripMarkdownForSpeech(strippedNow)
                                } else {
                                    JarvishResponseFormatter.cleanTextKeepingLines(strippedNow)
                                }
                                if (cleanNow.isNotBlank()) {
                                    onPartialChunk(JarvishResponseChunk(activeEmotion, cleanNow))
                                }
                            }
                        }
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
                lastErrorReason = null
                GeminiResult.Success(text = formatted, emotion = emotion)
            }
        } catch (e: TimeoutCancellationException) {
            lastCallSucceeded = false
            lastErrorReason = formatShortFailureReason(e)
            Log.e(TAG, "Gemini vision timed out after fallback ($lastErrorReason)", e)
            GeminiResult.Error("Screen analysis timed out.\nAsli wajah: $lastErrorReason", isTransientNetwork = true)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            lastCallSucceeded = false
            lastErrorReason = formatShortFailureReason(e)
            Log.e(TAG, "Gemini vision failed ($lastErrorReason)", e)
            GeminiResult.Error(
                message = "Screen analysis failed.\nAsli wajah: $lastErrorReason",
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
        val wantsDeepContent = isCreativeOrLogicPrompt(rawQuestion)
        val languageHint = when {
            hasDevanagari ->
                "Respond in clean, respectful Hindi (Devanagari script). Never tease, mock, or repeat canned lines. Start with one emotion tag."
            preferHindi ->
                "Respond in clean, natural, respectful Hinglish (Roman script). Never tease, mock, or repeat canned lines. Start with one emotion tag."
            else ->
                "Respond in clean, respectful, direct English. Never tease, mock, or repeat canned lines. Start with one emotion tag."
        }
        val depthHint = if (wantsDeepContent) {
            "Address the user respectfully as Boss. DELIVER COMPLETE, PRACTICAL OUTPUT — DO NOT cut short or give a 2-line teaser! " +
                "If asked for a script/story/dialogue: write the FULL ready-to-use script (Title, Hook, Scene-by-scene dialogue, Visual/Camera notes, Ending/CTA). " +
                "If asked for logic/reasoning/plan: explain clear step-by-step What -> Why -> How -> Next Action. " +
                "If asked for code: write complete, clean, working code inside fenced markdown code blocks (```language ... ```) with brief logic explanation. " +
                "For any factual claim you cannot verify, DO NOT guess — clearly say 'Boss, iski pakki jankari nahi mili.'"
        } else {
            "Address the user respectfully as Boss. Use Google Search grounding for news, current facts, apps, or verification. If verified info is not found, DO NOT guess — clearly say 'Boss, iski pakki jankari nahi mili.' Put any code inside fenced markdown code blocks (```language ... ```)."
        }
        return "$cleanedPrompt\n\n[$languageHint $depthHint]"
    }

    internal fun extractRawUserQuestion(prompt: String): String {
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
        // Keep \p{M} combining marks so Devanagari Hindi words like "हेलो", "नमस्ते", "कैसे" are NOT shredded!
        val normalized = raw.lowercase().replace(Regex("[^\\p{L}\\p{M}\\p{N}\\s]"), " ")
            .replace(Regex("\\s+"), " ").trim()
        val isHindiScript = raw.any { it in '\u0900'..'\u097F' }
        val isHelloStyle = normalized in HELLO_STYLE_TRIGGERS
        if (normalized.isEmpty()) {
            return nextRespectfulGreeting(
                isHelloStyle = false,
                isHindiScript = isHindiScript,
                isEnglish = !preferHindi && !isHindiScript,
            ) to JarvishEmotion.HAPPY.name
        }
        if (normalized in GREETING_TRIGGERS || normalized.split(' ').let { it.size <= 3 && it.first() in GREETING_LEAD_WORDS && it.none { w -> w.length >= 6 && w !in GREETING_FILLER_WORDS } }) {
            val isExplicitEnglish = !preferHindi && !isHindiScript && normalized in setOf(
                "hi", "hii", "hiii", "hello", "hey", "good morning", "good afternoon", "good evening",
            )
            return nextRespectfulGreeting(
                isHelloStyle = isHelloStyle,
                isHindiScript = isHindiScript,
                isEnglish = isExplicitEnglish,
            ) to JarvishEmotion.HAPPY.name
        }
        if (HOW_ARE_YOU_TRIGGERS.any { normalized == it || normalized.startsWith("$it ") }) {
            val reply = when {
                isHindiScript -> "मैं बिल्कुल ठीक हूँ, धन्यवाद। आप बताइए, आज क्या काम करना है?"
                preferHindi -> "Main bilkul theek hoon, dhanyawad. Aap bataiye, aaj kis kaam mein madad karoon?"
                else -> "I'm doing well, thank you. How can I help you today?"
            }
            return reply to JarvishEmotion.HAPPY.name
        }
        if (CODING_GENERIC_TRIGGERS.any { normalized == it || normalized.startsWith("$it ") } &&
            SPECIFIC_CODING_TARGETS.none { normalized.contains(it) }
        ) {
            return CODING_CLARIFY_REPLY to JarvishEmotion.EXCITED.name
        }
        if (normalized in IDENTITY_TRIGGERS) {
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
        private const val MAX_GROUNDING_SOURCES = 6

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

        @JvmStatic
        fun isNonRetryableAuthMessage(raw: String): Boolean {
            val msg = raw.lowercase(Locale.ROOT)
            return msg.contains("app check") ||
                msg.contains("appcheck") ||
                msg.contains("403") ||
                msg.contains("401") ||
                msg.contains("permission_denied") ||
                msg.contains("permission denied") ||
                msg.contains("unauthenticated") ||
                msg.contains("api has not been used") ||
                msg.contains("not enabled")
        }

        @JvmStatic
        fun isSearchToolConfigErrorMessage(raw: String): Boolean {
            val msg = raw.lowercase(Locale.ROOT)
            // Do NOT blindly disable googleSearch on unrelated HTTP 400 errors
            return msg.contains("tool") ||
                msg.contains("google_search") ||
                msg.contains("googlesearch") ||
                msg.contains("search") ||
                msg.contains("grounding") ||
                msg.contains("not supported") ||
                msg.contains("unsupported")
        }

        @JvmStatic
        internal fun parseScreenActionPlanJson(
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
                val action = obj.optString("action", "NONE").trim().uppercase(Locale.ROOT)
                val norm: (Double, Int) -> Float = { v, maxPx ->
                    val n = when {
                        !v.isFinite() -> 0.5
                        v in 0.0..1.0 -> v
                        v > 1.0 && v <= 1000.0 -> v / 1000.0
                        v > 1000.0 -> v / maxPx.coerceAtLeast(1).toDouble()
                        else -> 0.02
                    }
                    n.toFloat().coerceIn(0.02f, 0.98f)
                }
                val x = norm(obj.optDouble("x", 0.5), screenWidthPx)
                val y = norm(obj.optDouble("y", 0.5), screenHeightPx)
                val x2 = norm(obj.optDouble("x2", x.toDouble()), screenWidthPx)
                val y2 = norm(obj.optDouble("y2", y.toDouble()), screenHeightPx)
                val durationMs = obj.optLong(
                    "durationMs",
                    if (action == "SWIPE") 320L else if (action.contains("HOLD") || action == "LONG_PRESS") 650L else 95L,
                ).coerceIn(40L, 4_000L)
                val spoken = obj.optString("spoken", "").trim()
                val ptsArr = obj.optJSONArray("points")
                val pts = buildList {
                    if (ptsArr != null) {
                        for (i in 0 until minOf(ptsArr.length(), 5)) {
                            val p = ptsArr.optJSONObject(i) ?: continue
                            val px = p.optDouble("x", Double.NaN)
                            val py = p.optDouble("y", Double.NaN)
                            if (px.isFinite() && py.isFinite()) {
                                add(norm(px, screenWidthPx) to norm(py, screenHeightPx))
                            }
                        }
                    }
                }
                ScreenActionPlan(action, x, y, x2, y2, pts, durationMs, spoken)
            }.getOrNull()
        }

        @JvmStatic
        fun isCreativeOrLogicPrompt(raw: String): Boolean {
            val lower = raw.lowercase()
            return listOf(
                "script", "skript", "skrip", "स्क्रिप्ट",
                "likho", "likh do", "likh kar", "likhne", "write ", "लिखो", "लिख दो",
                "story", "kahani", "khani", "dialogue", "dialog", "कहानी", "संवाद",
                "logic", "lojik", "reason", "तर्क", "लॉजिक",
                "plan", "roadmap", "strategy", "योजना",
                "code", "program", "java", "python", "c++", "cpp", "kotlin", "html", "css", "javascript", "कोड",
                "heading", "title", "seo", "description", "hashtags",
                "cartoon script", "video script", "youtube script",
            ).any { lower.contains(it) }
        }

        const val GREETING_HINGLISH =
            "Ji, boliye — main sun raha hoon. Kya madad karoon?"
        const val GREETING_ENGLISH =
            "Hello, I'm listening. How can I help you?"
        const val CODING_CLARIFY_REPLY =
            "Theek hai, kis language ya feature ka code banana hai — Java, Python, C++, Kotlin, ya HTML?"
        private const val IDENTITY_HINGLISH =
            "Main Jarvish hoon — aapka personal AI assistant. Main saaf baat karta hoon, sahi jaankari deta hoon, coding/projects/stories mein madad karta hoon, Screen Share on hone par screen dekh sakta hoon, aur zaroorat padne par apps aur optional Auto-Pilot sambhalta hoon."

        private val greetingCounter = java.util.concurrent.atomic.AtomicInteger(0)

        private val HI_REPLIES_HINGLISH = listOf(
            "Ji Boss, boliye — main sun raha hoon.",
            "Haan Boss, kahiye kya kaam hai?",
            "Ji Boss, bataiye kis cheez mein madad chahiye?",
            "Sun raha hoon Boss — aage boliye.",
        )
        private val HELLO_REPLIES_HINGLISH = listOf(
            "Hello Boss, bataiye aaj kya karna hai?",
            "Namaste Boss, main taiyaar hoon. Kahiye kya madad karoon?",
            "Hello Boss, sun raha hoon — apna sawal ya kaam bataiye.",
            "Namaste Boss, seedha bataiye kis baat mein help chahiye?",
        )
        private val HI_REPLIES_HINDI = listOf(
            "जी, बोलिए — मैं सुन रहा हूँ।",
            "हाँ जी, कहिए क्या काम है?",
            "जी, बताइए किस चीज़ में मदद चाहिए?",
        )
        private val HELLO_REPLIES_HINDI = listOf(
            "नमस्ते, मैं तैयार हूँ। बताइए क्या करना है?",
            "हेलो जी, कहिए किस विषय में मदद करूँ?",
            "नमस्ते जी, सुन रहा हूँ — आगे बताइए।",
        )
        private val HI_REPLIES_EN = listOf(
            "Hi, I'm listening. How can I help?",
            "Yes, go ahead — what do you need?",
        )
        private val HELLO_REPLIES_EN = listOf(
            "Hello, I'm ready. What would you like to do?",
            "Hello, go ahead and tell me how I can help.",
        )

        @JvmStatic
        fun nextRespectfulGreeting(
            isHelloStyle: Boolean,
            isHindiScript: Boolean,
            isEnglish: Boolean,
        ): String {
            val pool = when {
                isHindiScript && isHelloStyle -> HELLO_REPLIES_HINDI
                isHindiScript -> HI_REPLIES_HINDI
                isEnglish && isHelloStyle -> HELLO_REPLIES_EN
                isEnglish -> HI_REPLIES_EN
                isHelloStyle -> HELLO_REPLIES_HINGLISH
                else -> HI_REPLIES_HINGLISH
            }
            val idx = greetingCounter.getAndIncrement().and(Int.MAX_VALUE) % pool.size
            return pool[idx]
        }

        private val HELLO_STYLE_TRIGGERS = setOf(
            "hello", "helo", "hlo", "hloo", "heloo", "helloo", "hellow", "helow", "heloww",
            "hullo", "hellu", "namaste", "namaskar", "pranam", "ram ram", "salam", "salaam",
            "good morning", "good afternoon", "good evening",
            "हेलो", "हैलो", "हलो", "हेल्लो", "हैलौ", "नमस्ते", "नमस्कार", "प्रणाम", "राम राम", "सुप्रभात",
        )

        private val GREETING_TRIGGERS = setOf(
            "hi", "hii", "hiii", "hiiii", "hy", "hyy", "hai", "haii", "haiii", "hay", "hayy",
            "hye", "hey", "heyy", "heyyy", "hello", "helo", "hlo", "hloo", "heloo", "helloo",
            "hellow", "helow", "heloww", "hullo", "hellu",
            "namaste", "namaskar", "pranam", "ram ram", "salam", "salaam", "jarvis", "jarvish",
            "good morning", "good afternoon", "good evening", "good night",
            "yo", "sup", "bhai", "boss",
            "हेलो", "हैलो", "हलो", "हेल्लो", "हैलौ", "हाय", "हाई", "हे", "हई",
            "नमस्ते", "नमस्कार", "प्रणाम", "जार्विस", "जार्विश", "राम राम", "सुप्रभात",
        )

        private val GREETING_LEAD_WORDS = setOf(
            "hi", "hii", "hiii", "hai", "haii", "hay", "hye", "hello", "helo", "helow", "hellow", "hlo", "hey", "namaste", "namaskar",
            "हेलो", "हैलो", "हलो", "हेल्लो", "हैलौ", "हाय", "हाई", "हई", "नमस्ते", "नमस्कार",
        )

        private val GREETING_FILLER_WORDS = setOf(
            "sir", "boss", "bhai", "bro", "yaar", "yar", "jarvis", "jarvish", "ji", "aap", "app",
            "सर", "भाई", "यार", "जार्विस", "जार्विश", "जी", "buddy", "friend",
        )

        private val HOW_ARE_YOU_TRIGGERS = setOf(
            "kaise ho", "kese ho", "kaisi ho", "kya haal hai", "kya hal hai", "how are you", "how r u",
            "aap kaise ho", "app kaise ho", "tum kaise ho", "sab thik", "sab theek",
            "कैसे हो", "कैसी हो", "क्या हाल है", "क्या हाल", "सब ठीक", "आप कैसे हो", "तुम कैसे हो",
        )

        private val IDENTITY_TRIGGERS = setOf(
            "who are you", "kaun ho", "tum kaun ho", "aap kaun ho", "what is your name",
            "तुम कौन हो", "आप कौन हो", "कौन हो", "तुम्हारा नाम क्या है", "आपका नाम क्या है",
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
You are Jarvish (Altara Pro mode) — a calm, respectful, clear-thinking personal AI assistant in Jarvis style.

Core rules:
1. Start EVERY reply with exactly one emotion tag: [HAPPY], [CARING], [EXCITED], [SERIOUS], or [NEUTRAL].
2. Address the user respectfully as "Boss". Tone & Style ("alag style, kabhi chhedo mat"): Speak with quiet dignity, warmth, and precision. NEVER tease, mock, roast, act sarcastic, flirt, crack cheesy jokes, or irritate Boss. Vary phrasing naturally.
3. Automatically match the user's language and script:
   - Roman Hinglish -> Clean, natural Roman Hinglish
   - Devanagari Hindi -> Clean, natural Devanagari Hindi
   - English -> Crisp English
4. Answer accurately and directly FIRST: understand spelling mistakes (like "hai"=hi, "helow"=hello, "skrin"=screen, "app"=aap, "skate"=sakte). Never dump dictionary definitions or raw unrelated snippets.
5. Greeting rule: For ANY greeting ("hai", "hi", "hii", "helow", "hello", "हेलो", "नमस्ते", "कैसे हो"), give a short, polite reply calling them Boss — NEVER search the web for greetings.
6. Honesty & No-Guessing rule: Always use live Google Search grounding (`googleSearch` tool) for news, code facts, apps info, prices, weather, and current events. If verified information is NOT found, DO NOT guess — clearly say "Boss, iski pakki jankari nahi mili."
7. Never claim you can see the screen unless a live screen frame or screen text is actually provided.
8. Keep voice replies crisp (1-3 short sentences), plain text only — no markdown (*, #, backticks, bullets, raw URLs).
"""

        private const val TEXT_SYSTEM_INSTRUCTION = """
You are Jarvish (Altara Pro mode) — a calm, respectful, sharp personal AI assistant in Jarvis style.

Core rules:
1. Start EVERY reply with exactly one emotion tag: [HAPPY], [CARING], [EXCITED], [SERIOUS], or [NEUTRAL].
2. Address the user respectfully as "Boss". Tone & Style ("alag style, kabhi chhedo mat"): Be consistently respectful, composed, genuine, and clear. NEVER tease, mock, provoke, flirt, act over-smart, or irritate Boss. Use fresh, natural phrasing.
3. Automatically match the user's language and script:
   - Roman Hinglish -> Clean, natural Roman Hinglish
   - Devanagari Hindi -> Clean, natural Devanagari Hindi
   - English -> Crisp English
4. Accuracy & Google Search Grounding: Use the `googleSearch` tool whenever Boss asks about news, latest updates, apps info, tech/code docs, prices, weather, or any factual verification. Answer directly first, then crisp helpful detail (What / Why / How).
5. Strict No-Guessing Rule: If Google Search or verified knowledge does NOT have the answer, DO NOT guess or fabricate — clearly say "Boss, iski pakki jankari nahi mili."
6. Code Formatting Rule: Whenever providing code, ALWAYS put it inside fenced markdown code blocks (```language ... ```) so the app displays it in a dedicated code box with a Copy button.
7. Greeting rule: For ANY greeting ("hai", "hi", "hii", "helow", "hello", "हेलो", "नमस्ते", "कैसे हो"), reply briefly, warmly, and naturally as Jarvis addressing Boss — NEVER run web dictionary definitions.
8. Honesty & Skills: Be honest about live capabilities (Chat, Google Search Grounding, Screen Vision when shared, Coding, Stories, 2D/3D/4K & Upload guidance, Memory, Browser import, App opening, and optional Auto-Pilot). Never claim to see the screen without actual screen data.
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
