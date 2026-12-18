package org.hei.shouter.platform

import android.accessibilityservice.AccessibilityService
import android.view.accessibility.AccessibilityEvent
import android.graphics.Rect
import android.os.Handler
import android.os.Looper
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import java.util.Locale

/**
 * Keeps the ChatGPT conversation pinned to newly generated content.
 *
 * A visible Stop control is the strongest generation signal. Accessibility
 * content-change events are also used as a short-lived fallback because some
 * app versions omit the Stop control from the exposed node tree.
 */
internal class AutoFollowController(
    private val service: AccessibilityService,
    private val isEnabled: () -> Boolean,
    private val diagnostic: (String) -> Unit = {}
) {
    private val handler = Handler(Looper.getMainLooper())
    private var requestedPackage: String? = null
    private var diagnosticPackage: String? = null
    private var pendingTick: Runnable? = null
    private var lastContentChangeAtMillis = 0L
    private var lastGenerationSignalAtMillis = 0L
    private var tickCount = 0
    private var lastReportedState = ""

    fun onAccessibilityEvent(packageName: String?, contentChanged: Boolean = false) {
        if (!isEnabled()) {
            cancel()
            return
        }
        if (packageName == null || packageName !in ALLOWED_PACKAGES) return
        requestedPackage = packageName
        diagnosticPackage = packageName
        if (contentChanged) lastContentChangeAtMillis = System.currentTimeMillis()
        if (pendingTick == null) postTick(0L)
    }

    fun cancel() {
        pendingTick?.let(handler::removeCallbacks)
        pendingTick = null
        requestedPackage = null
        lastContentChangeAtMillis = 0L
        lastGenerationSignalAtMillis = 0L
        reportState("OFF")
    }

    private fun postTick(delayMillis: Long) {
        if (pendingTick != null) return
        val task = Runnable {
            pendingTick = null
            followOneStep()
        }
        pendingTick = task
        handler.postDelayed(task, delayMillis)
    }

    private fun followOneStep() {
        if (!isEnabled()) {
            cancel()
            return
        }
        val packageName = requestedPackage ?: return
        val now = System.currentTimeMillis()
        val root = obtainRoot(packageName)
        if (root == null) {
            if (isActivityRecent(now)) {
                reportState("WAITING_FOR_WINDOW")
                postTick(ROOT_RETRY_INTERVAL_MS)
            } else {
                stopFollowing("ROOT_UNAVAILABLE")
            }
            return
        }

        val scan = try {
            scanWindow(root)
        } finally {
            release(root)
        }
        if (scan.generating) lastGenerationSignalAtMillis = now

        // Keep following through brief accessibility-tree gaps and transient
        // missing Stop labels. Fresh content-change events extend the grace window.
        if (!isActivityRecent(now)) {
            scan.scrollTargets.forEach(::release)
            stopFollowing("GENERATION_SIGNAL_LOST")
            return
        }

        val rootBounds = Rect()
        // The root was recycled above, so use the captured viewport bounds from scan.
        scan.viewportBounds?.let(rootBounds::set)
        val orderedTargets = scan.scrollTargets
            .filter { target ->
                val bounds = Rect()
                runCatching { target.getBoundsInScreen(bounds) }
                bounds.width() >= (rootBounds.width() * MIN_SCROLL_WIDTH_RATIO).toInt() &&
                    bounds.bottom >= rootBounds.top + (rootBounds.height() * MIN_SCROLL_BOTTOM_RATIO).toInt()
            }
            .sortedByDescending { scrollPriority(it, rootBounds) }

        var scrolled = false
        for (target in orderedTargets) {
            try {
                if (!scrolled) {
                    val acceptedAction = performVerticalScroll(target)
                    if (acceptedAction != null) {
                        scrolled = true
                        reportState("SCROLL_ACTION_ACCEPTED action=$acceptedAction")
                    }
                }
            } catch (_: RuntimeException) {
                // A virtual WebView node can disappear between inspection and action.
            } finally {
                release(target)
            }
        }
        // Release targets rejected by the viewport filter as well.
        scan.scrollTargets.filterNot { candidate -> orderedTargets.any { it === candidate } }
            .forEach(::release)

        tickCount++
        if (scrolled) {
            reportState(if (scan.generating) "SCROLLING_GENERATION" else "SCROLLING_RECENT_CONTENT")
        } else {
            reportState("NO_SCROLL_ACTION_ACCEPTED")
        }
        postTick(FOLLOW_INTERVAL_MS)
    }

    private fun performVerticalScroll(target: AccessibilityNodeInfo): String? {
        if (runCatching { target.performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD) }.getOrDefault(false)) return "FORWARD"
        val downAction = AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_DOWN.id
        if (runCatching { target.performAction(downAction) }.getOrDefault(false)) return "DOWN"
        return null
    }

    private fun isActivityRecent(now: Long): Boolean =
        now - lastGenerationSignalAtMillis <= GENERATION_GRACE_MS ||
            now - lastContentChangeAtMillis <= CONTENT_CHANGE_GRACE_MS

    private fun stopFollowing(reason: String) {
        requestedPackage = null
        reportState("STOPPED_$reason")
    }

    private fun reportState(state: String) {
        if (state == lastReportedState && tickCount % DIAGNOSTIC_EVERY_TICKS != 0) return
        lastReportedState = state
        diagnostic("AUTO_FOLLOW package=${diagnosticPackage ?: "unknown"} state=$state ticks=$tickCount")
    }

    private fun obtainRoot(packageName: String): AccessibilityNodeInfo? {
        val active = try { service.rootInActiveWindow } catch (_: RuntimeException) { null }
        if (active != null) {
            val activePackage = runCatching { active.packageName?.toString() }.getOrNull()
            if (activePackage == packageName) return active
            release(active)
        }
        try {
            service.windows.forEach { window ->
                try {
                    val root = window.root ?: return@forEach
                    if (runCatching { root.packageName?.toString() }.getOrNull() == packageName) {
                        return root
                    }
                    release(root)
                } catch (_: RuntimeException) {
                    // Window roots may vanish during navigation or IME transitions.
                } finally {
                    recycleWindow(window)
                }
            }
        } catch (_: RuntimeException) {
            // Accessibility windows are transient; the next tick retries briefly.
        }
        return null
    }

    private data class WindowScan(
        val generating: Boolean,
        val scrollTargets: MutableList<AccessibilityNodeInfo>,
        val viewportBounds: Rect?
    )

    private fun scanWindow(root: AccessibilityNodeInfo): WindowScan {
        var generating = false
        var visited = 0
        val targets = mutableListOf<AccessibilityNodeInfo>()
        val viewport = Rect()
        runCatching { root.getBoundsInScreen(viewport) }

        fun visit(node: AccessibilityNodeInfo) {
            if (visited >= MAX_NODES) return
            visited++
            try {
                val label = listOfNotNull(
                    node.text?.toString(),
                    node.contentDescription?.toString()
                ).joinToString(" ").trim()
                val buttonLike = node.isClickable ||
                    node.className?.toString()?.contains("button", ignoreCase = true) == true
                if (buttonLike && AutoFollowGenerationSignal.isActiveControl(label, true)) {
                    generating = true
                }
                if (node.isScrollable && node.isVisibleToUser) {
                    targets += AccessibilityNodeInfo.obtain(node)
                }
                for (index in 0 until node.childCount) {
                    if (visited >= MAX_NODES) break
                    val child = try { node.getChild(index) } catch (_: RuntimeException) { null } ?: continue
                    try { visit(child) } finally { release(child) }
                }
            } catch (_: RuntimeException) {
                // Ignore stale virtual nodes and continue scanning the remaining tree.
            }
        }
        visit(root)
        return WindowScan(generating, targets, viewport.takeIf { !it.isEmpty })
    }

    private fun scrollPriority(node: AccessibilityNodeInfo, viewport: Rect): Long {
        val bounds = Rect()
        return try {
            node.getBoundsInScreen(bounds)
            val width = bounds.width().coerceAtLeast(0).toLong()
            val height = bounds.height().coerceAtLeast(0).toLong()
            val bottomCoverage = (bounds.bottom - viewport.top).coerceAtLeast(0).toLong()
            width * height + width * bottomCoverage
        } catch (_: RuntimeException) {
            0L
        }
    }

    @Suppress("DEPRECATION")
    private fun release(node: AccessibilityNodeInfo) {
        try { node.recycle() } catch (_: RuntimeException) { }
    }

    @Suppress("DEPRECATION")
    private fun recycleWindow(window: AccessibilityWindowInfo) {
        try { window.recycle() } catch (_: RuntimeException) { }
    }

    private companion object {
        const val FOLLOW_INTERVAL_MS = 250L
        const val ROOT_RETRY_INTERVAL_MS = 150L
        const val CONTENT_CHANGE_GRACE_MS = 5_000L
        const val GENERATION_GRACE_MS = 5_000L
        const val MAX_NODES = 2500
        const val MIN_SCROLL_WIDTH_RATIO = 0.55
        const val MIN_SCROLL_BOTTOM_RATIO = 0.35
        const val DIAGNOSTIC_EVERY_TICKS = 8
        val ALLOWED_PACKAGES = setOf("com.openai.chatgpt", "com.android.chrome", "mark.via.gp")
    }
}

/**
 * Only genuine text mutations extend the activity fallback. Generic window/subtree
 * changes also fire after accessibility scroll actions and must not keep Auto Follow alive.
 */
internal object AutoFollowActivitySignal {
    fun isMeaningfulContentChange(eventType: Int, contentChangeTypes: Int): Boolean =
        eventType == AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED ||
            (eventType == AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED &&
                (contentChangeTypes and AccessibilityEvent.CONTENT_CHANGE_TYPE_TEXT) != 0)
}

/** Strictly recognizes the visible UI control that ends an active model response. */
internal object AutoFollowGenerationSignal {
    fun isActiveControl(label: String, buttonLike: Boolean): Boolean {
        if (!buttonLike || label.isBlank()) return false
        val normalized = label.lowercase(Locale.ROOT).replace(Regex("\\s+"), " ").trim()
        return normalized == "stop" ||
            normalized.contains("stop generating") ||
            normalized.contains("stop generation") ||
            normalized.contains("stop streaming") ||
            normalized.contains("stop response") ||
            normalized.contains("cancel generation")
    }
}
