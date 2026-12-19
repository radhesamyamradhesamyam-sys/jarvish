package com.example.ui.screens

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.R
import com.example.ui.state.CanvasViewMode
import com.example.ui.theme.CodeCommentGray
import com.example.ui.theme.CodeKeywordBlue
import com.example.ui.theme.CodeNumberAmber
import com.example.ui.theme.CodeStringCyan
import com.example.ui.theme.JarvishActionBlue
import com.example.ui.theme.JarvishBackground
import com.example.ui.theme.JarvishBorderLight
import com.example.ui.theme.JarvishCyanSoft
import com.example.ui.theme.JarvishSurfaceVariant
import com.example.ui.theme.JarvishTextMuted
import com.example.ui.theme.JarvishTextPrimary
import com.example.ui.theme.JarvishTextSecondary
import com.example.ui.theme.JetBrainsMonoFontFamily

@Composable
fun CodeCanvasOverlay(
    content: String,
    viewMode: CanvasViewMode,
    onContentChanged: (String) -> Unit,
    onViewModeChanged: (CanvasViewMode) -> Unit,
    onSendToChat: () -> Unit,
    onCopied: (String) -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
) {
    BackHandler(onBack = onClose)
    val context = LocalContext.current
    val copiedMsg = stringResource(R.string.canvas_copied)

    val lineCount = remember(content) { content.lines().size }
    val wordCount = remember(content) {
        content.trim().split(Regex("\\s+")).count { it.isNotBlank() }
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(JarvishBackground)
            .statusBarsPadding()
            .navigationBarsPadding()
            .imePadding(),
    ) {
        // Top Header
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(
                onClick = onClose,
                modifier = Modifier.testTag("canvas_back_button"),
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                    contentDescription = stringResource(R.string.action_back),
                    tint = JarvishTextPrimary,
                )
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = stringResource(R.string.canvas_title),
                    style = MaterialTheme.typography.titleMedium,
                    color = JarvishTextPrimary,
                )
                Text(
                    text = stringResource(R.string.canvas_word_count, wordCount, lineCount),
                    style = MaterialTheme.typography.labelSmall,
                    color = JarvishTextSecondary,
                )
            }
            IconButton(
                onClick = {
                    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                    clipboard.setPrimaryClip(ClipData.newPlainText("Jarvish Canvas", content))
                    onCopied(copiedMsg)
                },
                modifier = Modifier.testTag("canvas_copy_button"),
            ) {
                Icon(
                    imageVector = Icons.Outlined.ContentCopy,
                    contentDescription = stringResource(R.string.canvas_copy),
                    tint = JarvishTextPrimary,
                    modifier = Modifier.size(20.dp),
                )
            }
            Button(
                onClick = onSendToChat,
                enabled = content.isNotBlank(),
                shape = RoundedCornerShape(20.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = JarvishActionBlue,
                    contentColor = JarvishBackground,
                ),
                modifier = Modifier
                    .padding(end = 8.dp)
                    .testTag("canvas_send_button"),
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Rounded.Send,
                    contentDescription = null,
                    modifier = Modifier.size(16.dp),
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    text = stringResource(R.string.canvas_insert_chat),
                    style = MaterialTheme.typography.labelMedium,
                    color = JarvishBackground,
                )
            }
        }

        // View Mode Segmented Selector
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            CanvasModeChip(
                label = stringResource(R.string.canvas_tab_split),
                selected = viewMode == CanvasViewMode.SPLIT,
                onClick = { onViewModeChanged(CanvasViewMode.SPLIT) },
                tag = "canvas_mode_split",
                modifier = Modifier.weight(1f),
            )
            CanvasModeChip(
                label = stringResource(R.string.canvas_tab_code),
                selected = viewMode == CanvasViewMode.CODE,
                onClick = { onViewModeChanged(CanvasViewMode.CODE) },
                tag = "canvas_mode_code",
                modifier = Modifier.weight(1f),
            )
            CanvasModeChip(
                label = stringResource(R.string.canvas_tab_preview),
                selected = viewMode == CanvasViewMode.CANVAS,
                onClick = { onViewModeChanged(CanvasViewMode.CANVAS) },
                tag = "canvas_mode_preview",
                modifier = Modifier.weight(1f),
            )
        }

        HorizontalDivider(color = JarvishBorderLight, modifier = Modifier.padding(top = 6.dp))

        // Responsive Side-by-Side (Expanded/Wide) or Top-Bottom Split (Compact)
        BoxWithConstraints(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth(),
        ) {
            val isWide = maxWidth >= 600.dp

            when (viewMode) {
                CanvasViewMode.CODE -> CodeEditorPane(
                    content = content,
                    onContentChanged = onContentChanged,
                    modifier = Modifier.fillMaxSize(),
                )
                CanvasViewMode.CANVAS -> CanvasPreviewPane(
                    content = content,
                    modifier = Modifier.fillMaxSize(),
                )
                CanvasViewMode.SPLIT -> {
                    if (isWide) {
                        Row(modifier = Modifier.fillMaxSize()) {
                            CodeEditorPane(
                                content = content,
                                onContentChanged = onContentChanged,
                                modifier = Modifier
                                    .weight(1f)
                                    .fillMaxHeight(),
                            )
                            VerticalDivider(color = JarvishBorderLight)
                            CanvasPreviewPane(
                                content = content,
                                modifier = Modifier
                                    .weight(1f)
                                    .fillMaxHeight(),
                            )
                        }
                    } else {
                        Column(modifier = Modifier.fillMaxSize()) {
                            CodeEditorPane(
                                content = content,
                                onContentChanged = onContentChanged,
                                modifier = Modifier
                                    .weight(1f)
                                    .fillMaxWidth(),
                            )
                            HorizontalDivider(color = JarvishBorderLight)
                            CanvasPreviewPane(
                                content = content,
                                modifier = Modifier
                                    .weight(1f)
                                    .fillMaxWidth(),
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun CanvasModeChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    tag: String,
    modifier: Modifier = Modifier,
) {
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = if (selected) JarvishCyanSoft else JarvishSurfaceVariant,
        border = BorderStroke(1.dp, if (selected) JarvishActionBlue.copy(alpha = 0.25f) else JarvishBorderLight),
        modifier = modifier
            .clip(RoundedCornerShape(14.dp))
            .clickable(onClick = onClick)
            .testTag(tag),
    ) {
        Box(
            modifier = Modifier.padding(vertical = 10.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelLarge,
                color = if (selected) JarvishActionBlue else JarvishTextSecondary,
            )
        }
    }
}

@Composable
private fun CodeEditorPane(
    content: String,
    onContentChanged: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val lines = remember(content) { content.lines().ifEmpty { listOf("") } }
    val scrollState = rememberScrollState()

    Column(
        modifier = modifier
            .background(JarvishSurfaceVariant.copy(alpha = 0.65f))
            .padding(14.dp),
    ) {
        Text(
            text = stringResource(R.string.canvas_tab_code).uppercase(),
            style = MaterialTheme.typography.labelSmall,
            color = JarvishTextSecondary,
            modifier = Modifier.padding(bottom = 8.dp),
        )
        Row(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(scrollState),
        ) {
            Column(
                modifier = Modifier.padding(end = 12.dp),
                horizontalAlignment = Alignment.End,
            ) {
                lines.forEachIndexed { idx, _ ->
                    Text(
                        text = "${idx + 1}",
                        style = TextStyle(
                            fontFamily = JetBrainsMonoFontFamily,
                            fontSize = 13.sp,
                            lineHeight = 20.sp,
                            color = JarvishTextMuted,
                        ),
                    )
                }
            }
            Box(modifier = Modifier.weight(1f)) {
                if (content.isEmpty()) {
                    Text(
                        text = stringResource(R.string.canvas_editor_placeholder),
                        style = TextStyle(
                            fontFamily = JetBrainsMonoFontFamily,
                            fontSize = 13.sp,
                            lineHeight = 20.sp,
                            color = JarvishTextMuted,
                        ),
                    )
                }
                BasicTextField(
                    value = content,
                    onValueChange = onContentChanged,
                    textStyle = TextStyle(
                        fontFamily = JetBrainsMonoFontFamily,
                        fontSize = 13.sp,
                        lineHeight = 20.sp,
                        color = JarvishTextPrimary,
                    ),
                    cursorBrush = SolidColor(JarvishActionBlue),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("canvas_editor_input"),
                )
            }
        }
    }
}

@Composable
private fun CanvasPreviewPane(
    content: String,
    modifier: Modifier = Modifier,
) {
    val highlighted = remember(content) { highlightSnippet(content) }
    val scrollState = rememberScrollState()

    Column(
        modifier = modifier
            .background(JarvishBackground)
            .padding(14.dp),
    ) {
        Text(
            text = stringResource(R.string.canvas_tab_preview).uppercase(),
            style = MaterialTheme.typography.labelSmall,
            color = JarvishTextSecondary,
            modifier = Modifier.padding(bottom = 8.dp),
        )
        Surface(
            shape = RoundedCornerShape(16.dp),
            color = JarvishSurfaceVariant,
            border = BorderStroke(1.dp, JarvishBorderLight),
            modifier = Modifier.fillMaxSize(),
        ) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .verticalScroll(scrollState)
                    .padding(14.dp),
            ) {
                Text(
                    text = if (content.isBlank()) {
                        AnnotatedString(stringResource(R.string.canvas_empty_title))
                    } else {
                        highlighted
                    },
                    style = TextStyle(
                        fontFamily = JetBrainsMonoFontFamily,
                        fontSize = 13.sp,
                        lineHeight = 21.sp,
                        color = JarvishTextPrimary,
                    ),
                )
            }
        }
    }
}

private val kotlinKeywords = setOf(
    "fun", "val", "var", "class", "data", "object", "return",
    "if", "else", "when", "for", "while", "import", "package",
    "true", "false", "null", "String", "Boolean", "Int", "Float", "Double",
)

private fun highlightSnippet(source: String): AnnotatedString = buildAnnotatedString {
    append(source)
    // Comments
    Regex("//.*").findAll(source).forEach { match ->
        addStyle(
            style = SpanStyle(color = CodeCommentGray),
            start = match.range.first,
            end = match.range.last + 1,
        )
    }
    // Strings
    Regex("\"[^\"]*\"").findAll(source).forEach { match ->
        addStyle(
            style = SpanStyle(color = CodeStringCyan),
            start = match.range.first,
            end = match.range.last + 1,
        )
    }
    // Keywords
    Regex("\\b(${kotlinKeywords.joinToString("|")})\\b").findAll(source).forEach { match ->
        addStyle(
            style = SpanStyle(color = CodeKeywordBlue, fontWeight = FontWeight.Medium),
            start = match.range.first,
            end = match.range.last + 1,
        )
    }
    // Numbers
    Regex("\\b\\d+(\\.\\d+)?\\b").findAll(source).forEach { match ->
        addStyle(
            style = SpanStyle(color = CodeNumberAmber),
            start = match.range.first,
            end = match.range.last + 1,
        )
    }
}
