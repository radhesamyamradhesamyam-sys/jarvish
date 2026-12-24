package com.example.services

import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.os.Build
import android.os.IBinder
import android.provider.Settings
import android.util.TypedValue
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import com.example.MainActivity
import com.example.R
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlin.math.abs

/**
 * 3-stage floating overlay service for Jarvish matching the minimalist frosted cloud aesthetic:
 *  - Stage 1: Minimized free-draggable circular Cloud Orb (66dp x 66dp)
 *  - Stage 2: Expanded row of 5 separate floating white controls directly over the screen:
 *             [ + ]  [ Screen Share ]  [ Center Cloud Pill ]  [ Mic ]  [ X ]
 *  - Stage 3: Floating '+' Attachment Popup Card (Camera | Screen Share | Photos)
 *
 * Both minimized and expanded cloud orbs react smoothly in real time to live microphone RMS
 * voice amplitude streamed via JarvishServiceBridge.
 */
class JarvishFloatingOverlayService : Service() {

    private val exceptionHandler = CoroutineExceptionHandler { _, throwable ->
        android.util.Log.e("JarvishOverlay", "Unhandled overlay coroutine error", throwable)
    }
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate + exceptionHandler)

    private lateinit var windowManager: WindowManager
    private lateinit var layoutParams: WindowManager.LayoutParams

    private var rootContainer: FrameLayout? = null
    private var minimizedOrb: JarvishCloudOrbView? = null
    private var centerExpandedOrb: JarvishCloudOrbView? = null
    private var expandedStack: LinearLayout? = null
    private var expandedBar: LinearLayout? = null
    private var plusPopupCard: LinearLayout? = null
    private var screenShareButton: ImageButton? = null
    private var micButton: ImageButton? = null
    private var popupScreenShareIcon: ImageView? = null
    private var popupScreenShareLabel: TextView? = null

    private var isExpanded = false
    private var isPopupVisible = false
    private var screenWidth = 0
    private var screenHeight = 0
    private var savedX = 0
    private var savedY = 0
    private var savedXRatio = 0.85f
    private var savedYRatio = 0.78f

    private val decelerate = DecelerateInterpolator()

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && !Settings.canDrawOverlays(this)) {
            stopSelf()
            return
        }
        windowManager = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        updateScreenBounds()
        savedX = (screenWidth - dp(84)).coerceAtLeast(0)
        savedY = (screenHeight - dp(160)).coerceAtLeast(dp(40))
        setupFloatingUI()
        observeBridgeState()
        JarvishServiceBridge.setOverlayVisible(true)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && !Settings.canDrawOverlays(this)) {
            stopSelf()
            return START_NOT_STICKY
        }
        if (intent?.action == ACTION_EXPAND) {
            expandControls()
        }
        return START_STICKY
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        updateScreenBounds()
        val root = rootContainer ?: return
        val maxX = (screenWidth - dp(ORB_SIZE_DP)).coerceAtLeast(0)
        val maxY = (screenHeight - dp(96)).coerceAtLeast(dp(24))
        savedX = (savedXRatio * screenWidth).toInt().coerceIn(0, maxX)
        savedY = (savedYRatio * screenHeight).toInt().coerceIn(dp(24), maxY)
        if (!isExpanded) {
            layoutParams.x = savedX
            layoutParams.y = savedY
            runCatching { windowManager.updateViewLayout(root, layoutParams) }
        } else {
            layoutParams.x = 0
            layoutParams.y = expandedWindowY()
            layoutParams.width = WindowManager.LayoutParams.MATCH_PARENT
            runCatching { windowManager.updateViewLayout(root, layoutParams) }
        }
    }

    private fun updateScreenBounds() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val bounds = windowManager.currentWindowMetrics.bounds
            screenWidth = bounds.width()
            screenHeight = bounds.height()
        } else {
            val metrics = resources.displayMetrics
            screenWidth = metrics.widthPixels
            screenHeight = metrics.heightPixels
        }
    }

    private fun expandedWindowY(): Int {
        val bottomClearance = if (isPopupVisible) dp(224) else dp(104)
        return (screenHeight - bottomClearance).coerceAtLeast(dp(40))
    }

    private fun setupFloatingUI() {
        val layoutFlag = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }

        layoutParams = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            layoutFlag,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = savedX
            y = savedY
        }

        val root = FrameLayout(this).apply {
            clipChildren = false
            clipToPadding = false
        }

        // STAGE 1: Minimized Free-Draggable Cloud Circle (66dp x 66dp)
        val orb = JarvishCloudOrbView(this).apply {
            contentDescription = getString(R.string.cd_jarvish_core)
            elevation = 0f
        }
        root.addView(orb, FrameLayout.LayoutParams(dp(ORB_SIZE_DP), dp(ORB_SIZE_DP)))
        minimizedOrb = orb

        // STAGE 2 + STAGE 3 stack: Popup Card above the 5 separate floating controls
        val stack = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            visibility = View.GONE
            clipChildren = false
            clipToPadding = false
            setPadding(dp(12), dp(6), dp(12), dp(10))
        }

        // STAGE 3: '+' Attachment Popup Card (Camera | Screen share | Photos)
        val popup = buildPlusPopupSheet().apply {
            visibility = View.GONE
        }
        val popupLp = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT,
        ).apply {
            setMargins(dp(4), 0, dp(4), dp(14))
        }
        stack.addView(popup, popupLp)
        plusPopupCard = popup

        // STAGE 2: 5 Separate Floating White Controls ([+] [Screen] [Cloud Pill] [Mic] [X])
        val bar = buildExpandedControls()
        stack.addView(
            bar,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ),
        )
        expandedBar = bar

        root.addView(
            stack,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
            ),
        )
        expandedStack = stack

        rootContainer = root
        attachFreeDragListener(orb)

        runCatching {
            windowManager.addView(root, layoutParams)
        }.onFailure {
            stopSelf()
        }
    }

    private fun buildExpandedControls(): LinearLayout {
        // Transparent horizontal row holding 5 distinct floating frosted white elements
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            clipChildren = false
            clipToPadding = false
            setPadding(dp(4), dp(4), dp(4), dp(4))
        }

        // 1. '+' Button -> Toggle Stage 3 Popup Card
        bar.addView(
            createCircleButton(
                iconRes = R.drawable.ic_orb_add,
                contentDesc = getString(R.string.floating_orb_add),
                bgColor = Color.argb(248, 255, 255, 255),
                iconTint = Color.parseColor("#111827"),
            ) {
                togglePlusPopup()
            },
        )

        // 2. Screen Share / Screen Vision Button -> Instant Screen Vision while sharing, else MediaProjection consent
        val shareBtn = createCircleButton(
            iconRes = R.drawable.ic_orb_screen_share,
            contentDesc = getString(R.string.floating_orb_screen_share),
            bgColor = Color.argb(248, 255, 255, 255),
            iconTint = Color.parseColor("#111827"),
        ) {
            hidePlusPopup()
            if (JarvishServiceBridge.isScreenSharing.value) {
                JarvishCoreService.askScreenVision(this)
            } else {
                dispatchAppAction(OVERLAY_ACTION_SCREEN_SHARE)
                collapseToMinimizedCircle()
            }
        }
        screenShareButton = shareBtn
        bar.addView(shareBtn)

        // Flexible spacer keeping the center cloud pill perfectly centered
        bar.addView(View(this).apply { layoutParams = LinearLayout.LayoutParams(0, 1, 1f) })

        // 3. Center Glowing Cloud Pill (114dp x 58dp) -> Tap to collapse back to Stage 1 Circle
        val centerOrb = JarvishCloudOrbView(this).apply {
            contentDescription = getString(R.string.floating_orb_collapse)
            elevation = 0f
            isClickable = true
            isFocusable = true
            setOnClickListener {
                performLightHaptic(it)
                collapseToMinimizedCircle()
            }
        }
        val centerLp = LinearLayout.LayoutParams(dp(114), dp(58)).apply {
            setMargins(dp(4), 0, dp(4), 0)
        }
        centerExpandedOrb = centerOrb
        bar.addView(centerOrb, centerLp)

        // Flexible spacer mirroring left side
        bar.addView(View(this).apply { layoutParams = LinearLayout.LayoutParams(0, 1, 1f) })

        // 4. Mic Button -> Toggle real live listening & amplitude reactivity
        val micBtn = createCircleButton(
            iconRes = R.drawable.ic_orb_mic,
            contentDesc = getString(R.string.cd_voice_input),
            bgColor = Color.argb(248, 255, 255, 255),
            iconTint = Color.parseColor("#111827"),
        ) {
            toggleVoiceListening()
        }
        micButton = micBtn
        bar.addView(micBtn)

        // 5. Close ('X') Button -> Stop Overlay Service
        bar.addView(
            createCircleButton(
                iconRes = R.drawable.ic_orb_close,
                contentDesc = getString(R.string.floating_orb_close),
                bgColor = Color.argb(248, 255, 255, 255),
                iconTint = Color.parseColor("#111827"),
            ) {
                hidePlusPopup()
                stopSelf()
            },
        )

        return bar
    }

    private fun buildPlusPopupSheet(): LinearLayout {
        val sheet = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            elevation = dp(12).toFloat()
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(26).toFloat()
                setColor(Color.parseColor("#F8FAFC"))
                setStroke(dp(1), Color.parseColor("#E2E8F0"))
            }
            setPadding(dp(16), dp(16), dp(16), dp(16))
        }

        sheet.addView(
            createPopupItem(
                label = getString(R.string.floating_orb_camera),
                iconRes = R.drawable.ic_orb_camera,
            ) {
                hidePlusPopup()
                dispatchAppAction(OVERLAY_ACTION_CAMERA)
                collapseToMinimizedCircle()
            },
        )

        val shareItem = createPopupItem(
            label = getString(R.string.floating_orb_screen_share),
            iconRes = R.drawable.ic_orb_screen_share,
        ) {
            hidePlusPopup()
            if (JarvishServiceBridge.isScreenSharing.value) {
                JarvishScreenCaptureService.stop(this)
                JarvishServiceBridge.onStopScreenShareRequested?.invoke()
            } else {
                dispatchAppAction(OVERLAY_ACTION_SCREEN_SHARE)
                collapseToMinimizedCircle()
            }
        }
        popupScreenShareIcon = shareItem.findViewWithTag(TAG_POPUP_ICON)
        popupScreenShareLabel = shareItem.findViewWithTag(TAG_POPUP_LABEL)
        sheet.addView(shareItem)

        sheet.addView(
            createPopupItem(
                label = getString(R.string.floating_orb_photos),
                iconRes = R.drawable.ic_orb_photos,
            ) {
                hidePlusPopup()
                dispatchAppAction(OVERLAY_ACTION_PHOTOS)
                collapseToMinimizedCircle()
            },
        )

        sheet.addView(
            createPopupItem(
                label = getString(R.string.floating_orb_touch_mapper),
                iconRes = R.drawable.ic_orb_touch_mapper,
            ) {
                hidePlusPopup()
                collapseToMinimizedCircle()
                JarvishMultiTouchMapper.getInstance(this).showMapper()
            },
        )

        return sheet
    }

    private fun createPopupItem(
        label: String,
        iconRes: Int,
        onClick: () -> Unit,
    ): LinearLayout {
        val item = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            isClickable = true
            isFocusable = true
            layoutParams = LinearLayout.LayoutParams(
                0,
                LinearLayout.LayoutParams.WRAP_CONTENT,
                1f,
            )
            setPadding(dp(6), dp(4), dp(6), dp(4))
            setOnClickListener {
                performLightHaptic(it)
                onClick()
            }
        }

        val circleFrame = FrameLayout(this).apply {
            background = makeCircleRipple(Color.parseColor("#EEF2F6"))
            layoutParams = LinearLayout.LayoutParams(dp(52), dp(52))
        }
        val icon = ImageView(this).apply {
            tag = TAG_POPUP_ICON
            setImageResource(iconRes)
            setColorFilter(Color.parseColor("#111827"))
            contentDescription = label
        }
        circleFrame.addView(icon, FrameLayout.LayoutParams(dp(24), dp(24), Gravity.CENTER))

        val tv = TextView(this).apply {
            tag = TAG_POPUP_LABEL
            text = label
            setTextColor(Color.parseColor("#111827"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply {
                topMargin = dp(6)
            }
        }

        item.addView(circleFrame)
        item.addView(tv)
        return item
    }

    private fun createCircleButton(
        iconRes: Int,
        contentDesc: String,
        bgColor: Int,
        iconTint: Int,
        onClick: () -> Unit,
    ): ImageButton {
        return ImageButton(this).apply {
            setImageResource(iconRes)
            setColorFilter(iconTint)
            contentDescription = contentDesc
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            elevation = dp(10).toFloat()
            background = makeCircleRipple(bgColor)
            val lp = LinearLayout.LayoutParams(dp(50), dp(50)).apply {
                setMargins(dp(4), 0, dp(4), 0)
            }
            layoutParams = lp
            setOnClickListener {
                performLightHaptic(it)
                onClick()
            }
        }
    }

    private fun makeCircleRipple(fillColor: Int): RippleDrawable {
        val content = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(fillColor)
        }
        val mask = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(Color.WHITE)
        }
        return RippleDrawable(
            ColorStateList.valueOf(Color.argb(42, 0, 180, 216)),
            content,
            mask,
        )
    }

    private fun toggleVoiceListening() {
        val currentlyMuted = JarvishServiceBridge.isMicMuted.value
        val currentlyActive = JarvishServiceBridge.isVoiceActive.value

        if (!currentlyMuted && currentlyActive) {
            // Pause live mic loop
            JarvishServiceBridge.setMicMuted(true)
            JarvishServiceBridge.onMuteToggleRequested?.invoke(true)
            JarvishServiceBridge.setVoiceAmplitude(0f)
            JarvishServiceBridge.setVoiceActive(false)
        } else {
            // Unmute and kick off real speech loop directly over the active external app:
            // use MainActivity callback only when foregrounded; otherwise run via JarvishCoreService
            // so Android 12+ background mic capture and JarvishAccessibilityService work seamlessly.
            JarvishServiceBridge.setMicMuted(false)
            JarvishServiceBridge.onMuteToggleRequested?.invoke(false)
            JarvishServiceBridge.setVoiceActive(true)
            JarvishServiceBridge.setVoiceAmplitude(0.32f)
            val callback = JarvishServiceBridge.onVoiceAskRequested
            if (JarvishServiceBridge.isAppInForeground.value && callback != null) {
                callback.invoke()
            } else {
                JarvishCoreService.askVoice(this)
            }
        }
    }

    // Free drag anywhere inside screen bounds + smooth tap detection to expand controls
    private fun attachFreeDragListener(target: View) {
        var initialX = 0
        var initialY = 0
        var initialTouchX = 0f
        var initialTouchY = 0f
        var isDragging = false
        val slopPx = dp(10)

        target.setOnTouchListener { view, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    initialX = layoutParams.x
                    initialY = layoutParams.y
                    initialTouchX = event.rawX
                    initialTouchY = event.rawY
                    isDragging = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = (event.rawX - initialTouchX).toInt()
                    val dy = (event.rawY - initialTouchY).toInt()
                    if (abs(dx) > slopPx || abs(dy) > slopPx) {
                        isDragging = true
                    }
                    val maxX = (screenWidth - dp(ORB_SIZE_DP)).coerceAtLeast(0)
                    val maxY = (screenHeight - dp(92)).coerceAtLeast(dp(24))
                    val nextX = (initialX + dx).coerceIn(0, maxX)
                    val nextY = (initialY + dy).coerceIn(dp(24), maxY)
                    layoutParams.x = nextX
                    layoutParams.y = nextY
                    savedX = nextX
                    savedY = nextY
                    savedXRatio = (nextX.toFloat() / screenWidth.coerceAtLeast(1)).coerceIn(0f, 1f)
                    savedYRatio = (nextY.toFloat() / screenHeight.coerceAtLeast(1)).coerceIn(0f, 1f)
                    rootContainer?.let { root ->
                        runCatching { windowManager.updateViewLayout(root, layoutParams) }
                    }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (!isDragging) {
                        performLightHaptic(view)
                        expandControls()
                    }
                    true
                }
                else -> false
            }
        }
    }

    private fun expandControls() {
        if (isExpanded) return
        val root = rootContainer ?: return
        val orb = minimizedOrb ?: return
        val stack = expandedStack ?: return
        val bar = expandedBar ?: return

        isExpanded = true
        isPopupVisible = false
        plusPopupCard?.visibility = View.GONE

        orb.visibility = View.GONE
        stack.visibility = View.VISIBLE
        bar.alpha = 0f
        bar.scaleX = 0.85f
        bar.scaleY = 0.85f
        bar.translationY = dp(18).toFloat()

        updateScreenBounds()
        layoutParams.width = WindowManager.LayoutParams.MATCH_PARENT
        layoutParams.x = 0
        layoutParams.y = expandedWindowY()
        runCatching { windowManager.updateViewLayout(root, layoutParams) }

        bar.animate()
            .alpha(1f)
            .scaleX(1f)
            .scaleY(1f)
            .translationY(0f)
            .setDuration(220L)
            .setInterpolator(decelerate)
            .start()
    }

    private fun collapseToMinimizedCircle() {
        if (!isExpanded) return
        val root = rootContainer ?: return
        val orb = minimizedOrb ?: return
        val stack = expandedStack ?: return
        val bar = expandedBar ?: return

        isExpanded = false
        hidePlusPopup()

        bar.animate().cancel()
        stack.visibility = View.GONE
        orb.visibility = View.VISIBLE
        orb.alpha = 0f
        orb.scaleX = 0.82f
        orb.scaleY = 0.82f

        updateScreenBounds()
        layoutParams.width = WindowManager.LayoutParams.WRAP_CONTENT
        layoutParams.x = savedX.coerceIn(0, (screenWidth - dp(ORB_SIZE_DP)).coerceAtLeast(0))
        layoutParams.y = savedY.coerceIn(dp(24), (screenHeight - dp(92)).coerceAtLeast(dp(24)))
        runCatching { windowManager.updateViewLayout(root, layoutParams) }

        orb.animate()
            .alpha(1f)
            .scaleX(1f)
            .scaleY(1f)
            .setDuration(200L)
            .setInterpolator(decelerate)
            .start()
    }

    private fun togglePlusPopup() {
        val popup = plusPopupCard ?: return
        val root = rootContainer ?: return
        isPopupVisible = !isPopupVisible
        if (isPopupVisible) {
            updateScreenBounds()
            layoutParams.y = expandedWindowY()
            runCatching { windowManager.updateViewLayout(root, layoutParams) }

            popup.visibility = View.VISIBLE
            popup.alpha = 0f
            popup.scaleX = 0.9f
            popup.scaleY = 0.9f
            popup.translationY = dp(14).toFloat()
            popup.animate()
                .alpha(1f)
                .scaleX(1f)
                .scaleY(1f)
                .translationY(0f)
                .setDuration(190L)
                .setInterpolator(decelerate)
                .start()
        } else {
            hidePlusPopup()
        }
    }

    private fun hidePlusPopup() {
        val popup = plusPopupCard ?: return
        val root = rootContainer ?: return
        if (popup.visibility != View.VISIBLE && !isPopupVisible) return
        isPopupVisible = false
        popup.animate().cancel()
        popup.visibility = View.GONE
        if (isExpanded) {
            layoutParams.y = expandedWindowY()
            runCatching { windowManager.updateViewLayout(root, layoutParams) }
        }
    }

    private fun dispatchAppAction(action: String) {
        JarvishServiceBridge.requestOverlayAction(action)
        val openIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
            putExtra(EXTRA_OVERLAY_ACTION, action)
        }
        runCatching { startActivity(openIntent) }
    }

    private fun observeBridgeState() {
        serviceScope.launch {
            JarvishServiceBridge.voiceAmplitude.collectLatest { amp ->
                minimizedOrb?.setVoiceAmplitude(amp)
                centerExpandedOrb?.setVoiceAmplitude(amp)
            }
        }
        serviceScope.launch {
            JarvishServiceBridge.isMicMuted.collectLatest { muted ->
                minimizedOrb?.isMuted = muted
                centerExpandedOrb?.isMuted = muted
                updateMicVisual(muted, JarvishServiceBridge.isVoiceActive.value)
            }
        }
        serviceScope.launch {
            JarvishServiceBridge.isVoiceActive.collectLatest { active ->
                updateMicVisual(JarvishServiceBridge.isMicMuted.value, active)
            }
        }
        serviceScope.launch {
            JarvishServiceBridge.liveEmotion.collectLatest { emotion ->
                minimizedOrb?.emotion = emotion
                centerExpandedOrb?.emotion = emotion
            }
        }
        serviceScope.launch {
            JarvishServiceBridge.isScreenSharing.collectLatest { sharing ->
                minimizedOrb?.isScreenSharing = sharing
                centerExpandedOrb?.isScreenSharing = sharing
                screenShareButton?.apply {
                    contentDescription = getString(
                        if (sharing) R.string.floating_orb_screen_vision else R.string.floating_orb_screen_share,
                    )
                    setColorFilter(if (sharing) Color.WHITE else Color.parseColor("#111827"))
                    background = makeCircleRipple(
                        if (sharing) Color.parseColor("#00B4D8") else Color.argb(248, 255, 255, 255),
                    )
                }
                popupScreenShareIcon?.setColorFilter(
                    if (sharing) Color.parseColor("#00B4D8") else Color.parseColor("#111827"),
                )
                popupScreenShareLabel?.text = getString(
                    if (sharing) R.string.floating_orb_stop_share else R.string.floating_orb_screen_share,
                )
            }
        }
        serviceScope.launch {
            JarvishServiceBridge.overlayPassThrough.collectLatest { passThrough ->
                val root = rootContainer ?: return@collectLatest
                val hasFlag = (layoutParams.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE) != 0
                if (passThrough && !hasFlag) {
                    layoutParams.flags = layoutParams.flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                    runCatching { windowManager.updateViewLayout(root, layoutParams) }
                } else if (!passThrough && hasFlag) {
                    layoutParams.flags = layoutParams.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE.inv()
                    runCatching { windowManager.updateViewLayout(root, layoutParams) }
                }
            }
        }
    }

    private fun updateMicVisual(muted: Boolean, active: Boolean) {
        micButton?.apply {
            setImageResource(if (muted) R.drawable.ic_orb_mic_off else R.drawable.ic_orb_mic)
            when {
                muted -> {
                    setColorFilter(Color.parseColor("#EF4444"))
                    background = makeCircleRipple(Color.parseColor("#FEE2E2"))
                    contentDescription = getString(R.string.floating_orb_unmute)
                }
                active -> {
                    setColorFilter(Color.parseColor("#0284C7"))
                    background = makeCircleRipple(Color.parseColor("#E0F2FE"))
                    contentDescription = getString(R.string.floating_orb_mute)
                }
                else -> {
                    setColorFilter(Color.parseColor("#111827"))
                    background = makeCircleRipple(Color.argb(248, 255, 255, 255))
                    contentDescription = getString(R.string.cd_voice_input)
                }
            }
        }
    }

    private fun performLightHaptic(view: View) {
        val flag = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            HapticFeedbackConstants.TEXT_HANDLE_MOVE
        } else {
            HapticFeedbackConstants.CLOCK_TICK
        }
        view.performHapticFeedback(flag)
    }

    private fun dp(value: Int): Int =
        TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            value.toFloat(),
            resources.displayMetrics,
        ).toInt()

    override fun onDestroy() {
        serviceScope.cancel()
        JarvishMultiTouchMapper.getInstance(this).onDestroy()
        minimizedOrb?.stopAnimation()
        centerExpandedOrb?.stopAnimation()
        rootContainer?.let { view ->
            runCatching { windowManager.removeView(view) }
        }
        rootContainer = null
        expandedStack = null
        expandedBar = null
        plusPopupCard = null
        minimizedOrb = null
        centerExpandedOrb = null
        screenShareButton = null
        micButton = null
        popupScreenShareIcon = null
        popupScreenShareLabel = null
        JarvishServiceBridge.setVoiceAmplitude(0f)
        JarvishServiceBridge.setVoiceActive(false)
        JarvishServiceBridge.setOverlayVisible(false)
        super.onDestroy()
    }

    companion object {
        private const val ORB_SIZE_DP = 84
        private const val TAG_POPUP_ICON = "popup_icon"
        private const val TAG_POPUP_LABEL = "popup_label"

        const val ACTION_STOP = "com.example.action.OVERLAY_STOP"
        const val ACTION_EXPAND = "com.example.action.OVERLAY_EXPAND"

        const val EXTRA_OVERLAY_ACTION = "com.example.extra.OVERLAY_ACTION"
        const val OVERLAY_ACTION_CAMERA = "camera"
        const val OVERLAY_ACTION_PHOTOS = "photos"
        const val OVERLAY_ACTION_SCREEN_SHARE = "screen_share"
        const val OVERLAY_ACTION_OPEN_APP = "open_app"

        @JvmStatic
        fun start(context: Context): Boolean {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && !Settings.canDrawOverlays(context)) {
                return false
            }
            val intent = Intent(context, JarvishFloatingOverlayService::class.java)
            runCatching { context.startService(intent) }.onFailure { return false }
            return true
        }

        @JvmStatic
        fun stop(context: Context) {
            val intent = Intent(context, JarvishFloatingOverlayService::class.java).apply {
                action = ACTION_STOP
            }
            runCatching { context.stopService(intent) }
        }
    }
}
