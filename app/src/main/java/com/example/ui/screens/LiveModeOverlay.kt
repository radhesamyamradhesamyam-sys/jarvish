package com.example.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.VolumeOff
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.outlined.ClosedCaption
import androidx.compose.material.icons.outlined.ClosedCaptionDisabled
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.MicOff
import androidx.compose.material.icons.rounded.MoreHoriz
import androidx.compose.material.icons.rounded.PresentToAll
import androidx.compose.material.icons.rounded.StopScreenShare
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.viewinterop.AndroidView
import com.example.R
import com.example.data.local.VoiceLanguage
import com.example.services.JarvishCloudOrbView
import com.example.ui.components.JarvishEqualizerBars
import com.example.ui.components.JarvishTelemetryStrip
import com.example.ui.state.LiveVoiceState
import com.example.ui.theme.JarvishHudColors

/**
 * Full-Screen Futuristic HUD Live Mode:
 * - Supports both Clean Pearl White (#FFFFFF) and Stark Obsidian HUD (#060B14).
 * - Centerpiece: Rotating multi-layered JarvishHudCore with glowing "J.A.R.V.I.S.H" typography
 *   that pulses dynamically with live microphone RMS amplitude.
 * - Bottom: Glowing 28dp neon-bordered floating pill bar with `+`, Screen Share, quick prompt,
 *   real-time equalizer bars when listening, Mic toggle, and `X` close button.
 */
@Composable
fun LiveModeOverlay(
    voiceState: LiveVoiceState,
    micLevel: Float,
    muted: Boolean,
    speakerOn: Boolean,
    screenShareActive: Boolean,
    transcript: String,
    voiceLanguage: VoiceLanguage,
    currentEmotion: String = "NEUTRAL",
    onMenuClick: () -> Unit,
    onOpenLiveSheet: () -> Unit,
    onOpenSettings: () -> Unit,
    onOpenDeviceControl: () -> Unit,
    onToggleLanguage: () -> Unit,
    onQuickPromptSend: (String) -> Unit,
    onCoreTap: () -> Unit,
    onToggleMute: () -> Unit,
    onToggleScreenShare: () -> Unit,
    onToggleSpeaker: () -> Unit,
    onEndCall: () -> Unit,
    modifier: Modifier = Modifier,
) {
    BackHandler(onBack = onEndCall)
    val palette = JarvishHudColors
    val haptic = LocalHapticFeedback.current
    var captionsEnabled by remember { mutableStateOf(true) }
    var showOverflowMenu by remember { mutableStateOf(false) }
    var quickPromptText by remember { mutableStateOf("") }

    val glowTransition = rememberInfiniteTransition(label = "live_ambient_glow")
    val ambientPulse by glowTransition.animateFloat(
        initialValue = 0.85f,
        targetValue = 1.15f,
        animationSpec = infiniteRepeatable(
            animation = tween(2200, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "ambient_pulse",
    )

    val centerHeadline = when (voiceState) {
        LiveVoiceState.LISTENING -> stringResource(R.string.live_state_listening)
        LiveVoiceState.THINKING -> stringResource(R.string.live_state_thinking)
        LiveVoiceState.SPEAKING -> stringResource(R.string.live_state_speaking)
        LiveVoiceState.IDLE -> stringResource(R.string.live_ask_away)
    }

    val normalizedEmotion = currentEmotion.trim().uppercase()
    val targetMoodColor = when (normalizedEmotion) {
        "EXCITED" -> Color(0xFFF59E0B)
        "HAPPY" -> Color(0xFF10B981)
        "CARING" -> Color(0xFFEC4899)
        "SERIOUS" -> Color(0xFF6366F1)
        else -> palette.accentCyan
    }
    val moodColor by animateColorAsState(
        targetValue = targetMoodColor,
        animationSpec = tween(durationMillis = 380, easing = FastOutSlowInEasing),
        label = "live_mood_color",
    )
    val moodLabel = when (normalizedEmotion) {
        "EXCITED" -> stringResource(R.string.mood_excited)
        "HAPPY" -> stringResource(R.string.mood_happy)
        "CARING" -> stringResource(R.string.mood_caring)
        "SERIOUS" -> stringResource(R.string.mood_serious)
        else -> null
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(palette.background)
            .drawWithCache {
                val bottomGlowBrush = Brush.verticalGradient(
                    colorStops = arrayOf(
                        0.0f to Color.Transparent,
                        0.48f to Color.Transparent,
                        0.78f to moodColor.copy(alpha = if (palette.isDark) 0.11f else 0.08f),
                        0.92f to palette.accentBlue.copy(alpha = if (palette.isDark) 0.17f else 0.14f),
                        1.0f to moodColor.copy(alpha = if (palette.isDark) 0.26f else 0.20f),
                    ),
                )
                onDrawBehind { drawRect(brush = bottomGlowBrush) }
            },
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding()
                .imePadding()
                .padding(horizontal = 12.dp, vertical = 6.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            // Minimal Top Bar
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                IconButton(
                    onClick = {
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        onMenuClick()
                    },
                    modifier = Modifier.testTag("live_menu_button"),
                ) {
                    TwoBarMenuGlyph(color = palette.textPrimary)
                }

                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(
                        onClick = {
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            captionsEnabled = !captionsEnabled
                        },
                        modifier = Modifier.testTag("live_captions_button"),
                    ) {
                        Icon(
                            imageVector = if (captionsEnabled) {
                                Icons.Outlined.ClosedCaption
                            } else {
                                Icons.Outlined.ClosedCaptionDisabled
                            },
                            contentDescription = stringResource(R.string.cd_live_captions),
                            tint = if (captionsEnabled) palette.accentCyan else palette.textSecondary,
                            modifier = Modifier.size(23.dp),
                        )
                    }

                    IconButton(
                        onClick = {
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            onToggleSpeaker()
                        },
                        modifier = Modifier.testTag("live_speaker_button"),
                    ) {
                        Icon(
                            imageVector = if (speakerOn) {
                                Icons.AutoMirrored.Rounded.VolumeUp
                            } else {
                                Icons.AutoMirrored.Rounded.VolumeOff
                            },
                            contentDescription = stringResource(R.string.cd_live_speaker),
                            tint = if (speakerOn) palette.textPrimary else palette.textSecondary,
                            modifier = Modifier.size(23.dp),
                        )
                    }

                    Box {
                        IconButton(
                            onClick = {
                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                showOverflowMenu = true
                            },
                            modifier = Modifier.testTag("live_more_button"),
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.MoreHoriz,
                                contentDescription = stringResource(R.string.cd_live_more),
                                tint = palette.textPrimary,
                                modifier = Modifier.size(24.dp),
                            )
                        }

                        DropdownMenu(
                            expanded = showOverflowMenu,
                            onDismissRequest = { showOverflowMenu = false },
                            containerColor = palette.surfaceElevated,
                        ) {
                            DropdownMenuItem(
                                text = {
                                    Text(
                                        "${stringResource(R.string.live_menu_toggle_language)} (${voiceLanguage.localeTag})",
                                        color = palette.textPrimary,
                                    )
                                },
                                onClick = {
                                    showOverflowMenu = false
                                    onToggleLanguage()
                                },
                            )
                            DropdownMenuItem(
                                text = {
                                    Text(
                                        stringResource(R.string.live_menu_device_control),
                                        color = palette.textPrimary,
                                    )
                                },
                                onClick = {
                                    showOverflowMenu = false
                                    onOpenDeviceControl()
                                },
                            )
                            DropdownMenuItem(
                                text = {
                                    Text(
                                        stringResource(R.string.live_menu_settings),
                                        color = palette.textPrimary,
                                    )
                                },
                                onClick = {
                                    showOverflowMenu = false
                                    onOpenSettings()
                                },
                            )
                        }
                    }
                }
            }

            // Minimal Live Telemetry Strip
            JarvishTelemetryStrip(
                isListening = voiceState == LiveVoiceState.LISTENING && !muted,
                modifier = Modifier.padding(top = 2.dp),
            )

            // Active status pills
            AnimatedVisibility(
                visible = screenShareActive || muted || moodLabel != null,
                enter = fadeIn(tween(200)) + expandVertically(tween(200)),
                exit = fadeOut(tween(160)) + shrinkVertically(tween(160)),
            ) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.padding(top = 8.dp),
                ) {
                    AnimatedContent(
                        targetState = moodLabel,
                        transitionSpec = {
                            fadeIn(tween(180)).togetherWith(fadeOut(tween(140)))
                        },
                        label = "mood_badge_transition",
                    ) { activeMood ->
                        if (activeMood != null) {
                            Surface(
                                shape = RoundedCornerShape(16.dp),
                                color = moodColor.copy(alpha = 0.14f),
                                border = BorderStroke(1.dp, moodColor.copy(alpha = 0.45f)),
                            ) {
                                Text(
                                    text = activeMood,
                                    style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                                    color = moodColor,
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                                )
                            }
                        }
                    }
                    if (screenShareActive) {
                        Surface(
                            shape = RoundedCornerShape(16.dp),
                            color = palette.accentSoft,
                            border = BorderStroke(1.dp, palette.glassBorder),
                        ) {
                            Text(
                                text = stringResource(R.string.live_screen_share_on),
                                style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                                color = palette.accentCyan,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                            )
                        }
                    }
                    if (muted) {
                        Surface(
                            shape = RoundedCornerShape(16.dp),
                            color = palette.dangerSoft,
                            border = BorderStroke(1.dp, palette.danger.copy(alpha = 0.4f)),
                        ) {
                            Text(
                                text = stringResource(R.string.live_muted_badge),
                                style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                                color = palette.danger,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                            )
                        }
                    }
                }
            }

            // Center: Multi-layered Futuristic J.A.R.V.I.S.H HUD Core Reactor Ring
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth(),
                contentAlignment = Alignment.Center,
            ) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    modifier = Modifier.padding(bottom = 16.dp),
                ) {
                    val smoothedRms by animateFloatAsState(
                        targetValue = when {
                            muted -> 0f
                            voiceState == LiveVoiceState.SPEAKING -> maxOf(micLevel, 0.34f)
                            voiceState == LiveVoiceState.THINKING -> 0.22f
                            voiceState == LiveVoiceState.LISTENING -> micLevel
                            else -> 0f
                        },
                        animationSpec = spring(dampingRatio = 0.75f, stiffness = 260f),
                        label = "cloud_orb_rms",
                    )
                    val orbScale = 1f + (smoothedRms * 0.14f)
                    val haloScale = (1.06f + smoothedRms * 0.26f) * (0.97f + 0.03f * ambientPulse)

                    Box(
                        modifier = Modifier
                            .size(268.dp)
                            .clickable(
                                interactionSource = remember { MutableInteractionSource() },
                                indication = null,
                                onClick = {
                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    onCoreTap()
                                },
                            )
                            .testTag("live_core_button"),
                        contentAlignment = Alignment.Center,
                    ) {
                        // Expanding smooth white-blue-cyan wave halo reacting to live RMS amplitude
                        Box(
                            modifier = Modifier
                                .size(226.dp)
                                .graphicsLayer {
                                    scaleX = haloScale
                                    scaleY = haloScale
                                }
                                .drawWithCache {
                                    val waveBrush = Brush.radialGradient(
                                        colors = listOf(
                                            moodColor.copy(alpha = if (muted) 0.12f else 0.34f),
                                            palette.accentBlue.copy(alpha = if (muted) 0.06f else 0.20f),
                                            Color.Transparent,
                                        ),
                                    )
                                    onDrawBehind {
                                        drawCircle(brush = waveBrush)
                                    }
                                },
                        )

                        // Instant rotating frosted Cloud Circle Orb reacting to voice + mood
                        AndroidView(
                            factory = { ctx ->
                                JarvishCloudOrbView(ctx).apply {
                                    contentDescription = ctx.getString(R.string.cd_jarvish_core)
                                    isMuted = muted
                                    isScreenSharing = screenShareActive
                                    emotion = normalizedEmotion
                                    setVoiceAmplitude(smoothedRms)
                                }
                            },
                            update = { view ->
                                view.isMuted = muted
                                view.isScreenSharing = screenShareActive
                                view.emotion = normalizedEmotion
                                view.setVoiceAmplitude(smoothedRms)
                            },
                            modifier = Modifier
                                .size(214.dp)
                                .graphicsLayer {
                                    scaleX = orbScale
                                    scaleY = orbScale
                                },
                        )
                    }

                    Spacer(modifier = Modifier.height(14.dp))

                    AnimatedContent(
                        targetState = centerHeadline,
                        transitionSpec = {
                            fadeIn(tween(180)).togetherWith(fadeOut(tween(120)))
                        },
                        label = "live_headline_transition",
                    ) { headline ->
                        Text(
                            text = headline,
                            style = MaterialTheme.typography.headlineMedium.copy(
                                fontSize = 26.sp,
                                fontWeight = FontWeight.Medium,
                                letterSpacing = if (palette.isDark) 0.8.sp else (-0.4).sp,
                            ),
                            color = palette.textPrimary,
                            textAlign = TextAlign.Center,
                        )
                    }

                    AnimatedVisibility(
                        visible = captionsEnabled && transcript.isNotBlank(),
                        enter = fadeIn(tween(200)) + expandVertically(tween(200)),
                        exit = fadeOut(tween(150)) + shrinkVertically(tween(150)),
                    ) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Spacer(modifier = Modifier.height(12.dp))
                            Surface(
                                shape = RoundedCornerShape(16.dp),
                                color = palette.surfaceGlass,
                                border = BorderStroke(1.dp, palette.glassBorder),
                                modifier = Modifier
                                    .widthIn(max = 340.dp)
                                    .padding(horizontal = 12.dp),
                            ) {
                                Text(
                                    text = transcript,
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = palette.textSecondary,
                                    textAlign = TextAlign.Center,
                                    maxLines = 3,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                                )
                            }
                        }
                    }
                }
            }

            // Bottom Floating Neon-Bordered Glass Pill Bar
            val auraAlpha by animateFloatAsState(
                targetValue = when (voiceState) {
                    LiveVoiceState.LISTENING -> 0.62f
                    LiveVoiceState.SPEAKING -> 0.54f
                    LiveVoiceState.THINKING -> 0.48f
                    LiveVoiceState.IDLE -> if (palette.isDark) 0.42f else 0.28f
                },
                animationSpec = tween(260),
                label = "pill_aura_alpha",
            )
            val auraScale = (auraAlpha * ambientPulse).coerceIn(0.20f, 0.78f)

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .widthIn(max = 480.dp)
                    .padding(horizontal = 8.dp, vertical = 12.dp),
                contentAlignment = Alignment.Center,
            ) {
                Box(
                    modifier = Modifier
                        .matchParentSize()
                        .drawWithCache {
                            val outerGlow = Brush.horizontalGradient(
                                colors = listOf(
                                    palette.accentCyan.copy(alpha = 0.85f),
                                    palette.accentBlue.copy(alpha = 0.90f),
                                    palette.accentCyan.copy(alpha = 0.85f),
                                ),
                            )
                            val radius = 28.dp.toPx()
                            val expandOuter = 12.dp.toPx()
                            val expandInner = 5.dp.toPx()
                            onDrawBehind {
                                drawRoundRect(
                                    brush = outerGlow,
                                    topLeft = Offset(-expandOuter, -expandOuter * 0.6f),
                                    size = Size(size.width + expandOuter * 2f, size.height + expandOuter * 1.4f),
                                    cornerRadius = CornerRadius(radius + expandOuter, radius + expandOuter),
                                    alpha = auraScale * 0.36f,
                                )
                                drawRoundRect(
                                    brush = outerGlow,
                                    topLeft = Offset(-expandInner, -expandInner * 0.4f),
                                    size = Size(size.width + expandInner * 2f, size.height + expandInner * 1.2f),
                                    cornerRadius = CornerRadius(radius + expandInner, radius + expandInner),
                                    alpha = auraScale * 0.65f,
                                )
                            }
                        },
                )

                Surface(
                    shape = RoundedCornerShape(28.dp),
                    color = palette.surfacePill,
                    border = BorderStroke(1.dp, palette.glassBorderStrong.copy(alpha = 0.6f)),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 6.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        IconButton(
                            onClick = {
                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                onOpenLiveSheet()
                            },
                            modifier = Modifier.testTag("live_add_button"),
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Add,
                                contentDescription = stringResource(R.string.cd_live_add),
                                tint = palette.textPrimary,
                                modifier = Modifier.size(24.dp),
                            )
                        }

                        val screenTint by animateColorAsState(
                            targetValue = if (screenShareActive) palette.accentCyan else palette.textPrimary,
                            label = "live_screen_tint",
                        )
                        IconButton(
                            onClick = {
                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                onToggleScreenShare()
                            },
                            modifier = Modifier.testTag("live_screen_share_button"),
                        ) {
                            Icon(
                                imageVector = if (screenShareActive) {
                                    Icons.Rounded.StopScreenShare
                                } else {
                                    Icons.Rounded.PresentToAll
                                },
                                contentDescription = stringResource(R.string.cd_live_screen_share),
                                tint = screenTint,
                                modifier = Modifier.size(22.dp),
                            )
                        }

                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .padding(horizontal = 4.dp),
                            contentAlignment = Alignment.CenterStart,
                        ) {
                            if (quickPromptText.isEmpty()) {
                                Text(
                                    text = stringResource(R.string.input_placeholder),
                                    style = MaterialTheme.typography.bodyLarge,
                                    color = palette.textSecondary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            BasicTextField(
                                value = quickPromptText,
                                onValueChange = { quickPromptText = it },
                                textStyle = MaterialTheme.typography.bodyLarge.copy(
                                    color = palette.textPrimary,
                                ),
                                singleLine = true,
                                cursorBrush = SolidColor(palette.accentCyan),
                                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                                keyboardActions = KeyboardActions(
                                    onSend = {
                                        val clean = quickPromptText.trim()
                                        if (clean.isNotEmpty()) {
                                            quickPromptText = ""
                                            onQuickPromptSend(clean)
                                        }
                                    },
                                ),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("live_quick_prompt_input"),
                            )
                        }

                        if (!muted && (voiceState == LiveVoiceState.LISTENING || voiceState == LiveVoiceState.SPEAKING)) {
                            JarvishEqualizerBars(
                                micLevel = micLevel,
                                color = palette.accentCyan,
                                modifier = Modifier.padding(end = 2.dp),
                            )
                        }

                        val micTint by animateColorAsState(
                            targetValue = if (muted) palette.danger else palette.accentCyan,
                            label = "live_mic_tint",
                        )
                        IconButton(
                            onClick = {
                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                onToggleMute()
                            },
                            modifier = Modifier.testTag("live_mute_button"),
                        ) {
                            Icon(
                                imageVector = if (muted) Icons.Rounded.MicOff else Icons.Rounded.Mic,
                                contentDescription = stringResource(R.string.cd_live_mute),
                                tint = micTint,
                                modifier = Modifier.size(22.dp),
                            )
                        }

                        IconButton(
                            onClick = {
                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                onEndCall()
                            },
                            modifier = Modifier.testTag("live_end_call_button"),
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Close,
                                contentDescription = stringResource(R.string.cd_live_end),
                                tint = palette.textPrimary,
                                modifier = Modifier.size(23.dp),
                            )
                        }
                    }
                }
            }
        }
    }
}

/**
 * Minimal two-line `=` menu icon matching the minimalist top bar.
 */
@Composable
fun TwoBarMenuGlyph(
    color: Color,
    modifier: Modifier = Modifier,
) {
    Canvas(modifier = modifier.size(22.dp)) {
        val stroke = 2.dp.toPx()
        val startX = size.width * 0.14f
        val endX = size.width * 0.86f
        val topY = size.height * 0.36f
        val botY = size.height * 0.64f
        drawLine(
            color = color,
            start = Offset(startX, topY),
            end = Offset(endX, topY),
            strokeWidth = stroke,
            cap = StrokeCap.Round,
        )
        drawLine(
            color = color,
            start = Offset(startX, botY),
            end = Offset(endX, botY),
            strokeWidth = stroke,
            cap = StrokeCap.Round,
        )
    }
}
