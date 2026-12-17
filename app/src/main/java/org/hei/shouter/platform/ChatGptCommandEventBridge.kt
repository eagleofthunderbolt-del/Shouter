package org.hei.shouter.platform

import org.hei.shouter.core.CommandParseResult
import org.hei.shouter.core.ShouterCommandParser

/**
 * Minimal text-only ingress for one Android accessibility text-change event.
 *
 * It never opens a window, obtains a node, walks a hierarchy, or combines separate events.
 * A single bounded event text value is passed directly to the shared command parser.
 */
internal class ChatGptCommandEventBridge(
    private val parser: ShouterCommandParser,
    private val expectedPackage: String,
    private val expectedEventType: Int,
    private val maxTextCharacters: Int = DEFAULT_MAX_TEXT_CHARACTERS
) {
    init {
        require(expectedPackage.isNotBlank())
        require(maxTextCharacters > 0)
    }

    fun recognize(
        packageName: String?,
        eventType: Int,
        eventText: List<CharSequence>,
        masterEnabled: Boolean,
        disclosureAccepted: Boolean
    ): CommandParseResult? {
        if (!masterEnabled || !disclosureAccepted) return null
        if (packageName != expectedPackage || eventType != expectedEventType) return null
        if (eventText.size != 1) return null

        val text = eventText[0]
        if (text.length > maxTextCharacters) return null

        // Materialize only after the length bound; the resulting snapshot is transient.
        return parser.parse(text.toString())
    }

    companion object {
        const val DEFAULT_MAX_TEXT_CHARACTERS = 100_000
    }
}
