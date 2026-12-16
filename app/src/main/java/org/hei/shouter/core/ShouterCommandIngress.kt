package org.hei.shouter.core

/**
 * Producer evidence required before the platform-neutral command processor is called.
 *
 * This type does not establish evidence itself. A platform adapter must set CONFIRMED
 * only when it has independently established completed generation and terminal finality.
 */
enum class ShouterObservationDisposition {
    CONFIRMED,
    NOT_CONFIRMED,
    AMBIGUOUS
}

enum class ShouterObservationSource {
    GPT_WEB,
    CHATGPT_ANDROID,
    TEST
}

data class TerminalCommandObservation(
    val source: ShouterObservationSource,
    val responseText: String,
    val responseCompletion: ShouterObservationDisposition,
    val terminalFinality: ShouterObservationDisposition
)

sealed class ShouterIngressResult {
    data class Processed(
        val source: ShouterObservationSource,
        val result: ShouterExecutionResult
    ) : ShouterIngressResult()

    data class NotConfirmed(val source: ShouterObservationSource) : ShouterIngressResult()
    data class Ambiguous(val source: ShouterObservationSource) : ShouterIngressResult()
    data class NoCommand(val source: ShouterObservationSource) : ShouterIngressResult()
}

/**
 * Shared ingress gate for GPT Web and ChatGPT Android producers.
 *
 * No command reaches the processor unless both completion and terminal finality
 * are explicitly CONFIRMED. This class performs no platform I/O or persistence.
 */
class ShouterCommandIngress(
    private val processor: ShouterCommandProcessor
) {
    fun accept(observation: TerminalCommandObservation): ShouterIngressResult {
        if (
            observation.responseCompletion == ShouterObservationDisposition.AMBIGUOUS ||
            observation.terminalFinality == ShouterObservationDisposition.AMBIGUOUS
        ) {
            return ShouterIngressResult.Ambiguous(observation.source)
        }

        if (
            observation.responseCompletion != ShouterObservationDisposition.CONFIRMED ||
            observation.terminalFinality != ShouterObservationDisposition.CONFIRMED
        ) {
            return ShouterIngressResult.NotConfirmed(observation.source)
        }

        val result = processor.process(observation.responseText)
        return if (result == ShouterExecutionResult.NoCommand) {
            ShouterIngressResult.NoCommand(observation.source)
        } else {
            ShouterIngressResult.Processed(observation.source, result)
        }
    }
}
