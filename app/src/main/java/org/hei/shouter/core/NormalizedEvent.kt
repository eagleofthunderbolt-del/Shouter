package org.hei.shouter.core

object ParticipantIds {
    const val GPT_WEB = "gpt-web"
    const val CHATGPT_ANDROID = "chatgpt-android"
}

enum class EventType { RESPONSE_FINISHED, OWNER_ATTENTION_REQUESTED, BROKEN_LOOP_REPORTED }
enum class CommandType { OWNER_ATTENTION, BROKEN_LOOP }
enum class LocalRequestType { ACTIVATE, OWNER_ATTENTION, BROKEN_LOOP }
enum class RequestState { PENDING, UNCERTAIN, RECONCILED_CONFIRMED, RECONCILED_NOT_CONFIRMED }

/** Shared bounds for opaque identifiers and bounded reason/category fields. */
object InputValidation {
    const val MAX_CODE_POINTS = 256

    fun canonical(value: String): String = value.trim()

    fun error(value: String?, label: String, required: Boolean = true): String? {
        if (value == null) return if (required) "$label is required" else null
        val normalized = canonical(value)
        if (normalized.isEmpty()) return if (required) "$label is required" else null
        if (normalized.codePointCount(0, normalized.length) > MAX_CODE_POINTS) {
            return "$label exceeds $MAX_CODE_POINTS Unicode code points"
        }
        var offset = 0
        while (offset < normalized.length) {
            val codePoint = normalized.codePointAt(offset)
            if (Character.isISOControl(codePoint)) return "$label contains a control character"
            offset += Character.charCount(codePoint)
        }
        return null
    }

    fun requireValid(value: String, label: String) {
        require(error(value, label) == null) { error(value, label)!! }
    }
}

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
        InputValidation.error(eventId, "eventId")?.let { return EventValidation.Invalid(it) }
        if (participantId != ParticipantIds.GPT_WEB && participantId != ParticipantIds.CHATGPT_ANDROID) {
            return EventValidation.Invalid("participantId is not a supported production participant")
        }
        if (occurredAtEpochMs <= 0L) return EventValidation.Invalid("occurredAtEpochMs must be positive")
        return when (type) {
            EventType.RESPONSE_FINISHED -> {
                InputValidation.error(responseId, "responseId")?.let { return EventValidation.Invalid(it) }
                if (commandType != null || commandId != null) EventValidation.Invalid("ResponseFinished cannot carry command identity")
                else if (detail != null && InputValidation.error(detail, "detail", required = false) != null) {
                    EventValidation.Invalid(InputValidation.error(detail, "detail", required = false)!!)
                } else EventValidation.Valid
            }
            EventType.OWNER_ATTENTION_REQUESTED, EventType.BROKEN_LOOP_REPORTED -> {
                val expected = if (type == EventType.OWNER_ATTENTION_REQUESTED) CommandType.OWNER_ATTENTION else CommandType.BROKEN_LOOP
                if (commandType != expected) EventValidation.Invalid("commandType does not match event type")
                else {
                    InputValidation.error(commandId, "commandId")?.let { return EventValidation.Invalid(it) }
                    InputValidation.error(detail, "detail")?.let { return EventValidation.Invalid(it) }
                    if (responseId != null) EventValidation.Invalid("Command event cannot carry responseId")
                    else EventValidation.Valid
                }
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
    data class CapacityExceeded(val maximumLedgerRows: Int) : ProcessingResult()
}

data class ReconciliationEvidence(
    val evidenceId: String,
    val source: String,
    val observedAtEpochMs: Long,
    val outcome: Outcome
) {
    enum class Outcome { CONFIRMED_CREATED, CONFIRMED_NOT_CREATED }
    fun validate() {
        InputValidation.requireValid(evidenceId, "evidenceId")
        InputValidation.requireValid(source, "source")
        require(observedAtEpochMs > 0L) { "observedAtEpochMs must be positive" }
    }
}

object ShouterContent {
    const val ACTIVATION = "Wake up and read"
    const val OWNER_ATTENTION = "Owner attention requested"
    const val BROKEN_LOOP = "AI reports a broken or repetitive loop"
}
