package org.hei.shouter.platform

import android.view.accessibility.AccessibilityNodeInfo
import org.hei.shouter.core.ConversationNode

/**
 * Read-only, ownership-transferring adapter for an explicitly selected accessibility subtree.
 *
 * This class does not select a window, find ChatGPT views, listen to events, or persist text.
 * The caller must pass only the subtree it has deliberately selected for a capture operation.
 */
internal class AccessibilityConversationNode private constructor(
    private val node: AccessibilityNodeInfo
) : ConversationNode {
    private var released = false

    override val text: CharSequence?
        get() {
            checkNotReleased()
            return node.text
        }

    override val childCount: Int
        get() {
            checkNotReleased()
            return node.childCount
        }

    override fun childAt(index: Int): ConversationNode? {
        checkNotReleased()
        require(index >= 0 && index < node.childCount) { "child index out of bounds" }
        return node.getChild(index)?.let(::AccessibilityConversationNode)
    }

    @Suppress("DEPRECATION")
    override fun release() {
        if (!released) {
            released = true
            node.recycle()
        }
    }

    private fun checkNotReleased() {
        check(!released) { "accessibility node has already been released" }
    }

    companion object {
        /** Ownership of [node] transfers to the returned adapter. */
        fun takeOwnership(node: AccessibilityNodeInfo?): ConversationNode? =
            node?.let(::AccessibilityConversationNode)
    }
}
