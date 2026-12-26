package com.example.voice

import android.content.Context
import android.content.Intent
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
    fun onVoiceBargeIn() {}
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
    private val callManager = JarvishVoiceCallManager(appContext)

    private var speechRecognizer: SpeechRecognizer? = null
    private val micOwnerId = "voice_loop_${System.identityHashCode(this)}"
    private val audioEnergyMonitor = UshaAudioEnergyMonitor()
    private val bgExecutor = Executors.newSingleThreadExecutor()
    private val recognitionAvailableCache = AtomicBoolean(true)
    private var isLoopActive = false
    private var autoListenLoopEnabled = true
    private var isMuted = false
    private var isSingleDictationMode = false
    private var currentLanguageTag = "hi-IN"
    private var isDestroyed = false
    private var yieldedToAnotherOwner = false
    private var consecutiveSilentRetries = 0
    private var consecutiveBusyRetries = 0
    private var pendingRecreateRunnable: Runnable? = null
    private var allowBargeInForCurrentTurn = false
    private var bargeInInProgress = false
    private var isTurnSpeakingActive = false

    private val restartListeningRunnable = Runnable {
        if (!isDestroyed && !yieldedToAnotherOwner && isLoopActive && !isMuted && !tts.isSpeaking()) {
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
                    com.example.floating.JarvishInstantOrbService.liveModeState.value = "SPEAKING"
                    callbacks.onSpeakingStarted(utteranceId)
                    startBargeInMonitorIfEligible(assumeSpeaking = true)
                }

                override fun onSpeechLevel(level: Float) {
                    if (isDestroyed) return
                    val normalized = level.coerceIn(0.10f, 1.0f)
                    com.example.floating.JarvishInstantOrbService.liveAmplitude.floatValue = normalized
                    com.example.services.JarvishServiceBridge.setVoiceAmplitude(normalized)
                    callbacks.onRmsLevelChanged(normalized)
                }

                override fun onSpeechDone(utteranceId: String) {
                    if (isDestroyed) return
                    if (isIgnoredInternalUtterance(utteranceId)) {
                        // Keep barge-in monitor armed during tiny gaps between streamed sentences!
                        if (isTurnSpeakingActive && !bargeInInProgress) {
                            startBargeInMonitorIfEligible(assumeSpeaking = true)
                        }
                        return
                    }
                    isTurnSpeakingActive = false
                    callManager.stopBargeInMonitor()
                    if (bargeInInProgress) {
                        // Already transitioning immediately into SpeechRecognizer from live barge-in
                        bargeInInProgress = false
                        callbacks.onSpeakingFinished(utteranceId)
                        return
                    }
                    com.example.floating.JarvishInstantOrbService.liveAmplitude.floatValue = 0.10f
                    callbacks.onSpeakingFinished(utteranceId)
                    if (!yieldedToAnotherOwner && isLoopActive && autoListenLoopEnabled && !isMuted) {
                        com.example.floating.JarvishInstantOrbService.liveModeState.value = "LISTENING"
                        scheduleRestartListening(delayMs = AUTO_RESTART_DELAY_MS)
                    } else {
                        allowBargeInForCurrentTurn = false
                        com.example.floating.JarvishInstantOrbService.liveModeState.value = "IDLE"
                        callbacks.onIdle()
                    }
                }

                override fun onSpeechError(utteranceId: String) {
                    if (isDestroyed) return
                    if (isIgnoredInternalUtterance(utteranceId)) return
                    isTurnSpeakingActive = false
                    callManager.stopBargeInMonitor()
                    if (bargeInInProgress) {
                        bargeInInProgress = false
                        callbacks.onSpeakingFinished(utteranceId)
                        return
                    }
                    com.example.floating.JarvishInstantOrbService.liveAmplitude.floatValue = 0.10f
                    callbacks.onSpeakingFinished(utteranceId)
                    if (!yieldedToAnotherOwner && isLoopActive && autoListenLoopEnabled && !isMuted) {
                        com.example.floating.JarvishInstantOrbService.liveModeState.value = "LISTENING"
                        scheduleRestartListening(delayMs = AUTO_RESTART_DELAY_MS)
                    } else {
                        allowBargeInForCurrentTurn = false
                        com.example.floating.JarvishInstantOrbService.liveModeState.value = "IDLE"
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
        val wasMuted = isMuted
        isMuted = muted
        if (muted) {
            bargeInInProgress = false
            mainHandler.removeCallbacks(restartListeningRunnable)
            cancelPendingRecreate()
            callManager.stopBargeInMonitor()
            stopSpeechRecognizerOnly()
            // Keep Live session, TTS, and active call audio alive — pause ONLY the microphone.
            if (!tts.isSpeaking()) callbacks.onIdle()
        } else if (wasMuted && isLoopActive && !yieldedToAnotherOwner) {
            if (tts.isSpeaking()) {
                startBargeInMonitorIfEligible()
            } else {
                scheduleRestartListening(delayMs = 180L)
            }
        }
    }

    /**
     * Cleanly yields microphone ownership (e.g., when MainActivity moves to background
     * during Screen Share and JarvishCoreService takes over hands-free listening).
     */
    fun pauseForHandoff() {
        yieldedToAnotherOwner = true
        mainHandler.removeCallbacks(restartListeningRunnable)
        cancelPendingRecreate()
        stopSpeechRecognizerOnly()
        callManager.stopBargeInMonitor()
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
        yieldedToAnotherOwner = false
        isLoopActive = true
        isSingleDictationMode = false
        allowBargeInForCurrentTurn = true
        bargeInInProgress = false
        consecutiveSilentRetries = 0
        consecutiveBusyRetries = 0
        mainHandler.removeCallbacks(restartListeningRunnable)
        tts.setVoiceCallMode(true)
        callManager.enterCallMode(
            allowCoexistWithScreenShare = com.example.services.JarvishServiceBridge.isScreenSharing.value,
        )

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
        yieldedToAnotherOwner = false
        isMuted = false
        isLoopActive = false
        isSingleDictationMode = true
        allowBargeInForCurrentTurn = true
        bargeInInProgress = false
        consecutiveSilentRetries = 0
        consecutiveBusyRetries = 0
        mainHandler.removeCallbacks(restartListeningRunnable)
        tts.stop()
        callManager.suppressSystemBeeps()
        startSpeechRecognizerInternal()
    }

    /**
     * Marks an AI response turn as active (thinking or streaming sentences) so real-time
     * barge-in stops the turn immediately even during inter-sentence gaps.
     */
    fun notifyTurnThinkingOrSpeaking() {
        if (isDestroyed || yieldedToAnotherOwner || isMuted) return
        if (!autoListenLoopEnabled && !isLoopActive) return
        isTurnSpeakingActive = true
        allowBargeInForCurrentTurn = true
        startBargeInMonitorIfEligible(assumeSpeaking = true)
    }

    fun clearTurnActive() {
        isTurnSpeakingActive = false
    }

    /**
     * Instant barge-in: if JARVISH is speaking (TTS or soundboard MP3), stop immediately
     * and open the microphone with zero popup dialog.
     */
    fun bargeInAndListen() {
        if (isDestroyed) return
        yieldedToAnotherOwner = false
        allowBargeInForCurrentTurn = true
        isTurnSpeakingActive = false
        bargeInInProgress = false
        consecutiveSilentRetries = 0
        consecutiveBusyRetries = 0
        mainHandler.removeCallbacks(restartListeningRunnable)
        callManager.stopBargeInMonitor(waitForReleaseMs = 130L)
        tts.interruptImmediately()
        tts.setVoiceCallMode(true)
        callManager.enterCallMode(
            allowCoexistWithScreenShare = com.example.services.JarvishServiceBridge.isScreenSharing.value,
        )
        if (isLoopActive && !isMuted) {
            startSpeechRecognizerInternal()
        } else if (!isMuted) {
            isLoopActive = true
            isSingleDictationMode = false
            startSpeechRecognizerInternal()
        }
    }

    /**
     * Speaks a dynamic reply inside the active Live loop (or on demand in Silent chat mode)
     * with emotion-tuned human prosody (`HAPPY`, `CARING`, `EXCITED`, `SERIOUS`, `NEUTRAL`).
     */
    fun speakReply(
        text: String,
        localeTag: String = currentLanguageTag,
        utteranceId: String? = null,
        emotion: String = "NEUTRAL",
        queueAdd: Boolean = false,
    ) {
        if (isDestroyed) return
        mainHandler.removeCallbacks(restartListeningRunnable)
        stopSpeechRecognizerOnly()
        if (utteranceId != null) {
            tts.speakWithEmotion(
                text = text,
                emotion = emotion,
                preferredLocaleTag = localeTag,
                utteranceId = utteranceId,
                queueAdd = queueAdd,
            )
        } else {
            tts.speakWithEmotion(
                text = text,
                emotion = emotion,
                preferredLocaleTag = localeTag,
                queueAdd = queueAdd,
            )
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
        allowBargeInForCurrentTurn = false
        isTurnSpeakingActive = false
        bargeInInProgress = false
        yieldedToAnotherOwner = false
        consecutiveSilentRetries = 0
        consecutiveBusyRetries = 0
        mainHandler.removeCallbacks(restartListeningRunnable)
        cancelPendingRecreate()
        callManager.stopBargeInMonitor()
        stopSpeechRecognizerOnly()
        tts.stop()
        tts.setVoiceCallMode(false)
        callManager.exitCallMode()
        callbacks.onIdle()
    }

    fun stopSingleDictation() {
        isSingleDictationMode = false
        consecutiveSilentRetries = 0
        consecutiveBusyRetries = 0
        mainHandler.removeCallbacks(restartListeningRunnable)
        cancelPendingRecreate()
        stopSpeechRecognizerOnly()
        callManager.restoreSystemBeepsIfNotInCall()
        callbacks.onIdle()
    }

    private fun isIgnoredInternalUtterance(utteranceId: String): Boolean =
        utteranceId.startsWith("stream_part_") ||
            utteranceId.contains(JarvishTextToSpeech.SEG_MARKER) ||
            utteranceId.contains(JarvishTextToSpeech.PAUSE_MARKER)

    private fun cancelPendingRecreate() {
        pendingRecreateRunnable?.let { mainHandler.removeCallbacks(it) }
        pendingRecreateRunnable = null
    }

    private fun scheduleRestartListening(delayMs: Long = AUTO_RESTART_DELAY_MS) {
        if (yieldedToAnotherOwner || isDestroyed) return
        mainHandler.removeCallbacks(restartListeningRunnable)
        mainHandler.postDelayed(restartListeningRunnable, delayMs)
    }

    private fun startBargeInMonitorIfEligible(assumeSpeaking: Boolean = false) {
        if (isDestroyed || yieldedToAnotherOwner || isMuted) return
        if (!autoListenLoopEnabled) return
        if (!isLoopActive && !allowBargeInForCurrentTurn) return
        if (!assumeSpeaking && !tts.isSpeaking() && !isTurnSpeakingActive) return

        callManager.startBargeInMonitor(
            onAmplitudeChanged = { boosted ->
                if (!isDestroyed && !isMuted && (tts.isSpeaking() || isTurnSpeakingActive)) {
                    val current = com.example.floating.JarvishInstantOrbService.liveAmplitude.floatValue
                    if (boosted > current) {
                        com.example.floating.JarvishInstantOrbService.liveAmplitude.floatValue = boosted
                        com.example.services.JarvishServiceBridge.setVoiceAmplitude(boosted)
                        callbacks.onRmsLevelChanged(boosted)
                    }
                }
            },
            onSpeechInterrupt = {
                if (isDestroyed || yieldedToAnotherOwner || isMuted || (!tts.isSpeaking() && !isTurnSpeakingActive)) {
                    return@startBargeInMonitor
                }
                Log.i(TAG, "User voice interrupted Jarvish mid-conversation — stopping and listening!")
                bargeInInProgress = true
                isTurnSpeakingActive = false
                isLoopActive = true
                isSingleDictationMode = false
                allowBargeInForCurrentTurn = true
                consecutiveSilentRetries = 0
                consecutiveBusyRetries = 0
                mainHandler.removeCallbacks(restartListeningRunnable)
                com.example.floating.JarvishInstantOrbService.liveModeState.value = "LISTENING"
                com.example.floating.JarvishInstantOrbService.liveAmplitude.floatValue = 0.56f
                callbacks.onVoiceBargeIn()
                tts.interruptImmediately()
                scheduleRestartListening(delayMs = BARGE_IN_HANDOFF_MS)
            },
        )
    }

    private fun startSpeechRecognizerInternal() {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            mainHandler.post { startSpeechRecognizerInternal() }
            return
        }
        if (isDestroyed || yieldedToAnotherOwner || (isMuted && !isSingleDictationMode)) return
        if (!isRecognitionAvailable()) {
            callbacks.onError("Speech recognition is not available on this device.")
            return
        }
        // Strictly ensure AudioRecord barge-in monitor has released the mic HAL first
        callManager.stopBargeInMonitor(waitForReleaseMs = 130L)
        isTurnSpeakingActive = false
        bargeInInProgress = false
        cancelPendingRecreate()

        val hadActiveRecognizer = speechRecognizer != null
        stopSpeechRecognizerOnly()
        com.example.services.JarvishServiceBridge.claimMicrophoneOwner(micOwnerId) {
            // Another controller (e.g., JarvishCoreService or MainActivity) claimed the mic:
            // yield cleanly and cancel our pending restart timers so we never ping-pong.
            yieldedToAnotherOwner = true
            mainHandler.removeCallbacks(restartListeningRunnable)
            cancelPendingRecreate()
            stopSpeechRecognizerOnly()
        }

        if (hadActiveRecognizer) {
            // Brief audio-HAL release cooldown prevents ERROR_RECOGNIZER_BUSY on Samsung/Xiaomi/Realme/Pixel
            val recreateTask = Runnable {
                pendingRecreateRunnable = null
                if (!isDestroyed && !yieldedToAnotherOwner && (!isMuted || isSingleDictationMode) && !tts.isSpeaking()) {
                    createAndStartRecognizer()
                }
            }
            pendingRecreateRunnable = recreateTask
            mainHandler.postDelayed(recreateTask, RECREATE_COOLDOWN_MS)
        } else {
            createAndStartRecognizer()
        }
    }

    private fun createAndStartRecognizer() {
        if (isDestroyed || yieldedToAnotherOwner || (isMuted && !isSingleDictationMode)) return
        val recognizer = runCatching { SpeechRecognizer.createSpeechRecognizer(appContext) }.getOrNull()
        if (recognizer == null) {
            callbacks.onError("Unable to initialize microphone listener.")
            return
        }
        recognizer.setRecognitionListener(
            object : RecognitionListener {
                override fun onReadyForSpeech(params: Bundle?) {
                    consecutiveSilentRetries = 0
                    consecutiveBusyRetries = 0
                    bargeInInProgress = false
                    com.example.floating.JarvishInstantOrbService.liveModeState.value = "LISTENING"
                    callbacks.onListeningStarted()
                }

                override fun onBeginningOfSpeech() = Unit

                override fun onRmsChanged(rmsdB: Float) {
                    val nativeEnergy = audioEnergyMonitor.processRmsDb(rmsdB)
                    val orbLevel = ((rmsdB + 2f) / 10f).coerceIn(0.10f, 1.0f)
                    val blended = maxOf(nativeEnergy, orbLevel).coerceIn(0.10f, 1.0f)
                    com.example.floating.JarvishInstantOrbService.liveAmplitude.floatValue = blended
                    com.example.services.JarvishServiceBridge.setVoiceAmplitude(blended)
                    callbacks.onRmsLevelChanged(blended)
                }

                override fun onBufferReceived(buffer: ByteArray?) = Unit

                override fun onEndOfSpeech() {
                    com.example.floating.JarvishInstantOrbService.liveAmplitude.floatValue = 0.10f
                    callbacks.onRmsLevelChanged(0.10f)
                }

                override fun onError(error: Int) {
                    com.example.floating.JarvishInstantOrbService.liveAmplitude.floatValue = 0.10f
                    callbacks.onRmsLevelChanged(0.10f)
                    if (isDestroyed || yieldedToAnotherOwner) return
                    val isNoMatchOrTimeout = error == SpeechRecognizer.ERROR_NO_MATCH ||
                        error == SpeechRecognizer.ERROR_SPEECH_TIMEOUT

                    // Always tear down the errored recognizer instance before scheduling a clean retry
                    stopSpeechRecognizerOnly()

                    if (isLoopActive && autoListenLoopEnabled && !isMuted && isNoMatchOrTimeout) {
                        consecutiveSilentRetries = (consecutiveSilentRetries + 1).coerceAtMost(5)
                        val delay = (AUTO_RESTART_DELAY_MS + consecutiveSilentRetries * 180L).coerceAtMost(1200L)
                        scheduleRestartListening(delayMs = delay)
                        return
                    }

                    if (isSingleDictationMode) {
                        isSingleDictationMode = false
                        callManager.restoreSystemBeepsIfNotInCall()
                        callbacks.onIdle()
                        return
                    }

                    if (error == SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS) {
                        isLoopActive = false
                        callbacks.onError("Microphone permission required.")
                        return
                    }

                    if (isLoopActive && autoListenLoopEnabled && !isMuted) {
                        callbacks.onError(null)
                        val busyDelay = if (error == SpeechRecognizer.ERROR_RECOGNIZER_BUSY || error == SpeechRecognizer.ERROR_AUDIO) {
                            consecutiveBusyRetries = (consecutiveBusyRetries + 1).coerceAtMost(4)
                            (700L + consecutiveBusyRetries * 250L).coerceAtMost(1600L)
                        } else {
                            650L
                        }
                        scheduleRestartListening(delayMs = busyDelay)
                    } else if (isMuted) {
                        // Mic is muted intentionally; keep session & call audio alive in idle state.
                        callbacks.onIdle()
                    } else {
                        callManager.restoreSystemBeepsIfNotInCall()
                        callbacks.onIdle()
                    }
                }

                override fun onResults(results: Bundle?) {
                    callbacks.onRmsLevelChanged(0f)
                    val recognized = results
                        ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                        ?.firstOrNull { !it.isNullOrBlank() }
                        ?.trim()
                        .orEmpty()

                    // Release recognizer right away so Gemini Vision / Screen Share never fights the mic while thinking
                    stopSpeechRecognizerOnly()

                    if (recognized.isNotEmpty()) {
                        isSingleDictationMode = false
                        consecutiveSilentRetries = 0
                        consecutiveBusyRetries = 0
                        callbacks.onFinalTranscript(recognized)
                    } else if (!yieldedToAnotherOwner && isLoopActive && autoListenLoopEnabled && !isMuted) {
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
            putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, appContext.packageName)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, currentLanguageTag)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, currentLanguageTag)
            putExtra(RecognizerIntent.EXTRA_ONLY_RETURN_LANGUAGE_PREFERENCE, false)
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 3)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 1800L)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 1400L)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_MINIMUM_LENGTH_MILLIS, 1200L)
        }

        speechRecognizer = recognizer
        // Keep system chime streams quietly muted for the entire session (no mute/unmute toggling!)
        callManager.suppressSystemBeeps()
        runCatching {
            recognizer.startListening(intent)
        }.onFailure { err ->
            Log.e(TAG, "Failed to start popup-free SpeechRecognizer", err)
            stopSpeechRecognizerOnly()
            callManager.restoreSystemBeepsIfNotInCall()
            callbacks.onError("Unable to start microphone listener.")
        }
    }

    private fun stopSpeechRecognizerOnly() {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            mainHandler.post { stopSpeechRecognizerOnly() }
            return
        }
        speechRecognizer?.let { recognizer ->
            runCatching { recognizer.stopListening() }
            runCatching { recognizer.cancel() }
            runCatching { recognizer.destroy() }
        }
        speechRecognizer = null
        com.example.services.JarvishServiceBridge.releaseMicrophoneOwner(micOwnerId)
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
        tts.setVoiceCallMode(false)
        callManager.release()
        tts.shutdown()
    }

    companion object {
        private const val TAG = "JarvishVoiceLoop"
        const val AUTO_RESTART_DELAY_MS = 220L
        private const val BARGE_IN_HANDOFF_MS = 55L
        private const val RECREATE_COOLDOWN_MS = 85L
    }
}
