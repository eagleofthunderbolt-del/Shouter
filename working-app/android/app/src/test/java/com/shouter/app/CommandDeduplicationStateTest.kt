package com.shouter.app

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CommandDeduplicationStateTest {
    @Test fun newlyObservedCommandIsNotHandled() {
        val state = CommandDeduplicationState()
        assertFalse(state.isHandled("command-1"))
    }

    @Test fun handledCommandRemainsHandledWhenMarkedMoreThanOnce() {
        val state = CommandDeduplicationState()

        state.markHandled("command-1")
        state.markHandled("command-1")

        assertTrue(state.isHandled("command-1"))
    }

    @Test fun duplicateIsLoggedOnlyOnceAfterCommandWasHandled() {
        val state = CommandDeduplicationState()

        assertFalse(state.markDuplicateLogged("command-1"))
        state.markHandled("command-1")

        assertTrue(state.markDuplicateLogged("command-1"))
        assertFalse(state.markDuplicateLogged("command-1"))
        assertTrue(state.isHandled("command-1"))
    }

    @Test fun duplicateLogStateIsIndependentPerCommand() {
        val state = CommandDeduplicationState()
        state.markHandled("command-1")
        state.markHandled("command-2")

        assertTrue(state.markDuplicateLogged("command-1"))
        assertTrue(state.markDuplicateLogged("command-2"))
        assertFalse(state.markDuplicateLogged("command-1"))
        assertFalse(state.markDuplicateLogged("command-2"))
    }

    @Test fun clearReleasesAllDeduplicationState() {
        val state = CommandDeduplicationState()
        state.markHandled("command-1")
        state.markDuplicateLogged("command-1")

        state.clear()

        assertFalse(state.isHandled("command-1"))
        assertFalse(state.markDuplicateLogged("command-1"))
    }
}
