package org.hei.shouter.platform

import android.accessibilityservice.AccessibilityService
import android.graphics.Rect
import android.os.Handler
import android.os.Looper
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import java.util.Locale

/**
 * Keeps the ChatGPT conversation pinned to newly generated content.
 *
 * The controller only runs while the Owner has explicitly enabled Auto Follow and
 * a visible, clickable stop-generation control proves that a response is streaming.
 * It polls at 10 Hz during generation, issuing one forward-scroll action per tick.
 */
internal class AutoFollowController(
    private val service: AccessibilityService,
    private val isEnabled: () -> Boolean
) {
    private val handler = Handler(Looper.getMainLooper())
    private var requestedPackage: String? = null
    private var pendingTick: Runnable? = null

    fun onAccessibilityEvent(packageName: String?) {
        if (packageName == null || packageName !in ALLOWED_PACKAGES || !isEnabled()) {
            if (!isEnabled()) cancel()
            return
        }
        requestedPackage = packageName
        if (pendingTick == null) postTick(0L)
    }

    fun cancel() {
        pendingTick?.let(handler::removeCallbacks)
        pendingTick = null
        requestedPackage = null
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
        val root = obtainRoot(packageName) ?: return
        val scan = try {
            scanWindow(root)
        } finally {
            release(root)
        }
        if (!scan.generating) {
            requestedPackage = null
            scan.scrollTargets.forEach(::release)
            return
        }

        // Try the largest scrollable surface first. This avoids moving small nested
        // panes (for example the conversation sidebar) instead of the transcript.
        val orderedTargets = scan.scrollTargets.sortedByDescending { visibleArea(it) }
        var scrolled = false
        orderedTargets.forEach { target ->
            try {
                if (!scrolled && target.performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD)) {
                    // One page-sized accessibility scroll per 100 ms tick. Repeated
                    // ticks keep catching up as the streaming response grows.
                    scrolled = true
                }
            } catch (_: RuntimeException) {
                // A virtual WebView node can disappear between inspection and action.
            } finally {
                release(target)
            }
        }
        postTick(FOLLOW_INTERVAL_MS)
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
            // Accessibility windows are transient; the next content event retries.
        }
        return null
    }

    private data class WindowScan(
        val generating: Boolean,
        val scrollTargets: MutableList<AccessibilityNodeInfo>
    )

    private fun scanWindow(root: AccessibilityNodeInfo): WindowScan {
        var generating = false
        var visited = 0
        val targets = mutableListOf<AccessibilityNodeInfo>()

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
                if (node.isScrollable) targets += AccessibilityNodeInfo.obtain(node)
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
        return WindowScan(generating, targets)
    }

    private fun visibleArea(node: AccessibilityNodeInfo): Long {
        val bounds = Rect()
        return try {
            node.getBoundsInScreen(bounds)
            bounds.width().coerceAtLeast(0).toLong() * bounds.height().coerceAtLeast(0).toLong()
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
        const val FOLLOW_INTERVAL_MS = 100L
        const val MAX_NODES = 2500
        val ALLOWED_PACKAGES = setOf("com.openai.chatgpt", "com.android.chrome")
    }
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
