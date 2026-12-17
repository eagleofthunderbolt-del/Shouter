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
 * column zero. A plain `//Shouter-` line is not a command. Fenced code and
 * nested blockquotes are ignored. The exact reserved single-prefix command
 * remains active even after ordinary quoted text. The literal // directly
 * precedes the command name.
 *
 * Notification payload is the exact text inside the outer parenthesized pair.
 * No generation-finality or response-completion prerequisite is part of this
 * parser contract.
 */
object ShouterCommandParserCandidate {
    private val parser = org.hei.shouter.core.ShouterCommandParser(
        listOf(
            org.hei.shouter.core.CommandDefinition(
                "Shouter-ImDeactivating",
                org.hei.shouter.core.ShouterAction.INSERT_ACTIVATION_TEXT
            ),
            org.hei.shouter.core.CommandDefinition(
                "Shouter-NotifyOwner",
                org.hei.shouter.core.ShouterAction.NOTIFY_OWNER
            ),
            org.hei.shouter.core.CommandDefinition(
                "Shouter-NotifyButContinue",
                org.hei.shouter.core.ShouterAction.NOTIFY_BUT_CONTINUE
            )
        )
    )

    /**
     * Reuse the production-core parser so qualification and implementation
     * cannot drift on the reserved single-prefix command grammar.
     */
    fun parse(snapshot: String): ShouterParseResult =
        when (val parsed = parser.parse(snapshot)) {
            org.hei.shouter.core.CommandParseResult.NoCommand -> ShouterParseResult.NoCommand
            is org.hei.shouter.core.CommandParseResult.Rejected ->
                ShouterParseResult.Rejected(parsed.reason)
            is org.hei.shouter.core.CommandParseResult.Recognized -> {
                val kind = when (parsed.action) {
                    org.hei.shouter.core.ShouterAction.NOTIFY_BUT_CONTINUE ->
                        ShouterCommandKind.NOTIFY_BUT_CONTINUE
                    org.hei.shouter.core.ShouterAction.NOTIFY_OWNER ->
                        ShouterCommandKind.NOTIFY_OWNER
                    org.hei.shouter.core.ShouterAction.INSERT_ACTIVATION_TEXT ->
                        ShouterCommandKind.IM_DEACTIVATING
                }
                ShouterParseResult.Command(
                    ParsedShouterCommand(kind, parsed.payload)
                )
            }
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
        val verified = try {
            persistAndVerify(migratedMaster)
        } catch (_: Exception) {
            false
        }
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
