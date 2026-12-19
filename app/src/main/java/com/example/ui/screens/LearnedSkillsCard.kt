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
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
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
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.LearnedSkill
import com.example.R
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
fun LearnedSkillsSection(
    skills: List<LearnedSkill>,
    onAddSkill: (trigger: String, action: String) -> Unit,
    onDeleteSkill: (trigger: String) -> Unit,
    onClearAllSkills: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val haptic = LocalHapticFeedback.current
    var triggerInput by remember { mutableStateOf("") }
    var actionInput by remember { mutableStateOf("") }

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = stringResource(R.string.settings_skills_section),
                style = MaterialTheme.typography.labelLarge,
                color = JarvishTextSecondary,
            )
            if (skills.isNotEmpty()) {
                TextButton(
                    onClick = {
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        onClearAllSkills()
                    },
                    modifier = Modifier.testTag("settings_skills_clear_all_button"),
                ) {
                    Text(
                        text = stringResource(R.string.settings_skills_clear_all),
                        color = JarvishEndRed,
                        style = MaterialTheme.typography.labelMedium,
                    )
                }
            }
        }

        Surface(
            shape = RoundedCornerShape(20.dp),
            color = JarvishSurfaceVariant,
            border = BorderStroke(1.dp, JarvishBorderLight),
            modifier = Modifier
                .fillMaxWidth()
                .testTag("settings_learned_skills_card"),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(
                    text = stringResource(R.string.settings_skills_desc),
                    style = MaterialTheme.typography.bodySmall,
                    color = JarvishTextSecondary,
                )

                OutlinedTextField(
                    value = triggerInput,
                    onValueChange = { triggerInput = it },
                    label = { Text(stringResource(R.string.settings_skills_trigger_label)) },
                    placeholder = { Text(stringResource(R.string.settings_skills_trigger_hint)) },
                    singleLine = true,
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = JarvishCyan,
                        unfocusedBorderColor = JarvishBorderLight,
                        focusedContainerColor = JarvishBackground,
                        unfocusedContainerColor = JarvishBackground,
                        focusedTextColor = JarvishTextPrimary,
                        unfocusedTextColor = JarvishTextPrimary,
                    ),
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("settings_skills_trigger_input"),
                )

                OutlinedTextField(
                    value = actionInput,
                    onValueChange = { actionInput = it },
                    label = { Text(stringResource(R.string.settings_skills_action_label)) },
                    placeholder = { Text(stringResource(R.string.settings_skills_action_hint)) },
                    singleLine = true,
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = JarvishCyan,
                        unfocusedBorderColor = JarvishBorderLight,
                        focusedContainerColor = JarvishBackground,
                        unfocusedContainerColor = JarvishBackground,
                        focusedTextColor = JarvishTextPrimary,
                        unfocusedTextColor = JarvishTextPrimary,
                    ),
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("settings_skills_action_input"),
                )

                Button(
                    onClick = {
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        val t = triggerInput.trim()
                        val a = actionInput.trim()
                        if (t.isNotEmpty() && a.isNotEmpty()) {
                            onAddSkill(t, a)
                            triggerInput = ""
                            actionInput = ""
                        }
                    },
                    enabled = triggerInput.isNotBlank() && actionInput.isNotBlank(),
                    shape = RoundedCornerShape(14.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = JarvishActionBlue,
                        contentColor = JarvishBackground,
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .testTag("settings_skills_add_button"),
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Add,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(stringResource(R.string.settings_skills_add))
                }

                if (skills.isEmpty()) {
                    Text(
                        text = stringResource(R.string.settings_skills_empty),
                        style = MaterialTheme.typography.bodySmall,
                        color = JarvishTextSecondary,
                        modifier = Modifier.padding(top = 4.dp),
                    )
                } else {
                    HorizontalDivider(color = JarvishBorderLight)
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        skills.forEach { skill ->
                            Surface(
                                shape = RoundedCornerShape(14.dp),
                                color = JarvishBackground,
                                border = BorderStroke(1.dp, JarvishBorderLight),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("learned_skill_item_${skill.trigger.replace(' ', '_')}"),
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(start = 12.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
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
                                            imageVector = Icons.Outlined.AutoAwesome,
                                            contentDescription = null,
                                            tint = JarvishActionBlue,
                                            modifier = Modifier.size(16.dp),
                                        )
                                    }
                                    Spacer(modifier = Modifier.width(10.dp))
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = skill.trigger,
                                            style = MaterialTheme.typography.bodyMedium.copy(
                                                fontWeight = FontWeight.SemiBold,
                                            ),
                                            color = JarvishTextPrimary,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                        Spacer(modifier = Modifier.height(1.dp))
                                        Text(
                                            text = "→ ${skill.action}",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = JarvishTextSecondary,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                    IconButton(
                                        onClick = {
                                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                            onDeleteSkill(skill.trigger)
                                        },
                                        modifier = Modifier.testTag(
                                            "learned_skill_delete_${skill.trigger.replace(' ', '_')}",
                                        ),
                                    ) {
                                        Icon(
                                            imageVector = Icons.Outlined.DeleteOutline,
                                            contentDescription = stringResource(R.string.settings_skills_delete_cd),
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
