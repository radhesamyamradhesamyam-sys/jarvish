package com.example.util

import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.util.Patterns

data class ClipboardSnippet(
    val rawText: String,
    val isUrl: Boolean,
    val extractedUrl: String?,
    val preview: String,
    val contentHash: Int,
)

/**
 * Play-policy compliant on-demand clipboard helper:
 * Inspects primaryClip only when Jarvish is in the foreground (onResume) or when the user
 * asks via voice/tap. Detects URLs and meaningful text for quick Open, Summarize, or Save actions.
 */
object JarvishClipboardHelper {

    @Volatile
    private var lastDismissedHash: Int = 0

    @Volatile
    private var lastInternalCopyHash: Int = 0

    fun markInternalCopy(text: String) {
        lastInternalCopyHash = text.trim().hashCode()
    }

    fun dismissSnippet(snippet: ClipboardSnippet) {
        lastDismissedHash = snippet.contentHash
    }

    fun readCurrentSnippet(
        context: Context,
        ignoreDismissed: Boolean = false,
    ): ClipboardSnippet? {
        return runCatching {
            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                ?: return null
            if (!cm.hasPrimaryClip()) return null
            val clip = cm.primaryClip ?: return null
            if (clip.itemCount <= 0) return null
            val text = clip.getItemAt(0)?.coerceToText(context)?.toString()?.trim().orEmpty()
            if (text.length < 3) return null

            val hash = text.hashCode()
            if (!ignoreDismissed && (hash == lastDismissedHash || hash == lastInternalCopyHash)) {
                return null
            }

            val url = extractUrl(text)
            val preview = text
                .replace(Regex("\\s+"), " ")
                .take(120)

            ClipboardSnippet(
                rawText = text.take(4000),
                isUrl = url != null,
                extractedUrl = url,
                preview = preview,
                contentHash = hash,
            )
        }.getOrNull()
    }

    fun extractUrl(text: String): String? {
        val matcher = Patterns.WEB_URL.matcher(text)
        if (!matcher.find()) return null
        var candidate = matcher.group()?.trim().orEmpty()
        candidate = candidate.trimEnd('.', ',', ')', ']', ';', '"', '\'')
        if (candidate.isBlank()) return null
        if (!candidate.startsWith("http://", ignoreCase = true) &&
            !candidate.startsWith("https://", ignoreCase = true)
        ) {
            candidate = "https://$candidate"
        }
        return candidate
    }

    fun openUrl(context: Context, rawUrl: String): Boolean {
        val normalized = if (
            rawUrl.startsWith("http://", ignoreCase = true) ||
            rawUrl.startsWith("https://", ignoreCase = true)
        ) {
            rawUrl
        } else {
            "https://$rawUrl"
        }
        return runCatching {
            val intent = Intent(Intent.ACTION_VIEW, Uri.parse(normalized)).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
            true
        }.getOrDefault(false)
    }
}
