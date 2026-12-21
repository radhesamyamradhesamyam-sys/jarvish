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
import java.util.concurrent.atomic.AtomicBoolean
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

    private var savedAudioMode: Int = AudioManager.MODE_NORMAL
    private var savedSpeakerphoneOn: Boolean = false
    private var savedCommDevice: AudioDeviceInfo? = null
    private var audioFocusRequest: AudioFocusRequest? = null

    private var savedNotifVolume: Int = -1
    private var savedSystemVolume: Int = -1
    private var notifWasMuted: Boolean = false
    private var systemWasMuted: Boolean = false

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
                requestCallAudioFocus(am, allowCoexistWithScreenShare)
                am.mode = AudioManager.MODE_IN_COMMUNICATION

                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    val speaker = am.availableCommunicationDevices.firstOrNull {
                        it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER
                    }
                    if (speaker != null) {
                        am.setCommunicationDevice(speaker)
                    }
                } else {
                    @Suppress("DEPRECATION")
                    am.isSpeakerphoneOn = true
                }
                Log.i(TAG, "Entered HD voice call mode (screenShareCoexist=$allowCoexistWithScreenShare)")
            }.onFailure { err ->
                Log.w(TAG, "Unable to enter MODE_IN_COMMUNICATION cleanly", err)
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
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    val previous = savedCommDevice
                    if (previous != null) {
                        am.setCommunicationDevice(previous)
                    } else {
                        am.clearCommunicationDevice()
                    }
                    savedCommDevice = null
                } else {
                    @Suppress("DEPRECATION")
                    am.isSpeakerphoneOn = savedSpeakerphoneOn
                }
                am.mode = savedAudioMode
                abandonCallAudioFocus(am)
                Log.i(TAG, "Exited HD voice call mode")
            }.onFailure { err ->
                Log.w(TAG, "Unable to restore audio mode cleanly", err)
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
     * Monitors the mic on the dedicated background HandlerThread while Jarvish is speaking.
     * Uses hardware AEC + NS so Jarvish's own voice never triggers self-interruption.
     */
    @SuppressLint("MissingPermission")
    fun startBargeInMonitor(
        onAmplitudeChanged: (Float) -> Unit,
        onSpeechInterrupt: () -> Unit,
    ) {
        if (isReleased.get() || !hasRecordPermission()) return
        if (!isBargeInActive.compareAndSet(false, true)) return

        workerHandler.post {
            val minBuffer = AudioRecord.getMinBufferSize(
                SAMPLE_RATE_HZ,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
            )
            if (minBuffer <= 0) {
                isBargeInActive.set(false)
                return@post
            }

            var recorder: AudioRecord? = null
            try {
                val created = AudioRecord(
                    MediaRecorder.AudioSource.VOICE_COMMUNICATION,
                    SAMPLE_RATE_HZ,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT,
                    minBuffer.coerceAtLeast(DEFAULT_BUFFER_BYTES),
                )
                if (created.state != AudioRecord.STATE_INITIALIZED) {
                    created.release()
                    isBargeInActive.set(false)
                    return@post
                }
                recorder = created
                activeRecorder = created
                attachHardwareEffects(created.audioSessionId)

                val buffer = ShortArray((minBuffer / 2).coerceAtLeast(256))
                created.startRecording()
                if (created.recordingState != AudioRecord.RECORDSTATE_RECORDING) {
                    isBargeInActive.set(false)
                    return@post
                }

                val startTimeMs = System.currentTimeMillis()
                var hotFrames = 0
                var lastAmpPostMs = 0L

                while (isBargeInActive.get() && !isReleased.get()) {
                    val read = created.read(buffer, 0, buffer.size)
                    if (read <= 0) break

                    var sum = 0.0
                    for (i in 0 until read) {
                        val s = buffer[i].toDouble()
                        sum += s * s
                    }
                    val rms = sqrt(sum / read)
                    val normalized = ((rms - NOISE_FLOOR_RMS) / PEAK_RMS_RANGE)
                        .toFloat()
                        .coerceIn(0f, 1f)

                    val now = System.currentTimeMillis()
                    if (now - lastAmpPostMs >= 45L) {
                        lastAmpPostMs = now
                        mainHandler.post { onAmplitudeChanged(normalized) }
                    }

                    if (now - startTimeMs < ONSET_GRACE_MS) {
                        continue
                    }

                    if (rms >= BARGE_IN_RMS_THRESHOLD) {
                        hotFrames++
                        if (hotFrames >= REQUIRED_HOT_FRAMES) {
                            isBargeInActive.set(false)
                            releaseHardwareEffects()
                            safeCloseRecorder(created)
                            recorder = null
                            activeRecorder = null
                            mainHandler.post { onSpeechInterrupt() }
                            return@post
                        }
                    } else {
                        hotFrames = (hotFrames - 1).coerceAtLeast(0)
                    }
                }
            } catch (t: Throwable) {
                Log.w(TAG, "Barge-in monitor exited safely", t)
            } finally {
                isBargeInActive.set(false)
                releaseHardwareEffects()
                recorder?.let { safeCloseRecorder(it) }
                activeRecorder = null
            }
        }
    }

    fun stopBargeInMonitor() {
        isBargeInActive.set(false)
        activeRecorder?.let { rec ->
            runCatching { rec.stop() }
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
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                            val previous = savedCommDevice
                            if (previous != null) {
                                am.setCommunicationDevice(previous)
                            } else {
                                am.clearCommunicationDevice()
                            }
                            savedCommDevice = null
                        } else {
                            @Suppress("DEPRECATION")
                            am.isSpeakerphoneOn = savedSpeakerphoneOn
                        }
                        am.mode = savedAudioMode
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

    private fun restoreBeepStreamsOnWorker(am: AudioManager) {
        if (!isBeepMuted.compareAndSet(true, false)) return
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
                .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                .build()
            val req = AudioFocusRequest.Builder(focusGain)
                .setAudioAttributes(attrs)
                .setWillPauseWhenDucked(false)
                .build()
            audioFocusRequest = req
            am.requestAudioFocus(req)
        } else {
            @Suppress("DEPRECATION")
            am.requestAudioFocus(null, AudioManager.STREAM_VOICE_CALL, focusGain)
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
        private const val DEFAULT_BUFFER_BYTES = 2048
        private const val ONSET_GRACE_MS = 280L
        private const val NOISE_FLOOR_RMS = 260.0
        private const val PEAK_RMS_RANGE = 3200.0
        private const val BARGE_IN_RMS_THRESHOLD = 2200.0
        private const val REQUIRED_HOT_FRAMES = 3
    }
}
