package com.shouter.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class AccessibilityRootOwnershipTest {
    private data class OwnedNode(var releaseCount: Int = 0)

    @Test fun releasesAfterNormalReturn() {
        val node = OwnedNode()
        val result = withOwnedRoot(node, { it.releaseCount++ }) { "result" }
        assertEquals("result", result)
        assertEquals(1, node.releaseCount)
    }

    @Test fun releasesAfterEveryActivationResult() {
        listOf(ActivationResult.SENT, ActivationResult.FAILED, ActivationResult.PENDING).forEach { outcome ->
            val node = OwnedNode()
            val result = withOwnedRoot(node, { it.releaseCount++ }) { outcome }
            assertSame(outcome, result)
            assertEquals(1, node.releaseCount)
        }
    }

    @Test fun releasesWhenContinuationInspectionThrows() {
        val node = OwnedNode()
        val failure = IllegalStateException("continuation inspection")
        val thrown = runCatching {
            withOwnedRoot(node, { it.releaseCount++ }) { throw failure }
        }.exceptionOrNull()
        assertSame(failure, thrown)
        assertEquals(1, node.releaseCount)
    }

    @Test fun preservesPrimaryFailureWhenReleaseAlsoThrows() {
        val node = OwnedNode()
        val primary = IllegalStateException("action")
        val cleanup = IllegalArgumentException("release")
        val thrown = runCatching {
            withOwnedRoot(node, { it.releaseCount++; throw cleanup }) { throw primary }
        }.exceptionOrNull()
        assertSame(primary, thrown)
        assertEquals(1, node.releaseCount)
        assertEquals(1, primary.suppressed.size)
        assertSame(cleanup, primary.suppressed[0])
    }

    @Test fun propagatesReleaseFailureAfterSuccessfulAction() {
        val node = OwnedNode()
        val cleanup = IllegalStateException("release")
        val thrown = runCatching {
            withOwnedRoot(node, { it.releaseCount++; throw cleanup }) { Unit }
        }.exceptionOrNull()
        assertSame(cleanup, thrown)
        assertEquals(1, node.releaseCount)
    }

    @Test fun doesNotSelfSuppressIdenticalFailures() {
        val node = OwnedNode()
        val failure = IllegalStateException("same")
        val thrown = runCatching {
            withOwnedRoot(node, { throw failure }) { throw failure }
        }.exceptionOrNull()
        assertSame(failure, thrown)
        assertTrue(failure.suppressed.isEmpty())
    }
}
