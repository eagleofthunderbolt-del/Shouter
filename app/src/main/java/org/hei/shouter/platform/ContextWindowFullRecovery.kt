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

    fun inspectAndRecover(packageName: String?, eventWindowId: Int): Outcome {
        if (packageName !in ALLOWED_PACKAGES) return Outcome.WRONG_PACKAGE
        var root: AccessibilityNodeInfo? = null
        var noticeNodes: List<AccessibilityNodeInfo> = emptyList()
        var buttonNodes: List<AccessibilityNodeInfo> = emptyList()
        try {
            root = findEventWindowRoot(eventWindowId) ?: return Outcome.ROOT_UNAVAILABLE
            if (root.packageName?.toString() != packageName) return Outcome.WRONG_WINDOW

            noticeNodes = root.findAccessibilityNodeInfosByText(CONTEXT_FULL_LABEL).orEmpty()
            val noticeVisible = noticeNodes.any { normalized(it.text) == NORMALIZED_CONTEXT_FULL }
            val noticeKey = packageName to eventWindowId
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
            if (!ContextWindowRecoveryPolicy.canAttempt(packageName, noticeVisible, candidates.size)) {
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
        if (eventWindowId >= 0) {
            val windows = service.windows
            try {
                val matchingWindow = windows.singleOrNull { it.id == eventWindowId }
                if (matchingWindow != null) return matchingWindow.root
            } finally {
                windows.forEach { runCatching { it.recycle() } }
            }
        }
        return service.rootInActiveWindow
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
