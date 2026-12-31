package com.shouter.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class OwnedAccessibilityCandidatesTest {
    @Test fun releasesEveryCandidateExceptTheTransferredOne() {
        val first = Any()
        val selected = Any()
        val third = Any()
        val owned = mutableListOf(first, selected, third)
        val released = mutableListOf<Any>()

        val result = withOwnedAccessibilityCandidates(owned, { released += it }) { transfer ->
            transfer(selected)
            "selected"
        }

        assertEquals("selected", result)
        assertEquals(listOf(first, third), released)
        assertTrue(owned.isEmpty())
    }

    @Test fun releasesAllCandidatesWhenTraversalThrows() {
        val first = Any()
        val second = Any()
        val owned = mutableListOf(first, second)
        val released = mutableListOf<Any>()
        val failure = IllegalStateException("accessibility traversal failed")

        val thrown = runCatching {
            withOwnedAccessibilityCandidates(owned, { released += it }) {
                throw failure
            }
        }.exceptionOrNull()

        assertSame(failure, thrown)
        assertEquals(listOf(first, second), released)
        assertTrue(owned.isEmpty())
    }

    @Test fun cleanupFailureDoesNotPreventReleaseOfRemainingCandidates() {
        val first = Any()
        val second = Any()
        val third = Any()
        val owned = mutableListOf(first, second, third)
        val released = mutableListOf<Any>()

        withOwnedAccessibilityCandidates(owned, { candidate ->
            if (candidate === second) throw IllegalStateException("stale node")
            released += candidate
        }) { Unit }

        assertEquals(listOf(first, third), released)
        assertTrue(owned.isEmpty())
    }

    @Test fun transferredCandidateIsNotReleasedWhenCleanupRuns() {
        val selected = Any()
        val owned = mutableListOf(selected)
        var releaseCount = 0

        val result = withOwnedAccessibilityCandidates(owned, { releaseCount++ }) { transfer ->
            transfer(selected)
            selected
        }

        assertSame(selected, result)
        assertEquals(0, releaseCount)
        assertTrue(owned.isEmpty())
    }
}
