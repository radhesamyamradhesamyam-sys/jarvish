package com.example.floating

import android.app.Service
import android.content.Context
import android.content.Intent
import android.graphics.PixelFormat
import android.os.Build
import android.os.IBinder
import android.provider.Settings
import android.view.Gravity
import android.view.WindowManager
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.savedstate.SavedStateRegistry
import androidx.savedstate.SavedStateRegistryController
import androidx.savedstate.SavedStateRegistryOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import com.example.services.JarvishServiceBridge
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

/**
 * 0ms instant floating Cloud Circle Orb overlay service powered directly by the exact same
 * [GeminiReactiveCloudOrb] composable used inside LiveModeOverlay.
 *
 * Screen capture MediaProjection remains isolated in JarvishScreenCaptureService (compliant
 * foregroundServiceType="mediaProjection|microphone" on Android 14–37) so this orb attaches
 * immediately on WindowManager with zero permission/FGS startup delay.
 */
class JarvishInstantOrbService : Service(), LifecycleOwner, SavedStateRegistryOwner {

    companion object {
        const val ACTION_ORB_TAPPED = "com.example.jarvish.ORB_TAPPED"

        @Volatile
        var isRunning: Boolean = false

        // Shared reactive state for 60 FPS voice glow up/down
        val liveAmplitude = mutableFloatStateOf(0.10f)
        val liveModeState = mutableStateOf("LISTENING") // IDLE, LISTENING, THINKING, SPEAKING
        val liveEmotionState = mutableStateOf("NEUTRAL")
        val liveMutedState = mutableStateOf(false)
        val liveScreenShareState = mutableStateOf(false)

        fun start(context: Context): Boolean {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && !Settings.canDrawOverlays(context)) {
                return false
            }
            val intent = Intent(context, JarvishInstantOrbService::class.java)
            return runCatching {
                context.startService(intent)
                true
            }.getOrDefault(false)
        }

        fun stop(context: Context) {
            runCatching {
                context.stopService(Intent(context, JarvishInstantOrbService::class.java))
            }
        }
    }

    private lateinit var windowManager: WindowManager
    private var floatingView: ComposeView? = null
    private lateinit var params: WindowManager.LayoutParams

    private val lifecycleRegistry = LifecycleRegistry(this)
    private val savedStateController = SavedStateRegistryController.create(this)
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    override val lifecycle: Lifecycle get() = lifecycleRegistry
    override val savedStateRegistry: SavedStateRegistry get() = savedStateController.savedStateRegistry

    override fun onCreate() {
        super.onCreate()
        isRunning = true
        savedStateController.performRestore(null)
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_CREATE)
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_START)
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_RESUME)

        // Sync initial state from JarvishServiceBridge and observe updates live
        observeBridgeState()

        // 0ms Instant Orb Attach — appears immediately before MediaProjection or SpeechRecognizer callbacks
        attachInstantCloudOrb()
        JarvishServiceBridge.setOverlayVisible(true)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (floatingView == null) {
            attachInstantCloudOrb()
        }
        return START_STICKY
    }

    private fun observeBridgeState() {
        serviceScope.launch {
            JarvishServiceBridge.voiceAmplitude.collectLatest { amp ->
                liveAmplitude.floatValue = amp.coerceIn(0.10f, 1.0f)
            }
        }
        serviceScope.launch {
            JarvishServiceBridge.liveEmotion.collectLatest { emotion ->
                liveEmotionState.value = emotion
            }
        }
        serviceScope.launch {
            JarvishServiceBridge.isMicMuted.collectLatest { muted ->
                liveMutedState.value = muted
                if (muted) liveAmplitude.floatValue = 0.10f
            }
        }
        serviceScope.launch {
            JarvishServiceBridge.isScreenSharing.collectLatest { sharing ->
                liveScreenShareState.value = sharing
            }
        }
        serviceScope.launch {
            JarvishServiceBridge.overlayPassThrough.collectLatest { passThrough ->
                val view = floatingView ?: return@collectLatest
                val hasFlag = (params.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE) != 0
                if (passThrough && !hasFlag) {
                    params.flags = params.flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                    runCatching { windowManager.updateViewLayout(view, params) }
                } else if (!passThrough && hasFlag) {
                    params.flags = params.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE.inv()
                    runCatching { windowManager.updateViewLayout(view, params) }
                }
            }
        }
    }

    private fun attachInstantCloudOrb() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && !Settings.canDrawOverlays(this)) return
        if (floatingView != null) return

        windowManager = getSystemService(WINDOW_SERVICE) as WindowManager
        val overlayType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }

        params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            overlayType,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
                WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = 45
            y = 360
        }

        val view = ComposeView(this).apply {
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
            setViewTreeLifecycleOwner(this@JarvishInstantOrbService)
            setViewTreeSavedStateRegistryOwner(this@JarvishInstantOrbService)
            setContent {
                val amp by liveAmplitude
                val mode by liveModeState
                val emotion by liveEmotionState
                val muted by liveMutedState
                val sharing by liveScreenShareState

                GeminiReactiveCloudOrb(
                    mode = mode,
                    voiceAmplitude = amp,
                    orbSize = 92.dp,
                    emotion = emotion,
                    isMuted = muted,
                    isScreenSharing = sharing,
                    enableGestures = true,
                    onTap = {
                        // Tap stops speaking and immediately switches to listening mode.
                        // Call JarvishCoreService directly when app is in background so orb works
                        // even if MainActivity was paused or recreated during Screen Share.
                        liveModeState.value = "LISTENING"
                        liveAmplitude.floatValue = 0.25f
                        if (JarvishServiceBridge.isAppInForeground.value) {
                            sendBroadcast(Intent(ACTION_ORB_TAPPED).setPackage(packageName))
                        } else {
                            com.example.services.JarvishCoreService.askVoice(this@JarvishInstantOrbService)
                        }
                    },
                    onDoubleTap = {
                        stopSelf()
                    },
                    onDrag = { dx, dy ->
                        val dm = resources.displayMetrics
                        val orbPx = (92f * dm.density).toInt()
                        val maxX = (dm.widthPixels - orbPx).coerceAtLeast(0)
                        val maxY = (dm.heightPixels - orbPx).coerceAtLeast(0)
                        params.x = (params.x + dx.toInt()).coerceIn(0, maxX)
                        params.y = (params.y + dy.toInt()).coerceIn(0, maxY)
                        floatingView?.let { attached ->
                            runCatching { windowManager.updateViewLayout(attached, params) }
                        }
                    },
                )
            }
        }

        runCatching {
            windowManager.addView(view, params)
            floatingView = view
        }
    }

    override fun onDestroy() {
        isRunning = false
        serviceScope.cancel()
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_PAUSE)
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_STOP)
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_DESTROY)
        floatingView?.let { view ->
            runCatching { windowManager.removeView(view) }
        }
        floatingView = null
        liveAmplitude.floatValue = 0.10f
        liveModeState.value = "IDLE"
        JarvishServiceBridge.setOverlayVisible(false)
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
