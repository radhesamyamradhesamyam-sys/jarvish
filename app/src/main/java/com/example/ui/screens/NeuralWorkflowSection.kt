package com.example.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material.icons.outlined.Hub
import androidx.compose.material.icons.outlined.Psychology
import androidx.compose.material.icons.outlined.Webhook
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.RestartAlt
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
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
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.neural.JarvishN8nWorkflowEngine
import com.example.neural.JarvishNeuralMesh
import com.example.neural.N8nNodeStatus
import com.example.neural.N8nWorkflow
import com.example.neural.NeuralPulseEvent
import com.example.neural.NeuronState
import com.example.ui.theme.JarvishHudColors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Displays the live 8-neuron adaptive routing mesh, on-device n8n-style node workflows
 * with 1-tap Run buttons, and an optional external n8n Webhook URL connector.
 */
@Composable
fun NeuralWorkflowSection(
    neuralMesh: JarvishNeuralMesh,
    n8nEngine: JarvishN8nWorkflowEngine,
    modifier: Modifier = Modifier,
) {
    val neurons by neuralMesh.neurons.collectAsStateWithLifecycle()
    val recentPulses by neuralMesh.recentPulses.collectAsStateWithLifecycle()
    val workflows by n8nEngine.workflows.collectAsStateWithLifecycle()
    val savedWebhookUrl by n8nEngine.webhookUrl.collectAsStateWithLifecycle()

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        NeuralMeshCard(
            neurons = neurons,
            recentPulses = recentPulses,
            onReset = { neuralMesh.resetWeights() },
        )

        N8nWorkflowsCard(
            workflows = workflows,
            onRunWorkflow = { wfId -> n8nEngine.runWorkflowAsync(wfId) },
        )

        ExternalN8nWebhookCard(
            savedUrl = savedWebhookUrl,
            onSaveUrl = { n8nEngine.saveWebhookUrl(it) },
            onTestWebhook = {
                withContext(Dispatchers.IO) {
                    n8nEngine.triggerWebhook("jarvish_test")
                }
            },
        )
    }
}

@Composable
private fun NeuralMeshCard(
    neurons: List<NeuronState>,
    recentPulses: List<NeuralPulseEvent>,
    onReset: () -> Unit,
) {
    val palette = JarvishHudColors
    val haptic = LocalHapticFeedback.current
    val totalSignals = remember(neurons) { neurons.sumOf { it.successCount + it.failCount } }

    Surface(
        shape = RoundedCornerShape(20.dp),
        color = palette.surfaceGlass,
        border = BorderStroke(1.dp, palette.glassBorder),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("neural_mesh_card"),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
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
                            imageVector = Icons.Outlined.Psychology,
                            contentDescription = null,
                            tint = palette.accentCyan,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                    Column {
                        Text(
                            text = "Neural Decision Mesh",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = palette.textPrimary,
                        )
                        Text(
                            text = "${neurons.size} adaptive neurons · $totalSignals signals learned",
                            style = MaterialTheme.typography.labelSmall,
                            color = palette.textSecondary,
                        )
                    }
                }

                TextButton(
                    onClick = {
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        onReset()
                    },
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("neural_mesh_reset_button"),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.RestartAlt,
                        contentDescription = "Reset neuron weights",
                        tint = palette.textSecondary,
                        modifier = Modifier.size(16.dp),
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                    Text(
                        text = "Reset",
                        style = MaterialTheme.typography.labelSmall,
                        color = palette.textSecondary,
                    )
                }
            }

            // Two-column compact neuron grid
            val rows = remember(neurons) { neurons.chunked(2) }
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                rows.forEach { pair ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        pair.forEach { neuron ->
                            NeuronCell(
                                state = neuron,
                                modifier = Modifier.weight(1f),
                            )
                        }
                        if (pair.size == 1) {
                            Spacer(modifier = Modifier.weight(1f))
                        }
                    }
                }
            }

            if (recentPulses.isNotEmpty()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    recentPulses.take(4).forEach { pulse ->
                        val chipColor = if (pulse.success) palette.success else palette.danger
                        Surface(
                            shape = RoundedCornerShape(999.dp),
                            color = chipColor.copy(alpha = 0.12f),
                            border = BorderStroke(0.75.dp, chipColor.copy(alpha = 0.45f)),
                        ) {
                            Text(
                                text = buildString {
                                    append(pulse.neuron.displayName)
                                    append(" · ")
                                    append(if (pulse.success) "ok" else "err")
                                    if (pulse.latencyMs > 0L) append(" ${pulse.latencyMs}ms")
                                },
                                style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp),
                                fontWeight = FontWeight.Medium,
                                color = chipColor,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun NeuronCell(
    state: NeuronState,
    modifier: Modifier = Modifier,
) {
    val palette = JarvishHudColors
    val weightPct = (state.weight * 100f).toInt().coerceIn(0, 100)
    val animatedFill by animateFloatAsState(
        targetValue = state.weight.coerceIn(0.05f, 1f),
        animationSpec = tween(durationMillis = 450, easing = FastOutSlowInEasing),
        label = "neuron_fill_${state.id.name}",
    )
    val barColor = when {
        state.weight >= 0.75f -> palette.accentCyan
        state.weight >= 0.50f -> palette.success
        else -> palette.danger
    }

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
            verticalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = state.id.displayName,
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = palette.textPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Spacer(modifier = Modifier.width(4.dp))
                Text(
                    text = "$weightPct%",
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.Bold,
                    color = barColor,
                )
            }
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(5.dp)
                    .clip(RoundedCornerShape(999.dp))
                    .background(palette.divider),
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth(animatedFill)
                        .height(5.dp)
                        .clip(RoundedCornerShape(999.dp))
                        .background(barColor),
                )
            }
            Text(
                text = "${state.successCount} ok · ${state.failCount} err",
                style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp),
                color = palette.textSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun N8nWorkflowsCard(
    workflows: List<N8nWorkflow>,
    onRunWorkflow: (String) -> Unit,
) {
    val palette = JarvishHudColors
    val haptic = LocalHapticFeedback.current

    Surface(
        shape = RoundedCornerShape(20.dp),
        color = palette.surfaceGlass,
        border = BorderStroke(1.dp, palette.glassBorder),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("n8n_workflows_card"),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(36.dp)
                        .clip(CircleShape)
                        .background(palette.accentSoft),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Hub,
                        contentDescription = null,
                        tint = palette.accentCyan,
                        modifier = Modifier.size(20.dp),
                    )
                }
                Column {
                    Text(
                        text = "n8n Node Workflows",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = palette.textPrimary,
                    )
                    Text(
                        text = "${workflows.size} pipelines ready · tap Play or say trigger phrase",
                        style = MaterialTheme.typography.labelSmall,
                        color = palette.textSecondary,
                    )
                }
            }

            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                workflows.forEach { wf ->
                    N8nWorkflowItemRow(
                        workflow = wf,
                        onRun = {
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            onRunWorkflow(wf.id)
                        },
                    )
                }
            }
        }
    }
}

@Composable
private fun N8nWorkflowItemRow(
    workflow: N8nWorkflow,
    onRun: () -> Unit,
) {
    val palette = JarvishHudColors
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = palette.background.copy(alpha = 0.55f),
        border = BorderStroke(
            width = 1.dp,
            color = if (workflow.isRunning) palette.accentCyan.copy(alpha = 0.6f) else palette.glassBorder,
        ),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 12.dp, top = 8.dp, bottom = 10.dp, end = 4.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = workflow.name,
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold,
                        color = palette.textPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (workflow.description.isNotBlank()) {
                        Text(
                            text = workflow.description,
                            style = MaterialTheme.typography.bodySmall,
                            color = palette.textSecondary,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    if (workflow.triggerKeyword.isNotBlank()) {
                        Spacer(modifier = Modifier.height(3.dp))
                        Surface(
                            shape = RoundedCornerShape(6.dp),
                            color = palette.accentSoft,
                        ) {
                            Text(
                                text = "Voice: \"${workflow.triggerKeyword}\"",
                                style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp),
                                color = palette.accentCyan,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                            )
                        }
                    }
                }
                IconButton(
                    onClick = onRun,
                    enabled = !workflow.isRunning,
                    modifier = Modifier.testTag("n8n_run_${workflow.id}"),
                ) {
                    if (workflow.isRunning) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(18.dp),
                            strokeWidth = 2.dp,
                            color = palette.accentCyan,
                        )
                    } else {
                        Icon(
                            imageVector = Icons.Rounded.PlayArrow,
                            contentDescription = "Run ${workflow.name}",
                            tint = palette.accentCyan,
                            modifier = Modifier.size(24.dp),
                        )
                    }
                }
            }

            // Connected node-chain pills
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(end = 8.dp)
                    .horizontalScroll(rememberScrollState()),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                workflow.nodes.forEachIndexed { index, node ->
                    val nodeColor = when (node.status) {
                        N8nNodeStatus.RUNNING -> palette.accentCyan
                        N8nNodeStatus.DONE -> palette.success
                        N8nNodeStatus.FAILED -> palette.danger
                        N8nNodeStatus.IDLE -> palette.textSecondary
                    }
                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = nodeColor.copy(alpha = if (node.status == N8nNodeStatus.IDLE) 0.10f else 0.18f),
                        border = BorderStroke(
                            width = 0.75.dp,
                            color = nodeColor.copy(alpha = if (node.status == N8nNodeStatus.IDLE) 0.25f else 0.65f),
                        ),
                    ) {
                        Text(
                            text = node.type.badge,
                            style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp),
                            fontWeight = FontWeight.Medium,
                            color = nodeColor,
                            modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp),
                        )
                    }
                    if (index < workflow.nodes.lastIndex) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.ArrowForward,
                            contentDescription = null,
                            tint = palette.textSecondary.copy(alpha = 0.6f),
                            modifier = Modifier.size(12.dp),
                        )
                    }
                }
            }

            if (workflow.lastRunSummary.isNotBlank()) {
                Text(
                    text = workflow.lastRunSummary,
                    style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp),
                    color = palette.textSecondary,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(end = 8.dp),
                )
            }
        }
    }
}

@Composable
private fun ExternalN8nWebhookCard(
    savedUrl: String,
    onSaveUrl: (String) -> Boolean,
    onTestWebhook: suspend () -> com.example.neural.WebhookResult,
) {
    val palette = JarvishHudColors
    val scope = rememberCoroutineScope()
    val haptic = LocalHapticFeedback.current

    var expanded by remember { mutableStateOf(false) }
    var draftUrl by remember(savedUrl) { mutableStateOf(savedUrl) }
    var isTesting by remember { mutableStateOf(false) }
    var feedbackMessage by remember { mutableStateOf<String?>(null) }
    var feedbackOk by remember { mutableStateOf(true) }

    Surface(
        shape = RoundedCornerShape(20.dp),
        color = palette.surfaceGlass,
        border = BorderStroke(1.dp, palette.glassBorder),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("n8n_webhook_card"),
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 52.dp)
                    .clickable {
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        expanded = !expanded
                    }
                    .padding(horizontal = 16.dp, vertical = 12.dp)
                    .testTag("n8n_webhook_toggle"),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier.weight(1f),
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Webhook,
                        contentDescription = null,
                        tint = if (savedUrl.isNotBlank()) palette.success else palette.accentCyan,
                        modifier = Modifier.size(20.dp),
                    )
                    Column {
                        Text(
                            text = "External n8n Webhook (Optional)",
                            style = MaterialTheme.typography.labelLarge,
                            color = palette.textPrimary,
                        )
                        Text(
                            text = if (savedUrl.isNotBlank()) "Connected · tap to edit" else "Local mode · add your n8n URL",
                            style = MaterialTheme.typography.labelSmall,
                            color = if (savedUrl.isNotBlank()) palette.success else palette.textSecondary,
                        )
                    }
                }
                Icon(
                    imageVector = if (expanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                    contentDescription = if (expanded) "Collapse webhook settings" else "Expand webhook settings",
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
                        .padding(start = 16.dp, end = 16.dp, bottom = 16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    OutlinedTextField(
                        value = draftUrl,
                        onValueChange = { draftUrl = it },
                        label = { Text("n8n Webhook URL") },
                        placeholder = { Text("https://your-n8n/webhook/jarvish") },
                        singleLine = true,
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = palette.accentCyan,
                            unfocusedBorderColor = palette.glassBorder,
                            focusedTextColor = palette.textPrimary,
                            unfocusedTextColor = palette.textPrimary,
                            focusedLabelColor = palette.accentCyan,
                            unfocusedLabelColor = palette.textSecondary,
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("n8n_webhook_input"),
                    )

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Button(
                            onClick = {
                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                val ok = onSaveUrl(draftUrl)
                                feedbackOk = ok
                                feedbackMessage = if (ok) {
                                    if (draftUrl.trim().isEmpty()) "Webhook cleared (local mode)" else "Webhook URL saved"
                                } else {
                                    "Enter a valid http:// or https:// URL"
                                }
                            },
                            colors = ButtonDefaults.buttonColors(
                                containerColor = palette.accentCyan,
                                contentColor = palette.background,
                            ),
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 48.dp)
                                .testTag("n8n_webhook_save_button"),
                        ) {
                            Text("Save")
                        }

                        OutlinedButton(
                            onClick = {
                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                if (isTesting) return@OutlinedButton
                                isTesting = true
                                feedbackMessage = null
                                scope.launch {
                                    val result = onTestWebhook()
                                    isTesting = false
                                    feedbackOk = result.success
                                    feedbackMessage = result.message
                                }
                            },
                            border = BorderStroke(1.dp, palette.accentCyan.copy(alpha = 0.6f)),
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 48.dp)
                                .testTag("n8n_webhook_test_button"),
                        ) {
                            if (isTesting) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(16.dp),
                                    strokeWidth = 2.dp,
                                    color = palette.accentCyan,
                                )
                            } else {
                                Text("Test", color = palette.accentCyan)
                            }
                        }
                    }

                    if (!feedbackMessage.isNullOrBlank()) {
                        Text(
                            text = feedbackMessage.orEmpty(),
                            style = MaterialTheme.typography.labelSmall,
                            color = if (feedbackOk) palette.success else palette.danger,
                        )
                    }
                }
            }
        }
    }
}
