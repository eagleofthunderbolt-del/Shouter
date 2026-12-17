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
    data class NotificationNotPosted(val result: NotificationPostResult) : ShellProcessResult
    data object OwnerDecisionRequiredAfterNotifyFailure : ShellProcessResult
    data object ComposerInsertionNotAccepted : ShellProcessResult
}

/**
 * Qualification-only coordinator. Initial state is mandatory so this class
 * cannot silently decide the unresolved fresh-install default or legacy
 * migration policy. Quoted/fenced-code handling remains an unresolved policy.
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
                    val postResult = notifications.post(effect.text)
                    if (postResult != NotificationPostResult.POSTED) {
                        return if (command.kind == ShouterCommandKind.NOTIFY_OWNER) {
                            // Deliberately do not choose the unresolved failure policy.
                            ShellProcessResult.OwnerDecisionRequiredAfterNotifyFailure
                        } else {
                            ShellProcessResult.NotificationNotPosted(postResult)
                        }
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
                    // Reached only after the preceding NotifyOwner post succeeded.
                    state = state.copy(masterEnabled = effect.enabled)
                }
            }
        }

        // Preserve the separate Auto Follow preference when master is switched off.
        state = transition.state
        return ShellProcessResult.Applied(command)
    }
}
