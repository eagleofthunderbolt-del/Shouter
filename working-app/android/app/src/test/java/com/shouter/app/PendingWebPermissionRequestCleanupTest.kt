package com.shouter.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PendingWebPermissionRequestCleanupTest {
    private data class Owner(val name: String)

    @Test
    fun cleanupRemovesOnlyRequestsOwnedByTheExactWebViewInstance() {
        val owner = Owner("panel")
        val equalButDifferentOwner = Owner("panel")
        val otherOwner = Owner("other")
        val pending = linkedMapOf(
            4100 to PendingWebPermissionRequest("first", "profile-a", owner),
            4101 to PendingWebPermissionRequest("equal-but-different", "profile-a", equalButDifferentOwner),
            4102 to PendingWebPermissionRequest("other", "profile-b", otherOwner),
            4103 to PendingWebPermissionRequest("second", "profile-a", owner)
        )
        val cancelled = mutableListOf<String>()

        cancelPendingWebPermissionRequests(pending, owner) { cancelled += it }

        assertEquals(listOf("first", "second"), cancelled)
        assertEquals(setOf(4101, 4102), pending.keys)
        assertFalse(pending.containsKey(4100))
        assertFalse(pending.containsKey(4103))
        assertTrue(pending[4101]?.owner === equalButDifferentOwner)
    }

    @Test
    fun cleanupRemovesEntryEvenWhenWebViewCancellationThrows() {
        val owner = Owner("panel")
        val pending = linkedMapOf(
            4100 to PendingWebPermissionRequest("stale", "profile-a", owner),
            4101 to PendingWebPermissionRequest("live", "profile-a", owner)
        )
        val cancelled = mutableListOf<String>()

        cancelPendingWebPermissionRequests(pending, owner) { request ->
            cancelled += request
            if (request == "stale") throw IllegalStateException("already cancelled")
        }

        assertEquals(listOf("stale", "live"), cancelled)
        assertTrue(pending.isEmpty())
    }

    @Test
    fun cleanupIsIdempotentAndLeavesUnrelatedRequestsAvailable() {
        val owner = Owner("panel")
        val otherOwner = Owner("other")
        val pending = linkedMapOf(
            4100 to PendingWebPermissionRequest("owned", "profile-a", owner),
            4101 to PendingWebPermissionRequest("unrelated", "profile-b", otherOwner)
        )
        val cancelled = mutableListOf<String>()

        cancelPendingWebPermissionRequests(pending, owner) { cancelled += it }
        cancelPendingWebPermissionRequests(pending, owner) { cancelled += it }

        assertEquals(listOf("owned"), cancelled)
        assertEquals(setOf(4101), pending.keys)
    }
}
