package com.example.ui.components

import android.net.Uri
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.EditNote
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Code
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.PresentToAll
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import com.example.ui.screens.TwoBarMenuGlyph
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import com.example.R
import com.example.data.local.MessageEntity
import com.example.ui.state.AttachmentType
import com.example.ui.state.LiveVoiceState
import com.example.ui.state.PendingAttachment
import com.example.ui.theme.JarvishActionBlue
import com.example.ui.theme.JarvishBackground
import com.example.ui.theme.JarvishBorderLight
import com.example.ui.theme.JarvishBorderSubtle
import com.example.ui.theme.JarvishCyan
import com.example.ui.theme.JarvishCyanSoft
import com.example.ui.theme.JarvishEndRed
import com.example.ui.theme.JarvishSurfaceVariant
import com.example.ui.theme.JarvishTextMuted
import com.example.ui.theme.JarvishTextPrimary
import com.example.ui.theme.JarvishTextSecondary
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun JarvishTopBar(
    onMenuClick: () -> Unit,
    onNewChatClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val menuCd = stringResource(R.string.cd_open_menu)
    Row(
        modifier = modifier
            .fillMaxWidth()
            .background(JarvishBackground)
            .statusBarsPadding()
            .padding(horizontal = 8.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconButton(
            onClick = onMenuClick,
            modifier = Modifier.testTag("top_bar_menu_button"),
        ) {
            TwoBarMenuGlyph(
                color = JarvishTextPrimary,
                modifier = Modifier.semantics {
                    contentDescription = menuCd
                },
            )
        }

        Spacer(modifier = Modifier.width(4.dp))

        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.weight(1f),
        ) {
            JarvishMiniCore(size = 24.dp)
            Spacer(modifier = Modifier.width(8.dp))
            Text(
                text = stringResource(R.string.app_name),
                style = MaterialTheme.typography.titleLarge,
                color = JarvishTextPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }

        IconButton(
            onClick = onNewChatClick,
            modifier = Modifier.testTag("top_bar_new_chat_button"),
        ) {
            Icon(
                imageVector = Icons.Outlined.EditNote,
                contentDescription = stringResource(R.string.cd_new_chat),
                tint = JarvishTextPrimary,
                modifier = Modifier.size(24.dp),
            )
        }
    }
}

@Composable
fun JarvishEmptyHomeState(
    onCoreClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier = modifier
            .fillMaxSize()
            .padding(horizontal = 32.dp),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            Box(
                modifier = Modifier
                    .size(204.dp)
                    .clip(CircleShape)
                    .clickable(onClick = onCoreClick)
                    .testTag("home_holographic_core"),
                contentAlignment = Alignment.Center,
            ) {
                JarvishHolographicCore(
                    modifier = Modifier.size(196.dp),
                    voiceState = LiveVoiceState.IDLE,
                    contentDescriptionText = stringResource(R.string.cd_jarvish_core),
                )
            }

            Spacer(modifier = Modifier.height(24.dp))

            Text(
                text = stringResource(R.string.greeting_whats_next),
                style = MaterialTheme.typography.headlineMedium,
                color = JarvishTextPrimary,
                textAlign = TextAlign.Center,
            )

            Spacer(modifier = Modifier.height(8.dp))

            Text(
                text = stringResource(R.string.greeting_subtitle),
                style = MaterialTheme.typography.bodyMedium,
                color = JarvishTextSecondary,
                textAlign = TextAlign.Center,
            )
        }
    }
}

@Composable
fun JarvishMessageList(
    messages: List<MessageEntity>,
    speakingMessageId: Long?,
    isProcessingReply: Boolean,
    onReadAloudClick: (MessageEntity) -> Unit,
    modifier: Modifier = Modifier,
) {
    val listState = rememberLazyListState()

    LaunchedEffect(messages.size, isProcessingReply) {
        val target = if (isProcessingReply) messages.size else messages.lastIndex
        if (target >= 0) {
            listState.animateScrollToItem(target)
        }
    }

    LazyColumn(
        state = listState,
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        items(messages, key = { it.id }) { message ->
            if (message.role == "assistant") {
                val isSpeakingThis = speakingMessageId == message.id
                val isVoiceReply = message.attachmentType?.startsWith("voice_") == true

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .widthIn(max = 620.dp)
                        .testTag("assistant_message_row_${message.id}"),
                    verticalAlignment = Alignment.Top,
                ) {
                    Box(
                        modifier = Modifier
                            .padding(top = 4.dp)
                            .size(28.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        JarvishMiniCore(size = 24.dp)
                    }

                    Spacer(modifier = Modifier.width(10.dp))

                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = message.content,
                            style = MaterialTheme.typography.bodyLarge,
                            color = JarvishTextPrimary,
                        )

                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.padding(top = 2.dp),
                        ) {
                            IconButton(
                                onClick = { onReadAloudClick(message) },
                                modifier = Modifier.testTag("speak_message_button_${message.id}"),
                            ) {
                                Icon(
                                    imageVector = if (isSpeakingThis) {
                                        Icons.Rounded.Stop
                                    } else {
                                        Icons.AutoMirrored.Rounded.VolumeUp
                                    },
                                    contentDescription = stringResource(
                                        if (isSpeakingThis) R.string.cd_stop_reading else R.string.cd_read_aloud,
                                    ),
                                    tint = if (isSpeakingThis) JarvishCyan else JarvishTextSecondary,
                                    modifier = Modifier.size(20.dp),
                                )
                            }

                            Text(
                                text = buildString {
                                    append(formatTimestamp(message.timestamp))
                                    if (isVoiceReply) {
                                        append(" · ")
                                        append(stringResource(R.string.ai_voice_tag))
                                    }
                                },
                                style = MaterialTheme.typography.labelSmall,
                                color = JarvishTextMuted,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            } else {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .widthIn(max = 600.dp),
                    horizontalAlignment = Alignment.End,
                ) {
                    if (!message.attachmentUri.isNullOrBlank() &&
                        (message.attachmentType == "photo" || message.attachmentType == "camera")
                    ) {
                        AsyncImage(
                            model = Uri.parse(message.attachmentUri),
                            contentDescription = message.attachmentLabel
                                ?: stringResource(R.string.attachment_photo_label),
                            contentScale = ContentScale.Crop,
                            modifier = Modifier
                                .padding(bottom = 6.dp)
                                .size(width = 210.dp, height = 160.dp)
                                .clip(RoundedCornerShape(18.dp))
                                .border(1.dp, JarvishBorderLight, RoundedCornerShape(18.dp)),
                        )
                    } else if (!message.attachmentLabel.isNullOrBlank()) {
                        Surface(
                            color = JarvishCyanSoft,
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier.padding(bottom = 6.dp),
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Icon(
                                    imageVector = when (message.attachmentType) {
                                        "canvas" -> Icons.Rounded.Code
                                        "screen" -> Icons.Rounded.PresentToAll
                                        else -> Icons.Outlined.Description
                                    },
                                    contentDescription = null,
                                    tint = JarvishActionBlue,
                                    modifier = Modifier.size(16.dp),
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(
                                    text = message.attachmentLabel,
                                    style = MaterialTheme.typography.labelMedium,
                                    color = JarvishTextPrimary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }

                    if (message.content.isNotBlank()) {
                        Surface(
                            color = JarvishSurfaceVariant,
                            shape = RoundedCornerShape(
                                topStart = 20.dp,
                                topEnd = 20.dp,
                                bottomStart = 20.dp,
                                bottomEnd = 6.dp,
                            ),
                            modifier = Modifier.widthIn(max = 310.dp),
                        ) {
                            Text(
                                text = message.content,
                                style = MaterialTheme.typography.bodyLarge,
                                color = JarvishTextPrimary,
                                modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                            )
                        }
                    }

                    Spacer(modifier = Modifier.height(4.dp))

                    Text(
                        text = "${formatTimestamp(message.timestamp)} · ${stringResource(R.string.chat_saved_local_note)}",
                        style = MaterialTheme.typography.labelSmall,
                        color = JarvishTextMuted,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(end = 4.dp),
                    )
                }
            }
        }

        if (isProcessingReply) {
            item(key = "thinking_row") {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    JarvishMiniCore(size = 22.dp)
                    Spacer(modifier = Modifier.width(12.dp))
                    CircularProgressIndicator(
                        modifier = Modifier.size(16.dp),
                        strokeWidth = 2.dp,
                        color = JarvishCyan,
                    )
                    Spacer(modifier = Modifier.width(10.dp))
                    Text(
                        text = stringResource(R.string.live_state_thinking),
                        style = MaterialTheme.typography.bodySmall,
                        color = JarvishTextSecondary,
                    )
                }
            }
        }
    }
}

@Composable
fun JarvishFloatingInputBar(
    inputText: String,
    pendingAttachment: PendingAttachment?,
    isListening: Boolean,
    onInputChanged: (String) -> Unit,
    onAttachmentClick: () -> Unit,
    onRemoveAttachment: () -> Unit,
    onMicClick: () -> Unit,
    onLiveModeClick: () -> Unit,
    onSendClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val canSend = inputText.isNotBlank() || pendingAttachment != null

    Column(
        modifier = modifier
            .fillMaxWidth()
            .navigationBarsPadding()
            .imePadding()
            .padding(horizontal = 16.dp, vertical = 12.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .widthIn(max = 640.dp),
        ) {
            AnimatedVisibility(
                visible = pendingAttachment != null,
                enter = fadeIn() + scaleIn(initialScale = 0.94f),
                exit = fadeOut() + scaleOut(targetScale = 0.94f),
            ) {
                pendingAttachment?.let { attachment ->
                    Surface(
                        color = JarvishSurfaceVariant,
                        shape = RoundedCornerShape(16.dp),
                        border = BorderStroke(1.dp, JarvishBorderLight),
                        modifier = Modifier
                            .padding(bottom = 8.dp)
                            .testTag("pending_attachment_chip"),
                    ) {
                        Row(
                            modifier = Modifier.padding(start = 10.dp, end = 2.dp, top = 4.dp, bottom = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            if (!attachment.uri.isNullOrBlank() &&
                                (attachment.type == AttachmentType.PHOTO || attachment.type == AttachmentType.CAMERA)
                            ) {
                                AsyncImage(
                                    model = Uri.parse(attachment.uri),
                                    contentDescription = attachment.label,
                                    contentScale = ContentScale.Crop,
                                    modifier = Modifier
                                        .size(34.dp)
                                        .clip(RoundedCornerShape(8.dp)),
                                )
                            } else {
                                Box(
                                    modifier = Modifier
                                        .size(34.dp)
                                        .clip(RoundedCornerShape(8.dp))
                                        .background(JarvishCyanSoft),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Icon(
                                        imageVector = when (attachment.type) {
                                            AttachmentType.CANVAS -> Icons.Rounded.Code
                                            AttachmentType.SCREEN -> Icons.Rounded.PresentToAll
                                            else -> Icons.Outlined.Description
                                        },
                                        contentDescription = null,
                                        tint = JarvishActionBlue,
                                        modifier = Modifier.size(18.dp),
                                    )
                                }
                            }
                            Spacer(modifier = Modifier.width(10.dp))
                            Text(
                                text = attachment.label,
                                style = MaterialTheme.typography.labelLarge,
                                color = JarvishTextPrimary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.widthIn(max = 200.dp),
                            )
                            IconButton(
                                onClick = onRemoveAttachment,
                                modifier = Modifier.testTag("remove_attachment_button"),
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Close,
                                    contentDescription = stringResource(R.string.cd_remove_attachment),
                                    tint = JarvishTextSecondary,
                                    modifier = Modifier.size(18.dp),
                                )
                            }
                        }
                    }
                }
            }

            Surface(
                shape = RoundedCornerShape(28.dp),
                color = JarvishSurfaceVariant,
                border = BorderStroke(
                    width = 1.dp,
                    color = if (isListening) JarvishCyan else JarvishBorderSubtle.copy(alpha = 0.7f),
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .shadow(
                        elevation = 8.dp,
                        shape = RoundedCornerShape(28.dp),
                        ambientColor = JarvishCyan.copy(alpha = 0.14f),
                        spotColor = Color.Black.copy(alpha = 0.08f),
                    ),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 6.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    // + Attachment button
                    IconButton(
                        onClick = onAttachmentClick,
                        modifier = Modifier.testTag("input_add_button"),
                    ) {
                        Box(
                            modifier = Modifier
                                .size(34.dp)
                                .clip(CircleShape)
                                .background(JarvishBackground)
                                .border(1.dp, JarvishBorderLight, CircleShape),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Add,
                                contentDescription = stringResource(R.string.cd_open_attachments),
                                tint = JarvishTextPrimary,
                                modifier = Modifier.size(20.dp),
                            )
                        }
                    }

                    // Input field
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .padding(horizontal = 4.dp, vertical = 10.dp),
                        contentAlignment = Alignment.CenterStart,
                    ) {
                        if (inputText.isEmpty()) {
                            Text(
                                text = if (isListening) {
                                    stringResource(R.string.voice_listening_hint)
                                } else {
                                    stringResource(R.string.input_placeholder)
                                },
                                style = MaterialTheme.typography.bodyLarge,
                                color = if (isListening) JarvishCyan else JarvishTextSecondary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        BasicTextField(
                            value = inputText,
                            onValueChange = onInputChanged,
                            textStyle = MaterialTheme.typography.bodyLarge.copy(
                                color = JarvishTextPrimary,
                            ),
                            cursorBrush = SolidColor(JarvishActionBlue),
                            maxLines = 4,
                            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                            keyboardActions = KeyboardActions(
                                onSend = {
                                    if (canSend) onSendClick()
                                },
                            ),
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("chat_input_field"),
                        )
                    }

                    // Microphone button
                    IconButton(
                        onClick = onMicClick,
                        modifier = Modifier.testTag("input_mic_button"),
                    ) {
                        Box(
                            modifier = Modifier
                                .size(36.dp)
                                .clip(CircleShape)
                                .background(
                                    if (isListening) JarvishEndRed.copy(alpha = 0.14f) else Color.Transparent,
                                ),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                imageVector = if (isListening) Icons.Rounded.Stop else Icons.Rounded.Mic,
                                contentDescription = stringResource(
                                    if (isListening) R.string.cd_stop_voice else R.string.cd_voice_input,
                                ),
                                tint = if (isListening) JarvishEndRed else JarvishTextPrimary,
                                modifier = Modifier.size(21.dp),
                            )
                        }
                    }

                    // Live Hologram Waveform OR Send button
                    IconButton(
                        onClick = if (canSend) onSendClick else onLiveModeClick,
                        modifier = Modifier.testTag(
                            if (canSend) "input_send_button" else "input_live_mode_button",
                        ),
                    ) {
                        Box(
                            modifier = Modifier
                                .size(38.dp)
                                .clip(CircleShape)
                                .background(
                                    brush = if (canSend) {
                                        Brush.linearGradient(
                                            colors = listOf(JarvishActionBlue, JarvishActionBlue),
                                        )
                                    } else {
                                        Brush.linearGradient(
                                            colors = listOf(JarvishCyan, JarvishActionBlue),
                                        )
                                    },
                                ),
                            contentAlignment = Alignment.Center,
                        ) {
                            if (canSend) {
                                Icon(
                                    imageVector = Icons.AutoMirrored.Rounded.Send,
                                    contentDescription = stringResource(R.string.cd_send_message),
                                    tint = JarvishBackground,
                                    modifier = Modifier.size(18.dp),
                                )
                            } else {
                                JarvishWaveformGlyph(color = JarvishBackground)
                            }
                        }
                    }
                }
            }
        }
    }
}

private fun formatTimestamp(epochMillis: Long): String {
    return SimpleDateFormat("h:mm a", Locale.getDefault()).format(Date(epochMillis))
}
