package org.hei.shouter.core

/** A single visible ChatGPT message. Each message is parsed independently. */
data class ConversationMessageSnapshot(val position: Int, val text: String)

object ConversationMessageSnapshots {
    fun fromDirectChildTextFragments(children: List<List<String>>): List<ConversationMessageSnapshot> =
        children.mapIndexedNotNull { index, fragments ->
            fragments.map(String::trim).filter(String::isNotEmpty).joinToString("\n")
                .takeIf(String::isNotBlank)?.let { ConversationMessageSnapshot(index, it) }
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
        return if (listOf("conversation", "thread", "chat_history", "message_list").any(id::contains)) 1 else 0
    }

    private fun String.containsAny(vararg values: String): Boolean = values.any { lowercase().contains(it) }
}
