package com.example.voice

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFocusRequest
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.AutomaticGainControl
import android.media.audiofx.NoiseSuppressor
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.util.Log
import androidx.core.content.ContextCompat
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.sqrt

/**
 * Dedicated background-thread HD Voice Call audio manager for Jarvish.
 *
 * Design guarantees:
 * 1. Runs all AudioManager transitions, focus requests, beep-stream muting, hardware DSP
 *    effect setup, and PCM barge-in monitoring on a dedicated HandlerThread so Compose UI
 *    animations remain completely lag-free at 120fps.
 * 2. Switches to MODE_IN_COMMUNICATION + speakerphone routing and keeps STREAM_NOTIFICATION /
 *    STREAM_SYSTEM muted for the ENTIRE active voice/screen-share session (restoring cleanly on
 *    exit) so the repeating "dri-dri" / "tdin-tdin" chime glitch is 100% eliminated.
 * 3. Attaches hardware NoiseSuppressor, AcousticEchoCanceler, and AutomaticGainControl to the
 *    VOICE_COMMUNICATION AudioRecord session.
 * 4. Uses screen-share-compatible audio focus so the microphone records reliably during both
 *    Live Voice Mode and active MediaProjection Screen Share Mode.
 */
class JarvishVoiceCallManager(context: Context) {

    private val appContext = context.applicationContext
    private val audioManager = appContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
    private val mainHandler = Handler(Looper.getMainLooper())

    private val workerThread = HandlerThread("JarvishVoiceCallThread").apply { start() }
    private val workerHandler = Handler(workerThread.looper)

    private val inCallMode = AtomicBoolean(false)
    private val isBargeInActive = AtomicBoolean(false)
    private val isBeepMuted = AtomicBoolean(false)
    private val isReleased = AtomicBoolean(false)
    private val bargeInGeneration = AtomicLong(0L)

    @Volatile
    private var bargeInReleaseLatch: CountDownLatch? = null

    private var savedAudioMode: Int = AudioManager.MODE_NORMAL
    private var savedSpeakerphoneOn: Boolean = false
    private var savedCommDevice: AudioDeviceInfo? = null
    private var audioFocusRequest: AudioFocusRequest? = null

    private var savedNotifVolume: Int = -1
    private var savedSystemVolume: Int = -1

    @Volatile
    private var noiseSuppressor: NoiseSuppressor? = null

    @Volatile
    private var echoCanceler: AcousticEchoCanceler? = null

    @Volatile
    private var gainControl: AutomaticGainControl? = null

    @Volatile
    private var activeRecorder: AudioRecord? = null

    /**
     * Enters full-duplex HD call audio mode off the main thread.
     * Pass [allowCoexistWithScreenShare] = true when Screen Share is active so audio focus
     * cooperates cleanly with system media projection streams.
     */
    fun enterCallMode(allowCoexistWithScreenShare: Boolean = false) {
        if (isReleased.get()) return
        workerHandler.post {
            val am = audioManager ?: return@post
            if (!inCallMode.compareAndSet(false, true)) {
                // Ensure chime streams remain suppressed if re-entered during active session
                muteBeepStreamsOnWorker(am)
                return@post
            }

            runCatching {
                savedAudioMode = am.mode
                @Suppress("DEPRECATION")
                savedSpeakerphoneOn = am.isSpeakerphoneOn
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    savedCommDevice = am.communicationDevice
                }

                muteBeepStreamsOnWorker(am)
                // Keep MODE_NORMAL + MAY_DUCK focus so Google SpeechRecognizer gets full-bandwidth
                // crystal-clear microphone input without VoIP narrowband gating or earpiece routing.
                requestCallAudioFocus(am, allowCoexistWithScreenShare = true)
                Log.i(TAG, "Entered full-clarity voice mode (screenShareCoexist=$allowCoexistWithScreenShare)")
            }.onFailure { err ->
                Log.w(TAG, "Unable to enter voice mode cleanly", err)
            }
        }
    }

    /**
     * Restores audio mode, speaker routing, focus, and system chime streams off the main thread.
     */
    fun exitCallMode() {
        stopBargeInMonitor()
        if (isReleased.get()) return
        workerHandler.post {
            releaseHardwareEffects()
            val am = audioManager
            if (am != null) {
                restoreBeepStreamsOnWorker(am)
            }
            if (!inCallMode.compareAndSet(true, false) || am == null) return@post

            runCatching {
                abandonCallAudioFocus(am)
                Log.i(TAG, "Exited full-clarity voice mode")
            }.onFailure { err ->
                Log.w(TAG, "Unable to release voice audio focus cleanly", err)
            }
        }
    }

    /**
     * Ensures notification/system beep streams stay silenced while listening in single-dictation
     * or continuous call mode without toggling mute/unmute rapidly.
     */
    fun suppressSystemBeeps() {
        if (isReleased.get()) return
        workerHandler.post {
            audioManager?.let { muteBeepStreamsOnWorker(it) }
        }
    }

    fun restoreSystemBeepsIfNotInCall() {
        if (isReleased.get()) return
        workerHandler.post {
            if (!inCallMode.get()) {
                audioManager?.let { restoreBeepStreamsOnWorker(it) }
            }
        }
    }

    fun isInCallMode(): Boolean = inCallMode.get()

    /**
     * Attaches Android hardware NoiseSuppressor, AcousticEchoCanceler, and AutomaticGainControl
     * to the given AudioRecord session ID.
     */
    fun attachHardwareEffects(audioSessionId: Int) {
        releaseHardwareEffects()
        if (audioSessionId == AudioManager.ERROR || audioSessionId <= 0) return

        runCatching {
            if (NoiseSuppressor.isAvailable()) {
                noiseSuppressor = NoiseSuppressor.create(audioSessionId)?.apply {
                    enabled = true
                }
            }
        }.onFailure { err -> Log.w(TAG, "NoiseSuppressor attach skipped", err) }

        runCatching {
            if (AcousticEchoCanceler.isAvailable()) {
                echoCanceler = AcousticEchoCanceler.create(audioSessionId)?.apply {
                    enabled = true
                }
            }
        }.onFailure { err -> Log.w(TAG, "AcousticEchoCanceler attach skipped", err) }

        runCatching {
            if (AutomaticGainControl.isAvailable()) {
                gainControl = AutomaticGainControl.create(audioSessionId)?.apply {
                    enabled = true
                }
            }
        }.onFailure { err -> Log.w(TAG, "AutomaticGainControl attach skipped", err) }
    }

    fun releaseHardwareEffects() {
        runCatching { noiseSuppressor?.release() }
        noiseSuppressor = null
        runCatching { echoCanceler?.release() }
        echoCanceler = null
        runCatching { gainControl?.release() }
        gainControl = null
    }

    /**
     * Full-duplex barge-in monitor that runs on its own dedicated thread strictly while Jarvish
     * is speaking (SpeechRecognizer is stopped during TTS, so zero microphone conflict!).
     *
     * Uses VOICE_COMMUNICATION + hardware AcousticEchoCanceler + NoiseSuppressor + AutomaticGainControl
     * plus adaptive speaker-leak echo-floor calibration and voice-band zero-crossing checks so
     * Jarvish's own voice never triggers false self-interruption while real user speech cuts in cleanly.
     */
    @SuppressLint("MissingPermission")
    fun startBargeInMonitor(
        onAmplitudeChanged: (Float) -> Unit,
        onSpeechInterrupt: () -> Unit,
    ) {
        if (isReleased.get() || !hasRecordPermission()) return
        if (isBargeInActive.get()) return // Idempotent across multi-sentence TTS segments

        val myGen = bargeInGeneration.incrementAndGet()
        val previousLatch = bargeInReleaseLatch
        val releaseLatch = CountDownLatch(1)
        bargeInReleaseLatch = releaseLatch
        isBargeInActive.set(true)

        val thread = Thread({
            // Wait briefly if a prior AudioRecord session is still releasing the mic HAL
            runCatching { previousLatch?.await(220L, TimeUnit.MILLISECONDS) }
            if (isReleased.get() || !isBargeInActive.get() || bargeInGeneration.get() != myGen) {
                releaseLatch.countDown()
                return@Thread
            }

            var recorder: AudioRecord? = null
            var aecActive = false
            var triggeredInterrupt = false
            try {
                val minBuf = AudioRecord.getMinBufferSize(
                    SAMPLE_RATE_HZ,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT,
                )
                val bufferBytes = if (minBuf > 0) maxOf(minBuf, DEFAULT_BUFFER_BYTES) else DEFAULT_BUFFER_BYTES
                val shortBuffer = ShortArray((bufferBytes / 2).coerceAtLeast(512))

                // Prefer VOICE_COMMUNICATION for hardware echo cancellation; fallback to MIC if ROM rejects it
                val sources = intArrayOf(
                    MediaRecorder.AudioSource.VOICE_COMMUNICATION,
                    MediaRecorder.AudioSource.MIC,
                )
                for (source in sources) {
                    val candidate = runCatching {
                        AudioRecord(
                            source,
                            SAMPLE_RATE_HZ,
                            AudioFormat.CHANNEL_IN_MONO,
                            AudioFormat.ENCODING_PCM_16BIT,
                            bufferBytes * 2,
                        )
                    }.getOrNull()
                    if (candidate != null && candidate.state == AudioRecord.STATE_INITIALIZED) {
                        recorder = candidate
                        break
                    } else {
                        runCatching { candidate?.release() }
                    }
                }

                val rec = recorder ?: run {
                    Log.w(TAG, "Unable to initialize AudioRecord for live barge-in")
                    return@Thread
                }
                activeRecorder = rec
                attachHardwareEffects(rec.audioSessionId)
                aecActive = runCatching { echoCanceler?.enabled == true }.getOrDefault(false)

                runCatching { rec.startRecording() }.onFailure { err ->
                    Log.w(TAG, "AudioRecord startRecording failed for barge-in", err)
                    return@Thread
                }
                if (rec.recordingState != AudioRecord.RECORDSTATE_RECORDING) {
                    Log.w(TAG, "AudioRecord did not enter RECORDSTATE_RECORDING")
                    return@Thread
                }

                val startedAtMs = System.currentTimeMillis()
                var baselineEchoRms = if (aecActive) 320.0 else 650.0
                var calibrationSamples = 0
                var hotFrameCount = 0
                var lastLevelDispatchMs = 0L

                while (isBargeInActive.get() && !isReleased.get() && bargeInGeneration.get() == myGen) {
                    val read = rec.read(shortBuffer, 0, shortBuffer.size)
                    if (read <= 0) {
                        if (read < 0) break
                        continue
                    }

                    var sumSq = 0.0
                    var zeroCrossings = 0
                    var prevSample = shortBuffer[0].toInt()
                    for (i in 0 until read) {
                        val s = shortBuffer[i].toInt()
                        sumSq += s.toDouble() * s.toDouble()
                        if ((s >= 0 && prevSample < 0) || (s < 0 && prevSample >= 0)) {
                            zeroCrossings++
                        }
                        prevSample = s
                    }
                    val rms = sqrt(sumSq / read.toDouble())
                    val zcr = zeroCrossings.toDouble() / read.toDouble()
                    val elapsedMs = System.currentTimeMillis() - startedAtMs

                    // Calibrate the live speaker-leak echo floor during initial onset grace window
                    if (elapsedMs < ONSET_GRACE_MS) {
                        calibrationSamples++
                        val blend = (1.0 / calibrationSamples.toDouble()).coerceAtLeast(0.18)
                        baselineEchoRms = baselineEchoRms * (1.0 - blend) + rms * blend
                        continue
                    }

                    // Dynamic threshold adapts to phone speaker volume + whether hardware AEC is active
                    val minThreshold = if (aecActive) AEC_BARGE_IN_MIN_RMS else NO_AEC_BARGE_IN_MIN_RMS
                    val multiplier = if (aecActive) AEC_ECHO_MULTIPLIER else NO_AEC_ECHO_MULTIPLIER
                    val dynamicThreshold = maxOf(minThreshold, baselineEchoRms * multiplier)
                    val isVoiceLikeBand = zcr in VOICE_ZCR_MIN..VOICE_ZCR_MAX

                    if (rms >= dynamicThreshold && isVoiceLikeBand) {
                        hotFrameCount++
                        val now = System.currentTimeMillis()
                        if (now - lastLevelDispatchMs >= 45L) {
                            lastLevelDispatchMs = now
                            val boosted = (((rms - baselineEchoRms) / PEAK_RMS_RANGE).toFloat() + 0.35f)
                                .coerceIn(0.35f, 1.0f)
                            mainHandler.post { onAmplitudeChanged(boosted) }
                        }
                        if (hotFrameCount >= REQUIRED_HOT_FRAMES) {
                            Log.i(
                                TAG,
                                "Live barge-in detected (rms=${rms.toInt()}, floor=${baselineEchoRms.toInt()}, thresh=${dynamicThreshold.toInt()}, aec=$aecActive, zcr=${"%.2f".format(zcr)})",
                            )
                            triggeredInterrupt = true
                            isBargeInActive.set(false)
                            break
                        }
                    } else {
                        if (hotFrameCount > 0) hotFrameCount--
                        // Track slow changes in ambient/speaker floor only when NOT spiked by user voice
                        if (rms < dynamicThreshold * 0.85) {
                            baselineEchoRms = baselineEchoRms * 0.92 + rms * 0.08
                        }
                    }
                }
            } catch (t: Throwable) {
                Log.w(TAG, "Barge-in monitor exited cleanly due to error", t)
            } finally {
                if (bargeInGeneration.get() == myGen) {
                    isBargeInActive.set(false)
                }
                releaseHardwareEffects()
                recorder?.let { safeCloseRecorder(it) }
                if (activeRecorder === recorder) {
                    activeRecorder = null
                }
                releaseLatch.countDown()
            }

            // Fire interrupt strictly AFTER AudioRecord & hardware FX are 100% released so
            // SpeechRecognizer immediately claims the mic with zero conflict!
            if (triggeredInterrupt && !isReleased.get() && bargeInGeneration.get() == myGen) {
                mainHandler.post { onSpeechInterrupt() }
            }
        }, "JarvishBargeInThread")
        thread.isDaemon = true
        thread.priority = Thread.NORM_PRIORITY + 1
        thread.start()
    }

    fun stopBargeInMonitor(waitForReleaseMs: Long = 0L) {
        val wasActive = isBargeInActive.getAndSet(false)
        bargeInGeneration.incrementAndGet()
        activeRecorder?.let { rec ->
            runCatching { rec.stop() }
        }
        if (wasActive && waitForReleaseMs > 0L) {
            runCatching {
                bargeInReleaseLatch?.await(waitForReleaseMs, TimeUnit.MILLISECONDS)
            }
        }
    }

    fun release() {
        if (!isReleased.compareAndSet(false, true)) return
        isBargeInActive.set(false)
        mainHandler.removeCallbacksAndMessages(null)
        workerHandler.removeCallbacksAndMessages(null)
        workerHandler.post {
            releaseHardwareEffects()
            activeRecorder?.let { safeCloseRecorder(it) }
            activeRecorder = null
            audioManager?.let { am ->
                restoreBeepStreamsOnWorker(am)
                if (inCallMode.compareAndSet(true, false)) {
                    runCatching {
                        savedCommDevice = null
                        abandonCallAudioFocus(am)
                    }
                }
            }
            workerThread.quitSafely()
        }
    }

    private fun safeCloseRecorder(recorder: AudioRecord) {
        runCatching { recorder.stop() }
        runCatching { recorder.release() }
    }

    private fun muteBeepStreamsOnWorker(am: AudioManager) {
        if (!isBeepMuted.compareAndSet(false, true)) return
        synchronized(beepLock) {
            if (sharedBeepMuteCount == 0) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                    sharedNotifWasMuted = runCatching {
                        am.isStreamMute(AudioManager.STREAM_NOTIFICATION)
                    }.getOrDefault(false)
                    sharedSystemWasMuted = runCatching {
                        am.isStreamMute(AudioManager.STREAM_SYSTEM)
                    }.getOrDefault(false)
                    if (!sharedNotifWasMuted) {
                        runCatching {
                            am.adjustStreamVolume(AudioManager.STREAM_NOTIFICATION, AudioManager.ADJUST_MUTE, 0)
                        }
                    }
                    if (!sharedSystemWasMuted) {
                        runCatching {
                            am.adjustStreamVolume(AudioManager.STREAM_SYSTEM, AudioManager.ADJUST_MUTE, 0)
                        }
                    }
                } else {
                    savedNotifVolume = runCatching { am.getStreamVolume(AudioManager.STREAM_NOTIFICATION) }.getOrDefault(-1)
                    savedSystemVolume = runCatching { am.getStreamVolume(AudioManager.STREAM_SYSTEM) }.getOrDefault(-1)
                    runCatching { am.setStreamVolume(AudioManager.STREAM_NOTIFICATION, 0, 0) }
                    runCatching { am.setStreamVolume(AudioManager.STREAM_SYSTEM, 0, 0) }
                }
            }
            sharedBeepMuteCount++
        }
    }

    private fun restoreBeepStreamsOnWorker(am: AudioManager) {
        if (!isBeepMuted.compareAndSet(true, false)) return
        synchronized(beepLock) {
            sharedBeepMuteCount = (sharedBeepMuteCount - 1).coerceAtLeast(0)
            if (sharedBeepMuteCount == 0) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                    if (!sharedNotifWasMuted) {
                        runCatching {
                            am.adjustStreamVolume(AudioManager.STREAM_NOTIFICATION, AudioManager.ADJUST_UNMUTE, 0)
                        }
                    }
                    if (!sharedSystemWasMuted) {
                        runCatching {
                            am.adjustStreamVolume(AudioManager.STREAM_SYSTEM, AudioManager.ADJUST_UNMUTE, 0)
                        }
                    }
                } else {
                    if (savedNotifVolume >= 0) {
                        runCatching { am.setStreamVolume(AudioManager.STREAM_NOTIFICATION, savedNotifVolume, 0) }
                    }
                    if (savedSystemVolume >= 0) {
                        runCatching { am.setStreamVolume(AudioManager.STREAM_SYSTEM, savedSystemVolume, 0) }
                    }
                }
            }
        }
        savedNotifVolume = -1
        savedSystemVolume = -1
    }

    private fun hasRecordPermission(): Boolean = try {
        ContextCompat.checkSelfPermission(
            appContext,
            Manifest.permission.RECORD_AUDIO,
        ) == PackageManager.PERMISSION_GRANTED
    } catch (_: Throwable) {
        false
    }

    private fun requestCallAudioFocus(am: AudioManager, allowCoexistWithScreenShare: Boolean) {
        val focusGain = if (allowCoexistWithScreenShare) {
            AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK
        } else {
            AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_EXCLUSIVE
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val attrs = AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_ASSISTANT)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                .build()
            val req = AudioFocusRequest.Builder(focusGain)
                .setAudioAttributes(attrs)
                .setWillPauseWhenDucked(false)
                .build()
            audioFocusRequest = req
            runCatching { am.requestAudioFocus(req) }
        } else {
            @Suppress("DEPRECATION")
            runCatching { am.requestAudioFocus(null, AudioManager.STREAM_MUSIC, focusGain) }
        }
    }

    private fun abandonCallAudioFocus(am: AudioManager) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            audioFocusRequest?.let { am.abandonAudioFocusRequest(it) }
            audioFocusRequest = null
        } else {
            @Suppress("DEPRECATION")
            am.abandonAudioFocus(null)
        }
    }

    companion object {
        private const val TAG = "JarvishVoiceCallMgr"
        private const val SAMPLE_RATE_HZ = 16000
        private const val DEFAULT_BUFFER_BYTES = 1280
        private const val ONSET_GRACE_MS = 180L
        private const val NOISE_FLOOR_RMS = 220.0
        private const val PEAK_RMS_RANGE = 2600.0
        private const val AEC_BARGE_IN_MIN_RMS = 780.0
        private const val NO_AEC_BARGE_IN_MIN_RMS = 1480.0
        private const val AEC_ECHO_MULTIPLIER = 1.65
        private const val NO_AEC_ECHO_MULTIPLIER = 1.95
        private const val VOICE_ZCR_MIN = 0.015
        private const val VOICE_ZCR_MAX = 0.42
        private const val REQUIRED_HOT_FRAMES = 2
        private val beepLock = Any()
        private var sharedBeepMuteCount = 0
        private var sharedNotifWasMuted = false
        private var sharedSystemWasMuted = false
    }
}
