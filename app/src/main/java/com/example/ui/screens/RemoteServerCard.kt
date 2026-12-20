package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CloudQueue
import androidx.compose.material.icons.outlined.Computer
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.ui.theme.JarvishHudColors

@Composable
fun RemoteServerSection(
    serverUrl: String,
    serverToken: String,
    isTestingServer: Boolean,
    serverStatusMessage: String?,
    serverStatusOk: Boolean,
    onServerUrlChange: (String) -> Unit,
    onServerTokenChange: (String) -> Unit,
    onTestConnection: () -> Unit,
    windowsPcUrl: String = "",
    isTestingPcLink: Boolean = false,
    pcLinkStatusMessage: String? = null,
    pcLinkStatusOk: Boolean = false,
    onWindowsPcUrlChange: (String) -> Unit = {},
    onTestPcLink: () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val haptic = LocalHapticFeedback.current
    val palette = JarvishHudColors
    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text(
            text = stringResource(R.string.settings_server_section),
            style = MaterialTheme.typography.labelLarge,
            color = palette.textSecondary,
        )

        Surface(
            shape = RoundedCornerShape(20.dp),
            color = palette.surfaceGlass,
            border = BorderStroke(1.dp, palette.glassBorder),
            modifier = Modifier
                .fillMaxWidth()
                .testTag("settings_remote_server_card"),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(
                    text = stringResource(R.string.settings_server_desc),
                    style = MaterialTheme.typography.bodySmall,
                    color = palette.textSecondary,
                )

                OutlinedTextField(
                    value = serverUrl,
                    onValueChange = onServerUrlChange,
                    label = { Text(stringResource(R.string.settings_server_url_label)) },
                    placeholder = { Text(stringResource(R.string.settings_server_url_hint)) },
                    singleLine = true,
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = palette.accentCyan,
                        unfocusedBorderColor = palette.glassBorder,
                        focusedContainerColor = palette.background,
                        unfocusedContainerColor = palette.background,
                        focusedTextColor = palette.textPrimary,
                        unfocusedTextColor = palette.textPrimary,
                        focusedLabelColor = palette.accentCyan,
                        unfocusedLabelColor = palette.textSecondary,
                    ),
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("settings_server_url_input"),
                )

                OutlinedTextField(
                    value = serverToken,
                    onValueChange = onServerTokenChange,
                    label = { Text(stringResource(R.string.settings_server_token_label)) },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = palette.accentCyan,
                        unfocusedBorderColor = palette.glassBorder,
                        focusedContainerColor = palette.background,
                        unfocusedContainerColor = palette.background,
                        focusedTextColor = palette.textPrimary,
                        unfocusedTextColor = palette.textPrimary,
                        focusedLabelColor = palette.accentCyan,
                        unfocusedLabelColor = palette.textSecondary,
                    ),
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("settings_server_token_input"),
                )

                Text(
                    text = stringResource(R.string.settings_server_hint_http),
                    style = MaterialTheme.typography.labelSmall,
                    color = palette.textSecondary,
                )

                if (!serverStatusMessage.isNullOrBlank()) {
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = if (serverStatusOk) palette.successSoft else palette.dangerSoft,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(
                                imageVector = if (serverStatusOk) {
                                    Icons.Rounded.CheckCircle
                                } else {
                                    Icons.Rounded.ErrorOutline
                                },
                                contentDescription = null,
                                tint = if (serverStatusOk) palette.success else palette.danger,
                                modifier = Modifier.size(18.dp),
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = serverStatusMessage,
                                style = MaterialTheme.typography.bodySmall,
                                color = if (serverStatusOk) palette.success else palette.danger,
                            )
                        }
                    }
                }

                Button(
                    onClick = {
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        onTestConnection()
                    },
                    enabled = !isTestingServer && serverUrl.isNotBlank(),
                    shape = RoundedCornerShape(14.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = palette.accentCyan,
                        contentColor = palette.background,
                        disabledContainerColor = palette.accentSoft,
                        disabledContentColor = palette.textMuted,
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .testTag("settings_server_test_button"),
                ) {
                    if (isTestingServer) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(18.dp),
                            strokeWidth = 2.dp,
                            color = palette.background,
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(stringResource(R.string.settings_server_testing))
                    } else {
                        Icon(
                            imageVector = Icons.Outlined.CloudQueue,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(stringResource(R.string.settings_server_test))
                    }
                }

                HorizontalDivider(
                    color = palette.glassBorder,
                    thickness = 1.dp,
                    modifier = Modifier.padding(vertical = 4.dp),
                )

                Text(
                    text = stringResource(R.string.settings_pc_link_title),
                    style = MaterialTheme.typography.titleSmall,
                    color = palette.textPrimary,
                )

                OutlinedTextField(
                    value = windowsPcUrl,
                    onValueChange = onWindowsPcUrlChange,
                    label = { Text(stringResource(R.string.settings_pc_link_label)) },
                    placeholder = { Text(stringResource(R.string.settings_pc_link_hint)) },
                    singleLine = true,
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = palette.accentCyan,
                        unfocusedBorderColor = palette.glassBorder,
                        focusedContainerColor = palette.background,
                        unfocusedContainerColor = palette.background,
                        focusedTextColor = palette.textPrimary,
                        unfocusedTextColor = palette.textPrimary,
                        focusedLabelColor = palette.accentCyan,
                        unfocusedLabelColor = palette.textSecondary,
                    ),
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("settings_pc_link_input"),
                )

                if (!pcLinkStatusMessage.isNullOrBlank()) {
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = if (pcLinkStatusOk) palette.successSoft else palette.dangerSoft,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(
                                imageVector = if (pcLinkStatusOk) {
                                    Icons.Rounded.CheckCircle
                                } else {
                                    Icons.Rounded.ErrorOutline
                                },
                                contentDescription = null,
                                tint = if (pcLinkStatusOk) palette.success else palette.danger,
                                modifier = Modifier.size(18.dp),
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = pcLinkStatusMessage,
                                style = MaterialTheme.typography.bodySmall,
                                color = if (pcLinkStatusOk) palette.success else palette.danger,
                            )
                        }
                    }
                }

                OutlinedButton(
                    onClick = {
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        onTestPcLink()
                    },
                    enabled = !isTestingPcLink && windowsPcUrl.isNotBlank(),
                    shape = RoundedCornerShape(14.dp),
                    border = BorderStroke(1.dp, palette.accentCyan),
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .testTag("settings_pc_link_test_button"),
                ) {
                    if (isTestingPcLink) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(18.dp),
                            strokeWidth = 2.dp,
                            color = palette.accentCyan,
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = stringResource(R.string.settings_pc_link_testing),
                            color = palette.accentCyan,
                        )
                    } else {
                        Icon(
                            imageVector = Icons.Outlined.Computer,
                            contentDescription = null,
                            tint = palette.accentCyan,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = stringResource(R.string.settings_pc_link_test),
                            color = palette.accentCyan,
                        )
                    }
                }
            }
        }
    }
}
