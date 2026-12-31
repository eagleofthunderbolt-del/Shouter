package com.shouter.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class AccessibilityRootOwnershipTest {
    private data class FakeNode(val packageName: String, var releases: Int = 0)
    private data class FakeWindow(val id: Int, val rootFactory: () -> FakeNode?) {
        var rootCalls: Int = 0
        fun root(): FakeNode? {
            rootCalls++
            return rootFactory()
        }
    }

    private fun select(windows: List<FakeWindow>, preferred: Int = -1): FakeNode? =
        acquirePreferredOrFirstMatchingRoot(
            windows = windows,
            preferredWindowId = preferred,
            packageName = "target",
            windowIdOf = { it.id },
            rootOf = { it.root() },
            packageNameOf = { it.packageName },
            releaseNode = { it.releases++ }
        )

    @Test fun preferredMatchTransfersRoot() {
        val node = FakeNode("target")
        val window = FakeWindow(7) { node }
        assertSame(node, select(listOf(window), 7))
        assertEquals(1, window.rootCalls)
        assertEquals(0, node.releases)
    }

    @Test fun preferredWrongPackageReleasesAndDoesNotFallback() {
        val wrong = FakeNode("other")
        val fallback = FakeNode("target")
        val preferred = FakeWindow(7) { wrong }
        val other = FakeWindow(8) { fallback }
        assertNull(select(listOf(preferred, other), 7))
        assertEquals(1, wrong.releases)
        assertEquals(0, other.rootCalls)
    }

    @Test fun preferredNullRootDoesNotFallback() {
        val fallback = FakeNode("target")
        val preferred = FakeWindow(7) { null }
        val other = FakeWindow(8) { fallback }
        assertNull(select(listOf(preferred, other), 7))
        assertEquals(0, other.rootCalls)
    }

    @Test fun preferredRootAcquisitionExceptionPropagates() {
        val failure = IllegalStateException("root")
        val preferred = FakeWindow(7) { throw failure }
        assertSame(failure, runCatching { select(listOf(preferred), 7) }.exceptionOrNull())
        assertEquals(1, preferred.rootCalls)
    }

    @Test fun fallbackMismatchThenMatchReleasesProbeAndTransfersMatch() {
        val wrong = FakeNode("other")
        val match = FakeNode("target")
        val first = FakeWindow(1) { wrong }
        val second = FakeWindow(2) { match }
        assertSame(match, select(listOf(first, second)))
        assertEquals(1, wrong.releases)
        assertEquals(0, match.releases)
        assertEquals(1, first.rootCalls)
        assertEquals(1, second.rootCalls)
    }

    @Test fun fallbackAllMismatchReleasesEveryProbe() {
        val a = FakeNode("a")
        val b = FakeNode("b")
        assertNull(select(listOf(FakeWindow(1) { a }, FakeWindow(2) { b })))
        assertEquals(1, a.releases)
        assertEquals(1, b.releases)
    }

    @Test fun fallbackNullRootContinues() {
        val match = FakeNode("target")
        val first = FakeWindow(1) { null }
        val second = FakeWindow(2) { match }
        assertSame(match, select(listOf(first, second)))
        assertEquals(1, first.rootCalls)
        assertEquals(1, second.rootCalls)
    }

    @Test fun noWindowsReturnsNull() {
        assertNull(select(emptyList()))
    }

    @Test fun packageInspectionExceptionReleasesProbe() {
        val node = FakeNode("target")
        val failure = IllegalArgumentException("package")
        val thrown = runCatching {
            acquirePreferredOrFirstMatchingRoot(
                windows = listOf(1),
                preferredWindowId = 1,
                packageName = "target",
                windowIdOf = { it },
                rootOf = { node },
                packageNameOf = { throw failure },
                releaseNode = { it.releases++ }
            )
        }.exceptionOrNull()
        assertSame(failure, thrown)
        assertEquals(1, node.releases)
    }

    @Test fun sendActivationSentReleasesCallerRoot() {
        val node = FakeNode("target")
        assertSame(ActivationResult.SENT, withOwnedRoot(node, { it.releases++ }) { ActivationResult.SENT })
        assertEquals(1, node.releases)
    }

    @Test fun sendActivationFailedReleasesCallerRoot() {
        val node = FakeNode("target")
        assertSame(ActivationResult.FAILED, withOwnedRoot(node, { it.releases++ }) { ActivationResult.FAILED })
        assertEquals(1, node.releases)
    }

    @Test fun sendActivationPendingReleasesCallerRoot() {
        val node = FakeNode("target")
        assertSame(ActivationResult.PENDING, withOwnedRoot(node, { it.releases++ }) { ActivationResult.PENDING })
        assertEquals(1, node.releases)
    }

    @Test fun sendActivationExceptionReleasesCallerRoot() {
        val node = FakeNode("target")
        val failure = IllegalStateException("activation")
        val thrown = runCatching {
            withOwnedRoot(node, { it.releases++ }) { throw failure }
        }.exceptionOrNull()
        assertSame(failure, thrown)
        assertEquals(1, node.releases)
    }

    @Test fun packageInspectionFailureRemainsPrimaryWhenReleaseFails() {
        val node = FakeNode("target")
        val primary = IllegalArgumentException("package")
        val cleanup = IllegalStateException("release")
        val thrown = runCatching {
            acquirePreferredOrFirstMatchingRoot(
                windows = listOf(1),
                preferredWindowId = 1,
                packageName = "target",
                windowIdOf = { it },
                rootOf = { node },
                packageNameOf = { throw primary },
                releaseNode = { it.releases++; throw cleanup }
            )
        }.exceptionOrNull()
        assertSame(primary, thrown)
        assertEquals(1, primary.suppressed.size)
        assertSame(cleanup, primary.suppressed[0])
        assertEquals(1, node.releases)
    }

    @Test fun actionFailureRemainsPrimaryWhenReleaseFails() {
        val node = FakeNode("target")
        val primary = IllegalStateException("action")
        val cleanup = IllegalArgumentException("release")
        val thrown = runCatching {
            withOwnedRoot(node, { it.releases++; throw cleanup }) { throw primary }
        }.exceptionOrNull()
        assertSame(primary, thrown)
        assertEquals(1, primary.suppressed.size)
        assertSame(cleanup, primary.suppressed[0])
        assertEquals(1, node.releases)
    }

    @Test fun releaseFailurePropagatesWhenActionSucceeds() {
        val node = FakeNode("target")
        val cleanup = IllegalStateException("release")
        val thrown = runCatching {
            withOwnedRoot(node, { it.releases++; throw cleanup }) { "done" }
        }.exceptionOrNull()
        assertSame(cleanup, thrown)
        assertEquals(1, node.releases)
    }

    @Test fun identicalActionAndCleanupFailureIsNotSelfSuppressed() {
        val node = FakeNode("target")
        val failure = IllegalStateException("same")
        val thrown = runCatching {
            withOwnedRoot(node, { throw failure }) { throw failure }
        }.exceptionOrNull()
        assertSame(failure, thrown)
        assertTrue(failure.suppressed.isEmpty())
    }
}
