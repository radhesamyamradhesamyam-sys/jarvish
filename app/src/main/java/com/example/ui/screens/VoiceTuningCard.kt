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
import com.example.ui.theme.JarvishActionBlue
import com.example.ui.theme.JarvishBackground
import com.example.ui.theme.JarvishBorderLight
import com.example.ui.theme.JarvishCyan
import com.example.ui.theme.JarvishCyanSoft
import com.example.ui.theme.JarvishSurfaceVariant
import com.example.ui.theme.JarvishTextPrimary
import com.example.ui.theme.JarvishTextSecondary
import java.util.Locale

@Composable
fun VoiceTuningSection(
    autoListenLoop: Boolean,
    voicePitch: Float,
    voiceSpeed: Float,
    speakInTextMode: Boolean,
    onToggleAutoListen: (Boolean) -> Unit,
    onPitchChange: (Float) -> Unit,
    onSpeedChange: (Float) -> Unit,
    onToggleSpeakInTextMode: (Boolean) -> Unit,
    onResetVoiceTuning: () -> Unit,
    onTestVoice: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val haptic = LocalHapticFeedback.current
    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text(
            text = stringResource(R.string.settings_tuning_section),
            style = MaterialTheme.typography.labelLarge,
            color = JarvishTextSecondary,
        )

        Surface(
            shape = RoundedCornerShape(20.dp),
            color = JarvishSurfaceVariant,
            border = BorderStroke(1.dp, JarvishBorderLight),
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
                    color = JarvishBorderLight,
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
                    color = JarvishBorderLight,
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
                    color = JarvishBorderLight,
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
                            tint = JarvishTextSecondary,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = stringResource(R.string.settings_reset_voice),
                            style = MaterialTheme.typography.labelLarge,
                            color = JarvishTextSecondary,
                        )
                    }

                    Button(
                        onClick = {
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            onTestVoice()
                        },
                        shape = RoundedCornerShape(14.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = JarvishActionBlue,
                            contentColor = JarvishBackground,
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
                .background(if (checked) JarvishCyanSoft else JarvishBackground),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = if (checked) JarvishActionBlue else JarvishTextSecondary,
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
        Switch(
            checked = checked,
            onCheckedChange = {
                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                onCheckedChange(it)
            },
            colors = SwitchDefaults.colors(
                checkedThumbColor = JarvishBackground,
                checkedTrackColor = JarvishActionBlue,
                uncheckedThumbColor = JarvishTextSecondary,
                uncheckedTrackColor = JarvishBackground,
                uncheckedBorderColor = JarvishBorderLight,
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
                color = JarvishTextPrimary,
            )
            Surface(
                shape = RoundedCornerShape(10.dp),
                color = JarvishCyanSoft,
            ) {
                Text(
                    text = String.format(Locale.US, "%.2fx", value),
                    style = MaterialTheme.typography.labelSmall,
                    color = JarvishActionBlue,
                    modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp),
                )
            }
        }
        Slider(
            value = value.coerceIn(valueRange.start, valueRange.endInclusive),
            onValueChange = onValueChange,
            valueRange = valueRange,
            colors = SliderDefaults.colors(
                thumbColor = JarvishActionBlue,
                activeTrackColor = JarvishCyan,
                inactiveTrackColor = JarvishBorderLight,
            ),
            modifier = Modifier
                .fillMaxWidth()
                .testTag(tag),
        )
    }
}
