package org.hei.shouter.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ShouterEventValidatorTest {
    private fun response(
        schemaVersion: Int = 1,
        eventId: String = " event-1 ",
        responseId: String? = " response-1 "
    ) = NormalizedShouterEvent(
        schemaVersion = schemaVersion,
        participant = ShouterParticipant.GPT_WEB,
        eventType = ShouterEventType.RESPONSE_FINISHED,
        eventId = eventId,
        producerId = "gpt-web-adapter",
        provenanceRef = "fixture:response-1",
        responseId = responseId
    )

    private fun command(
        eventType: ShouterEventType = ShouterEventType.OWNER_ATTENTION_REQUESTED,
        commandId: String? = "command-1",
        category: String? = "OWNER_ATTENTION"
    ) = NormalizedShouterEvent(
        schemaVersion = 1,
        participant = ShouterParticipant.CHATGPT_ANDROID,
        eventType = eventType,
        eventId = "event-1",
        producerId = "android-adapter",
        provenanceRef = "fixture:command-1",
        commandId = commandId,
        category = category
    )

    @Test
    fun trimsOpaqueIdentifiersWithoutChangingTheirCase() {
        val result = ShouterEventValidator.validate(response())
        assertTrue(result is ShouterEventValidation.Valid)
        val normalized = (result as ShouterEventValidation.Valid).event
        assertEquals("event-1", normalized.eventId)
        assertEquals("response-1", normalized.responseId)
    }

    @Test
    fun rejectsUnsupportedSchemaVersion() {
        assertEquals(
            ShouterEventValidation.Invalid("UNSUPPORTED_SCHEMA_VERSION"),
            ShouterEventValidator.validate(response(schemaVersion = 2))
        )
    }

    @Test
    fun rejectsBlankAndControlCharacterIdentifiers() {
        assertEquals(
            ShouterEventValidation.Invalid("INVALID_EVENT_ID"),
            ShouterEventValidator.validate(response(eventId = "  "))
        )
        assertEquals(
            ShouterEventValidation.Invalid("INVALID_RESPONSE_ID"),
            ShouterEventValidator.validate(response(responseId = "response\n1"))
        )
    }

    @Test
    fun rejectsIdentifiersLongerThan256UnicodeCodePoints() {
        assertEquals(
            ShouterEventValidation.Invalid("INVALID_RESPONSE_ID"),
            ShouterEventValidator.validate(response(responseId = "😀".repeat(257)))
        )
    }

    @Test
    fun rejectsMissingResponseCorrelation() {
        assertEquals(
            ShouterEventValidation.Invalid("INVALID_RESPONSE_ID"),
            ShouterEventValidator.validate(response(responseId = null))
        )
    }

    @Test
    fun rejectsUnexpectedCommandFieldsOnResponseFinished() {
        val invalid = response().copy(commandId = "command-1")
        assertEquals(
            ShouterEventValidation.Invalid("UNEXPECTED_RESPONSE_FINISHED_FIELDS"),
            ShouterEventValidator.validate(invalid)
        )
    }

    @Test
    fun commandEventsRequireStableCommandIdentityAndBoundedCategory() {
        assertEquals(
            ShouterEventValidation.Invalid("INVALID_COMMAND_ID"),
            ShouterEventValidator.validate(command(commandId = null))
        )
        assertEquals(
            ShouterEventValidation.Invalid("INVALID_CATEGORY"),
            ShouterEventValidator.validate(command(category = "x".repeat(65)))
        )
    }

    @Test
    fun ownerAttentionAndBrokenLoopAreDistinctTypedEvents() {
        assertTrue(ShouterEventValidator.validate(command()).isValid())
        assertTrue(
            ShouterEventValidator.validate(
                command(eventType = ShouterEventType.BROKEN_LOOP_REPORTED, category = "BROKEN_LOOP")
            ).isValid()
        )
    }

    private fun ShouterEventValidation.isValid() = this is ShouterEventValidation.Valid
}
