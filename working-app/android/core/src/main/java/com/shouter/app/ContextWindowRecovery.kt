package com.shouter.app

import android.accessibilityservice.AccessibilityService
import android.graphics.Rect
import android.view.accessibility.AccessibilityNodeInfo
import java.util.Locale

/** Opens a fresh ChatGPT conversation when its context-limit notice is visible. */
object ContextWindowRecovery {
    private val handledWindows = mutableSetOf<String>()
    private val lastReportedState = mutableMapOf<String, String>()

    /**
     * Drop state only after the owning accessibility window is absent from a
     * complete service window snapshot. A temporarily unavailable root does not
     * remove its ID from that snapshot, so recovery de-duplication survives reloads.
     */
    fun pruneInactiveWindows(activeWindowIds: Set<Int>) {
        // An empty snapshot can occur during service/window transitions. Keep the
        // de-duplication fence until a non-empty snapshot confirms surviving windows.
        if (activeWindowIds.isEmpty()) return
        pruneInactiveContextWindowKeys(handledWindows, activeWindowIds)
        pruneInactiveContextWindowKeys(lastReportedState.keys, activeWindowIds)
    }

    fun checkAndOpenNewChat(
        service: AccessibilityService,
        root: AccessibilityNodeInfo,
        packageName: String,
        windowId: Int,
        onNewChatClicked: () -> Unit
    ): Boolean {
        if (packageName != "com.openai.chatgpt" && packageName != "com.android.chrome" && packageName != "mark.via.gp") return false
        val key = "$packageName:$windowId"
        val notice = findContextLimitMessage(root)
        if (notice == null) {
            handledWindows.remove(key)
            lastReportedState.remove(key)
            return false
        }
        if (key in handledWindows) return true

        reportOnce(service, key, "detected:${notice.reason}", "Context-limit message detected (${notice.reason}) in $packageName")
        val result = findNewChatControl(root, notice.bounds)
        if (result.control == null) {
            reportOnce(
                service,
                key,
                "control:" + result.candidateCount,
                "New Chat control not uniquely identified in $packageName; matching clickable candidates=" + result.candidateCount
            )
            return true
        }

        ShouterDiagnostics.record(
            service,
            "CONTEXT",
            "New Chat candidate selected in $packageName; candidates=${result.candidateCount}; ${result.selectionDetails}"
        )
        val clicked = try {
            result.control.performAction(AccessibilityNodeInfo.ACTION_CLICK)
        } catch (_: RuntimeException) {
            false
        } finally {
            result.control.recycle()
        }

        if (clicked) {
            handledWindows.add(key)
            ShouterDiagnostics.record(service, "CONTEXT", "New Chat accessibility click action accepted in $packageName; awaiting visible confirmation")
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

    /** Used by delayed browser Send checks to avoid clicking controls on a context-limit screen. */
    fun isContextLimitMessageVisible(root: AccessibilityNodeInfo): Boolean =
        findContextLimitMessage(root) != null

    /**
     * The browser may expose the continuation banner as several adjacent
     * accessibility nodes rather than one node containing the whole sentence.
     * Join visible labels before matching so a split banner is still detected.
     */
    fun isContinuationChat(root: AccessibilityNodeInfo, allowShortBanner: Boolean = false): Boolean {
        val visibleText = mutableListOf<String>()
        walk(root) { node ->
            if (!node.isVisibleToUser) return@walk
            listOfNotNull(node.text?.toString(), node.contentDescription?.toString())
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .forEach(visibleText::add)
        }
        val normalized = visibleText.joinToString(" ")
            .lowercase(Locale.ROOT)
            .replace(Regex("\\s+"), " ")
        return if (allowShortBanner) {
            normalized.contains("continued from")
        } else {
            normalized.contains("continued from your past chat")
        }
    }

    /** Short diagnostic snapshot of visible labels related to continuation. */
    fun continuationTextDiagnostics(root: AccessibilityNodeInfo): String {
        val fragments = mutableListOf<String>()
        walk(root) { node ->
            if (!node.isVisibleToUser) return@walk
            listOfNotNull(node.text?.toString(), node.contentDescription?.toString())
                .map { it.trim() }
                .filter {
                    it.isNotEmpty() && Regex("continued|continuation|past chat|continue from", RegexOption.IGNORE_CASE).containsMatchIn(it)
                }
                .forEach(fragments::add)
        }
        return fragments.distinct().joinToString(" | ").take(300).ifEmpty { "no continuation-related accessibility text exposed" }
    }

    private data class ContextLimitNotice(val reason: String, val bounds: Rect)

    private fun findContextLimitMessage(root: AccessibilityNodeInfo): ContextLimitNotice? {
        var notice: ContextLimitNotice? = null
        walk(root) { node ->
            if (notice != null || !node.isVisibleToUser) return@walk
            val text = listOfNotNull(node.text?.toString(), node.contentDescription?.toString())
                .joinToString(" ").lowercase(Locale.ROOT).replace(Regex("\\s+"), " ").trim()
            val reason = when {
                text.contains("this conversation is too long") -> "conversation-too-long"
                text.contains("maximum length") && text.contains("conversation") -> "maximum-conversation-length"
                text.contains("reached the maximum") && text.contains("conversation") -> "maximum-reached"
                text.contains("context window") && (text.contains("full") || text.contains("limit")) -> "context-window-limit"
                text.contains("context length") && (text.contains("maximum") || text.contains("exceed")) -> "context-length-limit"
                text.contains("start a new chat") && (text.contains("continue") || text.contains("conversation") || text.contains("too long")) -> "new-chat-required"
                text.contains("new chat to continue") && (text.contains("maximum") || text.contains("too long")) -> "new-chat-required"
                else -> null
            }
            if (reason != null) {
                val bounds = Rect()
                node.getBoundsInScreen(bounds)
                notice = ContextLimitNotice(reason, bounds)
            }
        }
        return notice
    }

    private data class NewChatSearchResult(
        val control: AccessibilityNodeInfo?,
        val candidateCount: Int,
        val selectionDetails: String = "no candidate selected"
    )

    private data class NewChatCandidate(
        val node: AccessibilityNodeInfo,
        val distanceFromNotice: Long,
        val matchedLabel: String,
        val matchedResourceId: String
    )

    private fun nodeDetails(node: AccessibilityNodeInfo): String {
        val bounds = Rect()
        node.getBoundsInScreen(bounds)
        return "text=${node.text}; description=${node.contentDescription}; resourceId=${node.viewIdResourceName}; class=${node.className}; bounds=${bounds.flattenToString()}; clickable=${node.isClickable}; enabled=${node.isEnabled}; visible=${node.isVisibleToUser}"
    }

    /**
     * Browsers can expose several "New chat" controls at once (for example,
     * a navigation control and an action inside the context-limit message).
     * Resolve each label to its nearest clickable ancestor, then prefer the
     * control physically closest to the visible context-limit notice.
     */
    private fun findNewChatControl(
        root: AccessibilityNodeInfo,
        noticeBounds: Rect
    ): NewChatSearchResult {
        val ownedCandidates = mutableListOf<AccessibilityNodeInfo>()
        return withOwnedAccessibilityCandidates(ownedCandidates, ::recycleQuietly) { transfer ->
            val matches = linkedMapOf<String, NewChatCandidate>()
            walk(root) { node ->
                val textLabels = listOfNotNull(node.text?.toString(), node.contentDescription?.toString())
                    .map { it.trim().lowercase(Locale.ROOT).replace(Regex("\\s+"), " ") }
                val resourceId = node.viewIdResourceName.orEmpty().lowercase(Locale.ROOT)
                // Do not match the context-limit paragraph, which contains the words
                // "start a new chat". Only an exact button label or explicit ID qualifies.
                val matchedLabel = textLabels.firstOrNull {
                    it == "new chat" || it == "new conversation"
                } ?: when {
                    resourceId.substringAfterLast('/') == "new_chat" -> "resourceId:new_chat"
                    resourceId.substringAfterLast('/') == "new_conversation" -> "resourceId:new_conversation"
                    else -> null
                }
                if (matchedLabel != null) {
                    var current: AccessibilityNodeInfo? = AccessibilityNodeInfo.obtain(node)
                    var depth = 0
                    while (current != null && depth <= 8) {
                        val currentNode = current
                        var parent: AccessibilityNodeInfo? = null
                        var stopAtClickable = false
                        try {
                            if (currentNode.isVisibleToUser && currentNode.isEnabled && currentNode.isClickable) {
                                val bounds = Rect()
                                currentNode.getBoundsInScreen(bounds)
                                // A clickable ancestor containing the notice text is the
                                // surrounding context card, not the compact New Chat button.
                                val wrapsNotice = !noticeBounds.isEmpty &&
                                    bounds.contains(noticeBounds.centerX(), noticeBounds.centerY())
                                if (!bounds.isEmpty && !wrapsNotice) {
                                    val boundsKey = bounds.flattenToString()
                                    if (!matches.containsKey(boundsKey)) {
                                        val dx = maxOf(0, maxOf(noticeBounds.left - bounds.right, bounds.left - noticeBounds.right))
                                        val dy = maxOf(0, maxOf(noticeBounds.top - bounds.bottom, bounds.top - noticeBounds.bottom))
                                        val distance = dx.toLong() * dx + dy.toLong() * dy
                                        val ownedNode = AccessibilityNodeInfo.obtain(currentNode)
                                        ownedCandidates.add(ownedNode)
                                        matches[boundsKey] = NewChatCandidate(
                                            ownedNode,
                                            distance,
                                            matchedLabel,
                                            resourceId
                                        )
                                    }
                                }
                                stopAtClickable = true
                            } else {
                                parent = try { currentNode.parent } catch (_: RuntimeException) { null }
                            }
                        } finally {
                            recycleQuietly(currentNode)
                        }

                        if (stopAtClickable) {
                            current = null
                            break
                        }
                        current = parent
                        depth++
                    }
                    current?.let(::recycleQuietly)
                }
            }

            if (matches.isEmpty()) return@withOwnedAccessibilityCandidates NewChatSearchResult(null, 0)
            if (noticeBounds.isEmpty) {
                if (matches.size != 1) {
                    return@withOwnedAccessibilityCandidates NewChatSearchResult(null, matches.size)
                }
                val best = matches.values.single()
                val details = "matchedLabel=${best.matchedLabel}; matchedResourceId=${best.matchedResourceId}; clickableAncestor={${nodeDetails(best.node)}}; distanceFromNotice=${best.distanceFromNotice}; noticeBounds=${noticeBounds.flattenToString()}"
                val result = NewChatSearchResult(best.node, 1, details)
                transfer(best.node)
                return@withOwnedAccessibilityCandidates result
            }

            val ranked = matches.values.sortedBy { it.distanceFromNotice }
            val best = ranked.first()
            val secondDistance = ranked.getOrNull(1)?.distanceFromNotice
            if (secondDistance != null && best.distanceFromNotice == secondDistance) {
                return@withOwnedAccessibilityCandidates NewChatSearchResult(null, matches.size)
            }

            val details = "matchedLabel=${best.matchedLabel}; matchedResourceId=${best.matchedResourceId}; clickableAncestor={${nodeDetails(best.node)}}; distanceFromNotice=${best.distanceFromNotice}; noticeBounds=${noticeBounds.flattenToString()}"
            val result = NewChatSearchResult(best.node, matches.size, details)
            transfer(best.node)
            result
        }
    }

    private fun recycleQuietly(node: AccessibilityNodeInfo) {
        try { node.recycle() } catch (_: RuntimeException) { }
    }

    private fun walk(root: AccessibilityNodeInfo, visit: (AccessibilityNodeInfo) -> Unit) {
        visit(root)
        for (index in 0 until root.childCount) {
            val child = try { root.getChild(index) } catch (_: RuntimeException) { null } ?: continue
            try { walk(child, visit) } finally { child.recycle() }
        }
    }
}

/** Keeps recovery state only for window IDs present in the current service snapshot. */
internal fun pruneInactiveContextWindowKeys(
    keys: MutableCollection<String>,
    activeWindowIds: Set<Int>
) {
    keys.removeAll { key ->
        val windowId = key.substringAfterLast(':').toIntOrNull()
        windowId == null || windowId !in activeWindowIds
    }
}
