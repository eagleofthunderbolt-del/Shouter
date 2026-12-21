package com.shouter.app

import android.accessibilityservice.AccessibilityService
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo

/**
 * Event-driven scrolling for browser conversations.
 *
 * Browser scrolling is deliberately one-shot: a content-change event may cause
 * one scroll action, but it never starts a repeating timer. Native ChatGPT keeps
 * its generation-gated follow behavior.
 */
class AutoFollowController(
    private val service: AccessibilityService
) {
    private val handler = Handler(Looper.getMainLooper())
    private var nativePackage: String? = null
    private var nativeTick: Runnable? = null
    private var nativeGenerationSeenAt = 0L
    private val browserTasks = mutableMapOf<String, Runnable>()
    private val browserLastScrollAt = mutableMapOf<String, Long>()

    private fun isEnabled(): Boolean =
        service.getSharedPreferences(ShouterState.PREFS, Context.MODE_PRIVATE)
            .getBoolean(ShouterState.AUTO_SCROLL_ENABLED, true)

    fun onAccessibilityEvent(packageName: String?, eventType: Int?) {
        if (!isEnabled() || packageName == null || packageName !in ALLOWED_PACKAGES) return

        if (packageName in BROWSER_PACKAGES) {
            // Browser follow is driven only by content changes. Scroll events and
            // unrelated accessibility events never start a scroll operation.
            if (eventType == AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED) {
                scheduleBrowserScroll(packageName)
            }
            return
        }

        if (eventType == AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED ||
            eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED
        ) {
            nativePackage = packageName
            if (nativeTick == null) postNativeTick(0L)
        }
    }

    fun cancel() {
        nativeTick?.let(handler::removeCallbacks)
        nativeTick = null
        nativePackage = null
        nativeGenerationSeenAt = 0L
        browserTasks.values.forEach(handler::removeCallbacks)
        browserTasks.clear()
        browserLastScrollAt.clear()
    }

    private fun scheduleBrowserScroll(packageName: String) {
        if (browserTasks.containsKey(packageName)) return
        val task = Runnable {
            browserTasks.remove(packageName)
            if (!isEnabled()) return@Runnable
            val now = SystemClock.uptimeMillis()
            val last = browserLastScrollAt[packageName] ?: 0L
            if (now - last < BROWSER_SCROLL_COOLDOWN_MS) return@Runnable
            if (scrollLargestVisibleContainer(packageName)) {
                browserLastScrollAt[packageName] = now
                ShouterDiagnostics.record(service, "SCROLL", "Browser event-driven scroll accepted · $packageName")
            }
        }
        browserTasks[packageName] = task
        handler.postDelayed(task, BROWSER_LAYOUT_SETTLE_MS)
    }

    private fun postNativeTick(delayMillis: Long) {
        if (nativeTick != null) return
        val task = Runnable {
            nativeTick = null
            followNativeGeneration()
        }
        nativeTick = task
        handler.postDelayed(task, delayMillis)
    }

    private fun followNativeGeneration() {
        if (!isEnabled()) {
            cancel()
            return
        }
        val packageName = nativePackage ?: return
        val scan = scanWindow(packageName) ?: run {
            stopNativeFollow()
            return
        }
        val now = SystemClock.uptimeMillis()
        if (scan.generating) {
            nativeGenerationSeenAt = now
            scroll(scan.targets)
            postNativeTick(NATIVE_FOLLOW_INTERVAL_MS)
        } else if (nativeGenerationSeenAt > 0L &&
            now - nativeGenerationSeenAt <= NATIVE_GENERATION_END_GRACE_MS
        ) {
            scroll(scan.targets)
            postNativeTick(NATIVE_FOLLOW_INTERVAL_MS)
        } else {
            releaseAll(scan.targets)
            stopNativeFollow()
        }
    }

    private fun stopNativeFollow() {
        nativePackage = null
        nativeGenerationSeenAt = 0L
    }

    private data class WindowScan(
        val generating: Boolean,
        val targets: MutableList<AccessibilityNodeInfo>
    )

    private fun scanWindow(packageName: String): WindowScan? {
        val root = obtainLargestAppWindow(packageName) ?: return null
        var generating = false
        val targets = mutableListOf<AccessibilityNodeInfo>()
        var visited = 0

        fun visit(node: AccessibilityNodeInfo) {
            if (visited++ >= MAX_NODES) return
            try {
                val label = listOfNotNull(
                    node.text?.toString(),
                    node.contentDescription?.toString()
                ).joinToString(" ").lowercase()
                val buttonLike = node.isClickable ||
                    node.className?.toString()?.contains("button", ignoreCase = true) == true
                if (node.isVisibleToUser && node.isEnabled && buttonLike &&
                    ACTIVE_GENERATION_LABELS.any(label::contains)
                ) {
                    generating = true
                }
                if (node.isScrollable && node.isVisibleToUser && node.isEnabled) {
                    targets += AccessibilityNodeInfo.obtain(node)
                }
                for (index in 0 until node.childCount) {
                    val child = try { node.getChild(index) } catch (_: RuntimeException) { null } ?: continue
                    try { visit(child) } finally { release(child) }
                }
            } catch (_: RuntimeException) {
                // Accessibility nodes may become stale while the app redraws.
            }
        }

        try {
            visit(root)
        } finally {
            release(root)
        }
        return WindowScan(generating, targets)
    }

    private fun scrollLargestVisibleContainer(packageName: String): Boolean {
        val scan = scanWindow(packageName) ?: return false
        return scroll(scan.targets)
    }

    private fun scroll(targets: MutableList<AccessibilityNodeInfo>): Boolean {
        var accepted = false
        try {
            val ordered = targets.sortedByDescending(::visibleArea)
            for (target in ordered) {
                try {
                    if (!accepted && target.isVisibleToUser && target.isEnabled) {
                        accepted = target.performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD)
                    }
                } catch (_: RuntimeException) {
                    // Ignore a container that disappeared during the action.
                }
            }
        } finally {
            releaseAll(targets)
        }
        return accepted
    }

    private fun obtainLargestAppWindow(packageName: String): AccessibilityNodeInfo? {
        var selected: AccessibilityNodeInfo? = null
        var selectedArea = -1L
        try {
            service.windows.forEach { window ->
                var candidate: AccessibilityNodeInfo? = null
                try {
                    candidate = window.root ?: return@forEach
                    if (candidate.packageName?.toString() != packageName) return@forEach
                    val area = visibleArea(candidate)
                    if (area > selectedArea) {
                        selected?.let(::release)
                        selected = candidate
                        candidate = null
                        selectedArea = area
                    }
                } catch (_: RuntimeException) {
                    // Window roots are transient during focus and IME changes.
                } finally {
                    candidate?.let(::release)
                    recycleWindow(window)
                }
            }
        } catch (_: RuntimeException) {
            // A later accessibility event can retry when windows are available.
        }
        return selected
    }

    private fun visibleArea(node: AccessibilityNodeInfo): Long {
        val bounds = android.graphics.Rect()
        return try {
            node.getBoundsInScreen(bounds)
            bounds.width().coerceAtLeast(0).toLong() *
                bounds.height().coerceAtLeast(0).toLong()
        } catch (_: RuntimeException) {
            0L
        }
    }

    private fun releaseAll(nodes: List<AccessibilityNodeInfo>) {
        nodes.forEach(::release)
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
        const val MAX_NODES = 2500
        const val BROWSER_LAYOUT_SETTLE_MS = 120L
        const val BROWSER_SCROLL_COOLDOWN_MS = 250L
        const val NATIVE_FOLLOW_INTERVAL_MS = 200L
        const val NATIVE_GENERATION_END_GRACE_MS = 2_000L
        val ACTIVE_GENERATION_LABELS = listOf(
            "stop", "stop generating", "stop generation", "stop streaming",
            "stop response", "cancel generation"
        )
        val BROWSER_PACKAGES = setOf("com.android.chrome", "mark.via.gp")
        val ALLOWED_PACKAGES = setOf("com.openai.chatgpt") + BROWSER_PACKAGES
    }
}
