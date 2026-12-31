package com.shouter.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class CancellableCallbackSlotTest {
    @Test fun replacingCallbackRemovesAndInvalidatesThePreviousRunnable() {
        val removed = mutableListOf<Runnable>()
        val slot = CancellableCallbackSlot()
        val first = Runnable { }
        val second = Runnable { }

        val firstToken = slot.replacePending { removed += it }
        slot.track(firstToken, first)
        assertTrue(slot.isCurrent(firstToken, first))

        val secondToken = slot.replacePending { removed += it }
        slot.track(secondToken, second)

        assertEquals(1, removed.size)
        assertSame(first, removed.single())
        assertFalse(slot.isCurrent(firstToken, first))
        assertTrue(slot.isCurrent(secondToken, second))
    }

    @Test fun staleCallbackCannotClearItsReplacement() {
        val removed = mutableListOf<Runnable>()
        val slot = CancellableCallbackSlot()
        val first = Runnable { }
        val second = Runnable { }

        val firstToken = slot.replacePending { removed += it }
        slot.track(firstToken, first)
        val secondToken = slot.replacePending { removed += it }
        slot.track(secondToken, second)

        slot.clear(first)

        assertFalse(slot.isCurrent(firstToken, first))
        assertTrue(slot.isCurrent(secondToken, second))
        assertEquals(1, removed.size)
    }

    @Test fun cancelRemovesPendingCallbackAndInvalidatesItsToken() {
        val removed = mutableListOf<Runnable>()
        val slot = CancellableCallbackSlot()
        val callback = Runnable { }

        val token = slot.replacePending { removed += it }
        slot.track(token, callback)
        slot.cancel { removed += it }

        assertEquals(1, removed.size)
        assertSame(callback, removed.single())
        assertFalse(slot.isCurrent(token, callback))
    }

    @Test fun cancellingEmptySlotStillInvalidatesPreviouslyIssuedTokens() {
        val slot = CancellableCallbackSlot()
        val callback = Runnable { }
        val token = slot.replacePending { }
        slot.track(token, callback)

        slot.clear(callback)
        slot.cancel { }

        assertFalse(slot.isCurrent(token, callback))
    }

    @Test fun staleRegistrationCannotReplaceCurrentCallback() {
        val slot = CancellableCallbackSlot()
        val first = Runnable { }
        val second = Runnable { }
        val firstToken = slot.replacePending { }
        val secondToken = slot.replacePending { }
        slot.track(secondToken, second)
        slot.track(firstToken, first)

        assertTrue(slot.isCurrent(secondToken, second))
        assertFalse(slot.isCurrent(firstToken, first))
    }
}
