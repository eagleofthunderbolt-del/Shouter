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
    private var lastBrowserContentAt = 0L
    private var lastBrowserEventLogAt = 0L
    private var lastResponseSamplePackage: String? = null
    private var lastResponseSampleLength = 0
    private var lastResponseSampleAt = 0L
    private var smoothedGrowthCharsPerSecond = 0.0
    private var lastBrowserFollowLogAt = 0L
    private var pendingBrowserScrollPackage: String? = null
    private var pendingBrowserScrollAt = 0L
    private var pendingBrowserTextBottom = 0
    private var pendingBrowserScrollY = 0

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
            lastBrowserContentAt = now
            if (now - lastBrowserEventLogAt >= BROWSER_EVENT_LOG_INTERVAL_MS) {
                ShouterDiagnostics.record(
                    service, "SCROLL",
                    "Browser response content changed · " + packageName + " · eventType=" + eventType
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
        lastResponseSamplePackage = null
        lastResponseSampleLength = 0
        lastResponseSampleAt = 0L
        smoothedGrowthCharsPerSecond = 0.0
        lastBrowserFollowLogAt = 0L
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
            scanWindow(root, isBrowser)
        } finally {
            root.recycle()
        }

        if (scan.generating) {
            lastGenerationSignalAt = now
            lastGenerationPackage = packageName
        }

        if (isBrowser) {
            val growthRate = updateResponseGrowth(packageName, scan.latestResponseTextLength, now)
            val scrollAccepted = followLatestBrowserText(scan, packageName, now, growthRate)
            if (isBrowserContentRecentlyActive(SystemClock.uptimeMillis())) {
                postTick(browserFollowInterval(growthRate, scrollAccepted))
            } else {
                requestedPackage = null
                resetResponseGrowth()
            }
            return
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
                val currentScrollY = viewport.scrollY

                // Verify the previous gesture against a fresh accessibility scan.
                // ACTION_SCROLL_FORWARD returning true only means Android accepted
                // the request; it does not prove that the browser actually moved.
                if (pendingBrowserScrollPackage == packageName &&
                    now - pendingBrowserScrollAt >= SCROLL_MOVEMENT_VERIFY_DELAY_MS
                ) {
                    val textMoved = pendingBrowserTextBottom - textBounds.bottom >= MIN_MEASURABLE_SCROLL_PX
                    val scrollPositionChanged = currentScrollY != pendingBrowserScrollY
                    val movementConfirmed = textMoved || scrollPositionChanged
                    ShouterDiagnostics.record(
                        service,
                        "SCROLL",
                        if (movementConfirmed) {
                            "Browser scroll movement confirmed · $packageName · textDelta=${pendingBrowserTextBottom - textBounds.bottom}px"
                        } else {
                            "Browser scroll accepted but no measurable movement · $packageName · trying another scrollable ancestor"
                        }
                    )
                    pendingBrowserScrollPackage = null

                    // Some browser trees expose a nested scrollable node that accepts
                    // the action but does not move the conversation. Try a distinct
                    // ancestor once, without changing the existing text/Send logic.
                    if (!movementConfirmed) {
                        val alternate = scan.scrollTargets
                            .sortedByDescending(::visibleArea)
                            .firstOrNull { candidate ->
                                val candidateBounds = Rect()
                                candidate.getBoundsInScreen(candidateBounds)
                                candidateBounds != viewportBounds
                            }
                        if (alternate != null &&
                            alternate.performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD)
                        ) {
                            acceptedCount++
                            pendingBrowserScrollPackage = packageName
                            pendingBrowserScrollAt = now
                            pendingBrowserTextBottom = textBounds.bottom
                            pendingBrowserScrollY = currentScrollY
                            attempted = true
                        }
                    }
                }

                // Only the newest edge matters. The beginning of a long response
                // may be above the viewport while its newest text is still visible.
                val overflowPx = if (boundsAvailable) {
                    (textBounds.bottom - viewportBounds.bottom).coerceAtLeast(0)
                } else {
                    1
                }

                if (overflowPx > 0 && pendingBrowserScrollPackage == null) {
                    attempted = true
                    val viewportHeight = viewportBounds.height().coerceAtLeast(1)
                    val pagesBehind = ((overflowPx + viewportHeight - 1) / viewportHeight)
                        .coerceAtLeast(1)
                    val growthBoost = when {
                        growthCharsPerSecond >= FAST_GROWTH_CHARS_PER_SECOND -> 3
                        growthCharsPerSecond >= MEDIUM_GROWTH_CHARS_PER_SECOND -> 2
                        else -> 1
                    }
                    val actionsToCatchUp = minOf(
                        MAX_CATCH_UP_ACTIONS.toLong(),
                        maxOf(pagesBehind, growthBoost.toLong())
                    ).coerceAtLeast(1).toInt()

                    for (step in 0 until actionsToCatchUp) {
                        if (!viewport.performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD)) break
                        acceptedCount++
                    }
                    if (acceptedCount > 0) {
                        pendingBrowserScrollPackage = packageName
                        pendingBrowserScrollAt = now
                        pendingBrowserTextBottom = textBounds.bottom
                        pendingBrowserScrollY = currentScrollY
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

            if (attempted && now - lastBrowserFollowLogAt >= BROWSER_FOLLOW_LOG_INTERVAL_MS) {
                val outcome = if (acceptedCount > 0) {
                    "scroll action dispatched x$acceptedCount; awaiting movement verification · growth≈${growthCharsPerSecond.toInt()} chars/s"
                } else {
                    "no scroll action dispatched · growth≈${growthCharsPerSecond.toInt()} chars/s"
                }
                ShouterDiagnostics.record(service, "SCROLL", "Browser follow · $packageName · $outcome")
                lastBrowserFollowLogAt = now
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
        if (lastResponseSamplePackage != packageName || lastResponseSampleAt == 0L ||
            currentLength < lastResponseSampleLength
        ) {
            lastResponseSamplePackage = packageName
            lastResponseSampleLength = currentLength
            lastResponseSampleAt = now
            smoothedGrowthCharsPerSecond = 0.0
            return 0.0
        }

        val elapsed = (now - lastResponseSampleAt).coerceAtLeast(1L)
        val addedCharacters = (currentLength - lastResponseSampleLength).coerceAtLeast(0)
        val measuredRate = addedCharacters * 1000.0 / elapsed
        smoothedGrowthCharsPerSecond = if (addedCharacters > 0) {
            if (smoothedGrowthCharsPerSecond == 0.0) measuredRate
            else (smoothedGrowthCharsPerSecond * 0.65) + (measuredRate * 0.35)
        } else {
            smoothedGrowthCharsPerSecond * 0.8
        }
        lastResponseSampleLength = currentLength
        lastResponseSampleAt = now
        return smoothedGrowthCharsPerSecond
    }

    private fun browserFollowInterval(growthCharsPerSecond: Double, scrollAccepted: Boolean): Long =
        when {
            scrollAccepted && growthCharsPerSecond >= FAST_GROWTH_CHARS_PER_SECOND -> FAST_BROWSER_SCROLL_INTERVAL_MS
            scrollAccepted && growthCharsPerSecond >= MEDIUM_GROWTH_CHARS_PER_SECOND -> MEDIUM_BROWSER_SCROLL_INTERVAL_MS
            else -> BROWSER_SCROLL_INTERVAL_MS
        }

    private fun resetResponseGrowth() {
        lastResponseSamplePackage = null
        lastResponseSampleLength = 0
        lastResponseSampleAt = 0L
        smoothedGrowthCharsPerSecond = 0.0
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
        const val SCROLL_MOVEMENT_VERIFY_DELAY_MS = 80L
        const val MIN_MEASURABLE_SCROLL_PX = 8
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
