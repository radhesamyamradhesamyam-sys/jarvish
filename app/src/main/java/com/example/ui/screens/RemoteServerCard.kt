package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CloudQueue
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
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
import com.example.ui.theme.JarvishActionBlue
import com.example.ui.theme.JarvishBackground
import com.example.ui.theme.JarvishBorderLight
import com.example.ui.theme.JarvishCyan
import com.example.ui.theme.JarvishEndRed
import com.example.ui.theme.JarvishEndRedSoft
import com.example.ui.theme.JarvishSuccessGreen
import com.example.ui.theme.JarvishSuccessGreenSoft
import com.example.ui.theme.JarvishSurfaceVariant
import com.example.ui.theme.JarvishTextPrimary
import com.example.ui.theme.JarvishTextSecondary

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
    modifier: Modifier = Modifier,
) {
    val haptic = LocalHapticFeedback.current
    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text(
            text = stringResource(R.string.settings_server_section),
            style = MaterialTheme.typography.labelLarge,
            color = JarvishTextSecondary,
        )

        Surface(
            shape = RoundedCornerShape(20.dp),
            color = JarvishSurfaceVariant,
            border = BorderStroke(1.dp, JarvishBorderLight),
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
                    color = JarvishTextSecondary,
                )

                OutlinedTextField(
                    value = serverUrl,
                    onValueChange = onServerUrlChange,
                    label = { Text(stringResource(R.string.settings_server_url_label)) },
                    placeholder = { Text(stringResource(R.string.settings_server_url_hint)) },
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
                        .testTag("settings_server_url_input"),
                )

                OutlinedTextField(
                    value = serverToken,
                    onValueChange = onServerTokenChange,
                    label = { Text(stringResource(R.string.settings_server_token_label)) },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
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
                        .testTag("settings_server_token_input"),
                )

                Text(
                    text = stringResource(R.string.settings_server_hint_http),
                    style = MaterialTheme.typography.labelSmall,
                    color = JarvishTextSecondary,
                )

                if (!serverStatusMessage.isNullOrBlank()) {
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = if (serverStatusOk) JarvishSuccessGreenSoft else JarvishEndRedSoft,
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
                                tint = if (serverStatusOk) JarvishSuccessGreen else JarvishEndRed,
                                modifier = Modifier.size(18.dp),
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = serverStatusMessage,
                                style = MaterialTheme.typography.bodySmall,
                                color = if (serverStatusOk) JarvishSuccessGreen else JarvishEndRed,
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
                        containerColor = JarvishActionBlue,
                        contentColor = JarvishBackground,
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
                            color = JarvishBackground,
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
            }
        }
    }
}
