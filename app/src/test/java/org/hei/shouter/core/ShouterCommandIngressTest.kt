package org.hei.shouter.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ShouterCommandIngressTest {
    private class MutableClearanceGate(var cleared: Boolean = false) : OwnerClearanceGate {
        override fun consumeExplicitOwnerClearance(): Boolean = cleared.also { cleared = false }
    }

    private fun observation(
        text: String,
        completion: ShouterObservationDisposition = ShouterObservationDisposition.CONFIRMED,
        finality: ShouterObservationDisposition = ShouterObservationDisposition.CONFIRMED
    ) = TerminalCommandObservation(
        source = ShouterObservationSource.TEST,
        responseText = text,
        responseCompletion = completion,
        terminalFinality = finality
    )

    private fun ingress(gate: MutableClearanceGate = MutableClearanceGate()) =
        ShouterCommandIngress(gate)

    @Test fun v01_confirmedReactivationProducesExactPayloadWithoutPause() {
        val ingress = ingress()
        assertEquals(
            ShouterIngressResult.Processed(
                ShouterObservationSource.TEST,
                ShouterExecutionResult.ReactivationRequested("Wake up and read")
            ),
            ingress.accept(observation("Shouter-ImDeactivating"))
        )
        assertFalse(ingress.isPausedForOwner)
    }

    @Test fun v02_confirmedNotifyOwnerRequestsNotificationAndEntersPause() {
        val ingress = ingress()
        assertEquals(
            ShouterIngressResult.Processed(
                ShouterObservationSource.TEST,
                ShouterExecutionResult.OwnerNotificationRequested(true)
            ),
            ingress.accept(observation("Shouter-NotifyOwner"))
        )
        assertTrue(ingress.isPausedForOwner)
    }

    @Test fun v03_confirmedNotifyButContinueRequestsNotificationWithoutPause() {
        val ingress = ingress()
        assertEquals(
            ShouterIngressResult.Processed(
                ShouterObservationSource.TEST,
                ShouterExecutionResult.OwnerNotificationRequested(false)
            ),
            ingress.accept(observation("Shouter-NotifyButContinue"))
        )
        assertFalse(ingress.isPausedForOwner)
    }

    @Test fun v04_incompleteGenerationFailsClosed() {
        val ingress = ingress()
        assertEquals(
            ShouterIngressResult.NotConfirmed(ShouterObservationSource.TEST),
            ingress.accept(
                observation("Shouter-NotifyOwner", completion = ShouterObservationDisposition.NOT_CONFIRMED)
            )
        )
        assertFalse(ingress.isPausedForOwner)
    }

    @Test fun v05_unconfirmedTerminalFinalityFailsClosed() {
        val ingress = ingress()
        assertEquals(
            ShouterIngressResult.NotConfirmed(ShouterObservationSource.TEST),
            ingress.accept(
                observation("Shouter-NotifyOwner", finality = ShouterObservationDisposition.NOT_CONFIRMED)
            )
        )
        assertFalse(ingress.isPausedForOwner)
    }

    @Test fun v06_ambiguousCompletionFailsClosed() {
        assertEquals(
            ShouterIngressResult.Ambiguous(ShouterObservationSource.TEST),
            ingress().accept(
                observation("Shouter-NotifyOwner", completion = ShouterObservationDisposition.AMBIGUOUS)
            )
        )
    }

    @Test fun v07_ambiguousFinalityFailsClosed() {
        assertEquals(
            ShouterIngressResult.Ambiguous(ShouterObservationSource.TEST),
            ingress().accept(
                observation("Shouter-NotifyOwner", finality = ShouterObservationDisposition.AMBIGUOUS)
            )
        )
    }

    @Test fun v08_confirmedOrdinaryResponseHasNoCommand() {
        assertEquals(
            ShouterIngressResult.NoCommand(ShouterObservationSource.TEST),
            ingress().accept(observation("Ordinary response"))
        )
    }

    @Test fun v09_nonTerminalCommandMentionHasNoAction() {
        assertEquals(
            ShouterIngressResult.NoCommand(ShouterObservationSource.TEST),
            ingress().accept(observation("Shouter-NotifyOwner followed by more prose"))
        )
    }

    @Test fun v10_attachedCommandFailsClosed() {
        assertEquals(
            ShouterIngressResult.NoCommand(ShouterObservationSource.TEST),
            ingress().accept(observation("bodyShouter-NotifyOwner"))
        )
    }

    @Test fun v11_pausedIngressSuppressesSubsequentCommandWithoutClearance() {
        val ingress = ingress()
        ingress.accept(observation("Shouter-NotifyOwner"))

        assertEquals(
            ShouterIngressResult.Processed(
                ShouterObservationSource.TEST,
                ShouterExecutionResult.CommandSuppressedWhilePaused(ShouterAction.REACTIVATE)
            ),
            ingress.accept(observation("Shouter-ImDeactivating"))
        )
        assertTrue(ingress.isPausedForOwner)
    }

    @Test fun v12_notifyButContinueCannotClearAnExistingPause() {
        val ingress = ingress()
        ingress.accept(observation("Shouter-NotifyOwner"))

        assertEquals(
            ShouterIngressResult.Processed(
                ShouterObservationSource.TEST,
                ShouterExecutionResult.CommandSuppressedWhilePaused(ShouterAction.NOTIFY_OWNER_CONTINUE)
            ),
            ingress.accept(observation("Shouter-NotifyButContinue"))
        )
        assertTrue(ingress.isPausedForOwner)
    }

    @Test fun v13_explicitOwnerClearanceReleasesPauseOnce() {
        val gate = MutableClearanceGate()
        val ingress = ingress(gate)
        ingress.accept(observation("Shouter-NotifyOwner"))
        gate.cleared = true

        assertEquals(
            ShouterIngressResult.Processed(
                ShouterObservationSource.TEST,
                ShouterExecutionResult.ReactivationRequested("Wake up and read")
            ),
            ingress.accept(observation("Shouter-ImDeactivating"))
        )
        assertFalse(ingress.isPausedForOwner)
        assertFalse(gate.cleared)
    }

    @Test fun pauseRemainsLatchedAcrossMultipleConfirmedCommandsWithoutClearance() {
        val ingress = ingress()
        ingress.accept(observation("Shouter-NotifyOwner"))

        repeat(3) {
            assertTrue(
                (ingress.accept(observation("Shouter-ImDeactivating")) as ShouterIngressResult.Processed)
                    .result is ShouterExecutionResult.CommandSuppressedWhilePaused
            )
        }
        assertTrue(ingress.isPausedForOwner)
    }
}
