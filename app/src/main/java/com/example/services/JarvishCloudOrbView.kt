package com.example.services

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.util.AttributeSet
import android.view.View
import android.view.animation.LinearInterpolator
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

/**
 * Shared 60fps Gemini Live + ChatGPT Voice style soft glowing Cloud Circle Orb.
 * Used identically both inside the app's Live Voice screen (LiveModeOverlay) and outside
 * over external apps (JarvishFloatingOverlayService).
 *
 * Features:
 *  - Soft outer radial blue-cyan-indigo aura halo (visible cleanly on light & dark wallpapers)
 *  - Luminous inner white-cyan-indigo flowing gradient core with drifting aurora mist puffs
 *  - Smooth liquid-glass emotion palette transitions (HAPPY, CARING, EXCITED, SERIOUS, NEUTRAL)
 *  - Real-time voice amplitude breathing & lift driven via setVoiceAmplitude()
 */
class JarvishCloudOrbView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0,
) : View(context, attrs, defStyleAttr) {

    var isMuted: Boolean = false
        set(value) {
            if (field != value) {
                field = value
                rebuildShaders()
                invalidate()
            }
        }

    var isScreenSharing: Boolean = false
        set(value) {
            if (field != value) {
                field = value
                invalidate()
            }
        }

    var emotion: String = "NEUTRAL"
        set(value) {
            val normalized = value.trim().uppercase().ifEmpty { "NEUTRAL" }
            if (field != normalized) {
                field = normalized
                targetPalette = emotionPalette(normalized)
                isColorTransitioning = true
                invalidate()
            }
        }

    private var currentPalette: IntArray = emotionPalette("NEUTRAL").copyOf()
    private var targetPalette: IntArray = emotionPalette("NEUTRAL")
    private var isColorTransitioning: Boolean = false

    private var targetAmplitude: Float = 0f
    private var smoothedAmplitude: Float = 0f
    private var phase: Float = 0f
    private var animator: ValueAnimator? = null

    private val outerAuraPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val coreGlowPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val auroraBasePaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val mistLeftPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val mistCenterPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val mistRightPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val topSheenPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2f
        color = Color.argb(185, 255, 255, 255)
    }

    private val clipPath = Path()
    private val bodyRect = RectF()
    private val scaledRect = RectF()
    private var cx = 0f
    private var cy = 0f
    private var minDim = 0f
    private var cornerRadius = 0f
    private var isPillMode = false

    init {
        setLayerType(LAYER_TYPE_HARDWARE, null)
    }

    /**
     * Smoothly drives breathing scale & flowing aurora cloud mist from live voice RMS.
     */
    fun setVoiceAmplitude(amplitude: Float) {
        targetAmplitude = amplitude.coerceIn(0f, 1f)
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (w <= 0 || h <= 0) return

        val wf = w.toFloat()
        val hf = h.toFloat()
        cx = wf / 2f
        cy = hf / 2f
        minDim = min(wf, hf)
        isPillMode = wf > hf * 1.18f

        // Reserve soft breathing inset so the outer radial cloud aura never clips
        val padX = if (isPillMode) minDim * 0.10f else minDim * 0.14f
        val padY = minDim * 0.14f
        bodyRect.set(padX, padY, wf - padX, hf - padY)
        cornerRadius = bodyRect.height() / 2f

        clipPath.reset()
        clipPath.addRoundRect(bodyRect, cornerRadius, cornerRadius, Path.Direction.CW)

        rimPaint.strokeWidth = (minDim * 0.018f).coerceIn(1.5f, 3.2f)
        rebuildShaders()
    }

    private fun rebuildShaders() {
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f || minDim <= 0f) return

        if (isMuted) {
            outerAuraPaint.shader = RadialGradient(
                cx,
                cy,
                maxOf(w, h) * 0.50f,
                intArrayOf(
                    Color.argb(95, 148, 163, 184),
                    Color.argb(40, 100, 116, 139),
                    Color.TRANSPARENT,
                ),
                floatArrayOf(0.45f, 0.78f, 1f),
                Shader.TileMode.CLAMP,
            )
            coreGlowPaint.shader = LinearGradient(
                bodyRect.left,
                bodyRect.top,
                bodyRect.right,
                bodyRect.bottom,
                intArrayOf(
                    Color.parseColor("#FFFFFF"),
                    Color.parseColor("#E2E8F0"),
                    Color.parseColor("#CBD5E1"),
                ),
                floatArrayOf(0f, 0.55f, 1f),
                Shader.TileMode.CLAMP,
            )
            auroraBasePaint.shader = LinearGradient(
                0f, bodyRect.bottom, 0f, bodyRect.top,
                intArrayOf(Color.argb(120, 100, 116, 139), Color.TRANSPARENT),
                floatArrayOf(0f, 1f),
                Shader.TileMode.CLAMP,
            )
            mistLeftPaint.shader = RadialGradient(
                0f, 0f, minDim * 0.48f,
                intArrayOf(Color.argb(110, 148, 163, 184), Color.TRANSPARENT),
                floatArrayOf(0f, 1f),
                Shader.TileMode.CLAMP,
            )
            mistCenterPaint.shader = RadialGradient(
                0f, 0f, minDim * 0.50f,
                intArrayOf(Color.argb(90, 203, 213, 225), Color.TRANSPARENT),
                floatArrayOf(0f, 1f),
                Shader.TileMode.CLAMP,
            )
            mistRightPaint.shader = RadialGradient(
                0f, 0f, minDim * 0.46f,
                intArrayOf(Color.argb(95, 148, 163, 184), Color.TRANSPARENT),
                floatArrayOf(0f, 1f),
                Shader.TileMode.CLAMP,
            )
        } else {
            rebuildAuroraShaders(currentPalette)
        }

        topSheenPaint.shader = RadialGradient(
            cx - bodyRect.width() * 0.14f,
            bodyRect.top + bodyRect.height() * 0.22f,
            maxOf(bodyRect.width(), bodyRect.height()) * 0.62f,
            intArrayOf(
                Color.argb(225, 255, 255, 255),
                Color.argb(90, 224, 242, 254),
                Color.TRANSPARENT,
            ),
            floatArrayOf(0f, 0.48f, 1f),
            Shader.TileMode.CLAMP,
        )
    }

    private fun rebuildAuroraShaders(p: IntArray) {
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f || minDim <= 0f) return

        // Vibrant outer Gemini Live blue-cyan-indigo soft cloud aura
        outerAuraPaint.shader = RadialGradient(
            cx,
            cy,
            maxOf(w, h) * 0.50f,
            intArrayOf(
                Color.argb(140, Color.red(p[2]), Color.green(p[2]), Color.blue(p[2])),
                Color.argb(72, Color.red(p[6]), Color.green(p[6]), Color.blue(p[6])),
                Color.TRANSPARENT,
            ),
            floatArrayOf(0.42f, 0.76f, 1f),
            Shader.TileMode.CLAMP,
        )

        // Luminous ChatGPT + Gemini inner white -> ice -> cyan -> indigo core
        coreGlowPaint.shader = LinearGradient(
            bodyRect.left,
            bodyRect.top,
            bodyRect.right,
            bodyRect.bottom,
            intArrayOf(
                Color.parseColor("#FFFFFF"),
                Color.parseColor("#E0F2FE"),
                Color.rgb(Color.red(p[2]), Color.green(p[2]), Color.blue(p[2])),
                Color.rgb(Color.red(p[6]), Color.green(p[6]), Color.blue(p[6])),
            ),
            floatArrayOf(0f, 0.34f, 0.72f, 1f),
            Shader.TileMode.CLAMP,
        )

        auroraBasePaint.shader = LinearGradient(
            0f,
            bodyRect.bottom,
            0f,
            bodyRect.top + bodyRect.height() * 0.22f,
            intArrayOf(p[0], p[1], Color.TRANSPARENT),
            floatArrayOf(0f, 0.48f, 1f),
            Shader.TileMode.CLAMP,
        )
        mistLeftPaint.shader = RadialGradient(
            0f, 0f, minDim * 0.52f,
            intArrayOf(p[2], p[3], Color.TRANSPARENT),
            floatArrayOf(0f, 0.52f, 1f),
            Shader.TileMode.CLAMP,
        )
        mistCenterPaint.shader = RadialGradient(
            0f, 0f, minDim * 0.56f,
            intArrayOf(p[4], p[5], Color.TRANSPARENT),
            floatArrayOf(0f, 0.55f, 1f),
            Shader.TileMode.CLAMP,
        )
        mistRightPaint.shader = RadialGradient(
            0f, 0f, minDim * 0.50f,
            intArrayOf(p[6], p[7], Color.TRANSPARENT),
            floatArrayOf(0f, 0.50f, 1f),
            Shader.TileMode.CLAMP,
        )
    }

    private fun emotionPalette(emotionName: String): IntArray = when (emotionName) {
        "EXCITED" -> intArrayOf(
            Color.argb(215, 245, 158, 11),
            Color.argb(135, 251, 191, 36),
            Color.argb(235, 249, 115, 22),
            Color.argb(120, 253, 186, 116),
            Color.argb(220, 234, 179, 8),
            Color.argb(125, 254, 240, 138),
            Color.argb(200, 244, 114, 182),
            Color.argb(120, 251, 207, 232),
        )
        "HAPPY" -> intArrayOf(
            Color.argb(210, 20, 184, 166),
            Color.argb(130, 56, 189, 248),
            Color.argb(230, 16, 185, 129),
            Color.argb(115, 110, 231, 183),
            Color.argb(220, 6, 182, 212),
            Color.argb(125, 103, 232, 249),
            Color.argb(200, 99, 102, 241),
            Color.argb(115, 191, 219, 254),
        )
        "CARING" -> intArrayOf(
            Color.argb(205, 244, 114, 182),
            Color.argb(125, 251, 146, 60),
            Color.argb(225, 236, 72, 153),
            Color.argb(110, 249, 168, 212),
            Color.argb(210, 192, 132, 252),
            Color.argb(120, 233, 213, 255),
            Color.argb(195, 125, 211, 252),
            Color.argb(115, 224, 242, 254),
        )
        "SERIOUS" -> intArrayOf(
            Color.argb(215, 79, 70, 229),
            Color.argb(135, 37, 99, 235),
            Color.argb(230, 56, 189, 248),
            Color.argb(115, 99, 102, 241),
            Color.argb(220, 30, 64, 175),
            Color.argb(120, 96, 165, 250),
            Color.argb(205, 124, 58, 237),
            Color.argb(110, 167, 139, 250),
        )
        else -> intArrayOf(
            // Gemini Live + ChatGPT soft luminous White / Sky-Cyan / Indigo palette
            Color.argb(210, 56, 189, 248),  // #38BDF8 sky cyan
            Color.argb(130, 125, 211, 252), // #7DD3FC ice blue
            Color.argb(230, 56, 189, 248),  // #38BDF8 outer aura cyan
            Color.argb(115, 125, 211, 252), // #7DD3FC
            Color.argb(220, 59, 130, 246),  // #3B82F6 royal blue
            Color.argb(120, 165, 180, 252), // #A5B4FC soft indigo
            Color.argb(210, 129, 140, 248), // #818CF8 indigo glow
            Color.argb(120, 196, 181, 253), // #C4B5FD soft violet
        )
    }

    private fun lerpColor(from: Int, to: Int, fraction: Float): Int {
        val a = Color.alpha(from) + ((Color.alpha(to) - Color.alpha(from)) * fraction).toInt()
        val r = Color.red(from) + ((Color.red(to) - Color.red(from)) * fraction).toInt()
        val g = Color.green(from) + ((Color.green(to) - Color.green(from)) * fraction).toInt()
        val b = Color.blue(from) + ((Color.blue(to) - Color.blue(from)) * fraction).toInt()
        return Color.argb(a.coerceIn(0, 255), r.coerceIn(0, 255), g.coerceIn(0, 255), b.coerceIn(0, 255))
    }

    override fun onDraw(canvas: Canvas) {
        if (width <= 0 || height <= 0 || minDim <= 0f) return

        // Smooth emotion color interpolation (stops rebuilding once settled)
        if (!isMuted && isColorTransitioning) {
            var stillMoving = false
            for (i in currentPalette.indices) {
                val cur = currentPalette[i]
                val tgt = targetPalette[i]
                val next = lerpColor(cur, tgt, 0.14f)
                val close = kotlin.math.abs(Color.alpha(next) - Color.alpha(tgt)) <= 2 &&
                    kotlin.math.abs(Color.red(next) - Color.red(tgt)) <= 2 &&
                    kotlin.math.abs(Color.green(next) - Color.green(tgt)) <= 2 &&
                    kotlin.math.abs(Color.blue(next) - Color.blue(tgt)) <= 2
                currentPalette[i] = if (close) tgt else next
                if (!close) stillMoving = true
            }
            rebuildAuroraShaders(currentPalette)
            isColorTransitioning = stillMoving
        }

        // Smooth amplitude easing so voice pulses never jitter
        val ease = if (targetAmplitude > smoothedAmplitude) 0.28f else 0.12f
        smoothedAmplitude += (targetAmplitude - smoothedAmplitude) * ease

        val rad = phase * (2.0 * PI)
        val idleBreath = 0.045f * sin(rad * 1.6).toFloat()
        val breathScale = (1f + idleBreath + smoothedAmplitude * 0.13f).coerceIn(0.90f, 1.18f)
        val auraScale = (1f + idleBreath * 1.4f + smoothedAmplitude * 0.18f).coerceIn(0.90f, 1.24f)
        val sharePulse = if (isScreenSharing) 0.06f * sin(rad * 2.8).toFloat() else 0f

        // 1. Soft Outer Radial Cloud Aura (Gemini Live Blue-Cyan-Indigo Glow)
        canvas.save()
        canvas.scale(auraScale, auraScale, cx, cy)
        val auraRadius = minDim * 0.50f
        if (isPillMode) {
            scaledRect.set(
                bodyRect.left - minDim * 0.09f,
                bodyRect.top - minDim * 0.09f,
                bodyRect.right + minDim * 0.09f,
                bodyRect.bottom + minDim * 0.09f,
            )
            canvas.drawRoundRect(scaledRect, scaledRect.height() / 2f, scaledRect.height() / 2f, outerAuraPaint)
        } else {
            canvas.drawCircle(cx, cy, auraRadius, outerAuraPaint)
        }
        canvas.restore()

        // 2. Breathing Luminous Cloud Core + Flowing Aurora Puffs
        canvas.save()
        canvas.scale(breathScale, breathScale, cx, cy)
        canvas.clipPath(clipPath)

        // Inner white -> cyan -> indigo gradient core
        canvas.drawRoundRect(bodyRect, cornerRadius, cornerRadius, coreGlowPaint)

        // Flowing aurora base lift reacting to speech & screen share
        val voiceLift = smoothedAmplitude * bodyRect.height() * 0.30f
        val baseOffsetY = -(voiceLift * 0.55f + bodyRect.height() * sharePulse)
        canvas.save()
        canvas.translate(0f, baseOffsetY)
        canvas.drawRect(
            bodyRect.left - bodyRect.width() * 0.1f,
            bodyRect.top,
            bodyRect.right + bodyRect.width() * 0.1f,
            bodyRect.bottom + bodyRect.height() * 0.35f,
            auroraBasePaint,
        )
        canvas.restore()

        val spreadX = bodyRect.width() * (if (isPillMode) 0.30f else 0.24f)
        val driftY = bodyRect.height() * (0.09f + smoothedAmplitude * 0.11f)
        val midBaseY = cy + bodyRect.height() * (0.14f - smoothedAmplitude * 0.10f)

        // Left sky-cyan cloud swirl
        val leftX = cx - spreadX + sin(rad * 1.4).toFloat() * bodyRect.width() * 0.14f
        val leftY = midBaseY + cos(rad * 1.8).toFloat() * driftY
        val leftScale = 1f + smoothedAmplitude * 0.30f
        canvas.save()
        canvas.translate(leftX, leftY)
        canvas.scale(leftScale, leftScale)
        canvas.drawCircle(0f, 0f, minDim * 0.50f, mistLeftPaint)
        canvas.restore()

        // Center royal-blue cloud swirl
        val midX = cx + cos(rad * 1.2).toFloat() * bodyRect.width() * 0.12f
        val midY = midBaseY - bodyRect.height() * 0.06f + sin(rad * 2.0).toFloat() * driftY
        val midScale = 1f + smoothedAmplitude * 0.34f
        canvas.save()
        canvas.translate(midX, midY)
        canvas.scale(midScale, midScale)
        canvas.drawCircle(0f, 0f, minDim * 0.54f, mistCenterPaint)
        canvas.restore()

        // Right soft indigo-violet cloud swirl
        val rightX = cx + spreadX + cos(rad * 1.6 + 1.2).toFloat() * bodyRect.width() * 0.13f
        val rightY = midBaseY + sin(rad * 1.5 + 0.9).toFloat() * driftY
        val rightScale = 1f + smoothedAmplitude * 0.26f
        canvas.save()
        canvas.translate(rightX, rightY)
        canvas.scale(rightScale, rightScale)
        canvas.drawCircle(0f, 0f, minDim * 0.48f, mistRightPaint)
        canvas.restore()

        // Glossy soft white upper highlight creating a spherical 3D luminous core
        canvas.drawRoundRect(bodyRect, cornerRadius, cornerRadius, topSheenPaint)
        canvas.restore()

        // 3. Soft glowing specular rim (bright crisp edge even over bright wallpaper)
        canvas.save()
        canvas.scale(breathScale, breathScale, cx, cy)
        canvas.drawRoundRect(bodyRect, cornerRadius, cornerRadius, rimPaint)
        canvas.restore()
    }

    fun startAnimation() {
        if (animator?.isRunning == true) return
        animator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 3200L
            repeatCount = ValueAnimator.INFINITE
            interpolator = LinearInterpolator()
            addUpdateListener {
                phase = it.animatedValue as Float
                invalidate()
            }
            start()
        }
    }

    fun stopAnimation() {
        animator?.cancel()
        animator = null
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (visibility == VISIBLE) {
            startAnimation()
        }
    }

    override fun onDetachedFromWindow() {
        stopAnimation()
        super.onDetachedFromWindow()
    }

    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        if (visibility == VISIBLE && isAttachedToWindow) {
            startAnimation()
        } else {
            stopAnimation()
        }
    }
}
