package org.hei.shouter.core

/** Platform identity is fixed by the typed adapter result, not caller metadata. */
enum class ShouterObservationSource {
    GPT_WEB,
    CHATGPT_ANDROID,
    TEST
}

data class TerminalCommandObservation(
    val source: ShouterObservationSource,
    val assistantMessageText: String
)

sealed class ShouterIngressResult {
    data class Processed(
        val source: ShouterObservationSource,
        val result: ShouterExecutionResult
    ) : ShouterIngressResult()

    data class NoCommand(val source: ShouterObservationSource) : ShouterIngressResult()
}

/**
 * Platform-neutral command ingress. The supplied text snapshot is passed
 * directly to the parser without author/source/surface/identity validation.
 */
class ShouterCommandIngress {
    private val processor = ShouterCommandProcessor()

    fun accept(observation: TerminalCommandObservation): ShouterIngressResult {
        val result = processor.process(observation.assistantMessageText)
        return if (result == ShouterExecutionResult.NoCommand) {
            ShouterIngressResult.NoCommand(observation.source)
        } else {
            ShouterIngressResult.Processed(observation.source, result)
        }
    }
}
