package org.hei.shouter.core

enum class ShouterObservationDisposition { CONFIRMED, NOT_CONFIRMED, AMBIGUOUS }
enum class ShouterObservationSource { GPT_WEB, CHATGPT_ANDROID, TEST }

data class TerminalCommandObservation(
    val source: ShouterObservationSource,
    val responseText: String,
    val responseCompletion: ShouterObservationDisposition,
    val terminalFinality: ShouterObservationDisposition
)

sealed class ShouterIngressResult {
    data class Processed(val source: ShouterObservationSource, val result: ShouterExecutionResult) : ShouterIngressResult()
    data class NotConfirmed(val source: ShouterObservationSource) : ShouterIngressResult()
    data class Ambiguous(val source: ShouterObservationSource) : ShouterIngressResult()
    data class NoCommand(val source: ShouterObservationSource) : ShouterIngressResult()
}

/** The only command-execution entry point for platform producers. */
class ShouterCommandIngress(pauseStore: OwnerPauseStore) {
    private val processor = ShouterCommandProcessor(pauseStore)
    val isPausedForOwner: Boolean get() = processor.isPausedForOwner

    fun accept(observation: TerminalCommandObservation): ShouterIngressResult {
        if (observation.responseCompletion == ShouterObservationDisposition.AMBIGUOUS ||
            observation.terminalFinality == ShouterObservationDisposition.AMBIGUOUS
        ) return ShouterIngressResult.Ambiguous(observation.source)

        if (observation.responseCompletion != ShouterObservationDisposition.CONFIRMED ||
            observation.terminalFinality != ShouterObservationDisposition.CONFIRMED
        ) return ShouterIngressResult.NotConfirmed(observation.source)

        val result = processor.process(observation.responseText)
        return if (result == ShouterExecutionResult.NoCommand) {
            ShouterIngressResult.NoCommand(observation.source)
        } else {
            ShouterIngressResult.Processed(observation.source, result)
        }
    }
}

private class ShouterCommandProcessor(private val pauseStore: OwnerPauseStore) {
    private val parser = ShouterCommandParser(
        listOf(
            CommandDefinition("Shouter-ImDeactivating", ShouterAction.REACTIVATE),
            CommandDefinition("Shouter-NotifyOwner", ShouterAction.NOTIFY_OWNER_PAUSE),
            CommandDefinition("Shouter-NotifyButContinue", ShouterAction.NOTIFY_OWNER_CONTINUE)
        )
    )

    val isPausedForOwner: Boolean get() = pauseStore.isPausedForOwner()

    @Synchronized
    fun process(response: String): ShouterExecutionResult {
        val parsed = parser.parse(response)
        if (parsed !is CommandParseResult.Recognized) return ShouterExecutionResult.NoCommand

        if (pauseStore.isPausedForOwner() && !pauseStore.consumeExplicitOwnerClearance()) {
            return ShouterExecutionResult.CommandSuppressedWhilePaused(parsed.action)
        }

        return when (parsed.action) {
            ShouterAction.REACTIVATE ->
                ShouterExecutionResult.ReactivationRequested("Wake up and read")
            ShouterAction.NOTIFY_OWNER_PAUSE -> {
                pauseStore.setPausedForOwner(true)
                ShouterExecutionResult.OwnerNotificationRequested(true)
            }
            ShouterAction.NOTIFY_OWNER_CONTINUE ->
                ShouterExecutionResult.OwnerNotificationRequested(false)
        }
    }
}
