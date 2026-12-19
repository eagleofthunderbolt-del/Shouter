package org.hei.shouter.platform

import android.accessibilityservice.AccessibilityService
import android.graphics.Rect
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo

/**
 * Performs one narrowly scoped recovery action in the event's own window when
 * it exposes both the exact context-full notice and its exact New chat button.
 */
internal class ContextWindowFullRecovery(
    private val service: AccessibilityService
) {
    private val clickedNotices = mutableSetOf<Pair<String, Int>>()
    private val lastAttemptAt = mutableMapOf<Pair<String, Int>, Long>()

    /**
     * Checks a separately visible ChatGPT Android window (for example, the other
     * pane in split-screen) without assuming it is the active window. Recovery is
     * attempted only when exactly one visible window belongs to that package.
     */
    fun inspectVisibleAndRecover(packageName: String): VisibleRecovery? {
        val windows = try { service.windows } catch (_: RuntimeException) { return null }
        return try {
            val matchingWindowIds = windows.mapNotNull { window ->
                val root = try { window.root } catch (_: RuntimeException) { null } ?: return@mapNotNull null
                try {
                    if (root.packageName?.toString() == packageName) root.windowId else null
                } finally {
                    runCatching { root.recycle() }
                }
            }.distinct()
            if (matchingWindowIds.size != 1) return null
            val windowId = matchingWindowIds.single()
            val outcome = inspectAndRecover(packageName, windowId)
            if (outcome == Outcome.NEW_CHAT_CLICKED) VisibleRecovery(windowId, outcome) else null
        } catch (_: RuntimeException) {
            null
        } finally {
            windows.forEach { runCatching { it.recycle() } }
        }
    }

    data class VisibleRecovery(val windowId: Int, val outcome: Outcome)

    fun inspectAndRecover(packageName: String?, eventWindowId: Int): Outcome {
        val sourcePackage = packageName?.takeIf { it in ALLOWED_PACKAGES }
            ?: return Outcome.WRONG_PACKAGE
        if (eventWindowId < 0) return Outcome.ROOT_UNAVAILABLE
        var root: AccessibilityNodeInfo? = null
        var noticeNodes: List<AccessibilityNodeInfo> = emptyList()
        var buttonNodes: List<AccessibilityNodeInfo> = emptyList()
        try {
            root = findEventWindowRoot(eventWindowId) ?: return Outcome.ROOT_UNAVAILABLE
            if (root.packageName?.toString() != sourcePackage) return Outcome.WRONG_WINDOW

            // The label is often a non-clickable TextView inside a clickable Button.
            noticeNodes = findExactVisibleNodes(root, NORMALIZED_CONTEXT_FULL)
            val noticeVisible = noticeNodes.isNotEmpty()
            val noticeKey = sourcePackage to eventWindowId
            if (!noticeVisible) {
                clickedNotices.remove(noticeKey)
                lastAttemptAt.remove(noticeKey)
                return Outcome.NOT_VISIBLE
            }
            if (noticeKey in clickedNotices) return Outcome.ALREADY_CLICKED

            buttonNodes = findExactVisibleNodes(root, NORMALIZED_NEW_CHAT)
            val candidates = linkedMapOf<String, AccessibilityNodeInfo>()
            buttonNodes.forEach { labelNode ->
                val clickable = findClickableAncestor(labelNode) ?: return@forEach
                val bounds = Rect()
                clickable.getBoundsInScreen(bounds)
                val identity = "${bounds.left}:${bounds.top}:${bounds.right}:${bounds.bottom}:${clickable.className}"
                if (!candidates.containsKey(identity)) candidates[identity] = clickable else clickable.recycle()
            }
            if (!ContextWindowRecoveryPolicy.canAttempt(sourcePackage, noticeVisible, candidates.size)) {
                candidates.values.forEach { it.recycle() }
                return Outcome.BUTTON_NOT_UNIQUE
            }
            val now = SystemClock.elapsedRealtime()
            val previousAttempt = lastAttemptAt[noticeKey] ?: 0L
            if (previousAttempt != 0L && now - previousAttempt < RETRY_DELAY_MS) {
                candidates.values.forEach { it.recycle() }
                return Outcome.RETRY_DELAY
            }
            lastAttemptAt[noticeKey] = now
            val target = candidates.values.single()
            return try {
                if (target.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
                    clickedNotices += noticeKey
                    Outcome.NEW_CHAT_CLICKED
                } else Outcome.CLICK_REJECTED
            } finally { candidates.values.forEach { it.recycle() } }
        } catch (_: RuntimeException) {
            return Outcome.FAILED
        } finally {
            noticeNodes.forEach { runCatching { it.recycle() } }
            buttonNodes.forEach { runCatching { it.recycle() } }
            root?.let { runCatching { it.recycle() } }
        }
    }

    /** Finds exact visible text/content-description nodes, including Compose descendants. */
    private fun findExactVisibleNodes(root: AccessibilityNodeInfo, expected: String): List<AccessibilityNodeInfo> {
        val matches = mutableListOf<AccessibilityNodeInfo>()
        var visited = 0
        fun walk(node: AccessibilityNodeInfo) {
            if (++visited > MAX_NODES) return
            try {
                if (node.isVisibleToUser && (normalized(node.text) == expected || normalized(node.contentDescription) == expected)) {
                    matches += AccessibilityNodeInfo.obtain(node)
                }
                for (index in 0 until node.childCount) {
                    if (visited >= MAX_NODES) break
                    val child = try { node.getChild(index) } catch (_: RuntimeException) { null } ?: continue
                    try { walk(child) } finally { child.recycle() }
                }
            } catch (_: RuntimeException) { }
        }
        walk(root)
        return matches
    }

    /** Returns the nearest clickable ancestor; caller owns and must recycle it. */
    private fun findClickableAncestor(node: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        var current: AccessibilityNodeInfo? = AccessibilityNodeInfo.obtain(node)
        var depth = 0
        while (current != null && depth <= MAX_ANCESTOR_DEPTH) {
            if (current.isVisibleToUser && current.isEnabled && current.isClickable) return current
            val parent = try { current.parent } catch (_: RuntimeException) { null }
            current.recycle()
            current = parent
            depth++
        }
        current?.recycle()
        return null
    }
    @Suppress("DEPRECATION")
    private fun findEventWindowRoot(eventWindowId: Int): AccessibilityNodeInfo? {
        val windows = service.windows
        try {
            val matchingWindowRoot = windows.firstOrNull { it.id == eventWindowId }?.root
            if (matchingWindowRoot != null) return matchingWindowRoot
            // Some Android builds omit the event window from the interactive-window list.
            // Fall back only when the active root is demonstrably the same window.
            val activeRoot = service.rootInActiveWindow
            if (activeRoot?.windowId == eventWindowId) return activeRoot
            activeRoot?.recycle()
            return null
        } finally {
            windows.forEach { runCatching { it.recycle() } }
        }
    }

    private fun normalized(value: CharSequence?): String =
        value?.toString()?.trim()?.lowercase().orEmpty()

    enum class Outcome {
        WRONG_PACKAGE,
        ROOT_UNAVAILABLE,
        WRONG_WINDOW,
        NOT_VISIBLE,
        ALREADY_CLICKED,
        BUTTON_NOT_UNIQUE,
        RETRY_DELAY,
        NEW_CHAT_CLICKED,
        CLICK_REJECTED,
        FAILED
    }

    private companion object {
        const val CONTEXT_FULL_LABEL = "Context window full"
        const val NEW_CHAT_LABEL = "New chat"
        const val NORMALIZED_CONTEXT_FULL = "context window full"
        const val NORMALIZED_NEW_CHAT = "new chat"
        const val RETRY_DELAY_MS = 1_500L
        const val MAX_NODES = 3000
        const val MAX_ANCESTOR_DEPTH = 8
        val ALLOWED_PACKAGES = setOf("com.openai.chatgpt", "com.android.chrome")
    }
}
