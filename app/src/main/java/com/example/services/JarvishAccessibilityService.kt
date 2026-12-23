package com.example.services

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Path
import android.graphics.Rect
import android.net.Uri
import android.os.Bundle
import android.util.Log
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import com.example.UshaSystemPermissions
import com.example.util.JarvishClipboardHelper

/**
 * Autonomous screen-control AccessibilityService for Jarvish:
 * - Simultaneous 2-to-5 finger multi-touch taps, holds, and swipes via GestureDescription.
 * - Visible URL detection (http/https), Clipboard copy, and safe direct link opening.
 * - Auto-click via `findAccessibilityNodeInfosByText` and text/code injection via `ACTION_SET_TEXT`.
 */
class JarvishAccessibilityService : AccessibilityService() {

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        Log.i(TAG, "JarvishAccessibilityService connected")
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        // Execute any pending YouTube auto-play or WhatsApp auto-send actions cleanly
        com.example.actions.JarvishAutoAccessibilityBridge.onScreenUpdated(this)
    }

    override fun onInterrupt() {
        Log.w(TAG, "JarvishAccessibilityService interrupted")
    }

    override fun onUnbind(intent: Intent?): Boolean {
        if (instance === this) instance = null
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        if (instance === this) instance = null
        super.onDestroy()
    }

    /**
     * Collects visible text and content descriptions from the currently active external app window.
     */
    fun readScreenText(maxItems: Int = 60): List<String> {
        val root = rootInActiveWindow ?: return emptyList()
        val collected = LinkedHashSet<String>()
        traverseText(root, collected, maxItems)
        return collected.toList()
    }

    /**
     * Returns all visible screen text joined into one readable string with friendly fallback messages.
     */
    fun readAllScreenText(maxItems: Int = 80): String {
        rootInActiveWindow ?: return "Sir, abhi screen ka content access nahi ho paa raha."
        val items = readScreenText(maxItems)
        return if (items.isEmpty()) {
            "Screen par koi padhne layak text nahi mila."
        } else {
            items.joinToString(separator = ". ").trim()
        }
    }

    private fun traverseText(
        node: AccessibilityNodeInfo?,
        out: MutableSet<String>,
        maxItems: Int,
    ) {
        if (node == null || out.size >= maxItems) return
        val label = node.text?.toString()?.trim()
            ?.takeIf { it.isNotEmpty() }
            ?: node.contentDescription?.toString()?.trim()?.takeIf { it.isNotEmpty() }
        if (label != null) {
            out.add(label)
        }
        for (i in 0 until node.childCount) {
            if (out.size >= maxItems) break
            traverseText(node.getChild(i), out, maxItems)
        }
    }

    /**
     * Scans visible AccessibilityNodeInfo nodes on the current screen for http:// or https:// URLs.
     */
    fun findVisibleUrls(maxItems: Int = 20): List<String> {
        val root = rootInActiveWindow ?: return emptyList()
        val urls = LinkedHashSet<String>()
        traverseUrls(root, urls, maxItems)
        return urls.toList()
    }

    private fun traverseUrls(
        node: AccessibilityNodeInfo?,
        out: MutableSet<String>,
        maxItems: Int,
    ) {
        if (node == null || out.size >= maxItems) return
        val candidates = listOfNotNull(
            node.text?.toString(),
            node.contentDescription?.toString(),
            node.hintText?.toString(),
        )
        for (text in candidates) {
            URL_REGEX.findAll(text).forEach { match ->
                var cleaned = match.value.trimEnd('.', ',', ';', ')', ']', '"', '\'')
                if (!cleaned.startsWith("http://", ignoreCase = true) &&
                    !cleaned.startsWith("https://", ignoreCase = true)
                ) {
                    cleaned = "https://$cleaned"
                }
                if (isSafeWebUrl(cleaned) && out.size < maxItems) {
                    out.add(cleaned)
                }
            }
        }
        for (i in 0 until node.childCount) {
            if (out.size >= maxItems) break
            traverseUrls(node.getChild(i), out, maxItems)
        }
    }

    /**
     * Finds the first visible URL on screen (http/https or bare domains like .com/.in) and copies it to ClipboardManager.
     */
    fun copyFirstVisibleLinkToClipboard(): String? {
        val url = findVisibleUrls(maxItems = 1).firstOrNull() ?: return null
        val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return null
        JarvishClipboardHelper.markInternalCopy(url)
        clipboard.setPrimaryClip(ClipData.newPlainText("Jarvish Link", url))
        return url
    }

    fun copyFirstVisibleLink(): String? = copyFirstVisibleLinkToClipboard()

    /**
     * Finds the first visible http/https URL on screen and opens it safely in the browser/app handler.
     */
    fun openFirstVisibleLink(): String? {
        val url = findVisibleUrls(maxItems = 1).firstOrNull() ?: return null
        if (!isSafeWebUrl(url)) return null
        return runCatching {
            val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            startActivity(intent)
            url
        }.getOrNull()
    }

    /**
     * Clicks the first node matching the given text using `findAccessibilityNodeInfosByText`,
     * falling back to recursive contentDescription search and a GestureDescription tap.
     */
    fun clickNodeByText(query: String): Boolean {
        val root = rootInActiveWindow ?: return false
        val trimmed = query.trim()
        if (trimmed.isEmpty()) return false

        val directMatches = runCatching { root.findAccessibilityNodeInfosByText(trimmed) }
            .getOrDefault(emptyList())
        val target = directMatches.firstOrNull()
            ?: findMatchingNode(root, trimmed.lowercase())
            ?: return false

        var clickable: AccessibilityNodeInfo? = target
        while (clickable != null && !clickable.isClickable) {
            clickable = clickable.parent
        }
        if (clickable != null && clickable.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
            return true
        }
        val rect = Rect()
        target.getBoundsInScreen(rect)
        return if (!rect.isEmpty) {
            performTap(rect.exactCenterX(), rect.exactCenterY())
        } else {
            false
        }
    }

    /**
     * Enters text or code into the currently focused editable field or the first editable node
     * matching [fieldHint] via `ACTION_SET_TEXT`.
     */
    fun typeTextInFocusedOrMatchingField(text: String, fieldHint: String? = null): Boolean {
        val root = rootInActiveWindow ?: return false
        val focused = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
        val target = focused?.takeIf { it.isEditable }
            ?: findEditableNode(root, fieldHint?.lowercase())
            ?: return false

        val args = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
        }
        return target.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
    }

    fun clickByText(targetText: String): Boolean = clickNodeByText(targetText)

    fun typeTextInFocusedField(textToType: String): Boolean =
        typeTextInFocusedOrMatchingField(textToType)

    fun injectText(text: String): Boolean = typeTextInFocusedOrMatchingField(text)

    /**
     * Scrolls the active screen forward (down) or backward (up).
     */
    fun scrollScreen(forward: Boolean): Boolean {
        val root = rootInActiveWindow ?: return false
        val scrollable = findScrollableNode(root)
        val action = if (forward) {
            AccessibilityNodeInfo.ACTION_SCROLL_FORWARD
        } else {
            AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
        }
        if (scrollable != null && scrollable.performAction(action)) {
            return true
        }
        val w = resources.displayMetrics.widthPixels.toFloat()
        val h = resources.displayMetrics.heightPixels.toFloat()
        val startY = if (forward) h * 0.72f else h * 0.28f
        val endY = if (forward) h * 0.28f else h * 0.72f
        val path = Path().apply {
            moveTo(w / 2f, startY)
            lineTo(w / 2f, endY)
        }
        return performMultiTouchGesture(listOf(path to 320L))
    }

    fun performBack(): Boolean = performGlobalAction(GLOBAL_ACTION_BACK)

    fun performHome(): Boolean = performGlobalAction(GLOBAL_ACTION_HOME)

    fun openRecents(): Boolean = performGlobalAction(GLOBAL_ACTION_RECENTS)

    fun goBack(): Boolean = performBack()

    fun goHome(): Boolean = performHome()

    /**
     * Dispatches a single tap gesture at screen coordinates (x, y).
     */
    fun performTap(x: Float, y: Float, durationMs: Long = 90L): Boolean {
        val path = Path().apply { moveTo(x, y) }
        return performMultiTouchGesture(listOf(path to durationMs))
    }

    fun tapAt(x: Float, y: Float, durationMs: Long = 90L): Boolean =
        performTap(x, y, durationMs)

    /**
     * Dispatches a smooth directional swipe/scroll gesture from (startX, startY) to (endX, endY).
     */
    fun swipe(
        startX: Float,
        startY: Float,
        endX: Float,
        endY: Float,
        durationMs: Long = 320L,
    ): Boolean = performMultiFingerSwipe(
        startPoints = listOf(startX to startY),
        endPoints = listOf(endX to endY),
        durationMs = durationMs,
    )

    /**
     * Dispatches a simultaneous multi-touch tap/hold gesture across 1..5 screen points.
     */
    fun multiTouchGesture(
        pointsList: List<Pair<Float, Float>>,
        durationMs: Long = 90L,
    ): Boolean = performMultiFingerTap(pointsList, durationMs)

    /**
     * Simultaneous 2-to-5 finger tap gesture using parallel StrokeDescription paths.
     */
    fun performMultiFingerTap(
        points: List<Pair<Float, Float>>,
        durationMs: Long = 90L,
    ): Boolean {
        val clampedPoints = points.take(MAX_SIMULTANEOUS_FINGERS)
        if (clampedPoints.isEmpty()) return false
        val strokes = clampedPoints.map { (x, y) ->
            Path().apply { moveTo(x, y) } to durationMs.coerceIn(20L, 10_000L)
        }
        return performMultiTouchGesture(strokes)
    }

    /**
     * Simultaneous 2-to-5 finger press-and-hold gesture.
     */
    fun performMultiFingerHold(
        points: List<Pair<Float, Float>>,
        holdMs: Long = 600L,
    ): Boolean = performMultiFingerTap(points, durationMs = holdMs.coerceIn(200L, 5_000L))

    /**
     * Simultaneous 2-to-5 finger parallel swipe gesture from [startPoints] to [endPoints].
     */
    fun performMultiFingerSwipe(
        startPoints: List<Pair<Float, Float>>,
        endPoints: List<Pair<Float, Float>>,
        durationMs: Long = 320L,
    ): Boolean {
        val count = minOf(startPoints.size, endPoints.size, MAX_SIMULTANEOUS_FINGERS)
        if (count <= 0) return false
        val strokes = (0 until count).map { i ->
            val (sx, sy) = startPoints[i]
            val (ex, ey) = endPoints[i]
            Path().apply {
                moveTo(sx, sy)
                lineTo(ex, ey)
            } to durationMs.coerceIn(50L, 5_000L)
        }
        return performMultiTouchGesture(strokes)
    }

    /**
     * Simultaneous two-finger pinch gesture using dual StrokeDescription paths.
     */
    fun performPinchGesture(zoomIn: Boolean): Boolean {
        val w = resources.displayMetrics.widthPixels.toFloat()
        val h = resources.displayMetrics.heightPixels.toFloat()
        val cx = w / 2f
        val cy = h / 2f
        val near = minOf(w, h) * 0.12f
        val far = minOf(w, h) * 0.36f

        val starts = if (zoomIn) {
            listOf((cx - near) to cy, (cx + near) to cy)
        } else {
            listOf((cx - far) to cy, (cx + far) to cy)
        }
        val ends = if (zoomIn) {
            listOf((cx - far) to cy, (cx + far) to cy)
        } else {
            listOf((cx - near) to cy, (cx + near) to cy)
        }
        return performMultiFingerSwipe(starts, ends, durationMs = 360L)
    }

    /**
     * Convenience overload accepting raw `[x, y]` coordinate pairs for simultaneous multi-touch taps.
     */
    fun performMultiTouch(points: Array<FloatArray>, durationMs: Long = 90L): Boolean {
        val mapped = points
            .filter { it.size >= 2 }
            .map { it[0] to it[1] }
        return performMultiFingerTap(mapped, durationMs)
    }

    /**
     * Executes simultaneous multi-touch strokes via GestureDescription.
     * Supports 1..5 concurrent fingers via StrokeDescription paths.
     */
    fun performMultiTouchGesture(strokes: List<Pair<Path, Long>>): Boolean {
        if (strokes.isEmpty()) return false
        val builder = GestureDescription.Builder()
        strokes.take(MAX_SIMULTANEOUS_FINGERS).forEach { (path, durationMs) ->
            builder.addStroke(
                GestureDescription.StrokeDescription(path, 0L, durationMs.coerceAtLeast(1L)),
            )
        }
        return dispatchGesture(builder.build(), null, null)
    }

    private fun isSafeWebUrl(url: String): Boolean {
        val uri = runCatching { Uri.parse(url) }.getOrNull() ?: return false
        val scheme = uri.scheme?.lowercase() ?: return false
        return (scheme == "http" || scheme == "https") && !uri.host.isNullOrBlank()
    }

    private fun findMatchingNode(node: AccessibilityNodeInfo, query: String): AccessibilityNodeInfo? {
        val text = node.text?.toString()?.lowercase().orEmpty()
        val desc = node.contentDescription?.toString()?.lowercase().orEmpty()
        if (text.contains(query) || desc.contains(query)) return node
        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            findMatchingNode(child, query)?.let { return it }
        }
        return null
    }

    private fun findEditableNode(
        node: AccessibilityNodeInfo,
        hintQuery: String?,
    ): AccessibilityNodeInfo? {
        if (node.isEditable) {
            if (hintQuery.isNullOrBlank()) return node
            val hint = node.hintText?.toString()?.lowercase().orEmpty()
            val desc = node.contentDescription?.toString()?.lowercase().orEmpty()
            if (hint.contains(hintQuery) || desc.contains(hintQuery)) return node
        }
        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            findEditableNode(child, hintQuery)?.let { return it }
        }
        return null
    }

    private fun findScrollableNode(node: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        if (node.isScrollable) return node
        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            findScrollableNode(child)?.let { return it }
        }
        return null
    }

    companion object {
        private const val TAG = "JarvishAccessibility"
        private const val MAX_SIMULTANEOUS_FINGERS = 5
        private val URL_REGEX = Regex(
            "(?:https?://)?(?:www\\.)?[A-Za-z0-9-]+(?:\\.[A-Za-z0-9-]+)*\\.(?:com|in|org|net|io|co|gov|edu|ai|app)(?:/[A-Za-z0-9\\-._~:/?#\\[\\]@!$&'()*+,;=%]*)?",
            RegexOption.IGNORE_CASE,
        )

        const val ACCESSIBILITY_PERMISSION_PROMPT =
            "Sir, screen control ke liye Accessibility permission on kijiye"

        @Volatile
        var instance: JarvishAccessibilityService? = null
            private set

        @JvmStatic
        val isConnected: Boolean
            get() = instance != null

        @JvmStatic
        fun promptPermissionIfMissing(context: Context): Boolean {
            if (instance != null) return false
            UshaSystemPermissions.openAccessibilitySettings(context)
            return true
        }
    }
}
