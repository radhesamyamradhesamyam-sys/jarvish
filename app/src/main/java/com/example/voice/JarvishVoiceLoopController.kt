package com.example.voice

import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.util.Log
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

interface VoiceLoopCallbacks {
    fun onListeningStarted()
    fun onRmsLevelChanged(level: Float)
    fun onPartialTranscript(text: String)
    fun onFinalTranscript(text: String)
    fun onSpeakingStarted(utteranceId: String)
    fun onSpeakingFinished(utteranceId: String)
    fun onError(errorMessage: String?)
    fun onIdle()
}

/**
 * Popup-free continuous Speech-to-Speech loop controller.
 * Uses SpeechRecognizer directly (never launches a system dialog popup),
 * supports hi-IN and en-IN, automatically restarts listening 300ms after
 * TTS completes (onDone), and enables instant barge-in when the user taps the orb.
 */
class JarvishVoiceLoopController(
    context: Context,
    private val tts: JarvishTextToSpeech,
    private val callbacks: VoiceLoopCallbacks,
) {
    private val appContext = context.applicationContext
    private val mainHandler = Handler(Looper.getMainLooper())
    private val audioManager: AudioManager? =
        appContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
    private val callAudio = JarvishVoiceCallAudio(appContext)

    private var speechRecognizer: SpeechRecognizer? = null
    private val audioEnergyMonitor = UshaAudioEnergyMonitor()
    private val bgExecutor = Executors.newSingleThreadExecutor()
    private val recognitionAvailableCache = AtomicBoolean(true)
    private var isLoopActive = false
    private var autoListenLoopEnabled = true
    private var isMuted = false
    private var isSingleDictationMode = false
    private var currentLanguageTag = "hi-IN"
    private var isDestroyed = false

    // Beep suppression state for STREAM_NOTIFICATION and STREAM_SYSTEM
    private var beepStreamsMuted = false
    private var savedNotifVolume = -1
    private var savedSystemVolume = -1
    private var notifWasMuted = false
    private var systemWasMuted = false

    private val restoreBeepRunnable = Runnable { restoreSystemBeepStreams() }

    private val restartListeningRunnable = Runnable {
        if (!isDestroyed && isLoopActive && !isMuted && !tts.isSpeaking()) {
            startSpeechRecognizerInternal()
        }
    }

    init {
        tts.setListener(
            object : JarvishSpeechListener {
                override fun onSpeechStart(utteranceId: String) {
                    if (isDestroyed) return
                    mainHandler.removeCallbacks(restartListeningRunnable)
                    stopSpeechRecognizerOnly()
                    callbacks.onSpeakingStarted(utteranceId)
                    // True full-duplex barge-in: monitor mic with hardware AEC + NoiseSuppressor
                    // so real user speech stops TTS immediately without self-listening.
                    if (isLoopActive && !isMuted) {
                        callAudio.startBargeInMonitor(
                            onAmplitudeChanged = { amp ->
                                if (!isDestroyed) callbacks.onRmsLevelChanged((amp * 0.85f).coerceIn(0.12f, 1f))
                            },
                            onSpeechInterrupt = {
                                if (!isDestroyed && isLoopActive && !isMuted) {
                                    Log.i(TAG, "Barge-in speech detected — stopping TTS & capturing user")
                                    bargeInAndListen()
                                }
                            },
                        )
                    }
                }

                override fun onSpeechDone(utteranceId: String) {
                    if (isDestroyed) return
                    callAudio.stopBargeInMonitor()
                    callbacks.onSpeakingFinished(utteranceId)
                    if (isLoopActive && autoListenLoopEnabled && !isMuted) {
                        scheduleRestartListening()
                    } else {
                        callbacks.onIdle()
                    }
                }

                override fun onSpeechError(utteranceId: String) {
                    if (isDestroyed) return
                    callAudio.stopBargeInMonitor()
                    callbacks.onSpeakingFinished(utteranceId)
                    if (isLoopActive && autoListenLoopEnabled && !isMuted) {
                        scheduleRestartListening()
                    } else {
                        callbacks.onIdle()
                    }
                }
            },
        )
        // Warm up SpeechRecognizer availability off the Main UI thread to avoid PackageManager IPC jank.
        bgExecutor.execute {
            if (!isDestroyed) {
                recognitionAvailableCache.set(
                    runCatching { SpeechRecognizer.isRecognitionAvailable(appContext) }.getOrDefault(false),
                )
            }
        }
    }

    fun isRecognitionAvailable(): Boolean = recognitionAvailableCache.get()

    fun setLanguageTag(localeTag: String) {
        currentLanguageTag = if (localeTag.startsWith("hi")) "hi-IN" else "en-IN"
    }

    fun setAutoListenLoopEnabled(enabled: Boolean) {
        autoListenLoopEnabled = enabled
        if (!enabled) {
            mainHandler.removeCallbacks(restartListeningRunnable)
        }
    }

    fun setMuted(muted: Boolean) {
        isMuted = muted
        if (muted) {
            mainHandler.removeCallbacks(restartListeningRunnable)
            stopSpeechRecognizerOnly()
            if (!tts.isSpeaking()) callbacks.onIdle()
        } else if (isLoopActive && autoListenLoopEnabled && !tts.isSpeaking()) {
            scheduleRestartListening(delayMs = 150L)
        }
    }

    /**
     * Starts a hands-free continuous Live session.
     * Plays the pre-recorded JARVISH welcome clip first, then automatically
     * begins popup-free SpeechRecognizer listening 300ms after playback ends.
     */
    fun startLiveSession(
        languageTag: String,
        playWelcomeClip: Boolean = false,
    ) {
        if (isDestroyed) return
        setLanguageTag(languageTag)
        isLoopActive = true
        isSingleDictationMode = false
        mainHandler.removeCallbacks(restartListeningRunnable)
        // Enter zero-noise full-duplex HD voice call audio mode (AEC + NS + silence chimes)
        tts.setVoiceCallMode(true)
        callAudio.enterCallMode()

        if (playWelcomeClip) {
            tts.playWelcomeOnce()
        } else if (!isMuted) {
            startSpeechRecognizerInternal()
        } else {
            callbacks.onIdle()
        }
    }

    /**
     * Starts a single popup-free dictation capture for the bottom input pill bar.
     */
    fun startSingleDictation(languageTag: String) {
        if (isDestroyed) return
        setLanguageTag(languageTag)
        isLoopActive = false
        isSingleDictationMode = true
        mainHandler.removeCallbacks(restartListeningRunnable)
        tts.stop()
        startSpeechRecognizerInternal()
    }

    /**
     * Instant barge-in: if JARVISH is speaking (TTS or soundboard MP3), stop immediately
     * and open the microphone with zero popup dialog.
     */
    fun bargeInAndListen() {
        if (isDestroyed) return
        mainHandler.removeCallbacks(restartListeningRunnable)
        callAudio.stopBargeInMonitor()
        tts.stop()
        tts.setVoiceCallMode(true)
        callAudio.enterCallMode()
        if (isLoopActive && !isMuted) {
            startSpeechRecognizerInternal()
        } else if (!isMuted) {
            isLoopActive = true
            isSingleDictationMode = false
            startSpeechRecognizerInternal()
        }
    }

    /**
     * Speaks a dynamic reply inside the active Live loop (or on demand in Silent chat mode).
     */
    fun speakReply(text: String, localeTag: String = currentLanguageTag, utteranceId: String? = null) {
        if (isDestroyed) return
        mainHandler.removeCallbacks(restartListeningRunnable)
        stopSpeechRecognizerOnly()
        if (utteranceId != null) {
            tts.speak(text, localeTag, utteranceId)
        } else {
            tts.speak(text, localeTag)
        }
    }

    fun playDoneClip() {
        if (isDestroyed) return
        mainHandler.removeCallbacks(restartListeningRunnable)
        stopSpeechRecognizerOnly()
        tts.playClip(JarvishSoundClip.DONE)
    }

    fun playReadyClip() {
        if (isDestroyed) return
        mainHandler.removeCallbacks(restartListeningRunnable)
        stopSpeechRecognizerOnly()
        tts.playClip(JarvishSoundClip.READY)
    }

    fun stopSpeakingOnly() {
        tts.stop()
    }

    fun stopLoop() {
        isLoopActive = false
        isSingleDictationMode = false
        mainHandler.removeCallbacks(restartListeningRunnable)
        callAudio.stopBargeInMonitor()
        stopSpeechRecognizerOnly()
        tts.stop()
        tts.setVoiceCallMode(false)
        callAudio.exitCallMode()
        callbacks.onIdle()
    }

    fun stopSingleDictation() {
        isSingleDictationMode = false
        mainHandler.removeCallbacks(restartListeningRunnable)
        stopSpeechRecognizerOnly()
        callbacks.onIdle()
    }

    private fun scheduleRestartListening(delayMs: Long = AUTO_RESTART_DELAY_MS) {
        mainHandler.removeCallbacks(restartListeningRunnable)
        mainHandler.postDelayed(restartListeningRunnable, delayMs)
    }

    private fun startSpeechRecognizerInternal() {
        if (isDestroyed) return
        if (!isRecognitionAvailable()) {
            callbacks.onError("Speech recognition is not available on this device.")
            return
        }
        callAudio.stopBargeInMonitor()
        stopSpeechRecognizerOnly()

        val recognizer = SpeechRecognizer.createSpeechRecognizer(appContext)
        recognizer.setRecognitionListener(
            object : RecognitionListener {
                override fun onReadyForSpeech(params: Bundle?) {
                    // Restore notification/system streams shortly after start chime window passes
                    scheduleRestoreBeepStreams(delayMs = 180L)
                    callbacks.onListeningStarted()
                }

                override fun onBeginningOfSpeech() = Unit

                override fun onRmsChanged(rmsdB: Float) {
                    val nativeEnergy = audioEnergyMonitor.processRmsDb(rmsdB)
                    callbacks.onRmsLevelChanged(nativeEnergy)
                }

                override fun onBufferReceived(buffer: ByteArray?) = Unit

                override fun onEndOfSpeech() {
                    callbacks.onRmsLevelChanged(0f)
                }

                override fun onError(error: Int) {
                    restoreSystemBeepStreams()
                    callbacks.onRmsLevelChanged(0f)
                    if (isDestroyed) return
                    val isNoMatchOrTimeout = error == SpeechRecognizer.ERROR_NO_MATCH ||
                        error == SpeechRecognizer.ERROR_SPEECH_TIMEOUT

                    if (isLoopActive && autoListenLoopEnabled && !isMuted && isNoMatchOrTimeout) {
                        // Silently re-arm listening in continuous hands-free mode
                        scheduleRestartListening(delayMs = AUTO_RESTART_DELAY_MS)
                        return
                    }

                    if (isSingleDictationMode) {
                        isSingleDictationMode = false
                        callbacks.onIdle()
                        return
                    }

                    if (isLoopActive && autoListenLoopEnabled && !isMuted) {
                        callbacks.onError(null)
                        scheduleRestartListening(delayMs = 600L)
                    } else {
                        callbacks.onIdle()
                    }
                }

                override fun onResults(results: Bundle?) {
                    callbacks.onRmsLevelChanged(0f)
                    val recognized = results
                        ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                        ?.firstOrNull()
                        ?.trim()
                        .orEmpty()

                    if (recognized.isNotEmpty()) {
                        isSingleDictationMode = false
                        callbacks.onFinalTranscript(recognized)
                    } else if (isLoopActive && autoListenLoopEnabled && !isMuted) {
                        scheduleRestartListening()
                    } else {
                        isSingleDictationMode = false
                        callbacks.onIdle()
                    }
                }

                override fun onPartialResults(partialResults: Bundle?) {
                    val partial = partialResults
                        ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                        ?.firstOrNull()
                        ?.trim()
                        .orEmpty()
                    if (partial.isNotEmpty()) {
                        callbacks.onPartialTranscript(partial)
                    }
                }

                override fun onEvent(eventType: Int, params: Bundle?) = Unit
            },
        )

        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, currentLanguageTag)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, currentLanguageTag)
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
        }

        speechRecognizer = recognizer
        // Silence the repeating "tdin-tdin" Android SpeechRecognizer listening chime
        muteSystemBeepStreams()
        runCatching {
            recognizer.startListening(intent)
        }.onFailure { err ->
            Log.e(TAG, "Failed to start popup-free SpeechRecognizer", err)
            restoreSystemBeepStreams()
            stopSpeechRecognizerOnly()
            callbacks.onError("Unable to start microphone listener.")
        }
    }

    private fun muteSystemBeepStreams() {
        mainHandler.removeCallbacks(restoreBeepRunnable)
        val am = audioManager ?: return
        if (beepStreamsMuted) return
        beepStreamsMuted = true
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                notifWasMuted = am.isStreamMute(AudioManager.STREAM_NOTIFICATION)
                systemWasMuted = am.isStreamMute(AudioManager.STREAM_SYSTEM)
                if (!notifWasMuted) {
                    am.adjustStreamVolume(AudioManager.STREAM_NOTIFICATION, AudioManager.ADJUST_MUTE, 0)
                }
                if (!systemWasMuted) {
                    am.adjustStreamVolume(AudioManager.STREAM_SYSTEM, AudioManager.ADJUST_MUTE, 0)
                }
            } else {
                savedNotifVolume = am.getStreamVolume(AudioManager.STREAM_NOTIFICATION)
                savedSystemVolume = am.getStreamVolume(AudioManager.STREAM_SYSTEM)
                am.setStreamVolume(AudioManager.STREAM_NOTIFICATION, 0, 0)
                am.setStreamVolume(AudioManager.STREAM_SYSTEM, 0, 0)
            }
        }
    }

    private fun scheduleRestoreBeepStreams(delayMs: Long) {
        mainHandler.removeCallbacks(restoreBeepRunnable)
        mainHandler.postDelayed(restoreBeepRunnable, delayMs)
    }

    private fun restoreSystemBeepStreams() {
        mainHandler.removeCallbacks(restoreBeepRunnable)
        val am = audioManager ?: return
        if (!beepStreamsMuted) return
        beepStreamsMuted = false
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                if (!notifWasMuted) {
                    am.adjustStreamVolume(AudioManager.STREAM_NOTIFICATION, AudioManager.ADJUST_UNMUTE, 0)
                }
                if (!systemWasMuted) {
                    am.adjustStreamVolume(AudioManager.STREAM_SYSTEM, AudioManager.ADJUST_UNMUTE, 0)
                }
            } else {
                if (savedNotifVolume >= 0) {
                    am.setStreamVolume(AudioManager.STREAM_NOTIFICATION, savedNotifVolume, 0)
                }
                if (savedSystemVolume >= 0) {
                    am.setStreamVolume(AudioManager.STREAM_SYSTEM, savedSystemVolume, 0)
                }
            }
        }
        savedNotifVolume = -1
        savedSystemVolume = -1
    }

    private fun stopSpeechRecognizerOnly() {
        speechRecognizer?.let { recognizer ->
            runCatching { recognizer.stopListening() }
            runCatching { recognizer.cancel() }
            runCatching { recognizer.destroy() }
        }
        speechRecognizer = null
        restoreSystemBeepStreams()
    }

    /**
     * Full lifecycle cleanup — invoke from Activity.onDestroy() so the microphone,
     * MediaPlayer, and TextToSpeech never leak or freeze.
     */
    fun destroy() {
        isDestroyed = true
        isLoopActive = false
        isSingleDictationMode = false
        mainHandler.removeCallbacksAndMessages(null)
        bgExecutor.shutdownNow()
        stopSpeechRecognizerOnly()
        restoreSystemBeepStreams()
        tts.setVoiceCallMode(false)
        callAudio.release()
        tts.shutdown()
    }

    companion object {
        private const val TAG = "JarvishVoiceLoop"
        const val AUTO_RESTART_DELAY_MS = 300L
    }
}
