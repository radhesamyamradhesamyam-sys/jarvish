package com.example.ui.components

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.BookmarkAdded
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Public
import androidx.compose.material.icons.rounded.Save
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.R
import com.example.automation.JarvishAppAndBuildHelper
import com.example.services.JarvishNotifier
import com.example.ui.theme.CodeCommentGray
import com.example.ui.theme.CodeKeywordBlue
import com.example.ui.theme.CodeNumberAmber
import com.example.ui.theme.CodeStringCyan
import com.example.ui.theme.JarvishHudColors
import kotlinx.coroutines.delay
import java.util.Locale

sealed interface AssistantMessageSegment {
    data class PlainText(val text: String) : AssistantMessageSegment
    data class CodeBlock(val language: String, val code: String) : AssistantMessageSegment
}

data class GroundingSource(
    val title: String,
    val url: String,
)

private val CODE_FENCE_REGEX = Regex("```([A-Za-z0-9_+#.-]*)\\s*\\n([\\s\\S]*?)```")
private val OPEN_CODE_FENCE_REGEX = Regex("```([A-Za-z0-9_+#.-]*)\\s*\\n([\\s\\S]+)$")
private val SOURCE_LINE_REGEX = Regex("^(?:[•\\-*]|\\d+[.)])\\s*(.+?)\\s*[—–-]\\s*(https?://\\S+)\\s*$")
private val MD_SOURCE_LINE_REGEX = Regex("^(?:[•\\-*]|\\d+[.)])\\s*\\[([^\\]]+)]\\((https?://[^)\\s]+)\\)\\s*$")
private val STRING_LITERAL_REGEX = Regex("\"[^\"\\\\]*(?:\\\\.[^\"\\\\]*)*\"|'[^'\\\\]*(?:\\\\.[^'\\\\]*)*'")
private val NUMBER_LITERAL_REGEX = Regex("\\b\\d+(?:\\.\\d+)?[fFL]?\\b")
private val KEYWORD_REGEX = Regex(
    "\\b(fun|val|var|class|object|interface|data|sealed|enum|return|if|else|when|for|while|import|package|" +
        "def|from|async|await|try|catch|finally|public|private|protected|void|int|String|boolean|true|false|null|" +
        "const|let|function|export|DOCTYPE|html|head|body)\\b",
)

fun extractSourcesBlock(content: String): Pair<String, List<GroundingSource>> {
    val lines = content.lines()
    val headerIdx = lines.indexOfLast { line ->
        val t = line.trim().lowercase(Locale.ROOT)
        t == "sources:" || t == "स्रोत:"
    }
    if (headerIdx == -1) return content to emptyList()
    val parsedSources = mutableListOf<GroundingSource>()
    val seenUrls = HashSet<String>()
    for (i in (headerIdx + 1) until lines.size) {
        val rawLine = lines[i].trim()
        if (rawLine.isEmpty()) continue
        val mdMatch = MD_SOURCE_LINE_REGEX.matchEntire(rawLine)
        val dashMatch = SOURCE_LINE_REGEX.matchEntire(rawLine)
        val title: String
        val url: String
        when {
            mdMatch != null -> {
                title = mdMatch.groupValues[1].trim()
                url = mdMatch.groupValues[2].trim()
            }
            dashMatch != null -> {
                title = dashMatch.groupValues[1].trim()
                url = dashMatch.groupValues[2].trim()
            }
            else -> continue
        }
        if ((url.startsWith("https://") || url.startsWith("http://")) && seenUrls.add(url)) {
            parsedSources.add(GroundingSource(title = title.ifBlank { url }, url = url))
        }
    }
    if (parsedSources.isEmpty()) return content to emptyList()
    val body = lines.subList(0, headerIdx).joinToString("\n").trimEnd()
    return body to parsedSources
}

fun parseAssistantSegments(content: String): List<AssistantMessageSegment> {
    if (!content.contains("```")) {
        return listOf(AssistantMessageSegment.PlainText(content))
    }
    val segments = mutableListOf<AssistantMessageSegment>()
    var cursor = 0
    for (match in CODE_FENCE_REGEX.findAll(content)) {
        if (match.range.first > cursor) {
            val before = content.substring(cursor, match.range.first).trim()
            if (before.isNotEmpty()) {
                segments.add(AssistantMessageSegment.PlainText(before))
            }
        }
        val lang = match.groupValues[1].trim()
        val code = match.groupValues[2].trimEnd()
        if (code.isNotBlank()) {
            segments.add(AssistantMessageSegment.CodeBlock(lang, code))
        }
        cursor = match.range.last + 1
    }
    if (cursor < content.length) {
        val remaining = content.substring(cursor)
        val openMatch = OPEN_CODE_FENCE_REGEX.find(remaining)
        if (openMatch != null) {
            val before = remaining.substring(0, openMatch.range.first).trim()
            if (before.isNotEmpty()) {
                segments.add(AssistantMessageSegment.PlainText(before))
            }
            val code = openMatch.groupValues[2].trimEnd()
            if (code.isNotBlank()) {
                segments.add(AssistantMessageSegment.CodeBlock(openMatch.groupValues[1].trim(), code))
            }
        } else {
            val after = remaining.trim()
            if (after.isNotEmpty()) {
                segments.add(AssistantMessageSegment.PlainText(after))
            }
        }
    }
    return if (segments.isEmpty()) listOf(AssistantMessageSegment.PlainText(content)) else segments
}

/**
 * Interactive syntax-highlighted Code Card with one-tap Copy and Save buttons
 * rendered inside assistant chat bubbles whenever a reply contains fenced code blocks.
 */
@Composable
fun JarvishCodeCard(
    language: String,
    code: String,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val palette = JarvishHudColors
    val appHelper = remember(context) { JarvishAppAndBuildHelper(context) }

    var copied by remember(code) { mutableStateOf(false) }
    var savedLabel by remember(code) { mutableStateOf<String?>(null) }

    LaunchedEffect(copied) {
        if (copied) {
            delay(1800L)
            copied = false
        }
    }

    val defaultLang = stringResource(R.string.code_card_default_lang)
    val displayLang = language.trim().uppercase(Locale.ROOT).ifBlank { defaultLang }
    val highlighted = remember(code, palette.textPrimary) {
        highlightCodeSnippet(code, palette.textPrimary)
    }

    Surface(
        modifier = modifier
            .fillMaxWidth()
            .testTag("interactive_code_card"),
        shape = RoundedCornerShape(14.dp),
        color = if (palette.isDark) palette.background else palette.surfaceElevated,
        border = BorderStroke(1.dp, palette.glassBorderStrong.copy(alpha = 0.55f)),
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            // Header bar with language badge + one-tap Copy & Save buttons (48dp touch targets)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(palette.surfaceGlass)
                    .padding(start = 12.dp, end = 4.dp, top = 2.dp, bottom = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Surface(
                    shape = RoundedCornerShape(8.dp),
                    color = palette.accentSoft,
                ) {
                    Text(
                        text = displayLang,
                        style = MaterialTheme.typography.labelSmall.copy(
                            fontFamily = FontFamily.Monospace,
                            fontWeight = FontWeight.SemiBold,
                            letterSpacing = 0.6.sp,
                        ),
                        color = palette.accentCyan,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                    )
                }

                Row(verticalAlignment = Alignment.CenterVertically) {
                    TextButton(
                        onClick = {
                            if (appHelper.copySnippetToClipboard("Jarvish $displayLang Code", code)) {
                                com.example.util.JarvishClipboardHelper.markInternalCopy(code)
                                copied = true
                            }
                        },
                        modifier = Modifier.testTag("code_card_copy_button"),
                    ) {
                        Icon(
                            imageVector = if (copied) Icons.Rounded.Check else Icons.Rounded.ContentCopy,
                            contentDescription = stringResource(R.string.code_card_copy),
                            tint = if (copied) palette.success else palette.textSecondary,
                            modifier = Modifier.size(16.dp),
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                        Text(
                            text = stringResource(if (copied) R.string.code_card_copied else R.string.code_card_copy),
                            style = MaterialTheme.typography.labelMedium,
                            color = if (copied) palette.success else palette.textPrimary,
                        )
                    }

                    TextButton(
                        onClick = {
                            val file = appHelper.saveCodeFile(language = language, code = code)
                            if (file != null) {
                                savedLabel = file.name
                                JarvishNotifier.notifyTaskComplete(
                                    context = context,
                                    title = JarvishNotifier.DEFAULT_TITLE,
                                    body = "Saved ${file.name} in workspace.",
                                    playReadySound = true,
                                )
                            }
                        },
                        modifier = Modifier.testTag("code_card_save_button"),
                    ) {
                        Icon(
                            imageVector = if (savedLabel != null) Icons.Rounded.BookmarkAdded else Icons.Rounded.Save,
                            contentDescription = stringResource(R.string.code_card_save),
                            tint = if (savedLabel != null) palette.success else palette.accentCyan,
                            modifier = Modifier.size(16.dp),
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                        Text(
                            text = stringResource(if (savedLabel != null) R.string.code_card_saved else R.string.code_card_save),
                            style = MaterialTheme.typography.labelMedium,
                            color = if (savedLabel != null) palette.success else palette.accentCyan,
                        )
                    }
                }
            }

            // Scrollable monospace syntax-highlighted code body
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 12.dp, vertical = 10.dp),
            ) {
                Text(
                    text = highlighted,
                    style = MaterialTheme.typography.bodySmall.copy(
                        fontFamily = FontFamily.Monospace,
                        fontSize = 12.5.sp,
                        lineHeight = 19.sp,
                    ),
                )
            }
        }
    }
}

private fun highlightCodeSnippet(code: String, baseColor: androidx.compose.ui.graphics.Color): AnnotatedString {
    return buildAnnotatedString {
        append(code)
        addStyle(SpanStyle(color = baseColor), 0, code.length)

        // Keywords
        for (match in KEYWORD_REGEX.findAll(code)) {
            addStyle(
                SpanStyle(color = CodeKeywordBlue, fontWeight = FontWeight.SemiBold),
                match.range.first,
                match.range.last + 1,
            )
        }
        // Numbers
        for (match in NUMBER_LITERAL_REGEX.findAll(code)) {
            addStyle(SpanStyle(color = CodeNumberAmber), match.range.first, match.range.last + 1)
        }
        // Strings
        for (match in STRING_LITERAL_REGEX.findAll(code)) {
            addStyle(SpanStyle(color = CodeStringCyan), match.range.first, match.range.last + 1)
        }
        // Single-line comments (// and #) override inner colors cleanly
        var lineStart = 0
        for (line in code.split('\n')) {
            val slashIdx = line.indexOf("//")
            val hashIdx = if (line.trimStart().startsWith("#")) line.indexOf('#') else -1
            val commentIdx = when {
                slashIdx >= 0 && hashIdx >= 0 -> minOf(slashIdx, hashIdx)
                slashIdx >= 0 -> slashIdx
                else -> hashIdx
            }
            if (commentIdx >= 0) {
                addStyle(
                    SpanStyle(color = CodeCommentGray),
                    lineStart + commentIdx,
                    lineStart + line.length,
                )
            }
            lineStart += line.length + 1
        }
    }
}

/**
 * Clickable Google Search grounding source chips displayed beneath assistant replies.
 * Safely opens only http/https URIs and enforces 48.dp touch targets.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun JarvishSourcesSection(
    sources: List<GroundingSource>,
    modifier: Modifier = Modifier,
) {
    if (sources.isEmpty()) return
    val context = LocalContext.current
    val palette = JarvishHudColors

    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(top = 6.dp)
            .testTag("assistant_sources_section"),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text(
            text = stringResource(R.string.sources_header),
            style = MaterialTheme.typography.labelSmall.copy(
                fontWeight = FontWeight.SemiBold,
                letterSpacing = 0.4.sp,
            ),
            color = palette.textMuted,
        )
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            sources.forEachIndexed { idx, source ->
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = palette.accentSoft,
                    border = BorderStroke(1.dp, palette.glassBorder),
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .widthIn(max = 260.dp)
                        .clickable {
                            val parsed = runCatching { Uri.parse(source.url) }.getOrNull()
                            val scheme = parsed?.scheme?.lowercase(Locale.ROOT)
                            if (parsed != null && (scheme == "https" || scheme == "http")) {
                                runCatching {
                                    context.startActivity(
                                        Intent(Intent.ACTION_VIEW, parsed).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                                    )
                                }
                            }
                        }
                        .testTag("source_link_chip_$idx"),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Public,
                            contentDescription = null,
                            tint = palette.accentCyan,
                            modifier = Modifier.size(16.dp),
                        )
                        Text(
                            text = source.title,
                            style = MaterialTheme.typography.labelMedium,
                            color = palette.textPrimary,
                            maxLines = 1,
                            overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false),
                        )
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.OpenInNew,
                            contentDescription = stringResource(R.string.cd_open_source_link),
                            tint = palette.textMuted,
                            modifier = Modifier.size(14.dp),
                        )
                    }
                }
            }
        }
    }
}

