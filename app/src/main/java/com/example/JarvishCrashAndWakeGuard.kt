package com.example

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.Log
import androidx.core.content.ContextCompat
import com.example.automation.JarvishMasterOrchestrator
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.sqrt

/**
 * Safety permission guard & hands-free voice wake detector for Jarvish.
 *
 * 1. Prevents crashes before voice or floating overlay actions by checking permissions safely.
 * 2. Runs a lightweight, single-threaded 16kHz PCM AudioRecord monitor while idle to wake
 *    Jarvish's SpeechRecognizer automatically on a clear nearby voice spike (RMS > 1800).
 */
class JarvishCrashAndWakeGuard(context: Context) {

    fun interface WakeCallback {
        fun onVoiceWakeDetected()
    }

    private val appContext: Context = context.applicationContext
    private val mainHandler = Handler(Looper.getMainLooper())
    private val audioExecutor: ExecutorService = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "JarvishWakeMonitor").apply { isDaemon = true }
    }
    private val isMonitoringFlag = AtomicBoolean(false)

    // 1. CRASH GUARD: Safe permission checks before any voice or floating orb action
    fun canRunVoice(activityContext: Context): Boolean {
        return try {
            ContextCompat.checkSelfPermission(
                activityContext,
                Manifest.permission.RECORD_AUDIO,
            ) == PackageManager.PERMISSION_GRANTED
        } catch (t: Throwable) {
            Log.w(TAG, "Unable to verify RECORD_AUDIO permission", t)
            false
        }
    }

    fun hasOverlayPermission(): Boolean {
        return try {
            Build.VERSION.SDK_INT < Build.VERSION_CODES.M || Settings.canDrawOverlays(appContext)
        } catch (t: Throwable) {
            Log.w(TAG, "Unable to verify overlay permission", t)
            false
        }
    }

    fun canLaunchFloatingOrb(): Boolean {
        if (!hasOverlayPermission()) {
            runCatching {
                val intent = Intent(
                    Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    Uri.parse("package:${appContext.packageName}"),
                ).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                appContext.startActivity(intent)
            }.onFailure { err ->
                Log.w(TAG, "Unable to open overlay permission settings", err)
            }
            return false
        }
        return true
    }

    fun isMonitoring(): Boolean = isMonitoringFlag.get()

    fun isNetworkAvailable(): Boolean = safeRun("isNetworkAvailable", false) {
        val cm = appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            ?: return@safeRun false
        val network = cm.activeNetwork ?: return@safeRun false
        val caps = cm.getNetworkCapabilities(network) ?: return@safeRun false
        caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
    }

    /**
     * Executes any overlay, accessibility, or projection operation safely so unexpected
     * system exceptions never crash Jarvish.
     */
    fun <T> safeRun(tag: String = TAG, fallback: T, block: () -> T): T {
        return try {
            block()
        } catch (t: Throwable) {
            Log.w(tag, "Safe guard caught error", t)
            fallback
        }
    }

    /**
     * Automatically flushes queued offline orchestrator tasks whenever connectivity returns.
     */
    fun syncOfflineQueueIfOnline(
        orchestrator: JarvishMasterOrchestrator,
        onSynced: ((Int) -> Unit)? = null,
    ) {
        if (!isNetworkAvailable()) return
        if (orchestrator.getQueuedOfflineJobs().isEmpty()) return
        safeRun("JarvishOfflineSync", Unit) {
            orchestrator.flushOfflineQueueAsync { flushedCount ->
                if (flushedCount > 0) {
                    mainHandler.post { onSynced?.invoke(flushedCount) }
                }
            }
        }
    }

    // 2. HANDS-FREE VOICE WAKE DETECTOR (Wakes SpeechRecognizer on nearby voice spike)
    @SuppressLint("MissingPermission")
    fun startHandsFreeWakeMonitor(callback: WakeCallback) {
        if (!canRunVoice(appContext)) return
        if (audioExecutor.isShutdown) return
        if (!isMonitoringFlag.compareAndSet(false, true)) return

        runCatching {
            audioExecutor.execute {
                val minBuffer = AudioRecord.getMinBufferSize(
                    SAMPLE_RATE_HZ,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT,
                )
                if (minBuffer <= 0) {
                    isMonitoringFlag.set(false)
                    return@execute
                }

                var recorder: AudioRecord? = null
                try {
                    val created = AudioRecord(
                        MediaRecorder.AudioSource.VOICE_RECOGNITION,
                        SAMPLE_RATE_HZ,
                        AudioFormat.CHANNEL_IN_MONO,
                        AudioFormat.ENCODING_PCM_16BIT,
                        minBuffer.coerceAtLeast(DEFAULT_BUFFER_BYTES),
                    )
                    if (created.state != AudioRecord.STATE_INITIALIZED) {
                        created.release()
                        isMonitoringFlag.set(false)
                        return@execute
                    }
                    recorder = created
                    val buffer = ShortArray((minBuffer / 2).coerceAtLeast(256))
                    created.startRecording()

                    if (created.recordingState != AudioRecord.RECORDSTATE_RECORDING) {
                        isMonitoringFlag.set(false)
                        return@execute
                    }

                    while (isMonitoringFlag.get()) {
                        val read = created.read(buffer, 0, buffer.size)
                        if (read > 0) {
                            var sum = 0.0
                            for (i in 0 until read) {
                                val sample = buffer[i].toDouble()
                                sum += sample * sample
                            }
                            val rms = sqrt(sum / read)
                            if (rms > WAKE_RMS_THRESHOLD) {
                                isMonitoringFlag.set(false)
                                // Release AudioRecord BEFORE waking SpeechRecognizer on main thread
                                runCatching { created.stop() }
                                runCatching { created.release() }
                                recorder = null
                                mainHandler.post {
                                    callback.onVoiceWakeDetected()
                                }
                                return@execute
                            }
                        } else if (read < 0) {
                            // Audio hardware error or mic stolen by another app
                            break
                        }
                    }
                } catch (e: SecurityException) {
                    Log.w(TAG, "Wake monitor blocked by missing mic permission", e)
                } catch (e: IllegalStateException) {
                    Log.w(TAG, "Wake monitor interrupted by audio state", e)
                } catch (t: Throwable) {
                    Log.w(TAG, "Wake monitor stopped safely", t)
                } finally {
                    isMonitoringFlag.set(false)
                    recorder?.let { r ->
                        runCatching { r.stop() }
                        runCatching { r.release() }
                    }
                }
            }
        }.onFailure {
            isMonitoringFlag.set(false)
        }
    }

    fun stopWakeMonitor() {
        isMonitoringFlag.set(false)
    }

    fun release() {
        isMonitoringFlag.set(false)
        mainHandler.removeCallbacksAndMessages(null)
        runCatching { audioExecutor.shutdownNow() }
    }

    companion object {
        private const val TAG = "JarvishWakeGuard"
        private const val SAMPLE_RATE_HZ = 16000
        private const val DEFAULT_BUFFER_BYTES = 2048
        const val WAKE_RMS_THRESHOLD = 1800.0
    }
}
