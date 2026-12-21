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
import androidx.compose.foundation.layout.imePadding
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
import androidx.compose.material.icons.outlined.Build
import androidx.compose.material.icons.outlined.CameraAlt
import androidx.compose.material.icons.outlined.DarkMode
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Layers
import androidx.compose.material.icons.outlined.LightMode
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.LockOpen
import androidx.compose.material.icons.outlined.Mic
import androidx.compose.material.icons.outlined.NotificationsActive
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.RadioButtonUnchecked
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import com.example.LearnedSkill
import com.example.R
import com.example.automation.JarvishMacro
import com.example.data.local.VoiceLanguage
import com.example.ui.theme.JarvishHudColors
import com.example.util.DevicePermissionStatus

@Composable
fun SettingsOverlay(
    isHudDarkMode: Boolean,
    voiceLanguage: VoiceLanguage,
    autoListenLoop: Boolean,
    handsFreeWakeEnabled: Boolean,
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
    onSelectHudDarkMode: (Boolean) -> Unit,
    onSelectVoiceLanguage: (VoiceLanguage) -> Unit,
    onToggleAutoListen: (Boolean) -> Unit,
    onToggleHandsFreeWake: (Boolean) -> Unit,
    onPitchChange: (Float) -> Unit,
    onSpeedChange: (Float) -> Unit,
    onToggleSpeakInTextMode: (Boolean) -> Unit,
    onResetVoiceTuning: () -> Unit,
    onTestVoice: () -> Unit,
    onServerUrlChange: (String) -> Unit,
    onServerTokenChange: (String) -> Unit,
    onTestServerConnection: () -> Unit,
    windowsPcUrl: String = "",
    isTestingPcLink: Boolean = false,
    pcLinkStatusMessage: String? = null,
    pcLinkStatusOk: Boolean = false,
    onWindowsPcUrlChange: (String) -> Unit = {},
    onTestPcLink: () -> Unit = {},
    appFactoryUrl: String = "",
    factoryLastJobId: String? = null,
    factoryStatusMessage: String? = null,
    factoryStatusOk: Boolean = false,
    isCheckingFactory: Boolean = false,
    isPollingFactory: Boolean = false,
    onAppFactoryUrlChange: (String) -> Unit = {},
    onCheckFactoryStatus: () -> Unit = {},
    onToggleFactoryAutoPoll: () -> Unit = {},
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
    onOpenNotificationSettings: () -> Unit,
    onClearHistory: () -> Unit,
    onClose: () -> Unit,
    vaultUnlocked: Boolean = false,
    vaultLabels: List<String> = emptyList(),
    vaultStatusMessage: String? = null,
    onUnlockVault: (() -> Unit)? = null,
    onLockVault: (() -> Unit)? = null,
    onSaveVaultEntry: ((String, String) -> Boolean)? = null,
    onReadVaultEntry: ((String) -> String?)? = null,
    onDeleteVaultEntry: ((String) -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    BackHandler(onBack = onClose)
    var showClearDialog by remember { mutableStateOf(false) }
    val haptic = LocalHapticFeedback.current
    val palette = JarvishHudColors

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(palette.background)
            .statusBarsPadding()
            .navigationBarsPadding()
            .imePadding(),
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
                    tint = palette.textPrimary,
                )
            }
            Spacer(modifier = Modifier.width(4.dp))
            Text(
                text = stringResource(R.string.settings_title),
                style = MaterialTheme.typography.titleLarge,
                color = palette.textPrimary,
            )
        }

        Column(
            modifier = Modifier
                .weight(1f)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(20.dp),
        ) {
            // Dual-Theme Futuristic Display Mode Selector
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    text = stringResource(R.string.settings_theme_section),
                    style = MaterialTheme.typography.labelLarge,
                    color = palette.textSecondary,
                )
                ThemeOptionCard(
                    icon = Icons.Outlined.LightMode,
                    title = stringResource(R.string.settings_theme_pearl),
                    subtitle = stringResource(R.string.settings_theme_pearl_sub),
                    selected = !isHudDarkMode,
                    onClick = { onSelectHudDarkMode(false) },
                    tag = "settings_theme_pearl_card",
                )
                ThemeOptionCard(
                    icon = Icons.Outlined.DarkMode,
                    title = stringResource(R.string.settings_theme_obsidian),
                    subtitle = stringResource(R.string.settings_theme_obsidian_sub),
                    selected = isHudDarkMode,
                    onClick = { onSelectHudDarkMode(true) },
                    tag = "settings_theme_obsidian_card",
                )
            }

            // Voice Language (English / Hindi)
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    text = stringResource(R.string.settings_voice_section),
                    style = MaterialTheme.typography.labelLarge,
                    color = palette.textSecondary,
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
                handsFreeWakeEnabled = handsFreeWakeEnabled,
                voicePitch = voicePitch,
                voiceSpeed = voiceSpeed,
                speakInTextMode = speakInTextMode,
                onToggleAutoListen = onToggleAutoListen,
                onToggleHandsFreeWake = onToggleHandsFreeWake,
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
                permissions.notificationAccessEnabled,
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
                        color = palette.textSecondary,
                    )
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = if (activeCoreCount == 5) palette.successSoft else palette.accentSoft,
                    ) {
                        Text(
                            text = if (activeCoreCount == 5) {
                                stringResource(R.string.settings_permissions_all_ready)
                            } else {
                                stringResource(R.string.settings_permissions_progress, activeCoreCount, 5)
                            },
                            style = MaterialTheme.typography.labelSmall,
                            color = if (activeCoreCount == 5) palette.success else palette.accentCyan,
                            modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp),
                        )
                    }
                }

                Surface(
                    shape = RoundedCornerShape(20.dp),
                    color = palette.surfaceGlass,
                    border = BorderStroke(1.dp, palette.glassBorder),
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
                            color = palette.divider,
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
                            color = palette.divider,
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
                            color = palette.divider,
                            modifier = Modifier.padding(horizontal = 16.dp),
                        )
                        ChecklistPermissionRow(
                            icon = Icons.Outlined.NotificationsActive,
                            title = stringResource(R.string.perm_notif_access_title),
                            subtitle = stringResource(R.string.perm_notif_access_desc),
                            active = permissions.notificationAccessEnabled,
                            onClick = onOpenNotificationSettings,
                            tag = "settings_perm_notif_access",
                        )
                        HorizontalDivider(
                            color = palette.divider,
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

            // Companion Server & Windows PC Link
            RemoteServerSection(
                serverUrl = serverUrl,
                serverToken = serverToken,
                isTestingServer = isTestingServer,
                serverStatusMessage = serverStatusMessage,
                serverStatusOk = serverStatusOk,
                onServerUrlChange = onServerUrlChange,
                onServerTokenChange = onServerTokenChange,
                onTestConnection = onTestServerConnection,
                windowsPcUrl = windowsPcUrl,
                isTestingPcLink = isTestingPcLink,
                pcLinkStatusMessage = pcLinkStatusMessage,
                pcLinkStatusOk = pcLinkStatusOk,
                onWindowsPcUrlChange = onWindowsPcUrlChange,
                onTestPcLink = onTestPcLink,
            )

            // Autonomous App-Factory Configuration & Auto-Polling
            AppFactorySection(
                factoryUrl = appFactoryUrl,
                lastJobId = factoryLastJobId,
                statusMessage = factoryStatusMessage,
                statusOk = factoryStatusOk,
                isChecking = isCheckingFactory,
                isPolling = isPollingFactory,
                onFactoryUrlChange = onAppFactoryUrlChange,
                onCheckStatus = onCheckFactoryStatus,
                onToggleAutoPoll = onToggleFactoryAutoPoll,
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

            // Biometric-Gated Encrypted Security Vault
            if (onUnlockVault != null) {
                SecurityVaultSection(
                    unlocked = vaultUnlocked,
                    labels = vaultLabels,
                    statusMessage = vaultStatusMessage,
                    onUnlock = onUnlockVault,
                    onLock = { onLockVault?.invoke() },
                    onSaveEntry = { label, value -> onSaveVaultEntry?.invoke(label, value) ?: false },
                    onReadEntry = { label -> onReadVaultEntry?.invoke(label) },
                    onDeleteEntry = { label -> onDeleteVaultEntry?.invoke(label) },
                )
            }

            // Local Storage
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    text = stringResource(R.string.settings_storage_section),
                    style = MaterialTheme.typography.labelLarge,
                    color = palette.textSecondary,
                )
                Surface(
                    shape = RoundedCornerShape(18.dp),
                    color = palette.surfaceGlass,
                    border = BorderStroke(1.dp, palette.glassBorder),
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
                                .background(palette.dangerSoft),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.DeleteOutline,
                                contentDescription = null,
                                tint = palette.danger,
                                modifier = Modifier.size(20.dp),
                            )
                        }
                        Spacer(modifier = Modifier.width(14.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = stringResource(R.string.settings_clear_history),
                                style = MaterialTheme.typography.titleSmall,
                                color = if (conversationCount > 0) palette.danger else palette.textSecondary,
                            )
                            Spacer(modifier = Modifier.height(2.dp))
                            Text(
                                text = stringResource(R.string.settings_clear_history_desc),
                                style = MaterialTheme.typography.bodySmall,
                                color = palette.textSecondary,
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
            containerColor = palette.surfaceElevated,
            titleContentColor = palette.textPrimary,
            textContentColor = palette.textSecondary,
            title = { Text(stringResource(R.string.settings_clear_confirm_title)) },
            text = { Text(stringResource(R.string.settings_clear_confirm_body)) },
            dismissButton = {
                TextButton(onClick = { showClearDialog = false }) {
                    Text(stringResource(R.string.settings_cancel), color = palette.textSecondary)
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        showClearDialog = false
                        onClearHistory()
                    },
                ) {
                    Text(stringResource(R.string.settings_clear_action), color = palette.danger)
                }
            },
        )
    }
}

@Composable
private fun ThemeOptionCard(
    icon: ImageVector,
    title: String,
    subtitle: String,
    selected: Boolean,
    onClick: () -> Unit,
    tag: String,
) {
    val haptic = LocalHapticFeedback.current
    val palette = JarvishHudColors
    Surface(
        shape = RoundedCornerShape(18.dp),
        color = if (selected) palette.accentSoft else palette.surfaceGlass,
        border = BorderStroke(1.dp, if (selected) palette.glassBorderStrong else palette.glassBorder),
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
            Box(
                modifier = Modifier
                    .size(40.dp)
                    .clip(CircleShape)
                    .background(if (selected) palette.accentCyan.copy(alpha = 0.16f) else palette.background),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = if (selected) palette.accentCyan else palette.textSecondary,
                    modifier = Modifier.size(20.dp),
                )
            }
            Spacer(modifier = Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleSmall,
                    color = palette.textPrimary,
                )
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = palette.textSecondary,
                )
            }
            Icon(
                imageVector = if (selected) Icons.Rounded.CheckCircle else Icons.Rounded.RadioButtonUnchecked,
                contentDescription = null,
                tint = if (selected) palette.accentCyan else palette.textSecondary,
                modifier = Modifier.size(22.dp),
            )
        }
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
    val palette = JarvishHudColors
    Surface(
        shape = RoundedCornerShape(18.dp),
        color = if (selected) palette.accentSoft else palette.surfaceGlass,
        border = BorderStroke(1.dp, if (selected) palette.glassBorderStrong else palette.glassBorder),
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
                    color = palette.textPrimary,
                )
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = palette.textSecondary,
                )
            }
            Icon(
                imageVector = if (selected) Icons.Rounded.CheckCircle else Icons.Rounded.RadioButtonUnchecked,
                contentDescription = null,
                tint = if (selected) palette.accentCyan else palette.textSecondary,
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
    val palette = JarvishHudColors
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
                .background(if (active) palette.successSoft else palette.background),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = if (active) Icons.Rounded.CheckCircle else icon,
                contentDescription = null,
                tint = if (active) palette.success else palette.textSecondary,
                modifier = Modifier.size(20.dp),
            )
        }
        Spacer(modifier = Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall,
                color = palette.textPrimary,
            )
            Spacer(modifier = Modifier.height(2.dp))
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = palette.textSecondary,
            )
        }
        Spacer(modifier = Modifier.width(8.dp))
        Surface(
            shape = RoundedCornerShape(12.dp),
            color = if (active) palette.successSoft else palette.accentCyan,
        ) {
            Text(
                text = stringResource(if (active) R.string.status_active else R.string.status_enable),
                style = MaterialTheme.typography.labelSmall,
                color = if (active) palette.success else palette.background,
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
    val palette = JarvishHudColors
    Surface(
        shape = RoundedCornerShape(18.dp),
        color = palette.surfaceGlass,
        border = BorderStroke(1.dp, palette.glassBorder),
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
                    .background(if (granted) palette.successSoft else palette.background),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = if (granted) palette.success else palette.textSecondary,
                    modifier = Modifier.size(20.dp),
                )
            }
            Spacer(modifier = Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleSmall,
                    color = palette.textPrimary,
                )
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = palette.textSecondary,
                )
            }
            Spacer(modifier = Modifier.width(8.dp))
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = if (granted) palette.successSoft else palette.background,
            ) {
                Text(
                    text = actionLabel,
                    style = MaterialTheme.typography.labelSmall,
                    color = if (granted) palette.success else palette.accentCyan,
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                )
            }
        }
    }
}

@Composable
private fun SecurityVaultSection(
    unlocked: Boolean,
    labels: List<String>,
    statusMessage: String?,
    onUnlock: () -> Unit,
    onLock: () -> Unit,
    onSaveEntry: (String, String) -> Boolean,
    onReadEntry: (String) -> String?,
    onDeleteEntry: (String) -> Unit,
) {
    val palette = JarvishHudColors
    val haptic = LocalHapticFeedback.current
    var newLabel by remember { mutableStateOf("") }
    var newSecret by remember { mutableStateOf("") }
    var revealedValues by remember(unlocked, labels) { mutableStateOf<Map<String, String>>(emptyMap()) }

    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(
            text = stringResource(R.string.settings_vault_section),
            style = MaterialTheme.typography.labelLarge,
            color = palette.textSecondary,
        )
        Surface(
            shape = RoundedCornerShape(20.dp),
            color = palette.surfaceGlass,
            border = BorderStroke(1.dp, if (unlocked) palette.glassBorderStrong else palette.glassBorder),
            modifier = Modifier
                .fillMaxWidth()
                .testTag("settings_security_vault_card"),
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
                ) {
                    Box(
                        modifier = Modifier
                            .size(40.dp)
                            .clip(CircleShape)
                            .background(if (unlocked) palette.successSoft else palette.accentSoft),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = if (unlocked) Icons.Outlined.LockOpen else Icons.Outlined.Lock,
                            contentDescription = null,
                            tint = if (unlocked) palette.success else palette.accentCyan,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                    Spacer(modifier = Modifier.width(12.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = stringResource(
                                if (unlocked) R.string.settings_vault_unlocked else R.string.settings_vault_locked,
                                labels.size,
                            ),
                            style = MaterialTheme.typography.titleSmall,
                            color = palette.textPrimary,
                        )
                        Spacer(modifier = Modifier.height(2.dp))
                        Text(
                            text = stringResource(R.string.settings_vault_desc),
                            style = MaterialTheme.typography.bodySmall,
                            color = palette.textSecondary,
                        )
                    }
                }

                if (!statusMessage.isNullOrBlank()) {
                    Text(
                        text = statusMessage,
                        style = MaterialTheme.typography.bodySmall,
                        color = palette.accentCyan,
                    )
                }

                if (!unlocked) {
                    Button(
                        onClick = {
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            onUnlock()
                        },
                        colors = ButtonDefaults.buttonColors(
                            containerColor = palette.accentCyan,
                            contentColor = palette.background,
                        ),
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("settings_vault_unlock_button"),
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.LockOpen,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(stringResource(R.string.settings_vault_unlock_btn))
                    }
                } else {
                    OutlinedTextField(
                        value = newLabel,
                        onValueChange = { newLabel = it },
                        label = { Text(stringResource(R.string.settings_vault_label_hint)) },
                        singleLine = true,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("settings_vault_label_input"),
                    )
                    OutlinedTextField(
                        value = newSecret,
                        onValueChange = { newSecret = it },
                        label = { Text(stringResource(R.string.settings_vault_value_hint)) },
                        singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("settings_vault_value_input"),
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Button(
                            onClick = {
                                if (onSaveEntry(newLabel, newSecret)) {
                                    newLabel = ""
                                    newSecret = ""
                                }
                            },
                            enabled = newLabel.isNotBlank() && newSecret.isNotBlank(),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = palette.accentCyan,
                                contentColor = palette.background,
                            ),
                            shape = RoundedCornerShape(14.dp),
                            modifier = Modifier
                                .weight(1f)
                                .testTag("settings_vault_save_button"),
                        ) {
                            Text(stringResource(R.string.settings_vault_save_btn))
                        }
                        TextButton(
                            onClick = {
                                revealedValues = emptyMap()
                                onLock()
                            },
                            modifier = Modifier.testTag("settings_vault_lock_button"),
                        ) {
                            Text(
                                text = stringResource(R.string.settings_vault_lock_btn),
                                color = palette.textSecondary,
                            )
                        }
                    }

                    HorizontalDivider(color = palette.divider)

                    if (labels.isEmpty()) {
                        Text(
                            text = stringResource(R.string.settings_vault_empty),
                            style = MaterialTheme.typography.bodySmall,
                            color = palette.textSecondary,
                        )
                    } else {
                        labels.forEach { label ->
                            val revealed = revealedValues[label]
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = label,
                                        style = MaterialTheme.typography.titleSmall,
                                        color = palette.textPrimary,
                                    )
                                    Text(
                                        text = revealed ?: "••••••••",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = palette.textSecondary,
                                    )
                                }
                                IconButton(
                                    onClick = {
                                        revealedValues = if (revealed != null) {
                                            revealedValues - label
                                        } else {
                                            val value = onReadEntry(label)
                                            if (value != null) revealedValues + (label to value) else revealedValues
                                        }
                                    },
                                    modifier = Modifier.testTag("settings_vault_reveal_$label"),
                                ) {
                                    Icon(
                                        imageVector = if (revealed != null) {
                                            Icons.Outlined.VisibilityOff
                                        } else {
                                            Icons.Outlined.Visibility
                                        },
                                        contentDescription = stringResource(R.string.settings_vault_reveal_cd),
                                        tint = palette.accentCyan,
                                        modifier = Modifier.size(20.dp),
                                    )
                                }
                                IconButton(
                                    onClick = {
                                        revealedValues = revealedValues - label
                                        onDeleteEntry(label)
                                    },
                                    modifier = Modifier.testTag("settings_vault_delete_$label"),
                                ) {
                                    Icon(
                                        imageVector = Icons.Outlined.DeleteOutline,
                                        contentDescription = stringResource(R.string.settings_vault_delete_cd),
                                        tint = palette.danger,
                                        modifier = Modifier.size(20.dp),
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
private fun AppFactorySection(
    factoryUrl: String,
    lastJobId: String?,
    statusMessage: String?,
    statusOk: Boolean,
    isChecking: Boolean,
    isPolling: Boolean,
    onFactoryUrlChange: (String) -> Unit,
    onCheckStatus: () -> Unit,
    onToggleAutoPoll: () -> Unit,
) {
    val palette = JarvishHudColors
    val haptic = LocalHapticFeedback.current

    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(
            text = stringResource(R.string.settings_factory_section),
            style = MaterialTheme.typography.labelLarge,
            color = palette.textSecondary,
        )
        Surface(
            shape = RoundedCornerShape(20.dp),
            color = palette.surfaceGlass,
            border = BorderStroke(
                width = 1.dp,
                color = if (isPolling) palette.accentCyan else palette.glassBorder,
            ),
            modifier = Modifier
                .fillMaxWidth()
                .testTag("settings_app_factory_card"),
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
                ) {
                    Box(
                        modifier = Modifier
                            .size(40.dp)
                            .clip(CircleShape)
                            .background(if (isPolling) palette.successSoft else palette.accentSoft),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Build,
                            contentDescription = null,
                            tint = if (isPolling) palette.success else palette.accentCyan,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                    Spacer(modifier = Modifier.width(12.dp))
                    Text(
                        text = stringResource(R.string.settings_factory_desc),
                        style = MaterialTheme.typography.bodySmall,
                        color = palette.textSecondary,
                        modifier = Modifier.weight(1f),
                    )
                }

                OutlinedTextField(
                    value = factoryUrl,
                    onValueChange = onFactoryUrlChange,
                    label = { Text(stringResource(R.string.settings_factory_url_label)) },
                    placeholder = { Text(stringResource(R.string.settings_factory_url_hint)) },
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("settings_factory_url_input"),
                )

                if (!lastJobId.isNullOrBlank()) {
                    Text(
                        text = stringResource(R.string.settings_factory_last_job, lastJobId.take(12)),
                        style = MaterialTheme.typography.labelSmall,
                        color = palette.textSecondary,
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Button(
                        onClick = {
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            onCheckStatus()
                        },
                        enabled = !isChecking,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = palette.accentCyan,
                            contentColor = palette.background,
                        ),
                        modifier = Modifier
                            .weight(1f)
                            .testTag("settings_factory_check_button"),
                    ) {
                        Text(
                            text = stringResource(
                                if (isChecking) R.string.settings_factory_checking
                                else R.string.settings_factory_check_btn,
                            ),
                            maxLines = 1,
                        )
                    }
                    OutlinedButton(
                        onClick = {
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            onToggleAutoPoll()
                        },
                        border = BorderStroke(
                            1.dp,
                            if (isPolling) palette.danger else palette.glassBorderStrong,
                        ),
                        modifier = Modifier
                            .weight(1f)
                            .testTag("settings_factory_poll_button"),
                    ) {
                        Text(
                            text = stringResource(
                                if (isPolling) R.string.settings_factory_stop_poll_btn
                                else R.string.settings_factory_auto_poll_btn,
                            ),
                            color = if (isPolling) palette.danger else palette.textPrimary,
                            maxLines = 1,
                        )
                    }
                }

                if (!statusMessage.isNullOrBlank()) {
                    Text(
                        text = statusMessage,
                        style = MaterialTheme.typography.bodySmall,
                        color = if (statusOk) palette.success else palette.danger,
                    )
                }
            }
        }
    }
}


