package com.shouter.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.UUID

class DeveloperCommandProtocolTest {
    @Before fun reset() = DeveloperCommandProtocol.clearRecentRequestsForTest()

    @Test fun parsesDedicatedDeveloperMarker() {
        val id = UUID.randomUUID().toString()
        val parsed = DeveloperCommandProtocol.parseRequestLine(
            "//Shouter-Dev id=$id command=inspect_browser issued_at=1000000 permission=READ",
            1_000_001L
        )
        assertTrue(parsed is DeveloperCommandProtocol.Validation.Accepted)
    }

    @Test fun rejectsMalformedDeveloperMarker() {
        val parsed = DeveloperCommandProtocol.parseRequestLine(
            "//Shouter-Dev id=not-a-uuid command=inspect_browser",
            1_000_001L
        )
        assertEquals(
            DeveloperCommandProtocol.Validation.Rejected("INVALID_REQUEST_FORMAT"),
            parsed
        )
    }

    @Test fun acceptsAllowlistedReadCommandWithUuidV4() {
        val id = UUID.randomUUID().toString()
        val result = DeveloperCommandProtocol.validateAndReserve(
            id, "inspect_browser", 1_000_000L, "READ", 1_000_001L
        )
        assertTrue(result is DeveloperCommandProtocol.Validation.Accepted)
    }

    @Test fun rejectsUserFacingCommandAndUnknownNames() {
        val result = DeveloperCommandProtocol.validateAndReserve(
            UUID.randomUUID().toString(), "ImDeactivating", 1_000_000L, "READ", 1_000_001L
        )
        assertEquals(
            DeveloperCommandProtocol.Validation.Rejected("UNKNOWN_COMMAND"),
            result
        )
    }

    @Test fun rejectsDuplicateRequestIds() {
        val id = UUID.randomUUID().toString()
        DeveloperCommandProtocol.validateAndReserve(id, "full_status", 1_000_000L, "READ", 1_000_001L)
        val second = DeveloperCommandProtocol.validateAndReserve(id, "full_status", 1_000_000L, "READ", 1_000_001L)
        assertEquals(
            DeveloperCommandProtocol.Validation.Rejected("DUPLICATE_REQUEST"),
            second
        )
    }

    @Test fun rejectsInsufficientPermissionAndExpiredRequests() {
        val insufficient = DeveloperCommandProtocol.validateAndReserve(
            UUID.randomUUID().toString(), "run_self_test", 1_000_000L, "READ", 1_000_001L
        )
        assertEquals(DeveloperCommandProtocol.Validation.Rejected("INSUFFICIENT_PERMISSION"), insufficient)

        val expired = DeveloperCommandProtocol.validateAndReserve(
            UUID.randomUUID().toString(), "full_status", 1L, "READ", 1_000_000L
        )
        assertEquals(DeveloperCommandProtocol.Validation.Rejected("REQUEST_EXPIRED"), expired)
    }

    @Test fun boundsPayloadAndStripsControlCharacters() {
        val id = UUID.randomUUID().toString()
        val bounded = DeveloperCommandProtocol.bounded(
            DeveloperCommandProtocol.Response(
                id, 1L, DeveloperCommandProtocol.Status.UNKNOWN,
                mapOf("state\n" to "x".repeat(30_000) + "\u0000")
            )
        )
        assertTrue(bounded.payload.values.sumOf { it.length } <= DeveloperCommandProtocol.MAX_RESPONSE_BYTES)
        assertTrue(bounded.payload.keys.none { it.any(Char::isISOControl) })
        assertTrue(bounded.payload.values.none { it.any(Char::isISOControl) })
    }

    @Test fun retainsBoundedDuplicateHistory() {
        repeat(DeveloperCommandProtocol.MAX_RECENT_REQUESTS + 2) {
            DeveloperCommandProtocol.validateAndReserve(
                UUID.randomUUID().toString(), "full_status", 1_000_000L, "READ", 1_000_001L
            )
        }
        val id = UUID.randomUUID().toString()
        assertTrue(DeveloperCommandProtocol.validateAndReserve(
            id, "full_status", 1_000_000L, "READ", 1_000_001L
        ) is DeveloperCommandProtocol.Validation.Accepted)
    }
}
