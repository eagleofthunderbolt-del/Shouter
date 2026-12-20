package com.shouter.app

import android.accessibilityservice.AccessibilityService
import android.graphics.Rect
import android.view.accessibility.AccessibilityNodeInfo
import java.util.Locale

/** Opens a fresh ChatGPT conversation when its context-limit notice is visible. */
object ContextWindowRecovery {
    private val handledWindows = mutableSetOf<String>()
    private val lastReportedState = mutableMapOf<String, String>()

    fun checkAndOpenNewChat(
        service: AccessibilityService,
        root: AccessibilityNodeInfo,
        packageName: String,
        windowId: Int,
        onNewChatClicked: () -> Unit
    ): Boolean {
        if (packageName != "com.openai.chatgpt" && packageName != "com.android.chrome" && packageName != "mark.via.gp") return false
        val key = "$packageName:$windowId"
        val reason = findContextLimitMessage(root)
        if (reason == null) {
            handledWindows.remove(key)
            lastReportedState.remove(key)
            return false
        }
        if (key in handledWindows) return true

        reportOnce(service, key, "detected:$reason", "Context-limit message detected ($reason) in $packageName")
        val result = findNewChatControl(root)
        if (result.control == null) {
            reportOnce(
                service,
                key,
                "control:" + result.candidateCount,
                "New Chat control not uniquely identified in $packageName; matching clickable candidates=" + result.candidateCount
            )
            return true
        }

        val clicked = try {
            result.control.performAction(AccessibilityNodeInfo.ACTION_CLICK)
        } catch (_: RuntimeException) {
            false
        } finally {
            result.control.recycle()
        }

        if (clicked) {
            handledWindows.add(key)
            ShouterDiagnostics.record(service, "CONTEXT", "New Chat click accepted in $packageName; recovery timer started")
            onNewChatClicked()
        } else {
            reportOnce(service, key, "click-rejected", "New Chat click was rejected in $packageName; will retry")
        }
        return true
    }

    private fun reportOnce(service: AccessibilityService, key: String, state: String, message: String) {
        if (lastReportedState[key] == state) return
        lastReportedState[key] = state
        ShouterDiagnostics.record(service, "CONTEXT", message)
    }

    /** True only when the new conversation shows ChatGPT's continuation banner. */
    fun isContinuationChat(root: AccessibilityNodeInfo): Boolean {
        var found = false
        walk(root) { node ->
            if (found || !node.isVisibleToUser) return@walk
            val visibleText = listOfNotNull(
                node.text?.toString(),
                node.contentDescription?.toString()
            ).joinToString(" ").lowercase(Locale.ROOT)
            if (visibleText.contains("continued from your past chat")) found = true
        }
        return found
    }

    private fun findContextLimitMessage(root: AccessibilityNodeInfo): String? {
        var reason: String? = null
        walk(root) { node ->
            if (reason != null || !node.isVisibleToUser) return@walk
            val text = listOfNotNull(node.text?.toString(), node.contentDescription?.toString())
                .joinToString(" ").lowercase(Locale.ROOT).replace(Regex("\\s+"), " ").trim()
            reason = when {
                text.contains("this conversation is too long") -> "conversation-too-long"
                text.contains("maximum length") && text.contains("conversation") -> "maximum-conversation-length"
                text.contains("reached the maximum") && text.contains("conversation") -> "maximum-reached"
                text.contains("context window") && (text.contains("full") || text.contains("limit")) -> "context-window-limit"
                text.contains("context length") && (text.contains("maximum") || text.contains("exceed")) -> "context-length-limit"
                text.contains("start a new chat") && (text.contains("continue") || text.contains("conversation") || text.contains("too long")) -> "new-chat-required"
                text.contains("new chat to continue") && (text.contains("maximum") || text.contains("too long")) -> "new-chat-required"
                else -> null
            }
        }
        return reason
    }

    private data class NewChatSearchResult(val control: AccessibilityNodeInfo?, val candidateCount: Int)

    private fun findNewChatControl(root: AccessibilityNodeInfo): NewChatSearchResult {
        val matches = linkedMapOf<String, AccessibilityNodeInfo>()
        walk(root) { node ->
            val labels = listOfNotNull(node.text?.toString(), node.contentDescription?.toString(), node.viewIdResourceName)
                .map { it.trim().lowercase(Locale.ROOT) }
            if (labels.any {
                it.contains("new chat") || it.contains("new conversation") ||
                    it.endsWith("/new_chat") || it.endsWith(":id/new_chat")
            }) {
                var current: AccessibilityNodeInfo? = AccessibilityNodeInfo.obtain(node)
                var depth = 0
                while (current != null && depth <= 8) {
                    if (current.isVisibleToUser && current.isEnabled && current.isClickable) {
                        val bounds = Rect()
                        current.getBoundsInScreen(bounds)
                        val boundsKey = bounds.flattenToString()
                        if (!matches.containsKey(boundsKey)) matches[boundsKey] = AccessibilityNodeInfo.obtain(current)
                        current.recycle()
                        current = null
                    } else {
                        val parent = try { current.parent } catch (_: RuntimeException) { null }
                        current.recycle()
                        current = parent
                    }
                    depth++
                }
                current?.recycle()
            }
        }
        if (matches.size != 1) {
            val count = matches.size
            matches.values.forEach { it.recycle() }
            return NewChatSearchResult(null, count)
        }
        return NewChatSearchResult(matches.values.single(), 1)
    }

    private fun walk(root: AccessibilityNodeInfo, visit: (AccessibilityNodeInfo) -> Unit) {
        visit(root)
        for (index in 0 until root.childCount) {
            val child = try { root.getChild(index) } catch (_: RuntimeException) { null } ?: continue
            try { walk(child, visit) } finally { child.recycle() }
        }
    }
}
