package com.shouter.app

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Path
import android.graphics.Rect
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.accessibility.AccessibilityEvent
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
    private var lastBrowserContentAt = 0L
    private var lastBrowserEventLogAt = 0L

    private fun isAutoScrollEnabled(): Boolean =
        service.getSharedPreferences(ShouterState.PREFS, android.content.Context.MODE_PRIVATE)
            .getBoolean(ShouterState.AUTO_SCROLL_ENABLED, true)

    fun onAccessibilityEvent(packageName: String?, eventType: Int?) {
        if (!isAutoScrollEnabled() || packageName == null || packageName !in ALLOWED_PACKAGES) return

        // Browser content changes start or refresh a short periodic-follow window.
        // Ignore scroll events so our own gestures cannot keep the loop alive.
        if (packageName in BROWSER_PACKAGES) {
            if (eventType != AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED) return
            val now = SystemClock.uptimeMillis()
            lastBrowserContentAt = now
            if (now - lastBrowserEventLogAt >= BROWSER_EVENT_LOG_INTERVAL_MS) {
                ShouterDiagnostics.record(
                    service, "SCROLL",
                    "Browser scroll trigger received · " + packageName + " · eventType=" + eventType
                )
                lastBrowserEventLogAt = now
            }
        }

        requestedPackage = packageName
        if (pendingTick == null) postTick(0L)
    }

    fun cancel() {
        pendingTick?.let(handler::removeCallbacks)
        pendingTick = null
        requestedPackage = null
        lastGenerationSignalAt = 0L
        lastGenerationPackage = null
        lastBrowserContentAt = 0L
        lastBrowserEventLogAt = 0L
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
            if (packageName in BROWSER_PACKAGES && isBrowserContentRecentlyActive(now)) {
                postTick(BROWSER_SCROLL_INTERVAL_MS)
            } else {
                retryDuringGenerationGrace(packageName, now)
            }
            return
        }

        val isBrowser = packageName in BROWSER_PACKAGES
        val scan = try {
            scanWindow(root, useRootAsBrowserTarget = isBrowser)
        } finally {
            root.recycle()
        }

        if (scan.generating) {
            lastGenerationSignalAt = now
            lastGenerationPackage = packageName
        }
        if (isBrowser && scan.bottomDisclaimerAboveComposer) {
            ShouterDiagnostics.record(
                service, "SCROLL",
                "Browser bottom disclaimer found above composer; auto-follow stopped · " + packageName
            )
            requestedPackage = null
            lastBrowserContentAt = 0L
            scan.scrollTargets.forEach(::release)
            return
        }
        if (!isBrowser && !isGenerationRecentlyActive(packageName, now)) {
            scan.scrollTargets.forEach(::release)
            requestedPackage = null
            lastGenerationSignalAt = 0L
            lastGenerationPackage = null
            return
        }

        // Prefer the largest scrollable surface, normally the conversation
        // transcript, rather than a nested sidebar or a small panel.
        val orderedTargets = if (isBrowser) {
            scan.scrollTargets
        } else {
            scan.scrollTargets.sortedByDescending(::visibleArea)
        }
        var scrolled = false
        orderedTargets.forEach { target ->
            try {
                if (!scrolled && target.isVisibleToUser && target.isEnabled) {
                    scrolled = if (packageName in BROWSER_PACKAGES) {
                        // Browser ACTION_SCROLL_FORWARD can move too little. A bounded upward
                        // swipe moves the conversation by a predictable portion
                        // of its visible scrollable area in Chrome and Via.
                        dispatchBrowserScroll(target) ||
                            target.performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD)
                    } else {
                        target.performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD)
                    }
                }
            } catch (_: RuntimeException) {
                // Accessibility nodes can disappear while the app redraws.
            } finally {
                release(target)
            }
        }

        if (isBrowser) {
            // Follow periodically while Chromium is still reporting conversation
            // content changes. A short quiet window stops scrolling after output
            // settles, without depending on a Stop-generating control.
            if (isBrowserContentRecentlyActive(SystemClock.uptimeMillis())) {
                postTick(BROWSER_SCROLL_INTERVAL_MS)
            } else {
                requestedPackage = null
            }
            return
        }

        // Native ChatGPT keeps its existing generation-gated polling behavior.
        postTick(FOLLOW_INTERVAL_MS)
    }

    private fun dispatchBrowserScroll(target: AccessibilityNodeInfo): Boolean {
        return try {
            val bounds = Rect()
            target.getBoundsInScreen(bounds)
            val height = bounds.height()
            if (height < MIN_CHROME_SCROLL_HEIGHT || bounds.width() < MIN_CHROME_SCROLL_WIDTH) {
                return false
            }

            val x = bounds.exactCenterX()
            val startY = bounds.top + height * CHROME_SWIPE_START_FRACTION
            val endY = bounds.top + height * CHROME_SWIPE_END_FRACTION
            val path = Path().apply {
                moveTo(x, startY)
                lineTo(x, endY)
            }
            val gesture = GestureDescription.Builder()
                .addStroke(
                    GestureDescription.StrokeDescription(
                        path,
                        0L,
                        CHROME_SWIPE_DURATION_MS
                    )
                )
                .build()
            val accepted = service.dispatchGesture(
                gesture,
                object : AccessibilityService.GestureResultCallback() {
                    override fun onCompleted(gestureDescription: GestureDescription?) {
                        ShouterDiagnostics.record(
                            service, "SCROLL", "Browser swipe completed"
                        )
                    }

                    override fun onCancelled(gestureDescription: GestureDescription?) {
                        ShouterDiagnostics.record(
                            service, "SCROLL", "Browser swipe cancelled by Android"
                        )
                    }
                },
                handler
            )
            ShouterDiagnostics.record(
                service, "SCROLL",
                "Browser swipe dispatch " + (if (accepted) "accepted" else "rejected") +
                    " · bounds=" + bounds.flattenToString()
            )
            accepted
        } catch (_: RuntimeException) {
            false
        }
    }

    private fun isBrowserContentRecentlyActive(now: Long): Boolean =
        lastBrowserContentAt > 0L && now - lastBrowserContentAt <= BROWSER_CONTENT_GRACE_MS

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
        val bottomDisclaimerAboveComposer: Boolean,
        val scrollTargets: MutableList<AccessibilityNodeInfo>
    )

    private fun scanWindow(
        root: AccessibilityNodeInfo,
        useRootAsBrowserTarget: Boolean = false
    ): WindowScan {
        var generating = false
        var composerTop = Int.MAX_VALUE
        var disclaimerBottom: Int? = null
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
                if (node.isVisibleToUser && node.isEnabled) {
                    val bounds = Rect()
                    node.getBoundsInScreen(bounds)
                    if (node.isEditable && bounds.height() > 0) {
                        composerTop = minOf(composerTop, bounds.top)
                    }
                    if (label.contains(BOTTOM_DISCLAIMER_LABEL)) {
                        disclaimerBottom = bounds.bottom
                    }
                }
                val buttonLike = node.isClickable ||
                    node.className?.toString()?.contains("button", ignoreCase = true) == true
                if (node.isVisibleToUser && node.isEnabled &&
                    buttonLike && isGenerationActiveLabel(label)
                ) {
                    generating = true
                }
                if (!useRootAsBrowserTarget && node.isScrollable && node.isVisibleToUser && node.isEnabled) {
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
        if (useRootAsBrowserTarget && root.isVisibleToUser && root.isEnabled && visibleArea(root) > 0L) {
            // Swipe within the app window itself. Browser accessibility trees
            // often expose nested scrollable nodes that are not the transcript.
            targets += AccessibilityNodeInfo.obtain(root)
        }
        val bottomDisclaimerAboveComposer =
            disclaimerBottom != null && composerTop != Int.MAX_VALUE &&
                disclaimerBottom!! <= composerTop
        return WindowScan(generating, bottomDisclaimerAboveComposer, targets)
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
        const val BROWSER_SCROLL_INTERVAL_MS = 1_000L
        const val BROWSER_CONTENT_GRACE_MS = 2_500L
        const val BROWSER_EVENT_LOG_INTERVAL_MS = 3_000L
        const val BOTTOM_DISCLAIMER_LABEL = "chatgpt can make mistakes. check important info."
        const val CHROME_SWIPE_DURATION_MS = 220L
        const val CHROME_SWIPE_START_FRACTION = 0.78f
        const val CHROME_SWIPE_END_FRACTION = 0.22f
        const val MIN_CHROME_SCROLL_HEIGHT = 300
        const val MIN_CHROME_SCROLL_WIDTH = 120
        const val GENERATION_END_GRACE_MS = 2_000L
        const val MAX_NODES = 2500
        const val CHROME_PACKAGE = "com.android.chrome"
        const val VIA_BROWSER_PACKAGE = "mark.via.gp"
        val BROWSER_PACKAGES = setOf(CHROME_PACKAGE, VIA_BROWSER_PACKAGE)
        val ALLOWED_PACKAGES = setOf("com.openai.chatgpt") + BROWSER_PACKAGES
    }
}
