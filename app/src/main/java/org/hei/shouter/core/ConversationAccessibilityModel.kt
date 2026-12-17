package org.hei.shouter.core

/** A single visible ChatGPT message. Each message is parsed independently. */
data class ConversationMessageSnapshot(val position: Int, val text: String)

object ConversationMessageSnapshots {
    fun fromDirectChildTextFragments(children: List<List<String>>): List<ConversationMessageSnapshot> =
        children.mapIndexedNotNull { index, fragments ->
            fragments.map { it.trim() }.filter { it.isNotEmpty() }.joinToString("\n")
                .takeIf { it.isNotBlank() }?.let { ConversationMessageSnapshot(index, it) }
        }
}

/** Metadata used to select the actual conversation viewport rather than an arbitrary scrollable. */
data class ConversationViewportCandidate(
    val viewId: String?,
    val depth: Int,
    val scrollable: Boolean,
    val visibleMessageCount: Int
)

object ConversationViewportSelector {
    fun select(candidates: List<ConversationViewportCandidate>): ConversationViewportCandidate? =
        candidates.asSequence()
            .filter { it.scrollable && !it.viewId.orEmpty().containsAny("composer", "input", "editor") }
            .maxWithOrNull(
                compareBy<ConversationViewportCandidate> { semanticScore(it.viewId) }
                    .thenBy { it.visibleMessageCount }
                    .thenBy { it.depth }
            )

    private fun semanticScore(viewId: String?): Int {
        val id = viewId.orEmpty().lowercase()
        return if (listOf("conversation", "thread", "chat_history", "message_list").any { id.contains(it) }) 1 else 0
    }

    private fun String.containsAny(vararg values: String): Boolean = values.any { lowercase().contains(it) }
}

/** Detects appended messages and edits to the current tail without replaying older scrolled-in messages. */
object ConversationMessageDelta {
    fun newOrUpdatedTail(previous: List<String>, current: List<String>): List<String> {
        if (current.isEmpty() || current.size < previous.size) return emptyList()
        var commonPrefix = 0
        while (commonPrefix < previous.size && commonPrefix < current.size &&
            previous[commonPrefix] == current[commonPrefix]
        ) {
            commonPrefix++
        }
        if (commonPrefix == current.size && current.size <= previous.size) return emptyList()
        return when {
            commonPrefix == previous.size -> current.drop(previous.size)
            previous.isNotEmpty() && commonPrefix == previous.size - 1 && current.size == previous.size ->
                listOf(current.last())
            else -> emptyList()
        }
    }
}
