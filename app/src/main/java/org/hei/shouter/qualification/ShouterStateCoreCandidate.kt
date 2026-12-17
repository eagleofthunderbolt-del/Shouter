package org.hei.shouter.qualification

/**
 * Qualification-only model of the 2026-12-17 Owner contract.
 *
 * This file is deliberately not wired to Android, Chrome, notifications, or a composer.
 * It contains no platform side effects and accepts text snapshots without any
 * response-completion or generation-finality signal.
 */
enum class ShouterCommandKind {
    NOTIFY_BUT_CONTINUE,
    NOTIFY_OWNER,
    IM_DEACTIVATING
}

data class ParsedShouterCommand(
    val kind: ShouterCommandKind,
    val notificationText: String? = null
)

sealed interface ShouterParseResult {
    data class Command(val value: ParsedShouterCommand) : ShouterParseResult
    data object NoCommand : ShouterParseResult
    data class Rejected(val reason: String) : ShouterParseResult
}

/**
 * Parses one Shouter command occupying a complete line anywhere in the
 * conversation-content snapshot. Other conversation text may precede or
 * follow that line. The mandatory command introducer is `> //Shouter-` at
 * column zero. A plain `//Shouter-` line is not a command. Ordinary quoted
 * blockquote content (including lazy continuation lines) and fenced code
 * blocks are ignored. The literal // directly precedes the command name.
 *
 * Notification payload is the exact text inside the outer parenthesized pair.
 * No generation-finality or response-completion prerequisite is part of this
 * parser contract.
 */
object ShouterCommandParserCandidate {
    private const val CONTINUE = "//Shouter-NotifyButContinue"
    private const val OWNER = "//Shouter-NotifyOwner"
    private const val DEACTIVATING = "//Shouter-ImDeactivating"

    fun parse(snapshot: String): ShouterParseResult {
        if (snapshot.isEmpty()) return ShouterParseResult.NoCommand
        val commandLines = activeCommandLines(snapshot)

        if (commandLines.isEmpty()) return ShouterParseResult.NoCommand
        if (commandLines.size > 1) {
            return ShouterParseResult.Rejected("Only one Shouter command line is allowed per message")
        }

        val commandLine = commandLines.single()
        return when {
            commandLine == DEACTIVATING ->
                ShouterParseResult.Command(ParsedShouterCommand(ShouterCommandKind.IM_DEACTIVATING))
            commandLine.startsWith("$CONTINUE ") ->
                parseNotification(commandLine, CONTINUE, ShouterCommandKind.NOTIFY_BUT_CONTINUE)
            commandLine.startsWith("$OWNER ") ->
                parseNotification(commandLine, OWNER, ShouterCommandKind.NOTIFY_OWNER)
            commandLine == CONTINUE || commandLine == OWNER ->
                ShouterParseResult.Rejected("Notification command requires a parenthesized payload")
            else -> ShouterParseResult.Rejected("Unknown or malformed Shouter command")
        }
    }

    private fun activeCommandLines(snapshot: String): List<String> {
        val commands = mutableListOf<String>()
        var fenceCharacter: Char? = null
        var fenceLength = 0
        var blockquoteParagraphActive = false

        val openingFence = Regex("^ {0,3}(`{3,}|~{3,})(.*)$")
        val closingFence = Regex("^ {0,3}(`{3,}|~{3,})[ \\t]*$")

        for (rawLine in snapshot.split('\n')) {
            val line = rawLine.removeSuffix("\r")

            if (fenceCharacter != null) {
                // A closing fence may contain only the matching marker (at
                // least as long as the opener) and optional trailing whitespace.
                // A fence-like line with an info string is still code content.
                val closingMatch = closingFence.matchEntire(line)
                if (closingMatch != null) {
                    val marker = closingMatch.groupValues[1]
                    if (marker.first() == fenceCharacter && marker.length >= fenceLength) {
                        fenceCharacter = null
                        fenceLength = 0
                    }
                }
                continue
            }

            val openingMatch = openingFence.matchEntire(line)
            if (openingMatch != null) {
                val marker = openingMatch.groupValues[1]
                val infoString = openingMatch.groupValues[2]
                // CommonMark forbids backticks in the info string of a
                // backtick fence opener. Tilde-fence info strings are unrestricted.
                if (marker.first() != '`' || '`' !in infoString) {
                    // A top-level fenced block interrupts the preceding
                    // blockquote paragraph; a later reserved command is fresh content.
                    blockquoteParagraphActive = false
                    fenceCharacter = marker.first()
                    fenceLength = marker.length
                }
                continue
            }

            // Other top-level block constructs also interrupt lazy continuation.
            // Do not reset on arbitrary prose: true lazy continuation stays quoted.
            if (isTopLevelBlockBoundary(line)) {
                blockquoteParagraphActive = false
            }

            // The reserved `> //Shouter-...` form is active only as a
            // standalone command paragraph. A matching line inside an
            // already-open ordinary blockquote paragraph is still quoted
            // content and must not escape that paragraph's exclusion.
            if (line.startsWith("> //Shouter-")) {
                if (!blockquoteParagraphActive) {
                    // Reserved command lines are independent active lines. Do
                    // not turn one into an ordinary quoted paragraph, or the
                    // next consecutive reserved line would be swallowed.
                    commands += line.removePrefix("> ")
                }
                continue
            }

            // Ordinary blockquote paragraphs may have unmarked CommonMark
            // lazy-continuation lines. Keep excluding those until a blank line
            // ends the paragraph; an explicit `> //` command remains reserved.
            if (line.startsWith(">")) {
                blockquoteParagraphActive = true
                continue
            }
            if (line.isBlank()) {
                blockquoteParagraphActive = false
                continue
            }
            if (blockquoteParagraphActive) continue
        }
        return commands
    }

    private fun isTopLevelBlockBoundary(line: String): Boolean {
        val heading = Regex("^ {0,3}#{1,6}(?:[ \\t]+.*)?$")
        val thematicBreak = Regex("^ {0,3}(?:(?:\\*[ \\t]*){3,}|(?:-[ \\t]*){3,}|(?:_[ \\t]*){3,})$")
        val unorderedListItem = Regex("^ {0,3}[-+*](?:[ \\t]+.*)?$")
        val orderedListItem = Regex("^ {0,3}[0-9]{1,9}[.)](?:[ \\t]+.*)?$")
        return heading.matches(line) || thematicBreak.matches(line) ||
            unorderedListItem.matches(line) || orderedListItem.matches(line)
    }

    private fun parseNotification(
        line: String,
        token: String,
        kind: ShouterCommandKind
    ): ShouterParseResult {
        val suffix = line.removePrefix(token)
        if (!suffix.startsWith(" (") || !suffix.endsWith(")")) {
            return ShouterParseResult.Rejected("Notification payload must be parenthesized")
        }
        val payload = suffix.substring(2, suffix.length - 1)
        if (payload.isBlank()) return ShouterParseResult.Rejected("Notification payload must not be blank")

        // The outermost pair belongs to the command syntax. Inner parentheses
        // are payload text and must balance without closing the outer pair early.
        var depth = 0
        for (character in payload) {
            when (character) {
                '(' -> depth++
                ')' -> {
                    depth--
                    if (depth < 0) {
                        return ShouterParseResult.Rejected("Notification payload has an unmatched closing parenthesis")
                    }
                }
            }
        }
        if (depth != 0) {
            return ShouterParseResult.Rejected("Notification payload has an unmatched opening parenthesis")
        }

        return ShouterParseResult.Command(ParsedShouterCommand(kind, payload))
    }
}

data class ShouterRuntimeState(
    val masterEnabled: Boolean = false,
    val autoFollowEnabled: Boolean
) {
    val autoFollowActive: Boolean get() = masterEnabled && autoFollowEnabled
}


/** Legacy pause preference states accepted by the one-time master-state migration. */
enum class LegacyPauseState {
    ABSENT,
    PAUSED,
    ACTIVE,
    CLEARED_OR_RESUMED,
    CORRUPT_OR_UNREADABLE
}

data class MasterStateMigrationResult(
    val masterEnabled: Boolean,
    val completed: Boolean,
    val wroteAndVerified: Boolean
)

/**
 * Pure migration decision plus an injected persist-and-verify boundary.
 * Existing new-format state wins, making repeated migration calls idempotent.
 */
object ShouterMasterStateMigrationCandidate {
    fun migrate(
        legacy: LegacyPauseState,
        existingMasterState: Boolean?,
        persistAndVerify: (Boolean) -> Boolean
    ): MasterStateMigrationResult {
        if (existingMasterState != null) {
            return MasterStateMigrationResult(existingMasterState, completed = true, wroteAndVerified = false)
        }

        val migratedMaster = when (legacy) {
            LegacyPauseState.ABSENT,
            LegacyPauseState.PAUSED,
            LegacyPauseState.CORRUPT_OR_UNREADABLE -> false
            LegacyPauseState.ACTIVE,
            LegacyPauseState.CLEARED_OR_RESUMED -> true
        }
        val verified = persistAndVerify(migratedMaster)
        return MasterStateMigrationResult(
            masterEnabled = if (verified) migratedMaster else false,
            completed = verified,
            wroteAndVerified = verified
        )
    }
}

sealed interface ShouterEffect {
    data class NotifyOwner(val text: String) : ShouterEffect
    data class InsertComposerText(val text: String) : ShouterEffect
    data object FollowNewConversationContent : ShouterEffect
    data object FollowComposerAfterInsertion : ShouterEffect
    data class MasterStateChanged(val enabled: Boolean) : ShouterEffect
}

data class ShouterTransition(
    val state: ShouterRuntimeState,
    val effects: List<ShouterEffect>,
    val suppressedBecauseMasterOff: Boolean = false
)

/** Pure state transition model. Callers perform effects in returned list order. */
object ShouterStateMachineCandidate {
    const val IM_DEACTIVATING_TEXT = "Wake up and read"

    fun setMaster(state: ShouterRuntimeState, enabled: Boolean): ShouterTransition =
        ShouterTransition(
            state = state.copy(masterEnabled = enabled),
            effects = if (state.masterEnabled == enabled) emptyList()
                else listOf(ShouterEffect.MasterStateChanged(enabled))
        )

    fun setAutoFollow(state: ShouterRuntimeState, enabled: Boolean): ShouterTransition =
        ShouterTransition(state.copy(autoFollowEnabled = enabled), emptyList())

    fun onNewConversationContent(state: ShouterRuntimeState): ShouterTransition =
        if (state.autoFollowActive) ShouterTransition(state, listOf(ShouterEffect.FollowNewConversationContent))
        else ShouterTransition(state, emptyList())

    fun execute(state: ShouterRuntimeState, command: ParsedShouterCommand): ShouterTransition {
        if (!state.masterEnabled) return ShouterTransition(state, emptyList(), suppressedBecauseMasterOff = true)

        return when (command.kind) {
            ShouterCommandKind.NOTIFY_BUT_CONTINUE -> ShouterTransition(
                state,
                listOf(ShouterEffect.NotifyOwner(requireNotNull(command.notificationText)))
            )
            ShouterCommandKind.NOTIFY_OWNER -> ShouterTransition(
                state = state.copy(masterEnabled = false),
                effects = listOf(
                    ShouterEffect.NotifyOwner(requireNotNull(command.notificationText)),
                    ShouterEffect.MasterStateChanged(false)
                )
            )
            ShouterCommandKind.IM_DEACTIVATING -> ShouterTransition(
                state,
                buildList {
                    add(ShouterEffect.InsertComposerText(IM_DEACTIVATING_TEXT))
                    if (state.autoFollowActive) add(ShouterEffect.FollowComposerAfterInsertion)
                }
            )
        }
    }
}
