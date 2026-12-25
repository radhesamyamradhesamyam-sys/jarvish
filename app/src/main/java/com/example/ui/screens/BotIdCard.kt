package com.example.ui.screens

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.text.format.DateUtils
import android.widget.Toast
import androidx.compose.animation.AnimatedVisibility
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
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.outlined.SmartToy
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Sync
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.bot.BotSavedEntry
import com.example.bot.JarvishBotIdManager
import com.example.brain.JarvishKnowledgeBase
import com.example.ui.theme.JarvishHudColors
import kotlinx.coroutines.launch

/**
 * Mission Control card for Jarvish's single persistent autonomous Bot ID (`BOT-JRV-XXXXXX`).
 * Displays live sync state, saved Knowledge DB chunk count, focus topic control,
 * and an openable list of real fetched web items with source links.
 */
@Composable
fun BotIdCard(
    botIdManager: JarvishBotIdManager,
    knowledgeBase: JarvishKnowledgeBase,
    modifier: Modifier = Modifier,
) {
    val palette = JarvishHudColors
    val context = LocalContext.current
    val haptic = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()

    val status by botIdManager.state.collectAsStateWithLifecycle()
    val kbChunkCount by knowledgeBase.countFlow.collectAsStateWithLifecycle(initialValue = 0)

    var topicDraft by remember(status.focusTopic) { mutableStateOf(status.focusTopic) }
    var dataExpanded by remember { mutableStateOf(false) }

    val statusColor = when {
        status.isSyncing -> palette.accentCyan
        !status.autoSyncEnabled -> palette.textSecondary
        !status.isOnline -> palette.danger
        else -> palette.success
    }
    val statusText = when {
        status.isSyncing -> "SYNCING"
        !status.autoSyncEnabled -> "PAUSED"
        !status.isOnline -> "OFFLINE (CACHE)"
        status.isServerLoopRunning -> "SERVING · AUTO 3m"
        else -> "SERVING · 15m BG"
    }
    val lastSyncText = remember(status.lastSyncMs) {
        if (status.lastSyncMs <= 0L) {
            "Never"
        } else {
            DateUtils.getRelativeTimeSpanString(
                status.lastSyncMs,
                System.currentTimeMillis(),
                DateUtils.MINUTE_IN_MILLIS,
            ).toString()
        }
    }

    Surface(
        shape = RoundedCornerShape(20.dp),
        color = palette.surfaceGlass,
        border = BorderStroke(1.dp, palette.glassBorder),
        modifier = modifier
            .fillMaxWidth()
            .testTag("bot_id_card"),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            // Header with single Bot-Server ID & auto-sync toggle
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier.weight(1f),
                ) {
                    Box(
                        modifier = Modifier
                            .size(38.dp)
                            .clip(CircleShape)
                            .background(palette.accentSoft),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.SmartToy,
                            contentDescription = null,
                            tint = palette.accentCyan,
                            modifier = Modifier.size(21.dp),
                        )
                    }
                    Column {
                        Text(
                            text = status.botName,
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = palette.textPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(7.dp)
                                    .clip(CircleShape)
                                    .background(statusColor),
                            )
                            Text(
                                text = "$statusText · 1 Bot",
                                style = MaterialTheme.typography.labelSmall,
                                color = statusColor,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }

                Switch(
                    checked = status.autoSyncEnabled,
                    onCheckedChange = { enabled ->
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        botIdManager.setAutoSyncEnabled(enabled)
                    },
                    colors = SwitchDefaults.colors(
                        checkedThumbColor = palette.background,
                        checkedTrackColor = palette.accentCyan,
                    ),
                    modifier = Modifier.testTag("bot_auto_sync_switch"),
                )
            }

            // Copyable single Bot-Server ID badge
            Surface(
                shape = RoundedCornerShape(14.dp),
                color = palette.background.copy(alpha = 0.55f),
                border = BorderStroke(1.dp, palette.glassBorder),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 12.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Bot-Server ID (Unique · Auto-Serving)",
                            style = MaterialTheme.typography.labelSmall,
                            color = palette.textSecondary,
                        )
                        Text(
                            text = status.botId,
                            style = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace),
                            fontWeight = FontWeight.Bold,
                            color = palette.accentCyan,
                        )
                    }
                    IconButton(
                        onClick = {
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                            cm?.setPrimaryClip(ClipData.newPlainText("Jarvish Bot ID", status.botId))
                            Toast.makeText(context, "Bot ID copied", Toast.LENGTH_SHORT).show()
                        },
                        modifier = Modifier.testTag("bot_id_copy_button"),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.ContentCopy,
                            contentDescription = "Copy Bot ID",
                            tint = palette.textSecondary,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }
            }

            // 3 compact server telemetry tiles
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                BotMetricTile(
                    label = "Served Reqs",
                    value = status.requestsServed.toString(),
                    subLabel = "${status.cacheServedCount} fast/DB",
                    modifier = Modifier.weight(1f),
                )
                BotMetricTile(
                    label = "Auto-Saved",
                    value = "$kbChunkCount",
                    subLabel = "${status.totalSavedItems} web items",
                    modifier = Modifier.weight(1f),
                )
                BotMetricTile(
                    label = "Avg Latency",
                    value = "${status.avgLatencyUs} µs",
                    subLabel = lastSyncText,
                    modifier = Modifier.weight(1f),
                )
            }

            // Focus topic input + Fetch Now
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                OutlinedTextField(
                    value = topicDraft,
                    onValueChange = { topicDraft = it.take(64) },
                    label = { Text("Focus topic (optional)", fontSize = 11.sp) },
                    placeholder = { Text("e.g. ISRO, AI, Cricket", fontSize = 12.sp) },
                    singleLine = true,
                    shape = RoundedCornerShape(12.dp),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = palette.accentCyan,
                        unfocusedBorderColor = palette.glassBorder,
                        focusedTextColor = palette.textPrimary,
                        unfocusedTextColor = palette.textPrimary,
                    ),
                    modifier = Modifier
                        .weight(1f)
                        .testTag("bot_focus_topic_input"),
                )
                Button(
                    onClick = {
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        if (topicDraft.trim() != status.focusTopic.trim()) {
                            botIdManager.setFocusTopic(topicDraft)
                        }
                        if (!status.isSyncing) {
                            scope.launch {
                                botIdManager.syncNow(reason = "manual")
                            }
                        }
                    },
                    shape = RoundedCornerShape(14.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = palette.accentCyan),
                    modifier = Modifier
                        .heightIn(min = 52.dp)
                        .testTag("bot_sync_now_button"),
                ) {
                    if (status.isSyncing) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(16.dp),
                            strokeWidth = 2.dp,
                            color = palette.background,
                        )
                    } else {
                        Icon(
                            imageVector = Icons.Rounded.Sync,
                            contentDescription = null,
                            tint = palette.background,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                    Spacer(modifier = Modifier.width(5.dp))
                    Text(
                        text = if (status.isSyncing) "Syncing" else "Sync",
                        color = palette.background,
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            }

            // Live status + last served query
            Text(
                text = status.lastError ?: buildString {
                    append(status.lastResultMessage)
                    if (status.lastServedQuery.isNotBlank()) {
                        append(" · last: \"")
                        append(status.lastServedQuery)
                        append("\"")
                    }
                },
                style = MaterialTheme.typography.labelSmall,
                color = if (status.lastError != null) palette.danger else palette.textSecondary,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )

            HorizontalDivider(color = palette.divider)

            // Openable Saved Bot Data Drawer
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .clickable {
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        dataExpanded = !dataExpanded
                    }
                    .testTag("bot_data_toggle_row"),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = "Open Saved Bot Data (${status.recentEntries.size})",
                    style = MaterialTheme.typography.labelLarge,
                    color = palette.textPrimary,
                )
                Icon(
                    imageVector = if (dataExpanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                    contentDescription = if (dataExpanded) "Close saved bot data" else "Open saved bot data",
                    tint = palette.accentCyan,
                )
            }

            AnimatedVisibility(
                visible = dataExpanded,
                enter = expandVertically() + fadeIn(),
                exit = shrinkVertically() + fadeOut(),
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (status.recentEntries.isEmpty()) {
                        Text(
                            text = "No web entries saved yet. Your Bot-Server automatically fetches & saves live news, Wikipedia, weather, and answers as soon as internet is active.",
                            style = MaterialTheme.typography.bodySmall,
                            color = palette.textSecondary,
                        )
                    } else {
                        status.recentEntries.take(20).forEach { entry ->
                            BotSavedEntryRow(
                                entry = entry,
                                onOpenUrl = { url -> openSafeHttpsUrl(context, url) },
                            )
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.End,
                        ) {
                            TextButton(
                                onClick = {
                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    botIdManager.clearSavedFeed()
                                },
                                modifier = Modifier
                                    .heightIn(min = 48.dp)
                                    .testTag("bot_clear_feed_button"),
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.DeleteOutline,
                                    contentDescription = "Clear feed log",
                                    tint = palette.textSecondary,
                                    modifier = Modifier.size(16.dp),
                                )
                                Spacer(modifier = Modifier.width(4.dp))
                                Text(
                                    text = "Clear Log",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = palette.textSecondary,
                                )
                            }
                        }
                    }
                }
            }

            Text(
                text = "Auto Bot-Server: answers from µCache & DB first, fetches live HTTPS web when missing, auto-wakes on internet reconnect (3m live / 15m bg).",
                style = MaterialTheme.typography.labelSmall.copy(fontSize = 11.sp),
                color = palette.textSecondary,
                lineHeight = 15.sp,
            )
        }
    }
}

@Composable
private fun BotMetricTile(
    label: String,
    value: String,
    subLabel: String,
    modifier: Modifier = Modifier,
) {
    val palette = JarvishHudColors
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = palette.background.copy(alpha = 0.55f),
        border = BorderStroke(1.dp, palette.glassBorder),
        modifier = modifier,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 10.dp, vertical = 9.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp),
                color = palette.textSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = value,
                style = MaterialTheme.typography.titleSmall.copy(fontFamily = FontFamily.Monospace),
                fontWeight = FontWeight.Bold,
                color = palette.accentCyan,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = subLabel,
                style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp),
                color = palette.textSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun BotSavedEntryRow(
    entry: BotSavedEntry,
    onOpenUrl: (String) -> Unit,
) {
    val palette = JarvishHudColors
    val relTime = remember(entry.fetchedAtMs) {
        DateUtils.getRelativeTimeSpanString(
            entry.fetchedAtMs,
            System.currentTimeMillis(),
            DateUtils.MINUTE_IN_MILLIS,
        ).toString()
    }
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = palette.background.copy(alpha = 0.48f),
        border = BorderStroke(0.75.dp, palette.glassBorder),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(10.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Surface(
                    shape = RoundedCornerShape(999.dp),
                    color = palette.accentSoft,
                ) {
                    Text(
                        text = entry.source,
                        style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp),
                        color = palette.accentCyan,
                        modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Text(
                    text = relTime,
                    style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp),
                    color = palette.textSecondary,
                )
            }
            Text(
                text = entry.title,
                style = MaterialTheme.typography.bodySmall,
                fontWeight = FontWeight.SemiBold,
                color = palette.textPrimary,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            if (entry.summary.isNotBlank() && entry.summary != entry.title) {
                Text(
                    text = entry.summary,
                    style = MaterialTheme.typography.labelSmall,
                    color = palette.textSecondary,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (entry.url.startsWith("https://", ignoreCase = true)) {
                OutlinedButton(
                    onClick = { onOpenUrl(entry.url) },
                    shape = RoundedCornerShape(10.dp),
                    border = BorderStroke(0.75.dp, palette.accentCyan.copy(alpha = 0.4f)),
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Rounded.OpenInNew,
                        contentDescription = null,
                        tint = palette.accentCyan,
                        modifier = Modifier.size(14.dp),
                    )
                    Spacer(modifier = Modifier.width(5.dp))
                    Text(
                        text = "Open Source",
                        style = MaterialTheme.typography.labelSmall,
                        color = palette.accentCyan,
                    )
                }
            }
        }
    }
}

private fun openSafeHttpsUrl(context: Context, url: String) {
    if (!url.startsWith("https://", ignoreCase = true)) return
    runCatching {
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)
    }.onFailure {
        Toast.makeText(context, "Unable to open link", Toast.LENGTH_SHORT).show()
    }
}
