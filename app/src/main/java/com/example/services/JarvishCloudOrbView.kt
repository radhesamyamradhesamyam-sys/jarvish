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
 * Pure white frosted holographic Cloud Orb view matching the minimalist bottom-aurora aesthetic:
 *  - Stage 1: Minimized circular sphere (66dp x 66dp)
 *  - Stage 2: Expanded center cloud pill (112dp x 58dp)
 * Soft cyan / royal blue / subtle lavender-peach prismatic cloud mist rises and ripples smoothly
 * along the bottom edge in response to real-time microphone voice amplitude via setVoiceAmplitude().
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
                rebuildShaders()
                invalidate()
            }
        }

    private var targetAmplitude: Float = 0f
    private var smoothedAmplitude: Float = 0f
    private var phase: Float = 0f
    private var animator: ValueAnimator? = null

    private val shadowPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val bodyPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val auroraBasePaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val mistLeftPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val mistCenterPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val mistRightPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val topSheenPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val hairlineRimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.5f
        color = Color.argb(120, 255, 255, 255)
    }

    private val clipPath = Path()
    private val bodyRect = RectF()
    private var cx = 0f
    private var cy = 0f
    private var minDim = 0f
    private var cornerRadius = 0f
    private var isPillMode = false

    init {
        setLayerType(LAYER_TYPE_HARDWARE, null)
        bodyPaint.color = Color.parseColor("#FEFEFF")
    }

    /**
     * Smoothly drives the rising bottom cloud aurora waves from live microphone RMS or TTS state.
     * @param amplitude Normalized value from 0f (idle) to 1f (loud speech).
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

        val pad = minDim * 0.04f
        bodyRect.set(pad, pad, wf - pad, hf - pad)
        cornerRadius = bodyRect.height() / 2f

        clipPath.reset()
        clipPath.addRoundRect(bodyRect, cornerRadius, cornerRadius, Path.Direction.CW)

        rebuildShaders()
    }

    private fun rebuildShaders() {
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        // Soft bottom-edge tinted mist matching the glossy frosted white reference screenshots
        shadowPaint.shader = RadialGradient(
            cx,
            cy + h * 0.08f,
            maxOf(w, h) * 0.56f,
            intArrayOf(
                Color.argb(if (isMuted) 28 else 48, 30, 64, 175),
                Color.TRANSPARENT,
            ),
            floatArrayOf(0.55f, 1f),
            Shader.TileMode.CLAMP,
        )

        bodyPaint.shader = LinearGradient(
            0f,
            bodyRect.top,
            0f,
            bodyRect.bottom,
            intArrayOf(
                Color.parseColor("#FFFFFF"),
                Color.parseColor("#F8FAFF"),
                Color.parseColor("#EEF4FF"),
            ),
            floatArrayOf(0f, 0.62f, 1f),
            Shader.TileMode.CLAMP,
        )

        if (isMuted) {
            auroraBasePaint.shader = LinearGradient(
                0f,
                bodyRect.bottom,
                0f,
                bodyRect.top + bodyRect.height() * 0.45f,
                intArrayOf(
                    Color.argb(135, 148, 163, 184),
                    Color.argb(55, 203, 213, 225),
                    Color.TRANSPARENT,
                ),
                floatArrayOf(0f, 0.5f, 1f),
                Shader.TileMode.CLAMP,
            )
            mistLeftPaint.shader = RadialGradient(
                0f, 0f, minDim * 0.52f,
                intArrayOf(Color.argb(115, 148, 163, 184), Color.TRANSPARENT),
                floatArrayOf(0f, 1f), Shader.TileMode.CLAMP,
            )
            mistCenterPaint.shader = RadialGradient(
                0f, 0f, minDim * 0.56f,
                intArrayOf(Color.argb(90, 203, 213, 225), Color.TRANSPARENT),
                floatArrayOf(0f, 1f), Shader.TileMode.CLAMP,
            )
            mistRightPaint.shader = RadialGradient(
                0f, 0f, minDim * 0.50f,
                intArrayOf(Color.argb(95, 148, 163, 184), Color.TRANSPARENT),
                floatArrayOf(0f, 1f), Shader.TileMode.CLAMP,
            )
        } else {
            val paletteColors: IntArray = when (emotion) {
                "EXCITED" -> intArrayOf(
                    Color.argb(195, 245, 158, 11),
                    Color.argb(120, 251, 191, 36),
                    Color.argb(220, 249, 115, 22),
                    Color.argb(100, 253, 186, 116),
                    Color.argb(210, 234, 179, 8),
                    Color.argb(115, 254, 240, 138),
                    Color.argb(180, 244, 114, 182),
                    Color.argb(105, 251, 207, 232),
                )
                "HAPPY" -> intArrayOf(
                    Color.argb(185, 20, 184, 166),
                    Color.argb(115, 56, 189, 248),
                    Color.argb(215, 16, 185, 129),
                    Color.argb(95, 110, 231, 183),
                    Color.argb(200, 6, 182, 212),
                    Color.argb(110, 103, 232, 249),
                    Color.argb(170, 59, 130, 246),
                    Color.argb(100, 191, 219, 254),
                )
                "CARING" -> intArrayOf(
                    Color.argb(180, 244, 114, 182),
                    Color.argb(110, 251, 146, 60),
                    Color.argb(205, 236, 72, 153),
                    Color.argb(95, 249, 168, 212),
                    Color.argb(190, 192, 132, 252),
                    Color.argb(105, 233, 213, 255),
                    Color.argb(175, 253, 186, 116),
                    Color.argb(105, 254, 215, 170),
                )
                "SERIOUS" -> intArrayOf(
                    Color.argb(195, 55, 48, 163),
                    Color.argb(115, 30, 64, 175),
                    Color.argb(215, 67, 56, 202),
                    Color.argb(100, 99, 102, 241),
                    Color.argb(205, 30, 58, 138),
                    Color.argb(105, 71, 85, 105),
                    Color.argb(170, 109, 40, 217),
                    Color.argb(95, 167, 139, 250),
                )
                else -> intArrayOf(
                    Color.argb(185, 59, 130, 246),
                    Color.argb(110, 56, 189, 248),
                    Color.argb(215, 14, 165, 233),
                    Color.argb(90, 56, 189, 248),
                    Color.argb(200, 37, 99, 235),
                    Color.argb(105, 96, 165, 250),
                    Color.argb(175, 196, 181, 253),
                    Color.argb(115, 251, 207, 232),
                )
            }

            auroraBasePaint.shader = LinearGradient(
                0f,
                bodyRect.bottom,
                0f,
                bodyRect.top + bodyRect.height() * 0.35f,
                intArrayOf(paletteColors[0], paletteColors[1], Color.TRANSPARENT),
                floatArrayOf(0f, 0.42f, 1f),
                Shader.TileMode.CLAMP,
            )
            mistLeftPaint.shader = RadialGradient(
                0f, 0f, minDim * 0.58f,
                intArrayOf(paletteColors[2], paletteColors[3], Color.TRANSPARENT),
                floatArrayOf(0f, 0.52f, 1f), Shader.TileMode.CLAMP,
            )
            mistCenterPaint.shader = RadialGradient(
                0f, 0f, minDim * 0.62f,
                intArrayOf(paletteColors[4], paletteColors[5], Color.TRANSPARENT),
                floatArrayOf(0f, 0.55f, 1f), Shader.TileMode.CLAMP,
            )
            mistRightPaint.shader = RadialGradient(
                0f, 0f, minDim * 0.54f,
                intArrayOf(paletteColors[6], paletteColors[7], Color.TRANSPARENT),
                floatArrayOf(0f, 0.48f, 1f), Shader.TileMode.CLAMP,
            )
        }

        // Pure crisp soft white dome sheen on the upper half
        topSheenPaint.shader = RadialGradient(
            cx,
            bodyRect.top + bodyRect.height() * 0.18f,
            maxOf(w, h) * 0.52f,
            intArrayOf(
                Color.argb(235, 255, 255, 255),
                Color.argb(110, 255, 255, 255),
                Color.TRANSPARENT,
            ),
            floatArrayOf(0f, 0.58f, 1f),
            Shader.TileMode.CLAMP,
        )
    }

    override fun onDraw(canvas: Canvas) {
        if (width <= 0 || height <= 0 || minDim <= 0f) return

        // Smooth easing so live voice amplitude never jitters or snaps harshly
        val ease = if (targetAmplitude > smoothedAmplitude) 0.24f else 0.10f
        smoothedAmplitude += (targetAmplitude - smoothedAmplitude) * ease

        val rad = phase * (2.0 * PI)
        val idleWave = 0.045f * sin(rad * 1.4).toFloat()
        val voiceLift = smoothedAmplitude * bodyRect.height() * 0.34f
        val sharePulse = if (isScreenSharing) 0.08f * sin(rad * 2.5).toFloat() else 0f

        // 1. Subtle ambient shadow halo under orb/pill
        canvas.drawRoundRect(
            0f,
            bodyRect.height() * 0.04f,
            width.toFloat(),
            height.toFloat(),
            height / 2f,
            height / 2f,
            shadowPaint,
        )

        // 2. Clipped frosted white glass capsule + drifting bottom cloud aurora
        canvas.save()
        canvas.clipPath(clipPath)

        // White top-to-soft-blue glass base
        canvas.drawRoundRect(bodyRect, cornerRadius, cornerRadius, bodyPaint)

        // Soft rising atmospheric mist floor
        val baseOffsetY = -(voiceLift * 0.65f + bodyRect.height() * sharePulse)
        canvas.save()
        canvas.translate(0f, baseOffsetY)
        canvas.drawRect(bodyRect.left, bodyRect.top, bodyRect.right, bodyRect.bottom + bodyRect.height() * 0.35f, auroraBasePaint)
        canvas.restore()

        val spreadX = bodyRect.width() * (if (isPillMode) 0.32f else 0.28f)
        val wobbleY = bodyRect.height() * (0.04f + smoothedAmplitude * 0.09f)
        val baseMistY = bodyRect.bottom - bodyRect.height() * (0.06f + idleWave) - voiceLift

        // Left cyan cloud puff
        val leftX = cx - spreadX + sin(rad * 1.3).toFloat() * bodyRect.width() * 0.09f
        val leftY = baseMistY + cos(rad * 1.7).toFloat() * wobbleY
        val leftScale = 1f + smoothedAmplitude * 0.28f
        canvas.save()
        canvas.translate(leftX, leftY)
        canvas.scale(leftScale, leftScale)
        canvas.drawCircle(0f, 0f, minDim * 0.58f, mistLeftPaint)
        canvas.restore()

        // Center deep royal blue cloud puff
        val midX = cx + cos(rad * 1.1).toFloat() * bodyRect.width() * 0.10f
        val midY = baseMistY - bodyRect.height() * 0.02f + sin(rad * 1.9).toFloat() * wobbleY
        val midScale = 1f + smoothedAmplitude * 0.32f
        canvas.save()
        canvas.translate(midX, midY)
        canvas.scale(midScale, midScale)
        canvas.drawCircle(0f, 0f, minDim * 0.62f, mistCenterPaint)
        canvas.restore()

        // Right lavender-pink warm prismatic cloud puff
        val rightX = cx + spreadX + cos(rad * 1.5 + 1.1).toFloat() * bodyRect.width() * 0.08f
        val rightY = baseMistY + sin(rad * 1.4 + 0.8).toFloat() * wobbleY
        val rightScale = 1f + smoothedAmplitude * 0.24f
        canvas.save()
        canvas.translate(rightX, rightY)
        canvas.scale(rightScale, rightScale)
        canvas.drawCircle(0f, 0f, minDim * 0.54f, mistRightPaint)
        canvas.restore()

        // Soft glossy white upper dome highlight preserving bright airy top
        canvas.drawRoundRect(bodyRect, cornerRadius, cornerRadius, topSheenPaint)

        canvas.restore()

        // 3. Ultra-subtle frosted white specular rim
        canvas.drawRoundRect(bodyRect, cornerRadius, cornerRadius, hairlineRimPaint)
    }

    fun startAnimation() {
        if (animator?.isRunning == true) return
        animator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 5600L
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
