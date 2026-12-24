package com.example.ui.screens

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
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
import androidx.compose.material.icons.outlined.Dns
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.DeleteSweep
import androidx.compose.material.icons.rounded.NetworkPing
import androidx.compose.material.icons.rounded.PowerSettingsNew
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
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
import com.example.server.JarvishLocalApiServer
import com.example.server.JarvishMicroCluster
import com.example.server.MicroClusterRole
import com.example.ui.theme.JarvishHudColors
import kotlinx.coroutines.launch

/**
 * Mission Control card for Jarvish's on-device 16-worker logical micro-server cluster,
 * microsecond LRU RAM cache, and loopback-only (`127.0.0.1`) REST API Gateway.
 */
@Composable
fun MicroServerApiCard(
    microCluster: JarvishMicroCluster,
    localApiServer: JarvishLocalApiServer,
    modifier: Modifier = Modifier,
) {
    val palette = JarvishHudColors
    val context = LocalContext.current
    val haptic = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()

    val snap by microCluster.snapshot.collectAsStateWithLifecycle()
    val apiStatus by localApiServer.status.collectAsStateWithLifecycle()

    var showKey by remember { mutableStateOf(false) }
    var isPinging by remember { mutableStateOf(false) }
    var pingOk by remember { mutableStateOf<Boolean?>(null) }

    val roleSummaries = remember(snap.workers) {
        MicroClusterRole.entries.map { role ->
            val group = snap.workers.filter { it.role == role }
            val handled = group.sumOf { it.handledCount }
            val nonZero = group.filter { it.avgLatencyUs > 0L }
            val avgUs = if (nonZero.isEmpty()) 0L else nonZero.sumOf { it.avgLatencyUs } / nonZero.size
            RoleSummary(role = role, workerCount = group.size, handled = handled, avgUs = avgUs)
        }
    }

    val statusDotColor = if (apiStatus.isRunning) palette.success else palette.danger

    Surface(
        shape = RoundedCornerShape(20.dp),
        color = palette.surfaceGlass,
        border = BorderStroke(1.dp, palette.glassBorder),
        modifier = modifier
            .fillMaxWidth()
            .testTag("micro_server_api_card"),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            // Header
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
                            .size(36.dp)
                            .clip(CircleShape)
                            .background(palette.accentSoft),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Dns,
                            contentDescription = null,
                            tint = palette.accentCyan,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                    Column {
                        Text(
                            text = "Micro-Server Cluster & API",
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
                                    .background(statusDotColor),
                            )
                            Text(
                                text = if (apiStatus.isRunning) {
                                    "ONLINE · ${apiStatus.requestsServed} API reqs"
                                } else {
                                    "PAUSED"
                                },
                                style = MaterialTheme.typography.labelSmall,
                                color = if (apiStatus.isRunning) palette.success else palette.danger,
                            )
                        }
                    }
                }

                IconButton(
                    onClick = {
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        if (apiStatus.isRunning) localApiServer.stop() else localApiServer.start()
                    },
                    modifier = Modifier.testTag("api_server_toggle_button"),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.PowerSettingsNew,
                        contentDescription = if (apiStatus.isRunning) "Stop local API server" else "Start local API server",
                        tint = if (apiStatus.isRunning) palette.success else palette.textSecondary,
                        modifier = Modifier.size(22.dp),
                    )
                }
            }

            // 3 compact metric tiles
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                ClusterMetricTile(
                    label = "Avg Latency",
                    value = "${snap.avgLatencyUs} µs",
                    subLabel = if (snap.fastestLatencyUs > 0L) "best ${snap.fastestLatencyUs} µs" else "idle",
                    modifier = Modifier.weight(1f),
                )
                ClusterMetricTile(
                    label = "Cache Hit",
                    value = "${snap.cacheHitPercent}%",
                    subLabel = "${snap.cacheEntries} cached",
                    modifier = Modifier.weight(1f),
                )
                ClusterMetricTile(
                    label = "Workers",
                    value = "${snap.activeWorkers}/16",
                    subLabel = "${snap.totalRequests} jobs",
                    modifier = Modifier.weight(1f),
                )
            }

            // 4 role lane summary grid (2 x 2)
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                roleSummaries.chunked(2).forEach { pair ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        pair.forEach { role ->
                            RoleLaneCell(
                                summary = role,
                                modifier = Modifier.weight(1f),
                            )
                        }
                    }
                }
            }

            HorizontalDivider(color = palette.divider)

            // Loopback Base URL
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
                            text = "Loopback Endpoint",
                            style = MaterialTheme.typography.labelSmall,
                            color = palette.textSecondary,
                        )
                        Text(
                            text = apiStatus.baseUrl,
                            style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                            color = palette.accentCyan,
                            fontWeight = FontWeight.Medium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    IconButton(
                        onClick = {
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            copyToClipboard(context, "Jarvish API URL", apiStatus.baseUrl)
                        },
                        modifier = Modifier.testTag("api_url_copy_button"),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.ContentCopy,
                            contentDescription = "Copy API base URL",
                            tint = palette.textSecondary,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }
            }

            // Masked / Revealable X-Jarvish-Key
            val displayedKey = if (showKey || apiStatus.apiKey.length <= 8) {
                apiStatus.apiKey.ifBlank { "—" }
            } else {
                "${apiStatus.apiKey.take(6)}••••••••••••${apiStatus.apiKey.takeLast(4)}"
            }
            Surface(
                shape = RoundedCornerShape(14.dp),
                color = palette.background.copy(alpha = 0.55f),
                border = BorderStroke(1.dp, palette.glassBorder),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 12.dp, end = 2.dp, top = 4.dp, bottom = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "X-Jarvish-Key",
                            style = MaterialTheme.typography.labelSmall,
                            color = palette.textSecondary,
                        )
                        Text(
                            text = displayedKey,
                            style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                            color = palette.textPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    IconButton(
                        onClick = { showKey = !showKey },
                        modifier = Modifier.testTag("api_key_visibility_button"),
                    ) {
                        Icon(
                            imageVector = if (showKey) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility,
                            contentDescription = if (showKey) "Hide API key" else "Show API key",
                            tint = palette.textSecondary,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                    IconButton(
                        onClick = {
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            copyToClipboard(context, "Jarvish API Key", apiStatus.apiKey)
                        },
                        modifier = Modifier.testTag("api_key_copy_button"),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.ContentCopy,
                            contentDescription = "Copy API key",
                            tint = palette.textSecondary,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                    IconButton(
                        onClick = {
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            localApiServer.regenerateApiKey()
                            Toast.makeText(context, "New API key generated", Toast.LENGTH_SHORT).show()
                        },
                        modifier = Modifier.testTag("api_key_rotate_button"),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Refresh,
                            contentDescription = "Regenerate API key",
                            tint = palette.accentCyan,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }
            }

            // Action row: Ping /v1/health & Clear Cache
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedButton(
                    onClick = {
                        if (isPinging) return@OutlinedButton
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        isPinging = true
                        scope.launch {
                            val result = localApiServer.selfTestPing()
                            pingOk = result.success
                            isPinging = false
                        }
                    },
                    shape = RoundedCornerShape(14.dp),
                    border = BorderStroke(1.dp, palette.accentCyan.copy(alpha = 0.45f)),
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp)
                        .testTag("api_ping_button"),
                ) {
                    if (isPinging) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(16.dp),
                            strokeWidth = 2.dp,
                            color = palette.accentCyan,
                        )
                    } else {
                        Icon(
                            imageVector = Icons.Rounded.NetworkPing,
                            contentDescription = null,
                            tint = palette.accentCyan,
                            modifier = Modifier.size(16.dp),
                        )
                    }
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = "Ping /v1/health",
                        style = MaterialTheme.typography.labelMedium,
                        color = palette.textPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }

                OutlinedButton(
                    onClick = {
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        microCluster.clearCache()
                        Toast.makeText(context, "µCache cleared", Toast.LENGTH_SHORT).show()
                    },
                    shape = RoundedCornerShape(14.dp),
                    border = BorderStroke(1.dp, palette.glassBorder),
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("api_clear_cache_button"),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.DeleteSweep,
                        contentDescription = null,
                        tint = palette.textSecondary,
                        modifier = Modifier.size(16.dp),
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                    Text(
                        text = "Clear Cache",
                        style = MaterialTheme.typography.labelMedium,
                        color = palette.textSecondary,
                        maxLines = 1,
                    )
                }
            }

            if (apiStatus.lastPingSummary.isNotBlank()) {
                val pingColor = when (pingOk) {
                    true -> palette.success
                    false -> palette.danger
                    null -> palette.accentCyan
                }
                Text(
                    text = "Ping: ${apiStatus.lastPingSummary}",
                    style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                    color = pingColor,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            apiStatus.lastError?.takeIf { it.isNotBlank() }?.let { err ->
                Text(
                    text = err,
                    style = MaterialTheme.typography.labelSmall,
                    color = palette.danger,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            // Honest architecture note
            Text(
                text = "Loopback-only (127.0.0.1): 16 logical worker lanes + µs RAM cache. Zero cloud cost.",
                style = MaterialTheme.typography.labelSmall.copy(fontSize = 11.sp),
                color = palette.textSecondary,
                lineHeight = 15.sp,
            )
        }
    }
}

private data class RoleSummary(
    val role: MicroClusterRole,
    val workerCount: Int,
    val handled: Long,
    val avgUs: Long,
)

@Composable
private fun ClusterMetricTile(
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
private fun RoleLaneCell(
    summary: RoleSummary,
    modifier: Modifier = Modifier,
) {
    val palette = JarvishHudColors
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = palette.background.copy(alpha = 0.4f),
        border = BorderStroke(0.75.dp, palette.glassBorder),
        modifier = modifier,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 10.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "${summary.role.displayName} (×${summary.workerCount})",
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = palette.textPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = "${summary.handled} reqs",
                    style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp),
                    color = palette.textSecondary,
                )
            }
            Text(
                text = "${summary.avgUs} µs",
                style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                fontWeight = FontWeight.Medium,
                color = if (summary.handled > 0L) palette.success else palette.textSecondary,
            )
        }
    }
}

private fun copyToClipboard(context: Context, label: String, text: String) {
    if (text.isBlank()) return
    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
    cm.setPrimaryClip(ClipData.newPlainText(label, text))
    Toast.makeText(context, "$label copied", Toast.LENGTH_SHORT).show()
}
