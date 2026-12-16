package org.hei.shouter.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ShouterCommandProcessorTest {
    private class MutableClearanceGate(var cleared: Boolean = false) : OwnerClearanceGate {
        override fun consumeExplicitOwnerClearance(): Boolean = cleared.also { cleared = false }
    }

    @Test fun imDeactivatingRequestsExactPayloadWithoutChangingLifecycleState() {
        val processor = ShouterCommandProcessor(MutableClearanceGate())
        assertEquals(
            ShouterExecutionResult.ReactivationRequested("Wake up and read"),
            processor.process("Shouter-ImDeactivating")
        )
        assertFalse(processor.isPausedForOwner)
    }

    @Test fun notifyOwnerRequestsNotificationAndPausesSubsequentCommands() {
        val processor = ShouterCommandProcessor(MutableClearanceGate())
        assertEquals(
            ShouterExecutionResult.OwnerNotificationRequested(true),
            processor.process("Please review Shouter-NotifyOwner")
        )
        assertTrue(processor.isPausedForOwner)
        assertEquals(
            ShouterExecutionResult.CommandSuppressedWhilePaused(ShouterAction.REACTIVATE),
            processor.process("Shouter-ImDeactivating")
        )
    }

    @Test fun notifyButContinueRequestsNotificationWithoutPausing() {
        val processor = ShouterCommandProcessor(MutableClearanceGate())
        assertEquals(
            ShouterExecutionResult.OwnerNotificationRequested(false),
            processor.process("Shouter-NotifyButContinue")
        )
        assertFalse(processor.isPausedForOwner)
        assertEquals(
            ShouterExecutionResult.ReactivationRequested("Wake up and read"),
            processor.process("Shouter-ImDeactivating")
        )
    }

    @Test fun notifyButContinueDoesNotClearAnExistingOwnerPause() {
        val processor = ShouterCommandProcessor(MutableClearanceGate())
        processor.process("Shouter-NotifyOwner")
        assertTrue(processor.isPausedForOwner)

        assertEquals(
            ShouterExecutionResult.CommandSuppressedWhilePaused(ShouterAction.NOTIFY_OWNER_CONTINUE),
            processor.process("Shouter-NotifyButContinue")
        )
        assertTrue(processor.isPausedForOwner)
    }

    @Test fun pausePersistsWithoutExplicitOwnerClearance() {
        val gate = MutableClearanceGate()
        val processor = ShouterCommandProcessor(gate)
        processor.process("Shouter-NotifyOwner")

        repeat(3) {
            assertTrue(
                processor.process("Shouter-ImDeactivating") is
                    ShouterExecutionResult.CommandSuppressedWhilePaused
            )
        }
        assertTrue(processor.isPausedForOwner)
    }

    @Test fun explicitOwnerClearanceReleasesPauseAndAllowsNextCommand() {
        val gate = MutableClearanceGate()
        val processor = ShouterCommandProcessor(gate)
        processor.process("Shouter-NotifyOwner")
        gate.cleared = true

        assertEquals(
            ShouterExecutionResult.ReactivationRequested("Wake up and read"),
            processor.process("Shouter-ImDeactivating")
        )
        assertFalse(processor.isPausedForOwner)
        assertFalse("Owner clearance must be consumed once", gate.cleared)

        processor.process("Shouter-NotifyOwner")
        assertTrue(processor.isPausedForOwner)
        assertTrue(
            processor.process("Shouter-ImDeactivating") is
                ShouterExecutionResult.CommandSuppressedWhilePaused
        )
    }

    @Test fun ordinaryTextAndNonTerminalCommandMentionsDoNothing() {
        val processor = ShouterCommandProcessor(MutableClearanceGate())
        assertEquals(ShouterExecutionResult.NoCommand, processor.process("ordinary response"))
        assertEquals(
            ShouterExecutionResult.NoCommand,
            processor.process("Shouter-NotifyOwner is mentioned, but is not terminal text")
        )
        assertFalse(processor.isPausedForOwner)
    }

    @Test fun malformedAttachedCommandFailsClosed() {
        val processor = ShouterCommandProcessor(MutableClearanceGate())
        assertEquals(ShouterExecutionResult.NoCommand, processor.process("bodyShouter-NotifyOwner"))
        assertFalse(processor.isPausedForOwner)
    }
}
