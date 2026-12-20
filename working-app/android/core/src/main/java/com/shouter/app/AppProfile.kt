package com.shouter.app

import android.accessibilityservice.AccessibilityService
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.content.Context
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import java.util.concurrent.atomic.AtomicLong

enum class ActivationResult {
    SENT,
    FAILED,
    PENDING
}

interface AppProfile {
    val packageName: String
    fun findCommands(root: AccessibilityNodeInfo): List<ShouterCommand>
    fun sendActivation(root: AccessibilityNodeInfo, context: Context, windowId: Int, originatingWindow: AccessibilityWindowInfo? = null): ActivationResult
}

abstract class AccessibilityAppProfile(
    final override val packageName: String
) : AppProfile {
    override fun findCommands(root: AccessibilityNodeInfo): List<ShouterCommand> {
        data class Candidate(
            val command: ShouterCommand,
            val top: Int,
            val bottom: Int,
            val area: Long,
            val order: Int
        )

        // A conversation tree can contain many old command comments. Shouter
        // must act only on the lowest visible command in this app window.
        // Prefer the smallest node for a repeated UUID so an aggregate parent
        // text node cannot hide the position of its individual message node.
        val candidates = linkedMapOf<String, Candidate>()
        var order = 0
        walk(root) { node ->
            if (!node.isVisibleToUser) return@walk
            val text = node.text?.toString() ?: return@walk
            val bounds = android.graphics.Rect()
            node.getBoundsInScreen(bounds)
            if (bounds.isEmpty) return@walk
            val area = bounds.width().toLong() * bounds.height().toLong()

            text.lineSequence().forEach { line ->
                val command = CommandParser.parse(line) ?: return@forEach
                val candidate = Candidate(command, bounds.top, bounds.bottom, area, order++)
                val previous = candidates[command.id]
                if (previous == null ||
                    candidate.area < previous.area ||
                    (candidate.area == previous.area && candidate.bottom > previous.bottom)
                ) {
                    candidates[command.id] = candidate
                }
            }
        }

        val bottomMost = candidates.values.maxWithOrNull(
            compareBy<Candidate> { it.bottom }
                .thenBy { it.top }
                .thenBy { it.order }
        ) ?: return emptyList()
        return listOf(bottomMost.command)
    }

    override fun sendActivation(
        root: AccessibilityNodeInfo,
        context: Context,
        windowId: Int,
        originatingWindow: AccessibilityWindowInfo?
    ): ActivationResult {
        // Chrome and Via can expose browser chrome (such as the address bar)
        // as well as the page composer. Their composer is the lowest visible
        // editable node. Keep the established selector for native ChatGPT.
        val input = if (packageName == "com.android.chrome" || packageName == "mark.via.gp") {
            findLowestEditableNode(root)
        } else {
            findNode(root) { it.isEditable && it.isEnabled && it.isVisibleToUser }
        }
        if (input == null) {
            ShouterDiagnostics.record(context, "FAILURE", "Composer not found: no editable accessibility node")
            return ActivationResult.FAILED
        }
        ShouterDiagnostics.record(context, "INSPECTION", "Editable composer node found")

        val activationText = context.getSharedPreferences(ShouterState.PREFS, Context.MODE_PRIVATE)
            .getString(ShouterState.ACTIVATION_TEXT, ShouterState.DEFAULT_ACTIVATION_TEXT)
            ?.takeIf { it.isNotBlank() } ?: ShouterState.DEFAULT_ACTIVATION_TEXT
        val arguments = Bundle().apply {
            putCharSequence(
                AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE,
                activationText
            )
        }
        val inserted = try {
            input.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, arguments)
        } finally {
            input.recycle()
        }
        if (!inserted) {
            ShouterDiagnostics.record(
                context,
                "FAILURE",
                if (packageName == "mark.via.gp") {
                    "Via Browser composer text was not verified after ACTION_SET_TEXT"
                } else {
                    "Composer rejected ACTION_SET_TEXT"
                }
            )
            return ActivationResult.FAILED
        }
        ShouterDiagnostics.record(context, "ACTION", "Activation text inserted into composer")

        // Match the original Shouter implementation: after injection, reacquire
        // the exact originating accessibility window and search its refreshed tree.
        val service = context as? AccessibilityService
        if (service == null) {
            ShouterDiagnostics.record(context, "FAILURE", "Accessibility service unavailable after injection; Send was not clicked")
            return ActivationResult.FAILED
        }
        if (packageName == "com.android.chrome") {
            // A newer command supersedes a pending Chrome check. The latest
            // command starts immediately instead of waiting behind old retries.
            val operationId = ChromeSendOperationGate.begin()
            ShouterDiagnostics.record(context, "QUEUE", "Chrome Send operation started without queue wait")
            scheduleChromeSendCheck(service, context, windowId, activationText, operationId)
            return ActivationResult.PENDING
        }
        if (packageName == "mark.via.gp") {
            val originatingRoot = AccessibilityNodeInfo.obtain(root)
            BrowserSendQueue.enqueue(context, packageName) { onComplete ->
                val releaseOrigin = {
                    originatingRoot.recycle()
                    onComplete()
                }
                scheduleViaSendCheck(
                    context, windowId, originatingRoot, activationText,
                    onComplete = releaseOrigin
                )
            }
            return ActivationResult.PENDING
        }

        val freshRoot = acquireExactWindowRoot(service, windowId)
        if (freshRoot == null) {
            ShouterDiagnostics.record(context, "FAILURE", "Originating app window unavailable after injection; Send was not clicked")
            return ActivationResult.FAILED
        }

        return try {
            ShouterUiInspector.capture(context, freshRoot, packageName, windowId, force = true)
            val send = findUniqueSendControl(freshRoot)
                ?: if (packageName == "com.openai.chatgpt") {
                    findChatGptAndroidSendControl(freshRoot)
                } else {
                    null
                }
            if (send == null) {
                ShouterDiagnostics.record(
                    context,
                    "FAILURE",
                    "Send control not uniquely identified in refreshed originating window; no control clicked"
                )
                ActivationResult.FAILED
            } else {
                val clicked = try {
                    send.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                } finally {
                    send.recycle()
                }
                ShouterDiagnostics.record(
                    context,
                    if (clicked) "ACTION" else "FAILURE",
                    "Explicit Send control click " + if (clicked) "accepted by Android UI" else "rejected by Android UI"
                )
                if (clicked) ActivationResult.SENT else ActivationResult.FAILED
            }
        } finally {
            freshRoot.recycle()
        }
    }

    /**
     * Chrome may publish the updated composer controls late. Reacquire a live
     * Chrome window for each check, preferring the original ID and falling back
     * to the current Chrome window. Retries never reinsert the activation text.
     */
    private fun scheduleChromeSendCheck(
        service: AccessibilityService,
        context: Context,
        windowId: Int,
        activationText: String,
        operationId: Long,
        attempt: Int = 1
    ) {
        val delay = if (attempt == 1) CHROME_SEND_DELAY_MS else CHROME_SEND_RETRY_DELAY_MS
        Handler(Looper.getMainLooper()).postDelayed({
            try {
                if (!ChromeSendOperationGate.isCurrent(operationId)) {
                    ShouterDiagnostics.record(context, "QUEUE", "Chrome Send attempt superseded by a newer command; stale attempt ignored")
                    return@postDelayed
                }
                val freshRoot = acquireChromeWindowRoot(service, windowId)
                if (freshRoot == null) {
                    if (attempt < MAX_CHROME_SEND_ATTEMPTS) {
                        ShouterDiagnostics.record(context, "RETRY", "Chrome window unavailable on Send check $attempt/$MAX_CHROME_SEND_ATTEMPTS; refreshing again")
                        scheduleChromeSendCheck(service, context, windowId, activationText, operationId, attempt + 1)
                    } else {
                        ShouterDiagnostics.record(context, "FAILURE", "Chrome window unavailable after $attempt Send checks; no control clicked")
                    }
                    return@postDelayed
                }

                // Context-limit recovery owns this screen; its microphone must never be treated as Send.
                val contextLimitVisible = ContextWindowRecovery.isContextLimitMessageVisible(freshRoot)
                if (contextLimitVisible) {
                    ShouterDiagnostics.record(
                        context,
                        "CONTEXT",
                        "Chrome Send skipped because context-limit message is visible; New Chat recovery takes priority"
                    )
                    return@postDelayed
                }

                val send = try {
                    ShouterUiInspector.capture(context, freshRoot, packageName, windowId, force = true)
                    findChromeComposerRowSendControl(freshRoot, activationText, context)?.also {
                        ShouterDiagnostics.record(
                            context,
                            "INSPECTION",
                            "Chrome composer contains text; rightmost composer-row button selected"
                        )
                    }
                } finally {
                    freshRoot.recycle()
                }

                if (send == null) {
                    if (attempt < MAX_CHROME_SEND_ATTEMPTS) {
                        ShouterDiagnostics.record(context, "RETRY", "Chrome Send control not identified on refresh $attempt/$MAX_CHROME_SEND_ATTEMPTS; refreshing again")
                        scheduleChromeSendCheck(service, context, windowId, activationText, operationId, attempt + 1)
                    } else {
                        ShouterDiagnostics.record(context, "FAILURE", "Chrome Send control not uniquely identified after $attempt refreshes; no control clicked")
                    }
                } else {
                    val clicked = try { send.performAction(AccessibilityNodeInfo.ACTION_CLICK) }
                    finally { send.recycle() }
                    ShouterDiagnostics.record(
                        context,
                        if (clicked) "ACTION" else "FAILURE",
                        "Chrome explicit Send click " + if (clicked) "accepted by Android UI" else "rejected by Android UI"
                    )
                    if (clicked) {
                        verifyChromeComposerAfterSend(service, context, windowId, activationText)
                    }
                }
            } catch (_: RuntimeException) {
                ShouterDiagnostics.record(context, "FAILURE", "Chrome Send check failed while refreshing its accessibility window; no unrelated control clicked")
            }
        }, delay)
    }

    /**
     * Observe the Chrome composer after a successful Android click. This is
     * diagnostic only: it never clicks again or changes the composer.
     */
    private fun verifyChromeComposerAfterSend(
        service: AccessibilityService,
        context: Context,
        windowId: Int,
        injectedText: String
    ) {
        Handler(Looper.getMainLooper()).postDelayed({
            try {
                val freshRoot = acquireChromeWindowRoot(service, windowId)
                if (freshRoot == null) {
                    ShouterDiagnostics.record(
                        context,
                        "INSPECTION",
                        "Chrome post-Send check: window unavailable; submission not confirmed"
                    )
                    return@postDelayed
                }

                try {
                    val composer = findLowestEditableNode(freshRoot)
                    if (composer == null) {
                        ShouterDiagnostics.record(
                            context,
                            "INSPECTION",
                            "Chrome post-Send check: composer unavailable; submission not confirmed"
                        )
                    } else {
                        val currentText = try {
                            composer.text?.toString().orEmpty()
                        } finally {
                            composer.recycle()
                        }
                        val result = when {
                            currentText.isBlank() ->
                                "Chrome post-Send check: composer is empty after Send click; submission likely occurred"
                            currentText == injectedText ->
                                "Chrome post-Send check: composer still contains the injected text (" + currentText.length + " chars); submission not confirmed"
                            else ->
                                "Chrome post-Send check: composer text changed after Send click (" + currentText.length + " chars); submission not confirmed"
                        }
                        ShouterDiagnostics.record(context, "INSPECTION", result)
                    }
                } finally {
                    freshRoot.recycle()
                }
            } catch (_: RuntimeException) {
                ShouterDiagnostics.record(
                    context,
                    "INSPECTION",
                    "Chrome post-Send check failed; submission not confirmed"
                )
            }
        }, CHROME_SEND_VERIFY_DELAY_MS)
    }

    /**
     * ChatGPT Web in Chrome can expose its Send icon without an accessibility
     * label. As a Chrome-only fallback, identify one clickable control that
     * occupies the Send-button-sized area immediately to the right of the
     * composer and is vertically aligned with it. Ambiguous rows are rejected.
     */
    private fun findChromeComposerRowSendControl(
        root: AccessibilityNodeInfo,
        expectedText: String,
        context: Context
    ): AccessibilityNodeInfo? {
        val input = findLowestEditableNode(root) ?: return null
        val inputBounds = android.graphics.Rect()
        val actualText = try {
            input.text?.toString().orEmpty()
        } finally {
            input.getBoundsInScreen(inputBounds)
            input.recycle()
        }
        if (actualText != expectedText) {
            ShouterDiagnostics.record(
                context,
                "INSPECTION",
                "Chrome composer text length ${actualText.length}; expected ${expectedText.length}; exact match=false; Send withheld"
            )
            return null
        }
        ShouterDiagnostics.record(
            context,
            "INSPECTION",
            "Chrome composer text length ${actualText.length}; exact injected text verified"
        )
        val rowHeight = inputBounds.height()
        if (inputBounds.isEmpty || rowHeight <= 0) return null

        val minButtonSize = (rowHeight * 0.55f).toInt().coerceAtLeast(1)
        val maxButtonSize = (rowHeight * 1.65f).toInt().coerceAtLeast(minButtonSize)
        val maxCenterOffset = (rowHeight * 0.65f).toInt()
        val minCenterX = inputBounds.right - (rowHeight * 0.45f).toInt()
        val maxLeft = inputBounds.right + rowHeight * 2

        // The composer row places Send to the right of the microphone.
        // After confirming the composer still contains text, choose the
        // rightmost visible, enabled, button-sized control aligned with it.
        val candidates = linkedMapOf<String, AccessibilityNodeInfo>()
        var visited = 0

        fun visit(node: AccessibilityNodeInfo) {
            if (++visited > MAX_NODES) return
            try {
                if (node.isClickable && node.isEnabled && node.isVisibleToUser) {
                    val bounds = android.graphics.Rect()
                    node.getBoundsInScreen(bounds)
                    val buttonSized =
                        bounds.width() in minButtonSize..maxButtonSize &&
                        bounds.height() in minButtonSize..maxButtonSize
                    val alignedWithComposer =
                        kotlin.math.abs(bounds.centerY() - inputBounds.centerY()) <= maxCenterOffset
                    val inActionArea =
                        bounds.centerX() >= minCenterX &&
                        bounds.left <= maxLeft &&
                        bounds.right >= inputBounds.right - rowHeight

                    if (!bounds.isEmpty && buttonSized && alignedWithComposer && inActionArea) {
                        // Deduplicate accessibility wrappers for the same visual button.
                        val key = bounds.flattenToString()
                        if (!candidates.containsKey(key)) {
                            candidates[key] = AccessibilityNodeInfo.obtain(node)
                        }
                    }
                }

                for (index in 0 until node.childCount) {
                    if (visited >= MAX_NODES) break
                    val child = try { node.getChild(index) } catch (_: RuntimeException) { null } ?: continue
                    try { visit(child) } finally { child.recycle() }
                }
            } catch (_: RuntimeException) {
                // Ignore stale nodes while Chrome redraws the composer.
            }
        }

        visit(root)
        if (visited > MAX_NODES || candidates.isEmpty()) {
            candidates.values.forEach { it.recycle() }
            return null
        }

        val rightmost = candidates.values.maxByOrNull { node ->
            val bounds = android.graphics.Rect()
            node.getBoundsInScreen(bounds)
            bounds.right
        } ?: run {
            candidates.values.forEach { it.recycle() }
            return null
        }
        val send = AccessibilityNodeInfo.obtain(rightmost)
        candidates.values.forEach { it.recycle() }
        return send
    }

    /**
     * Chrome may expose the address bar and page composer as separate editable
     * nodes. The ChatGPT composer is the lowest visible editable control in the
     * Chrome window, so choose by screen position rather than tree traversal order.
     */
    private fun findLowestEditableNode(root: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        var best: AccessibilityNodeInfo? = null
        var bestBottom = Int.MIN_VALUE
        var visited = 0

        fun visit(node: AccessibilityNodeInfo) {
            if (++visited > MAX_NODES) return
            try {
                if (node.isEditable && node.isEnabled && node.isVisibleToUser) {
                    val bounds = android.graphics.Rect()
                    node.getBoundsInScreen(bounds)
                    if (!bounds.isEmpty && bounds.height() > 0 && bounds.bottom > bestBottom) {
                        best?.recycle()
                        best = AccessibilityNodeInfo.obtain(node)
                        bestBottom = bounds.bottom
                    }
                }
                for (index in 0 until node.childCount) {
                    if (visited >= MAX_NODES) break
                    val child = try { node.getChild(index) } catch (_: RuntimeException) { null } ?: continue
                    try { visit(child) } finally { child.recycle() }
                }
            } catch (_: RuntimeException) {
                // Ignore stale nodes while Chrome redraws its split-screen window.
            }
        }

        visit(root)
        if (visited > MAX_NODES) {
            best?.recycle()
            return null
        }
        return best
    }

    /**
     * Reacquire Chrome from the live accessibility window list on every delayed
     * check. A retained root can refresh while its child tree is stale after a
     * split-screen redraw. Prefer the originating window ID, then the largest
     * current Chrome window if Android has assigned a replacement ID.
     */
    private fun acquireChromeWindowRoot(
        service: AccessibilityService,
        expectedWindowId: Int
    ): AccessibilityNodeInfo? {
        return try {
            var fallback: AccessibilityNodeInfo? = null
            var fallbackArea = -1L
            for (window in service.windows) {
                var root: AccessibilityNodeInfo? = null
                try {
                    root = window.root ?: continue
                    if (root.packageName?.toString() != packageName) continue

                    if (window.id == expectedWindowId) {
                        val result = root
                        root = null
                        fallback?.recycle()
                        return result
                    }

                    val bounds = android.graphics.Rect()
                    window.getBoundsInScreen(bounds)
                    val area = bounds.width().toLong() * bounds.height().toLong()
                    if (area > fallbackArea) {
                        fallback?.recycle()
                        fallback = root
                        root = null
                        fallbackArea = area
                    }
                } finally {
                    root?.recycle()
                    window.recycle()
                }
            }
            fallback
        } catch (_: RuntimeException) {
            null
        }
    }

    /**
     * Via Send uses the composer tree captured at injection time.
     * Refresh that same node, find the adjacent Send button, and click once.
     */
    private fun scheduleViaSendCheck(
        context: Context,
        windowId: Int,
        originatingRoot: AccessibilityNodeInfo,
        expectedText: String,
        onComplete: () -> Unit
    ) {
        Handler(Looper.getMainLooper()).postDelayed({
            try {
                val refreshed = try {
                    originatingRoot.refresh() &&
                        originatingRoot.packageName?.toString() == packageName
                } catch (_: RuntimeException) {
                    false
                }
                if (!refreshed) {
                    ShouterDiagnostics.record(
                        context,
                        "FAILURE",
                        "Via Browser composer unavailable; Send was not clicked"
                    )
                    return@postDelayed
                }

                ShouterUiInspector.capture(context, originatingRoot, packageName, windowId, force = true)
                val send = findViaComposerSendControl(originatingRoot, expectedText, context)
                if (send == null) {
                    ShouterDiagnostics.record(
                        context,
                        "FAILURE",
                        "Via Browser Send button beside composer not found; no control clicked"
                    )
                } else {
                    val clicked = try {
                        send.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                    } finally {
                        send.recycle()
                    }
                    ShouterDiagnostics.record(
                        context,
                        if (clicked) "ACTION" else "FAILURE",
                        "Via Browser explicit Send click " +
                            if (clicked) "accepted by Android UI" else "rejected by Android UI"
                    )
                }
            } catch (_: RuntimeException) {
                ShouterDiagnostics.record(
                    context,
                    "FAILURE",
                    "Via Browser Send attempt failed; no unrelated control clicked"
                )
            } finally {
                onComplete()
            }
        }, CHROME_SEND_DELAY_MS)
    }

    /**
     * Match Via's explicit Send button by its observed position beside the
     * editable composer. Avoid whole-tree uniqueness, which can be defeated
     * by unrelated WebView controls with the same label.
     */
    private fun findViaComposerSendControl(
        root: AccessibilityNodeInfo,
        expectedText: String,
        context: Context
    ): AccessibilityNodeInfo? {
        // Use the same composer selection as Via injection. The first editable
        // node may be browser chrome (for example, the address bar).
        val composer = findLowestEditableNode(root) ?: return null
        val composerBounds = android.graphics.Rect()
        val actualText = try {
            composer.getBoundsInScreen(composerBounds)
            composer.text?.toString().orEmpty()
        } finally {
            composer.recycle()
        }
        if (actualText != expectedText) {
            ShouterDiagnostics.record(
                context,
                "INSPECTION",
                "Via composer text length ${actualText.length}; expected ${expectedText.length}; exact match=false; Send withheld"
            )
            return null
        }
        ShouterDiagnostics.record(
            context,
            "INSPECTION",
            "Via composer text length ${actualText.length}; exact injected text verified"
        )
        if (composerBounds.isEmpty) return null

        val matches = mutableListOf<AccessibilityNodeInfo>()
        var visited = 0
        fun visit(node: AccessibilityNodeInfo) {
            if (++visited > MAX_NODES) return
            try {
                val label = node.contentDescription?.toString()?.trim()?.equals("send", ignoreCase = true) == true ||
                    node.text?.toString()?.trim()?.equals("send", ignoreCase = true) == true
                if (node.className?.toString() == "android.widget.Button" &&
                    node.isClickable && node.isEnabled && label) {
                    val bounds = android.graphics.Rect()
                    node.getBoundsInScreen(bounds)
                    val verticalOverlap = minOf(composerBounds.bottom, bounds.bottom) -
                        maxOf(composerBounds.top, bounds.top)
                    val minHeight = minOf(composerBounds.height(), bounds.height())
                    if (!bounds.isEmpty && bounds.left >= composerBounds.right - 8 &&
                        verticalOverlap > 0 && verticalOverlap * 2 >= minHeight) {
                        matches.add(AccessibilityNodeInfo.obtain(node))
                    }
                }
                for (index in 0 until node.childCount) {
                    if (visited >= MAX_NODES) break
                    val child = try { node.getChild(index) } catch (_: RuntimeException) { null } ?: continue
                    try { visit(child) } finally { child.recycle() }
                }
            } catch (_: RuntimeException) {
                // WebView accessibility nodes may be replaced during traversal.
            }
        }
        visit(root)
        if (matches.size != 1) {
            matches.forEach { it.recycle() }
            return null
        }
        return matches.single()
    }

    /**
     * Reacquire by the exact ID that raised the command. Never select the first
     * window merely because its package matches: apps can expose tiny auxiliary
     * windows alongside the real conversation window.
     */
    private fun acquireExactWindowRoot(
        service: AccessibilityService,
        expectedWindowId: Int
    ): AccessibilityNodeInfo? {
        if (expectedWindowId < 0) return null
        return try {
            for (window in service.windows) {
                var root: AccessibilityNodeInfo? = null
                try {
                    if (window.id != expectedWindowId) continue
                    root = window.root ?: return null
                    if (root.packageName?.toString() == packageName) {
                        val result = root
                        root = null
                        return result
                    }
                    return null
                } finally {
                    root?.recycle()
                    window.recycle()
                }
            }
            null
        } catch (_: RuntimeException) {
            null
        }
    }

    /**
     * Find labelled Send nodes, then resolve each to its nearest clickable
     * ancestor. Click only when the refreshed tree yields exactly one target.
     */
    private fun findUniqueSendControl(root: AccessibilityNodeInfo): AccessibilityNodeInfo? =
        findUniqueSendControl(root, ::isExplicitSendLabel)

    private fun findUniqueSendControl(
        root: AccessibilityNodeInfo,
        matchesSendLabel: (AccessibilityNodeInfo) -> Boolean,
        requireVisible: Boolean = true
    ): AccessibilityNodeInfo? {
        val candidates = linkedMapOf<String, AccessibilityNodeInfo>()
        var visited = 0

        fun visit(node: AccessibilityNodeInfo) {
            if (++visited > MAX_NODES) return
            try {
                if ((!requireVisible || node.isVisibleToUser) && node.isEnabled && matchesSendLabel(node)) {
                    var current: AccessibilityNodeInfo? = AccessibilityNodeInfo.obtain(node)
                    var depth = 0
                    while (current != null && depth <= MAX_ANCESTOR_DEPTH) {
                        if ((!requireVisible || current.isVisibleToUser) && current.isEnabled && current.isClickable) {
                            val key = sendNodeIdentity(current)
                            if (!candidates.containsKey(key)) {
                                candidates[key] = AccessibilityNodeInfo.obtain(current)
                            }
                            current.recycle()
                            current = null
                            break
                        }
                        val parent = try { current.parent } catch (_: RuntimeException) { null }
                        current.recycle()
                        current = parent
                        depth++
                    }
                    current?.recycle()
                }
                for (index in 0 until node.childCount) {
                    if (visited >= MAX_NODES) break
                    val child = try { node.getChild(index) } catch (_: RuntimeException) { null } ?: continue
                    try { visit(child) } finally { child.recycle() }
                }
            } catch (_: RuntimeException) {
                // Accessibility nodes can become stale while the app redraws.
            }
        }

        visit(root)
        if (visited > MAX_NODES || candidates.size != 1) {
            candidates.values.forEach { it.recycle() }
            return null
        }
        return candidates.values.single()
    }

    /**
     * ChatGPT Android currently exposes its composer actions as unlabeled
     * clickable containers. The device inspection and screenshot establish
     * this layout: a microphone control followed immediately by Send, both
     * aligned with the editable composer. Restrict this fallback to that
     * composer row and require exactly two right-side action controls. The
     * rightmost of those two is the visible Send arrow; the microphone is
     * never selected. Chrome continues to use explicit labels only.
     */
    private fun findChatGptAndroidSendControl(
        root: AccessibilityNodeInfo
    ): AccessibilityNodeInfo? {
        val input = findNode(root) {
            it.isEditable && it.isEnabled && it.isVisibleToUser
        } ?: return null

        val inputBounds = android.graphics.Rect()
        input.getBoundsInScreen(inputBounds)
        input.recycle()
        if (inputBounds.isEmpty || inputBounds.width() <= 0 || inputBounds.height() <= 0) {
            return null
        }

        val minLeft = inputBounds.left + (inputBounds.width() * 0.70f).toInt()
        val minSize = (inputBounds.height() * 0.65f).toInt()
        val maxSize = (inputBounds.height() * 1.35f).toInt()
        val candidates = linkedMapOf<String, AccessibilityNodeInfo>()
        var visited = 0

        fun visit(node: AccessibilityNodeInfo) {
            if (++visited > MAX_NODES) return
            try {
                if (node.isVisibleToUser && node.isEnabled && node.isClickable) {
                    val bounds = android.graphics.Rect()
                    node.getBoundsInScreen(bounds)
                    val alignedVertically =
                        bounds.top >= inputBounds.top - inputBounds.height() / 4 &&
                        bounds.bottom <= inputBounds.bottom + inputBounds.height() / 4
                    val buttonSized =
                        bounds.width() in minSize..maxSize &&
                        bounds.height() in minSize..maxSize
                    if (alignedVertically && buttonSized &&
                        bounds.left >= minLeft && bounds.right <= inputBounds.right + inputBounds.height() / 4
                    ) {
                        val key = sendNodeIdentity(node)
                        if (!candidates.containsKey(key)) {
                            candidates[key] = AccessibilityNodeInfo.obtain(node)
                        }
                    }
                }
                for (index in 0 until node.childCount) {
                    if (visited >= MAX_NODES) break
                    val child = try { node.getChild(index) } catch (_: RuntimeException) { null } ?: continue
                    try { visit(child) } finally { child.recycle() }
                }
            } catch (_: RuntimeException) {
                // Ignore stale nodes while the composer redraws.
            }
        }

        visit(root)
        if (visited > MAX_NODES || candidates.size != 2) {
            candidates.values.forEach { it.recycle() }
            return null
        }

        val ordered = candidates.values.sortedBy { node ->
            val bounds = android.graphics.Rect()
            node.getBoundsInScreen(bounds)
            bounds.right
        }
        val send = AccessibilityNodeInfo.obtain(ordered.last())
        ordered.forEach { it.recycle() }
        return send
    }

    private fun isExplicitSendLabel(node: AccessibilityNodeInfo): Boolean {
        val labels = listOfNotNull(
            node.text?.toString(),
            node.contentDescription?.toString(),
            node.viewIdResourceName
        ).joinToString(" ").trim().lowercase()
        return labels in SEND_LABELS
    }

    private fun hasChromeSendLabel(node: AccessibilityNodeInfo): Boolean =
        listOfNotNull(
            node.text?.toString(),
            node.contentDescription?.toString(),
            node.viewIdResourceName
        ).any { it.trim().lowercase() in SEND_LABELS }

    private fun sendNodeIdentity(node: AccessibilityNodeInfo): String {
        val bounds = android.graphics.Rect()
        node.getBoundsInScreen(bounds)
        return listOf(
            node.packageName?.toString().orEmpty(),
            node.className?.toString().orEmpty(),
            node.viewIdResourceName.orEmpty(),
            bounds.flattenToString()
        ).joinToString("|")
    }

    protected fun findNode(
        root: AccessibilityNodeInfo,
        predicate: (AccessibilityNodeInfo) -> Boolean
    ): AccessibilityNodeInfo? {
        if (predicate(root)) return AccessibilityNodeInfo.obtain(root)
        for (index in 0 until root.childCount) {
            val child = root.getChild(index) ?: continue
            try {
                val match = findNode(child, predicate)
                if (match != null) return match
            } finally {
                child.recycle()
            }
        }
        return null
    }

    private fun walk(root: AccessibilityNodeInfo, visit: (AccessibilityNodeInfo) -> Unit) {
        visit(root)
        for (index in 0 until root.childCount) {
            val child = root.getChild(index) ?: continue
            try { walk(child, visit) } finally { child.recycle() }
        }
    }

    private companion object {
        const val MAX_NODES = 3000
        const val CHROME_SEND_DELAY_MS = 2_000L
        const val CHROME_SEND_RETRY_DELAY_MS = 1_000L
        const val CHROME_SEND_VERIFY_DELAY_MS = 1_200L
        const val MAX_CHROME_SEND_ATTEMPTS = 5
        const val MAX_ANCESTOR_DEPTH = 4
        val SEND_LABELS = setOf("send", "send message", "send prompt", "submit")
    }
}

/**
 * Chrome's composer is shared by all pending commands. A new command replaces
 * the pending Send attempt for that composer, so stale callbacks cannot click
 * Send after a newer command has taken ownership.
 */
private object ChromeSendOperationGate {
    private val generation = AtomicLong(0)

    fun begin(): Long = generation.incrementAndGet()

    fun isCurrent(operationId: Long): Boolean = generation.get() == operationId
}

/**
 * Keeps Via Browser Send operations sequential. Chrome has its own latest-command
 * gate and does not wait behind earlier delayed checks or retries.
 */
private object BrowserSendQueue {
    private data class PendingSend(
        val context: Context,
        val packageName: String,
        val start: ((() -> Unit) -> Unit)
    )

    private class QueueState {
        val pending = java.util.ArrayDeque<PendingSend>()
        var running = false
    }

    private val handler = Handler(Looper.getMainLooper())
    private val queues = mutableMapOf<String, QueueState>()

    fun enqueue(
        context: Context,
        packageName: String,
        start: ((() -> Unit) -> Unit)
    ) {
        handler.post {
            if (packageName != "mark.via.gp") {
                ShouterDiagnostics.record(context, "FAILURE", "Unsupported browser Send queue target: $packageName")
                return@post
            }
            val queue = queues.getOrPut(packageName) { QueueState() }
            queue.pending.addLast(PendingSend(context.applicationContext, packageName, start))
            if (queue.running) {
                ShouterDiagnostics.record(context, "QUEUE", "$packageName Send queued; waiting for its own browser queue")
            }
            startNext(packageName, queue)
        }
    }

    private fun startNext(packageName: String, queue: QueueState) {
        if (queue.running) return
        val next = queue.pending.pollFirst() ?: return

        queue.running = true
        ShouterDiagnostics.record(next.context, "QUEUE", "${next.packageName} Send operation started")

        var completed = false
        val complete = {
            if (!completed) {
                completed = true
                handler.post {
                    ShouterDiagnostics.record(next.context, "QUEUE", "${next.packageName} Send operation finished")
                    queue.running = false
                    startNext(packageName, queue)
                }
            }
        }

        try {
            next.start(complete)
        } catch (_: RuntimeException) {
            ShouterDiagnostics.record(next.context, "FAILURE", "${next.packageName} Send operation crashed; its next queued operation will continue")
            complete()
        }
    }
}
