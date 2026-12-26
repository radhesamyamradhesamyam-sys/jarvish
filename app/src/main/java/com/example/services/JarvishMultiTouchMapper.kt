package com.example.services

import android.content.ComponentCallbacks
import android.content.Context
import android.content.SharedPreferences
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.TypedValue
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import com.example.R
import com.example.UshaSystemPermissions
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject

data class MultiTouchRunResult(
    val executed: Boolean,
    val pointCount: Int,
    val message: String,
    val missingAccessibility: Boolean = false,
)

/**
 * Interactive floating Multi-Touch Mapper overlay for Jarvish:
 *  - Shows a sleek floating cyan-bordered control strip (+ Point | Run | Save | X)
 *  - Lets the user drag up to 5 numbered touch markers (1..5) anywhere over any external app
 *  - Persists exact center coordinates in SharedPreferences ("jarvish_multitouch_points")
 *  - Dispatches simultaneous taps across all saved coordinates via JarvishAccessibilityService
 */
class JarvishMultiTouchMapper private constructor(context: Context) {

    private val appContext: Context = context.applicationContext
    private val windowManager: WindowManager =
        appContext.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val prefs: SharedPreferences =
        appContext.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
    private val mainHandler = Handler(Looper.getMainLooper())
    private val loopHandler = Handler(Looper.getMainLooper())

    private val markerViews = ArrayList<TextView>()
    private val markerParams = ArrayList<WindowManager.LayoutParams>()
    private val markerRatios = ArrayList<Pair<Float, Float>>()
    private var controlStrip: LinearLayout? = null
    private var stripParams: WindowManager.LayoutParams? = null
    private var loopButton: TextView? = null
    private var isConfigListenerRegistered = false
    private val mapperScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var passThroughJob: Job? = null

    private val configCallbacks = object : ComponentCallbacks {
        override fun onConfigurationChanged(newConfig: Configuration) {
            if (isMapperVisible) {
                mainHandler.post { repositionOverlaysForCurrentBounds() }
            }
        }

        @Deprecated("Deprecated in Java")
        override fun onLowMemory() = Unit
    }

    @Volatile
    var isMapperVisible: Boolean = false
        private set

    @Volatile
    var isLoopRunning: Boolean = false
        private set

    private var loopIntervalMs: Long = DEFAULT_LOOP_INTERVAL_MS

    private val restoreMarkersRunnable = Runnable {
        if (!isLoopRunning && !JarvishServiceBridge.overlayPassThrough.value) {
            applyMarkersPassThrough(false)
        }
    }

    private val repeatRunnable = object : Runnable {
        override fun run() {
            if (!isLoopRunning) return
            val result = executeSavedMultiTouch()
            if (result.missingAccessibility) {
                stopRepeatLoop(showToast = false)
                return
            }
            loopHandler.postDelayed(this, loopIntervalMs)
        }
    }

    fun setSpeedMultiplier(multiplier: Int) {
        val clamped = multiplier.coerceIn(1, 5)
        loopIntervalMs = (DEFAULT_LOOP_INTERVAL_MS / clamped).coerceAtLeast(MIN_LOOP_INTERVAL_MS)
    }

    fun canShowOverlay(): Boolean = UshaSystemPermissions.canDrawOverlays(appContext)

    /**
     * Opens the draggable Touch Mapper overlay over any active screen.
     * Safe to call from background threads.
     */
    fun showMapper(): Boolean {
        if (!canShowOverlay()) {
            mainHandler.post {
                Toast.makeText(
                    appContext,
                    "Touch Mapper ke liye Overlay optional hai (Settings se kabhi bhi ON karein).",
                    Toast.LENGTH_SHORT,
                ).show()
            }
            return false
        }
        if (Looper.myLooper() == Looper.getMainLooper()) {
            showMapperOnMain()
        } else {
            mainHandler.post { showMapperOnMain() }
        }
        return true
    }

    private fun showMapperOnMain() {
        if (isMapperVisible) return
        isMapperVisible = true

        val overlayFlag = overlayWindowType()

        // Top Floating Control Strip (+ Point | ▶ Run | Loop/Stop | Save | ✕)
        val strip = LinearLayout(appContext).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(6), dp(4), dp(6), dp(4))
            elevation = dp(14).toFloat()
            background = GradientDrawable().apply {
                cornerRadius = dp(26).toFloat()
                setColor(Color.parseColor("#EE060B14"))
                setStroke(dp(1).coerceAtLeast(2), Color.parseColor("#00E5FF"))
            }
        }

        strip.addView(
            createActionLabel(appContext.getString(R.string.mapper_add_point), "#00E5FF") {
                addTouchPoint(dp(150), dp(350))
            },
        )
        strip.addView(
            createActionLabel(appContext.getString(R.string.mapper_run), "#22C55E") {
                val res = executeSavedMultiTouch()
                if (!res.executed) {
                    Toast.makeText(appContext, res.message, Toast.LENGTH_SHORT).show()
                }
            },
        )
        val loopBtn = createActionLabel(
            text = appContext.getString(if (isLoopRunning) R.string.mapper_stop else R.string.mapper_loop),
            colorHex = if (isLoopRunning) "#EF4444" else "#FBBF24",
            contentDesc = appContext.getString(
                if (isLoopRunning) R.string.mapper_stop_cd else R.string.mapper_loop_cd,
            ),
        ) {
            if (isLoopRunning) {
                stopRepeatLoop()
            } else {
                startRepeatLoop(DEFAULT_LOOP_INTERVAL_MS)
            }
        }
        loopButton = loopBtn
        strip.addView(loopBtn)
        strip.addView(
            createActionLabel(appContext.getString(R.string.mapper_save), "#FFFFFF") {
                savePoints()
            },
        )
        strip.addView(
            createActionLabel("✕", "#EF4444", contentDesc = appContext.getString(R.string.mapper_close_cd)) {
                hideMapper()
            },
        )

        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            overlayFlag,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            y = dp(48)
        }

        stripParams = lp
        controlStrip = strip
        attachStripDragListener(strip, lp)

        val added = runCatching {
            windowManager.addView(strip, lp)
        }.isSuccess
        if (!added) {
            isMapperVisible = false
            controlStrip = null
            stripParams = null
            return
        }

        registerConfigCallbacks()
        startPassThroughObserver()

        // Load previously saved coordinates or start with 2 default draggable points
        if (!loadSavedPoints()) {
            addTouchPoint(dp(110), dp(420))
            addTouchPoint(dp(250), dp(420))
        }
    }

    private fun startPassThroughObserver() {
        passThroughJob?.cancel()
        passThroughJob = mapperScope.launch {
            JarvishServiceBridge.overlayPassThrough.collectLatest { passThrough ->
                applyMarkersPassThrough(passThrough || isLoopRunning)
            }
        }
    }

    private fun applyMarkersPassThrough(passThrough: Boolean) {
        val views = synchronized(markerViews) { markerViews.toList() }
        val paramsList = synchronized(markerParams) { markerParams.toList() }
        for (i in views.indices) {
            val view = views[i]
            val lp = paramsList.getOrNull(i) ?: continue
            val hasFlag = (lp.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE) != 0
            if (passThrough && !hasFlag) {
                lp.flags = lp.flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                view.alpha = 0.45f
                runCatching { windowManager.updateViewLayout(view, lp) }
            } else if (!passThrough && hasFlag) {
                lp.flags = lp.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE.inv()
                view.alpha = 1.0f
                runCatching { windowManager.updateViewLayout(view, lp) }
            }
        }
    }

    /**
     * Adds a free-draggable numbered circular touch marker (1..5) at the given top-left coordinates.
     */
    fun addTouchPoint(startX: Int, startY: Int) {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            mainHandler.post { addTouchPoint(startX, startY) }
            return
        }
        if (markerViews.size >= MAX_POINTS) {
            Toast.makeText(appContext, "Maximum $MAX_POINTS touch points allowed", Toast.LENGTH_SHORT).show()
            return
        }

        val index = markerViews.size + 1
        val markerSizePx = dp(MARKER_SIZE_DP)
        val marker = TextView(appContext).apply {
            text = index.toString()
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            gravity = Gravity.CENTER
            contentDescription = "Touch point $index"
            elevation = dp(12).toFloat()
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.parseColor("#AA00B4D8"))
                setStroke(dp(2).coerceAtLeast(3), Color.parseColor("#00E5FF"))
            }
        }

        val (screenW, screenH) = currentScreenBounds()
        val markerIdx = markerViews.size
        val clampedX = startX.coerceIn(0, (screenW - markerSizePx).coerceAtLeast(0))
        val clampedY = startY.coerceIn(0, (screenH - markerSizePx).coerceAtLeast(0))
        val lp = WindowManager.LayoutParams(
            markerSizePx,
            markerSizePx,
            overlayWindowType(),
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = clampedX
            y = clampedY
        }

        marker.setOnTouchListener(object : View.OnTouchListener {
            private var initX = 0
            private var initY = 0
            private var touchX = 0f
            private var touchY = 0f

            override fun onTouch(v: View, event: MotionEvent): Boolean {
                val (w, h) = currentScreenBounds()
                val half = markerSizePx / 2f
                return when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        initX = lp.x
                        initY = lp.y
                        touchX = event.rawX
                        touchY = event.rawY
                        true
                    }
                    MotionEvent.ACTION_MOVE -> {
                        lp.x = (initX + (event.rawX - touchX).toInt())
                            .coerceIn(0, (w - markerSizePx).coerceAtLeast(0))
                        lp.y = (initY + (event.rawY - touchY).toInt())
                            .coerceIn(0, (h - markerSizePx).coerceAtLeast(0))
                        synchronized(markerRatios) {
                            val liveIdx = markerViews.indexOf(marker)
                            if (liveIdx in markerRatios.indices) {
                                markerRatios[liveIdx] =
                                    ((lp.x + half) / w.coerceAtLeast(1).toFloat()).coerceIn(0f, 1f) to
                                        ((lp.y + half) / h.coerceAtLeast(1).toFloat()).coerceIn(0f, 1f)
                            }
                        }
                        runCatching { windowManager.updateViewLayout(marker, lp) }
                        true
                    }
                    else -> false
                }
            }
        })

        runCatching {
            windowManager.addView(marker, lp)
            markerViews.add(marker)
            markerParams.add(lp)
            val half = markerSizePx / 2f
            synchronized(markerRatios) {
                markerRatios.add(
                    ((clampedX + half) / screenW.coerceAtLeast(1).toFloat()).coerceIn(0f, 1f) to
                        ((clampedY + half) / screenH.coerceAtLeast(1).toFloat()).coerceIn(0f, 1f),
                )
            }
        }
    }

    /**
     * Persists all active marker center coordinates permanently into SharedPreferences.
     */
    fun savePoints(): Int {
        val halfPx = dp(MARKER_SIZE_DP) / 2
        val (w, h) = currentScreenBounds()
        val safeW = w.coerceAtLeast(1).toFloat()
        val safeH = h.coerceAtLeast(1).toFloat()
        val snapshot = synchronized(markerParams) { markerParams.map { it.x + halfPx to it.y + halfPx } }
        if (snapshot.isEmpty()) return 0

        return runCatching {
            val arr = JSONArray()
            snapshot.forEach { (cx, cy) ->
                val xRatio = (cx / safeW).coerceIn(0f, 1f).toDouble()
                val yRatio = (cy / safeH).coerceIn(0f, 1f).toDouble()
                arr.put(
                    JSONObject()
                        .put("x", cx)
                        .put("y", cy)
                        .put("xRatio", xRatio)
                        .put("yRatio", yRatio),
                )
            }
            prefs.edit().putString(KEY_POINTS_JSON, arr.toString()).apply()
            mainHandler.post {
                Toast.makeText(appContext, "Touch points saved, Sir!", Toast.LENGTH_SHORT).show()
            }
            snapshot.size
        }.getOrDefault(0)
    }

    private fun loadSavedPoints(): Boolean {
        return runCatching {
            val raw = prefs.getString(KEY_POINTS_JSON, null) ?: return false
            val arr = JSONArray(raw)
            if (arr.length() == 0) return false
            val halfPx = dp(MARKER_SIZE_DP) / 2
            val (w, h) = currentScreenBounds()
            val count = minOf(arr.length(), MAX_POINTS)
            for (i in 0 until count) {
                val obj = arr.optJSONObject(i) ?: continue
                val cx = if (obj.has("xRatio")) {
                    (obj.optDouble("xRatio", 0.5) * w).toInt()
                } else {
                    obj.optInt("x")
                }
                val cy = if (obj.has("yRatio")) {
                    (obj.optDouble("yRatio", 0.5) * h).toInt()
                } else {
                    obj.optInt("y")
                }
                addTouchPoint(cx - halfPx, cy - halfPx)
            }
            markerViews.isNotEmpty()
        }.getOrDefault(false)
    }

    /**
     * Executes simultaneous taps across all active/saved marker coordinates using
     * JarvishAccessibilityService. Falls back to a safe 2-point center tap if none saved yet.
     */
    fun executeSavedMultiTouch(
        durationMs: Long = DEFAULT_TAP_DURATION_MS,
        requestedFingerCount: Int? = null,
    ): MultiTouchRunResult {
        val service = JarvishAccessibilityService.instance
        if (service == null) {
            val enabledInSettings = JarvishAccessibilityService.isEnabledInSettings(appContext)
            if (!enabledInSettings) {
                JarvishAccessibilityService.promptPermissionIfMissing(appContext)
            }
            return MultiTouchRunResult(
                executed = false,
                pointCount = 0,
                message = if (enabledInSettings) {
                    JarvishAccessibilityService.ACCESSIBILITY_RECONNECTING_PROMPT
                } else {
                    JarvishAccessibilityService.ACCESSIBILITY_PERMISSION_PROMPT
                },
                missingAccessibility = !enabledInSettings,
            )
        }

        val halfPx = dp(MARKER_SIZE_DP) / 2
        val (coords, usedSaved) = resolveTargetCoordinates(halfPx, requestedFingerCount)
        mainHandler.removeCallbacks(restoreMarkersRunnable)
        // Immediately make markers touch-transparent BEFORE dispatch so the app underneath receives every tap
        if (Looper.myLooper() == Looper.getMainLooper()) {
            applyMarkersPassThrough(true)
        } else {
            mainHandler.post { applyMarkersPassThrough(true) }
        }
        val ok = service.performMultiTouch(coords, durationMs)
        if (!ok) {
            if (!isLoopRunning) {
                mainHandler.post { applyMarkersPassThrough(false) }
            }
        } else if (!isLoopRunning) {
            mainHandler.postDelayed(restoreMarkersRunnable, durationMs.coerceAtLeast(60L) + 220L)
        }
        return if (ok) {
            MultiTouchRunResult(
                executed = true,
                pointCount = coords.size,
                message = if (usedSaved) {
                    "Ji, ${coords.size} saved points par ek saath multi-touch kar diya."
                } else {
                    "Ji, ${coords.size}-finger simultaneous multi-touch kar diya."
                },
            )
        } else {
            MultiTouchRunResult(
                executed = false,
                pointCount = coords.size,
                message = "Multi-touch gesture abhi dispatch nahi ho paya, dubara try karein.",
            )
        }
    }

    /**
     * Starts repeating executeSavedMultiTouch() every [intervalMs] (safe minimum 250ms).
     */
    fun startRepeatLoop(intervalMs: Long = DEFAULT_LOOP_INTERVAL_MS): Boolean {
        if (JarvishAccessibilityService.instance == null) {
            if (!JarvishAccessibilityService.isEnabledInSettings(appContext)) {
                mainHandler.post {
                    Toast.makeText(
                        appContext,
                        "Auto-tap ke liye Accessibility optional hai (Settings se ON karein)",
                        Toast.LENGTH_SHORT,
                    ).show()
                }
            }
            return false
        }
        if (isLoopRunning) return true
        loopIntervalMs = intervalMs.coerceAtLeast(MIN_LOOP_INTERVAL_MS)
        isLoopRunning = true
        loopHandler.removeCallbacks(repeatRunnable)
        loopHandler.post(repeatRunnable)
        mainHandler.post {
            updateLoopButtonUi()
            Toast.makeText(
                appContext,
                "Multi-touch loop chalu ho gaya hai, Sir",
                Toast.LENGTH_SHORT,
            ).show()
        }
        return true
    }

    /**
     * Immediately stops any active multi-touch repeat loop.
     */
    fun stopRepeatLoop(showToast: Boolean = true): Boolean {
        val wasRunning = isLoopRunning
        isLoopRunning = false
        mainHandler.removeCallbacks(restoreMarkersRunnable)
        loopHandler.removeCallbacks(repeatRunnable)
        mainHandler.post {
            applyMarkersPassThrough(false)
            updateLoopButtonUi()
            if (showToast && wasRunning) {
                Toast.makeText(
                    appContext,
                    "Multi-touch loop band kar diya gaya hai",
                    Toast.LENGTH_SHORT,
                ).show()
            }
        }
        return wasRunning
    }

    private fun updateLoopButtonUi() {
        val btn = loopButton ?: return
        if (isLoopRunning) {
            btn.text = appContext.getString(R.string.mapper_stop)
            btn.setTextColor(Color.parseColor("#EF4444"))
            btn.contentDescription = appContext.getString(R.string.mapper_stop_cd)
        } else {
            btn.text = appContext.getString(R.string.mapper_loop)
            btn.setTextColor(Color.parseColor("#FBBF24"))
            btn.contentDescription = appContext.getString(R.string.mapper_loop_cd)
        }
    }

    /**
     * Cleanly stops any active repeat loop and removes overlay views.
     */
    fun onDestroy() {
        stopRepeatLoop(showToast = false)
        hideMapper()
    }

    private fun resolveTargetCoordinates(
        halfPx: Int,
        requestedFingerCount: Int? = null,
    ): Pair<Array<FloatArray>, Boolean> {
        val wantedCount = requestedFingerCount?.coerceIn(2, MAX_POINTS)
        val liveSnapshot = synchronized(markerParams) {
            markerParams.map { lp -> floatArrayOf((lp.x + halfPx).toFloat(), (lp.y + halfPx).toFloat()) }
        }
        if (liveSnapshot.isNotEmpty() && (wantedCount == null || liveSnapshot.size == wantedCount)) {
            return liveSnapshot.toTypedArray() to true
        }

        val (w, h) = currentScreenBounds()
        val saved = runCatching {
            val raw = prefs.getString(KEY_POINTS_JSON, null) ?: return@runCatching null
            val arr = JSONArray(raw)
            if (arr.length() == 0) return@runCatching null
            Array(minOf(arr.length(), MAX_POINTS)) { i ->
                val obj = arr.getJSONObject(i)
                val cx = if (obj.has("xRatio")) {
                    (obj.optDouble("xRatio", 0.5) * w).toFloat()
                } else {
                    obj.optDouble("x", w * 0.5).toFloat()
                }
                val cy = if (obj.has("yRatio")) {
                    (obj.optDouble("yRatio", 0.5) * h).toFloat()
                } else {
                    obj.optDouble("y", h * 0.5).toFloat()
                }
                floatArrayOf(cx, cy)
            }
        }.getOrNull()

        if (saved != null && saved.isNotEmpty() && (wantedCount == null || saved.size == wantedCount)) {
            return saved to true
        }

        // Clean spaced multi-finger layout matching requested count (2..5)
        val count = wantedCount ?: 2
        val cy = h * 0.5f
        val points = when (count) {
            2 -> arrayOf(
                floatArrayOf(w * 0.33f, cy),
                floatArrayOf(w * 0.67f, cy),
            )
            3 -> arrayOf(
                floatArrayOf(w * 0.24f, h * 0.56f),
                floatArrayOf(w * 0.50f, h * 0.44f),
                floatArrayOf(w * 0.76f, h * 0.56f),
            )
            4 -> arrayOf(
                floatArrayOf(w * 0.24f, h * 0.38f),
                floatArrayOf(w * 0.76f, h * 0.38f),
                floatArrayOf(w * 0.24f, h * 0.64f),
                floatArrayOf(w * 0.76f, h * 0.64f),
            )
            else -> arrayOf(
                floatArrayOf(w * 0.22f, h * 0.36f),
                floatArrayOf(w * 0.78f, h * 0.36f),
                floatArrayOf(w * 0.50f, h * 0.50f),
                floatArrayOf(w * 0.22f, h * 0.68f),
                floatArrayOf(w * 0.78f, h * 0.68f),
            )
        }
        return points to false
    }

    private fun repositionOverlaysForCurrentBounds() {
        val (w, h) = currentScreenBounds()
        val markerSizePx = dp(MARKER_SIZE_DP)
        val halfPx = markerSizePx / 2f
        val maxX = (w - markerSizePx).coerceAtLeast(0)
        val maxY = (h - markerSizePx).coerceAtLeast(0)

        for (i in markerViews.indices) {
            val lp = markerParams.getOrNull(i) ?: continue
            val ratio = synchronized(markerRatios) { markerRatios.getOrNull(i) } ?: continue
            lp.x = ((ratio.first * w) - halfPx).toInt().coerceIn(0, maxX)
            lp.y = ((ratio.second * h) - halfPx).toInt().coerceIn(0, maxY)
            runCatching { windowManager.updateViewLayout(markerViews[i], lp) }
        }

        val strip = controlStrip
        val sp = stripParams
        if (strip != null && sp != null) {
            sp.y = sp.y.coerceIn(dp(16), (h - dp(80)).coerceAtLeast(dp(16)))
            runCatching { windowManager.updateViewLayout(strip, sp) }
        }
    }

    private fun currentScreenBounds(): Pair<Int, Int> {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val bounds = windowManager.currentWindowMetrics.bounds
            bounds.width().coerceAtLeast(1) to bounds.height().coerceAtLeast(1)
        } else {
            val dm = appContext.resources.displayMetrics
            dm.widthPixels.coerceAtLeast(1) to dm.heightPixels.coerceAtLeast(1)
        }
    }

    private fun registerConfigCallbacks() {
        if (!isConfigListenerRegistered) {
            runCatching {
                appContext.registerComponentCallbacks(configCallbacks)
                isConfigListenerRegistered = true
            }
        }
    }

    private fun unregisterConfigCallbacks() {
        if (isConfigListenerRegistered) {
            runCatching { appContext.unregisterComponentCallbacks(configCallbacks) }
            isConfigListenerRegistered = false
        }
    }

    fun hideMapper() {
        stopRepeatLoop(showToast = false)
        if (Looper.myLooper() != Looper.getMainLooper()) {
            mainHandler.post { hideMapper() }
            return
        }
        unregisterConfigCallbacks()
        passThroughJob?.cancel()
        passThroughJob = null
        if (!isMapperVisible) return
        isMapperVisible = false

        markerViews.forEach { tv ->
            runCatching { windowManager.removeView(tv) }
        }
        markerViews.clear()
        markerParams.clear()
        synchronized(markerRatios) { markerRatios.clear() }

        controlStrip?.let { strip ->
            runCatching { windowManager.removeView(strip) }
        }
        controlStrip = null
        stripParams = null
        loopButton = null
    }

    private fun attachStripDragListener(strip: View, lp: WindowManager.LayoutParams) {
        var initX = 0
        var initY = 0
        var touchX = 0f
        var touchY = 0f
        strip.setOnTouchListener { _, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    initX = lp.x
                    initY = lp.y
                    touchX = event.rawX
                    touchY = event.rawY
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val (_, h) = currentScreenBounds()
                    lp.x = initX + (event.rawX - touchX).toInt()
                    lp.y = (initY + (event.rawY - touchY).toInt())
                        .coerceIn(dp(16), (h - dp(80)).coerceAtLeast(dp(16)))
                    runCatching { windowManager.updateViewLayout(strip, lp) }
                    true
                }
                else -> false
            }
        }
    }

    private fun createActionLabel(
        text: String,
        colorHex: String,
        contentDesc: String = text,
        onClick: (View) -> Unit,
    ): TextView {
        return TextView(appContext).apply {
            this.text = text
            setTextColor(Color.parseColor(colorHex))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            gravity = Gravity.CENTER
            minHeight = dp(48)
            minWidth = dp(48)
            setPadding(dp(7), dp(4), dp(7), dp(4))
            contentDescription = contentDesc
            isClickable = true
            isFocusable = true
            setOnClickListener { view ->
                val flag = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
                    HapticFeedbackConstants.TEXT_HANDLE_MOVE
                } else {
                    HapticFeedbackConstants.CLOCK_TICK
                }
                view.performHapticFeedback(flag)
                onClick(view)
            }
        }
    }

    private fun overlayWindowType(): Int =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }

    private fun dp(value: Int): Int =
        TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            value.toFloat(),
            appContext.resources.displayMetrics,
        ).toInt()

    companion object {
        private const val PREF_NAME = "jarvish_multitouch_points"
        private const val KEY_POINTS_JSON = "points_json"
        private const val MAX_POINTS = 5
        private const val MARKER_SIZE_DP = 48
        private const val DEFAULT_TAP_DURATION_MS = 60L
        const val DEFAULT_LOOP_INTERVAL_MS = 1000L
        private const val MIN_LOOP_INTERVAL_MS = 180L

        @Volatile
        private var instance: JarvishMultiTouchMapper? = null

        @JvmStatic
        fun getInstance(context: Context): JarvishMultiTouchMapper =
            instance ?: synchronized(this) {
                instance ?: JarvishMultiTouchMapper(context).also { instance = it }
            }
    }
}
