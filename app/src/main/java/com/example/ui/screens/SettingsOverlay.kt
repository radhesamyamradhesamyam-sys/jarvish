package com.example.ui.screens

import androidx.activity.compose.BackHandler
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
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.outlined.AccessibilityNew
import androidx.compose.material.icons.outlined.BatteryChargingFull
import androidx.compose.material.icons.outlined.CameraAlt
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Layers
import androidx.compose.material.icons.outlined.Mic
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.RadioButtonUnchecked
import androidx.compose.material3.AlertDialog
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.example.LearnedSkill
import com.example.R
import com.example.automation.JarvishMacro
import com.example.data.local.VoiceLanguage
import com.example.ui.theme.JarvishActionBlue
import com.example.ui.theme.JarvishBackground
import com.example.ui.theme.JarvishBorderLight
import com.example.ui.theme.JarvishCyan
import com.example.ui.theme.JarvishCyanSoft
import com.example.ui.theme.JarvishEndRed
import com.example.ui.theme.JarvishEndRedSoft
import com.example.ui.theme.JarvishSuccessGreen
import com.example.ui.theme.JarvishSuccessGreenSoft
import com.example.ui.theme.JarvishSurfaceVariant
import com.example.ui.theme.JarvishTextPrimary
import com.example.ui.theme.JarvishTextSecondary
import com.example.util.DevicePermissionStatus

@Composable
fun SettingsOverlay(
    voiceLanguage: VoiceLanguage,
    autoListenLoop: Boolean,
    voicePitch: Float,
    voiceSpeed: Float,
    speakInTextMode: Boolean,
    permissions: DevicePermissionStatus,
    conversationCount: Int,
    serverUrl: String,
    serverToken: String,
    isTestingServer: Boolean,
    serverStatusMessage: String?,
    serverStatusOk: Boolean,
    learnedSkills: List<LearnedSkill>,
    macros: List<JarvishMacro>,
    onSelectVoiceLanguage: (VoiceLanguage) -> Unit,
    onToggleAutoListen: (Boolean) -> Unit,
    onPitchChange: (Float) -> Unit,
    onSpeedChange: (Float) -> Unit,
    onToggleSpeakInTextMode: (Boolean) -> Unit,
    onResetVoiceTuning: () -> Unit,
    onTestVoice: () -> Unit,
    onServerUrlChange: (String) -> Unit,
    onServerTokenChange: (String) -> Unit,
    onTestServerConnection: () -> Unit,
    onAddLearnedSkill: (String, String) -> Unit,
    onDeleteLearnedSkill: (String) -> Unit,
    onClearAllLearnedSkills: () -> Unit,
    onAddStartWorkPreset: () -> Unit,
    onAddGamingPreset: () -> Unit,
    onRunMacro: (JarvishMacro) -> Unit,
    onDeleteMacro: (String) -> Unit,
    onCreateStarterCode: () -> Unit,
    onRequestMicrophone: () -> Unit,
    onRequestCamera: () -> Unit,
    onOpenAccessibilitySettings: () -> Unit,
    onOpenOverlaySettings: () -> Unit,
    onOpenBatterySettings: () -> Unit,
    onClearHistory: () -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
) {
    BackHandler(onBack = onClose)
    var showClearDialog by remember { mutableStateOf(false) }
    val haptic = LocalHapticFeedback.current

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(JarvishBackground)
            .statusBarsPadding()
            .navigationBarsPadding(),
    ) {
        // Header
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
                    tint = JarvishTextPrimary,
                )
            }
            Spacer(modifier = Modifier.width(4.dp))
            Text(
                text = stringResource(R.string.settings_title),
                style = MaterialTheme.typography.titleLarge,
                color = JarvishTextPrimary,
            )
        }

        Column(
            modifier = Modifier
                .weight(1f)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(20.dp),
        ) {
            // Voice Language (English / Hindi)
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    text = stringResource(R.string.settings_voice_section),
                    style = MaterialTheme.typography.labelLarge,
                    color = JarvishTextSecondary,
                )
                LanguageOptionCard(
                    title = stringResource(R.string.settings_language_english),
                    subtitle = stringResource(R.string.settings_language_english_sub),
                    selected = voiceLanguage == VoiceLanguage.ENGLISH,
                    onClick = { onSelectVoiceLanguage(VoiceLanguage.ENGLISH) },
                    tag = "settings_lang_english",
                )
                LanguageOptionCard(
                    title = stringResource(R.string.settings_language_hindi),
                    subtitle = stringResource(R.string.settings_language_hindi_sub),
                    selected = voiceLanguage == VoiceLanguage.HINDI,
                    onClick = { onSelectVoiceLanguage(VoiceLanguage.HINDI) },
                    tag = "settings_lang_hindi",
                )
            }

            // Voice Tuning & Behavior (UshaSettingsManager)
            VoiceTuningSection(
                autoListenLoop = autoListenLoop,
                voicePitch = voicePitch,
                voiceSpeed = voiceSpeed,
                speakInTextMode = speakInTextMode,
                onToggleAutoListen = onToggleAutoListen,
                onPitchChange = onPitchChange,
                onSpeedChange = onSpeedChange,
                onToggleSpeakInTextMode = onToggleSpeakInTextMode,
                onResetVoiceTuning = onResetVoiceTuning,
                onTestVoice = onTestVoice,
            )

            // One-Tap System Permissions Checklist Card
            val activeCoreCount = listOf(
                permissions.microphoneGranted,
                permissions.overlayGranted,
                permissions.accessibilityEnabled,
                permissions.batteryOptimizationIgnored,
            ).count { it }

            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = stringResource(R.string.settings_system_permissions_title),
                        style = MaterialTheme.typography.labelLarge,
                        color = JarvishTextSecondary,
                    )
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = if (activeCoreCount == 4) JarvishSuccessGreenSoft else JarvishCyanSoft,
                    ) {
                        Text(
                            text = if (activeCoreCount == 4) {
                                stringResource(R.string.settings_permissions_all_ready)
                            } else {
                                stringResource(R.string.settings_permissions_progress, activeCoreCount, 4)
                            },
                            style = MaterialTheme.typography.labelSmall,
                            color = if (activeCoreCount == 4) JarvishSuccessGreen else JarvishActionBlue,
                            modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp),
                        )
                    }
                }

                Surface(
                    shape = RoundedCornerShape(20.dp),
                    color = JarvishSurfaceVariant,
                    border = BorderStroke(1.dp, JarvishBorderLight),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("settings_system_permissions_card"),
                ) {
                    Column(modifier = Modifier.fillMaxWidth()) {
                        ChecklistPermissionRow(
                            icon = Icons.Outlined.Mic,
                            title = stringResource(R.string.perm_microphone_title),
                            subtitle = stringResource(R.string.perm_mic_checklist_desc),
                            active = permissions.microphoneGranted,
                            onClick = onRequestMicrophone,
                            tag = "settings_perm_mic",
                        )
                        HorizontalDivider(
                            color = JarvishBorderLight,
                            modifier = Modifier.padding(horizontal = 16.dp),
                        )
                        ChecklistPermissionRow(
                            icon = Icons.Outlined.Layers,
                            title = stringResource(R.string.perm_orb_title),
                            subtitle = stringResource(R.string.perm_orb_desc),
                            active = permissions.overlayGranted,
                            onClick = onOpenOverlaySettings,
                            tag = "settings_perm_overlay",
                        )
                        HorizontalDivider(
                            color = JarvishBorderLight,
                            modifier = Modifier.padding(horizontal = 16.dp),
                        )
                        ChecklistPermissionRow(
                            icon = Icons.Outlined.AccessibilityNew,
                            title = stringResource(R.string.perm_screen_control_title),
                            subtitle = stringResource(R.string.perm_screen_control_desc),
                            active = permissions.accessibilityEnabled,
                            onClick = onOpenAccessibilitySettings,
                            tag = "settings_perm_accessibility",
                        )
                        HorizontalDivider(
                            color = JarvishBorderLight,
                            modifier = Modifier.padding(horizontal = 16.dp),
                        )
                        ChecklistPermissionRow(
                            icon = Icons.Outlined.BatteryChargingFull,
                            title = stringResource(R.string.perm_battery_title),
                            subtitle = stringResource(R.string.perm_battery_desc),
                            active = permissions.batteryOptimizationIgnored,
                            onClick = onOpenBatterySettings,
                            tag = "settings_perm_battery",
                        )
                    }
                }

                // Secondary Camera access row
                PermissionRowCard(
                    icon = Icons.Outlined.CameraAlt,
                    title = stringResource(R.string.perm_camera_title),
                    subtitle = stringResource(R.string.perm_camera_desc),
                    granted = permissions.cameraGranted,
                    actionLabel = stringResource(
                        if (permissions.cameraGranted) R.string.status_active else R.string.status_enable,
                    ),
                    onClick = onRequestCamera,
                    tag = "settings_perm_camera",
                )
            }

            // Companion Server (Video editing, diagnostics, n8n workflows)
            RemoteServerSection(
                serverUrl = serverUrl,
                serverToken = serverToken,
                isTestingServer = isTestingServer,
                serverStatusMessage = serverStatusMessage,
                serverStatusOk = serverStatusOk,
                onServerUrlChange = onServerUrlChange,
                onServerTokenChange = onServerTokenChange,
                onTestConnection = onTestServerConnection,
            )

            // Self-Learning Skills (UshaLearningAndServer)
            LearnedSkillsSection(
                skills = learnedSkills,
                onAddSkill = onAddLearnedSkill,
                onDeleteSkill = onDeleteLearnedSkill,
                onClearAllSkills = onClearAllLearnedSkills,
            )

            // Smart Workflow Macros & Build Workspace
            AutomationSection(
                macros = macros,
                onAddStartWorkPreset = onAddStartWorkPreset,
                onAddGamingPreset = onAddGamingPreset,
                onRunMacro = onRunMacro,
                onDeleteMacro = onDeleteMacro,
                onCreateStarterCode = onCreateStarterCode,
            )

            // Local Storage
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    text = stringResource(R.string.settings_storage_section),
                    style = MaterialTheme.typography.labelLarge,
                    color = JarvishTextSecondary,
                )
                Surface(
                    shape = RoundedCornerShape(18.dp),
                    color = JarvishSurfaceVariant,
                    border = BorderStroke(1.dp, JarvishBorderLight),
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(18.dp))
                        .clickable(enabled = conversationCount > 0) {
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            showClearDialog = true
                        }
                        .testTag("settings_clear_history_button"),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box(
                            modifier = Modifier
                                .size(40.dp)
                                .clip(CircleShape)
                                .background(JarvishEndRedSoft),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.DeleteOutline,
                                contentDescription = null,
                                tint = JarvishEndRed,
                                modifier = Modifier.size(20.dp),
                            )
                        }
                        Spacer(modifier = Modifier.width(14.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = stringResource(R.string.settings_clear_history),
                                style = MaterialTheme.typography.titleSmall,
                                color = if (conversationCount > 0) JarvishEndRed else JarvishTextSecondary,
                            )
                            Spacer(modifier = Modifier.height(2.dp))
                            Text(
                                text = stringResource(R.string.settings_clear_history_desc),
                                style = MaterialTheme.typography.bodySmall,
                                color = JarvishTextSecondary,
                            )
                        }
                    }
                }
            }
            Spacer(modifier = Modifier.height(16.dp))
        }
    }

    if (showClearDialog) {
        AlertDialog(
            onDismissRequest = { showClearDialog = false },
            containerColor = JarvishBackground,
            title = { Text(stringResource(R.string.settings_clear_confirm_title)) },
            text = { Text(stringResource(R.string.settings_clear_confirm_body)) },
            dismissButton = {
                TextButton(onClick = { showClearDialog = false }) {
                    Text(stringResource(R.string.settings_cancel), color = JarvishTextSecondary)
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        showClearDialog = false
                        onClearHistory()
                    },
                ) {
                    Text(stringResource(R.string.settings_clear_action), color = JarvishEndRed)
                }
            },
        )
    }
}

@Composable
private fun LanguageOptionCard(
    title: String,
    subtitle: String,
    selected: Boolean,
    onClick: () -> Unit,
    tag: String,
) {
    val haptic = LocalHapticFeedback.current
    Surface(
        shape = RoundedCornerShape(18.dp),
        color = if (selected) JarvishCyanSoft.copy(alpha = 0.7f) else JarvishSurfaceVariant,
        border = BorderStroke(1.dp, if (selected) JarvishCyan.copy(alpha = 0.6f) else JarvishBorderLight),
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(18.dp))
            .clickable {
                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                onClick()
            }
            .testTag(tag),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleSmall,
                    color = JarvishTextPrimary,
                )
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = JarvishTextSecondary,
                )
            }
            Icon(
                imageVector = if (selected) Icons.Rounded.CheckCircle else Icons.Rounded.RadioButtonUnchecked,
                contentDescription = null,
                tint = if (selected) JarvishActionBlue else JarvishTextSecondary,
                modifier = Modifier.size(22.dp),
            )
        }
    }
}

@Composable
private fun ChecklistPermissionRow(
    icon: ImageVector,
    title: String,
    subtitle: String,
    active: Boolean,
    onClick: () -> Unit,
    tag: String,
) {
    val haptic = LocalHapticFeedback.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable {
                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                onClick()
            }
            .padding(horizontal = 14.dp, vertical = 14.dp)
            .testTag(tag),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .size(40.dp)
                .clip(CircleShape)
                .background(if (active) JarvishSuccessGreenSoft else JarvishBackground),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = if (active) Icons.Rounded.CheckCircle else icon,
                contentDescription = null,
                tint = if (active) JarvishSuccessGreen else JarvishTextSecondary,
                modifier = Modifier.size(20.dp),
            )
        }
        Spacer(modifier = Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall,
                color = JarvishTextPrimary,
            )
            Spacer(modifier = Modifier.height(2.dp))
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = JarvishTextSecondary,
            )
        }
        Spacer(modifier = Modifier.width(8.dp))
        Surface(
            shape = RoundedCornerShape(12.dp),
            color = if (active) JarvishSuccessGreenSoft else JarvishActionBlue,
        ) {
            Text(
                text = stringResource(if (active) R.string.status_active else R.string.status_enable),
                style = MaterialTheme.typography.labelSmall,
                color = if (active) JarvishSuccessGreen else JarvishBackground,
                modifier = Modifier.padding(horizontal = 11.dp, vertical = 6.dp),
            )
        }
    }
}

@Composable
private fun PermissionRowCard(
    icon: ImageVector,
    title: String,
    subtitle: String,
    granted: Boolean,
    actionLabel: String,
    onClick: () -> Unit,
    tag: String,
) {
    val haptic = LocalHapticFeedback.current
    Surface(
        shape = RoundedCornerShape(18.dp),
        color = JarvishSurfaceVariant,
        border = BorderStroke(1.dp, JarvishBorderLight),
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(18.dp))
            .clickable {
                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                onClick()
            }
            .testTag(tag),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .size(40.dp)
                    .clip(CircleShape)
                    .background(if (granted) JarvishSuccessGreenSoft else JarvishBackground),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = if (granted) JarvishSuccessGreen else JarvishTextSecondary,
                    modifier = Modifier.size(20.dp),
                )
            }
            Spacer(modifier = Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleSmall,
                    color = JarvishTextPrimary,
                )
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = JarvishTextSecondary,
                )
            }
            Spacer(modifier = Modifier.width(8.dp))
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = if (granted) JarvishSuccessGreenSoft else JarvishBackground,
            ) {
                Text(
                    text = actionLabel,
                    style = MaterialTheme.typography.labelSmall,
                    color = if (granted) JarvishSuccessGreen else JarvishActionBlue,
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                )
            }
        }
    }
}
