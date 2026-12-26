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
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.text.TextUtils
import android.util.DisplayMetrics
import android.util.Log
import android.view.Display
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import com.example.UshaSystemPermissions
import com.example.util.JarvishClipboardHelper
import kotlinx.coroutines.delay
import java.util.Locale

/**
 * Represents a single visible interactive UI element on the active screen
 * with normalized (0..1) center coordinates for human-like tapping.
 */
data class ScreenElement(
    val label: String,
    val role: String,
    val normX: Float,
    val normY: Float,
    val bounds: Rect,
    val isClickable: Boolean,
    val isEditable: Boolean,
    val isScrollable: Boolean,
)

/**
 * Autonomous screen-control AccessibilityService for Jarvish:
 * - Simultaneous 2-to-5 finger multi-touch taps, holds, and swipes via GestureDescription.
 * - Multi-window human-like UI element clicking with Hindi/Hinglish/English synonym matching.
 * - Live normalized interactive screen map for precision Gemini Vision targeting.
 * - Visible URL detection (http/https), Clipboard copy, and safe direct link opening.
 * - Text/code injection via `ACTION_SET_TEXT`.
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
        mainHandler.removeCallbacks(restorePassThroughRunnable)
        pendingDispatchRunnable?.let { mainHandler.removeCallbacks(it) }
        pendingDispatchRunnable = null
        if (instance === this) instance = null
        super.onDestroy()
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private var pendingDispatchRunnable: Runnable? = null
    private val restorePassThroughRunnable = Runnable {
        JarvishServiceBridge.setOverlayPassThrough(false)
    }

    /**
     * Returns the real usable display dimensions (px), accounting for rotation,
     * gesture bars, display cutouts, and split-screen bounds.
     */
    fun currentRealScreenBounds(): Pair<Float, Float> {
        val wm = getSystemService(WindowManager::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && wm != null) {
            val b = wm.currentWindowMetrics.bounds
            if (b.width() > 0 && b.height() > 0) {
                return b.width().toFloat() to b.height().toFloat()
            }
        }
        val real = DisplayMetrics()
        val display = getSystemService(android.hardware.display.DisplayManager::class.java)
            ?.getDisplay(Display.DEFAULT_DISPLAY)
        @Suppress("DEPRECATION")
        if (display != null) {
            display.getRealMetrics(real)
            if (real.widthPixels > 0 && real.heightPixels > 0) {
                return real.widthPixels.toFloat() to real.heightPixels.toFloat()
            }
        }
        val dm = resources.displayMetrics
        return dm.widthPixels.coerceAtLeast(1).toFloat() to dm.heightPixels.coerceAtLeast(1).toFloat()
    }

    private fun clampPoint(x: Float, y: Float, maxW: Float, maxH: Float): Pair<Float, Float> {
        val safeX = if (x.isFinite()) x else maxW * 0.5f
        val safeY = if (y.isFinite()) y else maxH * 0.5f
        return safeX.coerceIn(1f, (maxW - 2f).coerceAtLeast(1f)) to
            safeY.coerceIn(1f, (maxH - 2f).coerceAtLeast(1f))
    }

    /**
     * Offsets identical or nearly-overlapping fingers by a few pixels so vendor ROM
     * touch controllers (MIUI/HyperOS, ColorOS, OneUI) never merge or drop concurrent strokes.
     */
    private fun deconflictPoints(
        points: List<Pair<Float, Float>>,
        maxW: Float,
        maxH: Float,
    ): List<Pair<Float, Float>> {
        val out = ArrayList<Pair<Float, Float>>(points.size)
        for ((rawX, rawY) in points) {
            var (cx, cy) = clampPoint(rawX, rawY, maxW, maxH)
            var attempts = 0
            while (attempts < 4 && out.any { (ox, oy) ->
                    val dx = cx - ox
                    val dy = cy - oy
                    (dx * dx + dy * dy) < 25f
                }
            ) {
                val shiftX = if (cx + 8f < maxW - 2f) 8f else -8f
                val shiftY = if (cy + 8f < maxH - 2f) 6f else -6f
                cx = (cx + shiftX).coerceIn(1f, (maxW - 2f).coerceAtLeast(1f))
                cy = (cy + shiftY).coerceIn(1f, (maxH - 2f).coerceAtLeast(1f))
                attempts++
            }
            out.add(cx to cy)
        }
        return out
    }

    /**
     * Returns the package name of the currently active external app window (e.g., com.google.android.youtube).
     */
    fun getCurrentForegroundPackage(): String? = runCatching {
        val activePkg = rootInActiveWindow?.packageName?.toString()?.takeIf { it.isNotBlank() }
        if (activePkg != null && activePkg != packageName && activePkg != "com.android.systemui") {
            return@runCatching activePkg
        }
        // When Jarvish's floating orb or SystemUI briefly holds focus, inspect interactive app windows.
        val appWinPkg = windows?.firstOrNull { win ->
            win.type == android.view.accessibility.AccessibilityWindowInfo.TYPE_APPLICATION &&
                win.root?.packageName?.toString()?.let { p ->
                    p.isNotBlank() && p != packageName && p != "com.android.systemui"
                } == true
        }?.root?.packageName?.toString()
        appWinPkg ?: activePkg
    }.getOrNull()

    /**
     * True when the user is currently viewing another app outside [ownPackage].
     */
    fun isInsideExternalApp(ownPackage: String): Boolean {
        val pkg = getCurrentForegroundPackage() ?: return false
        return pkg != ownPackage && pkg != "com.android.systemui"
    }

    /**
     * Collects all interactive window roots (active app window + dialogs/bottom sheets/popups/menus).
     */
    private fun collectAllRoots(): List<AccessibilityNodeInfo> {
        val roots = ArrayList<AccessibilityNodeInfo>(4)
        rootInActiveWindow?.let { roots.add(it) }
        runCatching {
            val activeWindows = windows
            if (!activeWindows.isNullOrEmpty()) {
                for (win in activeWindows) {
                    val r = win.root ?: continue
                    val pkg = r.packageName?.toString().orEmpty()
                    if (pkg == packageName) continue // skip Jarvish's own floating overlay window
                    if (roots.none { it == r }) {
                        roots.add(r)
                    }
                }
            }
        }
        return roots
    }

    /**
     * Collects visible text and content descriptions from the currently active external app window.
     */
    fun readScreenText(maxItems: Int = 60): List<String> {
        val roots = collectAllRoots()
        if (roots.isEmpty()) return emptyList()
        val collected = LinkedHashSet<String>()
        for (root in roots) {
            if (collected.size >= maxItems) break
            traverseText(root, collected, maxItems)
        }
        return collected.toList()
    }

    /**
     * Extracts visible interactive UI elements (buttons, tabs, icons, links, inputs)
     * with normalized center coordinates (0..1) so both local clicking and Gemini Vision
     * can tap any element accurately like a human.
     */
    fun getInteractiveScreenElements(maxItems: Int = 55): List<ScreenElement> {
        val roots = collectAllRoots()
        if (roots.isEmpty()) return emptyList()
        val dm = resources.displayMetrics
        val w = dm.widthPixels.toFloat().coerceAtLeast(1f)
        val h = dm.heightPixels.toFloat().coerceAtLeast(1f)
        val seenKeys = HashSet<String>()
        val elements = ArrayList<ScreenElement>(maxItems)

        for (root in roots) {
            if (elements.size >= maxItems) break
            collectInteractiveNodes(root, w, h, seenKeys, elements, maxItems)
        }
        return elements
    }

    /**
     * Compact textual screen map listing interactive UI elements and their normalized (x, y) centers
     * for precision Gemini Vision grounding.
     */
    fun formatInteractiveScreenMap(maxItems: Int = 45): String {
        val elements = getInteractiveScreenElements(maxItems)
        if (elements.isEmpty()) return ""
        return buildString {
            elements.forEachIndexed { idx, el ->
                val cleanLabel = el.label.replace("\n", " ").take(48)
                val xStr = String.format(Locale.US, "%.2f", el.normX)
                val yStr = String.format(Locale.US, "%.2f", el.normY)
                append("[$idx] \"$cleanLabel\" (${el.role}) @ ($xStr, $yStr)\n")
            }
        }.trim()
    }

    private fun collectInteractiveNodes(
        node: AccessibilityNodeInfo?,
        screenW: Float,
        screenH: Float,
        seenKeys: MutableSet<String>,
        out: MutableList<ScreenElement>,
        maxItems: Int,
    ) {
        if (node == null || out.size >= maxItems) return
        val visible = runCatching { node.isVisibleToUser }.getOrDefault(true)
        if (visible) {
            val rect = Rect()
            node.getBoundsInScreen(rect)
            val validSize = rect.width() >= 18 && rect.height() >= 18 &&
                rect.left < screenW && rect.top < screenH &&
                rect.right > 0 && rect.bottom > 0
            val label = extractNodeLabel(node)
            val interactive = node.isClickable || node.isLongClickable || node.isEditable || node.isCheckable
            if (validSize && label.isNotEmpty() && interactive) {
                val cx = (rect.exactCenterX() / screenW).coerceIn(0.01f, 0.99f)
                val cy = (rect.exactCenterY() / screenH).coerceIn(0.01f, 0.99f)
                val dedupKey = "${label.lowercase(Locale.ROOT)}_${(cx * 20).toInt()}_${(cy * 20).toInt()}"
                if (seenKeys.add(dedupKey)) {
                    val role = when {
                        node.isEditable -> "input"
                        node.isCheckable -> "toggle"
                        node.className?.toString()?.contains("Tab", ignoreCase = true) == true -> "tab"
                        else -> "btn"
                    }
                    out.add(
                        ScreenElement(
                            label = label,
                            role = role,
                            normX = cx,
                            normY = cy,
                            bounds = Rect(rect),
                            isClickable = node.isClickable,
                            isEditable = node.isEditable,
                            isScrollable = node.isScrollable,
                        ),
                    )
                }
            }
        }
        for (i in 0 until node.childCount) {
            if (out.size >= maxItems) break
            collectInteractiveNodes(node.getChild(i), screenW, screenH, seenKeys, out, maxItems)
        }
    }

    private fun extractNodeLabel(node: AccessibilityNodeInfo): String {
        val text = node.text?.toString()?.trim().orEmpty()
        if (text.isNotEmpty()) return text
        val desc = node.contentDescription?.toString()?.trim().orEmpty()
        if (desc.isNotEmpty()) return desc
        val hint = node.hintText?.toString()?.trim().orEmpty()
        if (hint.isNotEmpty()) return hint
        // Fallback: human-readable tail of viewIdResourceName (e.g. "pivot_bar_account" -> "account")
        val id = node.viewIdResourceName?.substringAfterLast('/')?.trim().orEmpty()
        if (id.isNotEmpty() && !id.startsWith("view_") && id.length in 3..32) {
            return id.replace('_', ' ').replace(Regex("([a-z])([A-Z])"), "$1 $2").trim()
        }
        return ""
    }

    /**
     * Returns all visible screen text joined into one readable string with friendly fallback messages.
     */
    fun readAllScreenText(maxItems: Int = 80): String {
        if (collectAllRoots().isEmpty()) return "Sir, abhi screen ka content access nahi ho paa raha."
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
     * Human-like UI element clicker across ALL interactive windows (app + dialogs + sheets + popups):
     * 1. Expands Hindi/Hinglish/English synonyms (e.g., "profile" -> "You"/"Account"/"Me",
     *    "setting" -> "Settings"/"Options", "bell" -> "Notifications", etc.).
     * 2. Scores every visible candidate node (exact > starts-with > word > contains > viewId)
     *    and prefers clickable visible elements.
     * 3. Executes `ACTION_CLICK` when available, falling back to a real human-like `GestureDescription`
     *    center tap with temporary floating overlay pass-through so even buttons under the Cloud Orb get clicked.
     */
    fun clickNodeByText(query: String): Boolean {
        val roots = collectAllRoots()
        if (roots.isEmpty()) return false
        val trimmed = query.trim()
        if (trimmed.isEmpty()) return false

        val candidateTerms = expandClickSynonyms(trimmed)
        val dm = resources.displayMetrics
        val w = dm.widthPixels.toFloat().coerceAtLeast(1f)
        val h = dm.heightPixels.toFloat().coerceAtLeast(1f)

        var bestNode: AccessibilityNodeInfo? = null
        var bestScore = 0
        var bestRect = Rect()

        for (root in roots) {
            // Fast check for direct Android text matches first
            for (term in candidateTerms.take(4)) {
                val direct = runCatching { root.findAccessibilityNodeInfosByText(term) }
                    .getOrDefault(emptyList())
                for (node in direct) {
                    val scored = scoreCandidateNode(node, candidateTerms, w, h)
                    if (scored.first > bestScore) {
                        bestScore = scored.first
                        bestNode = node
                        bestRect = scored.second
                    }
                }
            }
            // Full deep walk across contentDescription, hintText, and viewIdResourceName
            val deepResult = findBestMatchingNode(root, candidateTerms, w, h)
            if (deepResult.first > bestScore && deepResult.second != null) {
                bestScore = deepResult.first
                bestNode = deepResult.second
                bestRect = deepResult.third
            }
        }

        val target = bestNode ?: return false
        if (bestScore < MIN_CLICK_SCORE) return false

        // Climb to clickable ancestor if the matched text sits inside a button/tab/card container
        var clickable: AccessibilityNodeInfo? = target
        var depth = 0
        while (clickable != null && !clickable.isClickable && depth < 8) {
            clickable = clickable.parent
            depth++
        }

        if (clickable != null && clickable.isClickable && clickable.isEnabled) {
            if (runCatching { clickable.performAction(AccessibilityNodeInfo.ACTION_CLICK) }.getOrDefault(false)) {
                Log.i(TAG, "Clicked node via ACTION_CLICK for '$trimmed' (score=$bestScore)")
                return true
            }
        }

        // Human-like center tap fallback (works on custom Compose/Flutter/YouTube/game/link widgets)
        val tapRect = if (!bestRect.isEmpty) {
            bestRect
        } else {
            val r = Rect()
            (clickable ?: target).getBoundsInScreen(r)
            r
        }
        return if (!tapRect.isEmpty) {
            val cx = tapRect.exactCenterX().coerceIn(8f, w - 8f)
            val cy = tapRect.exactCenterY().coerceIn(8f, h - 8f)
            Log.i(TAG, "Clicked node via human tap ($cx, $cy) for '$trimmed' (score=$bestScore)")
            performTap(cx, cy, durationMs = 85L)
        } else {
            false
        }
    }

    /**
     * Same as [clickNodeByText] but returns the matched element label for natural confirmations.
     * Falls back to clicking the first visible URL node when the user asks to click a "link".
     */
    fun clickNodeAndGetLabel(query: String): String? {
        val roots = collectAllRoots()
        if (roots.isEmpty()) return null
        val trimmed = query.trim()
        if (trimmed.isEmpty()) return null

        val lowerQuery = trimmed.lowercase(Locale.ROOT)
        val candidateTerms = expandClickSynonyms(trimmed)
        val dm = resources.displayMetrics
        val w = dm.widthPixels.toFloat().coerceAtLeast(1f)
        val h = dm.heightPixels.toFloat().coerceAtLeast(1f)

        var bestNode: AccessibilityNodeInfo? = null
        var bestScore = 0
        var bestRect = Rect()

        for (root in roots) {
            val res = findBestMatchingNode(root, candidateTerms, w, h)
            if (res.first > bestScore && res.second != null) {
                bestScore = res.first
                bestNode = res.second
                bestRect = res.third
            }
        }

        if ((bestNode == null || bestScore < MIN_CLICK_SCORE) &&
            (lowerQuery.contains("link") || lowerQuery.contains("url") || lowerQuery.contains("लिंक"))
        ) {
            return clickFirstVisibleLink()
        }

        val target = bestNode ?: return null
        if (bestScore < MIN_CLICK_SCORE) return null

        val matchedLabel = extractNodeLabel(target).ifBlank { trimmed }.take(40)
        var clickable: AccessibilityNodeInfo? = target
        var depth = 0
        while (clickable != null && !clickable.isClickable && depth < 8) {
            clickable = clickable.parent
            depth++
        }

        val ok = if (clickable != null && clickable.isClickable && clickable.isEnabled &&
            runCatching { clickable.performAction(AccessibilityNodeInfo.ACTION_CLICK) }.getOrDefault(false)
        ) {
            true
        } else {
            val tapRect = if (!bestRect.isEmpty) {
                bestRect
            } else {
                val r = Rect()
                (clickable ?: target).getBoundsInScreen(r)
                r
            }
            if (!tapRect.isEmpty) {
                performTap(
                    tapRect.exactCenterX().coerceIn(8f, w - 8f),
                    tapRect.exactCenterY().coerceIn(8f, h - 8f),
                    durationMs = 85L,
                )
            } else {
                false
            }
        }
        return if (ok) matchedLabel else null
    }

    /**
     * Finds and taps the first visible clickable URL/link on the current screen.
     */
    fun clickFirstVisibleLink(): String? {
        val roots = collectAllRoots()
        val dm = resources.displayMetrics
        val w = dm.widthPixels.toFloat().coerceAtLeast(1f)
        val h = dm.heightPixels.toFloat().coerceAtLeast(1f)
        for (root in roots) {
            val urlNode = findFirstUrlNode(root) ?: continue
            val rect = Rect()
            urlNode.getBoundsInScreen(rect)
            val label = extractNodeLabel(urlNode).ifBlank { "link" }.take(40)
            var clickable: AccessibilityNodeInfo? = urlNode
            var depth = 0
            while (clickable != null && !clickable.isClickable && depth < 8) {
                clickable = clickable.parent
                depth++
            }
            val tapped = if (clickable != null && clickable.isClickable && clickable.isEnabled &&
                runCatching { clickable.performAction(AccessibilityNodeInfo.ACTION_CLICK) }.getOrDefault(false)
            ) {
                true
            } else if (!rect.isEmpty) {
                performTap(
                    rect.exactCenterX().coerceIn(8f, w - 8f),
                    rect.exactCenterY().coerceIn(8f, h - 8f),
                    durationMs = 85L,
                )
            } else {
                false
            }
            if (tapped) return label
        }
        return openFirstVisibleLink()
    }

    private fun findFirstUrlNode(node: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        val text = node.text?.toString().orEmpty()
        val desc = node.contentDescription?.toString().orEmpty()
        if (URL_REGEX.containsMatchIn(text) || URL_REGEX.containsMatchIn(desc)) {
            val rect = Rect()
            node.getBoundsInScreen(rect)
            if (!rect.isEmpty && runCatching { node.isVisibleToUser }.getOrDefault(true)) {
                return node
            }
        }
        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            findFirstUrlNode(child)?.let { return it }
        }
        return null
    }

    /**
     * Enters text or code into the currently focused editable field or the first editable node
     * matching [fieldHint] via `ACTION_SET_TEXT`.
     */
    fun typeTextInFocusedOrMatchingField(text: String, fieldHint: String? = null): Boolean {
        val roots = collectAllRoots()
        if (roots.isEmpty()) return false
        val hintLower = fieldHint?.trim()?.lowercase(Locale.ROOT)
        var target: AccessibilityNodeInfo? = null
        for (root in roots) {
            val focused = runCatching { root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT) }.getOrNull()
            if (focused != null && focused.isEditable) {
                target = focused
                break
            }
            val found = findEditableNode(root, hintLower)
            if (found != null) {
                target = found
                break
            }
        }
        val editNode = target ?: return false

        // Click & focus first so Compose/Flutter/WebView editors attach their input connection
        runCatching { editNode.performAction(AccessibilityNodeInfo.ACTION_CLICK) }
        runCatching { editNode.performAction(AccessibilityNodeInfo.ACTION_FOCUS) }

        val args = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
        }
        if (runCatching { editNode.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args) }.getOrDefault(false)) {
            return true
        }

        // Reliable fallback for animation apps, WebViews, and custom editors: Clipboard + ACTION_PASTE
        return runCatching {
            val cm = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return false
            JarvishClipboardHelper.markInternalCopy(text)
            cm.setPrimaryClip(ClipData.newPlainText("Jarvish Input", text))
            editNode.performAction(AccessibilityNodeInfo.ACTION_PASTE)
        }.getOrDefault(false)
    }

    fun clickByText(targetText: String): Boolean = clickNodeByText(targetText)

    fun typeTextInFocusedField(textToType: String): Boolean =
        typeTextInFocusedOrMatchingField(textToType)

    fun injectText(text: String): Boolean = typeTextInFocusedOrMatchingField(text)

    /**
     * Scrolls the active screen forward (down) or backward (up).
     */
    fun scrollScreen(forward: Boolean): Boolean {
        val root = collectAllRoots().firstOrNull() ?: rootInActiveWindow ?: return false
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

    /**
     * Slide / "SLATYED" navigation helper: swipes directional edges or opens the app drawer
     * when a direct button tap is unavailable or blocked.
     */
    fun slideDirection(direction: String, durationMs: Long = 320L): Boolean {
        val dm = resources.displayMetrics
        val w = dm.widthPixels.toFloat().coerceAtLeast(1f)
        val h = dm.heightPixels.toFloat().coerceAtLeast(1f)
        return when (direction.trim().lowercase(Locale.ROOT)) {
            "left" -> swipe(w * 0.85f, h * 0.50f, w * 0.15f, h * 0.50f, durationMs)
            "right" -> swipe(w * 0.15f, h * 0.50f, w * 0.85f, h * 0.50f, durationMs)
            "up", "drawer" -> swipe(w * 0.50f, h * 0.82f, w * 0.50f, h * 0.22f, durationMs)
            "down" -> swipe(w * 0.50f, h * 0.22f, w * 0.50f, h * 0.82f, durationMs)
            "edge_left" -> swipe(10f, h * 0.50f, w * 0.65f, h * 0.50f, durationMs)
            "edge_right" -> swipe(w - 10f, h * 0.50f, w * 0.35f, h * 0.50f, durationMs)
            "recents" -> swipe(w * 0.50f, h * 0.96f, w * 0.50f, h * 0.48f, 480L)
            else -> swipe(w * 0.50f, h * 0.80f, w * 0.50f, h * 0.25f, durationMs)
        }
    }

    /**
     * Smoothly exits the current foreground app (Home), optionally sliding up the app drawer.
     */
    fun exitCurrentAppAndSlideDrawer(openDrawer: Boolean = true): Boolean {
        val wentHome = performHome()
        if (wentHome && openDrawer) {
            mainHandler.postDelayed({ slideDirection("drawer", 340L) }, 380L)
        }
        return wentHome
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
        val (w, h) = currentRealScreenBounds()
        val (cx, cy) = clampPoint(x, y, w, h)
        val endX = (cx + 1.5f).coerceAtMost((w - 1f).coerceAtLeast(1f))
        val endY = (cy + 1.5f).coerceAtMost((h - 1f).coerceAtLeast(1f))
        val path = Path().apply {
            moveTo(cx, cy)
            // Micro-line avoids zero-length Path drops on Samsung/Xiaomi/Realme/Pixel dispatchers
            lineTo(endX, endY)
        }
        return performMultiTouchGesture(listOf(path to durationMs.coerceAtLeast(35L)))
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
        val (w, h) = currentRealScreenBounds()
        val maxFingers = minOf(MAX_SIMULTANEOUS_FINGERS, GestureDescription.getMaxStrokeCount().coerceAtLeast(1))
        val clampedPoints = deconflictPoints(points.take(maxFingers), w, h)
        if (clampedPoints.isEmpty()) return false
        val maxDur = GestureDescription.getMaxGestureDuration().coerceAtLeast(1_000L)
        val safeDur = durationMs.coerceIn(35L, minOf(10_000L, maxDur))
        val strokes = clampedPoints.map { (cx, cy) ->
            val endX = (cx + 1.5f).coerceAtMost((w - 1f).coerceAtLeast(1f))
            val endY = (cy + 1.5f).coerceAtMost((h - 1f).coerceAtLeast(1f))
            Path().apply {
                moveTo(cx, cy)
                // Tiny sub-pixel move guarantees every finger registers as a distinct touch down+up
                lineTo(endX, endY)
            } to safeDur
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
        val (w, h) = currentRealScreenBounds()
        val maxFingers = minOf(MAX_SIMULTANEOUS_FINGERS, GestureDescription.getMaxStrokeCount().coerceAtLeast(1))
        val count = minOf(startPoints.size, endPoints.size, maxFingers)
        if (count <= 0) return false
        val clampedStarts = deconflictPoints(startPoints.take(count), w, h)
        val clampedEnds = deconflictPoints(endPoints.take(count), w, h)
        val maxDur = GestureDescription.getMaxGestureDuration().coerceAtLeast(1_000L)
        val safeDur = durationMs.coerceIn(50L, minOf(5_000L, maxDur))
        val strokes = (0 until count).map { i ->
            val (sx, sy) = clampedStarts[i]
            val (ex, ey) = clampedEnds[i]
            val finalEx = if (ex == sx && ey == sy) (sx + 1.5f).coerceAtMost((w - 1f).coerceAtLeast(1f)) else ex
            Path().apply {
                moveTo(sx, sy)
                lineTo(finalEx, ey)
            } to safeDur
        }
        return performMultiTouchGesture(strokes)
    }

    /**
     * Simultaneous two-finger pinch gesture using dual StrokeDescription paths.
     */
    fun performPinchGesture(zoomIn: Boolean): Boolean {
        val (w, h) = currentRealScreenBounds()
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
     * Simultaneous combo gesture: drags a joystick/camera finger from [swipeStart] to [swipeEnd]
     * WHILE tapping/holding 1..4 action buttons ([tapPoints]) at the exact same instant (e.g., move + fire/jump in games).
     */
    fun performComboSwipeAndTap(
        swipeStart: Pair<Float, Float>,
        swipeEnd: Pair<Float, Float>,
        tapPoints: List<Pair<Float, Float>>,
        durationMs: Long = 280L,
    ): Boolean {
        val (w, h) = currentRealScreenBounds()
        val maxFingers = minOf(MAX_SIMULTANEOUS_FINGERS, GestureDescription.getMaxStrokeCount().coerceAtLeast(1))
        val maxDur = GestureDescription.getMaxGestureDuration().coerceAtLeast(1_000L)
        val safeDur = durationMs.coerceIn(50L, minOf(4_000L, maxDur))
        val (sx, sy) = clampPoint(swipeStart.first, swipeStart.second, w, h)
        val (ex, ey) = clampPoint(swipeEnd.first, swipeEnd.second, w, h)
        val strokes = mutableListOf<Pair<Path, Long>>()
        strokes.add(
            Path().apply {
                moveTo(sx, sy)
                lineTo(
                    if (ex == sx && ey == sy) (sx + 2f).coerceAtMost((w - 1f).coerceAtLeast(1f)) else ex,
                    ey,
                )
            } to safeDur,
        )
        val safeTaps = deconflictPoints(
            tapPoints.take((maxFingers - 1).coerceAtLeast(0)),
            w,
            h,
        )
        safeTaps.forEach { (tx, ty) ->
            strokes.add(
                Path().apply {
                    moveTo(tx, ty)
                    lineTo(
                        (tx + 1.5f).coerceAtMost((w - 1f).coerceAtLeast(1f)),
                        (ty + 1.5f).coerceAtMost((h - 1f).coerceAtLeast(1f)),
                    )
                } to safeDur.coerceAtMost(240L).coerceAtLeast(45L),
            )
        }
        return performMultiTouchGesture(strokes)
    }

    /**
     * Draws a smooth continuous multi-point stroke path (used for 2D animation frames, drawing apps, or curved drags).
     */
    fun performDrawPath(
        points: List<Pair<Float, Float>>,
        durationMs: Long = 450L,
    ): Boolean {
        if (points.size < 2) return false
        val (w, h) = currentRealScreenBounds()
        val path = Path().apply {
            val (fx, fy) = clampPoint(points.first().first, points.first().second, w, h)
            moveTo(fx, fy)
            for (i in 1 until points.size) {
                val (px, py) = clampPoint(points[i].first, points[i].second, w, h)
                lineTo(px, py)
            }
        }
        val maxDur = GestureDescription.getMaxGestureDuration().coerceAtLeast(1_000L)
        return performMultiTouchGesture(listOf(path to durationMs.coerceIn(80L, minOf(4_000L, maxDur))))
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
     * Temporarily sets the floating Cloud Orb and Multi-Touch Mapper pass-through so taps pass
     * cleanly straight to any button located underneath overlays.
     */
    fun performMultiTouchGesture(strokes: List<Pair<Path, Long>>): Boolean {
        if (strokes.isEmpty()) return false
        val maxFingers = minOf(MAX_SIMULTANEOUS_FINGERS, GestureDescription.getMaxStrokeCount().coerceAtLeast(1))
        val maxDurAllowed = GestureDescription.getMaxGestureDuration().coerceAtLeast(1_000L)
        val builder = GestureDescription.Builder()
        var maxDurationMs = 90L
        var addedCount = 0
        for ((path, durationMs) in strokes.take(maxFingers)) {
            val safeDur = durationMs.coerceIn(20L, maxDurAllowed)
            if (safeDur > maxDurationMs) maxDurationMs = safeDur
            val added = runCatching {
                builder.addStroke(GestureDescription.StrokeDescription(path, 0L, safeDur))
            }.isSuccess
            if (added) addedCount++
        }
        if (addedCount == 0) return false
        val gesture = runCatching { builder.build() }.getOrNull() ?: return false

        // Always toggle pass-through and dispatch on the Main Looper for cross-ROM reliability
        if (Looper.myLooper() != Looper.getMainLooper()) {
            mainHandler.post {
                dispatchWithPassThrough(gesture, maxDurationMs)
            }
            return true
        }
        return dispatchWithPassThrough(gesture, maxDurationMs)
    }

    private fun dispatchWithPassThrough(gesture: GestureDescription, maxDurationMs: Long): Boolean {
        mainHandler.removeCallbacks(restorePassThroughRunnable)
        pendingDispatchRunnable?.let { mainHandler.removeCallbacks(it) }
        pendingDispatchRunnable = null

        val wasAlreadyPassThrough = JarvishServiceBridge.overlayPassThrough.value
        JarvishServiceBridge.setOverlayPassThrough(true)

        val executeDispatch: () -> Boolean = {
            val callback = object : GestureResultCallback() {
                override fun onCompleted(gestureDescription: GestureDescription?) {
                    mainHandler.removeCallbacks(restorePassThroughRunnable)
                    mainHandler.postDelayed(restorePassThroughRunnable, 65L)
                }

                override fun onCancelled(gestureDescription: GestureDescription?) {
                    mainHandler.removeCallbacks(restorePassThroughRunnable)
                    mainHandler.postDelayed(restorePassThroughRunnable, 45L)
                }
            }
            val dispatched = runCatching {
                dispatchGesture(gesture, callback, mainHandler)
            }.getOrDefault(false)
            if (!dispatched) {
                mainHandler.removeCallbacks(restorePassThroughRunnable)
                JarvishServiceBridge.setOverlayPassThrough(false)
            } else {
                // Failsafe restore in case a vendor ROM swallows the gesture callback
                mainHandler.postDelayed(restorePassThroughRunnable, maxDurationMs + 340L)
            }
            dispatched
        }

        // Wait one brief compositor frame if overlays were previously touchable,
        // so FLAG_NOT_TOUCHABLE is applied before the multi-touch hits the app underneath.
        if (!wasAlreadyPassThrough &&
            (JarvishServiceBridge.isOverlayVisible.value || JarvishServiceBridge.isScreenSharing.value)
        ) {
            val delayed = Runnable {
                pendingDispatchRunnable = null
                executeDispatch()
            }
            pendingDispatchRunnable = delayed
            mainHandler.postDelayed(delayed, 48L)
            return true
        }
        return executeDispatch()
    }

    private fun isSafeWebUrl(url: String): Boolean {
        val uri = runCatching { Uri.parse(url) }.getOrNull() ?: return false
        val scheme = uri.scheme?.lowercase() ?: return false
        return (scheme == "http" || scheme == "https") && !uri.host.isNullOrBlank()
    }

    private fun expandClickSynonyms(rawQuery: String): List<String> {
        val lower = rawQuery.trim().lowercase(Locale.ROOT)
        val ordered = LinkedHashSet<String>()
        ordered.add(lower)
        // Strip common filler words inside target names ("my profile" -> "profile", "the settings" -> "settings")
        val stripped = lower
            .replace(Regex("^(?:my|the|a|an|mera|meri|apna|apni|is|ye|yeh|woh|wo)\\s+"), "")
            .replace(Regex("\\s+(?:button|icon|tab|option|menu|link|section|page|बटन|आइकन|टैब|ऑप्शन)$"), "")
            .trim()
        if (stripped.isNotEmpty()) ordered.add(stripped)

        for ((keys, synonyms) in CLICK_SYNONYM_GROUPS) {
            if (keys.any { k -> lower == k || stripped == k || lower.contains(k) }) {
                ordered.addAll(synonyms)
            }
        }
        return ordered.toList()
    }

    private fun scoreCandidateNode(
        node: AccessibilityNodeInfo,
        terms: List<String>,
        screenW: Float,
        screenH: Float,
    ): Pair<Int, Rect> {
        val rect = Rect()
        node.getBoundsInScreen(rect)
        if (rect.isEmpty || rect.width() < 8 || rect.height() < 8) return 0 to rect
        if (rect.right <= 0 || rect.bottom <= 0 || rect.left >= screenW || rect.top >= screenH) {
            return 0 to rect
        }
        val visible = runCatching { node.isVisibleToUser }.getOrDefault(true)
        if (!visible) return 0 to rect

        val text = node.text?.toString()?.trim()?.lowercase(Locale.ROOT).orEmpty()
        val desc = node.contentDescription?.toString()?.trim()?.lowercase(Locale.ROOT).orEmpty()
        val hint = node.hintText?.toString()?.trim()?.lowercase(Locale.ROOT).orEmpty()
        val idTail = node.viewIdResourceName?.substringAfterLast('/')
            ?.replace('_', ' ')
            ?.trim()
            ?.lowercase(Locale.ROOT)
            .orEmpty()

        var best = 0
        for ((idx, term) in terms.withIndex()) {
            if (term.isEmpty()) continue
            val primaryBonus = if (idx == 0) 20 else if (idx == 1) 12 else 0
            val candidateScore = when {
                text == term || desc == term -> 120 + primaryBonus
                hint == term -> 105 + primaryBonus
                idTail == term -> 95 + primaryBonus
                text.startsWith("$term ") || desc.startsWith("$term ") -> 92 + primaryBonus
                hasWholeWordMatch(text, term) || hasWholeWordMatch(desc, term) -> 85 + primaryBonus
                (term.length >= 3) && (text.contains(term) || desc.contains(term)) -> 70 + primaryBonus
                (term.length >= 3) && (hint.contains(term) || idTail.contains(term)) -> 55 + primaryBonus
                else -> 0
            }
            if (candidateScore > best) best = candidateScore
        }
        if (best == 0) return 0 to rect

        // Prefer directly clickable nodes & avoid huge full-screen containers
        var finalScore = best
        if (node.isClickable) finalScore += 18
        if (node.isEnabled) finalScore += 5
        val areaRatio = (rect.width().toFloat() * rect.height().toFloat()) / (screenW * screenH)
        if (areaRatio > 0.65f) finalScore -= 45
        else if (areaRatio in 0.001f..0.18f) finalScore += 8
        return finalScore to rect
    }

    private fun hasWholeWordMatch(haystack: String, needle: String): Boolean {
        if (haystack.isEmpty() || needle.isEmpty()) return false
        val idx = haystack.indexOf(needle)
        if (idx == -1) return false
        val beforeOk = idx == 0 || !haystack[idx - 1].isLetterOrDigit()
        val endIdx = idx + needle.length
        val afterOk = endIdx >= haystack.length || !haystack[endIdx].isLetterOrDigit()
        return beforeOk && afterOk
    }

    private fun findBestMatchingNode(
        node: AccessibilityNodeInfo,
        terms: List<String>,
        screenW: Float,
        screenH: Float,
    ): Triple<Int, AccessibilityNodeInfo?, Rect> {
        val (myScore, myRect) = scoreCandidateNode(node, terms, screenW, screenH)
        var bestScore = myScore
        var bestNode: AccessibilityNodeInfo? = if (myScore > 0) node else null
        var bestRect = myRect

        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            val childRes = findBestMatchingNode(child, terms, screenW, screenH)
            if (childRes.first > bestScore) {
                bestScore = childRes.first
                bestNode = childRes.second
                bestRect = childRes.third
            }
        }
        return Triple(bestScore, bestNode, bestRect)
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
        private const val MIN_CLICK_SCORE = 48
        private val URL_REGEX = Regex(
            "(?:https?://)?(?:www\\.)?[A-Za-z0-9-]+(?:\\.[A-Za-z0-9-]+)*\\.(?:com|in|org|net|io|co|gov|edu|ai|app)(?:/[A-Za-z0-9\\-._~:/?#\\[\\]@!$&'()*+,;=%]*)?",
            RegexOption.IGNORE_CASE,
        )

        private val CLICK_SYNONYM_GROUPS: List<Pair<List<String>, List<String>>> = listOf(
            listOf(
                "profile", "profail", "porfile", "prophile", "profayl", "प्रोफाइल", "प्रोफ़ाइल",
                "account", "acount", "अकाउंट", "channel", "channal", "chenal", "चैनल",
                "you tab", "my account", "my profile", "dp",
            ) to listOf(
                "you", "profile", "account", "me", "my account", "my profile", "channel",
                "your channel", "avatar", "account avatar", "mobile topbar avatar", "profile tab",
                "tab profile", "switch account", "signed in", "user", "आप", "प्रोफ़ाइल", "खाता",
            ),
            listOf(
                "setting", "settings", "seting", "setings", "setin", "sating",
                "सेटिंग", "सेटिंग्स", "preferences", "pref",
            ) to listOf(
                "settings", "setting", "settings icon", "settings button", "settings gear",
                "action settings", "menu settings", "options", "preferences", "app settings",
                "privacy", "general", "सेटिंग्स", "सेटिंग", "विकल्प",
            ),
            listOf(
                "search", "serch", "sarch", "सर्च", "khoj", "khojo", "find", "search bar", "search box",
            ) to listOf(
                "search", "search bar", "search box", "search src text", "search button",
                "action search", "explore", "find", "query", "type here", "ask", "खोजें", "सर्च",
            ),
            listOf("project", "projects", "प्रोजेक्ट", "new project", "create project") to
                listOf("project", "projects", "new project", "create project", "my projects", "new", "create", "add", "प्रोजेक्ट"),
            listOf("video", "videos", "वीडियो", "watch", "clip") to
                listOf("video", "videos", "watch", "play video", "play", "shorts", "reels", "वीडियो"),
            listOf("link", "links", "लिंक", "url", "website") to
                listOf("link", "open link", "http", "https", "www", "visit", "open", "लिंक"),
            listOf("notification", "notifications", "notificashan", "noti", "bell", "घंटी", "नोटिफिकेशन", "alerts") to
                listOf("notifications", "notification", "alerts", "activity", "bell", "सूचना", "नोटिफिकेशन"),
            listOf("home", "होम") to listOf("home", "होम"),
            listOf("shorts", "शॉर्ट्स", "reels", "रील्स") to listOf("shorts", "reels", "शॉर्ट्स", "रील्स"),
            listOf("subscriptions", "subscription", "सब्सक्रिप्शन") to listOf("subscriptions", "subscription", "following", "सब्सक्रिप्शन"),
            listOf("subscribe", "सब्सक्राइब", "follow") to listOf("subscribe", "follow", "सब्सक्राइब"),
            listOf("like", "लाइक") to listOf("like", "like this video", "पसंद", "लाइक"),
            listOf("dislike", "डिसलाइक") to listOf("dislike", "dislike this video"),
            listOf("comment", "comments", "कमेंट") to listOf("comments", "comment", "add a comment", "टिप्पणी", "कमेंट"),
            listOf("share", "शेयर") to listOf("share", "शेयर"),
            listOf("download", "डाउनलोड") to listOf("download", "save", "डाउनलोड"),
            listOf("menu", "more", "three dot", "3 dot", "मेनू", "डॉट", "options", "drawer") to
                listOf(
                    "more options", "more actions", "action menu", "open navigation drawer",
                    "navigation drawer", "drawer", "more", "menu", "overflow", "navigation",
                    "अधिक विकल्प", "मेनू",
                ),
            listOf("create", "plus", "upload", "प्लस") to listOf("create", "add", "upload", "new", "बनाएं"),
            listOf("close", "dismiss", "cancel", "बंद", "कैंसल") to listOf("close", "dismiss", "cancel", "not now", "बंद करें"),
            listOf("library", "लाइब्रेरी") to listOf("library", "you", "saved", "history"),
            listOf("history", "हिस्ट्री", "इतिहास") to listOf("history", "इतिहास"),
            listOf("play", "प्ले", "चलाओ") to listOf("play", "play video", "चलाएं"),
            listOf("pause", "पॉज़", "रोको") to listOf("pause", "रोकें"),
            listOf("skip", "स्किप") to listOf("skip", "skip ad", "skip ads"),
            listOf("order", "buy", "ऑर्डर") to listOf("order now", "order", "buy now", "buy", "shop now"),
            listOf("sign in", "login", "लॉगिन") to listOf("sign in", "log in", "login"),
            listOf("mute", "unmute", "म्यूट", "sound") to listOf("mute", "unmute", "sound", "volume"),
            listOf("captions", "subtitle", "cc") to listOf("captions", "subtitles", "cc", "turn on captions"),
            listOf("fullscreen", "full screen") to listOf("enter fullscreen", "full screen", "fullscreen"),
            listOf("posts", "पोस्ट") to listOf("posts", "community"),
            listOf("podcasts", "पॉडकास्ट") to listOf("podcasts"),
            listOf("music", "म्यूजिक") to listOf("music", "संगीत"),
            listOf("live", "लाइव") to listOf("live", "लाइव"),
            listOf("edit", "एडिट") to listOf("edit profile", "edit", "संपादित करें"),
            listOf("next", "अगला") to listOf("next", "continue", "आगे"),
            listOf("send", "भेजो") to listOf("send", "भेजें"),
            listOf("allow", "अनुमति") to listOf("allow", "while using the app", "अनुमति दें"),
            listOf("ok", "done", "ठीक है", "save") to listOf("ok", "done", "got it", "save", "confirm"),
        )

        const val ACCESSIBILITY_PERMISSION_PROMPT =
            "Sir, auto-tap ke liye Accessibility optional hai (Settings se kabhi bhi ON kar sakte hain). Chat, voice, search aur Screen Share bina iske kaam karte hain."
        const val ACCESSIBILITY_RECONNECTING_PROMPT =
            "Sir, Accessibility ON hai — bas reconnect ho rahi hai, 1 second baad dubara kahiye."

        @Volatile
        var instance: JarvishAccessibilityService? = null
            private set

        @JvmStatic
        val isConnected: Boolean
            get() = instance != null

        @JvmStatic
        fun isEnabledInSettings(context: Context): Boolean {
            if (instance != null) return true
            if (UshaSystemPermissions.isAccessibilityEnabled(context, JarvishAccessibilityService::class.java)) {
                return true
            }
            return runCatching {
                val enabled = Settings.Secure.getInt(
                    context.contentResolver,
                    Settings.Secure.ACCESSIBILITY_ENABLED,
                    0,
                )
                if (enabled != 1) return@runCatching false
                val settingValue = Settings.Secure.getString(
                    context.contentResolver,
                    Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
                ) ?: return@runCatching false
                val splitter = TextUtils.SimpleStringSplitter(':')
                splitter.setString(settingValue)
                while (splitter.hasNext()) {
                    if (splitter.next().startsWith(context.packageName + "/")) return@runCatching true
                }
                false
            }.getOrDefault(false)
        }

        suspend fun awaitConnected(context: Context, maxWaitMs: Long = 1000L): JarvishAccessibilityService? {
            instance?.let { return it }
            if (!isEnabledInSettings(context)) return null
            val deadline = System.currentTimeMillis() + maxWaitMs.coerceIn(100L, 2500L)
            while (System.currentTimeMillis() < deadline) {
                instance?.let { return it }
                delay(50L)
            }
            return instance
        }

        @JvmStatic
        fun promptPermissionIfMissing(
            context: Context,
            forceOpenSettings: Boolean = false,
        ): Boolean {
            if (instance != null) return false
            // Never yank user out to Android Settings if Accessibility is already ON (just rebinding on OEM ROMs)
            if (isEnabledInSettings(context)) {
                Log.i(TAG, "Accessibility is enabled in Settings and reconnecting — skipping Settings redirect")
                return false
            }
            // Gemini-style frictionless behavior: never force-jump to Settings unless explicitly requested.
            if (forceOpenSettings) {
                UshaSystemPermissions.openAccessibilitySettings(context)
            }
            return true
        }
    }
}
