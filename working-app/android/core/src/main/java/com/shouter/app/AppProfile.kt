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
    fun sendActivation(root: AccessibilityNodeInfo, context: Context, windowId: Int, originatingWindow: AccessibilityWindowInfo? = null): ActivationResult
}

/** Implemented by the service so delayed Send checks can revalidate plugin state. */
interface ExternalPluginStateProvider {
    fun isExternalPluginEnabled(packageName: String): Boolean
}

abstract class AccessibilityAppProfile(
    final override val packageName: String
) : AppProfile {
    private fun isPluginEnabled(context: Context): Boolean =
        (context as? ExternalPluginStateProvider)?.isExternalPluginEnabled(packageName) ?: true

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
        if (!isPluginEnabled(context)) return ActivationResult.FAILED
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

        // Native GPT Android keeps the originating accessibility root.
        // Browser targets use their own window reacquisition path below.
        val service = context as? AccessibilityService
        if (service == null) {
            ShouterDiagnostics.record(context, "FAILURE", "Accessibility service unavailable after injection; Send was not clicked")
            return ActivationResult.FAILED
        }
        if (packageName == "com.android.chrome" || packageName == "mark.via.gp") {
            // Keep the composer tree captured when the command was detected.
            val originatingRoot = AccessibilityNodeInfo.obtain(root)
            BrowserSendQueue.enqueue(context, packageName) { onComplete ->
                val releaseOrigin = {
                    originatingRoot.recycle()
                    onComplete()
                }
                if (!isPluginEnabled(context)) {
                    releaseOrigin()
                    return@enqueue
                }
                if (packageName == "com.android.chrome") {
                    scheduleChromeSendCheck(
                        service, context, windowId, originatingRoot,
                        onComplete = releaseOrigin
                    )
                } else {
                    scheduleViaSendCheck(
                        context, windowId, originatingRoot,
                        onComplete = releaseOrigin
                    )
                }
            }
            return ActivationResult.PENDING
        }

        if (packageName == "com.openai.chatgpt") {
            // Native GPT redraws the composer action row asynchronously after
            // ACTION_SET_TEXT. Keep the originating tree and retry Send lookup
            // against refreshed roots; never reinsert text or click twice.
            val originatingRoot = AccessibilityNodeInfo.obtain(root)
            scheduleGptAndroidSendCheck(
                context,
                windowId,
                originatingRoot
            ) {
                originatingRoot.recycle()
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
     * Native ChatGPT can update the composer text before its Send action row
     * appears in the accessibility tree. Retry only against the retained
     * originating root. Text is never inserted again, and an accepted click is
     * never repeated, preventing duplicate submissions.
     */
    private fun scheduleGptAndroidSendCheck(
        context: Context,
        windowId: Int,
        originatingRoot: AccessibilityNodeInfo,
        attempt: Int = 1,
        onComplete: () -> Unit
    ) {
        val delay = GPT_ANDROID_SEND_INITIAL_DELAY_MS +
            (attempt - 1) * GPT_ANDROID_SEND_RETRY_DELAY_MS
        Handler(Looper.getMainLooper()).postDelayed({
            var rescheduled = false
            try {
                if (!isPluginEnabled(context)) return@postDelayed
                // Refresh the retained native ChatGPT root itself. This updates
                // its accessibility snapshot without asking AccessibilityService
                // for another window or changing the originating window identity.
                val rootRefreshed = try {
                    originatingRoot.refresh()
                } catch (_: RuntimeException) {
                    false
                }
                if (!rootRefreshed) {
                    if (attempt < MAX_GPT_ANDROID_SEND_ATTEMPTS) {
                        ShouterDiagnostics.record(
                            context, "RETRY",
                            "GPT Android retained window root not refreshed on check $attempt/$MAX_GPT_ANDROID_SEND_ATTEMPTS; retrying without reinserting text"
                        )
                        rescheduled = true
                        scheduleGptAndroidSendCheck(
                            context, windowId, originatingRoot, attempt + 1, onComplete
                        )
                    } else {
                        ShouterDiagnostics.record(
                            context, "FAILURE",
                            "GPT Android retained window root could not be refreshed after $attempt checks; text was not reinserted"
                        )
                    }
                    return@postDelayed
                }
                val freshRoot = AccessibilityNodeInfo.obtain(originatingRoot)

                try {
                    // Send detection is functional, not a full diagnostic capture.
                    // Avoid a second 2,500-node traversal on every delayed retry.
                    val labelledSend = findUniqueSendControl(freshRoot)
                    val usedGeometryFallback = labelledSend == null
                    val send = labelledSend ?: findChatGptAndroidSendControl(freshRoot)
                    if (send == null) {
                        if (attempt < MAX_GPT_ANDROID_SEND_ATTEMPTS) {
                            ShouterDiagnostics.record(
                                context, "RETRY",
                                "GPT Android Send action row not ready on check $attempt/$MAX_GPT_ANDROID_SEND_ATTEMPTS; refreshing without reinserting text"
                            )
                            rescheduled = true
                            scheduleGptAndroidSendCheck(
                                context, windowId, originatingRoot, attempt + 1, onComplete
                            )
                        } else {
                            ShouterDiagnostics.record(
                                context, "FAILURE",
                                "GPT Android Send control not identified after $attempt refreshed checks; no control clicked"
                            )
                        }
                    } else {
                        val clicked = try {
                            send.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                        } finally {
                            send.recycle()
                        }
                        ShouterDiagnostics.record(
                            context,
                            if (clicked) "ACTION" else "FAILURE",
                            "GPT Android Send click " +
                                if (clicked) "accepted by Android UI; click will not be repeated" else "rejected by Android UI"
                        )
                        if (clicked) {
                            ShouterDiagnostics.record(
                                context,
                                "INSPECTION",
                                if (usedGeometryFallback) {
                                    "GPT Android Send candidate selected by composer-row geometry fallback"
                                } else {
                                    "GPT Android Send candidate selected by explicit accessibility label"
                                }
                            )
                            verifyGptAndroidComposerAfterSend(context, originatingRoot)
                        }
                        if (!clicked && attempt < MAX_GPT_ANDROID_SEND_ATTEMPTS) {
                            rescheduled = true
                            scheduleGptAndroidSendCheck(
                                context, windowId, originatingRoot, attempt + 1, onComplete
                            )
                        }
                    }
                } finally {
                    freshRoot.recycle()
                }
            } catch (_: RuntimeException) {
                ShouterDiagnostics.record(
                    context, "FAILURE",
                    "GPT Android Send check failed while refreshing its accessibility tree"
                )
            } finally {
                if (!rescheduled) onComplete()
            }
        }, delay)
    }

    /**
     * Verify the native ChatGPT composer after an accepted Send click without
     * reacquiring the app window or clicking again. Only the empty/non-empty
     * state is logged; message contents are never recorded.
     */
    private fun verifyGptAndroidComposerAfterSend(
        context: Context,
        originatingRoot: AccessibilityNodeInfo
    ) {
        val retainedRoot = AccessibilityNodeInfo.obtain(originatingRoot)
        Handler(Looper.getMainLooper()).postDelayed({
            try {
                if (!isPluginEnabled(context)) return@postDelayed
                try { retainedRoot.refresh() } catch (_: RuntimeException) { }
                val composer = findNode(retainedRoot) {
                    it.isEditable && it.isEnabled && it.isVisibleToUser
                }
                if (composer == null) {
                    ShouterDiagnostics.record(
                        context, "INSPECTION",
                        "GPT Android post-Send check could not find the composer; submission remains unconfirmed"
                    )
                    return@postDelayed
                }
                try {
                    val refreshed = try { composer.refresh() } catch (_: RuntimeException) { false }
                    val empty = composer.text?.toString().isNullOrBlank()
                    when {
                        refreshed && empty -> ShouterDiagnostics.record(
                            context, "CONFIRMED",
                            "GPT Android composer cleared after Send; UI submission confirmed"
                        )
                        refreshed -> ShouterDiagnostics.record(
                            context, "FAILURE",
                            "GPT Android composer still contains text after accepted Send click; submission not confirmed"
                        )
                        else -> ShouterDiagnostics.record(
                            context, "INSPECTION",
                            "GPT Android composer could not be refreshed for post-Send confirmation"
                        )
                    }
                } finally {
                    composer.recycle()
                }
            } catch (_: RuntimeException) {
                ShouterDiagnostics.record(
                    context, "INSPECTION",
                    "GPT Android post-Send verification could not inspect the retained composer"
                )
            } finally {
                retainedRoot.recycle()
            }
        }, 1_200L)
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
        originatingRoot: AccessibilityNodeInfo,
        attempt: Int = 1,
        onComplete: () -> Unit
    ) {
        val delay = if (attempt == 1) CHROME_SEND_DELAY_MS else CHROME_SEND_RETRY_DELAY_MS
        Handler(Looper.getMainLooper()).postDelayed({
            var rescheduled = false
            try {
                if (!isPluginEnabled(context)) return@postDelayed
                val freshRoot = acquireChromeWindowRoot(service, windowId, originatingRoot)
                if (freshRoot == null) {
                    if (attempt < MAX_CHROME_SEND_ATTEMPTS) {
                        ShouterDiagnostics.record(context, "RETRY", "Chrome window unavailable on Send check $attempt/$MAX_CHROME_SEND_ATTEMPTS; refreshing again")
                        rescheduled = true
                        scheduleChromeSendCheck(service, context, windowId, originatingRoot, attempt + 1, onComplete)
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
                    findChromeComposerRowSendControl(freshRoot)?.also {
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
                        rescheduled = true
                        scheduleChromeSendCheck(service, context, windowId, originatingRoot, attempt + 1, onComplete)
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
                        verifyChromeComposerAfterSend(service, context, windowId, originatingRoot)
                    }
                }
            } catch (_: RuntimeException) {
                ShouterDiagnostics.record(context, "FAILURE", "Chrome Send check failed while refreshing its accessibility window; no unrelated control clicked")
            } finally {
                if (!rescheduled) onComplete()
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
        originatingRoot: AccessibilityNodeInfo
    ) {
        val verificationRoot = AccessibilityNodeInfo.obtain(originatingRoot)
        Handler(Looper.getMainLooper()).postDelayed({
            try {
                if (!isPluginEnabled(context)) return@postDelayed
                val freshRoot = acquireChromeWindowRoot(service, windowId, verificationRoot)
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
                        val stillContainsText = try {
                            composer.text?.toString()?.isNotBlank() == true
                        } finally {
                            composer.recycle()
                        }
                        ShouterDiagnostics.record(
                            context,
                            "INSPECTION",
                            if (stillContainsText) {
                                "Chrome post-Send check: composer still contains text; submission not confirmed"
                            } else {
                                "Chrome post-Send check: composer is empty after Send click; submission likely occurred"
                            }
                        )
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
            } finally {
                verificationRoot.recycle()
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
        root: AccessibilityNodeInfo
    ): AccessibilityNodeInfo? {
        val input = findLowestEditableNode(root) ?: return null
        val inputBounds = android.graphics.Rect()
        val composerHasText = try {
            input.text?.toString()?.isNotBlank() == true
        } finally {
            input.getBoundsInScreen(inputBounds)
            input.recycle()
        }
        if (!composerHasText) return null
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
     * Chrome can replace its accessibility window ID when split-screen focus
     * changes. Prefer the original window, then fall back to a currently exposed
     * Chrome window. This does not require Chrome to be the focused window.
     */
    private fun acquireChromeWindowRoot(
        service: AccessibilityService,
        expectedWindowId: Int,
        originatingRoot: AccessibilityNodeInfo
    ): AccessibilityNodeInfo? {
        // First refresh the exact root captured when this command was injected.
        // This remains tied to the originating window even if split-screen focus
        // changes make that window temporarily disappear from service.windows.
        var retained: AccessibilityNodeInfo? = null
        try {
            retained = AccessibilityNodeInfo.obtain(originatingRoot)
            if (retained.refresh() && retained.packageName?.toString() == packageName) {
                val result = retained
                retained = null
                return result
            }
        } catch (_: RuntimeException) {
            // Fall back to the current window list below.
        } finally {
            retained?.recycle()
        }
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
        onComplete: () -> Unit
    ) {
        Handler(Looper.getMainLooper()).postDelayed({
            try {
                if (!isPluginEnabled(context)) return@postDelayed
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
                val send = findViaComposerSendControl(originatingRoot)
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
    private fun findViaComposerSendControl(root: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        // Use the same composer selection as Via injection. The first editable
        // node may be browser chrome (for example, the address bar).
        val composer = findLowestEditableNode(root) ?: return null
        val composerBounds = android.graphics.Rect()
        try {
            composer.getBoundsInScreen(composerBounds)
        } finally {
            composer.recycle()
        }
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
        // Command detection runs on Android's accessibility callback thread.
        // Bound each pass so a long conversation with a huge virtual tree
        // cannot monopolize the same process main thread that draws Shouter.
        var visited = 0
        fun visitBounded(node: AccessibilityNodeInfo) {
            if (visited >= MAX_COMMAND_SCAN_NODES) return
            visited++
            visit(node)
            for (index in 0 until node.childCount) {
                if (visited >= MAX_COMMAND_SCAN_NODES) break
                val child = try { node.getChild(index) } catch (_: RuntimeException) { null } ?: continue
                try { visitBounded(child) } finally { child.recycle() }
            }
        }
        visitBounded(root)
    }

    private companion object {
        const val MAX_NODES = 3000
        const val MAX_COMMAND_SCAN_NODES = 1600
        const val GPT_ANDROID_SEND_INITIAL_DELAY_MS = 350L
        const val GPT_ANDROID_SEND_RETRY_DELAY_MS = 400L
        const val MAX_GPT_ANDROID_SEND_ATTEMPTS = 4
        const val CHROME_SEND_DELAY_MS = 2_000L
        const val CHROME_SEND_RETRY_DELAY_MS = 1_000L
        const val CHROME_SEND_VERIFY_DELAY_MS = 700L
        const val MAX_CHROME_SEND_ATTEMPTS = 3
        const val MAX_ANCESTOR_DEPTH = 4
        val SEND_LABELS = setOf("send", "send message", "send prompt", "submit")
    }
}

/**
 * Serializes delayed browser Send workflows across Chrome and Via Browser.
 * This process-wide queue coordinates the separate profile instances.
 * Each operation keeps its target package and window ID; the next browser
 * is not checked until the current operation has sent or exhausted retries.
 */
private object BrowserSendQueue {
    private data class PendingSend(
        val context: Context,
        val packageName: String,
        val start: ((() -> Unit) -> Unit)
    )

    private val handler = Handler(Looper.getMainLooper())
    private val chromePending = java.util.ArrayDeque<PendingSend>()
    private val viaPending = java.util.ArrayDeque<PendingSend>()
    private var running = false
    private var lastStartedPackage: String? = null

    fun enqueue(
        context: Context,
        packageName: String,
        start: ((() -> Unit) -> Unit)
    ) {
        handler.post {
            val item = PendingSend(context.applicationContext, packageName, start)
            when (packageName) {
                "com.android.chrome" -> chromePending.addLast(item)
                "mark.via.gp" -> viaPending.addLast(item)
                else -> {
                    ShouterDiagnostics.record(context, "FAILURE", "Unsupported browser Send queue target: $packageName")
                    return@post
                }
            }
            if (running) {
                ShouterDiagnostics.record(context, "QUEUE", "$packageName Send queued; browser queues will alternate")
            }
            startNext()
        }
    }

    private fun startNext() {
        if (running) return

        // Alternate between browsers whenever both have pending work. This keeps
        // a burst from one browser from placing the other browser at the back
        // of a long global FIFO queue. Order within each browser remains FIFO.
        val preferredPackage = when (lastStartedPackage) {
            "com.android.chrome" -> "mark.via.gp"
            "mark.via.gp" -> "com.android.chrome"
            else -> null
        }
        val next = when {
            preferredPackage == "com.android.chrome" && chromePending.isNotEmpty() -> chromePending.removeFirst()
            preferredPackage == "mark.via.gp" && viaPending.isNotEmpty() -> viaPending.removeFirst()
            chromePending.isNotEmpty() -> chromePending.removeFirst()
            viaPending.isNotEmpty() -> viaPending.removeFirst()
            else -> null
        } ?: return

        running = true
        lastStartedPackage = next.packageName
        ShouterDiagnostics.record(next.context, "QUEUE", "${next.packageName} Send operation started")

        var completed = false
        val complete = {
            if (!completed) {
                completed = true
                handler.post {
                    ShouterDiagnostics.record(next.context, "QUEUE", "${next.packageName} Send operation finished")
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