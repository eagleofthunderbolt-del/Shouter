package org.hei.shouter.core

/**
 * Adapter boundary only. A real platform adapter must establish its own
 * authoritative producer contract before constructing a normalized event.
 * No producer implementation or live UI integration is supplied in R1.
 */
interface NormalizedEventAdapter {
    val participantId: String
    val producerId: String
    fun normalize(input: AdapterEventInput): NormalizedEvent?
}

interface GptWebEventAdapter : NormalizedEventAdapter {
    override val participantId: String get() = ParticipantIds.GPT_WEB
}

interface ChatGptAndroidEventAdapter : NormalizedEventAdapter {
    override val participantId: String get() = ParticipantIds.CHATGPT_ANDROID
}

/** Opaque adapter input; platform-specific interpretation remains adapter-owned. */
data class AdapterEventInput(
    val eventId: String,
    val eventType: EventType,
    val occurredAtEpochMs: Long,
    val provenanceRef: String,
    val responseId: String? = null,
    val commandType: CommandType? = null,
    val commandId: String? = null,
    val detail: String? = null
)

/** Explicitly synthetic test adapter. Never evidence of a live platform producer. */
class FakeNormalizedEventAdapter(
    override val participantId: String,
    override val producerId: String = "synthetic-test-adapter"
) : NormalizedEventAdapter {
    override fun normalize(input: AdapterEventInput): NormalizedEvent =
        NormalizedEvent(
            schemaVersion = 1,
            eventId = input.eventId,
            participantId = participantId,
            type = input.eventType,
            occurredAtEpochMs = input.occurredAtEpochMs,
            producerId = producerId,
            provenanceRef = input.provenanceRef,
            responseId = input.responseId,
            commandType = input.commandType,
            commandId = input.commandId,
            detail = input.detail
        )
}
