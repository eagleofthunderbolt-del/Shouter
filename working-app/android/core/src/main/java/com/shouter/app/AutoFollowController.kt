package com.shouter.app

import android.accessibilityservice.AccessibilityService
import android.graphics.Rect
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import java.util.Locale

/**
 * Keeps the active ChatGPT conversation following newly generated content.
 * It only scrolls while a visible Stop-generation control proves that a
 * response is still being generated, with a short grace period for transient
 * accessibility-tree or window changes.
 */
class AutoFollowController(
    private val service: AccessibilityService
) {
    private val handler = Handler(Looper.getMainLooper())
    private var requestedPackage: String? = null
    private var pendingTick: Runnable? = null
    private var lastGenerationSignalAt = 0L
    private var lastGenerationPackage: String? = null

    private fun isAutoScrollEnabled(): Boolean =
        service.getSharedPreferences(ShouterState.PREFS, android.content.Context.MODE_PRIVATE)
            .getBoolean(ShouterState.AUTO_SCROLL_ENABLED, true)

    fun onAccessibilityEvent(packageName: String?) {
        if (!isAutoScrollEnabled() || packageName == null || packageName !in ALLOWED_PACKAGES) return
        requestedPackage = packageName
        if (pendingTick == null) postTick(0L)
    }

    fun cancel() {
        pendingTick?.let(handler::removeCallbacks)
        pendingTick = null
        requestedPackage = null
        lastGenerationSignalAt = 0L
        lastGenerationPackage = null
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
        if (!isAutoScrollEnabled()) {
            cancel()
            return
        }
        val packageName = requestedPackage ?: return
        val now = SystemClock.uptimeMillis()
        val root = obtainLargestAppWindow(packageName)
        if (root == null) {
            retryDuringGenerationGrace(packageName, now)
            return
        }

        val scan = try {
            scanWindow(root)
        } finally {
            root.recycle()
        }

        if (scan.generating) {
            lastGenerationSignalAt = now
            lastGenerationPackage = packageName
        }
        if (!isGenerationRecentlyActive(packageName, now)) {
            scan.scrollTargets.forEach(::release)
            requestedPackage = null
            lastGenerationSignalAt = 0L
            lastGenerationPackage = null
            return
        }

        // Prefer the largest scrollable surface, which is normally the transcript,
        // rather than a nested sidebar or a small panel.
        val orderedTargets = scan.scrollTargets.sortedByDescending(::visibleArea)
        var scrolled = false
        orderedTargets.forEach { target ->
            try {
                if (!scrolled && target.isVisibleToUser && target.isEnabled) {
                    // Chrome's accessibility scroll step was too small in device
                    // testing. Apply two forward steps per tick there; keep the
                    // native ChatGPT app's existing single-step behavior unchanged.
                    val steps = if (packageName == CHROME_PACKAGE) {
                        CHROME_SCROLL_ACTIONS_PER_TICK
                    } else {
                        1
                    }
                    for (step in 0 until steps) {
                        if (!target.performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD)) break
                        scrolled = true
                    }
                }
            } catch (_: RuntimeException) {
                // Accessibility nodes can disappear while the app redraws.
            } finally {
                release(target)
            }
        }

        // Reacquire the window and scroll target on the next tick, even if this
        // snapshot temporarily misses them.
        postTick(FOLLOW_INTERVAL_MS)
    }

    private fun retryDuringGenerationGrace(packageName: String, now: Long) {
        if (isGenerationRecentlyActive(packageName, now)) {
            postTick(FOLLOW_INTERVAL_MS)
        } else {
            requestedPackage = null
            lastGenerationSignalAt = 0L
            lastGenerationPackage = null
        }
    }

    private fun isGenerationRecentlyActive(packageName: String, now: Long): Boolean =
        lastGenerationPackage == packageName && lastGenerationSignalAt > 0L &&
            now - lastGenerationSignalAt <= GENERATION_END_GRACE_MS

    private fun obtainLargestAppWindow(packageName: String): AccessibilityNodeInfo? {
        var selectedRoot: AccessibilityNodeInfo? = null
        var selectedArea = -1L
        try {
            service.windows.forEach { window ->
                var root: AccessibilityNodeInfo? = null
                try {
                    val candidateRoot = window.root ?: return@forEach
                    root = candidateRoot
                    if (candidateRoot.packageName?.toString() != packageName) return@forEach
                    val area = visibleArea(candidateRoot)
                    if (area > selectedArea) {
                        selectedRoot?.let(::release)
                        selectedRoot = candidateRoot
                        root = null
                        selectedArea = area
                    }
                } catch (_: RuntimeException) {
                    // Window roots are transient during navigation and IME changes.
                } finally {
                    root?.let(::release)
                    recycleWindow(window)
                }
            }
        } catch (_: RuntimeException) {
            // The next tick retries if the window list is temporarily unavailable.
        }
        return selectedRoot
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
                ).joinToString(" ").lowercase(Locale.ROOT)
                    .replace(Regex("\\s+"), " ").trim()
                val buttonLike = node.isClickable ||
                    node.className?.toString()?.contains("button", ignoreCase = true) == true
                if (node.isVisibleToUser && node.isEnabled &&
                    buttonLike && isGenerationActiveLabel(label)
                ) {
                    generating = true
                }
                if (node.isScrollable && node.isVisibleToUser && node.isEnabled) {
                    targets += AccessibilityNodeInfo.obtain(node)
                }
                for (index in 0 until node.childCount) {
                    if (visited >= MAX_NODES) break
                    val child = try { node.getChild(index) } catch (_: RuntimeException) { null } ?: continue
                    try { visit(child) } finally { release(child) }
                }
            } catch (_: RuntimeException) {
                // Ignore stale virtual nodes and continue scanning.
            }
        }

        visit(root)
        return WindowScan(generating, targets)
    }

    private fun isGenerationActiveLabel(label: String): Boolean {
        return label == "stop" ||
            label.contains("stop generating") ||
            label.contains("stop generation") ||
            label.contains("stop streaming") ||
            label.contains("stop response") ||
            label.contains("cancel generation")
    }

    private fun visibleArea(node: AccessibilityNodeInfo): Long {
        val bounds = Rect()
        return try {
            node.getBoundsInScreen(bounds)
            bounds.width().coerceAtLeast(0).toLong() *
                bounds.height().coerceAtLeast(0).toLong()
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
        const val FOLLOW_INTERVAL_MS = 200L
        const val CHROME_SCROLL_ACTIONS_PER_TICK = 2
        const val GENERATION_END_GRACE_MS = 2_000L
        const val MAX_NODES = 2500
        const val CHROME_PACKAGE = "com.android.chrome"
        val ALLOWED_PACKAGES = setOf("com.openai.chatgpt", CHROME_PACKAGE)
    }
}
