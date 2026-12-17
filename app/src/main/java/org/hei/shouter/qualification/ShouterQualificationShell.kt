package org.hei.shouter.qualification

/**
 * Testable app-shell boundary for the state-core qualification candidate.
 *
 * The coordinator receives conversation content and passes it directly to
 * the command parser. It has no author-classification, source-authenticity,
 * identity, integrity or trust layer, and no Android imports or concrete
 * platform adapters. The observation contract exposes a single snapshot
 * read only: there is no start/enable/permission API. Effect ports are
 * injected; this qualification branch supplies only fakes.
 */
data class ConversationContentSnapshot(val text: String)

fun interface ConversationContentPort {
    fun nextSnapshot(): ConversationContentSnapshot?
}

enum class NotificationPostResult { POSTED, DENIED, FAILED }

fun interface NotificationRequestPort {
    /** Reports local post outcome, never whether a human saw the notification. */
    fun post(body: String): NotificationPostResult
}

fun interface ComposerInsertionRequestPort {
    /** Returns true only when the adapter accepted the exact insertion request. */
    fun insertExactText(text: String): Boolean
}

interface AutoFollowRequestPort {
    fun followNewConversationContent()
    fun followComposerAfterInsertion()
}

sealed interface ShellProcessResult {
    data object NoSnapshot : ShellProcessResult
    data object NoCommand : ShellProcessResult
    data class RejectedCommand(val reason: String) : ShellProcessResult
    data class Applied(val command: ParsedShouterCommand) : ShellProcessResult
    data class NotifyOwnerAttempted(
        val command: ParsedShouterCommand,
        val postResult: NotificationPostResult
    ) : ShellProcessResult
    data class NotificationNotPosted(val result: NotificationPostResult) : ShellProcessResult
    data object ComposerInsertionNotAccepted : ShellProcessResult
}

/**
 * Qualification-only coordinator. The production integration remains out of
 * scope; the candidate state model defaults fresh installs to master OFF.
 * Quoted and fenced-code occurrences are excluded by the parser.
 */
class ShouterQualificationShell(
    private val observation: ConversationContentPort,
    private val notifications: NotificationRequestPort,
    private val composer: ComposerInsertionRequestPort,
    private val autoFollow: AutoFollowRequestPort,
    initialState: ShouterRuntimeState
) {
    var state: ShouterRuntimeState = initialState
        private set

    fun onNewConversationContent() {
        if (state.masterEnabled && state.autoFollowEnabled) {
            autoFollow.followNewConversationContent()
        }
    }

    fun processNextSnapshot(): ShellProcessResult {
        // Master OFF stops observation itself, not merely downstream effects.
        if (!state.masterEnabled) return ShellProcessResult.NoCommand

        val snapshot = observation.nextSnapshot() ?: return ShellProcessResult.NoSnapshot

        // Inspect received conversation text directly. Eligibility is defined
        // by the command grammar itself, not a separate author/source layer.
        return when (val parsed = ShouterCommandParserCandidate.parse(snapshot.text)) {
            ShouterParseResult.NoCommand -> ShellProcessResult.NoCommand
            is ShouterParseResult.Rejected -> ShellProcessResult.RejectedCommand(parsed.reason)
            is ShouterParseResult.Command -> apply(parsed.value)
        }
    }

    private fun apply(command: ParsedShouterCommand): ShellProcessResult {
        val transition = ShouterStateMachineCandidate.execute(state, command)
        if (transition.suppressedBecauseMasterOff) {
            return ShellProcessResult.Applied(command)
        }

        for (effect in transition.effects) {
            when (effect) {
                is ShouterEffect.NotifyOwner -> {
                    val postResult = try {
                        notifications.post(effect.text)
                    } catch (_: Exception) {
                        NotificationPostResult.FAILED
                    }
                    if (command.kind == ShouterCommandKind.NOTIFY_OWNER) {
                        // Owner decision: shut down after every notification attempt,
                        // regardless of local post result. A post result is not receipt.
                        state = state.copy(masterEnabled = false)
                        return ShellProcessResult.NotifyOwnerAttempted(command, postResult)
                    } else if (postResult != NotificationPostResult.POSTED) {
                        return ShellProcessResult.NotificationNotPosted(postResult)
                    }
                }
                is ShouterEffect.InsertComposerText -> {
                    if (!composer.insertExactText(effect.text)) {
                        return ShellProcessResult.ComposerInsertionNotAccepted
                    }
                }
                ShouterEffect.FollowNewConversationContent ->
                    autoFollow.followNewConversationContent()
                ShouterEffect.FollowComposerAfterInsertion ->
                    autoFollow.followComposerAfterInsertion()
                is ShouterEffect.MasterStateChanged -> {
                    // Applies the already-decided NotifyOwner shutdown transition.
                    state = state.copy(masterEnabled = effect.enabled)
                }
            }
        }

        // Preserve the separate Auto Follow preference when master is switched off.
        state = transition.state
        return ShellProcessResult.Applied(command)
    }
}
