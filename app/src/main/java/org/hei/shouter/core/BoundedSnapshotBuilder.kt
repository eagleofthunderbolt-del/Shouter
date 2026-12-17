package org.hei.shouter.core

/**
 * Bounded, in-memory capture of visible accessibility text.
 *
 * A snapshot that hits either bound is explicitly incomplete and MUST NOT be
 * passed to ShouterCommandParser. The class deliberately has no persistence or
 * transport API.
 */
class BoundedSnapshotBuilder(
    private val maxNodes: Int = DEFAULT_MAX_NODES,
    private val maxCharacters: Int = DEFAULT_MAX_CHARACTERS
) {
    private val text = StringBuilder()
    private var visitedNodes = 0
    private var complete = true
    private var incompleteReason: String? = null

    init {
        require(maxNodes > 0) { "maxNodes must be positive" }
        require(maxCharacters > 0) { "maxCharacters must be positive" }
    }

    /** Returns false when the node budget has been exhausted. */
    fun visitNode(): Boolean {
        if (!complete) return false
        if (visitedNodes >= maxNodes) {
            markIncomplete(NODE_LIMIT)
            return false
        }
        visitedNodes++
        return true
    }

    /** Adds visible text without ever allowing a truncated snapshot to appear complete. */
    fun appendText(value: CharSequence?) {
        if (!complete || value.isNullOrEmpty()) return
        val separatorLength = if (text.isEmpty()) 0 else 1
        val required = separatorLength + value.length
        val remaining = maxCharacters - text.length
        if (required > remaining) {
            markIncomplete(CHARACTER_LIMIT)
            return
        }
        if (separatorLength == 1) text.append('\n')
        text.append(value)
    }

    /** Marks failures such as inaccessible child nodes as incomplete. */
    fun markIncomplete(reason: String) {
        if (complete) {
            complete = false
            incompleteReason = reason
        }
    }

    fun build(): SnapshotCapture = SnapshotCapture(
        text = text.toString(),
        complete = complete,
        incompleteReason = incompleteReason,
        visitedNodes = visitedNodes
    )

    data class SnapshotCapture(
        val text: String,
        val complete: Boolean,
        val incompleteReason: String?,
        val visitedNodes: Int
    )

    companion object {
        const val DEFAULT_MAX_NODES = 500
        const val DEFAULT_MAX_CHARACTERS = 100_000
        const val NODE_LIMIT = "node_limit"
        const val CHARACTER_LIMIT = "character_limit"
    }
}
