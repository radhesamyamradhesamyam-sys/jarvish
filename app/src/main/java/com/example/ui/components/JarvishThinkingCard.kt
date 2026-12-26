package com.example.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Psychology
import androidx.compose.material.icons.rounded.Public
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.scale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.R
import com.example.core.LiveMindSnapshot
import com.example.core.MindStep
import com.example.ui.theme.JarvishHudColors
import kotlinx.coroutines.delay
import java.util.Locale

/**
 * Live autonomous thinking & research stream card shown while Jarvish reasons,
 * queries Google Search grounding, verifies sources, and drafts its answer.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun JarvishLiveThinkingCard(
    snapshot: LiveMindSnapshot,
    modifier: Modifier = Modifier,
) {
    val palette = JarvishHudColors
    val infinite = rememberInfiniteTransition(label = "mind_pulse")
    val pulseScale by infinite.animateFloat(
        initialValue = 0.85f,
        targetValue = 1.25f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 850, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "pulse_scale",
    )
    val pulseAlpha by infinite.animateFloat(
        initialValue = 0.45f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 850, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "pulse_alpha",
    )

    var liveElapsedMs by remember(snapshot.startedAtMs) { mutableLongStateOf(0L) }
    LaunchedEffect(snapshot.isActive, snapshot.startedAtMs) {
        if (snapshot.isActive && snapshot.startedAtMs > 0L) {
            while (true) {
                liveElapsedMs = (System.currentTimeMillis() - snapshot.startedAtMs).coerceAtLeast(0L)
                delay(250L)
            }
        }
    }

    val secsLabel = String.format(Locale.ROOT, "%.1fs", (liveElapsedMs / 1000f))
    val phaseText = snapshot.currentPhase.ifBlank { stringResource(R.string.live_state_thinking) }

    Surface(
        modifier = modifier
            .fillMaxWidth()
            .testTag("live_mind_thinking_card"),
        shape = RoundedCornerShape(18.dp),
        color = palette.assistantBubbleBg,
        border = BorderStroke(1.dp, palette.accentCyan.copy(alpha = 0.35f)),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            // Header: pulsing live node + active phase + elapsed seconds
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.weight(1f),
                ) {
                    Box(
                        modifier = Modifier.size(18.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Box(
                            modifier = Modifier
                                .size(14.dp)
                                .scale(pulseScale)
                                .alpha(pulseAlpha * 0.45f)
                                .background(palette.accentCyan, CircleShape),
                        )
                        Box(
                            modifier = Modifier
                                .size(8.dp)
                                .background(palette.accentCyan, CircleShape),
                        )
                    }
                    Text(
                        text = phaseText,
                        style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                        color = palette.textPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Text(
                    text = secsLabel,
                    style = MaterialTheme.typography.labelSmall,
                    color = palette.textMuted,
                )
            }

            // Real reasoning step timeline
            if (snapshot.steps.isNotEmpty()) {
                Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                    snapshot.steps.forEach { step ->
                        MindStepRow(step = step)
                    }
                }
            }

            // Live search query chips emitted by Google Search grounding
            if (snapshot.searchQueries.isNotEmpty()) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    snapshot.searchQueries.forEach { q ->
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = palette.accentSoft,
                            border = BorderStroke(1.dp, palette.glassBorder),
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Search,
                                    contentDescription = null,
                                    tint = palette.accentCyan,
                                    modifier = Modifier.size(12.dp),
                                )
                                Text(
                                    text = q,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = palette.textSecondary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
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
 * Collapsible thought & research trace + clickable smart follow-up chips shown
 * right beneath the latest assistant message after reasoning completes.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun JarvishLastThoughtTrace(
    snapshot: LiveMindSnapshot,
    onFollowUpClick: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    if (snapshot.isActive || (snapshot.steps.isEmpty() && snapshot.followUpSuggestions.isEmpty())) return
    val palette = JarvishHudColors
    var expanded by remember(snapshot.startedAtMs) { mutableStateOf(false) }
    val secsLabel = String.format(Locale.ROOT, "%.1fs", (snapshot.elapsedMs / 1000f).coerceAtLeast(0.1f))

    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(start = 38.dp, top = 4.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (snapshot.steps.size >= 2) {
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = palette.surfaceGlass,
                border = BorderStroke(1.dp, palette.glassBorder),
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .clickable { expanded = !expanded }
                    .testTag("thought_trace_toggle"),
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Psychology,
                        contentDescription = null,
                        tint = palette.accentCyan,
                        modifier = Modifier.size(16.dp),
                    )
                    Text(
                        text = buildString {
                            append(stringResource(R.string.mind_trace_header))
                            append(" · ")
                            append(snapshot.steps.size)
                            append(" steps · ")
                            append(secsLabel)
                            if (snapshot.sourceCount > 0) {
                                append(" · ")
                                append(snapshot.sourceCount)
                                append(" src")
                            }
                        },
                        style = MaterialTheme.typography.labelMedium,
                        color = palette.textSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Icon(
                        imageVector = if (expanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                        contentDescription = stringResource(
                            if (expanded) R.string.cd_collapse_thought else R.string.cd_expand_thought,
                        ),
                        tint = palette.textMuted,
                        modifier = Modifier.size(16.dp),
                    )
                }
            }

            AnimatedVisibility(
                visible = expanded,
                enter = expandVertically(spring()) + fadeIn(),
                exit = shrinkVertically(spring()) + fadeOut(),
            ) {
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = palette.assistantBubbleBg,
                    border = BorderStroke(1.dp, palette.glassBorder),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        snapshot.steps.forEach { step ->
                            MindStepRow(step = step)
                        }
                        if (snapshot.searchQueries.isNotEmpty()) {
                            Spacer(modifier = Modifier.height(2.dp))
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Public,
                                    contentDescription = null,
                                    tint = palette.accentCyan,
                                    modifier = Modifier.size(13.dp),
                                )
                                Text(
                                    text = snapshot.searchQueries.joinToString(" • "),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = palette.textMuted,
                                )
                            }
                        }
                    }
                }
            }
        }

        // Smart context-aware follow-up chips (48dp touch targets)
        if (snapshot.followUpSuggestions.isNotEmpty()) {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier.testTag("smart_followup_chips_row"),
            ) {
                snapshot.followUpSuggestions.forEachIndexed { idx, prompt ->
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = palette.accentSoft,
                        border = BorderStroke(1.dp, palette.glassBorderStrong.copy(alpha = 0.45f)),
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .clickable { onFollowUpClick(prompt) }
                            .testTag("smart_followup_chip_$idx"),
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.AutoAwesome,
                                contentDescription = null,
                                tint = palette.accentCyan,
                                modifier = Modifier.size(14.dp),
                            )
                            Text(
                                text = prompt,
                                style = MaterialTheme.typography.labelMedium.copy(letterSpacing = 0.1.sp),
                                color = palette.textPrimary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun MindStepRow(step: MindStep) {
    val palette = JarvishHudColors
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (step.done) {
            Icon(
                imageVector = Icons.Rounded.CheckCircle,
                contentDescription = null,
                tint = palette.accentCyan,
                modifier = Modifier.size(14.dp),
            )
        } else {
            Box(
                modifier = Modifier
                    .size(14.dp),
                contentAlignment = Alignment.Center,
            ) {
                Box(
                    modifier = Modifier
                        .size(6.dp)
                        .background(palette.accentCyan.copy(alpha = 0.7f), CircleShape),
                )
            }
        }
        Text(
            text = step.label,
            style = MaterialTheme.typography.bodySmall.copy(
                fontWeight = if (step.done) FontWeight.Normal else FontWeight.Medium,
            ),
            color = if (step.done) palette.textSecondary else palette.textPrimary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        if (step.detail.isNotBlank()) {
            Spacer(modifier = Modifier.width(2.dp))
            Text(
                text = "· ${step.detail}",
                style = MaterialTheme.typography.labelSmall,
                color = palette.textMuted,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}
