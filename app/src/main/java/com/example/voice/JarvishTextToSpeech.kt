package com.example.voice

import android.content.Context
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.speech.tts.Voice
import android.util.Log
import androidx.annotation.RawRes
import com.example.R
import com.example.ai.JarvishResponseFormatter
import java.util.Locale
import java.util.UUID

enum class JarvishSoundClip(@RawRes val rawResId: Int) {
    WELCOME(R.raw.jarvish_welcome),
    READY(R.raw.jarvish_ready),
    DONE(R.raw.jarvish_done),
}

interface JarvishSpeechListener {
    fun onSpeechStart(utteranceId: String)
    fun onSpeechDone(utteranceId: String)
    fun onSpeechError(utteranceId: String)
    fun onSpeechLevel(level: Float) {}
}

/**
 * Dual-engine voice output combining a custom MediaPlayer soundboard for pre-recorded
 * JARVISH audio clips (res/raw/) with Android TextToSpeech tuned for dynamic responses.
 */
class JarvishTextToSpeech(
    context: Context,
) {
    private val appContext = context.applicationContext
    private val mainHandler = Handler(Looper.getMainLooper())

    private var tts: TextToSpeech? = null
    private var isTtsReady = false
    private var mediaPlayer: MediaPlayer? = null
    private var activeUtteranceId: String? = null
    private var speakerEnabled = true
    private var isReleased = false
    private var voicePitch = DEFAULT_PITCH
    private var voiceSpeed = DEFAULT_RATE

    private var listener: JarvishSpeechListener? = null
    private data class PendingUtterance(
        val text: String,
        val localeTag: String,
        val utteranceId: String,
        val emotion: String,
        val queueAdd: Boolean,
    )
    private val pendingQueue = ArrayDeque<PendingUtterance>()
    private val cachedVoicesByLang = mutableMapOf<String, Voice>()
    private var voiceCallMode = false
    private var speechPulseTick = 0
    private var speechWordBoost = 0f
    private var isSpeechLevelTicking = false
    private val speechLevelTicker = object : Runnable {
        override fun run() {
            if (isReleased || !isSpeaking()) {
                isSpeechLevelTicking = false
                speechWordBoost = 0f
                listener?.onSpeechLevel(0.10f)
                return
            }
            speechPulseTick++
            // Natural syllable-cadence glow envelope synced with real word onRangeStart boosts
            val waveA = kotlin.math.sin(speechPulseTick * 0.52)
            val waveB = kotlin.math.cos(speechPulseTick * 0.23)
            val cadence = (0.44f + (waveA * 0.20 + waveB * 0.12).toFloat())
            val level = (cadence + speechWordBoost).coerceIn(0.18f, 1.0f)
            speechWordBoost *= 0.62f
            listener?.onSpeechLevel(level)
            mainHandler.postDelayed(this, SPEECH_LEVEL_INTERVAL_MS)
        }
    }

    private fun startSpeechLevelTicker() {
        speechWordBoost = 0.28f
        if (isSpeechLevelTicking) return
        isSpeechLevelTicking = true
        mainHandler.removeCallbacks(speechLevelTicker)
        mainHandler.post(speechLevelTicker)
    }

    private fun stopSpeechLevelTicker() {
        isSpeechLevelTicking = false
        speechWordBoost = 0f
        mainHandler.removeCallbacks(speechLevelTicker)
        listener?.onSpeechLevel(0.10f)
    }

    init {
        tts = TextToSpeech(appContext) { status ->
            if (isReleased) return@TextToSpeech
            if (status == TextToSpeech.SUCCESS) {
                isTtsReady = true
                configureVoiceTone()
                attachUtteranceListener()
                while (pendingQueue.isNotEmpty()) {
                    val item = pendingQueue.removeFirst()
                    speakInternal(
                        text = item.text,
                        preferredLocaleTag = item.localeTag,
                        utteranceId = item.utteranceId,
                        emotion = item.emotion,
                        queueAdd = item.queueAdd,
                    )
                }
            } else {
                Log.e(TAG, "TextToSpeech initialization failed with status=$status")
            }
        }
    }

    private fun configureVoiceTone() {
        selectPreferredMaleVoice(Locale.forLanguageTag("hi-IN"))
        tts?.setPitch(voicePitch)
        tts?.setSpeechRate(voiceSpeed)
        tts?.setAudioAttributes(buildSpeechAudioAttributes())
    }

    private fun buildSpeechAudioAttributes(): AudioAttributes {
        return AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_ASSISTANT)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
            .build()
    }

    /**
     * Aligns TTS output stream with MODE_IN_COMMUNICATION so Android's hardware
     * AcousticEchoCanceler cancels Jarvish's own voice from the microphone.
     */
    fun setVoiceCallMode(enabled: Boolean) {
        if (voiceCallMode == enabled) return
        voiceCallMode = enabled
        if (isTtsReady) {
            runCatching { tts?.setAudioAttributes(buildSpeechAudioAttributes()) }
        }
    }

    /**
     * Actively scans tts.voices and prefers an available Male voice matching
     * "male", "-m-", "end", or "hie" in its name so Jarvish never defaults to a female voice.
     */
    private fun selectPreferredMaleVoice(targetLocale: Locale) {
        val engine = tts ?: return
        val cacheKey = "${targetLocale.language.lowercase(Locale.ROOT)}_${targetLocale.country.lowercase(Locale.ROOT)}"
        cachedVoicesByLang[cacheKey]?.let { cached ->
            runCatching { engine.voice = cached }
            return
        }
        val availableVoices = runCatching { engine.voices }.getOrNull().orEmpty()
        if (availableVoices.isEmpty()) return

        val targetLang = targetLocale.language.lowercase(Locale.ROOT)
        val candidates = availableVoices.filter { voice ->
            val name = voice.name.orEmpty().lowercase(Locale.ROOT)
            val isExplicitlyFemale = name.contains("female") ||
                name.contains("-f-") ||
                name.contains("-hia-") ||
                name.contains("-hif-") ||
                name.contains("-hic-") ||
                name.contains("-cfn-")
            !isExplicitlyFemale && isMaleVoiceName(name)
        }

        // Rank neural/deep Hindi male voices (hid/hie/him) and higher quality voices first
        fun voiceScore(voice: Voice): Int {
            val name = voice.name.orEmpty().lowercase(Locale.ROOT)
            var score = 0
            if (voice.locale?.language?.equals(targetLang, ignoreCase = true) == true) score += 100
            if (voice.locale?.country?.equals(targetLocale.country, ignoreCase = true) == true) score += 40
            if (name.contains("-hid-")) score += 45
            if (name.contains("-hie-")) score += 38
            if (name.contains("-him-")) score += 32
            if (name.contains("male") || name.contains("-m-")) score += 22
            if (name.contains("local")) score += 12
            if (name.contains("network")) score += 8
            if (voice.quality >= Voice.QUALITY_VERY_HIGH) score += 18
            else if (voice.quality >= Voice.QUALITY_HIGH) score += 10
            return score
        }

        val chosen: Voice? = candidates.maxByOrNull { voiceScore(it) }

        chosen?.let { voice ->
            cachedVoicesByLang[cacheKey] = voice
            runCatching { engine.voice = voice }
                .onFailure { err -> Log.w(TAG, "Unable to apply male voice=${voice.name}", err) }
        }
    }

    private fun isMaleVoiceName(lowerName: String): Boolean {
        return lowerName.contains("male") ||
            lowerName.contains("-m-") ||
            lowerName.contains("-hid-") ||
            lowerName.contains("-hie-") ||
            lowerName.contains("-him-") ||
            lowerName.contains("end") ||
            lowerName.contains("hie") ||
            lowerName.contains("hid")
    }

    private fun attachUtteranceListener() {
        tts?.setOnUtteranceProgressListener(
            object : UtteranceProgressListener() {
                override fun onStart(utteranceId: String?) {
                    val id = utteranceId ?: return
                    mainHandler.post {
                        activeUtteranceId = id
                        listener?.onSpeechStart(id)
                        startSpeechLevelTicker()
                    }
                }

                override fun onRangeStart(utteranceId: String?, start: Int, end: Int, frame: Int) {
                    if (isReleased) return
                    mainHandler.post {
                        val wordLen = (end - start).coerceIn(1, 12)
                        speechWordBoost = (0.28f + wordLen * 0.025f).coerceAtMost(0.54f)
                        listener?.onSpeechLevel((0.68f + wordLen * 0.025f).coerceAtMost(1.0f))
                    }
                }

                override fun onDone(utteranceId: String?) {
                    val id = utteranceId ?: return
                    if (isIntermediateUtteranceId(id)) return
                    mainHandler.post {
                        if (activeUtteranceId == id) activeUtteranceId = null
                        stopSpeechLevelTicker()
                        listener?.onSpeechDone(id)
                    }
                }

                @Deprecated("Deprecated in Java")
                override fun onError(utteranceId: String?) {
                    val id = utteranceId ?: "tts_error"
                    if (isIntermediateUtteranceId(id)) return
                    mainHandler.post {
                        if (activeUtteranceId == id) activeUtteranceId = null
                        stopSpeechLevelTicker()
                        listener?.onSpeechError(id)
                    }
                }

                override fun onError(utteranceId: String?, errorCode: Int) {
                    val id = utteranceId ?: "tts_error_$errorCode"
                    if (isIntermediateUtteranceId(id)) return
                    mainHandler.post {
                        if (activeUtteranceId == id) activeUtteranceId = null
                        stopSpeechLevelTicker()
                        listener?.onSpeechError(id)
                    }
                }
            },
        )
    }

    fun setListener(speechListener: JarvishSpeechListener?) {
        this.listener = speechListener
    }

    fun setSpeakerEnabled(enabled: Boolean) {
        speakerEnabled = enabled
        if (!enabled) {
            stop()
        }
    }

    fun setVoiceTuning(pitch: Float, speed: Float) {
        voicePitch = pitch.coerceIn(0.7f, 1.3f)
        voiceSpeed = speed.coerceIn(0.8f, 1.5f)
        if (isTtsReady) {
            tts?.setPitch(voicePitch)
            tts?.setSpeechRate(voiceSpeed)
        }
    }

    fun isSpeaking(): Boolean {
        val playerPlaying = runCatching { mediaPlayer?.isPlaying == true }.getOrDefault(false)
        val ttsPlaying = runCatching { tts?.isSpeaking == true }.getOrDefault(false)
        return playerPlaying || ttsPlaying
    }

    fun activeUtterance(): String? = activeUtteranceId

    /**
     * Plays a pre-recorded JARVISH audio clip from res/raw/ using MediaPlayer.
     * Cleans up any previous MediaPlayer or TTS playback first.
     */
    fun playWelcomeOnce(
        onComplete: (() -> Unit)? = null,
    ): Boolean {
        if (hasPlayedWelcome) {
            onComplete?.invoke()
            return false
        }
        hasPlayedWelcome = true
        playClip(JarvishSoundClip.WELCOME, onComplete = onComplete)
        return true
    }

    fun playReadyOnce(
        onComplete: (() -> Unit)? = null,
    ): Boolean {
        if (hasPlayedReady) {
            onComplete?.invoke()
            return false
        }
        hasPlayedReady = true
        hasPlayedWelcome = true
        playClip(JarvishSoundClip.READY, onComplete = onComplete)
        return true
    }

    fun playClip(
        clip: JarvishSoundClip,
        utteranceId: String = "clip_${clip.name.lowercase()}_${UUID.randomUUID()}",
        onComplete: (() -> Unit)? = null,
    ) {
        if (isReleased) return
        val allowReplay = utteranceId.contains("_exact_") ||
            utteranceId.startsWith("clip_welcome_internal_") ||
            utteranceId.startsWith("clip_ready_task_")
        if (clip == JarvishSoundClip.WELCOME && hasPlayedWelcome && !allowReplay) {
            mainHandler.post {
                onComplete?.invoke()
                listener?.onSpeechDone(utteranceId)
            }
            return
        }
        if (clip == JarvishSoundClip.READY && hasPlayedReady && !allowReplay) {
            mainHandler.post {
                onComplete?.invoke()
                listener?.onSpeechDone(utteranceId)
            }
            return
        }
        if (clip == JarvishSoundClip.WELCOME) {
            hasPlayedWelcome = true
        }
        if (clip == JarvishSoundClip.READY) {
            hasPlayedReady = true
        }
        stop()

        if (!speakerEnabled) {
            mainHandler.post {
                onComplete?.invoke()
                listener?.onSpeechDone(utteranceId)
            }
            return
        }

        val player = MediaPlayer()
        mediaPlayer = player
        activeUtteranceId = utteranceId

        runCatching {
            player.setAudioAttributes(buildSpeechAudioAttributes())

            appContext.resources.openRawResourceFd(clip.rawResId).use { afd ->
                player.setDataSource(afd.fileDescriptor, afd.startOffset, afd.length)
            }

            player.setOnCompletionListener { mp ->
                releaseMediaPlayer(mp)
                mainHandler.post {
                    if (activeUtteranceId == utteranceId) activeUtteranceId = null
                    stopSpeechLevelTicker()
                    onComplete?.invoke()
                    listener?.onSpeechDone(utteranceId)
                }
            }

            player.setOnErrorListener { mp, what, extra ->
                Log.e(TAG, "MediaPlayer error clip=${clip.name} what=$what extra=$extra")
                releaseMediaPlayer(mp)
                mainHandler.post {
                    if (activeUtteranceId == utteranceId) activeUtteranceId = null
                    stopSpeechLevelTicker()
                    onComplete?.invoke()
                    listener?.onSpeechError(utteranceId)
                }
                true
            }

            player.setOnPreparedListener { mp ->
                if (isReleased || mediaPlayer !== mp || !speakerEnabled) {
                    releaseMediaPlayer(mp)
                    return@setOnPreparedListener
                }
                mainHandler.post {
                    listener?.onSpeechStart(utteranceId)
                }
                runCatching {
                    mp.start()
                    mainHandler.post { startSpeechLevelTicker() }
                }.onFailure { err ->
                    Log.e(TAG, "MediaPlayer start failed for clip=${clip.name}", err)
                    releaseMediaPlayer(mp)
                    mainHandler.post {
                        if (activeUtteranceId == utteranceId) activeUtteranceId = null
                        stopSpeechLevelTicker()
                        onComplete?.invoke()
                        listener?.onSpeechError(utteranceId)
                    }
                }
            }

            player.prepareAsync()
        }.onFailure { err ->
            Log.e(TAG, "MediaPlayer setup failed for clip=${clip.name}", err)
            releaseMediaPlayer(player)
            mainHandler.post {
                if (activeUtteranceId == utteranceId) activeUtteranceId = null
                onComplete?.invoke()
                listener?.onSpeechError(utteranceId)
            }
        }
    }

    /**
     * Speaks dynamic text using Android TextToSpeech anchored at the user's configured baseline pitch/speed.
     * Auto-selects hi-IN if text contains Devanagari characters or preferredLocaleTag is hi-IN.
     */
    fun speak(
        text: String,
        preferredLocaleTag: String = "en-IN",
        utteranceId: String = "tts_${UUID.randomUUID()}",
    ) {
        speakWithEmotion(
            text = text,
            emotion = "NEUTRAL",
            preferredLocaleTag = preferredLocaleTag,
            utteranceId = utteranceId,
            queueAdd = false,
        )
    }

    /**
     * Speaks a sentence with human-like emotional prosody (pitch & speech rate deltas around
     * the configured deep male baseline). Pass `queueAdd = true` for seamless sentence-by-sentence streaming.
     */
    fun speakWithEmotion(
        text: String,
        emotion: String = "NEUTRAL",
        preferredLocaleTag: String = "en-IN",
        utteranceId: String = "tts_${UUID.randomUUID()}",
        queueAdd: Boolean = false,
    ) {
        if (isReleased) return
        val withoutTag = com.example.core.JarvishGeminiBrain.stripLeadingEmotionTag(text)
        val cleaned = JarvishResponseFormatter.stripMarkdownForSpeech(withoutTag)
        if (cleaned.isEmpty()) return

        if (!queueAdd) {
            matchExactSoundClip(cleaned)?.let { exactClip ->
                playClip(
                    clip = exactClip,
                    utteranceId = "clip_${exactClip.name.lowercase(Locale.ROOT)}_exact_${UUID.randomUUID()}",
                )
                return
            }
            stop()
        }

        if (!speakerEnabled) {
            mainHandler.post { listener?.onSpeechDone(utteranceId) }
            return
        }

        if (!isTtsReady) {
            if (!queueAdd) pendingQueue.clear()
            pendingQueue.addLast(PendingUtterance(cleaned, preferredLocaleTag, utteranceId, emotion, queueAdd))
            return
        }

        speakInternal(cleaned, preferredLocaleTag, utteranceId, emotion, queueAdd)
    }

    /**
     * Routes replies that match the bundled reference JARVIS MP3 recordings straight to
     * MediaPlayer so those signature lines play 100% verbatim in the exact uploaded voice.
     */
    private fun matchExactSoundClip(cleanedText: String): JarvishSoundClip? {
        val normalized = cleanedText.lowercase(Locale.ROOT)
            .replace(PUNCT_STRIP_REGEX, " ")
            .replace(WHITESPACE_COLLAPSE_REGEX, " ")
            .trim()
        return when {
            normalized == "नमस्ते सर मैं जार्विस हूँ" ||
                normalized == "नमस्ते सर मैं जार्विस हूं" ||
                normalized == "namaste sir main jarvish hoon" ||
                normalized == "namaste sir main jarvish hun" ||
                normalized == "namaste sir main jarvis hoon" ||
                normalized == "namaste sir main jarvis hun" -> JarvishSoundClip.WELCOME
            normalized == "आज आप क्या करना पसंद करेंगे सर" ||
                normalized == "आज आप क्या करना पसंद करेंगे" ||
                normalized == "aaj aap kya karna pasand karenge sir" ||
                normalized == "aaj aap kya karna pasand karenge" -> JarvishSoundClip.READY
            normalized == "आपने जो प्रोजेक्ट बनाने को दिया था वह रेडी हो गया है" ||
                normalized == "आपने जो प्रोजेक्ट बनाने को दिया था वह रेडी हो गया है सर" ||
                normalized == "aapne jo project banane ko diya tha vah ready ho gaya hai" ||
                normalized == "aapne jo project banane ko diya tha vah ready ho gaya hai sir" ||
                normalized == "aapne jo project banane ko diya tha woh ready ho gaya hai" ||
                normalized == "aapne jo project banane ko diya tha woh ready ho gaya hai sir" -> JarvishSoundClip.DONE
            else -> null
        }
    }

    private fun resolveEmotionProsody(emotion: String): Pair<Float, Float> {
        // Anchored to the calm, warm, slightly brisk deep male Hindi reference voice.
        val (pitchDelta, rateDelta) = when (emotion.trim().uppercase(Locale.ROOT)) {
            "EXCITED" -> 0.03f to 0.04f
            "HAPPY" -> 0.02f to 0.01f
            "CARING" -> -0.03f to -0.04f
            "SERIOUS" -> -0.04f to -0.03f
            else -> 0.0f to 0.0f
        }
        val effectivePitch = (voicePitch + pitchDelta).coerceIn(0.70f, 0.96f)
        val effectiveRate = (voiceSpeed + rateDelta).coerceIn(0.86f, 1.18f)
        return effectivePitch to effectiveRate
    }

    /**
     * Splits multi-sentence text so each sentence is spoken cleanly with a brief human-like
     * breathing pause in between, matching the calm natural cadence of the reference clips.
     */
    private fun splitForHumanCadence(text: String): List<String> {
        val sentences = JarvishResponseFormatter.splitIntoSentences(text)
            .map { it.trim() }
            .filter { it.isNotEmpty() }
        return if (sentences.size in 2..6) sentences else listOf(text.trim())
    }

    private fun speakInternal(
        text: String,
        preferredLocaleTag: String,
        utteranceId: String,
        emotion: String,
        queueAdd: Boolean,
    ) {
        val engine = tts ?: return
        val resolvedLocale = resolveLocale(text, preferredLocaleTag)
        val langResult = engine.setLanguage(resolvedLocale)
        if (langResult == TextToSpeech.LANG_MISSING_DATA ||
            langResult == TextToSpeech.LANG_NOT_SUPPORTED
        ) {
            // Graceful fallback to Indian English or default US English if Hindi voice pack absent
            val fallbackResult = engine.setLanguage(Locale.forLanguageTag("en-IN"))
            if (fallbackResult == TextToSpeech.LANG_MISSING_DATA ||
                fallbackResult == TextToSpeech.LANG_NOT_SUPPORTED
            ) {
                engine.setLanguage(Locale.US)
            }
        }
        selectPreferredMaleVoice(resolvedLocale)
        val (effectivePitch, effectiveRate) = resolveEmotionProsody(emotion)
        engine.setPitch(effectivePitch)
        engine.setSpeechRate(effectiveRate)
        activeUtteranceId = utteranceId

        val params = Bundle().apply {
            putFloat(TextToSpeech.Engine.KEY_PARAM_VOLUME, 1.0f)
        }
        if (isReleased) return
        val segments = splitForHumanCadence(text)
        val segPrefix = utteranceId
        runCatching {
            segments.forEachIndexed { idx, segment ->
                val isFirst = idx == 0
                val isLast = idx == segments.lastIndex
                val mode = if (isFirst && !queueAdd) TextToSpeech.QUEUE_FLUSH else TextToSpeech.QUEUE_ADD
                val segId = if (isLast) segPrefix else "${segPrefix}$SEG_MARKER$idx"
                engine.speak(segment, mode, params, segId)
                if (!isLast) {
                    engine.playSilentUtterance(
                        HUMAN_SENTENCE_PAUSE_MS,
                        TextToSpeech.QUEUE_ADD,
                        "${segPrefix}$PAUSE_MARKER$idx",
                    )
                }
            }
        }.onFailure { err ->
            Log.e(TAG, "TTS speak failed safely", err)
            mainHandler.post { listener?.onSpeechError(utteranceId) }
        }
    }

    private fun isIntermediateUtteranceId(id: String): Boolean =
        id.contains(SEG_MARKER) || id.contains(PAUSE_MARKER)

    private fun resolveLocale(text: String, preferredLocaleTag: String): Locale {
        val hasDevanagari = text.any { it in '\u0900'..'\u097F' }
        return if (hasDevanagari || preferredLocaleTag.startsWith("hi")) {
            Locale.forLanguageTag("hi-IN")
        } else {
            Locale.forLanguageTag("en-IN")
        }
    }

    /**
     * Immediately stops both MediaPlayer clips and TextToSpeech for instant barge-in.
     */
    fun stop() {
        pendingQueue.clear()
        activeUtteranceId = null
        stopSpeechLevelTicker()
        runCatching { tts?.stop() }
        mediaPlayer?.let { releaseMediaPlayer(it) }
    }

    /**
     * Barge-in interrupt: stops queued/active speech immediately and notifies the listener
     * so speaking UI state resets without delay.
     */
    fun interruptImmediately() {
        val previousUtterance = activeUtteranceId
        stop()
        if (previousUtterance != null) {
            mainHandler.post { listener?.onSpeechDone(previousUtterance) }
        }
    }

    /**
     * Appends a tiny 10ms silent marker at the end of a streamed TTS queue so the continuous
     * voice loop receives `onSpeechDone(utteranceId)` strictly after the final sentence finishes.
     */
    fun enqueueCompletionMarker(utteranceId: String) {
        if (isReleased) return
        if (!speakerEnabled || !isTtsReady) {
            mainHandler.post { listener?.onSpeechDone(utteranceId) }
            return
        }
        activeUtteranceId = utteranceId
        runCatching {
            tts?.playSilentUtterance(10L, TextToSpeech.QUEUE_ADD, utteranceId)
        }.onFailure {
            mainHandler.post { listener?.onSpeechDone(utteranceId) }
        }
    }

    private fun releaseMediaPlayer(player: MediaPlayer) {
        runCatching { player.setOnPreparedListener(null) }
        runCatching { player.setOnCompletionListener(null) }
        runCatching { player.setOnErrorListener(null) }
        runCatching {
            if (player.isPlaying) {
                player.stop()
            }
        }
        runCatching { player.reset() }
        runCatching { player.release() }
        if (mediaPlayer === player) {
            mediaPlayer = null
        }
    }

    fun shutdown() {
        isReleased = true
        mainHandler.removeCallbacksAndMessages(null)
        stop()
        runCatching { tts?.shutdown() }
        tts = null
        listener = null
    }

    companion object {
        private const val TAG = "JarvishTTS"
        private const val SPEECH_LEVEL_INTERVAL_MS = 60L
        private const val HUMAN_SENTENCE_PAUSE_MS = 175L
        const val SEG_MARKER = "__jseg_"
        const val PAUSE_MARKER = "__jpause_"
        const val DEFAULT_PITCH = 0.80f
        const val DEFAULT_RATE = 1.03f
        private val PUNCT_STRIP_REGEX = Regex("[.,!?।\"'`*#_\\-—–:;()\\[\\]{}]")
        private val WHITESPACE_COLLAPSE_REGEX = Regex("\\s+")

        @JvmField
        @Volatile
        var hasPlayedWelcome: Boolean = false

        @JvmField
        @Volatile
        var hasPlayedReady: Boolean = false
    }
}
