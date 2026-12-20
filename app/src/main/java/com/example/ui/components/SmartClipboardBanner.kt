package com.example.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.BookmarkAdd
import androidx.compose.material.icons.outlined.ContentPaste
import androidx.compose.material.icons.outlined.Link
import androidx.compose.material.icons.outlined.OpenInBrowser
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.AssistChip
import androidx.compose.material3.AssistChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.ui.theme.JarvishHudColors
import com.example.util.ClipboardSnippet

/**
 * Dual-theme frosted glass Smart Clipboard Helper banner displayed when Jarvish detects
 * newly copied links or text on foreground resume. Provides 48dp accessible quick actions:
 * Open Link (when URL), Summarize, and Save to Memory.
 */
@Composable
fun SmartClipboardBanner(
    snippet: ClipboardSnippet?,
    onOpenLink: (ClipboardSnippet) -> Unit,
    onSummarize: (ClipboardSnippet) -> Unit,
    onSaveToMemory: (ClipboardSnippet) -> Unit,
    onDismiss: (ClipboardSnippet) -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = JarvishHudColors
    val haptic = LocalHapticFeedback.current

    AnimatedVisibility(
        visible = snippet != null,
        enter = fadeIn() + expandVertically(),
        exit = fadeOut() + shrinkVertically(),
        modifier = modifier,
    ) {
        val current = snippet ?: return@AnimatedVisibility
        Surface(
            shape = RoundedCornerShape(18.dp),
            color = palette.surfaceGlass,
            border = BorderStroke(1.dp, palette.glassBorder),
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 6.dp)
                .testTag("smart_clipboard_banner"),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 14.dp, end = 4.dp, top = 8.dp, bottom = 8.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        imageVector = if (current.isUrl) Icons.Outlined.Link else Icons.Outlined.ContentPaste,
                        contentDescription = null,
                        tint = palette.accentCyan,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = stringResource(
                                if (current.isUrl) R.string.clipboard_label_link else R.string.clipboard_label_text,
                            ),
                            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                            color = palette.accentCyan,
                            maxLines = 1,
                        )
                        Text(
                            text = current.preview,
                            style = MaterialTheme.typography.bodySmall,
                            color = palette.textPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    IconButton(
                        onClick = {
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            onDismiss(current)
                        },
                        modifier = Modifier.testTag("clipboard_dismiss_button"),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Close,
                            contentDescription = stringResource(R.string.clipboard_dismiss_cd),
                            tint = palette.textSecondary,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }

                Spacer(modifier = Modifier.height(2.dp))

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(end = 10.dp)
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    if (current.isUrl && current.extractedUrl != null) {
                        ClipboardActionChip(
                            icon = Icons.Outlined.OpenInBrowser,
                            label = stringResource(R.string.clipboard_action_open),
                            tag = "clipboard_open_link_chip",
                            onClick = {
                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                onOpenLink(current)
                            },
                        )
                    }
                    ClipboardActionChip(
                        icon = Icons.Outlined.AutoAwesome,
                        label = stringResource(R.string.clipboard_action_summarize),
                        tag = "clipboard_summarize_chip",
                        onClick = {
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            onSummarize(current)
                        },
                    )
                    ClipboardActionChip(
                        icon = Icons.Outlined.BookmarkAdd,
                        label = stringResource(R.string.clipboard_action_save),
                        tag = "clipboard_save_chip",
                        onClick = {
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            onSaveToMemory(current)
                        },
                    )
                }
            }
        }
    }
}

@Composable
private fun ClipboardActionChip(
    icon: ImageVector,
    label: String,
    tag: String,
    onClick: () -> Unit,
) {
    val palette = JarvishHudColors
    AssistChip(
        onClick = onClick,
        label = {
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                maxLines = 1,
            )
        },
        leadingIcon = {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = palette.accentCyan,
                modifier = Modifier.size(16.dp),
            )
        },
        colors = AssistChipDefaults.assistChipColors(
            containerColor = palette.surfaceElevated,
            labelColor = palette.textPrimary,
        ),
        border = BorderStroke(1.dp, palette.glassBorder),
        modifier = Modifier.testTag(tag),
    )
}
