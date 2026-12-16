package org.hei.shouter.core

/** Test-only adapter; never evidence of a live platform producer. */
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
