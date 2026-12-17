package org.hei.shouter.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ShouterCommandIngressTest {
    private class MutableClearanceGate(
        var decision: OwnerClearanceDecision = OwnerClearanceDecision.AUTHENTICATION_FAILED
    ) : OwnerClearanceGate {
        var attempts: Int = 0
            private set

        override fun consumeFreshSuccessfulD2Authentication(): OwnerClearanceDecision {
            attempts += 1
            return decision.also {
                decision = OwnerClearanceDecision.AUTHENTICATION_RESULT_REPLAYED
            }
        }
    }

    private fun observation(
        text: String,
        source: ShouterObservationSource = ShouterObservationSource.TEST,
        disposition: ShouterObservationDisposition = ShouterObservationDisposition.CONFIRMED,
        scope: ShouterMessageScope = ShouterMessageScope.DESIGNATED_ASSISTANT_MESSAGE,
        capture: ShouterTextCaptureDisposition = ShouterTextCaptureDisposition.FULLY_CAPTURED
    ) = TerminalCommandObservation(
        source = source,
        assistantMessageText = text,
        observationDisposition = disposition,
        messageScope = scope,
        textCaptureDisposition = capture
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

    @Test fun v04_confirmedCommandTextIsRecognizedWithoutGenerationLifecycleSignals() {
        val ingress = ingress()
        assertEquals(
            ShouterIngressResult.Processed(
                ShouterObservationSource.GPT_WEB,
                ShouterExecutionResult.OwnerNotificationRequested(true)
            ),
            ingress.accept(
                observation(
                    "Shouter-NotifyOwner",
                    source = ShouterObservationSource.GPT_WEB
                )
            )
        )
        assertTrue(ingress.isPausedForOwner)
    }

    @Test fun v05_sameObservationContractWorksForAndroidWithoutCompletionProof() {
        assertEquals(
            ShouterIngressResult.Processed(
                ShouterObservationSource.CHATGPT_ANDROID,
                ShouterExecutionResult.ReactivationRequested("Wake up and read")
            ),
            ingress().accept(
                observation(
                    "Shouter-ImDeactivating",
                    source = ShouterObservationSource.CHATGPT_ANDROID
                )
            )
        )
    }

    @Test fun v06_notConfirmedObservationFailsClosed() {
        val ingress = ingress()
        assertEquals(
            ShouterIngressResult.NotConfirmed(ShouterObservationSource.TEST),
            ingress.accept(
                observation(
                    "Shouter-NotifyOwner",
                    disposition = ShouterObservationDisposition.NOT_CONFIRMED
                )
            )
        )
        assertFalse(ingress.isPausedForOwner)
    }

    @Test fun v07_ambiguousObservationFailsClosed() {
        assertEquals(
            ShouterIngressResult.Ambiguous(ShouterObservationSource.TEST),
            ingress().accept(
                observation(
                    "Shouter-NotifyOwner",
                    disposition = ShouterObservationDisposition.AMBIGUOUS
                )
            )
        )
    }

    @Test fun unknownSourceFailsClosed() {
        assertEquals(
            ShouterIngressResult.NotConfirmed(ShouterObservationSource.UNKNOWN),
            ingress().accept(
                observation("Shouter-NotifyOwner", source = ShouterObservationSource.UNKNOWN)
            )
        )
    }

    @Test fun userOrMixedMessageScopeFailsClosed() {
        assertEquals(
            ShouterIngressResult.Ambiguous(ShouterObservationSource.GPT_WEB),
            ingress().accept(
                observation(
                    "Shouter-NotifyOwner",
                    source = ShouterObservationSource.GPT_WEB,
                    scope = ShouterMessageScope.USER_OR_MIXED_OR_UNKNOWN
                )
            )
        )
    }

    @Test fun clippedOrTruncatedTextFailsClosed() {
        assertEquals(
            ShouterIngressResult.NotConfirmed(ShouterObservationSource.CHATGPT_ANDROID),
            ingress().accept(
                observation(
                    "Shouter-NotifyOwner",
                    source = ShouterObservationSource.CHATGPT_ANDROID,
                    capture = ShouterTextCaptureDisposition.CLIPPED_OR_TRUNCATED
                )
            )
        )
    }

    @Test fun ambiguousTextCaptureFailsClosed() {
        assertEquals(
            ShouterIngressResult.Ambiguous(ShouterObservationSource.GPT_WEB),
            ingress().accept(
                observation(
                    "Shouter-NotifyOwner",
                    source = ShouterObservationSource.GPT_WEB,
                    capture = ShouterTextCaptureDisposition.AMBIGUOUS
                )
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

    @Test fun v13_explicitOwnerResumeReleasesPauseBeforeAnySubsequentCommand() {
        val gate = MutableClearanceGate()
        val ingress = ingress(gate)
        ingress.accept(observation("Shouter-NotifyOwner"))
        gate.decision = OwnerClearanceDecision.FRESH_SUCCESSFUL_SYSTEM_AUTHENTICATION

        assertEquals(
            ShouterOwnerResumeResult.Resumed,
            ingress.resumeAfterExplicitOwnerClearance()
        )
        assertFalse(ingress.isPausedForOwner)
        assertEquals(OwnerClearanceDecision.AUTHENTICATION_RESULT_REPLAYED, gate.decision)
        assertEquals(1, gate.attempts)

        assertEquals(
            ShouterIngressResult.Processed(
                ShouterObservationSource.TEST,
                ShouterExecutionResult.ReactivationRequested("Wake up and read")
            ),
            ingress.accept(observation("Shouter-ImDeactivating"))
        )
    }

    @Test fun commandObservationNeverPromptsForOrConsumesOwnerClearance() {
        val gate = MutableClearanceGate(OwnerClearanceDecision.FRESH_SUCCESSFUL_SYSTEM_AUTHENTICATION)
        val ingress = ingress(gate)
        ingress.accept(observation("Shouter-NotifyOwner"))

        assertEquals(
            ShouterIngressResult.Processed(
                ShouterObservationSource.TEST,
                ShouterExecutionResult.CommandSuppressedWhilePaused(ShouterAction.REACTIVATE)
            ),
            ingress.accept(observation("Shouter-ImDeactivating"))
        )
        assertTrue(ingress.isPausedForOwner)
        assertEquals(0, gate.attempts)
        assertEquals(OwnerClearanceDecision.FRESH_SUCCESSFUL_SYSTEM_AUTHENTICATION, gate.decision)
    }

    @Test fun rejectedExplicitOwnerResumeLeavesPauseLatched() {
        val gate = MutableClearanceGate(OwnerClearanceDecision.AUTHENTICATION_FAILED)
        val ingress = ingress(gate)
        ingress.accept(observation("Shouter-NotifyOwner"))

        assertEquals(
            ShouterOwnerResumeResult.AuthenticationRejected,
            ingress.resumeAfterExplicitOwnerClearance()
        )
        assertTrue(ingress.isPausedForOwner)
        assertEquals(1, gate.attempts)

        assertEquals(
            ShouterIngressResult.Processed(
                ShouterObservationSource.TEST,
                ShouterExecutionResult.CommandSuppressedWhilePaused(ShouterAction.NOTIFY_OWNER_CONTINUE)
            ),
            ingress.accept(observation("Shouter-NotifyButContinue"))
        )
        assertTrue(ingress.isPausedForOwner)
        assertEquals(1, gate.attempts)
    }

    @Test fun explicitOwnerResumeWhenNotPausedDoesNotConsumeClearance() {
        val gate = MutableClearanceGate(OwnerClearanceDecision.FRESH_SUCCESSFUL_SYSTEM_AUTHENTICATION)
        val ingress = ingress(gate)

        assertEquals(
            ShouterOwnerResumeResult.NotPaused,
            ingress.resumeAfterExplicitOwnerClearance()
        )
        assertEquals(0, gate.attempts)
        assertEquals(OwnerClearanceDecision.FRESH_SUCCESSFUL_SYSTEM_AUTHENTICATION, gate.decision)
    }


    @Test fun onlyFreshSuccessfulD2AuthenticationCanReleasePause() {
        val rejectedDecisions = listOf(
            OwnerClearanceDecision.AUTHENTICATION_FAILED,
            OwnerClearanceDecision.AUTHENTICATION_CANCELLED,
            OwnerClearanceDecision.AUTHENTICATOR_UNAVAILABLE,
            OwnerClearanceDecision.AUTHENTICATION_RESULT_STALE,
            OwnerClearanceDecision.AUTHENTICATION_RESULT_REPLAYED
        )

        rejectedDecisions.forEach { decision ->
            val gate = MutableClearanceGate(decision)
            val ingress = ingress(gate)
            ingress.accept(observation("Shouter-NotifyOwner"))

            assertEquals(
                ShouterOwnerResumeResult.AuthenticationRejected,
                ingress.resumeAfterExplicitOwnerClearance()
            )
            assertTrue("Pause must remain latched for $decision", ingress.isPausedForOwner)
            assertEquals(1, gate.attempts)
        }
    }

    @Test fun freshSuccessfulD2AuthenticationIsConsumedOnce() {
        val gate = MutableClearanceGate(
            OwnerClearanceDecision.FRESH_SUCCESSFUL_SYSTEM_AUTHENTICATION
        )
        val ingress = ingress(gate)
        ingress.accept(observation("Shouter-NotifyOwner"))

        assertEquals(
            ShouterOwnerResumeResult.Resumed,
            ingress.resumeAfterExplicitOwnerClearance()
        )
        assertFalse(ingress.isPausedForOwner)
        assertEquals(1, gate.attempts)
        assertEquals(
            OwnerClearanceDecision.AUTHENTICATION_RESULT_REPLAYED,
            gate.decision
        )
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
