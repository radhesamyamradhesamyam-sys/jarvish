package com.example.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.R
import com.example.ui.state.MissionProjectItem
import com.example.util.DevicePermissionStatus

private val PureWhite = Color(0xFFFFFFFF)
private val InkBlack = Color(0xFF111111)
private val InkMuted = Color(0xFF5A5A5A)
private val HairlineGray = Color(0xFFE6E6E6)

/**
 * Minimal pure-white, monochrome Mission Control screen with clear dark typography.
 * All Jarvish systems (Bot-Server, Micro-Cluster, Local API, Neural Mesh, and n8n Workflows)
 * continue running automatically in the background without cluttering this screen.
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

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(PureWhite)
            .statusBarsPadding()
            .navigationBarsPadding()
            .imePadding(),
    ) {
        // Minimal monochrome header
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(
                onClick = onClose,
                modifier = Modifier.testTag("settings_back_button"),
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                    contentDescription = stringResource(R.string.action_back),
                    tint = InkBlack,
                )
            }
            Spacer(modifier = Modifier.width(6.dp))
            Text(
                text = stringResource(R.string.mission_title),
                style = MaterialTheme.typography.titleLarge.copy(
                    fontWeight = FontWeight.SemiBold,
                    letterSpacing = (-0.2).sp,
                ),
                color = InkBlack,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }

        HorizontalDivider(thickness = 1.dp, color = HairlineGray)

        // Clean pure-white clear-text area (no cards, no colors, no clutter)
        Column(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .verticalScroll(rememberScrollState()),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .widthIn(max = 600.dp)
                    .padding(horizontal = 24.dp, vertical = 32.dp),
                verticalArrangement = Arrangement.spacedBy(20.dp),
            ) {
                Text(
                    text = "Jarvish",
                    style = MaterialTheme.typography.headlineSmall.copy(
                        fontWeight = FontWeight.SemiBold,
                        lineHeight = 32.sp,
                    ),
                    color = InkBlack,
                )
                Text(
                    text = "All systems are running automatically in the background.",
                    style = MaterialTheme.typography.bodyLarge.copy(
                        lineHeight = 25.sp,
                    ),
                    color = InkMuted,
                )
                Spacer(modifier = Modifier.height(8.dp))
            }
        }
    }
}
