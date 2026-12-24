package com.example.ui.screens

import android.content.Intent
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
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
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.outlined.AccessibilityNew
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.CloudDone
import androidx.compose.material.icons.outlined.CloudOff
import androidx.compose.material.icons.outlined.Code
import androidx.compose.material.icons.outlined.Dns
import androidx.compose.material.icons.outlined.Layers
import androidx.compose.material.icons.outlined.Mic
import androidx.compose.material.icons.outlined.RocketLaunch
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.PauseCircleOutline
import androidx.compose.material.icons.rounded.PlayCircleOutline
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.R
import com.example.ui.state.MissionProjectItem
import com.example.ui.theme.JarvishHudColors
import com.example.util.DevicePermissionStatus
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private val PIPELINE_STAGES = listOf(
    15 to R.string.mission_stage_architect,
    50 to R.string.mission_stage_coding,
    70 to R.string.mission_stage_github,
    85 to R.string.mission_stage_healing,
    100 to R.string.mission_stage_ready,
)

/**
 * JARVIS Live Project & Mission Monitor dashboard.
 * Replaces manual settings controls (all voice/tone/language/theme preferences are now
 * autonomously managed by Jarvish's AI brain via voice or chat commands).
 */
@Composable
fun SettingsOverlay(
    activeTitle: String?,
    activeStage: String,
    activeProgress: Int,
    activeFailed: Boolean,
    isMissionBusy: Boolean,
    projects: List<MissionProjectItem>,
    permissions: DevicePermissionStatus,
    cloudServerEndpoint: String?,
    serverStatusMessage: String?,
    serverStatusOk: Boolean,
    isCheckingFactory: Boolean,
    isPollingFactory: Boolean,
    onRefreshMission: () -> Unit,
    onToggleAutoPoll: () -> Unit,
    onRequestMicrophone: () -> Unit,
    onOpenOverlaySettings: () -> Unit,
    onOpenAccessibilitySettings: () -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
) {
    BackHandler(onBack = onClose)
    val context = LocalContext.current
    val haptic = LocalHapticFeedback.current
    val palette = JarvishHudColors
    var footerExpanded by remember { mutableStateOf(false) }

    val openExternalUrl: (String) -> Unit = { rawUrl ->
        runCatching {
            val uri = Uri.parse(rawUrl)
            if (uri.scheme == "https" || uri.scheme == "http") {
                context.startActivity(
                    Intent(Intent.ACTION_VIEW, uri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                )
            }
        }
    }

    val pulseTransition = rememberInfiniteTransition(label = "mission_live_pulse")
    val pulseAlpha by pulseTransition.animateFloat(
        initialValue = 0.45f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1200, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "pulse_alpha",
    )

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(palette.background)
            .statusBarsPadding()
            .navigationBarsPadding()
            .imePadding(),
    ) {
        // Minimal HUD Header
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(
                onClick = {
                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    onClose()
                },
                modifier = Modifier.testTag("settings_back_button"),
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                    contentDescription = stringResource(R.string.action_back),
                    tint = palette.textPrimary,
                )
            }
            Spacer(modifier = Modifier.width(4.dp))
            Column(modifier = Modifier.weight(1f)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .size(8.dp)
                            .alpha(if (isMissionBusy || isPollingFactory) pulseAlpha else 0.9f)
                            .clip(CircleShape)
                            .background(
                                when {
                                    activeFailed -> palette.danger
                                    isMissionBusy || isPollingFactory -> palette.accentCyan
                                    else -> palette.success
                                },
                            ),
                    )
                    Text(
                        text = stringResource(R.string.mission_title),
                        style = MaterialTheme.typography.titleLarge,
                        color = palette.textPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Text(
                    text = stringResource(R.string.mission_subtitle),
                    style = MaterialTheme.typography.labelSmall,
                    color = palette.textSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            if (!cloudServerEndpoint.isNullOrBlank()) {
                IconButton(
                    onClick = {
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        onToggleAutoPoll()
                    },
                    modifier = Modifier.testTag("mission_auto_poll_button"),
                ) {
                    Icon(
                        imageVector = if (isPollingFactory) {
                            Icons.Rounded.PauseCircleOutline
                        } else {
                            Icons.Rounded.PlayCircleOutline
                        },
                        contentDescription = stringResource(R.string.mission_cd_auto_poll),
                        tint = if (isPollingFactory) palette.accentCyan else palette.textSecondary,
                    )
                }
            }

            IconButton(
                onClick = {
                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    onRefreshMission()
                },
                modifier = Modifier.testTag("mission_refresh_button"),
            ) {
                if (isCheckingFactory) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(20.dp),
                        strokeWidth = 2.dp,
                        color = palette.accentCyan,
                    )
                } else {
                    Icon(
                        imageVector = Icons.Rounded.Refresh,
                        contentDescription = stringResource(R.string.mission_cd_refresh),
                        tint = palette.accentCyan,
                    )
                }
            }
        }

        // Scrollable Mission Control Content
        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth(),
            contentAlignment = Alignment.TopCenter,
        ) {
            Column(
                modifier = Modifier
                    .widthIn(max = 640.dp)
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 20.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(18.dp),
            ) {
                // a) & b) Active Task Card + Live Progress Bar (0–100%)
                ActiveMissionHeroCard(
                    activeTitle = activeTitle,
                    activeStage = activeStage,
                    activeProgress = activeProgress,
                    activeFailed = activeFailed,
                    isBusy = isMissionBusy || isPollingFactory,
                    pulseAlpha = pulseAlpha,
                )

                // Compact autonomous AI hint pill
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = palette.accentSoft,
                    border = BorderStroke(1.dp, palette.glassBorder),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 11.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.AutoAwesome,
                            contentDescription = null,
                            tint = palette.accentCyan,
                            modifier = Modifier.size(18.dp),
                        )
                        Text(
                            text = stringResource(R.string.mission_autonomous_note),
                            style = MaterialTheme.typography.bodySmall,
                            color = palette.textPrimary,
                            lineHeight = 18.sp,
                        )
                    }
                }

                // c) Completed & Running Projects List
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(
                            text = stringResource(R.string.mission_projects_header),
                            style = MaterialTheme.typography.labelLarge,
                            color = palette.textSecondary,
                        )
                        if (projects.isNotEmpty()) {
                            Text(
                                text = stringResource(R.string.mission_projects_count, projects.size),
                                style = MaterialTheme.typography.labelSmall,
                                color = palette.accentCyan,
                            )
                        }
                    }

                    if (projects.isEmpty()) {
                        EmptyProjectsCard()
                    } else {
                        projects.forEach { item ->
                            MissionProjectCard(
                                item = item,
                                onOpenUrl = openExternalUrl,
                            )
                        }
                    }
                }

                // d) Neural Decision Mesh & n8n Node Workflows
                val jarvishApp = remember(context) { context.applicationContext as? com.example.JarvishApp }
                if (jarvishApp != null) {
                    NeuralWorkflowSection(
                        neuralMesh = jarvishApp.neuralMesh,
                        n8nEngine = jarvishApp.n8nEngine,
                    )
                    MicroServerApiCard(
                        microCluster = jarvishApp.microCluster,
                        localApiServer = jarvishApp.localApiServer,
                    )
                    BotIdCard(
                        botIdManager = jarvishApp.botIdManager,
                        knowledgeBase = jarvishApp.knowledgeBase,
                    )
                }

                Spacer(modifier = Modifier.height(8.dp))
            }
        }

        // Minimal Collapsible "System & Server Status" Footer (collapsed by default)
        HorizontalDivider(color = palette.divider)
        SystemStatusFooter(
            expanded = footerExpanded,
            permissions = permissions,
            cloudServerEndpoint = cloudServerEndpoint,
            serverStatusMessage = serverStatusMessage,
            serverStatusOk = serverStatusOk,
            isChecking = isCheckingFactory,
            onToggleExpand = {
                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                footerExpanded = !footerExpanded
            },
            onRequestMicrophone = onRequestMicrophone,
            onOpenOverlaySettings = onOpenOverlaySettings,
            onOpenAccessibilitySettings = onOpenAccessibilitySettings,
            onSyncServer = onRefreshMission,
        )
    }
}

@Composable
private fun ActiveMissionHeroCard(
    activeTitle: String?,
    activeStage: String,
    activeProgress: Int,
    activeFailed: Boolean,
    isBusy: Boolean,
    pulseAlpha: Float,
) {
    val palette = JarvishHudColors
    val clampedProgress = activeProgress.coerceIn(0, 100)
    val animatedProgress by animateFloatAsState(
        targetValue = clampedProgress / 100f,
        animationSpec = tween(durationMillis = 550, easing = FastOutSlowInEasing),
        label = "mission_progress_bar",
    )

    val accentColor = when {
        activeFailed -> palette.danger
        clampedProgress >= 100 -> palette.success
        else -> palette.accentCyan
    }

    val badgeText = when {
        activeFailed -> stringResource(R.string.mission_status_failed)
        clampedProgress >= 100 -> stringResource(R.string.mission_status_completed)
        activeTitle != null && isBusy -> stringResource(R.string.mission_status_running)
        else -> stringResource(R.string.telemetry_online)
    }

    Surface(
        shape = RoundedCornerShape(24.dp),
        color = palette.surfaceGlass,
        border = BorderStroke(
            width = 1.dp,
            color = if (activeTitle != null) accentColor.copy(alpha = 0.55f) else palette.glassBorderStrong,
        ),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("mission_active_card"),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .background(
                    Brush.verticalGradient(
                        listOf(
                            accentColor.copy(alpha = 0.10f),
                            Color.Transparent,
                        ),
                    ),
                )
                .padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Icon(
                        imageVector = Icons.Outlined.RocketLaunch,
                        contentDescription = null,
                        tint = accentColor,
                        modifier = Modifier.size(18.dp),
                    )
                    Text(
                        text = stringResource(R.string.mission_active_header),
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = accentColor,
                        letterSpacing = 1.sp,
                    )
                }

                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = accentColor.copy(alpha = 0.16f),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                    ) {
                        Box(
                            modifier = Modifier
                                .size(6.dp)
                                .alpha(if (isBusy) pulseAlpha else 1f)
                                .clip(CircleShape)
                                .background(accentColor),
                        )
                        Text(
                            text = badgeText,
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = accentColor,
                        )
                    }
                }
            }

            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    text = activeTitle ?: stringResource(R.string.mission_idle_title),
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.SemiBold,
                    color = palette.textPrimary,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = if (activeTitle == null) {
                        stringResource(R.string.mission_idle_stage)
                    } else {
                        activeStage
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = palette.textSecondary,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            // Live Progress Bar (0–100%)
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = if (activeTitle == null) "Standby" else activeStage,
                        style = MaterialTheme.typography.labelSmall,
                        color = palette.textSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = stringResource(R.string.mission_progress_pct, clampedProgress),
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.Bold,
                        color = accentColor,
                        modifier = Modifier.testTag("mission_progress_text"),
                    )
                }

                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(10.dp)
                        .clip(RoundedCornerShape(999.dp))
                        .background(palette.background.copy(alpha = 0.75f)),
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth(animatedProgress.coerceIn(0f, 1f))
                            .height(10.dp)
                            .clip(RoundedCornerShape(999.dp))
                            .background(
                                Brush.horizontalGradient(
                                    listOf(
                                        accentColor.copy(alpha = 0.75f),
                                        accentColor,
                                    ),
                                ),
                            ),
                    )
                }
            }

            // Stage Pipeline Strip: Architecting -> Coding -> GitHub -> Self-Healing -> APK Ready
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                PIPELINE_STAGES.forEachIndexed { idx, (threshold, labelRes) ->
                    val reached = clampedProgress >= threshold && !activeFailed
                    val current = activeTitle != null && !activeFailed &&
                        clampedProgress < threshold &&
                        (idx == 0 || clampedProgress >= PIPELINE_STAGES[idx - 1].first)
                    Column(
                        modifier = Modifier.weight(1f),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(3.dp)
                                .clip(RoundedCornerShape(999.dp))
                                .background(
                                    when {
                                        reached -> accentColor
                                        current -> accentColor.copy(alpha = 0.45f)
                                        else -> palette.divider
                                    },
                                ),
                        )
                        Text(
                            text = stringResource(labelRes),
                            style = MaterialTheme.typography.labelSmall.copy(fontSize = 9.5.sp),
                            color = when {
                                reached -> palette.textPrimary
                                current -> accentColor
                                else -> palette.textSecondary.copy(alpha = 0.75f)
                            },
                            fontWeight = if (reached || current) FontWeight.SemiBold else FontWeight.Normal,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun EmptyProjectsCard() {
    val palette = JarvishHudColors
    Surface(
        shape = RoundedCornerShape(20.dp),
        color = palette.surfaceGlass,
        border = BorderStroke(1.dp, palette.glassBorder),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("mission_empty_projects_card"),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(20.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(44.dp)
                    .clip(CircleShape)
                    .background(palette.accentSoft),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.Outlined.Code,
                    contentDescription = null,
                    tint = palette.accentCyan,
                    modifier = Modifier.size(22.dp),
                )
            }
            Text(
                text = stringResource(R.string.mission_projects_empty_title),
                style = MaterialTheme.typography.titleSmall,
                color = palette.textPrimary,
            )
            Text(
                text = stringResource(R.string.mission_projects_empty_body),
                style = MaterialTheme.typography.bodySmall,
                color = palette.textSecondary,
                lineHeight = 18.sp,
            )
        }
    }
}

@Composable
private fun MissionProjectCard(
    item: MissionProjectItem,
    onOpenUrl: (String) -> Unit,
) {
    val palette = JarvishHudColors
    val badgeColor = when {
        item.isCompleted -> palette.success
        item.isFailed -> palette.danger
        item.isRunning -> palette.accentCyan
        else -> palette.textSecondary
    }
    val badgeIcon = when {
        item.isCompleted -> Icons.Rounded.CheckCircle
        item.isFailed -> Icons.Rounded.ErrorOutline
        else -> Icons.Rounded.Schedule
    }
    val timeLabel = remember(item.updatedAt) {
        if (item.updatedAt > 0L) {
            SimpleDateFormat("d MMM, h:mm a", Locale.getDefault()).format(Date(item.updatedAt))
        } else {
            ""
        }
    }

    var deliverablesExpanded by remember(item.id) { mutableStateOf(false) }

    Surface(
        shape = RoundedCornerShape(18.dp),
        color = palette.surfaceGlass,
        border = BorderStroke(
            width = 1.dp,
            color = if (item.isRunning) palette.accentCyan.copy(alpha = 0.45f) else palette.glassBorder,
        ),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("mission_project_${item.id}"),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(38.dp)
                        .clip(CircleShape)
                        .background(badgeColor.copy(alpha = 0.14f)),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = badgeIcon,
                        contentDescription = null,
                        tint = badgeColor,
                        modifier = Modifier.size(20.dp),
                    )
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = item.name,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = palette.textPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = listOfNotNull(item.dayLabel, item.subtitle.ifBlank { null }, timeLabel.ifBlank { null })
                            .joinToString(" · "),
                        style = MaterialTheme.typography.bodySmall,
                        color = palette.textSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = badgeColor.copy(alpha = 0.14f),
                ) {
                    Text(
                        text = item.statusBadge,
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = badgeColor,
                        modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp),
                    )
                }
            }

            if (item.dayLabel != null || item.progressPercent in 1..99 || item.isRunning) {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    if (item.dayLabel != null) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text(
                                text = item.dayLabel,
                                style = MaterialTheme.typography.labelSmall,
                                color = palette.textSecondary,
                            )
                            Text(
                                text = "${item.progressPercent.coerceIn(0, 100)}%",
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.SemiBold,
                                color = badgeColor,
                            )
                        }
                    }
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(5.dp)
                            .clip(RoundedCornerShape(999.dp))
                            .background(palette.background.copy(alpha = 0.7f)),
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth((item.progressPercent / 100f).coerceIn(0f, 1f))
                                .height(5.dp)
                                .clip(RoundedCornerShape(999.dp))
                                .background(badgeColor),
                        )
                    }
                }
            }

            if (item.deliverables.isNotEmpty()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(palette.background.copy(alpha = 0.45f))
                        .clickable { deliverablesExpanded = !deliverablesExpanded }
                        .padding(horizontal = 12.dp, vertical = 10.dp)
                        .testTag("mission_deliverables_toggle_${item.id}"),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = "Daily Deliverables (${item.deliverables.size})",
                        style = MaterialTheme.typography.labelMedium,
                        color = palette.accentCyan,
                        fontWeight = FontWeight.Medium,
                    )
                    Icon(
                        imageVector = if (deliverablesExpanded) {
                            Icons.Rounded.ExpandLess
                        } else {
                            Icons.Rounded.ExpandMore
                        },
                        contentDescription = if (deliverablesExpanded) "Collapse deliverables" else "Expand deliverables",
                        tint = palette.accentCyan,
                        modifier = Modifier.size(18.dp),
                    )
                }

                AnimatedVisibility(
                    visible = deliverablesExpanded,
                    enter = expandVertically() + fadeIn(),
                    exit = shrinkVertically() + fadeOut(),
                ) {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        item.deliverables.sortedByDescending { it.day }.forEach { deliv ->
                            Surface(
                                shape = RoundedCornerShape(12.dp),
                                color = palette.background.copy(alpha = 0.55f),
                                border = BorderStroke(1.dp, palette.glassBorder),
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Column(
                                    modifier = Modifier.padding(12.dp),
                                    verticalArrangement = Arrangement.spacedBy(4.dp),
                                ) {
                                    Text(
                                        text = "Day ${deliv.day} — ${deliv.summary.ifBlank { "Deliverable Ready" }}",
                                        style = MaterialTheme.typography.labelMedium,
                                        fontWeight = FontWeight.SemiBold,
                                        color = palette.textPrimary,
                                    )
                                    if (deliv.deliverableContent.isNotBlank()) {
                                        Text(
                                            text = deliv.deliverableContent.take(600),
                                            style = MaterialTheme.typography.bodySmall,
                                            color = palette.textSecondary,
                                            lineHeight = 18.sp,
                                        )
                                    }
                                    if (deliv.nextDayPlan.isNotBlank()) {
                                        Text(
                                            text = "Next: ${deliv.nextDayPlan}",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = palette.accentCyan,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }

            if (!item.repoUrl.isNullOrBlank() || !item.buildUrl.isNullOrBlank()) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    if (!item.repoUrl.isNullOrBlank()) {
                        QuickLinkChip(
                            label = stringResource(R.string.mission_link_repo),
                            onClick = { onOpenUrl(item.repoUrl) },
                            tag = "mission_repo_link_${item.id}",
                        )
                    }
                    if (!item.buildUrl.isNullOrBlank()) {
                        QuickLinkChip(
                            label = stringResource(R.string.mission_link_build),
                            onClick = { onOpenUrl(item.buildUrl) },
                            tag = "mission_build_link_${item.id}",
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun QuickLinkChip(
    label: String,
    onClick: () -> Unit,
    tag: String,
) {
    val palette = JarvishHudColors
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = palette.accentSoft,
        border = BorderStroke(1.dp, palette.glassBorder),
        modifier = Modifier
            .heightIn(min = 48.dp)
            .clip(RoundedCornerShape(12.dp))
            .clickable(onClick = onClick)
            .testTag(tag),
    ) {
        Row(
            modifier = Modifier
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                color = palette.accentCyan,
                fontWeight = FontWeight.Medium,
            )
            Icon(
                imageVector = Icons.AutoMirrored.Rounded.OpenInNew,
                contentDescription = null,
                tint = palette.accentCyan,
                modifier = Modifier.size(14.dp),
            )
        }
    }
}

@Composable
private fun SystemStatusFooter(
    expanded: Boolean,
    permissions: DevicePermissionStatus,
    cloudServerEndpoint: String?,
    serverStatusMessage: String?,
    serverStatusOk: Boolean,
    isChecking: Boolean,
    onToggleExpand: () -> Unit,
    onRequestMicrophone: () -> Unit,
    onOpenOverlaySettings: () -> Unit,
    onOpenAccessibilitySettings: () -> Unit,
    onSyncServer: () -> Unit,
) {
    val palette = JarvishHudColors
    val readyCount = listOf(
        permissions.microphoneGranted,
        permissions.overlayGranted,
        permissions.accessibilityEnabled,
    ).count { it }

    Surface(
        color = palette.surfaceGlass,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .clickable(onClick = onToggleExpand)
                    .padding(horizontal = 20.dp, vertical = 12.dp)
                    .testTag("mission_footer_toggle"),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier.weight(1f),
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Dns,
                        contentDescription = null,
                        tint = if (readyCount == 3) palette.success else palette.accentCyan,
                        modifier = Modifier.size(18.dp),
                    )
                    Text(
                        text = stringResource(R.string.mission_footer_title),
                        style = MaterialTheme.typography.labelLarge,
                        color = palette.textPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = "$readyCount/3",
                        style = MaterialTheme.typography.labelSmall,
                        color = if (readyCount == 3) palette.success else palette.textSecondary,
                    )
                }
                Icon(
                    imageVector = if (expanded) Icons.Rounded.ExpandMore else Icons.Rounded.ExpandLess,
                    contentDescription = null,
                    tint = palette.textSecondary,
                )
            }

            AnimatedVisibility(
                visible = expanded,
                enter = expandVertically() + fadeIn(),
                exit = shrinkVertically() + fadeOut(),
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 20.dp, end = 20.dp, bottom = 14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    // Essential permission pills ONLY: Mic, Overlay, Accessibility
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        FooterPermBadge(
                            icon = Icons.Outlined.Mic,
                            label = stringResource(R.string.mission_footer_perm_mic),
                            granted = permissions.microphoneGranted,
                            onClick = onRequestMicrophone,
                            tag = "mission_perm_mic",
                            modifier = Modifier.weight(1f),
                        )
                        FooterPermBadge(
                            icon = Icons.Outlined.Layers,
                            label = stringResource(R.string.mission_footer_perm_overlay),
                            granted = permissions.overlayGranted,
                            onClick = onOpenOverlaySettings,
                            tag = "mission_perm_overlay",
                            modifier = Modifier.weight(1f),
                        )
                        FooterPermBadge(
                            icon = Icons.Outlined.AccessibilityNew,
                            label = stringResource(R.string.mission_footer_perm_accessibility),
                            granted = permissions.accessibilityEnabled,
                            onClick = onOpenAccessibilitySettings,
                            tag = "mission_perm_accessibility",
                            modifier = Modifier.weight(1f),
                        )
                    }

                    // Cloud Server URL read-only status row
                    val hasEndpoint = !cloudServerEndpoint.isNullOrBlank()
                    val serverOk = hasEndpoint && serverStatusOk
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = palette.background.copy(alpha = 0.65f),
                        border = BorderStroke(1.dp, palette.glassBorder),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Icon(
                                imageVector = if (serverOk) Icons.Outlined.CloudDone else Icons.Outlined.CloudOff,
                                contentDescription = null,
                                tint = when {
                                    serverOk -> palette.success
                                    hasEndpoint -> palette.accentCyan
                                    else -> palette.textSecondary
                                },
                                modifier = Modifier.size(18.dp),
                            )
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = stringResource(R.string.mission_footer_server_label) + " · " + when {
                                        !hasEndpoint -> stringResource(R.string.mission_footer_server_unset)
                                        serverOk -> stringResource(R.string.mission_footer_server_online)
                                        else -> stringResource(R.string.mission_footer_server_standby)
                                    },
                                    style = MaterialTheme.typography.labelMedium,
                                    color = palette.textPrimary,
                                )
                                val detail = serverStatusMessage?.takeIf { it.isNotBlank() }
                                    ?: cloudServerEndpoint
                                if (!detail.isNullOrBlank()) {
                                    Text(
                                        text = detail,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = palette.textSecondary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                            if (hasEndpoint) {
                                TextButton(
                                    onClick = onSyncServer,
                                    enabled = !isChecking,
                                    modifier = Modifier.testTag("mission_footer_sync_button"),
                                ) {
                                    Text(
                                        text = stringResource(R.string.mission_footer_check_btn),
                                        color = palette.accentCyan,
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

@Composable
private fun FooterPermBadge(
    icon: ImageVector,
    label: String,
    granted: Boolean,
    onClick: () -> Unit,
    tag: String,
    modifier: Modifier = Modifier,
) {
    val palette = JarvishHudColors
    val tint = if (granted) palette.success else palette.textSecondary
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = if (granted) palette.successSoft else palette.background.copy(alpha = 0.65f),
        border = BorderStroke(
            width = 1.dp,
            color = if (granted) palette.success.copy(alpha = 0.35f) else palette.glassBorder,
        ),
        modifier = modifier
            .heightIn(min = 48.dp)
            .clip(RoundedCornerShape(14.dp))
            .clickable(onClick = onClick)
            .testTag(tag),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center,
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = tint,
                modifier = Modifier.size(16.dp),
            )
            Spacer(modifier = Modifier.width(5.dp))
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                color = if (granted) palette.textPrimary else palette.textSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}
