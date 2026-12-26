package com.example.ui.components

import android.net.Uri
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.EditNote
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.ArrowUpward
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Code
import androidx.compose.material.icons.rounded.DarkMode
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.LightMode
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.AutoMode
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.PresentToAll
import androidx.compose.material.icons.rounded.RecordVoiceOver
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil.compose.AsyncImage
import com.example.R
import com.example.data.local.MessageEntity
import com.example.ui.screens.TwoBarMenuGlyph
import com.example.ui.state.AttachmentType
import com.example.ui.state.LiveVoiceState
import com.example.ui.state.PendingAttachment
import com.example.ui.theme.JarvishHudColors
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun JarvishTopBar(
    isHudDarkMode: Boolean,
    isAiReady: Boolean = false,
    onToggleTheme: () -> Unit,
    onMenuClick: () -> Unit,
    onNewChatClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = JarvishHudColors
    val haptic = LocalHapticFeedback.current
    val menuCd = stringResource(R.string.cd_open_menu)

    Row(
        modifier = modifier
            .fillMaxWidth()
            .background(palette.background)
            .statusBarsPadding()
            .padding(horizontal = 8.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconButton(
            onClick = onMenuClick,
            modifier = Modifier.testTag("top_bar_menu_button"),
        ) {
            TwoBarMenuGlyph(
                color = palette.textPrimary,
                modifier = Modifier.semantics { contentDescription = menuCd },
            )
        }

        Spacer(modifier = Modifier.width(4.dp))

        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.weight(1f),
        ) {
            JarvishMiniCloudOrb(size = 24.dp)
            Spacer(modifier = Modifier.width(8.dp))
            Text(
                text = stringResource(R.string.app_name),
                style = MaterialTheme.typography.titleLarge.copy(
                    fontWeight = FontWeight.SemiBold,
                    letterSpacing = if (isHudDarkMode) 1.0.sp else 0.sp,
                ),
                color = palette.textPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false),
            )
        }

        // Instant Clean Pearl White <-> Stark Obsidian HUD Mode toggle
        IconButton(
            onClick = {
                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                onToggleTheme()
            },
            modifier = Modifier.testTag("top_bar_theme_toggle"),
        ) {
            Box(
                modifier = Modifier
                    .size(34.dp)
                    .clip(CircleShape)
                    .background(palette.accentSoft)
                    .border(1.dp, palette.glassBorder, CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = if (isHudDarkMode) Icons.Rounded.LightMode else Icons.Rounded.DarkMode,
                    contentDescription = stringResource(R.string.cd_toggle_hud_theme),
                    tint = palette.accentCyan,
                    modifier = Modifier.size(18.dp),
                )
            }
        }

        IconButton(
            onClick = onNewChatClick,
            modifier = Modifier.testTag("top_bar_new_chat_button"),
        ) {
            Icon(
                imageVector = Icons.Outlined.EditNote,
                contentDescription = stringResource(R.string.cd_new_chat),
                tint = palette.textPrimary,
                modifier = Modifier.size(24.dp),
            )
        }
    }
}

/**
 * Clean dual-mode bar switching between:
 *  - Mode 1: Talk ("Bol kar" conversational assistant)
 *  - Mode 2: Auto-Pilot (one-prompt autonomous execution with 1x..5x speed selector)
 */
@Composable
fun JarvishModeAndSpeedBar(
    operatingMode: com.example.services.JarvishServiceBridge.JarvishOperatingMode,
    speedMultiplier: Int,
    autoPilotState: com.example.services.JarvishServiceBridge.AutoPilotState,
    onSelectMode: (com.example.services.JarvishServiceBridge.JarvishOperatingMode) -> Unit,
    onSelectSpeed: (Int) -> Unit,
    onTogglePause: () -> Unit,
    onStop: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = JarvishHudColors
    val isAutoPilot = operatingMode == com.example.services.JarvishServiceBridge.JarvishOperatingMode.AUTOPILOT
    val haptic = LocalHapticFeedback.current

    Column(
        modifier = modifier
            .fillMaxWidth()
            .background(palette.background)
            .padding(horizontal = 16.dp, vertical = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Surface(
            shape = RoundedCornerShape(22.dp),
            color = palette.surfaceGlass,
            border = BorderStroke(1.dp, palette.glassBorder),
            modifier = Modifier
                .fillMaxWidth()
                .widthIn(max = 420.dp)
                .testTag("dual_mode_switcher"),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(4.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                // Mode 1: Talk
                Surface(
                    shape = RoundedCornerShape(18.dp),
                    color = if (!isAutoPilot) palette.accentCyan.copy(alpha = if (palette.isDark) 0.24f else 0.16f) else Color.Transparent,
                    border = if (!isAutoPilot) BorderStroke(1.dp, palette.accentCyan.copy(alpha = 0.55f)) else null,
                    modifier = Modifier
                        .weight(1f)
                        .minimumInteractiveComponentSize()
                        .clip(RoundedCornerShape(18.dp))
                        .clickable {
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            onSelectMode(com.example.services.JarvishServiceBridge.JarvishOperatingMode.TALK)
                        }
                        .testTag("mode_talk_button"),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 10.dp),
                        horizontalArrangement = Arrangement.Center,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.RecordVoiceOver,
                            contentDescription = stringResource(R.string.cd_mode_talk),
                            tint = if (!isAutoPilot) palette.accentCyan else palette.textSecondary,
                            modifier = Modifier.size(16.dp),
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = stringResource(R.string.mode_talk),
                            style = MaterialTheme.typography.labelLarge.copy(
                                fontWeight = if (!isAutoPilot) FontWeight.SemiBold else FontWeight.Medium,
                            ),
                            color = if (!isAutoPilot) palette.textPrimary else palette.textSecondary,
                            maxLines = 1,
                        )
                    }
                }

                // Mode 2: Auto-Pilot
                Surface(
                    shape = RoundedCornerShape(18.dp),
                    color = if (isAutoPilot) palette.accentCyan.copy(alpha = if (palette.isDark) 0.24f else 0.16f) else Color.Transparent,
                    border = if (isAutoPilot) BorderStroke(1.dp, palette.accentCyan.copy(alpha = 0.55f)) else null,
                    modifier = Modifier
                        .weight(1f)
                        .minimumInteractiveComponentSize()
                        .clip(RoundedCornerShape(18.dp))
                        .clickable {
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            onSelectMode(com.example.services.JarvishServiceBridge.JarvishOperatingMode.AUTOPILOT)
                        }
                        .testTag("mode_autopilot_button"),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 10.dp),
                        horizontalArrangement = Arrangement.Center,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.AutoMode,
                            contentDescription = stringResource(R.string.cd_mode_autopilot),
                            tint = if (isAutoPilot) palette.accentCyan else palette.textSecondary,
                            modifier = Modifier.size(16.dp),
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = stringResource(R.string.mode_autopilot),
                            style = MaterialTheme.typography.labelLarge.copy(
                                fontWeight = if (isAutoPilot) FontWeight.SemiBold else FontWeight.Medium,
                            ),
                            color = if (isAutoPilot) palette.textPrimary else palette.textSecondary,
                            maxLines = 1,
                        )
                    }
                }
            }
        }

        // Smooth 1x..5x speed selector visible in Auto-Pilot mode or while running
        AnimatedVisibility(visible = isAutoPilot || autoPilotState.isRunning) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .widthIn(max = 420.dp)
                    .padding(top = 6.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    // AI-owned adaptive speed chip (default ON: AI decides 1x..5x dynamically per task)
                    val aiAutoActive = autoPilotState.isAutoSpeed
                    Box(
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .clip(RoundedCornerShape(12.dp))
                            .clickable {
                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                com.example.services.JarvishServiceBridge.setAutoPilotAutoSpeed(true)
                            }
                            .testTag("autopilot_speed_ai_auto"),
                        contentAlignment = Alignment.Center,
                    ) {
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = if (aiAutoActive) palette.accentCyan else palette.surfaceGlass,
                            border = BorderStroke(
                                1.dp,
                                if (aiAutoActive) palette.accentCyan else palette.glassBorder,
                            ),
                        ) {
                            Text(
                                text = if (aiAutoActive) "AI ${speedMultiplier}x" else "AI Auto",
                                style = MaterialTheme.typography.labelSmall.copy(
                                    fontWeight = FontWeight.Bold,
                                ),
                                color = if (aiAutoActive) Color.White else palette.textPrimary,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                            )
                        }
                    }
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(3.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        for (lvl in 1..5) {
                            val selected = !aiAutoActive && speedMultiplier == lvl
                            Box(
                                modifier = Modifier
                                    .minimumInteractiveComponentSize()
                                    .clip(RoundedCornerShape(12.dp))
                                    .clickable {
                                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                        onSelectSpeed(lvl)
                                    }
                                    .testTag("autopilot_speed_${lvl}x"),
                                contentAlignment = Alignment.Center,
                            ) {
                                Surface(
                                    shape = RoundedCornerShape(10.dp),
                                    color = if (selected) palette.accentCyan else palette.surfaceGlass,
                                    border = BorderStroke(
                                        1.dp,
                                        if (selected) palette.accentCyan else palette.glassBorder,
                                    ),
                                ) {
                                    Text(
                                        text = "${lvl}x",
                                        style = MaterialTheme.typography.labelSmall.copy(
                                            fontWeight = FontWeight.Bold,
                                        ),
                                        color = if (selected) Color.White else palette.textPrimary,
                                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 5.dp),
                                    )
                                }
                            }
                        }
                    }
                }

                // Live Auto-Pilot run strip with Pause/Resume & Stop controls
                if (autoPilotState.isRunning) {
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = palette.accentSoft,
                        border = BorderStroke(1.dp, palette.accentCyan.copy(alpha = 0.45f)),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("autopilot_status_strip"),
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(start = 12.dp, end = 2.dp, top = 2.dp, bottom = 2.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(8.dp)
                                    .clip(CircleShape)
                                    .background(if (autoPilotState.isPaused) Color(0xFFF59E0B) else palette.success),
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            val speedLabel = if (autoPilotState.isAutoSpeed) "AI ${autoPilotState.speedMultiplier}x" else "${autoPilotState.speedMultiplier}x"
                            Text(
                                text = "${autoPilotState.domain} $speedLabel · ${autoPilotState.currentStep}",
                                style = MaterialTheme.typography.labelMedium,
                                color = palette.textPrimary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f),
                            )
                            IconButton(
                                onClick = onTogglePause,
                                modifier = Modifier.testTag("autopilot_inline_pause_button"),
                            ) {
                                Icon(
                                    imageVector = if (autoPilotState.isPaused) Icons.Rounded.PlayArrow else Icons.Rounded.Pause,
                                    contentDescription = stringResource(R.string.cd_autopilot_pause),
                                    tint = palette.textPrimary,
                                    modifier = Modifier.size(18.dp),
                                )
                            }
                            IconButton(
                                onClick = onStop,
                                modifier = Modifier.testTag("autopilot_inline_stop_button"),
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Stop,
                                    contentDescription = stringResource(R.string.cd_autopilot_stop),
                                    tint = palette.danger,
                                    modifier = Modifier.size(18.dp),
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

/**
 * Minimal top holographic telemetry readiness strip:
 * ONLINE • MEMORY READY • VOICE ACTIVE (or LISTENING when mic is hot).
 */
@Composable
fun JarvishTelemetryStrip(
    isListening: Boolean,
    modifier: Modifier = Modifier,
) {
    val palette = JarvishHudColors
    val pulseTransition = rememberInfiniteTransition(label = "telemetry_pulse")
    val dotAlpha by pulseTransition.animateFloat(
        initialValue = 0.45f,
        targetValue = 1.0f,
        animationSpec = infiniteRepeatable(
            animation = tween(if (isListening) 650 else 1700, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "telemetry_dot",
    )

    val onlineLabel = stringResource(R.string.telemetry_online)
    val memoryLabel = stringResource(R.string.telemetry_memory_ready)
    val voiceLabel = stringResource(
        if (isListening) R.string.telemetry_voice_listening else R.string.telemetry_voice_active,
    )

    Box(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 2.dp),
        contentAlignment = Alignment.Center,
    ) {
        Surface(
            shape = RoundedCornerShape(20.dp),
            color = palette.surfaceGlass,
            border = BorderStroke(1.dp, palette.glassBorder),
            modifier = Modifier.testTag("hud_telemetry_strip"),
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 5.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(7.dp)
                        .clip(CircleShape)
                        .background(
                            (if (isListening) palette.success else palette.accentCyan).copy(alpha = dotAlpha),
                        ),
                )
                Text(
                    text = "$onlineLabel  •  $memoryLabel  •  $voiceLabel",
                    style = MaterialTheme.typography.labelSmall.copy(
                        fontFamily = FontFamily.Monospace,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Medium,
                        letterSpacing = 0.9.sp,
                    ),
                    color = if (palette.isDark) palette.accentCyan.copy(alpha = 0.92f) else palette.textSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
fun JarvishEmptyHomeState(
    micLevel: Float,
    isListening: Boolean,
    onCoreClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = JarvishHudColors

    Box(
        modifier = modifier
            .fillMaxSize()
            .padding(horizontal = 24.dp),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            Box(
                modifier = Modifier
                    .size(254.dp)
                    .clip(CircleShape)
                    .clickable(onClick = onCoreClick)
                    .testTag("home_holographic_core"),
                contentAlignment = Alignment.Center,
            ) {
                JarvishHudCore(
                    modifier = Modifier.size(246.dp),
                    voiceState = if (isListening) LiveVoiceState.LISTENING else LiveVoiceState.IDLE,
                    micLevel = micLevel,
                    showBrandLabel = true,
                    contentDescriptionText = stringResource(R.string.cd_jarvish_core),
                )
            }

            Spacer(modifier = Modifier.height(22.dp))

            Text(
                text = stringResource(R.string.greeting_whats_next),
                style = MaterialTheme.typography.headlineMedium.copy(
                    fontWeight = if (palette.isDark) FontWeight.Medium else FontWeight.Normal,
                    letterSpacing = if (palette.isDark) 0.4.sp else 0.sp,
                ),
                color = palette.textPrimary,
                textAlign = TextAlign.Center,
            )

            Spacer(modifier = Modifier.height(8.dp))

            Text(
                text = stringResource(R.string.greeting_subtitle),
                style = MaterialTheme.typography.bodyMedium,
                color = palette.textSecondary,
                textAlign = TextAlign.Center,
            )
        }
    }
}

@Composable
fun JarvishMessageList(
    messages: List<MessageEntity>,
    speakingMessageId: Long?,
    isProcessingReply: Boolean,
    onReadAloudClick: (MessageEntity) -> Unit,
    onFollowUpClick: (String) -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val palette = JarvishHudColors
    val listState = rememberLazyListState()
    val mindSnapshot by com.example.core.JarvishMindBus.state.collectAsStateWithLifecycle()
    val lastAssistantId = androidx.compose.runtime.remember(messages) {
        messages.lastOrNull { it.role == "assistant" }?.id
    }

    LaunchedEffect(messages.size, isProcessingReply) {
        val target = if (isProcessingReply) messages.size else messages.lastIndex
        if (target >= 0) {
            listState.animateScrollToItem(target)
        }
    }

    LazyColumn(
        state = listState,
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        items(messages, key = { it.id }) { message ->
            if (message.role == "assistant") {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .widthIn(max = 620.dp)
                        .animateItem()
                        .testTag("assistant_message_row_${message.id}"),
                    verticalAlignment = Alignment.Top,
                ) {
                    Box(
                        modifier = Modifier
                            .padding(top = 6.dp)
                            .size(28.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        JarvishMiniCloudOrb(size = 24.dp)
                    }

                    Spacer(modifier = Modifier.width(10.dp))

                    Surface(
                        color = palette.assistantBubbleBg,
                        shape = RoundedCornerShape(
                            topStart = 6.dp,
                            topEnd = 20.dp,
                            bottomStart = 20.dp,
                            bottomEnd = 20.dp,
                        ),
                        border = BorderStroke(1.dp, palette.glassBorder),
                        modifier = Modifier.weight(1f),
                    ) {
                        Column(
                            modifier = Modifier.padding(
                                horizontal = 14.dp,
                                vertical = 12.dp,
                            ),
                        ) {
                            val (displayBody, sources) = androidx.compose.runtime.remember(message.content) {
                                extractSourcesBlock(message.content)
                            }
                            val segments = androidx.compose.runtime.remember(displayBody) {
                                parseAssistantSegments(displayBody)
                            }
                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                segments.forEach { segment ->
                                    when (segment) {
                                        is AssistantMessageSegment.PlainText -> {
                                            Text(
                                                text = segment.text,
                                                style = MaterialTheme.typography.bodyLarge,
                                                color = palette.textPrimary,
                                            )
                                        }
                                        is AssistantMessageSegment.CodeBlock -> {
                                            JarvishCodeCard(
                                                language = segment.language,
                                                code = segment.code,
                                            )
                                        }
                                    }
                                }
                                if (sources.isNotEmpty()) {
                                    JarvishSourcesSection(sources = sources)
                                }
                            }

                            Spacer(modifier = Modifier.height(2.dp))

                            val isSpeaking = speakingMessageId == message.id
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Text(
                                    text = formatTimestamp(message.timestamp),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = palette.textMuted,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                IconButton(
                                    onClick = { onReadAloudClick(message) },
                                    modifier = Modifier.testTag("read_aloud_button_${message.id}"),
                                ) {
                                    Icon(
                                        imageVector = if (isSpeaking) {
                                            Icons.Rounded.Stop
                                        } else {
                                            Icons.AutoMirrored.Rounded.VolumeUp
                                        },
                                        contentDescription = stringResource(
                                            if (isSpeaking) R.string.cd_stop_reading else R.string.cd_read_aloud,
                                        ),
                                        tint = if (isSpeaking) palette.accentCyan else palette.textMuted,
                                        modifier = Modifier.size(18.dp),
                                    )
                                }
                            }
                        }
                    }
                }
                if (!isProcessingReply && message.id == lastAssistantId) {
                    JarvishLastThoughtTrace(
                        snapshot = mindSnapshot,
                        onFollowUpClick = onFollowUpClick,
                    )
                }
            } else {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .widthIn(max = 600.dp)
                        .animateItem(),
                    horizontalAlignment = Alignment.End,
                ) {
                    if (!message.attachmentUri.isNullOrBlank() &&
                        (message.attachmentType == "photo" ||
                            message.attachmentType == "camera" ||
                            message.attachmentType == "ocr_translate")
                    ) {
                        AsyncImage(
                            model = Uri.parse(message.attachmentUri),
                            contentDescription = message.attachmentLabel
                                ?: stringResource(R.string.attachment_photo_label),
                            contentScale = ContentScale.Crop,
                            modifier = Modifier
                                .padding(bottom = 6.dp)
                                .size(width = 210.dp, height = 160.dp)
                                .clip(RoundedCornerShape(18.dp))
                                .border(1.dp, palette.glassBorder, RoundedCornerShape(18.dp)),
                        )
                    } else if (!message.attachmentLabel.isNullOrBlank()) {
                        Surface(
                            color = palette.accentSoft,
                            shape = RoundedCornerShape(12.dp),
                            border = BorderStroke(1.dp, palette.glassBorder),
                            modifier = Modifier.padding(bottom = 6.dp),
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Icon(
                                    imageVector = when (message.attachmentType) {
                                        "canvas" -> Icons.Rounded.Code
                                        "screen" -> Icons.Rounded.PresentToAll
                                        else -> Icons.Outlined.Description
                                    },
                                    contentDescription = null,
                                    tint = palette.accentCyan,
                                    modifier = Modifier.size(16.dp),
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(
                                    text = message.attachmentLabel,
                                    style = MaterialTheme.typography.labelMedium,
                                    color = palette.textPrimary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }

                    if (message.content.isNotBlank()) {
                        Surface(
                            color = palette.userBubbleBg,
                            shape = RoundedCornerShape(
                                topStart = 20.dp,
                                topEnd = 20.dp,
                                bottomStart = 20.dp,
                                bottomEnd = 6.dp,
                            ),
                            border = BorderStroke(1.dp, palette.glassBorderStrong.copy(alpha = 0.45f)),
                            modifier = Modifier.widthIn(max = 310.dp),
                        ) {
                            Text(
                                text = message.content,
                                style = MaterialTheme.typography.bodyLarge,
                                color = palette.textPrimary,
                                modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                            )
                        }
                    }

                    Spacer(modifier = Modifier.height(4.dp))

                    Text(
                        text = "${formatTimestamp(message.timestamp)} · ${stringResource(R.string.chat_saved_local_note)}",
                        style = MaterialTheme.typography.labelSmall,
                        color = palette.textMuted,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(end = 4.dp),
                    )
                }
            }
        }

        if (isProcessingReply) {
            item(key = "thinking_row") {
                if (mindSnapshot.isActive) {
                    JarvishLiveThinkingCard(snapshot = mindSnapshot)
                } else {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        JarvishMiniCloudOrb(size = 22.dp)
                        Spacer(modifier = Modifier.width(12.dp))
                        CircularProgressIndicator(
                            modifier = Modifier.size(16.dp),
                            strokeWidth = 2.dp,
                            color = palette.accentCyan,
                        )
                        Spacer(modifier = Modifier.width(10.dp))
                        Text(
                            text = stringResource(R.string.live_state_thinking),
                            style = MaterialTheme.typography.bodySmall,
                            color = palette.textSecondary,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun JarvishMiniCloudOrb(
    size: Dp,
    modifier: Modifier = Modifier,
) {
    val primaryColor = MaterialTheme.colorScheme.primary
    val accentColor = MaterialTheme.colorScheme.secondary
    val glowColor = MaterialTheme.colorScheme.primaryContainer
    Box(
        modifier = modifier
            .size(size)
            .drawWithCache {
                val radius = this.size.minDimension / 2f
                val center = Offset(this.size.width / 2f, this.size.height / 2f)
                val cloudBrush = Brush.radialGradient(
                    colors = listOf(
                        Color.White,
                        glowColor.copy(alpha = 0.85f),
                        primaryColor.copy(alpha = 0.62f),
                        accentColor.copy(alpha = 0.28f),
                    ),
                    center = Offset(center.x - radius * 0.22f, center.y - radius * 0.22f),
                    radius = radius * 1.15f,
                )
                val ringBrush = Brush.linearGradient(
                    colors = listOf(
                        primaryColor.copy(alpha = 0.72f),
                        accentColor.copy(alpha = 0.45f),
                        Color.White.copy(alpha = 0.85f),
                    ),
                )
                onDrawBehind {
                    drawCircle(brush = cloudBrush, radius = radius * 0.94f, center = center)
                    drawCircle(
                        brush = ringBrush,
                        radius = radius * 0.94f,
                        center = center,
                        style = androidx.compose.ui.graphics.drawscope.Stroke(width = radius * 0.14f),
                    )
                }
            },
    )
}

@Composable
fun JarvishFloatingInputBar(
    inputText: String,
    pendingAttachment: PendingAttachment?,
    isListening: Boolean,
    micLevel: Float,
    isAutoPilotMode: Boolean = false,
    onInputChanged: (String) -> Unit,
    onAttachmentClick: () -> Unit,
    onRemoveAttachment: () -> Unit,
    onMicClick: () -> Unit,
    onLiveModeClick: () -> Unit,
    onSendClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = JarvishHudColors
    val canSend = inputText.isNotBlank() || pendingAttachment != null

    val auraTransition = rememberInfiniteTransition(label = "pill_neon_aura")
    val auraPulse by auraTransition.animateFloat(
        initialValue = 0.45f,
        targetValue = 1.0f,
        animationSpec = infiniteRepeatable(
            animation = tween(if (isListening) 900 else 2400, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "pill_neon_pulse",
    )

    Column(
        modifier = modifier
            .fillMaxWidth()
            .navigationBarsPadding()
            .imePadding()
            .padding(horizontal = 16.dp, vertical = 12.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .widthIn(max = 640.dp),
        ) {
            AnimatedVisibility(
                visible = pendingAttachment != null,
                enter = fadeIn() + scaleIn(initialScale = 0.94f),
                exit = fadeOut() + scaleOut(targetScale = 0.94f),
            ) {
                pendingAttachment?.let { attachment ->
                    Surface(
                        color = palette.surfaceGlass,
                        shape = RoundedCornerShape(16.dp),
                        border = BorderStroke(1.dp, palette.glassBorder),
                        modifier = Modifier
                            .padding(bottom = 8.dp)
                            .testTag("pending_attachment_chip"),
                    ) {
                        Row(
                            modifier = Modifier.padding(start = 10.dp, end = 2.dp, top = 4.dp, bottom = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            if (!attachment.uri.isNullOrBlank() &&
                                (attachment.type == AttachmentType.PHOTO || attachment.type == AttachmentType.CAMERA)
                            ) {
                                AsyncImage(
                                    model = Uri.parse(attachment.uri),
                                    contentDescription = attachment.label,
                                    contentScale = ContentScale.Crop,
                                    modifier = Modifier
                                        .size(34.dp)
                                        .clip(RoundedCornerShape(8.dp)),
                                )
                            } else {
                                Box(
                                    modifier = Modifier
                                        .size(34.dp)
                                        .clip(RoundedCornerShape(8.dp))
                                        .background(palette.accentSoft),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Icon(
                                        imageVector = when (attachment.type) {
                                            AttachmentType.CANVAS -> Icons.Rounded.Code
                                            AttachmentType.SCREEN -> Icons.Rounded.PresentToAll
                                            else -> Icons.Outlined.Description
                                        },
                                        contentDescription = null,
                                        tint = palette.accentCyan,
                                        modifier = Modifier.size(18.dp),
                                    )
                                }
                            }
                            Spacer(modifier = Modifier.width(10.dp))
                            Text(
                                text = attachment.label,
                                style = MaterialTheme.typography.labelLarge,
                                color = palette.textPrimary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.widthIn(max = 200.dp),
                            )
                            IconButton(
                                onClick = onRemoveAttachment,
                                modifier = Modifier.testTag("remove_attachment_button"),
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Close,
                                    contentDescription = stringResource(R.string.cd_remove_attachment),
                                    tint = palette.textSecondary,
                                    modifier = Modifier.size(18.dp),
                                )
                            }
                        }
                    }
                }
            }

            Box(modifier = Modifier.fillMaxWidth()) {
                // Animated neon cyan outer border aura behind the 28dp rounded pill
                Box(
                    modifier = Modifier
                        .matchParentSize()
                        .drawWithCache {
                            val auraBrush = Brush.horizontalGradient(
                                colors = listOf(
                                    palette.accentCyan.copy(alpha = 0.85f),
                                    palette.accentBlue.copy(alpha = 0.85f),
                                    palette.accentCyan.copy(alpha = 0.85f),
                                ),
                            )
                            val radius = 28.dp.toPx()
                            val expand = 6.dp.toPx()
                            onDrawBehind {
                                val alphaFactor = when {
                                    isListening -> 0.50f * auraPulse
                                    palette.isDark -> 0.34f * auraPulse
                                    else -> 0.16f * auraPulse
                                }
                                drawRoundRect(
                                    brush = auraBrush,
                                    topLeft = Offset(-expand, -expand * 0.6f),
                                    size = Size(size.width + expand * 2f, size.height + expand * 1.2f),
                                    cornerRadius = CornerRadius(radius + expand, radius + expand),
                                    alpha = alphaFactor,
                                )
                            }
                        },
                )

                Surface(
                    shape = RoundedCornerShape(28.dp),
                    color = palette.surfacePill,
                    border = BorderStroke(
                        width = if (isListening) 1.5.dp else 1.dp,
                        color = when {
                            isListening -> palette.accentCyan
                            palette.isDark -> palette.glassBorderStrong.copy(alpha = 0.55f)
                            else -> palette.glassBorder
                        },
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .shadow(
                            elevation = if (palette.isDark) 12.dp else 8.dp,
                            shape = RoundedCornerShape(28.dp),
                            ambientColor = palette.accentCyan.copy(alpha = if (palette.isDark) 0.35f else 0.14f),
                            spotColor = if (palette.isDark) palette.accentBlue.copy(alpha = 0.35f) else Color.Black.copy(alpha = 0.08f),
                        ),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 6.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        // + Attachment button
                        IconButton(
                            onClick = onAttachmentClick,
                            modifier = Modifier.testTag("input_add_button"),
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(34.dp)
                                    .clip(CircleShape)
                                    .background(palette.surfaceElevated)
                                    .border(1.dp, palette.glassBorder, CircleShape),
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Add,
                                    contentDescription = stringResource(R.string.cd_open_attachments),
                                    tint = palette.textPrimary,
                                    modifier = Modifier.size(20.dp),
                                )
                            }
                        }

                        // Input field
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .padding(horizontal = 4.dp, vertical = 10.dp),
                            contentAlignment = Alignment.CenterStart,
                        ) {
                            if (inputText.isEmpty()) {
                                Text(
                                    text = when {
                                        isListening -> stringResource(R.string.voice_listening_hint)
                                        isAutoPilotMode -> stringResource(R.string.mode_autopilot_placeholder)
                                        else -> stringResource(R.string.input_placeholder)
                                    },
                                    style = MaterialTheme.typography.bodyLarge,
                                    color = if (isListening || isAutoPilotMode) palette.accentCyan else palette.textSecondary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            BasicTextField(
                                value = inputText,
                                onValueChange = onInputChanged,
                                textStyle = MaterialTheme.typography.bodyLarge.copy(
                                    color = palette.textPrimary,
                                ),
                                cursorBrush = SolidColor(palette.accentCyan),
                                maxLines = 4,
                                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                                keyboardActions = KeyboardActions(
                                    onSend = {
                                        if (canSend) onSendClick()
                                    },
                                ),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("chat_input_field"),
                            )
                        }

                        // Real-time audio equalizer bars when actively listening
                        AnimatedVisibility(
                            visible = isListening,
                            enter = fadeIn() + scaleIn(initialScale = 0.8f),
                            exit = fadeOut() + scaleOut(targetScale = 0.8f),
                        ) {
                            JarvishEqualizerBars(
                                micLevel = micLevel,
                                color = palette.accentCyan,
                                modifier = Modifier.padding(end = 2.dp),
                            )
                        }

                        // Microphone button
                        IconButton(
                            onClick = onMicClick,
                            modifier = Modifier.testTag("input_mic_button"),
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(36.dp)
                                    .clip(CircleShape)
                                    .background(
                                        if (isListening) palette.dangerSoft else Color.Transparent,
                                    ),
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(
                                    imageVector = if (isListening) Icons.Rounded.Stop else Icons.Rounded.Mic,
                                    contentDescription = stringResource(
                                        if (isListening) R.string.cd_stop_voice else R.string.cd_voice_input,
                                    ),
                                    tint = if (isListening) palette.danger else palette.textPrimary,
                                    modifier = Modifier.size(21.dp),
                                )
                            }
                        }

                        // Dynamic Right Circular Button: Empty -> Live Wave | Typed -> Upward Arrow Send
                        AnimatedContent(
                            targetState = canSend,
                            transitionSpec = {
                                (fadeIn(animationSpec = tween(160)) + scaleIn(initialScale = 0.8f, animationSpec = tween(160)))
                                    .togetherWith(
                                        fadeOut(animationSpec = tween(120)) + scaleOut(targetScale = 0.8f, animationSpec = tween(120)),
                                    )
                            },
                            label = "LiveOrSendButton",
                        ) { hasText ->
                            IconButton(
                                onClick = if (hasText) onSendClick else onLiveModeClick,
                                modifier = Modifier.testTag(
                                    if (hasText) "input_send_button" else "input_live_mode_button",
                                ),
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(42.dp)
                                        .clip(CircleShape)
                                        .background(palette.pillActionBg)
                                        .then(
                                            if (palette.isDark) {
                                                Modifier.border(1.dp, palette.glassBorderStrong.copy(alpha = 0.65f), CircleShape)
                                            } else {
                                                Modifier
                                            },
                                        ),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Icon(
                                        imageVector = if (hasText) Icons.Rounded.ArrowUpward else Icons.Rounded.GraphicEq,
                                        contentDescription = stringResource(
                                            if (hasText) R.string.cd_send_message else R.string.cd_live_mode,
                                        ),
                                        tint = palette.pillActionContent,
                                        modifier = Modifier.size(22.dp),
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

private fun formatTimestamp(epochMillis: Long): String {
    return SimpleDateFormat("h:mm a", Locale.getDefault()).format(Date(epochMillis))
}
