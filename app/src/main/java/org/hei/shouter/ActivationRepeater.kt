package org.hei.shouter

/**
 * Deterministic R1 core. Platform adapters must call this only after independently
 * establishing that a specific response has finished. This class does not inspect
 * an AI UI, grant accessibility permissions, or submit messages.
 */
enum class ParticipantApp {
    GPT_WEB,
    CHATGPT_ANDROID
}

data class ActivationMessage(
    val participant: ParticipantApp,
    val responseId: String,
    val text: String
)

class ActivationRepeater(
    private val activationText: String = DEFAULT_ACTIVATION_TEXT
) {
    private val emittedResponseKeys = mutableSetOf<Pair<ParticipantApp, String>>()

    init {
        require(activationText.isNotBlank()) { "Activation text must not be blank" }
    }

    /**
     * Emits one activation message for each distinct completed response.
     * Repeated finish events for the same response are ignored.
     * The same response ID from the other participant app is independent.
     */
    @Synchronized
    fun onResponseFinished(
        participant: ParticipantApp,
        responseId: String
    ): ActivationMessage? {
        val normalizedId = responseId.trim()
        if (normalizedId.isEmpty()) return null

        val key = participant to normalizedId
        if (!emittedResponseKeys.add(key)) return null

        return ActivationMessage(
            participant = participant,
            responseId = normalizedId,
            text = activationText
        )
    }

    @Synchronized
    fun emittedCount(participant: ParticipantApp? = null): Int =
        if (participant == null) emittedResponseKeys.size
        else emittedResponseKeys.count { it.first == participant }

    companion object {
        const val DEFAULT_ACTIVATION_TEXT = "Wake up and read"
    }
}
