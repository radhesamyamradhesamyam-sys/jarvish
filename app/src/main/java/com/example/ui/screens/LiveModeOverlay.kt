package com.example.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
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
import androidx.compose.foundation.layout.width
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
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.R
import com.example.data.local.VoiceLanguage
import com.example.ui.state.LiveVoiceState
import com.example.ui.theme.JarvishActionBlue
import com.example.ui.theme.JarvishBackground
import com.example.ui.theme.JarvishCyan
import com.example.ui.theme.JarvishCyanSoft
import com.example.ui.theme.JarvishEndRed
import com.example.ui.theme.JarvishTextPrimary
import com.example.ui.theme.JarvishTextSecondary

/**
 * Screen 3: Full-Screen Gemini-inspired Jarvish Live Mode.
 * - Top bar: `=` icon left, caption/screen toggle, Speaker toggle, and `...` menu right.
 * - Center: Animated glowing cyan-blue Jarvish 4-point holographic star core above "Ask away, Sir!".
 * - Bottom: Floating white pill bar surrounded by a soft pulsing cyan-blue outer aura glow,
 *   containing `+`, Screen-share, "Ask Jarvish..." quick prompt, Mic toggle, and `X` close button.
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
    val haptic = LocalHapticFeedback.current
    var captionsEnabled by remember { mutableStateOf(true) }
    var showOverflowMenu by remember { mutableStateOf(false) }
    var quickPromptText by remember { mutableStateOf("") }

    val glowTransition = rememberInfiniteTransition(label = "live_ambient_glow")
    val ambientPulse by glowTransition.animateFloat(
        initialValue = 0.85f,
        targetValue = 1.15f,
        animationSpec = infiniteRepeatable(
            animation = tween(2400, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "ambient_pulse",
    )

    val centerHeadline = when {
        voiceState == LiveVoiceState.LISTENING -> stringResource(R.string.live_state_listening)
        voiceState == LiveVoiceState.THINKING -> stringResource(R.string.live_state_thinking)
        voiceState == LiveVoiceState.SPEAKING -> stringResource(R.string.live_state_speaking)
        else -> stringResource(R.string.live_ask_away)
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(JarvishBackground)
            .drawWithCache {
                val bottomGlowBrush = Brush.verticalGradient(
                    colorStops = arrayOf(
                        0.0f to Color.Transparent,
                        0.52f to Color.Transparent,
                        0.78f to JarvishCyan.copy(alpha = 0.08f),
                        0.92f to JarvishActionBlue.copy(alpha = 0.16f),
                        1.0f to JarvishCyan.copy(alpha = 0.24f),
                    ),
                )
                onDrawBehind {
                    drawRect(brush = bottomGlowBrush)
                }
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
            // Minimal Top Bar: `=` left, Caption toggle + Speaker + `...` right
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
                    TwoBarMenuGlyph(color = JarvishTextPrimary)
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
                            tint = if (captionsEnabled) JarvishTextPrimary else JarvishTextSecondary,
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
                            tint = if (speakerOn) JarvishTextPrimary else JarvishTextSecondary,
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
                                tint = JarvishTextPrimary,
                                modifier = Modifier.size(24.dp),
                            )
                        }

                        DropdownMenu(
                            expanded = showOverflowMenu,
                            onDismissRequest = { showOverflowMenu = false },
                            containerColor = JarvishBackground,
                        ) {
                            DropdownMenuItem(
                                text = { Text("${stringResource(R.string.live_menu_toggle_language)} (${voiceLanguage.localeTag})") },
                                onClick = {
                                    showOverflowMenu = false
                                    onToggleLanguage()
                                },
                            )
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.live_menu_device_control)) },
                                onClick = {
                                    showOverflowMenu = false
                                    onOpenDeviceControl()
                                },
                            )
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.live_menu_settings)) },
                                onClick = {
                                    showOverflowMenu = false
                                    onOpenSettings()
                                },
                            )
                        }
                    }
                }
            }

            // Status Badges (only when active)
            if (screenShareActive || muted) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.padding(top = 4.dp),
                ) {
                    if (screenShareActive) {
                        Surface(
                            shape = RoundedCornerShape(16.dp),
                            color = JarvishCyanSoft,
                        ) {
                            Text(
                                text = stringResource(R.string.live_screen_share_on),
                                style = MaterialTheme.typography.labelSmall,
                                color = JarvishActionBlue,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                            )
                        }
                    }
                    if (muted) {
                        Surface(
                            shape = RoundedCornerShape(16.dp),
                            color = JarvishEndRed.copy(alpha = 0.12f),
                        ) {
                            Text(
                                text = stringResource(R.string.live_muted_badge),
                                style = MaterialTheme.typography.labelSmall,
                                color = JarvishEndRed,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                            )
                        }
                    }
                }
            }

            // Center: Glowing Holographic Star Core above "Ask away, Sir!"
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth(),
                contentAlignment = Alignment.Center,
            ) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    modifier = Modifier.padding(bottom = 24.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .size(96.dp)
                            .clip(CircleShape)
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
                        JarvishStarCore(
                            voiceState = voiceState,
                            micLevel = micLevel,
                            modifier = Modifier.size(84.dp),
                        )
                    }

                    Spacer(modifier = Modifier.height(14.dp))

                    Text(
                        text = centerHeadline,
                        style = MaterialTheme.typography.headlineMedium.copy(
                            fontSize = 30.sp,
                            fontWeight = FontWeight.Normal,
                            letterSpacing = (-0.5).sp,
                        ),
                        color = JarvishTextPrimary,
                        textAlign = TextAlign.Center,
                    )

                    if (captionsEnabled && transcript.isNotBlank()) {
                        Spacer(modifier = Modifier.height(14.dp))
                        Text(
                            text = transcript,
                            style = MaterialTheme.typography.bodyMedium,
                            color = JarvishTextSecondary,
                            textAlign = TextAlign.Center,
                            maxLines = 3,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier
                                .widthIn(max = 320.dp)
                                .padding(horizontal = 16.dp),
                        )
                    }
                }
            }

            // Bottom Floating Glowing Pill Bar: `+`, Screen-share, "Ask Jarvish...", Mic, `X`
            val auraAlpha by animateFloatAsState(
                targetValue = when (voiceState) {
                    LiveVoiceState.LISTENING -> 0.56f
                    LiveVoiceState.SPEAKING -> 0.52f
                    LiveVoiceState.THINKING -> 0.44f
                    LiveVoiceState.IDLE -> 0.34f
                },
                animationSpec = tween(260),
                label = "pill_aura_alpha",
            )
            val auraScale = (auraAlpha * ambientPulse).coerceIn(0.20f, 0.72f)

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .widthIn(max = 460.dp)
                    .padding(horizontal = 10.dp, vertical = 14.dp),
                contentAlignment = Alignment.Center,
            ) {
                // Soft outer cyan-blue ambient aura glow behind the floating pill
                Box(
                    modifier = Modifier
                        .matchParentSize()
                        .drawWithCache {
                            val outerGlow = Brush.horizontalGradient(
                                colors = listOf(
                                    JarvishCyan.copy(alpha = 0.75f),
                                    JarvishActionBlue.copy(alpha = 0.85f),
                                    JarvishCyan.copy(alpha = 0.75f),
                                ),
                            )
                            val radius = 34.dp.toPx()
                            val expandOuter = 14.dp.toPx()
                            val expandInner = 6.dp.toPx()
                            onDrawBehind {
                                drawRoundRect(
                                    brush = outerGlow,
                                    topLeft = Offset(-expandOuter, -expandOuter * 0.65f),
                                    size = Size(size.width + expandOuter * 2f, size.height + expandOuter * 1.55f),
                                    cornerRadius = CornerRadius(radius + expandOuter, radius + expandOuter),
                                    alpha = auraScale * 0.38f,
                                )
                                drawRoundRect(
                                    brush = outerGlow,
                                    topLeft = Offset(-expandInner, -expandInner * 0.45f),
                                    size = Size(size.width + expandInner * 2f, size.height + expandInner * 1.35f),
                                    cornerRadius = CornerRadius(radius + expandInner, radius + expandInner),
                                    alpha = auraScale * 0.65f,
                                )
                            }
                        },
                )

                Surface(
                    shape = RoundedCornerShape(34.dp),
                    color = JarvishBackground.copy(alpha = 0.96f),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 6.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        // 1. `+` Button (opens Live compact 3-card sheet)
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
                                tint = JarvishTextPrimary,
                                modifier = Modifier.size(24.dp),
                            )
                        }

                        // 2. Screen-share toggle button
                        val screenTint by animateColorAsState(
                            targetValue = if (screenShareActive) JarvishActionBlue else JarvishTextPrimary,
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

                        // 3. "Ask Jarvish..." quick prompt area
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
                                    color = JarvishTextSecondary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            BasicTextField(
                                value = quickPromptText,
                                onValueChange = { quickPromptText = it },
                                textStyle = MaterialTheme.typography.bodyLarge.copy(
                                    color = JarvishTextPrimary,
                                ),
                                singleLine = true,
                                cursorBrush = SolidColor(JarvishActionBlue),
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

                        // 4. Mic toggle button
                        val micTint by animateColorAsState(
                            targetValue = if (muted) JarvishEndRed else JarvishTextPrimary,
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

                        // 5. `X` Close Live Mode button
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
                                tint = JarvishTextPrimary,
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
 * Minimal two-line `=` menu icon matching the Gemini-inspired top bar.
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
            cap = androidx.compose.ui.graphics.StrokeCap.Round,
        )
        drawLine(
            color = color,
            start = Offset(startX, botY),
            end = Offset(endX, botY),
            strokeWidth = stroke,
            cap = androidx.compose.ui.graphics.StrokeCap.Round,
        )
    }
}

/**
 * Animated glowing cyan-blue 4-point holographic star core for Live Mode.
 * Hardware-accelerated via `graphicsLayer` and cached brushes for 120fps fluidity.
 */
@Composable
private fun JarvishStarCore(
    voiceState: LiveVoiceState,
    micLevel: Float,
    modifier: Modifier = Modifier,
) {
    val transition = rememberInfiniteTransition(label = "jarvish_star_core")
    val breathe by transition.animateFloat(
        initialValue = 0.94f,
        targetValue = 1.06f,
        animationSpec = infiniteRepeatable(
            animation = tween(1800, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "star_breathe",
    )
    val rotateDeg by transition.animateFloat(
        initialValue = 0f,
        targetValue = if (voiceState == LiveVoiceState.THINKING) 360f else 10f,
        animationSpec = infiniteRepeatable(
            animation = tween(
                durationMillis = if (voiceState == LiveVoiceState.THINKING) 2200 else 3600,
                easing = if (voiceState == LiveVoiceState.THINKING) LinearEasing else FastOutSlowInEasing,
            ),
            repeatMode = if (voiceState == LiveVoiceState.THINKING) RepeatMode.Restart else RepeatMode.Reverse,
        ),
        label = "star_rotate",
    )
    val levelBoost by animateFloatAsState(
        targetValue = (micLevel.coerceIn(0f, 1f) * 0.24f),
        animationSpec = tween(120),
        label = "star_mic_boost",
    )

    Box(
        modifier = modifier
            .graphicsLayer {
                val scale = breathe + levelBoost
                scaleX = scale
                scaleY = scale
                rotationZ = if (voiceState == LiveVoiceState.THINKING) rotateDeg else rotateDeg - 5f
            }
            .drawWithCache {
                val cx = size.width / 2f
                val cy = size.height / 2f
                val r = size.minDimension * 0.42f
                val inner = r * 0.24f

                val starPath = Path().apply {
                    moveTo(cx, cy - r)
                    quadraticTo(cx + inner * 0.55f, cy - inner * 0.55f, cx + r, cy)
                    quadraticTo(cx + inner * 0.55f, cy + inner * 0.55f, cx, cy + r)
                    quadraticTo(cx - inner * 0.55f, cy + inner * 0.55f, cx - r, cy)
                    quadraticTo(cx - inner * 0.55f, cy - inner * 0.55f, cx, cy - r)
                    close()
                }

                val haloBrush = Brush.radialGradient(
                    colors = listOf(
                        JarvishCyan.copy(alpha = 0.38f),
                        JarvishActionBlue.copy(alpha = 0.14f),
                        Color.Transparent,
                    ),
                    center = Offset(cx, cy),
                    radius = size.minDimension * 0.58f,
                )

                val starBrush = Brush.linearGradient(
                    colors = listOf(
                        JarvishCyan,
                        JarvishActionBlue,
                        Color(0xFF00D2FF),
                    ),
                    start = Offset(0f, 0f),
                    end = Offset(size.width, size.height),
                )

                onDrawBehind {
                    drawCircle(brush = haloBrush, radius = size.minDimension * 0.58f, center = Offset(cx, cy))
                    drawPath(path = starPath, brush = starBrush)
                    drawPath(
                        path = starPath,
                        color = Color.White.copy(alpha = 0.45f),
                        style = Stroke(width = 1.5.dp.toPx()),
                    )
                }
            },
    )
}
