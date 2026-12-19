package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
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
import androidx.compose.material.icons.outlined.Bolt
import androidx.compose.material.icons.outlined.Code
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.automation.JarvishMacro
import com.example.ui.theme.JarvishActionBlue
import com.example.ui.theme.JarvishBackground
import com.example.ui.theme.JarvishBorderLight
import com.example.ui.theme.JarvishCyan
import com.example.ui.theme.JarvishCyanSoft
import com.example.ui.theme.JarvishEndRed
import com.example.ui.theme.JarvishSurfaceVariant
import com.example.ui.theme.JarvishTextPrimary
import com.example.ui.theme.JarvishTextSecondary

@Composable
fun AutomationSection(
    macros: List<JarvishMacro>,
    onAddStartWorkPreset: () -> Unit,
    onAddGamingPreset: () -> Unit,
    onRunMacro: (JarvishMacro) -> Unit,
    onDeleteMacro: (String) -> Unit,
    onCreateStarterCode: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val haptic = LocalHapticFeedback.current

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text(
            text = stringResource(R.string.settings_macros_section),
            style = MaterialTheme.typography.labelLarge,
            color = JarvishTextSecondary,
        )

        Surface(
            shape = RoundedCornerShape(20.dp),
            color = JarvishSurfaceVariant,
            border = BorderStroke(1.dp, JarvishBorderLight),
            modifier = Modifier
                .fillMaxWidth()
                .testTag("settings_automation_card"),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(
                    text = stringResource(R.string.settings_macros_desc),
                    style = MaterialTheme.typography.bodySmall,
                    color = JarvishTextSecondary,
                )

                // Quick 1-tap preset macro buttons
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    OutlinedButton(
                        onClick = {
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            onAddStartWorkPreset()
                        },
                        shape = RoundedCornerShape(14.dp),
                        border = BorderStroke(1.dp, JarvishCyan.copy(alpha = 0.6f)),
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp)
                            .testTag("macro_preset_start_work"),
                    ) {
                        Text(
                            text = stringResource(R.string.settings_macros_preset_work),
                            color = JarvishActionBlue,
                            style = MaterialTheme.typography.labelLarge,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }

                    OutlinedButton(
                        onClick = {
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            onAddGamingPreset()
                        },
                        shape = RoundedCornerShape(14.dp),
                        border = BorderStroke(1.dp, JarvishCyan.copy(alpha = 0.6f)),
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp)
                            .testTag("macro_preset_gaming"),
                    ) {
                        Text(
                            text = stringResource(R.string.settings_macros_preset_gaming),
                            color = JarvishActionBlue,
                            style = MaterialTheme.typography.labelLarge,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }

                // Quick Code & Build Workspace action
                Button(
                    onClick = {
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        onCreateStarterCode()
                    },
                    shape = RoundedCornerShape(14.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = JarvishActionBlue,
                        contentColor = JarvishBackground,
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .testTag("workspace_create_starter_button"),
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Code,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(stringResource(R.string.settings_workspace_create_btn))
                }

                if (macros.isEmpty()) {
                    Text(
                        text = stringResource(R.string.settings_macros_empty),
                        style = MaterialTheme.typography.bodySmall,
                        color = JarvishTextSecondary,
                    )
                } else {
                    HorizontalDivider(color = JarvishBorderLight)
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        macros.forEach { macro ->
                            Surface(
                                shape = RoundedCornerShape(14.dp),
                                color = JarvishBackground,
                                border = BorderStroke(1.dp, JarvishBorderLight),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("macro_item_${macro.trigger.replace(' ', '_')}"),
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(start = 12.dp, end = 2.dp, top = 6.dp, bottom = 6.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .size(34.dp)
                                            .clip(CircleShape)
                                            .background(JarvishCyanSoft),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        Icon(
                                            imageVector = Icons.Outlined.Bolt,
                                            contentDescription = null,
                                            tint = JarvishActionBlue,
                                            modifier = Modifier.size(18.dp),
                                        )
                                    }
                                    Spacer(modifier = Modifier.width(10.dp))
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = macro.trigger,
                                            style = MaterialTheme.typography.bodyMedium.copy(
                                                fontWeight = FontWeight.SemiBold,
                                            ),
                                            color = JarvishTextPrimary,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                        Spacer(modifier = Modifier.height(1.dp))
                                        Text(
                                            text = macro.summary(),
                                            style = MaterialTheme.typography.bodySmall,
                                            color = JarvishTextSecondary,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                    IconButton(
                                        onClick = {
                                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                            onRunMacro(macro)
                                        },
                                        modifier = Modifier.testTag(
                                            "macro_run_${macro.trigger.replace(' ', '_')}",
                                        ),
                                    ) {
                                        Icon(
                                            imageVector = Icons.Rounded.PlayArrow,
                                            contentDescription = stringResource(R.string.settings_macros_run_cd),
                                            tint = JarvishActionBlue,
                                            modifier = Modifier.size(22.dp),
                                        )
                                    }
                                    IconButton(
                                        onClick = {
                                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                            onDeleteMacro(macro.trigger)
                                        },
                                        modifier = Modifier.testTag(
                                            "macro_delete_${macro.trigger.replace(' ', '_')}",
                                        ),
                                    ) {
                                        Icon(
                                            imageVector = Icons.Outlined.DeleteOutline,
                                            contentDescription = stringResource(R.string.settings_macros_delete_cd),
                                            tint = JarvishEndRed,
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
}
