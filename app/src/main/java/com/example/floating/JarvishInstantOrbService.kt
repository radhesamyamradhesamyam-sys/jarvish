package com.example.floating

import android.app.Service
import android.content.Context
import android.content.Intent
import android.graphics.PixelFormat
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.provider.Settings
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.View
import android.view.WindowManager
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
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
 * Instant floating Cloud Circle Orb overlay service powered directly by the exact same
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

        @Volatile
        private var activeInstance: JarvishInstantOrbService? = null

        private val mainHandler = Handler(Looper.getMainLooper())

        // Reactive attachment state so in-app UI yields immediately with zero duplicate orb
        val isOrbAttachedState = mutableStateOf(false)

        // Shared reactive state for 60 FPS voice glow up/down
        val liveAmplitude = mutableFloatStateOf(0.10f)
        val liveModeState = mutableStateOf("LISTENING") // IDLE, LISTENING, THINKING, SPEAKING
        val liveEmotionState = mutableStateOf("NEUTRAL")
        val liveMutedState = mutableStateOf(false)
        val liveScreenShareState = mutableStateOf(false)
        val liveAutoPilotState = mutableStateOf(JarvishServiceBridge.AutoPilotState())

        fun start(
            context: Context,
            mode: String? = null,
            screenSharing: Boolean? = null,
            amplitude: Float? = null,
        ): Boolean {
            if (!mode.isNullOrBlank()) liveModeState.value = mode
            if (screenSharing != null) liveScreenShareState.value = screenSharing
            if (amplitude != null) liveAmplitude.floatValue = amplitude.coerceIn(0.10f, 1.0f)
            liveMutedState.value = false
            JarvishServiceBridge.setOverlayPassThrough(false)

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && !Settings.canDrawOverlays(context)) {
                return false
            }

            // 0ms fast path when service is already alive: re-show/attach directly without waiting for Binder IPC
            val existing = activeInstance
            if (existing != null) {
                if (Looper.myLooper() == Looper.getMainLooper()) {
                    existing.ensureVisibleNow()
                } else {
                    mainHandler.post { existing.ensureVisibleNow() }
                }
                return true
            }

            val intent = Intent(context.applicationContext, JarvishInstantOrbService::class.java)
            return runCatching {
                context.applicationContext.startService(intent)
                true
            }.getOrDefault(false)
        }

        fun stop(context: Context) {
            isOrbAttachedState.value = false
            runCatching {
                context.applicationContext.stopService(
                    Intent(context.applicationContext, JarvishInstantOrbService::class.java),
                )
            }
        }
    }

    private lateinit var windowManager: WindowManager
    private var floatingView: ComposeView? = null
    private var dismissZoneView: ComposeView? = null
    private lateinit var params: WindowManager.LayoutParams

    private val isDraggingOrb = mutableStateOf(false)
    private val isOverDismissZone = mutableStateOf(false)
    private var lastHoverState = false

    private val lifecycleRegistry = LifecycleRegistry(this)
    private val savedStateController = SavedStateRegistryController.create(this)
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    override val lifecycle: Lifecycle get() = lifecycleRegistry
    override val savedStateRegistry: SavedStateRegistry get() = savedStateController.savedStateRegistry

    override fun onCreate() {
        super.onCreate()
        isRunning = true
        activeInstance = this
        savedStateController.performRestore(null)
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_CREATE)
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_START)
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_RESUME)

        // Attach immediately BEFORE starting flow collectors so frame 1 paints without delay
        attachInstantCloudOrb()
        observeBridgeState()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        ensureVisibleNow()
        return START_STICKY
    }

    private fun ensureVisibleNow() {
        JarvishServiceBridge.setOverlayPassThrough(false)
        val view = floatingView
        if (view == null || !view.isAttachedToWindow) {
            attachInstantCloudOrb()
            return
        }
        view.visibility = View.VISIBLE
        view.alpha = 1f
        if ((params.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE) != 0) {
            params.flags = params.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE.inv()
            runCatching { windowManager.updateViewLayout(view, params) }
        }
        isOrbAttachedState.value = true
        JarvishServiceBridge.setOverlayVisible(true)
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
            JarvishServiceBridge.autoPilotState.collectLatest { ap ->
                liveAutoPilotState.value = ap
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
        val existing = floatingView
        if (existing != null) {
            if (existing.isAttachedToWindow) {
                existing.visibility = View.VISIBLE
                existing.alpha = 1f
                isOrbAttachedState.value = true
                JarvishServiceBridge.setOverlayVisible(true)
                return
            }
            runCatching { windowManager.removeView(existing) }
            floatingView = null
        }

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
                val autoPilot by liveAutoPilotState

                val isOutputActive = mode.equals("SPEAKING", ignoreCase = true) ||
                    mode.equals("THINKING", ignoreCase = true)
                val visuallyMuted = muted && !isOutputActive

                Column(horizontalAlignment = Alignment.Start) {
                    GeminiReactiveCloudOrb(
                        mode = mode,
                        voiceAmplitude = if (visuallyMuted) 0.18f else amp,
                        orbSize = 92.dp,
                        emotion = emotion,
                        isMuted = visuallyMuted,
                        isScreenSharing = sharing,
                        enableGestures = true,
                        onTap = {
                            JarvishServiceBridge.setMicMuted(false)
                            liveMutedState.value = false
                            liveModeState.value = "LISTENING"
                            liveAmplitude.floatValue = 0.30f
                            if (JarvishServiceBridge.isAppInForeground.value) {
                                sendBroadcast(Intent(ACTION_ORB_TAPPED).setPackage(packageName))
                            } else {
                                com.example.services.JarvishCoreService.askVoice(this@JarvishInstantOrbService)
                            }
                        },
                        onDoubleTap = {
                            shutdownJarvishCompletely()
                        },
                        onLongPress = {
                            liveModeState.value = "THINKING"
                            liveAmplitude.floatValue = 0.42f
                            com.example.services.JarvishCoreService.askScreenVision(this@JarvishInstantOrbService)
                        },
                        onDragStart = {
                            lastHoverState = false
                            isOverDismissZone.value = false
                            isDraggingOrb.value = true
                            ensureDismissZoneAttached()
                        },
                        onDragEnd = {
                            val shouldClose = isOverDismissZone.value
                            isDraggingOrb.value = false
                            isOverDismissZone.value = false
                            lastHoverState = false
                            hideDismissZone()
                            if (shouldClose) {
                                shutdownJarvishCompletely()
                            }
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
                            // Check if dragged into bottom-center Gemini-style 'X' close zone
                            val orbCenterX = params.x + orbPx / 2f
                            val orbCenterY = params.y + orbPx / 2f
                            val zoneCenterX = dm.widthPixels / 2f
                            val zoneCenterY = dm.heightPixels - (110f * dm.density)
                            val hitRadius = 92f * dm.density
                            val dxZ = orbCenterX - zoneCenterX
                            val dyZ = orbCenterY - zoneCenterY
                            val hovering = (dxZ * dxZ + dyZ * dyZ) <= (hitRadius * hitRadius) ||
                                (orbCenterY >= dm.heightPixels - (150f * dm.density) && kotlin.math.abs(dxZ) <= 105f * dm.density)
                            if (hovering != lastHoverState) {
                                lastHoverState = hovering
                                isOverDismissZone.value = hovering
                                if (hovering) {
                                    floatingView?.performHapticFeedback(
                                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) HapticFeedbackConstants.CONFIRM
                                        else HapticFeedbackConstants.LONG_PRESS,
                                    )
                                }
                            }
                        },
                    )
                    if (autoPilot.isRunning) {
                        Spacer(modifier = Modifier.height(4.dp))
                        JarvishAutoPilotFloatingPill(
                            state = autoPilot,
                            onCycleSpeed = {
                                when {
                                    autoPilot.isAutoSpeed -> JarvishServiceBridge.setAutoPilotSpeedMultiplier(1, manualOverride = true)
                                    autoPilot.speedMultiplier >= 5 -> JarvishServiceBridge.setAutoPilotAutoSpeed(true)
                                    else -> JarvishServiceBridge.setAutoPilotSpeedMultiplier(autoPilot.speedMultiplier + 1, manualOverride = true)
                                }
                            },
                            onTogglePause = {
                                JarvishServiceBridge.onAutoPilotPauseToggleRequested?.invoke()
                            },
                            onStop = {
                                JarvishServiceBridge.onAutoPilotStopRequested?.invoke()
                            },
                        )
                    }
                }
            }
        }

        runCatching {
            windowManager.addView(view, params)
            floatingView = view
            isOrbAttachedState.value = true
            JarvishServiceBridge.setOverlayVisible(true)
        }.onFailure {
            isOrbAttachedState.value = false
        }
    }

    /**
     * Gemini-style bottom-center 'X' dismiss target rendered as a pass-through overlay window
     * only while the user drags the floating orb.
     */
    private fun ensureDismissZoneAttached() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && !Settings.canDrawOverlays(this)) return
        val existing = dismissZoneView
        if (existing != null && existing.isAttachedToWindow) {
            existing.visibility = View.VISIBLE
            return
        }

        val overlayType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }

        val dismissParams = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            overlayType,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            y = 0
        }

        val zoneView = ComposeView(this).apply {
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
            setViewTreeLifecycleOwner(this@JarvishInstantOrbService)
            setViewTreeSavedStateRegistryOwner(this@JarvishInstantOrbService)
            setContent {
                val dragging by isDraggingOrb
                val hovering by isOverDismissZone
                val alpha by animateFloatAsState(
                    targetValue = if (dragging) 1f else 0f,
                    animationSpec = spring(dampingRatio = 0.8f, stiffness = 500f),
                    label = "dismiss_alpha",
                )
                val circleSize by animateDpAsState(
                    targetValue = if (hovering) 76.dp else 62.dp,
                    animationSpec = spring(dampingRatio = 0.6f, stiffness = 520f),
                    label = "dismiss_size",
                )
                val bgColor by animateColorAsState(
                    targetValue = if (hovering) Color(0xFFEF4444) else Color(0xD80F172A),
                    label = "dismiss_bg",
                )
                val borderColor by animateColorAsState(
                    targetValue = if (hovering) Color(0xFFFCA5A5) else Color(0x80FFFFFF),
                    label = "dismiss_border",
                )

                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .alpha(alpha)
                        .background(
                            Brush.verticalGradient(
                                colors = listOf(Color.Transparent, Color(0x99000000)),
                            ),
                        )
                        .padding(top = 48.dp, bottom = 52.dp)
                        .testTag("floating_orb_dismiss_zone"),
                    contentAlignment = Alignment.Center,
                ) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Surface(
                            shape = RoundedCornerShape(14.dp),
                            color = if (hovering) Color(0xFFDC2626) else Color(0xCC0F172A),
                        ) {
                            Text(
                                text = if (hovering) "Chhod dein — Jarvish Band" else "Band karne ke liye yahan layein",
                                color = Color.White,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold,
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
                            )
                        }
                        Surface(
                            modifier = Modifier.size(circleSize),
                            shape = CircleShape,
                            color = bgColor,
                            border = BorderStroke(if (hovering) 2.5.dp else 1.5.dp, borderColor),
                            shadowElevation = 10.dp,
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(
                                    imageVector = Icons.Rounded.Close,
                                    contentDescription = "Jarvish band karne ka X button",
                                    tint = Color.White,
                                    modifier = Modifier.size(if (hovering) 34.dp else 28.dp),
                                )
                            }
                        }
                    }
                }
            }
        }

        runCatching {
            windowManager.addView(zoneView, dismissParams)
            dismissZoneView = zoneView
        }
    }

    private fun hideDismissZone() {
        dismissZoneView?.visibility = View.GONE
    }

    /**
     * Cleanly stops Auto-Pilot, Screen Share, Mic/Core Service, removes overlays, and closes Jarvish.
     */
    private fun shutdownJarvishCompletely() {
        runCatching { JarvishServiceBridge.onAutoPilotStopRequested?.invoke() }
        runCatching { JarvishServiceBridge.onStopScreenShareRequested?.invoke() }
        runCatching { JarvishServiceBridge.setMicMuted(true) }
        runCatching { JarvishServiceBridge.onMuteToggleRequested?.invoke(true) }
        runCatching { JarvishServiceBridge.onStopCoreRequested?.invoke() }
        runCatching {
            stopService(Intent(applicationContext, com.example.services.JarvishScreenCaptureService::class.java))
        }
        runCatching {
            stopService(Intent(applicationContext, com.example.services.JarvishCoreService::class.java))
        }
        isDraggingOrb.value = false
        isOverDismissZone.value = false
        hideDismissZone()
        stopSelf()
    }

    override fun onDestroy() {
        isRunning = false
        if (activeInstance === this) activeInstance = null
        isOrbAttachedState.value = false
        serviceScope.cancel()
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_PAUSE)
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_STOP)
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_DESTROY)
        dismissZoneView?.let { zone ->
            runCatching { windowManager.removeView(zone) }
        }
        dismissZoneView = null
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
