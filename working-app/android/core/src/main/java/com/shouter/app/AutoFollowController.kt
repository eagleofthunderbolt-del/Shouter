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
    private val browserContentAt = mutableMapOf<String, Long>()
    private val browserTicks = mutableMapOf<String, Runnable>()
    private var lastBrowserEventLogAt = 0L
    private data class ResponseSample(var length: Int, var sampledAt: Long, var growthRate: Double)
    private val responseSamples = mutableMapOf<String, ResponseSample>()
    private val lastBrowserFollowLogAt = mutableMapOf<String, Long>()
    private val preferredBrowserScrollTarget = mutableMapOf<String, Int>()
    private data class PendingScrollVerification(val top: Int, val targetIndex: Int)
    private val pendingScrollVerifications = mutableMapOf<String, PendingScrollVerification>()
    private val manualScrollPaused = mutableSetOf<String>()
    private val lastBrowserScrollY = mutableMapOf<String, Int>()
    private val lastOwnScrollAt = mutableMapOf<String, Long>()

    private fun isAutoScrollEnabled(): Boolean =
        service.getSharedPreferences(ShouterState.PREFS, android.content.Context.MODE_PRIVATE)
            .getBoolean(ShouterState.AUTO_SCROLL_ENABLED, true)

    fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (!isAutoScrollEnabled() || event == null) return
        val packageName = event.packageName?.toString() ?: return
        if (packageName !in ALLOWED_PACKAGES) return
        if (packageName in BROWSER_PACKAGES) {
            when (event.eventType) {
                AccessibilityEvent.TYPE_VIEW_SCROLLED -> {
                    handleBrowserScrollEvent(event, packageName)
                    return
                }
                AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED -> {
                    val now = SystemClock.uptimeMillis()
                    browserContentAt[packageName] = now
                    if (now - lastBrowserEventLogAt >= BROWSER_EVENT_LOG_INTERVAL_MS) {
                        ShouterDiagnostics.record(service, "SCROLL",
                            "Browser response content changed · " + packageName + " · eventType=" + event.eventType)
                        lastBrowserEventLogAt = now
                    }
                    if (packageName !in manualScrollPaused) scheduleBrowserTick(packageName, 0L)
                    return
                }
                else -> return
            }
        }
        requestedPackage = packageName
        if (pendingTick == null) postTick(0L)
    }

    private fun handleBrowserScrollEvent(event: AccessibilityEvent, packageName: String) {
        val scrollY = event.scrollY
        if (scrollY < 0) return
        val now = SystemClock.uptimeMillis()
        val previous = lastBrowserScrollY.put(packageName, scrollY)
        if (now - (lastOwnScrollAt[packageName] ?: 0L) <= OWN_SCROLL_EVENT_GRACE_MS || previous == null) return
        val delta = scrollY - previous
        if (delta <= -MANUAL_SCROLL_THRESHOLD_PX) {
            if (manualScrollPaused.add(packageName)) {
                browserTicks.remove(packageName)?.let(handler::removeCallbacks)
                ShouterDiagnostics.record(service, "SCROLL",
                    "Browser follow paused after manual upward scroll · ${packageName}")
            }
        } else if (delta >= MANUAL_SCROLL_THRESHOLD_PX && packageName in manualScrollPaused) {
            manualScrollPaused.remove(packageName)
            ShouterDiagnostics.record(service, "SCROLL",
                "Browser follow resumed after manual downward scroll · ${packageName}")
            if (isBrowserContentRecentlyActive(packageName, now)) scheduleBrowserTick(packageName, 0L)
        }
    }

    private fun scheduleBrowserTick(packageName: String, delayMillis: Long) {
        if (packageName in manualScrollPaused || browserTicks.containsKey(packageName)) return
        val task = Runnable {
            browserTicks.remove(packageName)
            followBrowserPackage(packageName)
        }
        browserTicks[packageName] = task
        handler.postDelayed(task, delayMillis)
    }

    private fun followBrowserPackage(packageName: String) {
        if (!isAutoScrollEnabled() || packageName in manualScrollPaused) return
        val now = SystemClock.uptimeMillis()
        if (!isBrowserContentRecentlyActive(packageName, now)) {
            resetResponseGrowth(packageName)
            return
        }
        val root = obtainLargestAppWindow(packageName)
        if (root == null) {
            scheduleBrowserTick(packageName, BROWSER_SCROLL_INTERVAL_MS)
            return
        }
        val scan = try { scanWindow(root, true) } finally { root.recycle() }
        verifyPreviousBrowserScroll(scan, packageName)
        val growthRate = updateResponseGrowth(packageName, scan.latestResponseTextLength, now)
        val scrollAccepted = followLatestBrowserText(scan, packageName, now, growthRate)
        if (isBrowserContentRecentlyActive(packageName, SystemClock.uptimeMillis())) {
            scheduleBrowserTick(packageName, browserFollowInterval(growthRate, scrollAccepted))
        } else {
            resetResponseGrowth(packageName)
        }
    }

    /** Cancel only the work and retained samples belonging to one external app. */
    fun cancelPackage(packageName: String) {
        if (requestedPackage == packageName) {
            pendingTick?.let(handler::removeCallbacks)
            pendingTick = null
            requestedPackage = null
            lastGenerationSignalAt = 0L
            lastGenerationPackage = null
        }
        browserTicks.remove(packageName)?.let(handler::removeCallbacks)
        browserContentAt.remove(packageName)
        responseSamples.remove(packageName)
        lastBrowserFollowLogAt.remove(packageName)
        preferredBrowserScrollTarget.remove(packageName)
        pendingScrollVerifications.remove(packageName)
        manualScrollPaused.remove(packageName)
        lastBrowserScrollY.remove(packageName)
        lastOwnScrollAt.remove(packageName)
    }

    fun cancel() {
        pendingTick?.let(handler::removeCallbacks)
        pendingTick = null
        requestedPackage = null
        lastGenerationSignalAt = 0L
        lastGenerationPackage = null
        browserTicks.values.forEach(handler::removeCallbacks)
        browserTicks.clear()
        browserContentAt.clear()
        lastBrowserEventLogAt = 0L
        responseSamples.clear()
        lastBrowserFollowLogAt.clear()
        preferredBrowserScrollTarget.clear()
        pendingScrollVerifications.clear()
        manualScrollPaused.clear()
        lastBrowserScrollY.clear()
        lastOwnScrollAt.clear()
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
        if (!isAutoScrollEnabled()) { cancel(); return }
        val packageName = requestedPackage ?: return
        val now = SystemClock.uptimeMillis()
        val root = obtainLargestAppWindow(packageName)
        if (root == null) { retryDuringGenerationGrace(packageName, now); return }
        val scan = try { scanWindow(root, false) } finally { root.recycle() }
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
        val orderedTargets = scan.scrollTargets.sortedByDescending(::visibleArea)
        var scrolled = false
        orderedTargets.forEach { target ->
            try {
                if (!scrolled && target.isVisibleToUser && target.isEnabled) {
                    scrolled = target.performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD)
                }
            } catch (_: RuntimeException) {
            } finally { release(target) }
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
        val viewports = scan.latestTextViewports
        var attempted = false
        var acceptedCount = 0
        var selectedTarget = 0
        var latestTextTop = 0
        var viewportSwipeDispatched = false
        try {
            if (latestText != null && viewports.isNotEmpty()) {
                val textBounds = Rect()
                latestText.getBoundsInScreen(textBounds)
                latestTextTop = textBounds.top
                val preferred = preferredBrowserScrollTarget[packageName] ?: 0
                val startIndex = preferred.coerceIn(0, viewports.lastIndex)
                val viewportBounds = Rect()
                viewports[startIndex].getBoundsInScreen(viewportBounds)

                val boundsAvailable = textBounds.width() > 0 && textBounds.height() > 0 &&
                    viewportBounds.width() > 0 && viewportBounds.height() > 0
                // Start with the nearest scrollable ancestor. Accessibility trees
                // often expose outer browser containers as larger but non-scrolling
                // surfaces, so try parent ancestors only when the nearer one rejects.
                val overflowPx = if (boundsAvailable) {
                    textBounds.bottom - viewportBounds.bottom
                } else {
                    1
                }

                // Text bounds are frequently clipped to the WebView viewport. In
                // addition to overflow and measured growth, keep attempting a forward
                // scroll while fresh response events are arriving. At the bottom the
                // browser rejects the action; once new text extends the page it succeeds.
                val responseIsActive = isBrowserContentRecentlyActive(packageName, now)
                if (!boundsAvailable || overflowPx >= -BROWSER_BOTTOM_EDGE_MARGIN_PX ||
                    growthCharsPerSecond > 0.0 || responseIsActive
                ) {
                    attempted = true
                    val viewportHeight = viewportBounds.height().coerceAtLeast(1)
                    val pagesBehind = ((overflowPx.coerceAtLeast(1) + viewportHeight - 1) / viewportHeight)
                        .coerceAtLeast(1)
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
                        var acceptedThisStep = false
                        for (index in startIndex until viewports.size) {
                            val target = viewports[index]
                            try {
                                if (target.isVisibleToUser && target.isEnabled &&
                                    target.performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD)
                                ) {
                                    lastOwnScrollAt[packageName] = SystemClock.uptimeMillis()
                                    acceptedCount++
                                    selectedTarget = index
                                    acceptedThisStep = true
                                    break
                                }
                            } catch (_: RuntimeException) {
                                // A browser can replace virtual nodes during a scroll.
                            }
                        }

                        // Some WebViews expose no scrollable AccessibilityNodeInfo at all.
                        // In that case, scroll the visible conversation viewport with a
                        // real accessibility swipe, then verify movement on the next scan.
                        if (!acceptedThisStep && acceptedCount == 0) {
                            val gestureIndex = findGestureViewportIndex(viewports)
                            if (gestureIndex >= 0 && dispatchBrowserSwipe(viewports[gestureIndex])) {
                                lastOwnScrollAt[packageName] = SystemClock.uptimeMillis()
                                acceptedCount = 1
                                selectedTarget = gestureIndex
                                viewportSwipeDispatched = true
                                acceptedThisStep = true
                            }
                        }
                        if (!acceptedThisStep) break
                    }

                    if (acceptedCount > 0) {
                        preferredBrowserScrollTarget[packageName] = selectedTarget
                        pendingScrollVerifications[packageName] =
                            PendingScrollVerification(latestTextTop, selectedTarget)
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

            if (attempted && now - (lastBrowserFollowLogAt[packageName] ?: 0L) >= BROWSER_FOLLOW_LOG_INTERVAL_MS) {
                val outcome = when {
                    viewportSwipeDispatched -> "conversation viewport swipe dispatched; checking actual movement"
                    acceptedCount > 0 -> "scroll action accepted x${acceptedCount}; checking actual movement"
                    else -> "no scrollable ancestor or usable conversation viewport found"
                }
                ShouterDiagnostics.record(service, "SCROLL", "Browser follow · ${packageName} · ${outcome}")
                lastBrowserFollowLogAt[packageName] = now
            }
        } catch (_: RuntimeException) {
            // The browser may replace virtual nodes while the response is streaming.
        } finally {
            latestText?.let(::release)
            viewports.forEach(::release)
            scan.scrollTargets.forEach(::release)
        }
        return acceptedCount > 0
    }

    /**
     * Pick the nearest ancestor that represents a substantial visible viewport.
     * Small text wrappers are deliberately excluded so the fallback cannot swipe
     * inside an individual paragraph or button.
     */
    private fun findGestureViewportIndex(viewports: List<AccessibilityNodeInfo>): Int {
        val metrics = service.resources.displayMetrics
        val minimumWidth = (metrics.widthPixels * MIN_GESTURE_VIEWPORT_WIDTH_FRACTION).toInt()
        val minimumHeight = (metrics.heightPixels * MIN_GESTURE_VIEWPORT_HEIGHT_FRACTION).toInt()
        for (index in viewports.indices) {
            val viewport = viewports[index]
            if (!viewport.isVisibleToUser || !viewport.isEnabled) continue
            val bounds = Rect()
            try {
                viewport.getBoundsInScreen(bounds)
                if (bounds.width() >= minimumWidth && bounds.height() >= minimumHeight) {
                    return index
                }
            } catch (_: RuntimeException) {
                // Ignore stale ancestors and continue toward the window root.
            }
        }
        return -1
    }

    /**
     * WebView accessibility trees sometimes report no scrollable ancestor.
     * A short upward swipe over the conversation viewport is the supported
     * fallback; actual movement is never assumed and is checked on the next scan.
     */
    private fun dispatchBrowserSwipe(viewport: AccessibilityNodeInfo): Boolean {
        return try {
            if (!viewport.isVisibleToUser || !viewport.isEnabled) return false
            val bounds = Rect()
            viewport.getBoundsInScreen(bounds)
            val metrics = service.resources.displayMetrics
            bounds.intersect(0, 0, metrics.widthPixels, metrics.heightPixels)
            if (bounds.width() < MIN_GESTURE_VIEWPORT_WIDTH_PX ||
                bounds.height() < MIN_GESTURE_VIEWPORT_HEIGHT_PX
            ) return false

            val x = bounds.centerX().toFloat()
            val startY = (bounds.bottom - bounds.height() * GESTURE_START_FRACTION).toFloat()
            val endY = (bounds.top + bounds.height() * GESTURE_END_FRACTION).toFloat()
            val path = Path().apply {
                moveTo(x, startY)
                lineTo(x, endY)
            }
            val gesture = GestureDescription.Builder()
                .addStroke(GestureDescription.StrokeDescription(path, 0L, GESTURE_DURATION_MS))
                .build()
            service.dispatchGesture(gesture, null, null)
        } catch (_: RuntimeException) {
            false
        }
    }

    private fun verifyPreviousBrowserScroll(scan: WindowScan, packageName: String) {
        val pending = pendingScrollVerifications[packageName] ?: return
        val latestText = scan.latestResponseNode ?: return

        val bounds = Rect()
        try {
            latestText.getBoundsInScreen(bounds)
            val movementPx = pending.top - bounds.top
            if (movementPx >= MIN_VERIFIED_SCROLL_PX) {
                preferredBrowserScrollTarget[packageName] = 0
                ShouterDiagnostics.record(
                    service, "SCROLL",
                    "Browser movement verified · ${packageName} · ${movementPx}px"
                )
            } else {
                val nextTarget = if (pending.targetIndex + 1 < scan.latestTextViewports.size) {
                    pending.targetIndex + 1
                } else {
                    0
                }
                preferredBrowserScrollTarget[packageName] = nextTarget
                ShouterDiagnostics.record(
                    service, "SCROLL",
                    "Scroll action produced no measurable movement · ${packageName} · trying ancestor ${nextTarget}"
                )
            }
        } catch (_: RuntimeException) {
            // Ignore stale nodes; the next content event will retry.
        } finally {
            pendingScrollVerifications.remove(packageName)
        }
    }

    private fun updateResponseGrowth(packageName: String, currentLength: Int, now: Long): Double {
        val sample = responseSamples[packageName]
        if (sample == null || currentLength < sample.length) {
            responseSamples[packageName] = ResponseSample(currentLength, now, 0.0)
            return 0.0
        }
        val elapsed = (now - sample.sampledAt).coerceAtLeast(1L)
        val addedCharacters = (currentLength - sample.length).coerceAtLeast(0)
        val measuredRate = addedCharacters * 1000.0 / elapsed
        sample.growthRate = if (addedCharacters > 0) {
            if (sample.growthRate == 0.0) measuredRate else (sample.growthRate * 0.65) + (measuredRate * 0.35)
        } else sample.growthRate * 0.8
        sample.length = currentLength
        sample.sampledAt = now
        return sample.growthRate
    }

    private fun browserFollowInterval(growthCharsPerSecond: Double, scrollAccepted: Boolean): Long =
        when {
            scrollAccepted && growthCharsPerSecond >= FAST_GROWTH_CHARS_PER_SECOND -> FAST_BROWSER_SCROLL_INTERVAL_MS
            scrollAccepted && growthCharsPerSecond >= MEDIUM_GROWTH_CHARS_PER_SECOND -> MEDIUM_BROWSER_SCROLL_INTERVAL_MS
            else -> BROWSER_SCROLL_INTERVAL_MS
        }

    private fun resetResponseGrowth(packageName: String) { responseSamples.remove(packageName) }

    private fun isBrowserContentRecentlyActive(packageName: String, now: Long): Boolean =
        browserContentAt[packageName]?.let { now - it <= BROWSER_CONTENT_GRACE_MS } == true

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
        val latestTextViewports: MutableList<AccessibilityNodeInfo>,
        val latestResponseTextLength: Int,
        val scrollTargets: MutableList<AccessibilityNodeInfo>
    )

    private fun scanWindow(root: AccessibilityNodeInfo, browser: Boolean): WindowScan {
        var generating = false
        var visited = 0
        val targets = mutableListOf<AccessibilityNodeInfo>()
        val scrollablePath = mutableListOf<AccessibilityNodeInfo>()
        val nodePath = mutableListOf<AccessibilityNodeInfo>()
        var latestResponseNode: AccessibilityNodeInfo? = null
        var latestTextViewports = mutableListOf<AccessibilityNodeInfo>()
        var latestResponseTextLength = 0

        fun visit(node: AccessibilityNodeInfo) {
            if (visited >= MAX_NODES) return
            visited++
            var addedToScrollablePath = false
            var addedToNodePath = false
            try {
                nodePath += AccessibilityNodeInfo.obtain(node)
                addedToNodePath = true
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

                if (browser && isLatestResponseTextCandidate(node, text, label, buttonLike)) {
                    latestResponseNode?.let(::release)
                    latestTextViewports.forEach(::release)
                    latestResponseNode = AccessibilityNodeInfo.obtain(node)
                    latestResponseTextLength = text.length
                    // Keep every ancestor, nearest first. Browser accessibility trees
                    // often fail to mark the actual WebView conversation container as scrollable.
                    latestTextViewports = nodePath.dropLast(1).asReversed()
                        .map { AccessibilityNodeInfo.obtain(it) }
                        .toMutableList()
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
                if (addedToNodePath) {
                    nodePath.removeAt(nodePath.lastIndex).let(::release)
                }
            }
        }

        visit(root)
        scrollablePath.forEach(::release)
        return WindowScan(
            generating,
            latestResponseNode,
            latestTextViewports,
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
        if (text.length < MIN_RESPONSE_TEXT_CHARS || node.isEditable || buttonLike) return false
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
        const val FOLLOW_INTERVAL_MS = 350L
        const val BROWSER_SCROLL_INTERVAL_MS = 400L
        const val MEDIUM_BROWSER_SCROLL_INTERVAL_MS = 320L
        const val FAST_BROWSER_SCROLL_INTERVAL_MS = 260L
        const val MEDIUM_GROWTH_CHARS_PER_SECOND = 220.0
        const val FAST_GROWTH_CHARS_PER_SECOND = 450.0
        const val MAX_CATCH_UP_ACTIONS = 4
        const val BROWSER_CONTENT_GRACE_MS = 12_000L
        const val OWN_SCROLL_EVENT_GRACE_MS = 1_200L
        const val MANUAL_SCROLL_THRESHOLD_PX = 3
        const val BROWSER_EVENT_LOG_INTERVAL_MS = 3_000L
        const val BROWSER_FOLLOW_LOG_INTERVAL_MS = 3_000L
        const val BROWSER_BOTTOM_EDGE_MARGIN_PX = 12
        const val MIN_VERIFIED_SCROLL_PX = 8
        const val MIN_GESTURE_VIEWPORT_WIDTH_PX = 300
        const val MIN_GESTURE_VIEWPORT_HEIGHT_PX = 300
        const val MIN_GESTURE_VIEWPORT_WIDTH_FRACTION = 0.55f
        const val MIN_GESTURE_VIEWPORT_HEIGHT_FRACTION = 0.35f
        const val GESTURE_START_FRACTION = 0.78f
        const val GESTURE_END_FRACTION = 0.22f
        const val GESTURE_DURATION_MS = 140L
        const val MIN_RESPONSE_TEXT_CHARS = 24
        const val BOTTOM_DISCLAIMER_LABEL = "chatgpt can make mistakes. check important info."
        const val GENERATION_END_GRACE_MS = 2_000L
        const val MAX_NODES = 1000
        const val CHROME_PACKAGE = "com.android.chrome"
        const val VIA_BROWSER_PACKAGE = "mark.via.gp"
        val BROWSER_PACKAGES = setOf(CHROME_PACKAGE, VIA_BROWSER_PACKAGE)
        val ALLOWED_PACKAGES = setOf("com.openai.chatgpt") + BROWSER_PACKAGES
    }
}
