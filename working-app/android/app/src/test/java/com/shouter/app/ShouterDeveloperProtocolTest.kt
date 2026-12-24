package com.shouter.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ShouterDeveloperProtocolTest {
    @Test fun resolvesOnlyDeclaredNativeCommands() {
        ShouterDeveloperProtocol.Command.values().forEach { command ->
            assertEquals(command, ShouterDeveloperProtocol.Command.fromWireName(command.wireName))
        }
        assertEquals(null, ShouterDeveloperProtocol.Command.fromWireName("send_message"))
        assertEquals(null, ShouterDeveloperProtocol.Command.fromWireName("unknown"))
    }

    @Test fun acceptsOnlyCanonicalVersionFourRequestIds() {
        assertTrue(ShouterDeveloperProtocol.isValidRequestId("90e60ee9-a943-445d-ac33-9f9aaa02f0d4"))
        assertFalse(ShouterDeveloperProtocol.isValidRequestId("90e60ee9-a943-145d-ac33-9f9aaa02f0d4"))
        assertFalse(ShouterDeveloperProtocol.isValidRequestId("not-a-uuid"))
        assertFalse(ShouterDeveloperProtocol.isValidRequestId("90E60EE9-A943-445D-AC33-9F9AAA02F0D4"))
    }

    @Test fun unknownComposerAndSendEvidenceNeverReportsOk() {
        assertEquals(ShouterDeveloperProtocol.Status.UNKNOWN, ShouterDeveloperProtocol.statusFor(
            ShouterDeveloperProtocol.Command.INSPECT_COMPOSER, mapOf("composer_state" to "NOT_FOUND")
        ))
        assertEquals(ShouterDeveloperProtocol.Status.UNKNOWN, ShouterDeveloperProtocol.statusFor(
            ShouterDeveloperProtocol.Command.INSPECT_SEND, mapOf("send_state" to "AMBIGUOUS")
        ))
    }

    @Test fun selfTestStatusReflectsActualResult() {
        assertEquals(ShouterDeveloperProtocol.Status.OK, ShouterDeveloperProtocol.statusFor(
            ShouterDeveloperProtocol.Command.RUN_SELF_TEST, mapOf("result" to "PASS")
        ))
        assertEquals(ShouterDeveloperProtocol.Status.FAIL, ShouterDeveloperProtocol.statusFor(
            ShouterDeveloperProtocol.Command.RUN_SELF_TEST, mapOf("result" to "FAIL")
        ))
    }

    @Test fun responseIsBoundedJsonAndPreservesCanonicalSchema() {
        val request = ShouterDeveloperProtocol.Request(
            "90e60ee9-a943-445d-ac33-9f9aaa02f0d4",
            ShouterDeveloperProtocol.Command.INSPECT_LOGS
        )
        val response = ShouterDeveloperProtocol.responseJson(
            request, ShouterDeveloperProtocol.Status.OK,
            mapOf("state" to "running", "quote" to "a \"quoted\" value"),
            capturedAt = "2026-12-23T12:00:00Z"
        )
        assertTrue(response.startsWith("{"))
        assertTrue(response.endsWith("}"))
        assertTrue(response.contains("\"schema_version\":2"))
        assertTrue(response.contains("\"evidence_source\":\"android_instrumentation_fixture\""))
        assertTrue(response.contains("\"request_id\":\"90e60ee9-a943-445d-ac33-9f9aaa02f0d4\""))
        assertTrue(response.contains("\"status\":\"OK\""))
        assertTrue(response.contains("quoted"))
        assertTrue(response.length <= ShouterDeveloperProtocol.MAX_RESPONSE_CHARS)
    }

    @Test fun oversizedResponseFailsClosedAndPreservesRequiredEnvelopeFields() {
        val request = ShouterDeveloperProtocol.Request(
            "90e60ee9-a943-445d-ac33-9f9aaa02f0d4",
            ShouterDeveloperProtocol.Command.INSPECT_LOGS
        )
        val response = ShouterDeveloperProtocol.responseJson(
            request, ShouterDeveloperProtocol.Status.OK,
            buildMap { repeat(10) { put("k" + it, "\"".repeat(350)) } },
            capturedAt = "t".repeat(10_000)
        )
        assertTrue(response.length <= ShouterDeveloperProtocol.MAX_RESPONSE_CHARS)
        assertTrue(response.contains("\"schema_version\":2"))
        assertTrue(response.contains("\\\"status\\\":\\\"UNKNOWN\\\""))
        assertTrue(response.contains("\"evidence_source\":\"android_instrumentation_fixture\""))
        assertTrue(response.contains("\\\"truncated\\\":true"))
    }

    @Test fun canonicalEnvelopeSupportsUnknownCommandNamesWithoutASecondSerializer() {
        val response = ShouterDeveloperProtocol.responseJson(
            requestId = "90e60ee9-a943-445d-ac33-9f9aaa02f0d4",
            commandName = "unsupported_command",
            status = ShouterDeveloperProtocol.Status.UNKNOWN,
            data = mapOf("reason" to "Unsupported developer command"),
            evidenceSource = "android_instrumentation_fixture",
            capturedAt = "2026-12-24T12:00:00Z"
        )
        assertTrue(response.contains("\"schema_version\":2"))
        assertTrue(response.contains("\"command\":\"unsupported_command\""))
        assertTrue(response.contains("\\\"status\\\":\\\"UNKNOWN\\\""))
        assertTrue(response.contains("\"evidence_source\":\"android_instrumentation_fixture\""))
    }
    @Test fun oversizedCommandNameCannotBreakResponseBound() {
        val response = ShouterDeveloperProtocol.responseJson(
            requestId = "90e60ee9-a943-445d-ac33-9f9aaa02f0d4",
            commandName = "x".repeat(20_000),
            status = ShouterDeveloperProtocol.Status.UNKNOWN,
            evidenceSource = "android_instrumentation_fixture"
        )
        assertTrue(response.length <= ShouterDeveloperProtocol.MAX_RESPONSE_CHARS)
        assertTrue(response.contains("\\\"status\\\":\\\"UNKNOWN\\\""))
        assertTrue(response.contains("\\\"truncated\\\":true"))
    }

}
