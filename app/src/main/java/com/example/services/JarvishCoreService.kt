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
import android.os.Handler
import android.os.IBinder
import android.os.Looper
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
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

/**
 * On-demand Foreground Service (`microphone`) used ONLY while a requested
 * background voice/automation task is actually executing.
 * `MediaProjection` is owned exclusively by [JarvishScreenCaptureService].
 * Never stays running in the background while idle; calls `stopForeground(STOP_FOREGROUND_REMOVE)`
 * immediately when work completes or goes idle.
 */
class JarvishCoreService : Service() {

    private val exceptionHandler = CoroutineExceptionHandler { _, throwable ->
        Log.e(TAG, "Unhandled coroutine exception in JarvishCoreService", throwable)
    }
    private val serviceScope = CoroutineScope(SupervisorJob() + JarvishTaskExecutor.dispatcher + exceptionHandler)
    private val mainHandler = Handler(Looper.getMainLooper())
    private val wakeRearmRunnable = Runnable { armWakeMonitorIfEligible() }

    private var tts: JarvishTextToSpeech? = null
    private var voiceLoopController: JarvishVoiceLoopController? = null
    private var activeResponseJob: kotlinx.coroutines.Job? = null
    private val responseTurnGen = java.util.concurrent.atomic.AtomicLong(0L)
    private var startedForeground = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        ensureNotificationChannel()
        serviceScope.launch {
            JarvishServiceBridge.isMicMuted.collectLatest { muted ->
                JarvishTaskExecutor.runOnMain {
                    voiceLoopController?.setMuted(muted)
                }
                if (muted) {
                    mainHandler.removeCallbacks(wakeRearmRunnable)
                    (application as? JarvishApp)?.crashAndWakeGuard?.stopWakeMonitor()
                } else if (startedForeground && JarvishServiceBridge.isScreenSharing.value) {
                    scheduleWakeRearm()
                }
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopAllAndSelf()
                return START_NOT_STICKY
            }
            ACTION_PAUSE_VOICE -> {
                // MainActivity resumed into foreground: yield mic & TTS cleanly WITHOUT stopping Screen Share.
                if (JarvishServiceBridge.isScreenSharing.value) {
                    voiceLoopController?.pauseForHandoff()
                    voiceLoopController?.stopSpeakingOnly()
                } else {
                    stopVoiceServiceOnly()
                }
                return START_NOT_STICKY
            }
            ACTION_ASK_VOICE -> {
                ensureOverlayAliveIfPermitted(mode = "LISTENING", amplitude = 0.32f)
                if (promoteToForegroundSafely()) {
                    JarvishServiceBridge.setCoreServiceRunning(true)
                    ensureBackgroundVoiceReady()
                    val handoffDelayMs = intent.getLongExtra(EXTRA_HANDOFF_DELAY_MS, 0L)
                        .coerceIn(0L, 1200L)
                    if (handoffDelayMs > 0L) {
                        // Brief delay lets MainActivity's SpeechRecognizer/AudioRecord finish releasing mic HAL
                        mainHandler.postDelayed({
                            if (startedForeground && !JarvishServiceBridge.isAppInForeground.value &&
                                !JarvishServiceBridge.isMicMuted.value
                            ) {
                                triggerVoiceAsk()
                            }
                        }, handoffDelayMs)
                    } else {
                        triggerVoiceAsk()
                    }
                } else {
                    stopAllAndSelf()
                }
                return START_NOT_STICKY
            }
            ACTION_SCREEN_VISION -> {
                ensureOverlayAliveIfPermitted(mode = "THINKING", amplitude = 0.38f)
                if (promoteToForegroundSafely()) {
                    JarvishServiceBridge.setCoreServiceRunning(true)
                    ensureBackgroundVoiceReady()
                    runScreenVisionAnalysis()
                } else {
                    stopAllAndSelf()
                }
                return START_NOT_STICKY
            }
            ACTION_START -> {
                val activeTask = intent.getBooleanExtra(EXTRA_ACTIVE_TASK, false)
                val activeScreenShare = JarvishServiceBridge.isScreenSharing.value
                if (!activeTask && !activeScreenShare) {
                    // Never keep a permanent idle notification or launch floating orb on startup
                    JarvishNotifier.cancelIdleServiceNotifications(this)
                    stopForeground(STOP_FOREGROUND_REMOVE)
                    stopSelf()
                    return START_NOT_STICKY
                }
                if (!promoteToForegroundSafely()) {
                    Log.w(TAG, "Missing permissions; cannot promote JarvishCoreService to foreground")
                    stopForeground(STOP_FOREGROUND_REMOVE)
                    stopSelf()
                    return START_NOT_STICKY
                }
                JarvishServiceBridge.setCoreServiceRunning(true)
                return START_NOT_STICKY
            }
            else -> {
                if (!startedForeground && !JarvishServiceBridge.isScreenSharing.value) {
                    stopForeground(STOP_FOREGROUND_REMOVE)
                    stopSelf()
                    return START_NOT_STICKY
                }
                return START_NOT_STICKY
            }
        }
    }

    private fun promoteToForegroundSafely(): Boolean {
        val app = application as? JarvishApp
        val hasMic = app?.crashAndWakeGuard?.canRunVoice(this)
            ?: (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && !hasMic) {
            return false
        }

        val notification = buildNotification()
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && hasMic) {
                startForeground(
                    NOTIFICATION_ID,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE,
                )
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

    private fun ensureOverlayAliveIfPermitted(
        mode: String = "LISTENING",
        amplitude: Float = 0.32f,
    ) {
        val app = application as? JarvishApp ?: return
        if (app.crashAndWakeGuard.hasOverlayPermission()) {
            com.example.floating.JarvishInstantOrbService.start(
                context = this,
                mode = mode,
                amplitude = amplitude,
            )
        }
    }

    private fun ensureBackgroundVoiceReady() {
        val app = application as? JarvishApp ?: return
        val settings = app.settingsManager
        voiceLoopController?.let { existing ->
            existing.setLanguageTag(settings.getVoiceLanguage())
            existing.setAutoListenLoopEnabled(settings.isAutoListenLoopEnabled() || JarvishServiceBridge.isScreenSharing.value)
            return
        }
        val engine = JarvishTextToSpeech(this).apply {
            setVoiceTuning(settings.getVoicePitch(), settings.getVoiceSpeed())
        }
        tts = engine

        voiceLoopController = JarvishVoiceLoopController(
            context = this,
            tts = engine,
            callbacks = object : VoiceLoopCallbacks {
                override fun onListeningStarted() {
                    mainHandler.removeCallbacks(wakeRearmRunnable)
                    app.crashAndWakeGuard.stopWakeMonitor()
                    JarvishServiceBridge.setVoiceActive(true)
                    JarvishServiceBridge.setVoiceAmplitude(0.28f)
                    ensureOverlayAliveIfPermitted(mode = "LISTENING", amplitude = 0.28f)
                }

                override fun onRmsLevelChanged(level: Float) {
                    val clamped = level.coerceIn(0.10f, 1.0f)
                    JarvishServiceBridge.setVoiceAmplitude(clamped)
                    com.example.floating.JarvishInstantOrbService.liveAmplitude.floatValue = clamped
                }

                override fun onPartialTranscript(text: String) {
                    JarvishServiceBridge.setVoiceAmplitude(0.75f)
                    com.example.floating.JarvishInstantOrbService.liveAmplitude.floatValue = 0.75f
                }

                override fun onFinalTranscript(text: String) {
                    val myTurn = responseTurnGen.incrementAndGet()
                    activeResponseJob?.cancel()
                    JarvishServiceBridge.setVoiceAmplitude(0.18f)
                    com.example.floating.JarvishInstantOrbService.liveModeState.value = "THINKING"
                    com.example.floating.JarvishInstantOrbService.liveAmplitude.floatValue = 0.22f
                    // Keep duplex barge-in armed even while Jarvish is thinking during Screen Share!
                    voiceLoopController?.notifyTurnThinkingOrSpeaking()
                    activeResponseJob = serviceScope.launch {
                        val lang = settings.getVoiceLanguage()
                        val sharingActive = JarvishServiceBridge.isScreenSharing.value
                        if (sharingActive) {
                            JarvishScreenCaptureService.captureFrameNow(waitMs = 650L)
                        }
                        if (responseTurnGen.get() != myTurn || JarvishServiceBridge.isMicMuted.value) {
                            return@launch
                        }
                        val result = runCatching {
                            app.hybridBrain.process(
                                userInput = text,
                                languageTag = lang,
                                attachmentType = if (sharingActive) "screen" else null,
                                isVoiceMode = true,
                            )
                        }.getOrNull()
                        if (responseTurnGen.get() != myTurn || JarvishServiceBridge.isMicMuted.value) {
                            return@launch
                        }
                        val replyText = result?.replyText?.trim().orEmpty()
                        val emotion = result?.emotion ?: "CARING"
                        JarvishServiceBridge.setLiveEmotion(emotion)
                        JarvishTaskExecutor.runOnMain {
                            if (responseTurnGen.get() != myTurn || JarvishServiceBridge.isMicMuted.value) {
                                return@runOnMain
                            }
                            if (replyText.isNotEmpty()) {
                                voiceLoopController?.speakReply(
                                    text = replyText,
                                    localeTag = lang,
                                    utteranceId = "core_${System.currentTimeMillis()}",
                                    emotion = emotion,
                                )
                            } else {
                                voiceLoopController?.speakReply(
                                    text = "जी, कृपया एक बार फिर से बोलिए।",
                                    localeTag = lang,
                                    utteranceId = "core_retry_${System.currentTimeMillis()}",
                                    emotion = "CARING",
                                )
                            }
                        }
                    }
                }

                override fun onSpeakingStarted(utteranceId: String) {
                    mainHandler.removeCallbacks(wakeRearmRunnable)
                    app.crashAndWakeGuard.stopWakeMonitor()
                    JarvishServiceBridge.setVoiceActive(true)
                    JarvishServiceBridge.setVoiceAmplitude(0.58f)
                    com.example.floating.JarvishInstantOrbService.liveModeState.value = "SPEAKING"
                    com.example.floating.JarvishInstantOrbService.liveAmplitude.floatValue = 0.58f
                }

                override fun onSpeakingFinished(utteranceId: String) {
                    JarvishServiceBridge.setVoiceAmplitude(0.10f)
                    com.example.floating.JarvishInstantOrbService.liveAmplitude.floatValue = 0.10f
                }

                override fun onError(errorMessage: String?) {
                    JarvishServiceBridge.setVoiceActive(false)
                    com.example.floating.JarvishInstantOrbService.liveModeState.value = "IDLE"
                    com.example.floating.JarvishInstantOrbService.liveAmplitude.floatValue = 0.10f
                    if (JarvishServiceBridge.isMicMuted.value) {
                        // Only the mic is muted; keep JarvishCoreService alive for TTS, orb, and unmute.
                        return
                    }
                    if (!JarvishServiceBridge.isScreenSharing.value) {
                        stopVoiceServiceOnly()
                    } else {
                        scheduleWakeRearm()
                    }
                }

                override fun onIdle() {
                    JarvishServiceBridge.setVoiceActive(false)
                    com.example.floating.JarvishInstantOrbService.liveModeState.value = "IDLE"
                    com.example.floating.JarvishInstantOrbService.liveAmplitude.floatValue = 0.14f
                    if (JarvishServiceBridge.isMicMuted.value) {
                        // Only the mic is muted; keep JarvishCoreService alive until unmuted or explicitly stopped.
                        return
                    }
                    if (!JarvishServiceBridge.isScreenSharing.value && JarvishServiceBridge.isAppInForeground.value) {
                        stopVoiceServiceOnly()
                    } else if (JarvishServiceBridge.isScreenSharing.value) {
                        scheduleWakeRearm(delayMs = 950L)
                    } else {
                        stopVoiceServiceOnly()
                    }
                }

                override fun onVoiceBargeIn() {
                    responseTurnGen.incrementAndGet()
                    activeResponseJob?.cancel()
                    activeResponseJob = null
                    mainHandler.removeCallbacks(wakeRearmRunnable)
                    JarvishServiceBridge.setVoiceActive(true)
                    JarvishServiceBridge.setVoiceAmplitude(0.56f)
                    com.example.floating.JarvishInstantOrbService.liveModeState.value = "LISTENING"
                    com.example.floating.JarvishInstantOrbService.liveAmplitude.floatValue = 0.56f
                }
            },
        ).apply {
            setLanguageTag(settings.getVoiceLanguage())
            setAutoListenLoopEnabled(true)
        }
    }

    private fun scheduleWakeRearm(delayMs: Long = 950L) {
        mainHandler.removeCallbacks(wakeRearmRunnable)
        mainHandler.postDelayed(wakeRearmRunnable, delayMs)
    }

    private fun armWakeMonitorIfEligible() {
        val app = application as? JarvishApp ?: return
        if (!startedForeground) return
        if (JarvishServiceBridge.isAppInForeground.value) return
        if (JarvishServiceBridge.isMicMuted.value || JarvishServiceBridge.isVoiceActive.value) return
        if (tts?.isSpeaking() == true) return
        if (!JarvishServiceBridge.isScreenSharing.value) return
        if (!app.crashAndWakeGuard.canRunVoice(this)) return

        // Resume continuous SpeechRecognizer cleanly when outside the app during Screen Share
        // (startHandsFreeWakeMonitor is intentionally a no-op to avoid duplicate AudioRecord conflicts).
        val controller = voiceLoopController ?: return
        if (controller.isRecognitionAvailable()) {
            Log.i(TAG, "Auto-recovering background mic listener during Screen Share")
            controller.bargeInAndListen()
        }
    }

    private fun triggerVoiceAsk() {
        val app = application as? JarvishApp ?: return
        if (!app.crashAndWakeGuard.canRunVoice(this)) return
        mainHandler.removeCallbacks(wakeRearmRunnable)
        app.crashAndWakeGuard.stopWakeMonitor()
        val controller = voiceLoopController ?: return
        if (controller.isRecognitionAvailable()) {
            JarvishServiceBridge.setMicMuted(false)
            JarvishServiceBridge.onMuteToggleRequested?.invoke(false)
            controller.setMuted(false)
            controller.bargeInAndListen()
        }
    }

    private fun runScreenVisionAnalysis() {
        val app = application as? JarvishApp ?: return
        mainHandler.removeCallbacks(wakeRearmRunnable)
        app.crashAndWakeGuard.stopWakeMonitor()
        JarvishServiceBridge.setVoiceActive(true)
        JarvishServiceBridge.setVoiceAmplitude(0.45f)
        com.example.floating.JarvishInstantOrbService.liveModeState.value = "THINKING"
        serviceScope.launch {
            val lang = app.settingsManager.getVoiceLanguage()
            val frame = JarvishScreenCaptureService.captureFrameNow(waitMs = 700L)
            if (frame == null && !JarvishServiceBridge.isScreenSharing.value) {
                JarvishTaskExecutor.runOnMain {
                    voiceLoopController?.speakReply(
                        text = "सर, अभी स्क्रीन शेयर चालू नहीं है। कृपया पहले स्क्रीन शेयर ऑन करें।",
                        localeTag = lang,
                        utteranceId = "vision_noshare_${System.currentTimeMillis()}",
                        emotion = "CARING",
                    )
                }
                return@launch
            }
            val result = runCatching {
                app.hybridBrain.process(
                    userInput = "Is screen ko dekho aur short Hindi/Hinglish mein samjhao.",
                    languageTag = lang,
                    attachmentType = "screen",
                    isVoiceMode = true,
                )
            }.getOrNull()
            val replyText = result?.replyText?.trim().orEmpty()
                .ifEmpty { "सर, अभी स्क्रीन साफ नहीं पढ़ पाई — कृपया एक बार फिर से टैप करें।" }
            val emotion = result?.emotion ?: "CARING"
            JarvishServiceBridge.setLiveEmotion(emotion)
            JarvishTaskExecutor.runOnMain {
                voiceLoopController?.speakReply(
                    text = replyText,
                    localeTag = lang,
                    utteranceId = "vision_${System.currentTimeMillis()}",
                    emotion = emotion,
                )
            }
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
        mainHandler.removeCallbacks(wakeRearmRunnable)
        (application as? JarvishApp)?.crashAndWakeGuard?.stopWakeMonitor()
        runCatching { voiceLoopController?.destroy() }
        voiceLoopController = null
        tts = null
    }

    private fun stopVoiceServiceOnly() {
        releaseVoiceLoop()
        JarvishServiceBridge.setCoreServiceRunning(false)
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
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
        runCatching { stopForeground(STOP_FOREGROUND_REMOVE) }
        JarvishNotifier.cancelIdleServiceNotifications(this)
        super.onDestroy()
    }

    companion object {
        private const val TAG = "JarvishCoreService"
        private const val CHANNEL_ID = "jarvish_core_service_channel"
        private const val NOTIFICATION_ID = JarvishNotifier.IDLE_CORE_NOTIFICATION_ID

        const val ACTION_START = "com.example.action.CORE_SERVICE_START"
        const val ACTION_STOP = "com.example.action.CORE_SERVICE_STOP"
        const val ACTION_PAUSE_VOICE = "com.example.action.CORE_SERVICE_PAUSE_VOICE"
        const val ACTION_ASK_VOICE = "com.example.action.CORE_SERVICE_ASK_VOICE"
        const val ACTION_SCREEN_VISION = "com.example.action.CORE_SERVICE_SCREEN_VISION"
        const val EXTRA_ACTIVE_TASK = "com.example.extra.CORE_SERVICE_ACTIVE_TASK"
        const val EXTRA_HANDOFF_DELAY_MS = "com.example.extra.CORE_SERVICE_HANDOFF_DELAY_MS"

        @JvmStatic
        @JvmOverloads
        fun start(context: Context, isActiveTask: Boolean = false) {
            if (!isActiveTask && !JarvishServiceBridge.isScreenSharing.value) {
                JarvishNotifier.cancelIdleServiceNotifications(context)
                return
            }
            val intent = Intent(context, JarvishCoreService::class.java).apply {
                action = ACTION_START
                putExtra(EXTRA_ACTIVE_TASK, isActiveTask)
            }
            runCatching { ContextCompat.startForegroundService(context, intent) }
                .onFailure { err ->
                    Log.w(TAG, "startForegroundService failed for ACTION_START, falling back", err)
                    runCatching { context.startService(intent) }
                }
        }

        @JvmStatic
        @JvmOverloads
        fun askVoice(context: Context, handoffDelayMs: Long = 0L) {
            val intent = Intent(context, JarvishCoreService::class.java).apply {
                action = ACTION_ASK_VOICE
                if (handoffDelayMs > 0L) {
                    putExtra(EXTRA_HANDOFF_DELAY_MS, handoffDelayMs)
                }
            }
            runCatching { ContextCompat.startForegroundService(context, intent) }
                .onFailure { err ->
                    Log.w(TAG, "startForegroundService failed for ACTION_ASK_VOICE, falling back", err)
                    runCatching { context.startService(intent) }
                }
        }

        @JvmStatic
        fun pauseVoice(context: Context) {
            if (!JarvishServiceBridge.isCoreServiceRunning.value) return
            val intent = Intent(context, JarvishCoreService::class.java).apply {
                action = ACTION_PAUSE_VOICE
            }
            runCatching { context.startService(intent) }
        }

        @JvmStatic
        fun askScreenVision(context: Context) {
            val intent = Intent(context, JarvishCoreService::class.java).apply {
                action = ACTION_SCREEN_VISION
            }
            runCatching { ContextCompat.startForegroundService(context, intent) }
                .onFailure { err ->
                    Log.w(TAG, "startForegroundService failed for ACTION_SCREEN_VISION, falling back", err)
                    runCatching { context.startService(intent) }
                }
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
