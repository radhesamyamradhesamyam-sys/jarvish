package com.example.services

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.provider.Settings
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.example.JarvishApp
import com.example.MainActivity
import com.example.R
import com.example.background.JarvishTaskExecutor
import com.example.voice.JarvishTextToSpeech
import com.example.voice.JarvishVoiceLoopController
import com.example.voice.VoiceLoopCallbacks
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * Central compliant Foreground Service (`mediaProjection|microphone`) keeping Jarvish's
 * Speech-to-Speech loop and Floating Orb alive when the user minimizes the app or switches apps.
 * Displays an ongoing "Jarvish Active" status notification with a "Stop" button.
 */
class JarvishCoreService : Service() {

    private val serviceScope = CoroutineScope(SupervisorJob() + JarvishTaskExecutor.dispatcher)

    private var tts: JarvishTextToSpeech? = null
    private var voiceLoopController: JarvishVoiceLoopController? = null
    private var startedForeground = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        ensureNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopAllAndSelf()
                return START_NOT_STICKY
            }
            ACTION_ASK_VOICE -> {
                if (promoteToForegroundSafely()) {
                    ensureBackgroundVoiceReady()
                    triggerVoiceAsk()
                } else {
                    stopSelf()
                }
                return START_STICKY
            }
            ACTION_START -> {
                if (!promoteToForegroundSafely()) {
                    Log.w(TAG, "Missing microphone permission; cannot promote JarvishCoreService to foreground")
                    stopSelf()
                    return START_NOT_STICKY
                }
                JarvishServiceBridge.setCoreServiceRunning(true)
                ensureOverlayAliveIfPermitted()
                ensureBackgroundVoiceReady()
                return START_STICKY
            }
            else -> {
                if (!startedForeground && !promoteToForegroundSafely()) {
                    stopSelf()
                    return START_NOT_STICKY
                }
                JarvishServiceBridge.setCoreServiceRunning(true)
                return START_STICKY
            }
        }
    }

    private fun promoteToForegroundSafely(): Boolean {
        val hasMic = ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.RECORD_AUDIO,
        ) == PackageManager.PERMISSION_GRANTED
        val hasProjection = JarvishServiceBridge.isScreenSharing.value

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && !hasMic && !hasProjection) {
            return false
        }

        val notification = buildNotification()
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                var types = 0
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && hasMic) {
                    types = types or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
                }
                if (hasProjection) {
                    types = types or ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
                }
                if (types != 0) {
                    startForeground(NOTIFICATION_ID, notification, types)
                } else {
                    startForeground(NOTIFICATION_ID, notification)
                }
            } else {
                startForeground(NOTIFICATION_ID, notification)
            }
            startedForeground = true
            true
        } catch (t: Throwable) {
            Log.e(TAG, "Failed to start JarvishCoreService in foreground", t)
            false
        }
    }

    private fun ensureOverlayAliveIfPermitted() {
        val canOverlay = Build.VERSION.SDK_INT < Build.VERSION_CODES.M || Settings.canDrawOverlays(this)
        if (canOverlay && !JarvishServiceBridge.isOverlayVisible.value) {
            JarvishFloatingOverlayService.start(this)
        }
    }

    private fun ensureBackgroundVoiceReady() {
        if (voiceLoopController != null) return
        val app = application as? JarvishApp ?: return
        val settings = app.settingsManager
        val engine = JarvishTextToSpeech(this).apply {
            setVoiceTuning(settings.getVoicePitch(), settings.getVoiceSpeed())
        }
        tts = engine

        voiceLoopController = JarvishVoiceLoopController(
            context = this,
            tts = engine,
            callbacks = object : VoiceLoopCallbacks {
                override fun onListeningStarted() {
                    JarvishServiceBridge.setVoiceActive(true)
                    JarvishServiceBridge.setVoiceAmplitude(0.35f)
                }

                override fun onRmsLevelChanged(level: Float) {
                    JarvishServiceBridge.setVoiceAmplitude(level)
                }

                override fun onPartialTranscript(text: String) {
                    JarvishServiceBridge.setVoiceAmplitude(0.75f)
                }

                override fun onFinalTranscript(text: String) {
                    JarvishServiceBridge.setVoiceAmplitude(0.18f)
                    serviceScope.launch {
                        val lang = settings.getVoiceLanguage()
                        val result = app.hybridBrain.process(
                            userInput = text,
                            languageTag = lang,
                        )
                        JarvishTaskExecutor.runOnMain {
                            voiceLoopController?.speakReply(
                                text = result.replyText,
                                localeTag = lang,
                                utteranceId = "core_${System.currentTimeMillis()}",
                            )
                        }
                    }
                }

                override fun onSpeakingStarted(utteranceId: String) {
                    JarvishServiceBridge.setVoiceActive(true)
                    JarvishServiceBridge.setVoiceAmplitude(0.55f)
                }

                override fun onSpeakingFinished(utteranceId: String) {
                    JarvishServiceBridge.setVoiceAmplitude(0f)
                }

                override fun onError(errorMessage: String?) {
                    JarvishServiceBridge.setVoiceActive(false)
                }

                override fun onIdle() {
                    JarvishServiceBridge.setVoiceActive(false)
                }
            },
        ).apply {
            setLanguageTag(settings.getVoiceLanguage())
            setAutoListenLoopEnabled(settings.isAutoListenLoopEnabled())
        }
    }

    private fun triggerVoiceAsk() {
        val hasMic = ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.RECORD_AUDIO,
        ) == PackageManager.PERMISSION_GRANTED
        if (!hasMic) return
        val controller = voiceLoopController ?: return
        if (controller.isRecognitionAvailable()) {
            controller.setMuted(false)
            controller.bargeInAndListen()
        }
    }

    private fun buildNotification(): Notification {
        val openAppIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
        }
        val contentPendingIntent = PendingIntent.getActivity(
            this,
            0,
            openAppIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val stopIntent = Intent(this, JarvishCoreService::class.java).apply {
            action = ACTION_STOP
        }
        val stopPendingIntent = PendingIntent.getService(
            this,
            1,
            stopIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle(getString(R.string.notif_core_title))
            .setContentText(getString(R.string.notif_core_text))
            .setContentIntent(contentPendingIntent)
            .setOngoing(true)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .addAction(0, getString(R.string.notif_action_stop), stopPendingIntent)
            .build()
    }

    private fun ensureNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                getString(R.string.notif_channel_core),
                NotificationManager.IMPORTANCE_LOW,
            ).apply {
                setShowBadge(false)
            }
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            nm.createNotificationChannel(channel)
        }
    }

    private fun releaseVoiceLoop() {
        runCatching { voiceLoopController?.destroy() }
        voiceLoopController = null
        tts = null
    }

    private fun stopAllAndSelf() {
        releaseVoiceLoop()
        JarvishServiceBridge.setCoreServiceRunning(false)
        JarvishServiceBridge.onStopCoreRequested?.invoke()
        runCatching { JarvishFloatingOverlayService.stop(this) }
        if (JarvishServiceBridge.isScreenSharing.value) {
            runCatching { JarvishScreenCaptureService.stop(this) }
        }
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        releaseVoiceLoop()
        serviceScope.cancel()
        JarvishServiceBridge.setCoreServiceRunning(false)
        super.onDestroy()
    }

    companion object {
        private const val TAG = "JarvishCoreService"
        private const val CHANNEL_ID = "jarvish_core_service_channel"
        private const val NOTIFICATION_ID = 3000

        const val ACTION_START = "com.example.action.CORE_SERVICE_START"
        const val ACTION_STOP = "com.example.action.CORE_SERVICE_STOP"
        const val ACTION_ASK_VOICE = "com.example.action.CORE_SERVICE_ASK_VOICE"

        @JvmStatic
        fun start(context: Context) {
            val intent = Intent(context, JarvishCoreService::class.java).apply {
                action = ACTION_START
            }
            runCatching { ContextCompat.startForegroundService(context, intent) }
        }

        @JvmStatic
        fun askVoice(context: Context) {
            val intent = Intent(context, JarvishCoreService::class.java).apply {
                action = ACTION_ASK_VOICE
            }
            runCatching { ContextCompat.startForegroundService(context, intent) }
        }

        @JvmStatic
        fun stop(context: Context) {
            val intent = Intent(context, JarvishCoreService::class.java).apply {
                action = ACTION_STOP
            }
            runCatching { context.startService(intent) }
        }
    }
}
