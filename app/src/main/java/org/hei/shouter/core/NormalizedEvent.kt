package org.hei.shouter.core

object ParticipantIds {
    const val GPT_WEB = "gpt-web"
    const val CHATGPT_ANDROID = "chatgpt-android"
    val ALL = setOf(GPT_WEB, CHATGPT_ANDROID)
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
    val producerId: String,
    val provenanceRef: String,
    val responseId: String? = null,
    val commandType: CommandType? = null,
    val commandId: String? = null,
    val detail: String? = null
) {
    /** Canonical values are used consistently for validation, reservation and audit. */
    fun canonicalized(): NormalizedEvent = copy(
        eventId = eventId.trim(),
        participantId = participantId.trim(),
        producerId = producerId.trim(),
        provenanceRef = provenanceRef.trim(),
        responseId = responseId?.trim(),
        commandId = commandId?.trim(),
        detail = detail?.trim()?.ifEmpty { null }
    )

    fun validate(): EventValidation {
        val e = canonicalized()
        if (e.schemaVersion !in SUPPORTED_SCHEMA_VERSIONS) return EventValidation.Invalid("Unsupported schema version")
        if (e.eventId.isEmpty() || !e.eventId.isSafeIdentifier(MAX_EVENT_ID)) return EventValidation.Invalid("eventId is invalid")
        if (e.participantId !in ParticipantIds.ALL) return EventValidation.Invalid("participantId is not an allowed platform")
        if (!e.producerId.isSafeIdentifier(MAX_PRODUCER_ID)) return EventValidation.Invalid("producerId is invalid")
        if (!e.provenanceRef.isSafeProvenance(MAX_PROVENANCE_REF)) return EventValidation.Invalid("provenanceRef is invalid")
        if (e.occurredAtEpochMs <= 0L) return EventValidation.Invalid("occurredAtEpochMs must be positive")
        if (e.responseId != null && !e.responseId.isSafeIdentifier(MAX_ID)) return EventValidation.Invalid("responseId is invalid")
        if (e.commandId != null && !e.commandId.isSafeIdentifier(MAX_ID)) return EventValidation.Invalid("commandId is invalid")
        if (e.detail != null && (e.detail.codePointCount(0, e.detail.length) > MAX_DETAIL || e.detail.any { it.isISOControl() })) {
            return EventValidation.Invalid("detail is too long or contains control characters")
        }
        return when (e.type) {
            EventType.RESPONSE_FINISHED -> {
                if (e.responseId.isNullOrEmpty()) EventValidation.Invalid("responseId is required")
                else if (e.commandType != null || e.commandId != null) EventValidation.Invalid("ResponseFinished cannot carry command identity")
                else EventValidation.Valid
            }
            EventType.OWNER_ATTENTION_REQUESTED, EventType.BROKEN_LOOP_REPORTED -> {
                val expected = if (e.type == EventType.OWNER_ATTENTION_REQUESTED) CommandType.OWNER_ATTENTION else CommandType.BROKEN_LOOP
                if (e.commandType != expected) EventValidation.Invalid("commandType does not match event type")
                else if (e.commandId.isNullOrEmpty()) EventValidation.Invalid("commandId is required")
                else if (e.responseId != null) EventValidation.Invalid("Command event cannot carry responseId")
                else EventValidation.Valid
            }
        }
    }

    private fun String.isSafeIdentifier(maxCodePoints: Int): Boolean =
        isNotEmpty() && codePointCount(0, length) <= maxCodePoints &&
            matches(Regex("[A-Za-z0-9][A-Za-z0-9._:-]*")) &&
            none { it.isISOControl() }

    private fun String.isSafeProvenance(maxCodePoints: Int): Boolean =
        isNotBlank() && codePointCount(0, length) <= maxCodePoints && none { it.isISOControl() }

    companion object {
        const val MAX_EVENT_ID = 256
        const val MAX_ID = 256
        const val MAX_DETAIL = 2048
        const val MAX_PRODUCER_ID = 128
        const val MAX_PROVENANCE_REF = 512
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
    data class StorageFailure(val reason: String) : ProcessingResult()
    data class CapacityExceeded(val limit: Int, val scope: String) : ProcessingResult()
}

enum class ReconciliationDecision { CONFIRM_REQUEST_EXISTS, CONFIRM_NO_REQUEST_NO_ACTION }
enum class ReconciliationCaseState { UNCERTAIN, REQUEST_CREATED, FAILED }
enum class ReconciliationResult { RESOLVED_REQUEST_EXISTS, RESOLVED_NO_REQUEST_NO_ACTION, REJECTED_UNCERTAIN, STORAGE_FAILURE, NOT_FOUND }

data class ReconciliationCase(
    val caseId: String,
    val requestId: String,
    val participantId: String,
    val identityType: String,
    val identityValue: String,
    val expectedRequestType: LocalRequestType,
    val expectedContent: String,
    val expectedDetail: String?,
    val payloadVerified: Boolean,
    val state: ReconciliationCaseState,
    val reason: String
)

data class RecoveryFinding(val requestId: String, val identityType: String, val identityValue: String, val reason: String)

data class ReconciliationEvidence(
    val evidenceId: String,
    val source: String,
    val observedAtEpochMs: Long,
    val actor: String,
    val reason: String,
    val localInspectionComplete: Boolean,
    val ambiguous: Boolean = false,
    val externalActionObserved: Boolean = false
) {
    fun validate() {
        require(evidenceId.isSafeAuditValue(256)) { "evidenceId is invalid" }
        require(source.isSafeAuditValue(128)) { "evidence source is invalid" }
        require(actor.isSafeAuditValue(128)) { "actor is required and must be valid" }
        require(reason.isSafeAuditValue(1024)) { "decision reason is required and must be valid" }
        require(observedAtEpochMs > 0L) { "observedAtEpochMs must be positive" }
    }
    private fun String.isSafeAuditValue(max: Int) =
        isNotBlank() && codePointCount(0, length) <= max && none { it.isISOControl() }
}

object ShouterContent {
    const val ACTIVATION = "Wake up and read"
    const val OWNER_ATTENTION = "Owner attention requested"
    const val BROKEN_LOOP = "AI reports a broken or repetitive loop"
}
