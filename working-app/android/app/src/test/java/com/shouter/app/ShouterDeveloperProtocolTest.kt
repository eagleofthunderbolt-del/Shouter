package com.shouter.app

import org.junit.Assert.*
import org.junit.Test

class ShouterDeveloperProtocolTest {
    @Test fun parsesOnlyKnownDeveloperCommandsWithV4Uuid() {
        val id = "90e60ee9-a943-445d-ac33-9f9aaa02f0d4"
        val parsed = ShouterDeveloperProtocol.parseRequests(
            "ordinary text\n//Shouter-Dev id=$id command=full_status\n//Shouter-Dev id=90e60ee9-a943-445d-ac33-9f9aaa02f0d5 command=unknown"
        )
        assertEquals(1, parsed.size)
        assertEquals(id, parsed.single().id)
        assertEquals(ShouterDeveloperProtocol.Command.FULL_STATUS, parsed.single().command)
    }

    @Test fun rejectsNonV4AndMalformedIdentifiers() {
        val invalid = "90e60ee9-a943-145d-ac33-9f9aaa02f0d4"
        assertTrue(
            ShouterDeveloperProtocol.parseRequests(
                "//Shouter-Dev id=$invalid command=full_status\n//Shouter-Dev id=not-a-uuid command=full_status"
            ).isEmpty()
        )
    }

    @Test fun duplicateIdsAreReturnedOnlyOncePerSnapshot() {
        val id = "90e60ee9-a943-445d-ac33-9f9aaa02f0d4"
        val line = "//Shouter-Dev id=$id command=inspect_logs"
        assertEquals(1, ShouterDeveloperProtocol.parseRequests("$line\n$line").size)
    }

    @Test fun developerMarkersDoNotParseAsUserCommands() {
        val id = "90e60ee9-a943-445d-ac33-9f9aaa02f0d4"
        assertNull(CommandParser.parse("//Shouter-Dev id=$id command=full_status"))
    }

    @Test fun selectsNextUnreservedRequestInsteadOfStallingOnOldMarker() {
        val firstId = "90e60ee9-a943-445d-ac33-9f9aaa02f0d4"
        val secondId = "90e60ee9-a943-445d-ac33-9f9aaa02f0d5"
        val requests = ShouterDeveloperProtocol.parseRequests(
            "//Shouter-Dev id=$firstId command=full_status\n" +
                "//Shouter-Dev id=$secondId command=inspect_memory"
        )
        val next = ShouterDeveloperProtocol.firstUnreserved(requests, setOf(firstId))
        assertEquals(secondId, next?.id)
    }

    @Test fun unknownComposerAndSendEvidenceDoesNotReportOk() {
        assertEquals(
            ShouterDeveloperProtocol.Status.UNKNOWN,
            ShouterDeveloperProtocol.statusFor(
                ShouterDeveloperProtocol.Command.INSPECT_COMPOSER,
                mapOf("composer_state" to "NOT_FOUND")
            )
        )
        assertEquals(
            ShouterDeveloperProtocol.Status.UNKNOWN,
            ShouterDeveloperProtocol.statusFor(
                ShouterDeveloperProtocol.Command.INSPECT_SEND,
                mapOf("send_state" to "AMBIGUOUS")
            )
        )
    }

    @Test fun successfulComposerAndSelfTestReportOk() {
        assertEquals(
            ShouterDeveloperProtocol.Status.OK,
            ShouterDeveloperProtocol.statusFor(
                ShouterDeveloperProtocol.Command.INSPECT_COMPOSER,
                mapOf("composer_state" to "UNIQUE_CANDIDATE")
            )
        )
        assertEquals(
            ShouterDeveloperProtocol.Status.OK,
            ShouterDeveloperProtocol.statusFor(
                ShouterDeveloperProtocol.Command.RUN_SELF_TEST,
                mapOf("result" to "PASS")
            )
        )
    }

    @Test fun failedSelfTestReportsFail() {
        assertEquals(
            ShouterDeveloperProtocol.Status.FAIL,
            ShouterDeveloperProtocol.statusFor(
                ShouterDeveloperProtocol.Command.RUN_SELF_TEST,
                mapOf("result" to "FAIL")
            )
        )
    }

    @Test fun responseIsBoundedJsonAndKeepsRequestCorrelation() {
        val request = ShouterDeveloperProtocol.Request(
            "90e60ee9-a943-445d-ac33-9f9aaa02f0d4",
            ShouterDeveloperProtocol.Command.INSPECT_LOGS
        )
        val response = ShouterDeveloperProtocol.responseJson(
            request,
            ShouterDeveloperProtocol.Status.OK,
            mapOf("state" to "running", "quote" to "a \"quoted\" value"),
            capturedAt = "2026-12-23T12:00:00Z"
        )
        assertTrue(response.startsWith("{"))
        assertTrue(response.endsWith("}"))
        assertTrue(response.contains("\"request_id\":\"90e60ee9-a943-445d-ac33-9f9aaa02f0d4\""))
        assertTrue(response.contains("\"status\":\"OK\""))
        assertTrue(response.contains("a \\\"quoted\\\" value"))
        assertTrue(response.length <= ShouterDeveloperProtocol.MAX_RESPONSE_CHARS)
    }

    @Test fun requestLedgerRejectsDuplicatesAndCachesCompletion() {
        val ledger = ShouterDeveloperRequestLedger(capacity = 2)
        val id = "90e60ee9-a943-445d-ac33-9f9aaa02f0d4"
        assertTrue(ledger.reserve(id))
        assertFalse(ledger.reserve(id))
        assertTrue(ledger.isInProgress(id))
        ledger.complete(id, "{\"status\":\"OK\"}")
        assertEquals("{\"status\":\"OK\"}", ledger.cachedResponse(id))
    }

    @Test fun requestLedgerRemainsBounded() {
        val ledger = ShouterDeveloperRequestLedger(capacity = 2)
        assertTrue(ledger.reserve("one"))
        assertTrue(ledger.reserve("two"))
        assertTrue(ledger.reserve("three"))
        assertFalse(ledger.isInProgress("one"))
        assertTrue(ledger.isInProgress("three"))
    }
}
