package org.hei.shouter.platform

import org.hei.shouter.core.CommandParseResult
import org.hei.shouter.core.ShouterCommandParser

/**
 * Minimal text-only ingress for one changed accessibility node.
 *
 * The caller supplies only the source node's text from a text-change event.
 * This class never obtains nodes, opens windows, walks a hierarchy, or combines events.
 */
internal class ChatGptCommandEventBridge(
    private val parser: ShouterCommandParser,
    private val expectedPackages: Set<String>,
    private val expectedEventType: Int,
    private val requiredContentChangeType: Int,
    private val additionalExpectedEventType: Int? = null,
    private val maxTextCharacters: Int = DEFAULT_MAX_TEXT_CHARACTERS
) {
    init {
        require(expectedPackages.isNotEmpty() && expectedPackages.all { it.isNotBlank() })
        require(maxTextCharacters > 0)
    }

    fun recognize(
        packageName: String?,
        eventType: Int,
        contentChangeTypes: Int,
        sourceText: CharSequence?,
        masterEnabled: Boolean,
        disclosureAccepted: Boolean
    ): CommandParseResult? {
        if (!masterEnabled || !disclosureAccepted) return null
        if (packageName !in expectedPackages) return null
        if (eventType != expectedEventType && eventType != additionalExpectedEventType) return null
        if (eventType == expectedEventType && requiredContentChangeType != 0 &&
            contentChangeTypes and requiredContentChangeType == 0
        ) return null
        val text = sourceText ?: return null
        if (text.length > maxTextCharacters) return null

        // Materialize only after the length bound; the resulting snapshot is transient.
        return parser.parse(text.toString())
    }

    companion object {
        const val DEFAULT_MAX_TEXT_CHARACTERS = 100_000
    }
}
