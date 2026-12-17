package org.hei.shouter.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ShouterCommandIngressTest {
    private data class SharedState(var paused: Boolean = false, var clearancePending: Boolean = false)

    private class MutableOwnerPauseStore(
        private val state: SharedState = SharedState()
    ) : OwnerPauseStore {
        override fun isPausedForOwner(): Boolean = state.paused
        override fun setPausedForOwner(paused: Boolean) {
            state.paused = paused
            state.clearancePending = false
        }
        override fun consumeExplicitOwnerClearance(): Boolean {
            if (!state.paused || !state.clearancePending) return false
            state.paused = false
            state.clearancePending = false
            return true
        }
        fun grantClearance() {
            if (state.paused) state.clearancePending = true
        }
        fun recreatedStore() = MutableOwnerPauseStore(state)
    }

    private fun observation(
        text: String,
        completion: ShouterObservationDisposition = ShouterObservationDisposition.CONFIRMED,
        finality: ShouterObservationDisposition = ShouterObservationDisposition.CONFIRMED
    ) = TerminalCommandObservation(ShouterObservationSource.TEST, text, completion, finality)

    private fun ingress(store: MutableOwnerPauseStore = MutableOwnerPauseStore()) =
        ShouterCommandIngress(store)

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
            ingress.accept(observation("Shouter-NotifyOwner", completion = ShouterObservationDisposition.NOT_CONFIRMED))
        )
        assertFalse(ingress.isPausedForOwner)
    }

    @Test fun v05_unconfirmedTerminalFinalityFailsClosed() {
        val ingress = ingress()
        assertEquals(
            ShouterIngressResult.NotConfirmed(ShouterObservationSource.TEST),
            ingress.accept(observation("Shouter-NotifyOwner", finality = ShouterObservationDisposition.NOT_CONFIRMED))
        )
        assertFalse(ingress.isPausedForOwner)
    }

    @Test fun v06_ambiguousCompletionFailsClosed() {
        assertEquals(
            ShouterIngressResult.Ambiguous(ShouterObservationSource.TEST),
            ingress().accept(observation("Shouter-NotifyOwner", completion = ShouterObservationDisposition.AMBIGUOUS))
        )
    }

    @Test fun v07_ambiguousFinalityFailsClosed() {
        assertEquals(
            ShouterIngressResult.Ambiguous(ShouterObservationSource.TEST),
            ingress().accept(observation("Shouter-NotifyOwner", finality = ShouterObservationDisposition.AMBIGUOUS))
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
        val store = MutableOwnerPauseStore()
        val ingress = ingress(store)
        ingress.accept(observation("Shouter-NotifyOwner"))
        store.grantClearance()
        assertEquals(
            ShouterIngressResult.Processed(
                ShouterObservationSource.TEST,
                ShouterExecutionResult.ReactivationRequested("Wake up and read")
            ),
            ingress.accept(observation("Shouter-ImDeactivating"))
        )
        assertFalse(ingress.isPausedForOwner)
        assertFalse(store.consumeExplicitOwnerClearance())
    }

    @Test fun pauseSurvivesIngressRecreation() {
        val store = MutableOwnerPauseStore()
        ingress(store).accept(observation("Shouter-NotifyOwner"))
        val recreatedIngress = ingress(store.recreatedStore())
        assertTrue(recreatedIngress.isPausedForOwner)
        assertTrue(
            (recreatedIngress.accept(observation("Shouter-ImDeactivating")) as ShouterIngressResult.Processed)
                .result is ShouterExecutionResult.CommandSuppressedWhilePaused
        )
    }

    @Test fun explicitClearanceSurvivesIngressRecreationAndIsConsumedOnce() {
        val store = MutableOwnerPauseStore()
        ingress(store).accept(observation("Shouter-NotifyOwner"))
        store.grantClearance()
        val recreatedIngress = ingress(store.recreatedStore())
        assertEquals(
            ShouterIngressResult.Processed(
                ShouterObservationSource.TEST,
                ShouterExecutionResult.ReactivationRequested("Wake up and read")
            ),
            recreatedIngress.accept(observation("Shouter-ImDeactivating"))
        )
        assertFalse(recreatedIngress.isPausedForOwner)
        assertFalse(store.consumeExplicitOwnerClearance())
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

    @Test fun productionSourcesUseTheSameFailClosedConfirmationGate() {
        listOf(
            ShouterObservationSource.GPT_WEB,
            ShouterObservationSource.CHATGPT_ANDROID
        ).forEach { source ->
            val ingress = ingress()
            val incomplete = TerminalCommandObservation(
                source = source,
                responseText = "Shouter-NotifyOwner",
                responseCompletion = ShouterObservationDisposition.NOT_CONFIRMED,
                terminalFinality = ShouterObservationDisposition.CONFIRMED
            )
            assertEquals(
                ShouterIngressResult.NotConfirmed(source),
                ingress.accept(incomplete)
            )
            assertFalse(ingress.isPausedForOwner)

            val ambiguous = incomplete.copy(
                responseCompletion = ShouterObservationDisposition.CONFIRMED,
                terminalFinality = ShouterObservationDisposition.AMBIGUOUS
            )
            assertEquals(
                ShouterIngressResult.Ambiguous(source),
                ingress.accept(ambiguous)
            )
            assertFalse(ingress.isPausedForOwner)

            val confirmed = ambiguous.copy(
                terminalFinality = ShouterObservationDisposition.CONFIRMED
            )
            assertEquals(
                ShouterIngressResult.Processed(
                    source,
                    ShouterExecutionResult.OwnerNotificationRequested(true)
                ),
                ingress.accept(confirmed)
            )
            assertTrue(ingress.isPausedForOwner)
        }
    }

}
