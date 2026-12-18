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

            noticeNodes = root.findAccessibilityNodeInfosByText(CONTEXT_FULL_LABEL).orEmpty()
            val noticeVisible = noticeNodes.any { normalized(it.text) == NORMALIZED_CONTEXT_FULL }
            val noticeKey = sourcePackage to eventWindowId
            if (!noticeVisible) {
                clickedNotices.remove(noticeKey)
                lastAttemptAt.remove(noticeKey)
                return Outcome.NOT_VISIBLE
            }
            if (noticeKey in clickedNotices) return Outcome.ALREADY_CLICKED

            buttonNodes = root.findAccessibilityNodeInfosByText(NEW_CHAT_LABEL).orEmpty()
            val candidates = buttonNodes.filter {
                normalized(it.text) == NORMALIZED_NEW_CHAT && it.isClickable
            }.distinctBy {
                val bounds = Rect()
                it.getBoundsInScreen(bounds)
                "${bounds.left}:${bounds.top}:${bounds.right}:${bounds.bottom}:${it.className}"
            }
            if (!ContextWindowRecoveryPolicy.canAttempt(sourcePackage, noticeVisible, candidates.size)) {
                return Outcome.BUTTON_NOT_UNIQUE
            }

            val now = SystemClock.elapsedRealtime()
            val previousAttempt = lastAttemptAt[noticeKey] ?: 0L
            if (previousAttempt != 0L && now - previousAttempt < RETRY_DELAY_MS) {
                return Outcome.RETRY_DELAY
            }
            lastAttemptAt[noticeKey] = now
            return if (candidates.single().performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
                clickedNotices += noticeKey
                Outcome.NEW_CHAT_CLICKED
            } else {
                Outcome.CLICK_REJECTED
            }
        } catch (_: RuntimeException) {
            return Outcome.FAILED
        } finally {
            noticeNodes.forEach { runCatching { it.recycle() } }
            buttonNodes.forEach { runCatching { it.recycle() } }
            root?.let { runCatching { it.recycle() } }
        }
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
        val ALLOWED_PACKAGES = setOf("com.openai.chatgpt", "com.android.chrome")
    }
}
