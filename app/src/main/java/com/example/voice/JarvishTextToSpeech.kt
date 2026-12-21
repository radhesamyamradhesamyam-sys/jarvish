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
    private var voiceCallMode = false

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
        selectPreferredMaleVoice(Locale.forLanguageTag("en-IN"))
        tts?.setPitch(voicePitch)
        tts?.setSpeechRate(voiceSpeed)
        tts?.setAudioAttributes(buildSpeechAudioAttributes())
    }

    private fun buildSpeechAudioAttributes(): AudioAttributes {
        val usage = if (voiceCallMode) {
            AudioAttributes.USAGE_VOICE_COMMUNICATION
        } else {
            AudioAttributes.USAGE_ASSISTANT
        }
        return AudioAttributes.Builder()
            .setUsage(usage)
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
        val availableVoices = runCatching { engine.voices }.getOrNull().orEmpty()
        if (availableVoices.isEmpty()) return

        val targetLang = targetLocale.language.lowercase(Locale.ROOT)
        val candidates = availableVoices.filter { voice ->
            val name = voice.name.orEmpty().lowercase(Locale.ROOT)
            val isExplicitlyFemale = name.contains("female") || name.contains("-f-")
            !isExplicitlyFemale && isMaleVoiceName(name)
        }

        val chosen: Voice? =
            // 1. Exact locale + male hint (e.g. hi-IN / en-IN male)
            candidates.firstOrNull { voice ->
                voice.locale?.language?.equals(targetLang, ignoreCase = true) == true &&
                    voice.locale?.country?.equals(targetLocale.country, ignoreCase = true) == true
            }
                // 2. Same language + male hint
                ?: candidates.firstOrNull { voice ->
                    voice.locale?.language?.equals(targetLang, ignoreCase = true) == true
                }
                // 3. Any Indian/English male voice
                ?: candidates.firstOrNull { voice ->
                    val lang = voice.locale?.language.orEmpty().lowercase(Locale.ROOT)
                    lang == "en" || lang == "hi"
                }
                // 4. Any male voice available
                ?: candidates.firstOrNull()

        chosen?.let { voice ->
            runCatching { engine.voice = voice }
                .onFailure { err -> Log.w(TAG, "Unable to apply male voice=${voice.name}", err) }
        }
    }

    private fun isMaleVoiceName(lowerName: String): Boolean {
        return lowerName.contains("male") ||
            lowerName.contains("-m-") ||
            lowerName.contains("end") ||
            lowerName.contains("hie")
    }

    private fun attachUtteranceListener() {
        tts?.setOnUtteranceProgressListener(
            object : UtteranceProgressListener() {
                override fun onStart(utteranceId: String?) {
                    val id = utteranceId ?: return
                    mainHandler.post {
                        activeUtteranceId = id
                        listener?.onSpeechStart(id)
                    }
                }

                override fun onDone(utteranceId: String?) {
                    val id = utteranceId ?: return
                    mainHandler.post {
                        if (activeUtteranceId == id) activeUtteranceId = null
                        listener?.onSpeechDone(id)
                    }
                }

                @Deprecated("Deprecated in Java")
                override fun onError(utteranceId: String?) {
                    val id = utteranceId ?: "tts_error"
                    mainHandler.post {
                        if (activeUtteranceId == id) activeUtteranceId = null
                        listener?.onSpeechError(id)
                    }
                }

                override fun onError(utteranceId: String?, errorCode: Int) {
                    val id = utteranceId ?: "tts_error_$errorCode"
                    mainHandler.post {
                        if (activeUtteranceId == id) activeUtteranceId = null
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
        if (clip == JarvishSoundClip.WELCOME && hasPlayedWelcome && !utteranceId.startsWith("clip_welcome_internal_")) {
            mainHandler.post {
                onComplete?.invoke()
                listener?.onSpeechDone(utteranceId)
            }
            return
        }
        if (clip == JarvishSoundClip.READY && hasPlayedReady && !utteranceId.startsWith("clip_ready_task_")) {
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
                    onComplete?.invoke()
                    listener?.onSpeechDone(utteranceId)
                }
            }

            player.setOnErrorListener { mp, what, extra ->
                Log.e(TAG, "MediaPlayer error clip=${clip.name} what=$what extra=$extra")
                releaseMediaPlayer(mp)
                mainHandler.post {
                    if (activeUtteranceId == utteranceId) activeUtteranceId = null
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
                mainHandler.post { listener?.onSpeechStart(utteranceId) }
                runCatching {
                    mp.start()
                }.onFailure { err ->
                    Log.e(TAG, "MediaPlayer start failed for clip=${clip.name}", err)
                    releaseMediaPlayer(mp)
                    mainHandler.post {
                        if (activeUtteranceId == utteranceId) activeUtteranceId = null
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

    private fun resolveEmotionProsody(emotion: String): Pair<Float, Float> {
        val (pitchDelta, rateDelta) = when (emotion.trim().uppercase(Locale.ROOT)) {
            "EXCITED" -> 0.16f to 0.10f
            "HAPPY" -> 0.09f to 0.05f
            "CARING" -> -0.06f to -0.09f
            "SERIOUS" -> -0.08f to -0.03f
            else -> 0.0f to 0.0f
        }
        val effectivePitch = (voicePitch + pitchDelta).coerceIn(0.65f, 1.25f)
        val effectiveRate = (voiceSpeed + rateDelta).coerceIn(0.80f, 1.35f)
        return effectivePitch to effectiveRate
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
        val queueMode = if (queueAdd) TextToSpeech.QUEUE_ADD else TextToSpeech.QUEUE_FLUSH
        engine.speak(text, queueMode, params, utteranceId)
    }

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
        const val DEFAULT_PITCH = 0.78f
        const val DEFAULT_RATE = 0.98f

        @JvmField
        @Volatile
        var hasPlayedWelcome: Boolean = false

        @JvmField
        @Volatile
        var hasPlayedReady: Boolean = false
    }
}
