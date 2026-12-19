package org.hei.shouter.core

/** Platform identity is fixed by the typed adapter result, not caller metadata. */
enum class ShouterObservationSource { GPT_WEB, CHATGPT_ANDROID, CHROME_ANDROID, TEST }

enum class TerminalDisposition { CONFIRMED, NOT_CONFIRMED, AMBIGUOUS }

data class TerminalCommandObservation(
    val source: ShouterObservationSource,
    val assistantMessageText: String,
    val responseCompletion: TerminalDisposition,
    val terminalFinality: TerminalDisposition,
    val snapshotComplete: Boolean
)

sealed class ShouterIngressResult {
    data class Processed(val source: ShouterObservationSource, val result: ShouterExecutionResult) : ShouterIngressResult()
    data class NoCommand(val source: ShouterObservationSource) : ShouterIngressResult()
    data class Rejected(val source: ShouterObservationSource, val reason: String) : ShouterIngressResult()
    data class Ambiguous(val source: ShouterObservationSource) : ShouterIngressResult()
    data class NotConfirmed(val source: ShouterObservationSource) : ShouterIngressResult()
    data class IncompleteSnapshot(val source: ShouterObservationSource) : ShouterIngressResult()
}

/**
 * Single authorization boundary. Parsing and effects are unreachable until the producer
 * independently confirms completion, terminal finality, and snapshot completeness.
 */
class ShouterCommandIngress {
    private val processor = ShouterCommandProcessor()

    fun accept(observation: TerminalCommandObservation): ShouterIngressResult {
        if (observation.responseCompletion == TerminalDisposition.AMBIGUOUS ||
            observation.terminalFinality == TerminalDisposition.AMBIGUOUS
        ) return ShouterIngressResult.Ambiguous(observation.source)

        if (observation.responseCompletion != TerminalDisposition.CONFIRMED ||
            observation.terminalFinality != TerminalDisposition.CONFIRMED
        ) return ShouterIngressResult.NotConfirmed(observation.source)

        if (!observation.snapshotComplete) return ShouterIngressResult.IncompleteSnapshot(observation.source)

        return when (val result = processor.process(observation.assistantMessageText)) {
            ShouterExecutionResult.NoCommand -> ShouterIngressResult.NoCommand(observation.source)
            is ShouterExecutionResult.Rejected -> ShouterIngressResult.Rejected(observation.source, result.reason)
            else -> ShouterIngressResult.Processed(observation.source, result)
        }
    }
}
