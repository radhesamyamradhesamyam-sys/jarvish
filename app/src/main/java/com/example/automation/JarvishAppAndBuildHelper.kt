package com.example.automation

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import java.io.File
import java.util.Locale
import kotlin.math.max
import kotlin.math.min

/**
 * Fuzzy installed-app launcher (`PackageManager`) and quick "Code & Build Workspace" helper
 * that saves starter code files safely inside the app's private workspace directory and copies
 * ready-to-build snippets directly to the clipboard.
 */
class JarvishAppAndBuildHelper(context: Context) {

    private val appContext = context.applicationContext

    /**
     * Launches the best matching installed app using exact, prefix, substring, token,
     * and Levenshtein fuzzy matching. Returns the launched app's display label or null.
     */
    fun launchAppByFuzzyName(rawName: String): String? {
        val query = rawName.trim().lowercase(Locale.ROOT)
        if (query.length < 2) return null

        val pm = appContext.packageManager
        val mainIntent = Intent(Intent.ACTION_MAIN).apply {
            addCategory(Intent.CATEGORY_LAUNCHER)
        }
        val candidates = runCatching { pm.queryIntentActivities(mainIntent, 0) }
            .getOrDefault(emptyList())

        var bestLabel: String? = null
        var bestPackage: String? = null
        var bestScore = 0

        for (info in candidates) {
            val label = info.loadLabel(pm)?.toString()?.trim().orEmpty()
            if (label.isEmpty()) continue
            val lower = label.lowercase(Locale.ROOT)
            val score = computeMatchScore(query, lower)
            if (score > bestScore) {
                bestScore = score
                bestLabel = label
                bestPackage = info.activityInfo.packageName
            }
        }

        if (bestScore < MIN_FUZZY_SCORE || bestPackage == null) return null
        val launchIntent = pm.getLaunchIntentForPackage(bestPackage) ?: return null
        launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return if (runCatching { appContext.startActivity(launchIntent) }.isSuccess) {
            bestLabel
        } else {
            null
        }
    }

    /**
     * Generates a clean starter code file safely inside `filesDir/jarvish_workspace/`
     * and optionally copies the snippet to the clipboard.
     */
    fun createStarterProjectFile(
        templateType: String = TEMPLATE_COMPOSE,
        customFileName: String? = null,
        copyToClipboard: Boolean = true,
    ): File? {
        val (defaultName, code) = getStarterSnippet(templateType)
        val safeName = sanitizeFileName(customFileName?.takeIf { it.isNotBlank() } ?: defaultName)
        val workspaceDir = File(appContext.filesDir, WORKSPACE_DIR_NAME).apply { mkdirs() }
        val target = File(workspaceDir, safeName).canonicalFile
        val rootCanonical = workspaceDir.canonicalFile
        if (!target.path.startsWith(rootCanonical.path + File.separator)) return null

        return runCatching {
            target.writeText(code, Charsets.UTF_8)
            if (copyToClipboard) {
                copySnippetToClipboard(safeName, code)
            }
            target
        }.getOrNull()
    }

    fun listWorkspaceFiles(): List<File> {
        val workspaceDir = File(appContext.filesDir, WORKSPACE_DIR_NAME)
        if (!workspaceDir.exists()) return emptyList()
        return workspaceDir.listFiles()?.filter { it.isFile }?.sortedBy { it.name }.orEmpty()
    }

    fun copySnippetToClipboard(label: String, code: String): Boolean {
        val cm = appContext.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
            ?: return false
        cm.setPrimaryClip(ClipData.newPlainText(label, code))
        return true
    }

    /**
     * Saves a code snippet cleanly into `filesDir/jarvish_workspace/` with a safe extension
     * (zero broad storage permissions required).
     */
    fun saveCodeFile(
        language: String,
        code: String,
        customFileName: String? = null,
    ): File? {
        val ext = when (language.trim().lowercase(Locale.ROOT)) {
            "kotlin", "kt" -> "kt"
            "java" -> "java"
            "python", "py" -> "py"
            "javascript", "js" -> "js"
            "typescript", "ts" -> "ts"
            "html", "htm" -> "html"
            "css" -> "css"
            "xml" -> "xml"
            "json" -> "json"
            "sql" -> "sql"
            "bash", "sh" -> "sh"
            else -> "txt"
        }
        val defaultName = "jarvish_snippet_${System.currentTimeMillis() % 10000}.$ext"
        val safeName = sanitizeFileName(customFileName?.takeIf { it.isNotBlank() } ?: defaultName)
        val workspaceDir = File(appContext.filesDir, WORKSPACE_DIR_NAME).apply { mkdirs() }
        val target = File(workspaceDir, safeName).canonicalFile
        val rootCanonical = workspaceDir.canonicalFile
        if (!target.path.startsWith(rootCanonical.path + File.separator)) return null

        return runCatching {
            target.writeText(code, Charsets.UTF_8)
            target
        }.getOrNull()
    }

    fun getStarterSnippet(templateType: String): Pair<String, String> {
        return when (templateType.lowercase(Locale.ROOT)) {
            TEMPLATE_PYTHON -> "jarvish_worker.py" to PYTHON_STARTER
            TEMPLATE_WEB -> "index.html" to WEB_STARTER
            else -> "JarvishStarterScreen.kt" to COMPOSE_STARTER
        }
    }

    private fun computeMatchScore(query: String, label: String): Int {
        if (label == query) return 100
        if (label.startsWith(query)) return 90
        if (label.contains(query)) return 75
        if (query.contains(label) && label.length >= 3) return 68

        val queryTokens = query.split(SPACE_REGEX).filter { it.length >= 2 }
        val labelTokens = label.split(SPACE_REGEX).filter { it.length >= 2 }
        if (queryTokens.isNotEmpty() && labelTokens.any { lt -> queryTokens.any { qt -> lt.startsWith(qt) } }) {
            return 62
        }

        val maxLen = max(query.length, label.length).coerceAtLeast(1)
        val dist = levenshtein(query, label)
        val similarity = ((1.0 - dist.toDouble() / maxLen) * 70.0).toInt()
        return similarity.coerceAtLeast(0)
    }

    private fun levenshtein(a: String, b: String): Int {
        val m = a.length
        val n = b.length
        val prev = IntArray(n + 1) { it }
        val curr = IntArray(n + 1)
        for (i in 1..m) {
            curr[0] = i
            for (j in 1..n) {
                val cost = if (a[i - 1] == b[j - 1]) 0 else 1
                curr[j] = min(
                    min(curr[j - 1] + 1, prev[j] + 1),
                    prev[j - 1] + cost,
                )
            }
            System.arraycopy(curr, 0, prev, 0, n + 1)
        }
        return prev[n]
    }

    private fun sanitizeFileName(raw: String): String {
        val base = raw.trim()
            .substringAfterLast('/')
            .substringAfterLast('\\')
            .replace(Regex("[^A-Za-z0-9._-]"), "_")
        return base.ifBlank { "JarvishStarterScreen.kt" }.take(64)
    }

    companion object {
        const val WORKSPACE_DIR_NAME = "jarvish_workspace"
        const val TEMPLATE_COMPOSE = "compose"
        const val TEMPLATE_PYTHON = "python"
        const val TEMPLATE_WEB = "web"
        private const val MIN_FUZZY_SCORE = 46
        private val SPACE_REGEX = Regex("\\s+")

        private val COMPOSE_STARTER = """
            package com.example.workspace

            import androidx.compose.foundation.layout.Box
            import androidx.compose.foundation.layout.fillMaxSize
            import androidx.compose.material3.MaterialTheme
            import androidx.compose.material3.Text
            import androidx.compose.runtime.Composable
            import androidx.compose.ui.Alignment
            import androidx.compose.ui.Modifier

            @Composable
            fun JarvishStarterScreen() {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text(text = "Jarvish Workspace Ready", style = MaterialTheme.typography.headlineSmall)
                }
            }
        """.trimIndent()

        private val PYTHON_STARTER = """
            def main():
                print("Jarvish workspace automation ready.")

            if __name__ == "__main__":
                main()
        """.trimIndent()

        private val WEB_STARTER = """
            <!doctype html>
            <html lang="en">
            <head><meta charset="utf-8"><title>Jarvish Workspace</title></head>
            <body><h1>Jarvish Workspace Ready</h1></body>
            </html>
        """.trimIndent()
    }
}
