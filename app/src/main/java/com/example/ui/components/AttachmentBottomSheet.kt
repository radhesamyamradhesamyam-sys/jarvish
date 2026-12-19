package com.example.ui.components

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
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AccessibilityNew
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.CameraAlt
import androidx.compose.material.icons.outlined.Code
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material.icons.outlined.Layers
import androidx.compose.material.icons.outlined.PhotoLibrary
import androidx.compose.material.icons.outlined.PresentToAll
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.ui.theme.JarvishActionBlue
import com.example.ui.theme.JarvishBackground
import com.example.ui.theme.JarvishBorderLight
import com.example.ui.theme.JarvishCyan
import com.example.ui.theme.JarvishSuccessGreen
import com.example.ui.theme.JarvishSuccessGreenSoft
import com.example.ui.theme.JarvishSurfaceVariant
import com.example.ui.theme.JarvishTextPrimary
import com.example.ui.theme.JarvishTextSecondary
import com.example.util.DevicePermissionStatus

/**
 * Screen 2: Home `+` Attachment Bottom Sheet.
 * Top row: 4 large circular gray cards (#F4F6F9) — Photos, Camera, Screen share, Files.
 * Below: Code & Canvas, Deep Research, and Device Control rows.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AttachmentBottomSheet(
    onDismiss: () -> Unit,
    onPhotosClick: () -> Unit,
    onCameraClick: () -> Unit,
    onScreenShareClick: () -> Unit,
    onFilesClick: () -> Unit,
    onCodeCanvasClick: () -> Unit,
    onDeepResearchClick: () -> Unit,
    onDeviceControlClick: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = JarvishBackground,
        contentColor = JarvishTextPrimary,
        shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
        tonalElevation = 0.dp,
        dragHandle = { SheetDragHandle() },
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 18.dp)
                .padding(bottom = 26.dp),
        ) {
            // Top row: 4 large rounded circular gray cards
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                LargeCircularCard(
                    icon = Icons.Outlined.PhotoLibrary,
                    label = stringResource(R.string.tool_photos),
                    onClick = onPhotosClick,
                    tag = "sheet_photos_button",
                    modifier = Modifier.weight(1f),
                )
                LargeCircularCard(
                    icon = Icons.Outlined.CameraAlt,
                    label = stringResource(R.string.tool_camera),
                    onClick = onCameraClick,
                    tag = "sheet_camera_button",
                    modifier = Modifier.weight(1f),
                )
                LargeCircularCard(
                    icon = Icons.Outlined.PresentToAll,
                    label = stringResource(R.string.tool_screen_share),
                    onClick = onScreenShareClick,
                    tag = "sheet_screen_share_button",
                    modifier = Modifier.weight(1f),
                )
                LargeCircularCard(
                    icon = Icons.Outlined.FolderOpen,
                    label = stringResource(R.string.tool_files),
                    onClick = onFilesClick,
                    tag = "sheet_files_button",
                    modifier = Modifier.weight(1f),
                )
            }

            Spacer(modifier = Modifier.height(22.dp))

            // Clean Gemini-style action rows
            SheetMenuRow(
                icon = Icons.Outlined.Code,
                title = stringResource(R.string.action_code_canvas),
                subtitle = stringResource(R.string.action_code_canvas_desc),
                highlighted = false,
                onClick = onCodeCanvasClick,
                tag = "sheet_code_canvas_button",
            )

            Spacer(modifier = Modifier.height(6.dp))

            SheetMenuRow(
                icon = Icons.Outlined.AutoAwesome,
                title = stringResource(R.string.action_deep_research),
                subtitle = stringResource(R.string.action_deep_research_desc),
                highlighted = true,
                onClick = onDeepResearchClick,
                tag = "sheet_deep_research_button",
            )

            Spacer(modifier = Modifier.height(6.dp))

            SheetMenuRow(
                icon = Icons.Outlined.Tune,
                title = stringResource(R.string.action_device_control),
                subtitle = stringResource(R.string.action_device_control_desc),
                highlighted = false,
                onClick = onDeviceControlClick,
                tag = "sheet_device_control_button",
            )
        }
    }
}

/**
 * Screen 4: Compact Live Mode `+` Bottom Sheet with 3 large circular cards:
 * Camera, Screen share, and Photos.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LiveAttachmentBottomSheet(
    onDismiss: () -> Unit,
    onCameraClick: () -> Unit,
    onScreenShareClick: () -> Unit,
    onPhotosClick: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = JarvishBackground,
        contentColor = JarvishTextPrimary,
        shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
        tonalElevation = 0.dp,
        dragHandle = { SheetDragHandle() },
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 20.dp)
                .padding(top = 6.dp, bottom = 30.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            LargeCircularCard(
                icon = Icons.Outlined.CameraAlt,
                label = stringResource(R.string.tool_camera),
                onClick = onCameraClick,
                tag = "live_sheet_camera_button",
                modifier = Modifier.weight(1f),
            )
            LargeCircularCard(
                icon = Icons.Outlined.PresentToAll,
                label = stringResource(R.string.tool_screen_share),
                onClick = onScreenShareClick,
                tag = "live_sheet_screen_share_button",
                modifier = Modifier.weight(1f),
            )
            LargeCircularCard(
                icon = Icons.Outlined.PhotoLibrary,
                label = stringResource(R.string.tool_photos),
                onClick = onPhotosClick,
                tag = "live_sheet_photos_button",
                modifier = Modifier.weight(1f),
            )
        }
    }
}

@Composable
private fun SheetDragHandle() {
    Box(
        modifier = Modifier
            .padding(top = 12.dp, bottom = 18.dp)
            .width(38.dp)
            .height(4.dp)
            .clip(RoundedCornerShape(2.dp))
            .background(Color(0xFFD1D5DB)),
    )
}

@Composable
private fun LargeCircularCard(
    icon: ImageVector,
    label: String,
    onClick: () -> Unit,
    tag: String,
    modifier: Modifier = Modifier,
) {
    val haptic = LocalHapticFeedback.current
    Surface(
        shape = CircleShape,
        color = JarvishSurfaceVariant,
        modifier = modifier
            .height(86.dp)
            .clip(CircleShape)
            .clickable {
                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                onClick()
            }
            .testTag(tag),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 6.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            Icon(
                imageVector = icon,
                contentDescription = label,
                tint = JarvishTextPrimary,
                modifier = Modifier.size(24.dp),
            )
            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Medium),
                color = JarvishTextPrimary,
                textAlign = TextAlign.Center,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun SheetMenuRow(
    icon: ImageVector,
    title: String,
    subtitle: String,
    highlighted: Boolean,
    onClick: () -> Unit,
    tag: String,
) {
    val haptic = LocalHapticFeedback.current
    Surface(
        shape = RoundedCornerShape(18.dp),
        color = if (highlighted) JarvishSurfaceVariant else Color.Transparent,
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
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = if (highlighted) JarvishActionBlue else JarvishTextPrimary,
                modifier = Modifier.size(24.dp),
            )
            Spacer(modifier = Modifier.width(18.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Medium),
                    color = JarvishTextPrimary,
                )
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = JarvishTextSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DeviceControlBottomSheet(
    permissions: DevicePermissionStatus,
    onDismiss: () -> Unit,
    onOpenAccessibilitySettings: () -> Unit,
    onOpenOverlaySettings: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = JarvishBackground,
        contentColor = JarvishTextPrimary,
        shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
        tonalElevation = 0.dp,
        dragHandle = { SheetDragHandle() },
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 20.dp)
                .padding(bottom = 28.dp),
        ) {
            Text(
                text = stringResource(R.string.action_device_control),
                style = MaterialTheme.typography.titleLarge,
                color = JarvishTextPrimary,
            )
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = stringResource(R.string.action_device_control_desc),
                style = MaterialTheme.typography.bodyMedium,
                color = JarvishTextSecondary,
            )
            Spacer(modifier = Modifier.height(20.dp))

            PermissionToggleCard(
                icon = Icons.Outlined.AccessibilityNew,
                title = stringResource(R.string.perm_accessibility_title),
                description = stringResource(R.string.perm_accessibility_desc),
                enabled = permissions.accessibilityEnabled,
                onToggle = { onOpenAccessibilitySettings() },
                tag = "device_control_accessibility_toggle",
            )

            Spacer(modifier = Modifier.height(12.dp))

            PermissionToggleCard(
                icon = Icons.Outlined.Layers,
                title = stringResource(R.string.perm_overlay_title),
                description = stringResource(R.string.perm_overlay_desc),
                enabled = permissions.overlayGranted,
                onToggle = { onOpenOverlaySettings() },
                tag = "device_control_overlay_toggle",
            )
        }
    }
}

@Composable
private fun PermissionToggleCard(
    icon: ImageVector,
    title: String,
    description: String,
    enabled: Boolean,
    onToggle: () -> Unit,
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
                onToggle()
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
                    .size(42.dp)
                    .clip(CircleShape)
                    .background(if (enabled) JarvishSuccessGreenSoft else JarvishBackground),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = if (enabled) JarvishSuccessGreen else JarvishTextSecondary,
                    modifier = Modifier.size(22.dp),
                )
            }
            Spacer(modifier = Modifier.width(14.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleSmall,
                    color = JarvishTextPrimary,
                )
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = description,
                    style = MaterialTheme.typography.bodySmall,
                    color = JarvishTextSecondary,
                )
            }
            Spacer(modifier = Modifier.width(10.dp))
            Switch(
                checked = enabled,
                onCheckedChange = {
                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    onToggle()
                },
                colors = SwitchDefaults.colors(
                    checkedThumbColor = JarvishBackground,
                    checkedTrackColor = JarvishCyan,
                    uncheckedThumbColor = JarvishBackground,
                    uncheckedTrackColor = Color(0xFFD1D5DB),
                    uncheckedBorderColor = Color.Transparent,
                ),
            )
        }
    }
}
