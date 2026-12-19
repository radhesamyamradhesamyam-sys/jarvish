package com.example.ui.components

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.example.ui.state.LiveVoiceState
import com.example.ui.theme.JarvishActionBlue
import com.example.ui.theme.JarvishCyan
import com.example.ui.theme.JarvishCyanGlow
import com.example.ui.theme.JarvishCyanSoft
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

@Composable
fun JarvishHolographicCore(
    modifier: Modifier = Modifier,
    voiceState: LiveVoiceState = LiveVoiceState.IDLE,
    micLevel: Float = 0f,
    contentDescriptionText: String = "Jarvish holographic core",
) {
    val infiniteTransition = rememberInfiniteTransition(label = "jarvish_core_transition")

    val slowRotation by infiniteTransition.animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(
            animation = tween(
                durationMillis = when (voiceState) {
                    LiveVoiceState.IDLE -> 22000
                    LiveVoiceState.LISTENING -> 10000
                    LiveVoiceState.THINKING -> 3800
                    LiveVoiceState.SPEAKING -> 7500
                },
                easing = LinearEasing,
            ),
            repeatMode = RepeatMode.Restart,
        ),
        label = "outer_rotation",
    )

    val counterRotation by infiniteTransition.animateFloat(
        initialValue = 360f,
        targetValue = 0f,
        animationSpec = infiniteRepeatable(
            animation = tween(
                durationMillis = when (voiceState) {
                    LiveVoiceState.IDLE -> 15000
                    LiveVoiceState.LISTENING -> 7200
                    LiveVoiceState.THINKING -> 2600
                    LiveVoiceState.SPEAKING -> 5200
                },
                easing = LinearEasing,
            ),
            repeatMode = RepeatMode.Restart,
        ),
        label = "inner_rotation",
    )

    val breathPhase by infiniteTransition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(
                durationMillis = when (voiceState) {
                    LiveVoiceState.IDLE -> 3200
                    LiveVoiceState.LISTENING -> 1300
                    LiveVoiceState.THINKING -> 900
                    LiveVoiceState.SPEAKING -> 680
                },
                easing = FastOutSlowInEasing,
            ),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "breath_phase",
    )

    val wavePhase by infiniteTransition.animateFloat(
        initialValue = 0f,
        targetValue = (2f * PI).toFloat(),
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1800, easing = LinearEasing),
            repeatMode = RepeatMode.Restart,
        ),
        label = "wave_phase",
    )

    val smoothedMic by animateFloatAsState(
        targetValue = micLevel.coerceIn(0f, 1f),
        animationSpec = spring(stiffness = 220f, dampingRatio = 0.65f),
        label = "mic_smooth",
    )

    val energyBoost = when (voiceState) {
        LiveVoiceState.IDLE -> breathPhase * 0.035f
        LiveVoiceState.LISTENING -> 0.06f + breathPhase * 0.06f + smoothedMic * 0.14f
        LiveVoiceState.THINKING -> 0.08f + breathPhase * 0.05f
        LiveVoiceState.SPEAKING -> 0.09f + breathPhase * 0.11f
    }

    Spacer(
        modifier = modifier
            .graphicsLayer { }
            .semantics {
                contentDescription = contentDescriptionText
            }
            .drawWithCache {
                val diameter = size.minDimension
                val radius = diameter / 2f
                val center = Offset(size.width / 2f, size.height / 2f)
                val arcBrush = Brush.sweepGradient(
                    colors = listOf(
                        JarvishCyan,
                        JarvishActionBlue,
                        JarvishCyanGlow,
                        JarvishCyan,
                    ),
                    center = center,
                )
                val ambientBrush = Brush.radialGradient(
                    colors = listOf(
                        JarvishCyan.copy(alpha = 0.24f),
                        JarvishActionBlue.copy(alpha = 0.10f),
                        Color.Transparent,
                    ),
                    center = center,
                    radius = radius,
                )
                val glassBrush = Brush.radialGradient(
                    colors = listOf(
                        JarvishCyanSoft.copy(alpha = 0.9f),
                        JarvishCyan.copy(alpha = 0.22f),
                        Color.Transparent,
                    ),
                    center = center,
                    radius = radius * 0.48f,
                )
                val dotBrush = Brush.radialGradient(
                    colors = listOf(
                        Color.White,
                        JarvishCyanGlow,
                        JarvishCyan,
                        JarvishActionBlue,
                    ),
                    center = Offset(
                        center.x - radius * 0.04f,
                        center.y - radius * 0.04f,
                    ),
                    radius = radius * 0.24f,
                )
                val hairlineStroke = Stroke(width = diameter * 0.004f)
                val majorTickStroke = diameter * 0.009f
                val minorTickStroke = diameter * 0.0045f
                val primaryStrokeIdle = Stroke(width = diameter * 0.024f, cap = StrokeCap.Round)
                val primaryStrokeThink = Stroke(width = diameter * 0.028f, cap = StrokeCap.Round)
                val innerStroke = Stroke(width = diameter * 0.015f, cap = StrokeCap.Round)

                onDrawBehind {
                    val primaryStroke = if (voiceState == LiveVoiceState.THINKING) primaryStrokeThink else primaryStrokeIdle

                    // 1. Soft atmospheric radial glow behind the holographic ring
                    drawCircle(
                        brush = ambientBrush,
                        radius = radius,
                        center = center,
                        alpha = (0.72f + energyBoost * 1.1f).coerceIn(0f, 1f),
                    )

                    // 2. Outer whisper hairline orbit
                    val outerRingRadius = radius * (0.88f + energyBoost * 0.06f)
                    drawCircle(
                        color = JarvishCyan.copy(alpha = 0.18f),
                        radius = outerRingRadius,
                        center = center,
                        style = hairlineStroke,
                    )

                    // 3. Rotating precision telemetry ticks (subtle aerospace feel)
                    rotate(degrees = slowRotation * 0.35f, pivot = center) {
                        val tickCount = 48
                        val tickInnerBase = radius * 0.78f
                        val tickOuter = radius * 0.84f
                        for (i in 0 until tickCount) {
                            val angleRad = (i * (360f / tickCount)) * (PI / 180.0)
                            val isMajor = i % 6 == 0
                            val inner = if (isMajor) tickInnerBase - radius * 0.025f else tickInnerBase
                            val cosA = cos(angleRad).toFloat()
                            val sinA = sin(angleRad).toFloat()
                            val pulseMod = if (voiceState == LiveVoiceState.SPEAKING) {
                                (sin(wavePhase + i * 0.52f) * 0.5f + 0.5f) * radius * 0.03f
                            } else {
                                0f
                            }
                            drawLine(
                                color = if (isMajor) {
                                    JarvishActionBlue.copy(alpha = 0.42f)
                                } else {
                                    JarvishCyan.copy(alpha = 0.22f)
                                },
                                start = Offset(center.x + cosA * inner, center.y + sinA * inner),
                                end = Offset(
                                    center.x + cosA * (tickOuter + pulseMod),
                                    center.y + sinA * (tickOuter + pulseMod),
                                ),
                                strokeWidth = if (isMajor) majorTickStroke else minorTickStroke,
                                cap = StrokeCap.Round,
                            )
                        }
                    }

                    // 4. Primary segmented outer holographic arc ring
                    val primaryArcRadius = radius * (0.69f + energyBoost * 0.08f)
                    val primaryTopLeft = Offset(center.x - primaryArcRadius, center.y - primaryArcRadius)
                    val primarySize = Size(primaryArcRadius * 2f, primaryArcRadius * 2f)

                    rotate(degrees = slowRotation, pivot = center) {
                        drawArc(
                            brush = arcBrush,
                            startAngle = 15f,
                            sweepAngle = 110f,
                            useCenter = false,
                            topLeft = primaryTopLeft,
                            size = primarySize,
                            style = primaryStroke,
                        )
                        drawArc(
                            brush = arcBrush,
                            startAngle = 155f,
                            sweepAngle = 86f,
                            useCenter = false,
                            topLeft = primaryTopLeft,
                            size = primarySize,
                            style = primaryStroke,
                        )
                        drawArc(
                            brush = arcBrush,
                            startAngle = 272f,
                            sweepAngle = 64f,
                            useCenter = false,
                            topLeft = primaryTopLeft,
                            size = primarySize,
                            style = primaryStroke,
                        )
                    }

                    // 5. Counter-rotating inner precision arc ring
                    val innerArcRadius = radius * (0.50f + energyBoost * 0.09f)
                    val innerTopLeft = Offset(center.x - innerArcRadius, center.y - innerArcRadius)
                    val innerSize = Size(innerArcRadius * 2f, innerArcRadius * 2f)

                    rotate(degrees = counterRotation, pivot = center) {
                        drawArc(
                            color = JarvishActionBlue.copy(alpha = 0.72f),
                            startAngle = 0f,
                            sweepAngle = 92f,
                            useCenter = false,
                            topLeft = innerTopLeft,
                            size = innerSize,
                            style = innerStroke,
                        )
                        drawArc(
                            color = JarvishCyan.copy(alpha = 0.85f),
                            startAngle = 128f,
                            sweepAngle = 104f,
                            useCenter = false,
                            topLeft = innerTopLeft,
                            size = innerSize,
                            style = innerStroke,
                        )
                        drawArc(
                            color = JarvishCyanGlow.copy(alpha = 0.6f),
                            startAngle = 264f,
                            sweepAngle = 68f,
                            useCenter = false,
                            topLeft = innerTopLeft,
                            size = innerSize,
                            style = innerStroke,
                        )
                    }

                    // 6. Luminous inner glass disc
                    val coreDiscRadius = radius * (0.31f + energyBoost * 0.08f)
                    drawCircle(
                        brush = glassBrush,
                        radius = coreDiscRadius * 1.35f,
                        center = center,
                    )

                    // 7. Crisp bright central energy dot
                    val energyDotRadius = radius * (0.14f + energyBoost * 0.09f)
                    drawCircle(
                        brush = dotBrush,
                        radius = energyDotRadius,
                        center = center,
                    )
                }
            },
    )
}

@Composable
fun JarvishMiniCore(
    modifier: Modifier = Modifier,
    size: Dp = 22.dp,
) {
    val infiniteTransition = rememberInfiniteTransition(label = "mini_core")
    val rotation by infiniteTransition.animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 12000, easing = LinearEasing),
            repeatMode = RepeatMode.Restart,
        ),
        label = "mini_rotation",
    )

    Canvas(modifier = modifier.size(size)) {
        val d = this.size.minDimension
        val r = d / 2f
        val c = Offset(this.size.width / 2f, this.size.height / 2f)

        drawCircle(
            brush = Brush.radialGradient(
                colors = listOf(JarvishCyan.copy(alpha = 0.26f), Color.Transparent),
                center = c,
                radius = r,
            ),
            radius = r,
            center = c,
        )

        val arcR = r * 0.78f
        rotate(degrees = rotation, pivot = c) {
            drawArc(
                color = JarvishCyan,
                startAngle = 0f,
                sweepAngle = 140f,
                useCenter = false,
                topLeft = Offset(c.x - arcR, c.y - arcR),
                size = Size(arcR * 2f, arcR * 2f),
                style = Stroke(width = d * 0.11f, cap = StrokeCap.Round),
            )
            drawArc(
                color = JarvishActionBlue,
                startAngle = 180f,
                sweepAngle = 130f,
                useCenter = false,
                topLeft = Offset(c.x - arcR, c.y - arcR),
                size = Size(arcR * 2f, arcR * 2f),
                style = Stroke(width = d * 0.11f, cap = StrokeCap.Round),
            )
        }

        drawCircle(
            brush = Brush.radialGradient(
                colors = listOf(Color.White, JarvishCyan, JarvishActionBlue),
                center = c,
                radius = r * 0.34f,
            ),
            radius = r * 0.28f,
            center = c,
        )
    }
}

@Composable
fun JarvishWaveformGlyph(
    modifier: Modifier = Modifier,
    color: Color = Color.White,
) {
    Canvas(modifier = modifier.size(20.dp)) {
        val w = size.width
        val h = size.height
        val cy = h / 2f
        val stroke = w * 0.11f
        val barHeights = listOf(0.32f, 0.72f, 0.96f, 0.56f, 0.30f)
        val xs = listOf(0.14f, 0.32f, 0.50f, 0.68f, 0.86f)
        barHeights.forEachIndexed { index, ratio ->
            val half = (h * ratio) / 2f
            val x = w * xs[index]
            drawLine(
                color = color,
                start = Offset(x, cy - half),
                end = Offset(x, cy + half),
                strokeWidth = stroke,
                cap = StrokeCap.Round,
            )
        }
    }
}
