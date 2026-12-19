package org.hei.shouter.core

import org.junit.Assert.assertEquals
import org.junit.Test

class ShouterCommandIngressTest {
    private fun observation(
        text: String,
        source: ShouterObservationSource = ShouterObservationSource.TEST,
        completion: TerminalDisposition = TerminalDisposition.CONFIRMED,
        finality: TerminalDisposition = TerminalDisposition.CONFIRMED,
        complete: Boolean = true
    ) = TerminalCommandObservation(source, text, completion, finality, complete)

    private fun ingress() = ShouterCommandIngress()

    @Test fun acceptsConfirmedStructuredNotificationPayload() {
        assertEquals(
            ShouterIngressResult.Processed(
                ShouterObservationSource.TEST,
                ShouterExecutionResult.OwnerNotificationRequested("App is complete", true)
            ),
            ingress().accept(observation("//Shouter-NotifyOwner (App is complete)"))
        )
    }

    @Test fun acceptsConfirmedActivationCommand() {
        assertEquals(
            ShouterIngressResult.Processed(
                ShouterObservationSource.TEST,
                ShouterExecutionResult.ActivationTextRequested("Wake up and read")
            ),
            ingress().accept(observation("Assistant text\n//Shouter-ImDeactivating"))
        )
    }

    @Test fun rejectsUnconfirmedCompletionBeforeParsing() {
        assertEquals(
            ShouterIngressResult.NotConfirmed(ShouterObservationSource.TEST),
            ingress().accept(observation("//Shouter-NotifyOwner (danger)", completion = TerminalDisposition.NOT_CONFIRMED))
        )
    }

    @Test fun rejectsUnconfirmedFinalityBeforeParsing() {
        assertEquals(
            ShouterIngressResult.NotConfirmed(ShouterObservationSource.TEST),
            ingress().accept(observation("//Shouter-NotifyOwner (danger)", finality = TerminalDisposition.NOT_CONFIRMED))
        )
    }

    @Test fun ambiguityTakesPrecedenceOverNotConfirmed() {
        assertEquals(
            ShouterIngressResult.Ambiguous(ShouterObservationSource.TEST),
            ingress().accept(observation("//Shouter-NotifyOwner (danger)", completion = TerminalDisposition.AMBIGUOUS))
        )
    }

    @Test fun incompleteSnapshotNeverReachesParser() {
        assertEquals(
            ShouterIngressResult.IncompleteSnapshot(ShouterObservationSource.TEST),
            ingress().accept(observation("//Shouter-NotifyOwner (danger)", complete = false))
        )
    }

    @Test fun ordinaryResponseHasNoCommand() {
        assertEquals(
            ShouterIngressResult.NoCommand(ShouterObservationSource.TEST),
            ingress().accept(observation("Ordinary response"))
        )
    }

    @Test fun allSourcesUseSameAuthorizationGate() {
        for (source in ShouterObservationSource.values()) {
            assertEquals(
                ShouterIngressResult.NotConfirmed(source),
                ingress().accept(observation("//Shouter-NotifyOwner (payload)", source, completion = TerminalDisposition.NOT_CONFIRMED))
            )
        }
    }
}
