package com.shouter.app

import android.accessibilityservice.AccessibilityService
import android.graphics.Rect
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import java.util.Locale

/**
 * Follows the newest assistant text in browser conversations.
 * Native ChatGPT keeps its existing generation-gated scroll behavior.
 */
class AutoFollowController(
    private val service: AccessibilityService
) {
    private val handler = Handler(Looper.getMainLooper())
    private var requestedPackage: String? = null
    private var pendingTick: Runnable? = null
    private var lastGenerationSignalAt = 0L
    private var lastGenerationPackage: String? = null
    private val pendingBrowserTicks = mutableMapOf<String, Runnable>()
    private val lastBrowserContentAtByPackage = mutableMapOf<String, Long>()
    private val lastBrowserEventLogAtByPackage = mutableMapOf<String, Long>()
    private val responseGrowthByPackage = mutableMapOf<String, ResponseGrowthSample>()
    private val lastBrowserFollowLogAtByPackage = mutableMapOf<String, Long>()

    private fun isAutoScrollEnabled(): Boolean =
        service.getSharedPreferences(ShouterState.PREFS, android.content.Context.MODE_PRIVATE)
            .getBoolean(ShouterState.AUTO_SCROLL_ENABLED, true)

    fun onAccessibilityEvent(packageName: String?, eventType: Int?) {
        if (!isAutoScrollEnabled() || packageName == null || packageName !in ALLOWED_PACKAGES) return

        // Browser content changes refresh the follow window. Ignore scroll events
        // so Shouter's own scrolling cannot keep the loop alive.
        if (packageName in BROWSER_PACKAGES) {
            if (eventType != AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED) return
            val now = SystemClock.uptimeMillis()
            lastBrowserContentAtByPackage[packageName] = now
            val lastLogAt = lastBrowserEventLogAtByPackage[packageName] ?: 0L
            if (now - lastLogAt >= BROWSER_EVENT_LOG_INTERVAL_MS) {
                ShouterDiagnostics.record(
                    service, "SCROLL",
                    "Browser response content changed · " + packageName + " · eventType=" + eventType
                )
                lastBrowserEventLogAtByPackage[packageName] = now
            }
            scheduleBrowserTick(packageName, 0L)
            return
        }

        requestedPackage = packageName
        if (pendingTick == null) postTick(0L)
    }

    fun cancel() {
        pendingTick?.let(handler::removeCallbacks)
        pendingTick = null
        requestedPackage = null
        pendingBrowserTicks.values.forEach(handler::removeCallbacks)
        pendingBrowserTicks.clear()
        lastGenerationSignalAt = 0L
        lastGenerationPackage = null
        lastBrowserContentAtByPackage.clear()
        lastBrowserEventLogAtByPackage.clear()
        responseGrowthByPackage.clear()
        lastBrowserFollowLogAtByPackage.clear()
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

        val scan = try {
            scanWindow(root, false)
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

        // Preserve native ChatGPT's existing scroll-target selection and action.
        val orderedTargets = scan.scrollTargets.sortedByDescending(::visibleArea)
        var scrolled = false
        orderedTargets.forEach { target ->
            try {
                if (!scrolled && target.isVisibleToUser && target.isEnabled) {
                    scrolled = target.performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD)
                }
            } catch (_: RuntimeException) {
                // Accessibility nodes can disappear while the app redraws.
            } finally {
                release(target)
            }
        }
        postTick(FOLLOW_INTERVAL_MS)
    }

    private data class ResponseGrowthSample(
        var length: Int,
        var at: Long,
        var smoothedRate: Double
    )

    /** Each browser gets its own follow loop so split-screen events cannot starve one another. */
    private fun scheduleBrowserTick(packageName: String, delayMillis: Long) {
        if (pendingBrowserTicks.containsKey(packageName)) return
        val task = Runnable {
            pendingBrowserTicks.remove(packageName)
            followBrowserOneStep(packageName)
        }
        pendingBrowserTicks[packageName] = task
        handler.postDelayed(task, delayMillis)
    }

    private fun followBrowserOneStep(packageName: String) {
        if (!isAutoScrollEnabled()) {
            cancel()
            return
        }
        val now = SystemClock.uptimeMillis()
        val root = obtainLargestAppWindow(packageName)
        if (root == null) {
            if (isBrowserContentRecentlyActive(packageName, now)) {
                scheduleBrowserTick(packageName, BROWSER_SCROLL_INTERVAL_MS)
            } else {
                clearBrowserState(packageName)
            }
            return
        }

        val scan = try {
            scanWindow(root, true)
        } finally {
            root.recycle()
        }
        val growthRate = updateResponseGrowth(packageName, scan.latestResponseTextLength, now)
        val scrollAccepted = followLatestBrowserText(scan, packageName, now, growthRate)
        if (isBrowserContentRecentlyActive(packageName, SystemClock.uptimeMillis())) {
            scheduleBrowserTick(packageName, browserFollowInterval(growthRate, scrollAccepted))
        } else {
            clearBrowserState(packageName)
            scan.scrollTargets.forEach(::release)
        }
    }

    private fun clearBrowserState(packageName: String) {
        responseGrowthByPackage.remove(packageName)
        lastBrowserContentAtByPackage.remove(packageName)
        lastBrowserFollowLogAtByPackage.remove(packageName)
    }

    /**
     * Keep the newest response text in view. When generation grows faster than
     * one scroll step can follow, estimate the overflow in viewport-sized pages
     * and issue a short catch-up burst. The next tick remeasures the real bounds.
     */
    private fun followLatestBrowserText(
        scan: WindowScan,
        packageName: String,
        now: Long,
        growthCharsPerSecond: Double
    ): Boolean {
        val latestText = scan.latestResponseNode
        val viewport = scan.latestTextViewport
        var attempted = false
        var acceptedCount = 0
        try {
            if (latestText != null && viewport != null) {
                val textBounds = Rect()
                val viewportBounds = Rect()
                latestText.getBoundsInScreen(textBounds)
                viewport.getBoundsInScreen(viewportBounds)

                val boundsAvailable = textBounds.width() > 0 && textBounds.height() > 0 &&
                    viewportBounds.width() > 0 && viewportBounds.height() > 0
                // Only the newest edge matters. The beginning of a long response
                // may be above the viewport while its newest text is still visible.
                val overflowPx = if (boundsAvailable) {
                    (textBounds.bottom - viewportBounds.bottom).coerceAtLeast(0)
                } else {
                    1
                }

                // Browser accessibility text bounds often describe only the visible
                // fragment, so overflow can remain zero while new response content
                // is being appended below the viewport. Always request at least one
                // forward scroll during an active content-change window.
                attempted = true
                val viewportHeight = viewportBounds.height().coerceAtLeast(1)
                val pagesBehind = if (boundsAvailable) {
                    ((overflowPx + viewportHeight - 1) / viewportHeight).coerceAtLeast(1)
                } else {
                    1
                }
                val growthBoost = when {
                    growthCharsPerSecond >= FAST_GROWTH_CHARS_PER_SECOND -> 3
                    growthCharsPerSecond >= MEDIUM_GROWTH_CHARS_PER_SECOND -> 2
                    else -> 1
                }
                val actionsToCatchUp = minOf(
                    MAX_CATCH_UP_ACTIONS.toLong(),
                    maxOf(pagesBehind.toLong(), growthBoost.toLong())
                ).coerceAtLeast(1).toInt()

                for (step in 0 until actionsToCatchUp) {
                    if (!viewport.performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD)) break
                    acceptedCount++
                }

                // Some browsers expose a nested scrollable node as the response
                // viewport. If that node rejects the action, try the other visible
                // scroll containers before giving up.
                if (acceptedCount == 0) {
                    scan.scrollTargets
                        .asSequence()
                        .filter { it.isVisibleToUser && it.isEnabled }
                        .sortedByDescending(::visibleArea)
                        .forEach { target ->
                            if (acceptedCount == 0 &&
                                target.performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD)
                            ) {
                                acceptedCount++
                            }
                        }
                }
            } else {
                // Fallback only when the browser exposes no identifiable response text.
                val fallback = scan.scrollTargets.maxByOrNull(::visibleArea)
                if (fallback != null) {
                    attempted = true
                    if (fallback.performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD)) {
                        acceptedCount = 1
                    }
                }
            }

            val lastLogAt = lastBrowserFollowLogAtByPackage[packageName] ?: 0L
            if (attempted && now - lastLogAt >= BROWSER_FOLLOW_LOG_INTERVAL_MS) {
                val outcome = if (acceptedCount > 0) {
                    "catch-up scroll accepted x$acceptedCount · growth≈${growthCharsPerSecond.toInt()} chars/s"
                } else {
                    "catch-up scroll was not accepted · growth≈${growthCharsPerSecond.toInt()} chars/s"
                }
                ShouterDiagnostics.record(service, "SCROLL", "Browser follow · $packageName · $outcome")
                lastBrowserFollowLogAtByPackage[packageName] = now
            }
        } catch (_: RuntimeException) {
            // The browser may replace virtual nodes while the response is streaming.
        } finally {
            latestText?.let(::release)
            viewport?.let(::release)
            scan.scrollTargets.forEach(::release)
        }
        return acceptedCount > 0
    }

    private fun updateResponseGrowth(packageName: String, currentLength: Int, now: Long): Double {
        val sample = responseGrowthByPackage[packageName]
        if (sample == null || now <= sample.at || currentLength < sample.length) {
            responseGrowthByPackage[packageName] = ResponseGrowthSample(currentLength, now, 0.0)
            return 0.0
        }

        val elapsed = (now - sample.at).coerceAtLeast(1L)
        val addedCharacters = (currentLength - sample.length).coerceAtLeast(0)
        val measuredRate = addedCharacters * 1000.0 / elapsed
        sample.smoothedRate = if (addedCharacters > 0) {
            if (sample.smoothedRate == 0.0) measuredRate
            else (sample.smoothedRate * 0.65) + (measuredRate * 0.35)
        } else {
            sample.smoothedRate * 0.8
        }
        sample.length = currentLength
        sample.at = now
        return sample.smoothedRate
    }

    private fun browserFollowInterval(growthCharsPerSecond: Double, scrollAccepted: Boolean): Long =
        when {
            scrollAccepted && growthCharsPerSecond >= FAST_GROWTH_CHARS_PER_SECOND -> FAST_BROWSER_SCROLL_INTERVAL_MS
            scrollAccepted && growthCharsPerSecond >= MEDIUM_GROWTH_CHARS_PER_SECOND -> MEDIUM_BROWSER_SCROLL_INTERVAL_MS
            else -> BROWSER_SCROLL_INTERVAL_MS
        }

    private fun isBrowserContentRecentlyActive(packageName: String, now: Long): Boolean {
        val lastContentAt = lastBrowserContentAtByPackage[packageName] ?: 0L
        return lastContentAt > 0L && now - lastContentAt <= BROWSER_CONTENT_GRACE_MS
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
        val latestResponseNode: AccessibilityNodeInfo?,
        val latestTextViewport: AccessibilityNodeInfo?,
        val latestResponseTextLength: Int,
        val scrollTargets: MutableList<AccessibilityNodeInfo>
    )

    private fun scanWindow(root: AccessibilityNodeInfo, browser: Boolean): WindowScan {
        var generating = false
        var visited = 0
        val targets = mutableListOf<AccessibilityNodeInfo>()
        val scrollablePath = mutableListOf<AccessibilityNodeInfo>()
        var latestResponseNode: AccessibilityNodeInfo? = null
        var latestTextViewport: AccessibilityNodeInfo? = null
        var latestResponseTextLength = 0

        fun visit(node: AccessibilityNodeInfo) {
            if (visited >= MAX_NODES) return
            visited++
            var addedToScrollablePath = false
            try {
                val text = node.text?.toString()?.trim().orEmpty()
                val label = listOfNotNull(
                    text.takeIf { it.isNotBlank() },
                    node.contentDescription?.toString()
                ).joinToString(" ").lowercase(Locale.ROOT)
                    .replace(Regex("\\s+"), " ").trim()

                val buttonLike = node.isClickable ||
                    node.className?.toString()?.contains("button", ignoreCase = true) == true
                if (buttonLike && isGenerationActiveLabel(label)) {
                    generating = true
                }

                if (node.isScrollable && node.isVisibleToUser && node.isEnabled) {
                    targets += AccessibilityNodeInfo.obtain(node)
                    scrollablePath += AccessibilityNodeInfo.obtain(node)
                    addedToScrollablePath = true
                }

                if (browser && scrollablePath.isNotEmpty() &&
                    isLatestResponseTextCandidate(node, text, label, buttonLike)
                ) {
                    latestResponseNode?.let(::release)
                    latestTextViewport?.let(::release)
                    latestResponseNode = AccessibilityNodeInfo.obtain(node)
                    latestResponseTextLength = text.length
                    latestTextViewport = scrollablePath
                        .maxByOrNull(::visibleArea)
                        ?.let { AccessibilityNodeInfo.obtain(it) }
                }

                for (index in 0 until node.childCount) {
                    if (visited >= MAX_NODES) break
                    val child = try { node.getChild(index) } catch (_: RuntimeException) { null } ?: continue
                    try { visit(child) } finally { release(child) }
                }
            } catch (_: RuntimeException) {
                // Ignore stale virtual nodes and continue scanning.
            } finally {
                if (addedToScrollablePath) {
                    scrollablePath.removeAt(scrollablePath.lastIndex).let(::release)
                }
            }
        }

        visit(root)
        scrollablePath.forEach(::release)
        return WindowScan(
            generating,
            latestResponseNode,
            latestTextViewport,
            latestResponseTextLength,
            targets
        )
    }

    private fun isLatestResponseTextCandidate(
        node: AccessibilityNodeInfo,
        text: String,
        label: String,
        buttonLike: Boolean
    ): Boolean {
        if (text.isBlank() || node.isEditable || buttonLike) return false
        if (label.contains(BOTTOM_DISCLAIMER_LABEL)) return false
        if (label == "stop" || label.contains("stop generating") ||
            label.contains("regenerate") || label == "copy" ||
            label == "good response" || label == "bad response"
        ) return false
        return true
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
        const val BROWSER_SCROLL_INTERVAL_MS = 100L
        const val MEDIUM_BROWSER_SCROLL_INTERVAL_MS = 75L
        const val FAST_BROWSER_SCROLL_INTERVAL_MS = 50L
        const val MEDIUM_GROWTH_CHARS_PER_SECOND = 220.0
        const val FAST_GROWTH_CHARS_PER_SECOND = 450.0
        const val MAX_CATCH_UP_ACTIONS = 4
        const val BROWSER_CONTENT_GRACE_MS = 2_500L
        const val BROWSER_EVENT_LOG_INTERVAL_MS = 3_000L
        const val BROWSER_FOLLOW_LOG_INTERVAL_MS = 3_000L
        const val BOTTOM_DISCLAIMER_LABEL = "chatgpt can make mistakes. check important info."
        const val GENERATION_END_GRACE_MS = 2_000L
        const val MAX_NODES = 2500
        const val CHROME_PACKAGE = "com.android.chrome"
        const val VIA_BROWSER_PACKAGE = "mark.via.gp"
        val BROWSER_PACKAGES = setOf(CHROME_PACKAGE, VIA_BROWSER_PACKAGE)
        val ALLOWED_PACKAGES = setOf("com.openai.chatgpt") + BROWSER_PACKAGES
    }
}
