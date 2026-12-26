package com.example.floating

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.services.JarvishServiceBridge

/**
 * Compact floating Auto-Pilot control pill attached alongside the Cloud Orb overlay
 * while Jarvish autonomously runs games, coding, editing, or animation apps.
 *
 * Lets the user cycle speed (1x..5x), Pause/Resume, or Stop at any moment with one tap
 * without opening Jarvish again.
 */
@Composable
fun JarvishAutoPilotFloatingPill(
    state: JarvishServiceBridge.AutoPilotState,
    onCycleSpeed: () -> Unit,
    onTogglePause: () -> Unit,
    onStop: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val accent = Color(0xFF38BDF8)
    val runningDot = if (state.isPaused) Color(0xFFF59E0B) else Color(0xFF22C55E)
    val danger = Color(0xFFEF4444)

    Surface(
        modifier = modifier
            .widthIn(max = 264.dp)
            .testTag("floating_autopilot_pill"),
        shape = RoundedCornerShape(22.dp),
        color = Color(0xE80F172A),
        border = BorderStroke(1.dp, accent.copy(alpha = 0.55f)),
        shadowElevation = 8.dp,
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(8.dp)
                        .clip(CircleShape)
                        .background(runningDot),
                )
                Text(
                    text = "${state.domain} · ${state.currentStep.ifBlank { "Running…" }}",
                    color = Color.White,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
            }

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                // Tap to cycle speed: 1x -> 2x -> 3x -> 4x -> 5x -> 1x (48dp touch target)
                Box(
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .clickable(onClick = onCycleSpeed)
                        .testTag("floating_autopilot_speed_button"),
                    contentAlignment = Alignment.Center,
                ) {
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(10.dp))
                            .background(accent.copy(alpha = 0.22f))
                            .padding(horizontal = 10.dp, vertical = 4.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = if (state.isAutoSpeed) "AI ${state.speedMultiplier}x" else "${state.speedMultiplier}x",
                            color = accent,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold,
                        )
                    }
                }

                Spacer(modifier = Modifier.width(2.dp))

                IconButton(
                    onClick = onTogglePause,
                    modifier = Modifier.testTag("floating_autopilot_pause_button"),
                ) {
                    Icon(
                        imageVector = if (state.isPaused) Icons.Rounded.PlayArrow else Icons.Rounded.Pause,
                        contentDescription = if (state.isPaused) "Resume Auto-Pilot" else "Pause Auto-Pilot",
                        tint = Color.White,
                        modifier = Modifier.size(20.dp),
                    )
                }

                IconButton(
                    onClick = onStop,
                    modifier = Modifier.testTag("floating_autopilot_stop_button"),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Stop,
                        contentDescription = "Stop Auto-Pilot",
                        tint = danger,
                        modifier = Modifier.size(20.dp),
                    )
                }
            }
        }
    }
}
