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
import android.os.Looper
import android.util.Log
import androidx.core.content.ContextCompat
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.sqrt

/**
 * Full-duplex HD voice call audio manager for Jarvish Live Mode:
 *  1. Switches AudioManager to MODE_IN_COMMUNICATION + speakerphone routing so system
 *     notification chimes ("tdin-tdin") are silenced and AEC has a clean reference stream.
 *  2. Attaches hardware NoiseSuppressor, AcousticEchoCanceler, and AutomaticGainControl
 *     to the VOICE_COMMUNICATION AudioRecord session.
 *  3. Provides a low-latency barge-in detector during TTS playback so real user speech
 *     immediately interrupts Jarvish without false self-listening from Jarvish's own voice.
 */
class JarvishVoiceCallAudio(context: Context) {

    private val appContext = context.applicationContext
    private val audioManager = appContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
    private val mainHandler = Handler(Looper.getMainLooper())
    private val monitorExecutor: ExecutorService = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "JarvishVoiceCallAEC").apply { isDaemon = true }
    }

    private val inCallMode = AtomicBoolean(false)
    private val isBargeInActive = AtomicBoolean(false)

    private var savedAudioMode: Int = AudioManager.MODE_NORMAL
    private var savedSpeakerphoneOn: Boolean = false
    private var savedCommDevice: AudioDeviceInfo? = null
    private var audioFocusRequest: AudioFocusRequest? = null

    @Volatile
    private var noiseSuppressor: NoiseSuppressor? = null

    @Volatile
    private var echoCanceler: AcousticEchoCanceler? = null

    @Volatile
    private var gainControl: AutomaticGainControl? = null

    /**
     * Enters full-duplex HD call audio mode (`MODE_IN_COMMUNICATION` + speakerphone).
     * Silences notification chimes and aligns Android's hardware AEC reference path.
     */
    fun enterCallMode() {
        val am = audioManager ?: return
        if (!inCallMode.compareAndSet(false, true)) return

        runCatching {
            savedAudioMode = am.mode
            @Suppress("DEPRECATION")
            savedSpeakerphoneOn = am.isSpeakerphoneOn
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                savedCommDevice = am.communicationDevice
            }

            requestCallAudioFocus(am)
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
            Log.i(TAG, "Entered HD voice call mode (MODE_IN_COMMUNICATION + speakerphone)")
        }.onFailure { err ->
            Log.w(TAG, "Unable to enter MODE_IN_COMMUNICATION cleanly", err)
        }
    }

    /**
     * Restores the device's original audio mode, speaker routing, and audio focus.
     */
    fun exitCallMode() {
        stopBargeInMonitor()
        releaseHardwareEffects()
        if (!inCallMode.compareAndSet(true, false)) return

        val am = audioManager ?: return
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
     * Monitors microphone input with hardware AEC + NoiseSuppressor while Jarvish is speaking.
     * Streams smoothed voice amplitude (0f..1f) and triggers [onSpeechInterrupt] only when
     * sustained human speech crosses the echo-guarded RMS threshold (3 consecutive frames).
     */
    @SuppressLint("MissingPermission")
    fun startBargeInMonitor(
        onAmplitudeChanged: (Float) -> Unit,
        onSpeechInterrupt: () -> Unit,
    ) {
        if (!hasRecordPermission()) return
        if (monitorExecutor.isShutdown) return
        if (!isBargeInActive.compareAndSet(false, true)) return

        runCatching {
            monitorExecutor.execute {
                val minBuffer = AudioRecord.getMinBufferSize(
                    SAMPLE_RATE_HZ,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT,
                )
                if (minBuffer <= 0) {
                    isBargeInActive.set(false)
                    return@execute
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
                        return@execute
                    }
                    recorder = created
                    attachHardwareEffects(created.audioSessionId)

                    val buffer = ShortArray((minBuffer / 2).coerceAtLeast(256))
                    created.startRecording()
                    if (created.recordingState != AudioRecord.RECORDSTATE_RECORDING) {
                        isBargeInActive.set(false)
                        return@execute
                    }

                    val startTimeMs = System.currentTimeMillis()
                    var hotFrames = 0
                    var lastAmpPostMs = 0L

                    while (isBargeInActive.get()) {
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

                        // Ignore initial TTS onset burst so speaker startup never self-interrupts
                        if (now - startTimeMs < ONSET_GRACE_MS) {
                            continue
                        }

                        if (rms >= BARGE_IN_RMS_THRESHOLD) {
                            hotFrames++
                            if (hotFrames >= REQUIRED_HOT_FRAMES) {
                                isBargeInActive.set(false)
                                releaseHardwareEffects()
                                runCatching { created.stop() }
                                runCatching { created.release() }
                                recorder = null
                                mainHandler.post { onSpeechInterrupt() }
                                return@execute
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
                    recorder?.let { r ->
                        runCatching { r.stop() }
                        runCatching { r.release() }
                    }
                }
            }
        }.onFailure {
            isBargeInActive.set(false)
        }
    }

    fun stopBargeInMonitor() {
        isBargeInActive.set(false)
    }

    fun release() {
        exitCallMode()
        mainHandler.removeCallbacksAndMessages(null)
        runCatching { monitorExecutor.shutdownNow() }
    }

    private fun hasRecordPermission(): Boolean = try {
        ContextCompat.checkSelfPermission(
            appContext,
            Manifest.permission.RECORD_AUDIO,
        ) == PackageManager.PERMISSION_GRANTED
    } catch (_: Throwable) {
        false
    }

    private fun requestCallAudioFocus(am: AudioManager) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val attrs = AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                .build()
            val req = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_EXCLUSIVE)
                .setAudioAttributes(attrs)
                .setWillPauseWhenDucked(false)
                .build()
            audioFocusRequest = req
            am.requestAudioFocus(req)
        } else {
            @Suppress("DEPRECATION")
            am.requestAudioFocus(
                null,
                AudioManager.STREAM_VOICE_CALL,
                AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_EXCLUSIVE,
            )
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
        private const val TAG = "JarvishVoiceCallAudio"
        private const val SAMPLE_RATE_HZ = 16000
        private const val DEFAULT_BUFFER_BYTES = 2048
        private const val ONSET_GRACE_MS = 280L
        private const val NOISE_FLOOR_RMS = 260.0
        private const val PEAK_RMS_RANGE = 3200.0
        private const val BARGE_IN_RMS_THRESHOLD = 2200.0
        private const val REQUIRED_HOT_FRAMES = 3
    }
}
