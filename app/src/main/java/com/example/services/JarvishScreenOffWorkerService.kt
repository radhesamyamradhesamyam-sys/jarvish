package com.example.services

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.example.JarvishApp
import com.example.MainActivity
import com.example.R
import java.util.concurrent.atomic.AtomicInteger

/**
 * Data-sync Foreground Service with a bounded PARTIAL_WAKE_LOCK that keeps
 * JarvishMasterOrchestrator background project tasks, Windows PC build triggers,
 * and queued workflows running uninterrupted even when the phone screen is turned off or locked.
 *
 * Stops itself cleanly (releasing WakeLock and notification) once all active and queued tasks finish.
 */
class JarvishScreenOffWorkerService : Service() {

    private var wakeLock: PowerManager.WakeLock? = null
    private val currentTaskLabel = AtomicInteger(0)

    override fun onCreate() {
        super.onCreate()
        ensureNotificationChannel()
        acquireCpuWakeLock()
        enterForeground(activeCount = 0)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                Log.i(TAG, "Screen-off worker stopped by user/orchestrator")
                stopWorkerSafely()
                return START_NOT_STICKY
            }
            ACTION_TASKS_COMPLETE -> {
                val app = application as? JarvishApp
                val pending = app?.masterOrchestrator?.getQueuedOfflineJobs()?.size ?: 0
                val active = (app?.masterOrchestrator?.getActiveTaskCount() ?: 0) +
                    (app?.backgroundProjectWorker?.getRunningCount() ?: 0)
                if (active <= 0 && pending <= 0) {
                    stopWorkerSafely()
                    return START_NOT_STICKY
                }
                enterForeground(activeCount = (active + pending).coerceAtLeast(1))
                return START_STICKY
            }
            ACTION_RUN_PENDING -> {
                val count = intent.getIntExtra(EXTRA_TASK_COUNT, 1).coerceAtLeast(1)
                currentTaskLabel.set(count)
                acquireCpuWakeLock()
                enterForeground(activeCount = count)

                val app = application as? JarvishApp
                val orchestrator = app?.masterOrchestrator
                val bgRunning = app?.backgroundProjectWorker?.getRunningCount() ?: 0
                if (orchestrator != null) {
                    val hasQueued = orchestrator.getQueuedOfflineJobs().isNotEmpty()
                    if (hasQueued && app.crashAndWakeGuard.isNetworkAvailable()) {
                        orchestrator.flushOfflineQueueAsync {
                            checkIdleAndStop()
                        }
                    } else if (orchestrator.getActiveTaskCount() <= 0 && bgRunning <= 0 && !hasQueued) {
                        stopWorkerSafely()
                        return START_NOT_STICKY
                    }
                }
                return START_STICKY
            }
            else -> {
                // Restarted by system (START_STICKY) — resume queued jobs if any remain
                val app = application as? JarvishApp
                val orchestrator = app?.masterOrchestrator
                val queuedCount = orchestrator?.getQueuedOfflineJobs()?.size ?: 0
                val activeCount = (orchestrator?.getActiveTaskCount() ?: 0) +
                    (app?.backgroundProjectWorker?.getRunningCount() ?: 0)
                if (queuedCount <= 0 && activeCount <= 0) {
                    stopWorkerSafely()
                    return START_NOT_STICKY
                }
                acquireCpuWakeLock()
                enterForeground(activeCount = (queuedCount + activeCount).coerceAtLeast(1))
                if (queuedCount > 0 && app?.crashAndWakeGuard?.isNetworkAvailable() == true) {
                    orchestrator?.flushOfflineQueueAsync {
                        checkIdleAndStop()
                    }
                }
                return START_STICKY
            }
        }
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        Log.w(TAG, "dataSync foreground service reached system timeout; stopping safely")
        stopWorkerSafely()
    }

    private fun checkIdleAndStop() {
        val app = application as? JarvishApp
        val active = (app?.masterOrchestrator?.getActiveTaskCount() ?: 0) +
            (app?.backgroundProjectWorker?.getRunningCount() ?: 0)
        val pending = app?.masterOrchestrator?.getQueuedOfflineJobs()?.size ?: 0
        if (active <= 0 && pending <= 0) {
            stopWorkerSafely()
        } else {
            enterForeground(activeCount = (active + pending).coerceAtLeast(1))
        }
    }

    private fun acquireCpuWakeLock() {
        runCatching {
            val existing = wakeLock
            if (existing != null && existing.isHeld) return
            val pm = getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return
            val lock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, WAKE_LOCK_TAG).apply {
                setReferenceCounted(false)
            }
            lock.acquire(WAKE_LOCK_TIMEOUT_MS)
            wakeLock = lock
        }.onFailure { err ->
            Log.w(TAG, "Unable to acquire partial wake lock", err)
        }
    }

    private fun releaseCpuWakeLock() {
        runCatching {
            val lock = wakeLock
            if (lock != null && lock.isHeld) {
                lock.release()
            }
        }.onFailure { err ->
            Log.w(TAG, "Unable to release partial wake lock", err)
        }
        wakeLock = null
    }

    private fun ensureNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                getString(R.string.notif_channel_bg_project),
                NotificationManager.IMPORTANCE_LOW,
            ).apply {
                setShowBadge(false)
            }
            val nm = getSystemService(NotificationManager::class.java)
            nm?.createNotificationChannel(channel)
        }
    }

    private fun enterForeground(activeCount: Int) {
        val notification = buildNotification(activeCount)
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(
                    NOTIFICATION_ID,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC,
                )
            } else {
                startForeground(NOTIFICATION_ID, notification)
            }
        }.onFailure { err ->
            Log.e(TAG, "Failed to start dataSync foreground notification", err)
            stopWorkerSafely()
        }
    }

    private fun buildNotification(activeCount: Int): Notification {
        val openIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
        }
        val contentPendingIntent = PendingIntent.getActivity(
            this,
            0,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val stopIntent = Intent(this, JarvishScreenOffWorkerService::class.java).apply {
            action = ACTION_STOP
        }
        val stopPendingIntent = PendingIntent.getService(
            this,
            1,
            stopIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val bodyText = if (activeCount > 0) {
            getString(R.string.notif_bg_project_count, activeCount)
        } else {
            getString(R.string.notif_bg_project_text)
        }

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle(getString(R.string.notif_bg_project_title))
            .setContentText(bodyText)
            .setContentIntent(contentPendingIntent)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .addAction(0, getString(R.string.notif_action_stop), stopPendingIntent)
            .build()
    }

    private fun stopWorkerSafely() {
        releaseCpuWakeLock()
        isRunning = false
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                stopForeground(STOP_FOREGROUND_REMOVE)
            } else {
                @Suppress("DEPRECATION")
                stopForeground(true)
            }
        }
        stopSelf()
    }

    override fun onDestroy() {
        releaseCpuWakeLock()
        isRunning = false
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        private const val TAG = "JarvishBgWorker"
        private const val CHANNEL_ID = "jarvish_background_project"
        private const val NOTIFICATION_ID = 105
        private const val WAKE_LOCK_TAG = "Jarvish::ScreenOffProjectWakeLock"
        private const val WAKE_LOCK_TIMEOUT_MS = 60L * 60L * 1000L // 1 hour safe cap

        const val ACTION_RUN_PENDING = "com.example.action.BG_WORKER_RUN"
        const val ACTION_TASKS_COMPLETE = "com.example.action.BG_WORKER_COMPLETE"
        const val ACTION_STOP = "com.example.action.BG_WORKER_STOP"
        const val EXTRA_TASK_COUNT = "extra_task_count"

        @Volatile
        var isRunning: Boolean = false
            private set

        @JvmStatic
        fun startForTasks(context: Context, taskCount: Int = 1) {
            val intent = Intent(context, JarvishScreenOffWorkerService::class.java).apply {
                action = ACTION_RUN_PENDING
                putExtra(EXTRA_TASK_COUNT, taskCount.coerceAtLeast(1))
            }
            runCatching {
                ContextCompat.startForegroundService(context, intent)
                isRunning = true
            }.onFailure { err ->
                Log.w(TAG, "Unable to launch JarvishScreenOffWorkerService", err)
            }
        }

        @JvmStatic
        fun notifyTasksFinished(context: Context) {
            if (!isRunning) return
            val intent = Intent(context, JarvishScreenOffWorkerService::class.java).apply {
                action = ACTION_TASKS_COMPLETE
            }
            runCatching {
                context.startService(intent)
            }.onFailure {
                isRunning = false
            }
        }

        @JvmStatic
        fun stop(context: Context) {
            val intent = Intent(context, JarvishScreenOffWorkerService::class.java).apply {
                action = ACTION_STOP
            }
            runCatching {
                context.stopService(intent)
            }
            isRunning = false
        }
    }
}
