package com.shouter.app

import android.accessibilityservice.AccessibilityService
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.content.Context
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo

enum class ActivationResult {
    SENT,
    FAILED,
    PENDING
}

interface AppProfile {
    val packageName: String
    fun findCommands(root: AccessibilityNodeInfo): List<ShouterCommand>
    fun sendActivation(root: AccessibilityNodeInfo, context: Context, windowId: Int): ActivationResult
}

abstract class AccessibilityAppProfile(
    final override val packageName: String
) : AppProfile {
    override fun findCommands(root: AccessibilityNodeInfo): List<ShouterCommand> {
        val found = mutableListOf<ShouterCommand>()
        walk(root) { node ->
            val text = node.text?.toString() ?: return@walk
            text.lineSequence().mapNotNull(CommandParser::parse).forEach(found::add)
        }
        return found.distinctBy { it.id }
    }

    override fun sendActivation(
        root: AccessibilityNodeInfo,
        context: Context,
        windowId: Int
    ): ActivationResult {
        // Browser commands are serialized as complete transactions. This prevents
        // simultaneous Chrome/Via commands from racing during injection or Send.
        if (packageName == "com.android.chrome" || packageName == "mark.via.gp") {
            val service = context as? AccessibilityService
            if (service == null) {
                ShouterDiagnostics.record(context, "FAILURE", "Accessibility service unavailable; browser command was not queued")
                return ActivationResult.FAILED
            }
            BrowserSendQueue.enqueue(context, packageName) { onComplete ->
                startBrowserActivation(service, context, windowId, onComplete = onComplete)
            }
            return ActivationResult.PENDING
        }

        // Keep the established native ChatGPT injection and Send path unchanged.
        val input = findNode(root) { it.isEditable && it.isEnabled && it.isVisibleToUser }
        if (input == null) {
            ShouterDiagnostics.record(context, "FAILURE", "Composer not found: no editable accessibility node")
            return ActivationResult.FAILED
        }
        ShouterDiagnostics.record(context, "INSPECTION", "Editable composer node found")

        val arguments = Bundle().apply {
            putCharSequence(
                AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE,
                context.getSharedPreferences(ShouterState.PREFS, Context.MODE_PRIVATE)
                    .getString(ShouterState.ACTIVATION_TEXT, ShouterState.DEFAULT_ACTIVATION_TEXT)
                    ?.takeIf { it.isNotBlank() } ?: ShouterState.DEFAULT_ACTIVATION_TEXT
            )
        }
        val inserted = try {
            input.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, arguments)
        } finally {
            input.recycle()
        }
        if (!inserted) {
            ShouterDiagnostics.record(context, "FAILURE", "Composer rejected ACTION_SET_TEXT")
            return ActivationResult.FAILED
        }
        ShouterDiagnostics.record(context, "ACTION", "Activation text inserted into composer")

        val service = context as? AccessibilityService
        if (service == null) {
            ShouterDiagnostics.record(context, "FAILURE", "Accessibility service unavailable after injection; Send was not clicked")
            return ActivationResult.FAILED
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
     * Run one browser command only when it reaches the front of the shared queue:
     * reacquire that package's window, inject once, then hand the same queue slot
     * to its delayed Send checks. A failed window lookup never falls through to
     * the other browser's window.
     */
    private fun startBrowserActivation(
        service: AccessibilityService,
        context: Context,
        windowId: Int,
        attempt: Int = 1,
        onComplete: () -> Unit
    ) {
        val delay = if (attempt == 1) 0L else CHROME_SEND_RETRY_DELAY_MS
        Handler(Looper.getMainLooper()).postDelayed({
            var rescheduled = false
            var sendScheduled = false
            var freshRoot: AccessibilityNodeInfo? = null
            try {
                freshRoot = when (packageName) {
                    "com.android.chrome" -> acquireChromeWindowRoot(service, windowId)
                    "mark.via.gp" -> acquireViaBrowserWindowRoot(service, windowId)
                    else -> null
                }
                if (freshRoot == null) {
                    if (attempt < MAX_CHROME_SEND_ATTEMPTS) {
                        ShouterDiagnostics.record(
                            context, "RETRY",
                            "$packageName window unavailable before injection on attempt $attempt/$MAX_CHROME_SEND_ATTEMPTS"
                        )
                        rescheduled = true
                        startBrowserActivation(service, context, windowId, attempt + 1, onComplete)
                    } else {
                        ShouterDiagnostics.record(
                            context, "FAILURE",
                            "$packageName window unavailable before injection after $attempt attempts; command not injected"
                        )
                    }
                    return@postDelayed
                }

                val input = if (packageName == "com.android.chrome") {
                    findLowestEditableNode(freshRoot)
                } else {
                    findNode(freshRoot) { it.isEditable && it.isEnabled && it.isVisibleToUser }
                }
                if (input == null) {
                    ShouterDiagnostics.record(context, "FAILURE", "$packageName composer not found; command not injected")
                    return@postDelayed
                }
                ShouterDiagnostics.record(context, "INSPECTION", "Editable composer node found in $packageName")

                val arguments = Bundle().apply {
                    putCharSequence(
                        AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE,
                        context.getSharedPreferences(ShouterState.PREFS, Context.MODE_PRIVATE)
                            .getString(ShouterState.ACTIVATION_TEXT, ShouterState.DEFAULT_ACTIVATION_TEXT)
                            ?.takeIf { it.isNotBlank() } ?: ShouterState.DEFAULT_ACTIVATION_TEXT
                    )
                }
                val inserted = try {
                    input.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, arguments)
                } finally {
                    input.recycle()
                }
                if (!inserted) {
                    ShouterDiagnostics.record(context, "FAILURE", "$packageName composer rejected activation text")
                    return@postDelayed
                }
                ShouterDiagnostics.record(context, "ACTION", "Activation text inserted into $packageName")

                if (packageName == "com.android.chrome") {
                    scheduleChromeSendCheck(service, context, windowId, onComplete = onComplete)
                } else {
                    scheduleViaSendCheck(service, context, windowId, onComplete = onComplete)
                }
                sendScheduled = true
            } catch (_: RuntimeException) {
                ShouterDiagnostics.record(context, "FAILURE", "$packageName browser command failed before Send was scheduled")
            } finally {
                freshRoot?.recycle()
                if (!rescheduled && !sendScheduled) onComplete()
            }
        }, delay)
    }

    /**
     * Chrome may publish the updated composer controls late. Reacquire the
     * exact originating window up to three times, without reinserting text.
     * Each attempt searches only for an explicitly labelled Send control.
     */
    private fun scheduleChromeSendCheck(
        service: AccessibilityService,
        context: Context,
        windowId: Int,
        attempt: Int = 1,
        onComplete: () -> Unit
    ) {
        val delay = if (attempt == 1) CHROME_SEND_DELAY_MS else CHROME_SEND_RETRY_DELAY_MS
        Handler(Looper.getMainLooper()).postDelayed({
            var rescheduled = false
            try {
                val freshRoot = acquireChromeWindowRoot(service, windowId)
                if (freshRoot == null) {
                    if (attempt < MAX_CHROME_SEND_ATTEMPTS) {
                        ShouterDiagnostics.record(context, "RETRY", "Chrome window unavailable on Send check $attempt/$MAX_CHROME_SEND_ATTEMPTS; refreshing again")
                        rescheduled = true
                        scheduleChromeSendCheck(service, context, windowId, attempt + 1, onComplete)
                    } else {
                        ShouterDiagnostics.record(context, "FAILURE", "Chrome window unavailable after $attempt Send checks; no control clicked")
                    }
                    return@postDelayed
                }

                val send = try {
                    ShouterUiInspector.capture(context, freshRoot, packageName, windowId, force = true)
                    findUniqueSendControl(freshRoot, ::hasChromeSendLabel, requireVisible = false)
                } finally {
                    freshRoot.recycle()
                }

                if (send == null) {
                    if (attempt < MAX_CHROME_SEND_ATTEMPTS) {
                        ShouterDiagnostics.record(context, "RETRY", "Chrome Send control not identified on refresh $attempt/$MAX_CHROME_SEND_ATTEMPTS; refreshing again")
                        rescheduled = true
                        scheduleChromeSendCheck(service, context, windowId, attempt + 1, onComplete)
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
                }
            } catch (_: RuntimeException) {
                ShouterDiagnostics.record(context, "FAILURE", "Chrome Send check failed while refreshing its accessibility window; no unrelated control clicked")
            } finally {
                if (!rescheduled) onComplete()
            }
        }, delay)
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
     * Chrome can replace its accessibility window ID when split-screen focus
     * changes. Prefer the original window, then fall back to a currently exposed
     * Chrome window. This does not require Chrome to be the focused window.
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
     * Via Browser exposes ChatGPT's composer Send action as an android.widget.Button
     * with contentDescription="send". Its accessibility tree can update after text
     * injection, so refresh the originating window up to three times.
     */
    private fun scheduleViaSendCheck(
        service: AccessibilityService,
        context: Context,
        windowId: Int,
        attempt: Int = 1,
        onComplete: () -> Unit
    ) {
        val delay = if (attempt == 1) CHROME_SEND_DELAY_MS else CHROME_SEND_RETRY_DELAY_MS
        Handler(Looper.getMainLooper()).postDelayed({
            var rescheduled = false
            try {
                val freshRoot = acquireViaBrowserWindowRoot(service, windowId)
                if (freshRoot == null) {
                    if (attempt < MAX_CHROME_SEND_ATTEMPTS) {
                        ShouterDiagnostics.record(context, "RETRY", "Via Browser window unavailable on Send check $attempt/$MAX_CHROME_SEND_ATTEMPTS; refreshing again")
                        rescheduled = true
                        scheduleViaSendCheck(service, context, windowId, attempt + 1, onComplete)
                    } else {
                        ShouterDiagnostics.record(context, "FAILURE", "Via Browser window unavailable after $attempt Send checks; no control clicked")
                    }
                    return@postDelayed
                }

                val send = try {
                    ShouterUiInspector.capture(context, freshRoot, packageName, windowId, force = true)
                    findUniqueSendControl(freshRoot, ::hasViaSendButton, requireVisible = false)
                } finally {
                    freshRoot.recycle()
                }

                if (send == null) {
                    if (attempt < MAX_CHROME_SEND_ATTEMPTS) {
                        ShouterDiagnostics.record(context, "RETRY", "Via Browser Send button not identified on refresh $attempt/$MAX_CHROME_SEND_ATTEMPTS; refreshing again")
                        rescheduled = true
                        scheduleViaSendCheck(service, context, windowId, attempt + 1, onComplete)
                    } else {
                        ShouterDiagnostics.record(context, "FAILURE", "Via Browser Send button not uniquely identified after $attempt refreshes; no control clicked")
                    }
                } else {
                    val clicked = try { send.performAction(AccessibilityNodeInfo.ACTION_CLICK) }
                    finally { send.recycle() }
                    ShouterDiagnostics.record(
                        context,
                        if (clicked) "ACTION" else "FAILURE",
                        "Via Browser explicit Send click " + if (clicked) "accepted by Android UI" else "rejected by Android UI"
                    )
                }
            } catch (_: RuntimeException) {
                ShouterDiagnostics.record(context, "FAILURE", "Via Browser Send check failed while refreshing its accessibility window; no unrelated control clicked")
            } finally {
                if (!rescheduled) onComplete()
            }
        }, delay)
    }

    private fun hasViaSendButton(node: AccessibilityNodeInfo): Boolean {
        if (node.className?.toString() != "android.widget.Button") return false
        if (!node.isClickable || !node.isEnabled) return false
        return node.contentDescription?.toString()?.trim()?.equals("send", ignoreCase = true) == true ||
            node.text?.toString()?.trim()?.equals("send", ignoreCase = true) == true
    }

    /**
     * Via Browser can also replace its accessibility window ID as split-screen
     * focus changes. Prefer the original window, then use the largest currently
     * exposed Via Browser window, without requiring it to be focused.
     */
    private fun acquireViaBrowserWindowRoot(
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
        const val MAX_CHROME_SEND_ATTEMPTS = 3
        const val MAX_ANCESTOR_DEPTH = 4
        val SEND_LABELS = setOf("send", "send message", "send prompt", "submit")
    }
}

/**
 * Serializes complete browser command transactions across Chrome and Via Browser.
 * Only one browser may inject and send at a time. Each queued task retains its
 * target package and originating window ID, and the next task starts only after
 * the current task sends successfully or exhausts its bounded retries.
 */
private object BrowserSendQueue {
    private data class PendingSend(
        val context: Context,
        val packageName: String,
        val start: ((() -> Unit) -> Unit)
    )

    private val handler = Handler(Looper.getMainLooper())
    private val pending = java.util.ArrayDeque<PendingSend>()
    private var running = false

    fun enqueue(
        context: Context,
        packageName: String,
        start: ((() -> Unit) -> Unit)
    ) {
        handler.post {
            if (running) {
                ShouterDiagnostics.record(context, "QUEUE", "$packageName queued behind another browser command")
            }
            pending.addLast(PendingSend(context.applicationContext, packageName, start))
            startNext()
        }
    }

    private fun startNext() {
        if (running) return
        val next = pending.pollFirst() ?: return
        running = true
        ShouterDiagnostics.record(next.context, "QUEUE", "${next.packageName} browser command started")

        var completed = false
        val complete = {
            if (!completed) {
                completed = true
                handler.post {
                    ShouterDiagnostics.record(next.context, "QUEUE", "${next.packageName} browser command finished")
                    running = false
                    startNext()
                }
            }
        }

        try {
            next.start(complete)
        } catch (_: RuntimeException) {
            ShouterDiagnostics.record(next.context, "FAILURE", "${next.packageName} Send operation crashed; next queued operation will continue")
            complete()
        }
    }
}

