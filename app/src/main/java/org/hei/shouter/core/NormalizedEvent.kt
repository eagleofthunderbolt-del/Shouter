package org.hei.shouter.core

object ParticipantIds {
    const val GPT_WEB = "gpt-web"
    const val CHATGPT_ANDROID = "chatgpt-android"
}

enum class EventType { RESPONSE_FINISHED, OWNER_ATTENTION_REQUESTED, BROKEN_LOOP_REPORTED }
enum class CommandType { OWNER_ATTENTION, BROKEN_LOOP }
enum class LocalRequestType { ACTIVATE, OWNER_ATTENTION, BROKEN_LOOP }
enum class RequestState { PENDING, UNCERTAIN, RECONCILED_CONFIRMED, RECONCILED_NOT_CONFIRMED }

data class NormalizedEvent(
    val schemaVersion: Int,
    val eventId: String,
    val participantId: String,
    val type: EventType,
    val occurredAtEpochMs: Long,
    val responseId: String? = null,
    val commandType: CommandType? = null,
    val commandId: String? = null,
    val detail: String? = null
) {
    fun validate(): EventValidation {
        if (schemaVersion !in SUPPORTED_SCHEMA_VERSIONS) return EventValidation.Invalid("Unsupported schema version")
        if (eventId.isBlank()) return EventValidation.Invalid("eventId is required for audit")
        if (participantId.isBlank()) return EventValidation.Invalid("participantId is required")
        if (occurredAtEpochMs <= 0L) return EventValidation.Invalid("occurredAtEpochMs must be positive")
        return when (type) {
            EventType.RESPONSE_FINISHED -> {
                if (responseId.isNullOrBlank()) EventValidation.Invalid("responseId is required")
                else if (commandType != null || commandId != null) EventValidation.Invalid("ResponseFinished cannot carry command identity")
                else EventValidation.Valid
            }
            EventType.OWNER_ATTENTION_REQUESTED, EventType.BROKEN_LOOP_REPORTED -> {
                val expected = if (type == EventType.OWNER_ATTENTION_REQUESTED) CommandType.OWNER_ATTENTION else CommandType.BROKEN_LOOP
                if (commandType != expected) EventValidation.Invalid("commandType does not match event type")
                else if (commandId.isNullOrBlank()) EventValidation.Invalid("commandId is required")
                else if (responseId != null) EventValidation.Invalid("Command event cannot carry responseId")
                else EventValidation.Valid
            }
        }
    }

    companion object {
        // Version 2 preserves the same response/command identity contract.
        // Schema version and event ID are intentionally absent from dedupe keys.
        val SUPPORTED_SCHEMA_VERSIONS = setOf(1, 2)
    }
}

sealed class EventValidation {
    data object Valid : EventValidation()
    data class Invalid(val reason: String) : EventValidation()
}

data class LocalRequest(
    val requestId: String,
    val participantId: String,
    val type: LocalRequestType,
    val content: String,
    val state: RequestState,
    val createdAtEpochMs: Long,
    val detail: String? = null,
    val uncertainReason: String? = null,
    val reconciliationEvidenceId: String? = null,
    val reconciliationOutcome: String? = null
)

sealed class ProcessingResult {
    data class Created(val request: LocalRequest) : ProcessingResult()
    data class Duplicate(val existingRequestId: String) : ProcessingResult()
    data class Invalid(val reason: String) : ProcessingResult()
    data class CapacityExceeded(val maximumActiveRequests: Int) : ProcessingResult()
}

data class ReconciliationEvidence(
    val evidenceId: String,
    val source: String,
    val observedAtEpochMs: Long,
    val outcome: Outcome
) {
    enum class Outcome { CONFIRMED_CREATED, CONFIRMED_NOT_CREATED }
    fun validate() {
        require(evidenceId.isNotBlank()) { "evidenceId is required" }
        require(source.isNotBlank()) { "evidence source is required" }
        require(observedAtEpochMs > 0L) { "observedAtEpochMs must be positive" }
    }
}

object ShouterContent {
    const val ACTIVATION = "Wake up and read"
    const val OWNER_ATTENTION = "Owner attention requested"
    const val BROKEN_LOOP = "AI reports a broken or repetitive loop"
}
