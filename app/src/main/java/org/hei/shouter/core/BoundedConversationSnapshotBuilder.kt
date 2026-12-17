package org.hei.shouter.core

/**
 * Minimal read-only tree contract implemented by a platform adapter.
 *
 * The adapter must expose only the subtree selected for conversation capture.
 * Implementations must not retain nodes after capture or persist their text.
 * Ownership of the root passed to [BoundedConversationSnapshotBuilder.capture]
 * transfers to the builder. Each child returned by [childAt] also transfers
 * to the builder, which calls [release] exactly once for every acquired node.
 */
interface ConversationNode {
    val text: CharSequence?
    val childCount: Int
    fun childAt(index: Int): ConversationNode?

    /** Release platform resources held by this node. Pure in-memory nodes may do nothing. */
    fun release() = Unit
}

/**
 * Builds a bounded, transient conversation snapshot.
 *
 * No partial text is ever returned as Complete. Any cap hit while more content
 * remains, null child, stale-node exception, or unreadable property makes the
 * entire capture Incomplete so the command parser cannot see a truncated view.
 *
 * Every acquired node is released, including nodes left on the traversal stack
 * when capture exits early. A platform adapter must transfer child ownership.
 */
class BoundedConversationSnapshotBuilder(
    private val maxNodes: Int = DEFAULT_MAX_NODES,
    private val maxTextCharacters: Int = DEFAULT_MAX_TEXT_CHARACTERS,
    private val maxDepth: Int = DEFAULT_MAX_DEPTH
) {
    init {
        require(maxNodes > 0) { "maxNodes must be positive" }
        require(maxTextCharacters > 0) { "maxTextCharacters must be positive" }
        require(maxDepth >= 0) { "maxDepth cannot be negative" }
    }

    private data class Frame(
        val node: ConversationNode,
        val depth: Int,
        var nextChildIndex: Int = 0,
        var initialized: Boolean = false,
        var childCount: Int = 0
    )

    fun capture(root: ConversationNode?): ConversationCaptureResult {
        if (root == null) return ConversationCaptureResult.Unavailable

        val output = StringBuilder()
        val stack = ArrayDeque<Frame>()
        stack.addLast(Frame(root, depth = 0))
        var visitedNodes = 0

        try {
            while (stack.isNotEmpty()) {
                val frame = stack.last()

                if (!frame.initialized) {
                    if (visitedNodes >= maxNodes) {
                        return incomplete("node limit reached")
                    }
                    visitedNodes++

                    val text = frame.node.text
                    if (text != null && text.isNotEmpty()) {
                        // Reject oversized sequences before scanning or materializing them.
                        if (text.length > maxTextCharacters - output.length) {
                            return incomplete("text character limit reached")
                        }
                        if (!text.isBlank()) {
                            val separatorLength = if (output.isEmpty()) 0 else 1
                            if (text.length > maxTextCharacters - output.length - separatorLength) {
                                return incomplete("text character limit reached")
                            }
                            if (separatorLength == 1) output.append('\\n')
                            output.append(text)
                        }
                    }

                    frame.childCount = frame.node.childCount
                    if (frame.childCount < 0) {
                        return incomplete("node reported an invalid child count")
                    }
                    frame.initialized = true
                }

                if (frame.nextChildIndex >= frame.childCount) {
                    stack.removeLast()
                    frame.node.release()
                    continue
                }

                if (visitedNodes >= maxNodes) {
                    return incomplete("node limit reached while children remained")
                }

                val childIndex = frame.nextChildIndex++
                val childDepth = frame.depth + 1
                if (childDepth > maxDepth) {
                    return incomplete("maximum tree depth reached while children remained")
                }

                val child = frame.node.childAt(childIndex)
                    ?: return incomplete("tree changed or child became unavailable during capture")
                stack.addLast(Frame(child, childDepth))
            }
        } catch (_: RuntimeException) {
            return incomplete("tree became stale or a node could not be read")
        } finally {
            // Best-effort cleanup must not mask the capture result or another release failure.
            while (stack.isNotEmpty()) {
                runCatching { stack.removeLast().node.release() }
            }
        }

        return ConversationCaptureResult.Complete(output.toString())
    }

    private fun incomplete(reason: String) = ConversationCaptureResult.Incomplete(reason)

    companion object {
        const val DEFAULT_MAX_NODES = 2_000
        const val DEFAULT_MAX_TEXT_CHARACTERS = 100_000
        const val DEFAULT_MAX_DEPTH = 64
    }
}
