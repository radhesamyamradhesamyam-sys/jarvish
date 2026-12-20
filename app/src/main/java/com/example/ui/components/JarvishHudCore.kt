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
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.R
import com.example.ui.state.LiveVoiceState
import com.example.ui.theme.HudElectricBlue
import com.example.ui.theme.HudNeonCyan
import com.example.ui.theme.JarvishHudColors
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * Multi-layered futuristic holographic HUD core ring inspired by the J.A.R.V.I.S cyan reactor:
 *  - Outer segmented cyan (#00E5FF) & electric blue (#0077FF) rotating arcs with 60 telemetry ticks
 *    and glowing orbital telemetry dots.
 *  - Inner counter-rotating reactor ring that expands and pulses with real-time voice RMS amplitude.
 *  - Crisp glowing "J.A.R.V.I.S.H" typography centered inside the core chamber.
 *
 * All brushes and strokes are cached via `drawWithCache` for smooth 120fps Canvas performance.
 */
@Composable
fun JarvishHudCore(
    modifier: Modifier = Modifier,
    voiceState: LiveVoiceState = LiveVoiceState.IDLE,
    micLevel: Float = 0f,
    showBrandLabel: Boolean = true,
    contentDescriptionText: String = stringResource(R.string.cd_jarvish_core),
) {
    val palette = JarvishHudColors
    val isDark = palette.isDark
    val cyanColor = if (isDark) HudNeonCyan else palette.accentCyan
    val blueColor = if (isDark) HudElectricBlue else palette.accentBlue

    val infiniteTransition = rememberInfiniteTransition(label = "jarvish_hud_core")

    val outerRotation by infiniteTransition.animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(
            animation = tween(
                durationMillis = when (voiceState) {
                    LiveVoiceState.IDLE -> 20000
                    LiveVoiceState.LISTENING -> 9500
                    LiveVoiceState.THINKING -> 3200
                    LiveVoiceState.SPEAKING -> 6800
                },
                easing = LinearEasing,
            ),
            repeatMode = RepeatMode.Restart,
        ),
        label = "hud_outer_rot",
    )

    val counterRotation by infiniteTransition.animateFloat(
        initialValue = 360f,
        targetValue = 0f,
        animationSpec = infiniteRepeatable(
            animation = tween(
                durationMillis = when (voiceState) {
                    LiveVoiceState.IDLE -> 13000
                    LiveVoiceState.LISTENING -> 6200
                    LiveVoiceState.THINKING -> 2200
                    LiveVoiceState.SPEAKING -> 4600
                },
                easing = LinearEasing,
            ),
            repeatMode = RepeatMode.Restart,
        ),
        label = "hud_inner_rot",
    )

    val dotOrbit by infiniteTransition.animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 15000, easing = LinearEasing),
            repeatMode = RepeatMode.Restart,
        ),
        label = "hud_dot_orbit",
    )

    val breathPhase by infiniteTransition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(
                durationMillis = when (voiceState) {
                    LiveVoiceState.IDLE -> 2900
                    LiveVoiceState.LISTENING -> 1100
                    LiveVoiceState.THINKING -> 800
                    LiveVoiceState.SPEAKING -> 620
                },
                easing = FastOutSlowInEasing,
            ),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "hud_breath",
    )

    val wavePhase by infiniteTransition.animateFloat(
        initialValue = 0f,
        targetValue = (2f * PI).toFloat(),
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1600, easing = LinearEasing),
            repeatMode = RepeatMode.Restart,
        ),
        label = "hud_wave",
    )

    val smoothedMic by animateFloatAsState(
        targetValue = micLevel.coerceIn(0f, 1f),
        animationSpec = spring(stiffness = 260f, dampingRatio = 0.68f),
        label = "hud_mic_smooth",
    )

    val energyPulse = when (voiceState) {
        LiveVoiceState.IDLE -> breathPhase * 0.03f
        LiveVoiceState.LISTENING -> 0.04f + breathPhase * 0.05f + smoothedMic * 0.14f
        LiveVoiceState.THINKING -> 0.07f + breathPhase * 0.05f
        LiveVoiceState.SPEAKING -> 0.08f + breathPhase * 0.09f + smoothedMic * 0.08f
    }

    Box(
        modifier = modifier
            .semantics { contentDescription = contentDescriptionText },
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer { }
                .drawWithCache {
                    val diameter = size.minDimension
                    val radius = diameter / 2f
                    val center = Offset(size.width / 2f, size.height / 2f)

                    val backdropGlow = Brush.radialGradient(
                        colors = if (isDark) {
                            listOf(
                                cyanColor.copy(alpha = 0.24f),
                                blueColor.copy(alpha = 0.14f),
                                Color(0xFF060B14).copy(alpha = 0.35f),
                                Color.Transparent,
                            )
                        } else {
                            listOf(
                                cyanColor.copy(alpha = 0.22f),
                                blueColor.copy(alpha = 0.09f),
                                Color.Transparent,
                            )
                        },
                        center = center,
                        radius = radius,
                    )

                    val innerChamberBrush = Brush.radialGradient(
                        colors = if (isDark) {
                            listOf(
                                Color(0xFF0B1A2E).copy(alpha = 0.92f),
                                Color(0xFF06101F).copy(alpha = 0.85f),
                                cyanColor.copy(alpha = 0.14f),
                            )
                        } else {
                            listOf(
                                Color.White.copy(alpha = 0.96f),
                                palette.accentSoft.copy(alpha = 0.72f),
                                cyanColor.copy(alpha = 0.18f),
                            )
                        },
                        center = center,
                        radius = radius * 0.56f,
                    )

                    val primarySweep = Brush.sweepGradient(
                        colors = listOf(
                            cyanColor,
                            blueColor,
                            cyanColor.copy(alpha = 0.45f),
                            cyanColor,
                        ),
                        center = center,
                    )

                    val hairline = Stroke(width = diameter * 0.0042f)
                    val outerArcThick = Stroke(width = diameter * 0.026f, cap = StrokeCap.Butt)
                    val outerArcGlow = Stroke(width = diameter * 0.056f, cap = StrokeCap.Round)
                    val innerArcStroke = Stroke(width = diameter * 0.015f, cap = StrokeCap.Round)
                    val innerSubArcStroke = Stroke(width = diameter * 0.007f, cap = StrokeCap.Round)
                    val majorTickWidth = diameter * 0.009f
                    val minorTickWidth = diameter * 0.0042f

                    onDrawBehind {
                        // 1. Atmospheric obsidian/cyan halo
                        drawCircle(
                            brush = backdropGlow,
                            radius = radius * (0.98f + energyPulse * 0.10f),
                            center = center,
                        )

                        // 2. Outer whisper orbit ring + subtle compass crosshairs
                        val outerOrbitR = radius * 0.93f
                        drawCircle(
                            color = cyanColor.copy(alpha = if (isDark) 0.24f else 0.20f),
                            radius = outerOrbitR,
                            center = center,
                            style = hairline,
                        )
                        for (q in 0 until 4) {
                            val angle = q * 90.0 * (PI / 180.0)
                            val cx = cos(angle).toFloat()
                            val sy = sin(angle).toFloat()
                            drawLine(
                                color = cyanColor.copy(alpha = if (isDark) 0.42f else 0.30f),
                                start = Offset(center.x + cx * (outerOrbitR - radius * 0.045f), center.y + sy * (outerOrbitR - radius * 0.045f)),
                                end = Offset(center.x + cx * (outerOrbitR + radius * 0.03f), center.y + sy * (outerOrbitR + radius * 0.03f)),
                                strokeWidth = majorTickWidth,
                                cap = StrokeCap.Round,
                            )
                        }

                        // 3. Glowing orbital telemetry dots
                        val dotAngles = floatArrayOf(0f, 118f, 232f, 304f)
                        for (idx in dotAngles.indices) {
                            val a = (dotOrbit + dotAngles[idx]) * (PI / 180.0)
                            val dotPos = Offset(
                                center.x + cos(a).toFloat() * outerOrbitR,
                                center.y + sin(a).toFloat() * outerOrbitR,
                            )
                            val dotRadius = radius * (if (idx % 2 == 0) 0.024f else 0.014f)
                            drawCircle(
                                color = (if (idx % 2 == 0) cyanColor else blueColor).copy(alpha = if (isDark) 0.42f else 0.28f),
                                radius = dotRadius * 2.2f,
                                center = dotPos,
                            )
                            drawCircle(
                                color = if (isDark) Color.White else cyanColor,
                                radius = dotRadius,
                                center = dotPos,
                            )
                        }

                        // 4. Precision 60-tick aerospace ring (pulses slightly during audio activity)
                        rotate(degrees = outerRotation * 0.25f, pivot = center) {
                            val tickCount = 60
                            val tickBaseInner = radius * 0.80f
                            val tickBaseOuter = radius * 0.86f
                            for (i in 0 until tickCount) {
                                val a = i * (360.0 / tickCount) * (PI / 180.0)
                                val isMajor = i % 5 == 0
                                val inner = if (isMajor) tickBaseInner - radius * 0.028f else tickBaseInner
                                val audioWave = if (voiceState == LiveVoiceState.LISTENING || voiceState == LiveVoiceState.SPEAKING) {
                                    (sin(wavePhase + i * 0.45f) * 0.5f + 0.5f) * radius * (0.018f + smoothedMic * 0.045f)
                                } else {
                                    0f
                                }
                                val ca = cos(a).toFloat()
                                val sa = sin(a).toFloat()
                                drawLine(
                                    color = when {
                                        isMajor && isDark -> cyanColor.copy(alpha = 0.72f)
                                        isMajor -> blueColor.copy(alpha = 0.52f)
                                        isDark -> cyanColor.copy(alpha = 0.26f)
                                        else -> cyanColor.copy(alpha = 0.24f)
                                    },
                                    start = Offset(center.x + ca * inner, center.y + sa * inner),
                                    end = Offset(center.x + ca * (tickBaseOuter + audioWave), center.y + sa * (tickBaseOuter + audioWave)),
                                    strokeWidth = if (isMajor) majorTickWidth else minorTickWidth,
                                    cap = StrokeCap.Round,
                                )
                            }
                        }

                        // 5. Outer segmented cyan (#00E5FF) & electric blue (#0077FF) rotating arc ring
                        val primaryR = radius * (0.71f + energyPulse * 0.08f)
                        val primaryTopLeft = Offset(center.x - primaryR, center.y - primaryR)
                        val primarySize = Size(primaryR * 2f, primaryR * 2f)

                        rotate(degrees = outerRotation, pivot = center) {
                            // Soft neon halo pass behind segmented arcs
                            drawArc(
                                color = cyanColor.copy(alpha = if (isDark) 0.16f else 0.10f),
                                startAngle = 8f,
                                sweepAngle = 104f,
                                useCenter = false,
                                topLeft = primaryTopLeft,
                                size = primarySize,
                                style = outerArcGlow,
                            )
                            drawArc(
                                color = blueColor.copy(alpha = if (isDark) 0.18f else 0.10f),
                                startAngle = 152f,
                                sweepAngle = 92f,
                                useCenter = false,
                                topLeft = primaryTopLeft,
                                size = primarySize,
                                style = outerArcGlow,
                            )
                            // Crisp segmented high-contrast HUD arcs
                            drawArc(
                                brush = primarySweep,
                                startAngle = 8f,
                                sweepAngle = 104f,
                                useCenter = false,
                                topLeft = primaryTopLeft,
                                size = primarySize,
                                style = outerArcThick,
                            )
                            drawArc(
                                color = blueColor.copy(alpha = 0.90f),
                                startAngle = 132f,
                                sweepAngle = 22f,
                                useCenter = false,
                                topLeft = primaryTopLeft,
                                size = primarySize,
                                style = outerArcThick,
                            )
                            drawArc(
                                brush = primarySweep,
                                startAngle = 166f,
                                sweepAngle = 82f,
                                useCenter = false,
                                topLeft = primaryTopLeft,
                                size = primarySize,
                                style = outerArcThick,
                            )
                            drawArc(
                                color = cyanColor.copy(alpha = 0.85f),
                                startAngle = 272f,
                                sweepAngle = 56f,
                                useCenter = false,
                                topLeft = primaryTopLeft,
                                size = primarySize,
                                style = outerArcThick,
                            )
                        }

                        // 6. Counter-rotating inner reactor ring (expands dynamically with voice RMS!)
                        val innerR = radius * (0.56f + energyPulse * 0.22f)
                        val innerTopLeft = Offset(center.x - innerR, center.y - innerR)
                        val innerSize = Size(innerR * 2f, innerR * 2f)

                        rotate(degrees = counterRotation, pivot = center) {
                            drawArc(
                                color = blueColor.copy(alpha = if (isDark) 0.88f else 0.72f),
                                startAngle = 0f,
                                sweepAngle = 68f,
                                useCenter = false,
                                topLeft = innerTopLeft,
                                size = innerSize,
                                style = innerArcStroke,
                            )
                            drawArc(
                                color = cyanColor.copy(alpha = if (isDark) 0.95f else 0.85f),
                                startAngle = 92f,
                                sweepAngle = 78f,
                                useCenter = false,
                                topLeft = innerTopLeft,
                                size = innerSize,
                                style = innerArcStroke,
                            )
                            drawArc(
                                color = blueColor.copy(alpha = 0.72f),
                                startAngle = 194f,
                                sweepAngle = 54f,
                                useCenter = false,
                                topLeft = innerTopLeft,
                                size = innerSize,
                                style = innerArcStroke,
                            )
                            drawArc(
                                color = cyanColor.copy(alpha = 0.85f),
                                startAngle = 270f,
                                sweepAngle = 64f,
                                useCenter = false,
                                topLeft = innerTopLeft,
                                size = innerSize,
                                style = innerArcStroke,
                            )
                            // Thin inner concentric dashed hairline
                            val subR = innerR * 0.88f
                            val subTL = Offset(center.x - subR, center.y - subR)
                            val subSize = Size(subR * 2f, subR * 2f)
                            for (seg in 0 until 6) {
                                drawArc(
                                    color = cyanColor.copy(alpha = if (isDark) 0.45f else 0.35f),
                                    startAngle = seg * 60f,
                                    sweepAngle = 28f,
                                    useCenter = false,
                                    topLeft = subTL,
                                    size = subSize,
                                    style = innerSubArcStroke,
                                )
                            }
                        }

                        // 7. Central translucent glass chamber framing "J.A.R.V.I.S.H"
                        val chamberR = radius * (0.43f + energyPulse * 0.09f)
                        drawCircle(
                            brush = innerChamberBrush,
                            radius = chamberR,
                            center = center,
                        )
                        drawCircle(
                            color = cyanColor.copy(alpha = if (isDark) 0.48f else 0.32f),
                            radius = chamberR,
                            center = center,
                            style = hairline,
                        )
                    }
                },
        )

        if (showBrandLabel) {
            Text(
                text = stringResource(R.string.hud_core_brand),
                style = TextStyle(
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.Bold,
                    fontSize = 11.sp,
                    letterSpacing = 2.0.sp,
                    color = if (isDark) Color(0xFFE0FAFF) else palette.accentBlue,
                    shadow = if (isDark) {
                        Shadow(
                            color = HudNeonCyan.copy(alpha = 0.85f),
                            offset = Offset.Zero,
                            blurRadius = 14f,
                        )
                    } else {
                        Shadow(
                            color = palette.accentCyan.copy(alpha = 0.35f),
                            offset = Offset.Zero,
                            blurRadius = 6f,
                        )
                    },
                ),
                maxLines = 1,
            )
        }
    }
}

/**
 * Real-time animated neon cyan audio equalizer bars displayed inside the floating pill bar
 * whenever Jarvish is actively listening to the microphone.
 */
@Composable
fun JarvishEqualizerBars(
    micLevel: Float,
    color: Color,
    modifier: Modifier = Modifier,
    barWidth: Dp = 28.dp,
    barHeight: Dp = 20.dp,
) {
    val transition = rememberInfiniteTransition(label = "hud_eq_bars")
    val phase by transition.animateFloat(
        initialValue = 0f,
        targetValue = (2f * PI).toFloat(),
        animationSpec = infiniteRepeatable(
            animation = tween(900, easing = LinearEasing),
            repeatMode = RepeatMode.Restart,
        ),
        label = "hud_eq_phase",
    )
    val smoothLevel by animateFloatAsState(
        targetValue = micLevel.coerceIn(0.18f, 1f),
        animationSpec = tween(90),
        label = "hud_eq_smooth",
    )

    Canvas(modifier = modifier.width(barWidth).height(barHeight)) {
        val count = 5
        val spacing = size.width / count
        val stroke = spacing * 0.42f
        val cy = size.height / 2f
        val baseWeights = floatArrayOf(0.45f, 0.80f, 1.0f, 0.72f, 0.42f)
        for (i in 0 until count) {
            val anim = (sin(phase + i * 1.15f) * 0.5f + 0.5f)
            val heightRatio = (0.22f + anim * 0.78f * baseWeights[i] * smoothLevel).coerceIn(0.18f, 0.96f)
            val half = (size.height * heightRatio) / 2f
            val x = spacing * i + spacing / 2f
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
