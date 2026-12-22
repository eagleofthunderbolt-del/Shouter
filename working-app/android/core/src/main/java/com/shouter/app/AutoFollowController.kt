package com.shouter.app

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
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
 * Browser scrolling repeats aggressively after a content-change event and
 * stops only after the visible viewport has remained unchanged across checks.
 * Native ChatGPT keeps its existing generation-gated follow behavior.
 */
class AutoFollowController(
    private val service: AccessibilityService
) {
    private val handler = Handler(Looper.getMainLooper())
    private var nativePackage: String? = null
    private var nativeTick: Runnable? = null
    private var nativeGenerationSeenAt = 0L
    private val browserTasks = mutableMapOf<String, Runnable>()
    private val browserRoots = mutableMapOf<String, AccessibilityNodeInfo>()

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
        browserRoots.values.forEach(::release)
        browserRoots.clear()
    }

    private fun scheduleBrowserScroll(packageName: String) {
        if (browserTasks.containsKey(packageName)) return
        val retainedRoot = obtainLargestAppWindow(packageName) ?: return
        browserRoots[packageName] = retainedRoot

        // Keep pushing the browser toward the bottom. A single accepted
        // ACTION_SCROLL_FORWARD only means Android accepted the request; it
        // does not mean the page reached its bottom.
        val task = object : Runnable {
            var attempts = 0
            var unchangedPasses = 0
            var noAcceptedPasses = 0
            var previousFingerprint: String? = null
            var postGenerationScrollAttempts = 0

            override fun run() {
                if (!isEnabled()) {
                    finishBrowserTask(packageName, this)
                    return
                }

                // Give queued browser Send operations priority over repeated WebView
                // traversal on the same Android main looper.
                if (BrowserSendQueue.hasPendingWork()) {
                    handler.postDelayed(this, SEND_PRIORITY_RETRY_MS)
                    return
                }

                attempts += 1
                val pass = scrollBrowserContainers(
                    packageName,
                    retainedRoot,
                    viaTryOuterContainer = packageName == "mark.via.gp" && unchangedPasses >= 1
                )
                val generating = pass?.generating == true
                if (packageName == "mark.via.gp") {
                    // Via can expose a browser-shell container that accepts scroll actions
                    // while the actual page remains stationary. Never call that "bottom".
                    if (pass == null || pass.acceptedActions == 0) {
                        noAcceptedPasses++
                    } else {
                        noAcceptedPasses = 0
                    }
                }

                // An unchanged viewport during generation is not evidence of the bottom.
                if (generating) {
                    unchangedPasses = 0
                    postGenerationScrollAttempts = 0
                    previousFingerprint = null
                } else if (pass == null || !pass.hasScrollableTarget) {
                    unchangedPasses = 0
                    previousFingerprint = null
                } else {
                    // Do not interpret an initially unchanged viewport as the bottom.
                    // Generation may have finished before the first scheduled swipe.
                    if (packageName == "mark.via.gp" && pass.acceptedActions > 0) {
                        postGenerationScrollAttempts++
                    }
                    val previous = previousFingerprint
                    if (previous != null && previous == pass.fingerprint) {
                        unchangedPasses++
                    } else {
                        unchangedPasses = 0
                    }
                    previousFingerprint = pass.fingerprint
                }

                // Chrome retains its existing viewport-stability behavior. Via may
                // confirm the bottom only after at least two post-generation scroll
                // attempts, so a fast response cannot be mistaken for an untouched
                // viewport before the first swipe has had a chance to run.
                val viaBottomConfirmed = packageName == "mark.via.gp" &&
                    postGenerationScrollAttempts >= VIA_MIN_POST_GENERATION_SCROLL_ATTEMPTS &&
                    unchangedPasses >= BROWSER_BOTTOM_STABLE_PASSES
                val chromeBottomConfirmed = packageName != "mark.via.gp" &&
                    unchangedPasses >= BROWSER_BOTTOM_STABLE_PASSES
                if (viaBottomConfirmed || chromeBottomConfirmed) {
                    ShouterDiagnostics.record(
                        service,
                        "SCROLL",
                        "BOTTOM REACHED · browser viewport unchanged for $unchangedPasses checks after $attempts passes · $packageName"
                    )
                    finishBrowserTask(packageName, this)
                    return
                }

                if (attempts >= BROWSER_MAX_PASSES) {
                    ShouterDiagnostics.record(
                        service,
                        "SCROLL",
                        if (packageName == "mark.via.gp") {
                            "Via scroll pass limit reached after $attempts passes · bottom not verified · no-accept passes=$noAcceptedPasses"
                        } else {
                            "Browser scroll stopped without bottom confirmation after $attempts passes · $packageName"
                        }
                    )
                    finishBrowserTask(packageName, this)
                    return
                }

                browserTasks[packageName] = this
                // Follow faster while text is streaming, then allow the final layout to settle.
                handler.postDelayed(
                    this,
                    if (generating) BROWSER_GENERATING_INTERVAL_MS else BROWSER_CATCH_UP_INTERVAL_MS
                )
            }
        }

        browserTasks[packageName] = task
        handler.postDelayed(task, BROWSER_LAYOUT_SETTLE_MS)
    }

    private fun finishBrowserTask(packageName: String, task: Runnable) {
        if (browserTasks[packageName] === task) {
            browserTasks.remove(packageName)
            browserRoots.remove(packageName)?.let(::release)
        }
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
        val targets: MutableList<AccessibilityNodeInfo>,
        val visibleContentFingerprint: String
    )

    private data class BrowserScrollPass(
        val acceptedActions: Int,
        val fingerprint: String,
        val generating: Boolean,
        val hasScrollableTarget: Boolean,
    )

    private fun scanWindow(
        packageName: String,
        includeVisibleFingerprint: Boolean = false,
        maxNodes: Int = MAX_NODES,
        retainedRoot: AccessibilityNodeInfo? = null
    ): WindowScan? {
        val root = if (retainedRoot == null) {
            obtainLargestAppWindow(packageName)
        } else {
            try {
                if (retainedRoot.refresh()) AccessibilityNodeInfo.obtain(retainedRoot) else null
            } catch (_: RuntimeException) {
                null
            }
        } ?: return null
        var generating = false
        val targets = mutableListOf<AccessibilityNodeInfo>()
        val visibleContent = StringBuilder()
        var visited = 0

        fun visit(node: AccessibilityNodeInfo) {
            if (visited++ >= maxNodes) return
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
                if (includeVisibleFingerprint && node.isVisibleToUser && !node.isEditable) {
                    val visibleText = listOfNotNull(
                        node.text?.toString(),
                        node.contentDescription?.toString()
                    ).joinToString(" ").trim()
                    if (visibleText.isNotEmpty()) {
                        val bounds = android.graphics.Rect()
                        node.getBoundsInScreen(bounds)
                        visibleContent.append(node.className?.toString().orEmpty())
                            .append('|').append(bounds.flattenToString())
                            .append('|').append(visibleText.hashCode())
                            .append('|').append(visibleText.length).append(';')
                    }
                }
                val isWebView = node.className?.toString()
                    ?.contains("WebView", ignoreCase = true) == true
                if ((node.isScrollable || isWebView) && node.isVisibleToUser && node.isEnabled) {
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
        return WindowScan(generating, targets, visibleContent.toString().hashCode().toString())
    }

    private fun scrollBrowserContainers(
        packageName: String,
        retainedRoot: AccessibilityNodeInfo,
        viaTryOuterContainer: Boolean = false
    ): BrowserScrollPass? {
        val scan = scanWindow(
            packageName,
            includeVisibleFingerprint = true,
            maxNodes = BROWSER_MAX_SCAN_NODES,
            retainedRoot = retainedRoot
        ) ?: return null

        try {
            // ACTION_SCROLL_FORWARD leaves the distance up to each browser. Both
            // Chrome and Via were accepting tiny adaptive increments, so use one
            // viewport-sized gesture on the actual page surface instead.
            val ordered = if (packageName in BROWSER_PACKAGES) {
                scan.targets.sortedWith(
                    compareByDescending<AccessibilityNodeInfo> { isWebView(it) }
                        .thenByDescending(::visibleArea)
                )
            } else {
                scan.targets.sortedByDescending(::visibleArea)
            }

            val moved = dispatchBrowserSwipe(ordered)
            val acceptedActions = if (moved) {
                1
            } else {
                // Keep the accessibility action as a fallback for browser surfaces
                // that reject gestures or do not expose usable screen bounds.
                var accepted = 0
                for (target in ordered) {
                    try {
                        if (target.isVisibleToUser && target.isEnabled &&
                            target.performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD)
                        ) {
                            accepted++
                            break
                        }
                    } catch (_: RuntimeException) {
                        // Ignore a container that disappeared during the action.
                    }
                }
                accepted
            }

            return BrowserScrollPass(
                acceptedActions,
                scan.visibleContentFingerprint,
                scan.generating,
                scan.targets.isNotEmpty()
            )
        } finally {
            releaseAll(scan.targets)
        }
    }

    /**
     * Scroll a browser page by a consistent fraction of its visible viewport.
     * The browser-specific accessibility action can choose an extremely small
     * adaptive step; a swipe makes the intended movement explicit.
     */
    private fun dispatchBrowserSwipe(targets: List<AccessibilityNodeInfo>): Boolean {
        val display = service.resources.displayMetrics
        val screen = android.graphics.Rect(0, 0, display.widthPixels, display.heightPixels)

        for (target in targets) {
            try {
                if (!target.isVisibleToUser || !target.isEnabled) continue
                val bounds = android.graphics.Rect()
                target.getBoundsInScreen(bounds)
                if (!bounds.intersect(screen) || bounds.width() < 80 || bounds.height() < 180) continue

                val x = bounds.centerX().toFloat()
                val startY = (bounds.top + bounds.height() * 0.78f)
                    .coerceAtMost((bounds.bottom - 24).toFloat())
                val endY = (bounds.top + bounds.height() * 0.22f)
                    .coerceAtLeast((bounds.top + 24).toFloat())
                if (startY - endY < 100f) continue

                val path = android.graphics.Path().apply {
                    moveTo(x, startY)
                    lineTo(x, endY)
                }
                val gesture = GestureDescription.Builder()
                    .addStroke(GestureDescription.StrokeDescription(path, 0L, BROWSER_SWIPE_DURATION_MS))
                    .build()
                if (service.dispatchGesture(gesture, null, null)) return true
            } catch (_: RuntimeException) {
                // A stale accessibility node must not stop the next candidate.
            }
        }
        return false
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

    private fun isWebView(node: AccessibilityNodeInfo): Boolean =
        node.className?.toString()?.contains("WebView", ignoreCase = true) == true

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
        const val BROWSER_LAYOUT_SETTLE_MS = 100L
        const val SEND_PRIORITY_RETRY_MS = 350L
        const val BROWSER_GENERATING_INTERVAL_MS = 220L
        const val BROWSER_CATCH_UP_INTERVAL_MS = 280L
        const val BROWSER_SWIPE_DURATION_MS = 160L
        const val BROWSER_BOTTOM_STABLE_PASSES = 3
        const val VIA_MIN_POST_GENERATION_SCROLL_ATTEMPTS = 2
        const val BROWSER_MAX_PASSES = 40
        const val BROWSER_MAX_SCAN_NODES = 700
        const val NATIVE_FOLLOW_INTERVAL_MS = 200L
        const val NATIVE_GENERATION_END_GRACE_MS = 2_000L
        val ACTIVE_GENERATION_LABELS = listOf(
            "stop", "stop generating", "stop generation", "stop streaming",
            "stop response", "cancel generation"
        )
        val BROWSER_PACKAGES = setOf("com.android.chrome", "mark.via.gp", "agogo.browser")
        val ALLOWED_PACKAGES = setOf("com.openai.chatgpt", "com.anthropic.claude") + BROWSER_PACKAGES
    }
}
