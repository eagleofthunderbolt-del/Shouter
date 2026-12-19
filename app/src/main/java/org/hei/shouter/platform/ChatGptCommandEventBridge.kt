package org.hei.shouter.platform

import org.hei.shouter.core.CommandParseResult
import org.hei.shouter.core.ShouterCommandParser
import org.hei.shouter.core.CommandEnvelope
import org.hei.shouter.core.CommandOrigin
import org.hei.shouter.core.TerminalDisposition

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
        disclosureAccepted: Boolean,
        responseCompletion: TerminalDisposition,
        terminalFinality: TerminalDisposition
    ): CommandParseResult? {
        if (!masterEnabled || !disclosureAccepted) return null
        if (responseCompletion != TerminalDisposition.CONFIRMED ||
            terminalFinality != TerminalDisposition.CONFIRMED
        ) return null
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

    /**
     * Parses one eligible event and preserves Android's reported package as structured origin.
     * The package is an event attribution supplied by Android, not cryptographic proof of authorship.
     */
    fun recognizeEnvelope(
        packageName: String?,
        eventType: Int,
        contentChangeTypes: Int,
        sourceText: CharSequence?,
        masterEnabled: Boolean,
        disclosureAccepted: Boolean,
        observedAtMillis: Long,
        responseCompletion: TerminalDisposition,
        terminalFinality: TerminalDisposition
    ): CommandEnvelope? {
        val origin = CommandOrigin.fromPackageName(packageName) ?: return null
        val parsed = recognize(packageName, eventType, contentChangeTypes, sourceText, masterEnabled, disclosureAccepted, responseCompletion, terminalFinality)
            ?: return null
        return CommandEnvelope(parsed, origin, observedAtMillis, eventType)
    }

    companion object {
        const val DEFAULT_MAX_TEXT_CHARACTERS = 100_000
    }
}
