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
        ShouterCommandIngress(ShouterCommandProcessor(gate))

    @Test fun v01_confirmedReactivationProducesExactPayloadWithoutPause() {
        val processor = ShouterCommandProcessor(MutableClearanceGate())
        val result = ShouterCommandIngress(processor).accept(observation("Shouter-ImDeactivating"))
        assertEquals(
            ShouterIngressResult.Processed(
                ShouterObservationSource.TEST,
                ShouterExecutionResult.ReactivationRequested("Wake up and read")
            ),
            result
        )
        assertFalse(processor.isPausedForOwner)
    }

    @Test fun v02_confirmedNotifyOwnerRequestsNotificationAndEntersPause() {
        val processor = ShouterCommandProcessor(MutableClearanceGate())
        assertEquals(
            ShouterIngressResult.Processed(
                ShouterObservationSource.TEST,
                ShouterExecutionResult.OwnerNotificationRequested(true)
            ),
            ShouterCommandIngress(processor).accept(observation("Shouter-NotifyOwner"))
        )
        assertTrue(processor.isPausedForOwner)
    }

    @Test fun v03_confirmedNotifyButContinueRequestsNotificationWithoutPause() {
        val processor = ShouterCommandProcessor(MutableClearanceGate())
        assertEquals(
            ShouterIngressResult.Processed(
                ShouterObservationSource.TEST,
                ShouterExecutionResult.OwnerNotificationRequested(false)
            ),
            ShouterCommandIngress(processor).accept(observation("Shouter-NotifyButContinue"))
        )
        assertFalse(processor.isPausedForOwner)
    }

    @Test fun v04_incompleteGenerationFailsClosed() {
        val processor = ShouterCommandProcessor(MutableClearanceGate())
        assertEquals(
            ShouterIngressResult.NotConfirmed(ShouterObservationSource.TEST),
            ShouterCommandIngress(processor).accept(
                observation("Shouter-NotifyOwner", completion = ShouterObservationDisposition.NOT_CONFIRMED)
            )
        )
        assertFalse(processor.isPausedForOwner)
    }

    @Test fun v05_unconfirmedTerminalFinalityFailsClosed() {
        val processor = ShouterCommandProcessor(MutableClearanceGate())
        assertEquals(
            ShouterIngressResult.NotConfirmed(ShouterObservationSource.TEST),
            ShouterCommandIngress(processor).accept(
                observation("Shouter-NotifyOwner", finality = ShouterObservationDisposition.NOT_CONFIRMED)
            )
        )
        assertFalse(processor.isPausedForOwner)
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

    @Test fun v11_pausedProcessorSuppressesSubsequentCommandWithoutClearance() {
        val processor = ShouterCommandProcessor(MutableClearanceGate())
        val ingress = ShouterCommandIngress(processor)
        ingress.accept(observation("Shouter-NotifyOwner"))

        assertEquals(
            ShouterIngressResult.Processed(
                ShouterObservationSource.TEST,
                ShouterExecutionResult.CommandSuppressedWhilePaused(ShouterAction.REACTIVATE)
            ),
            ingress.accept(observation("Shouter-ImDeactivating"))
        )
        assertTrue(processor.isPausedForOwner)
    }

    @Test fun v12_notifyButContinueCannotClearAnExistingPause() {
        val processor = ShouterCommandProcessor(MutableClearanceGate())
        val ingress = ShouterCommandIngress(processor)
        ingress.accept(observation("Shouter-NotifyOwner"))

        assertEquals(
            ShouterIngressResult.Processed(
                ShouterObservationSource.TEST,
                ShouterExecutionResult.CommandSuppressedWhilePaused(ShouterAction.NOTIFY_OWNER_CONTINUE)
            ),
            ingress.accept(observation("Shouter-NotifyButContinue"))
        )
        assertTrue(processor.isPausedForOwner)
    }

    @Test fun v13_explicitOwnerClearanceReleasesPauseOnce() {
        val gate = MutableClearanceGate()
        val processor = ShouterCommandProcessor(gate)
        val ingress = ShouterCommandIngress(processor)
        ingress.accept(observation("Shouter-NotifyOwner"))
        gate.cleared = true

        assertEquals(
            ShouterIngressResult.Processed(
                ShouterObservationSource.TEST,
                ShouterExecutionResult.ReactivationRequested("Wake up and read")
            ),
            ingress.accept(observation("Shouter-ImDeactivating"))
        )
        assertFalse(processor.isPausedForOwner)
        assertFalse(gate.cleared)
    }
}
