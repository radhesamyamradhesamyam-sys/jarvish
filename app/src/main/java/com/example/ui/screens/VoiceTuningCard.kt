package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.outlined.GraphicEq
import androidx.compose.material.icons.outlined.Hearing
import androidx.compose.material.icons.outlined.Loop
import androidx.compose.material.icons.rounded.RestartAlt
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.UshaSettingsManager
import com.example.ui.theme.JarvishHudColors
import java.util.Locale

@Composable
fun VoiceTuningSection(
    autoListenLoop: Boolean,
    handsFreeWakeEnabled: Boolean,
    voicePitch: Float,
    voiceSpeed: Float,
    speakInTextMode: Boolean,
    onToggleAutoListen: (Boolean) -> Unit,
    onToggleHandsFreeWake: (Boolean) -> Unit,
    onPitchChange: (Float) -> Unit,
    onSpeedChange: (Float) -> Unit,
    onToggleSpeakInTextMode: (Boolean) -> Unit,
    onResetVoiceTuning: () -> Unit,
    onTestVoice: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val haptic = LocalHapticFeedback.current
    val palette = JarvishHudColors
    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text(
            text = stringResource(R.string.settings_tuning_section),
            style = MaterialTheme.typography.labelLarge,
            color = palette.textSecondary,
        )

        Surface(
            shape = RoundedCornerShape(20.dp),
            color = palette.surfaceGlass,
            border = BorderStroke(1.dp, palette.glassBorder),
            modifier = Modifier
                .fillMaxWidth()
                .testTag("settings_voice_tuning_card"),
        ) {
            Column(modifier = Modifier.fillMaxWidth()) {
                TuningSwitchRow(
                    icon = Icons.Outlined.Loop,
                    title = stringResource(R.string.settings_auto_listen_title),
                    subtitle = stringResource(R.string.settings_auto_listen_desc),
                    checked = autoListenLoop,
                    onCheckedChange = onToggleAutoListen,
                    tag = "settings_switch_auto_listen",
                )

                HorizontalDivider(
                    color = palette.divider,
                    modifier = Modifier.padding(horizontal = 16.dp),
                )

                TuningSwitchRow(
                    icon = Icons.Outlined.Hearing,
                    title = stringResource(R.string.settings_hands_free_wake_title),
                    subtitle = stringResource(R.string.settings_hands_free_wake_desc),
                    checked = handsFreeWakeEnabled,
                    onCheckedChange = onToggleHandsFreeWake,
                    tag = "settings_switch_hands_free_wake",
                )

                HorizontalDivider(
                    color = palette.divider,
                    modifier = Modifier.padding(horizontal = 16.dp),
                )

                TuningSwitchRow(
                    icon = Icons.Outlined.GraphicEq,
                    title = stringResource(R.string.settings_speak_text_title),
                    subtitle = stringResource(R.string.settings_speak_text_desc),
                    checked = speakInTextMode,
                    onCheckedChange = onToggleSpeakInTextMode,
                    tag = "settings_switch_speak_text",
                )

                HorizontalDivider(
                    color = palette.divider,
                    modifier = Modifier.padding(horizontal = 16.dp),
                )

                TuningSliderRow(
                    label = stringResource(R.string.settings_pitch_label),
                    value = voicePitch,
                    valueRange = UshaSettingsManager.MIN_PITCH..UshaSettingsManager.MAX_PITCH,
                    onValueChange = onPitchChange,
                    tag = "settings_slider_pitch",
                )

                TuningSliderRow(
                    label = stringResource(R.string.settings_speed_label),
                    value = voiceSpeed,
                    valueRange = UshaSettingsManager.MIN_SPEED..UshaSettingsManager.MAX_SPEED,
                    onValueChange = onSpeedChange,
                    tag = "settings_slider_speed",
                )

                HorizontalDivider(
                    color = palette.divider,
                    modifier = Modifier.padding(horizontal = 16.dp),
                )

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp, vertical = 12.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    TextButton(
                        onClick = {
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            onResetVoiceTuning()
                        },
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .testTag("settings_reset_voice_button"),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.RestartAlt,
                            contentDescription = null,
                            tint = palette.textSecondary,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = stringResource(R.string.settings_reset_voice),
                            style = MaterialTheme.typography.labelLarge,
                            color = palette.textSecondary,
                        )
                    }

                    Button(
                        onClick = {
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            onTestVoice()
                        },
                        shape = RoundedCornerShape(14.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = palette.accentCyan,
                            contentColor = palette.background,
                        ),
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .testTag("settings_test_voice_button"),
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.VolumeUp,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = stringResource(R.string.settings_test_voice),
                            style = MaterialTheme.typography.labelLarge,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun TuningSwitchRow(
    icon: ImageVector,
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    tag: String,
) {
    val haptic = LocalHapticFeedback.current
    val palette = JarvishHudColors
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable {
                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                onCheckedChange(!checked)
            }
            .padding(horizontal = 14.dp, vertical = 12.dp)
            .testTag(tag),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .size(40.dp)
                .clip(CircleShape)
                .background(if (checked) palette.accentSoft else palette.background),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = if (checked) palette.accentCyan else palette.textSecondary,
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
        Switch(
            checked = checked,
            onCheckedChange = {
                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                onCheckedChange(it)
            },
            colors = SwitchDefaults.colors(
                checkedThumbColor = palette.background,
                checkedTrackColor = palette.accentCyan,
                uncheckedThumbColor = palette.textSecondary,
                uncheckedTrackColor = palette.background,
                uncheckedBorderColor = palette.glassBorder,
            ),
        )
    }
}

@Composable
private fun TuningSliderRow(
    label: String,
    value: Float,
    valueRange: ClosedFloatingPointRange<Float>,
    onValueChange: (Float) -> Unit,
    tag: String,
) {
    val palette = JarvishHudColors
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 10.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.titleSmall,
                color = palette.textPrimary,
            )
            Surface(
                shape = RoundedCornerShape(10.dp),
                color = palette.accentSoft,
            ) {
                Text(
                    text = String.format(Locale.US, "%.2fx", value),
                    style = MaterialTheme.typography.labelSmall,
                    color = palette.accentCyan,
                    modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp),
                )
            }
        }
        Slider(
            value = value.coerceIn(valueRange.start, valueRange.endInclusive),
            onValueChange = onValueChange,
            valueRange = valueRange,
            colors = SliderDefaults.colors(
                thumbColor = palette.accentCyan,
                activeTrackColor = palette.accentCyan,
                inactiveTrackColor = palette.divider,
            ),
            modifier = Modifier
                .fillMaxWidth()
                .testTag(tag),
        )
    }
}
