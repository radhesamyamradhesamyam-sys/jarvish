package com.example.floating

import androidx.compose.animation.animateColorAsState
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
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * Shared 60 FPS Gemini Live audio-reactive Cloud Circle Orb composable.
 * Used identically both inside the in-app Live Voice screen (LiveModeOverlay)
 * and as the floating WindowManager overlay outside the app (JarvishInstantOrbService).
 *
 * Smoothly blooms outward ("glow up") when speech amplitude rises (mic RMS or TTS output)
 * and contracts back ("glow down") during silence using a fast damped spring.
 */
@Composable
fun GeminiReactiveCloudOrb(
    mode: String,
    voiceAmplitude: Float,
    modifier: Modifier = Modifier,
    orbSize: Dp = 92.dp,
    emotion: String = "NEUTRAL",
    isMuted: Boolean = false,
    isScreenSharing: Boolean = false,
    enableGestures: Boolean = true,
    contentDescriptionText: String = "Jarvish Cloud Orb",
    onTap: (() -> Unit)? = null,
    onDoubleTap: (() -> Unit)? = null,
    onLongPress: (() -> Unit)? = null,
    onDragStart: (() -> Unit)? = null,
    onDragEnd: (() -> Unit)? = null,
    onDrag: ((Float, Float) -> Unit)? = null,
) {
    val targetLevel = when {
        isMuted -> 0.16f
        mode.equals("IDLE", ignoreCase = true) -> 0.14f
        else -> voiceAmplitude.coerceIn(0.10f, 1.0f)
    }

    // Fast spring response so speaking or activation instantly blooms outward with zero lag
    val reactiveLevel by animateFloatAsState(
        targetValue = targetLevel,
        animationSpec = spring(
            dampingRatio = 0.54f,
            stiffness = 620f,
        ),
        label = "voice_glow_level",
    )

    val normalizedEmotion = emotion.trim().uppercase()
    val targetPrimary = when {
        isMuted -> Color(0xFF7DD3FC) // Calm sky standby (clearly alive, not dead grey)
        normalizedEmotion == "EXCITED" -> Color(0xFFF59E0B)
        normalizedEmotion == "HAPPY" -> Color(0xFF10B981)
        normalizedEmotion == "CARING" -> Color(0xFFEC4899)
        normalizedEmotion == "SERIOUS" -> Color(0xFF6366F1)
        else -> Color(0xFF38BDF8) // Gemini sky cyan
    }
    val targetSecondary = when {
        isMuted -> Color(0xFFA5B4FC) // Soft periwinkle standby
        normalizedEmotion == "EXCITED" -> Color(0xFFF472B6)
        normalizedEmotion == "HAPPY" -> Color(0xFF38BDF8)
        normalizedEmotion == "CARING" -> Color(0xFFC084FC)
        normalizedEmotion == "SERIOUS" -> Color(0xFF7C3AED)
        else -> Color(0xFF818CF8) // Gemini violet-indigo
    }
    val targetDeep = when {
        isMuted -> Color(0xFF60A5FA) // Calm active blue
        normalizedEmotion == "EXCITED" -> Color(0xFFF97316)
        normalizedEmotion == "HAPPY" -> Color(0xFF06B6D4)
        normalizedEmotion == "CARING" -> Color(0xFFF472B6)
        normalizedEmotion == "SERIOUS" -> Color(0xFF2563EB)
        else -> Color(0xFF3B82F6) // Royal blue
    }

    val primaryColor by animateColorAsState(
        targetValue = targetPrimary,
        animationSpec = tween(320, easing = FastOutSlowInEasing),
        label = "orb_primary_color",
    )
    val secondaryColor by animateColorAsState(
        targetValue = targetSecondary,
        animationSpec = tween(320, easing = FastOutSlowInEasing),
        label = "orb_secondary_color",
    )
    val deepColor by animateColorAsState(
        targetValue = targetDeep,
        animationSpec = tween(320, easing = FastOutSlowInEasing),
        label = "orb_deep_color",
    )

    val infiniteTransition = rememberInfiniteTransition(label = "gemini_cloud_shimmer")
    val phase by infiniteTransition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 3200, easing = LinearEasing),
            repeatMode = RepeatMode.Restart,
        ),
        label = "orb_phase",
    )
    val shimmer by infiniteTransition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 2200, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "orb_shimmer",
    )

    val isThinking = mode.equals("THINKING", ignoreCase = true)
    val isSpeaking = mode.equals("SPEAKING", ignoreCase = true)

    var gestureModifier = modifier
        .size(orbSize)
        .semantics { contentDescription = contentDescriptionText }
        .testTag("gemini_reactive_cloud_orb")

    if (enableGestures) {
        if (onDrag != null) {
            gestureModifier = gestureModifier.pointerInput(Unit) {
                detectDragGestures(
                    onDragStart = { onDragStart?.invoke() },
                    onDragEnd = { onDragEnd?.invoke() },
                    onDragCancel = { onDragEnd?.invoke() },
                ) { change, dragAmount ->
                    change.consume()
                    onDrag(dragAmount.x, dragAmount.y)
                }
            }
        }
        if (onTap != null || onDoubleTap != null || onLongPress != null) {
            gestureModifier = gestureModifier.pointerInput(Unit) {
                detectTapGestures(
                    onTap = { onTap?.invoke() },
                    onDoubleTap = { onDoubleTap?.invoke() },
                    onLongPress = { onLongPress?.invoke() },
                )
            }
        }
    }

    Box(
        modifier = gestureModifier,
        contentAlignment = Alignment.Center,
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val minDim = size.minDimension
            val center = Offset(size.width / 2f, size.height / 2f)
            val rad = phase * (2.0 * PI)
            val energy = ((reactiveLevel - 0.10f) / 0.90f).coerceIn(0f, 1f)
            val idleBreath = 0.032f * sin(rad * 1.5).toFloat()
            val sharePulse = if (isScreenSharing) 0.045f * sin(rad * 2.6).toFloat() else 0f
            val modeBoost = when {
                isMuted -> 0f
                isSpeaking -> 0.10f
                isThinking -> 0.06f * shimmer
                else -> 0f
            }

            // Outer cyan-violet aura expands & brightens strongly as voice level rises ("glow up")
            val haloRadius = (minDim * (0.41f + 0.09f * energy + idleBreath * 0.45f + modeBoost * 0.25f))
                .coerceAtMost(minDim * 0.50f)
            val haloAlphaOuter = (if (isMuted) 0.28f else 0.34f + energy * 0.44f + modeBoost).coerceIn(0f, 0.88f)
            val haloAlphaMid = (if (isMuted) 0.15f else 0.18f + energy * 0.30f).coerceIn(0f, 0.62f)

            drawCircle(
                brush = Brush.radialGradient(
                    colorStops = arrayOf(
                        0.0f to primaryColor.copy(alpha = haloAlphaOuter),
                        0.52f to secondaryColor.copy(alpha = haloAlphaMid),
                        0.82f to deepColor.copy(alpha = haloAlphaMid * 0.42f),
                        1.0f to Color.Transparent,
                    ),
                    center = center,
                    radius = haloRadius,
                ),
                radius = haloRadius,
                center = center,
            )

            // Secondary subtle shimmer bloom ring when actively speaking or listening loudly
            if (!isMuted && (energy > 0.14f || isThinking)) {
                val pulseRingRadius = haloRadius * (0.78f + 0.12f * shimmer)
                drawCircle(
                    color = primaryColor.copy(alpha = (0.14f + energy * 0.34f).coerceIn(0f, 0.55f)),
                    radius = pulseRingRadius,
                    center = center,
                    style = Stroke(width = (minDim * (0.012f + energy * 0.014f)).coerceIn(1.2f, 5.5f)),
                )
            }

            // Inner frosted white -> sky cyan -> violet-indigo glowing core
            val coreRadius = (minDim * (0.295f + 0.068f * energy + idleBreath * 0.55f + sharePulse * 0.4f))
                .coerceAtMost(minDim * 0.39f)

            drawCircle(
                brush = Brush.linearGradient(
                    colors = if (isMuted) {
                        listOf(
                            Color(0xFFFFFFFF),
                            Color(0xFFE0F2FE),
                            primaryColor.copy(alpha = 0.72f),
                            secondaryColor.copy(alpha = 0.66f),
                        )
                    } else {
                        listOf(
                            Color(0xFFFFFFFF),
                            Color(0xFFE0F2FE),
                            primaryColor.copy(alpha = 0.90f + energy * 0.10f),
                            secondaryColor.copy(alpha = 0.88f + energy * 0.12f),
                        )
                    },
                    start = Offset(center.x - coreRadius, center.y - coreRadius),
                    end = Offset(center.x + coreRadius, center.y + coreRadius),
                ),
                radius = coreRadius,
                center = center,
            )

            // Drifting internal aurora cloud puffs (living Gemini Live fluid motion)
            val puffSpread = coreRadius * (0.42f + 0.10f * energy)
            val puffSpeed = if (isThinking) 2.2 else 1.4
            val leftPuffCenter = Offset(
                x = center.x - puffSpread * 0.72f + sin(rad * puffSpeed).toFloat() * coreRadius * 0.18f,
                y = center.y + coreRadius * 0.14f + cos(rad * 1.7).toFloat() * coreRadius * 0.16f,
            )
            val midPuffCenter = Offset(
                x = center.x + cos(rad * 1.2).toFloat() * coreRadius * 0.18f,
                y = center.y + sin(rad * 1.9).toFloat() * coreRadius * 0.16f - coreRadius * energy * 0.08f,
            )
            val rightPuffCenter = Offset(
                x = center.x + puffSpread * 0.72f + cos(rad * 1.5 + 1.1).toFloat() * coreRadius * 0.16f,
                y = center.y + coreRadius * 0.08f + sin(rad * 1.4 + 0.9).toFloat() * coreRadius * 0.18f,
            )

            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(primaryColor.copy(alpha = if (isMuted) 0.50f else 0.72f), Color.Transparent),
                    center = leftPuffCenter,
                    radius = coreRadius * (0.68f + 0.16f * energy),
                ),
                radius = coreRadius * 0.72f,
                center = leftPuffCenter,
            )
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(deepColor.copy(alpha = if (isMuted) 0.44f else 0.65f), Color.Transparent),
                    center = midPuffCenter,
                    radius = coreRadius * (0.72f + 0.18f * energy),
                ),
                radius = coreRadius * 0.76f,
                center = midPuffCenter,
            )
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(secondaryColor.copy(alpha = if (isMuted) 0.46f else 0.68f), Color.Transparent),
                    center = rightPuffCenter,
                    radius = coreRadius * (0.66f + 0.15f * energy),
                ),
                radius = coreRadius * 0.70f,
                center = rightPuffCenter,
            )

            // Luminous top specular highlight for a crisp spherical 3D cloud glass finish
            val sheenCenter = Offset(
                x = center.x - coreRadius * 0.24f,
                y = center.y - coreRadius * 0.28f,
            )
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(
                        Color.White.copy(alpha = (0.78f + energy * 0.18f).coerceAtMost(0.96f)),
                        Color(0xFFE0F2FE).copy(alpha = 0.28f),
                        Color.Transparent,
                    ),
                    center = sheenCenter,
                    radius = coreRadius * 0.68f,
                ),
                radius = coreRadius * 0.68f,
                center = sheenCenter,
            )

            // Crisp specular rim so the orb pops cleanly over bright & dark wallpapers
            drawCircle(
                color = Color.White.copy(alpha = if (isMuted) 0.68f else (0.76f + energy * 0.22f).coerceAtMost(0.98f)),
                radius = coreRadius,
                center = center,
                style = Stroke(width = (minDim * 0.015f).coerceIn(1.6f, 3.4f)),
            )

            // Distinct pulsing outer cyan/indigo ring when Screen Share is active so the user clearly
            // sees outside the app that Jarvish is watching the screen.
            if (isScreenSharing) {
                drawCircle(
                    color = primaryColor.copy(alpha = (0.58f + 0.28f * shimmer).coerceIn(0f, 0.90f)),
                    radius = (coreRadius + (minDim * 0.032f)).coerceAtMost(minDim * 0.48f),
                    center = center,
                    style = Stroke(width = (minDim * 0.022f).coerceIn(2.0f, 4.2f)),
                )
            }
        }
    }
}
