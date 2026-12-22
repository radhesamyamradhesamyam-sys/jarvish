package com.example

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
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

/**
 * Safety permission guard & network sync helper for Jarvish.
 * Background AudioRecord wake monitoring has been intentionally removed so the single
 * Main-Thread SpeechRecognizer instance has exclusive microphone access with zero
 * Android mic-conflict popups.
 */
class JarvishCrashAndWakeGuard(context: Context) {

    fun interface WakeCallback {
        fun onVoiceWakeDetected()
    }

    private val appContext: Context = context.applicationContext
    private val mainHandler = Handler(Looper.getMainLooper())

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

    fun isMonitoring(): Boolean = false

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

    // No-op: duplicate AudioRecord wake monitor removed to prevent SpeechRecognizer mic conflicts.
    fun startHandsFreeWakeMonitor(@Suppress("UNUSED_PARAMETER") callback: WakeCallback) = Unit

    fun stopWakeMonitor() = Unit

    fun release() {
        mainHandler.removeCallbacksAndMessages(null)
    }

    companion object {
        private const val TAG = "JarvishWakeGuard"
    }
}
