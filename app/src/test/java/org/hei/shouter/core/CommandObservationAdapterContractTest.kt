package org.hei.shouter.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Test-only adapters. They model the contract boundary; they do not observe
 * ChatGPT Web or Android and are not production evidence for either platform.
 */
class CommandObservationAdapterContractTest {
    private class FakeGptWebAdapter : GptWebCommandObservationAdapter {
        override fun adapt(snapshot: AssistantMessageTextSnapshot) =
            GptWebCommandObservation(snapshot)
    }

    private class FakeChatGptAndroidAdapter : ChatGptAndroidCommandObservationAdapter {
        override fun adapt(snapshot: AssistantMessageTextSnapshot) =
            ChatGptAndroidCommandObservation(snapshot)
    }

    private fun snapshot(
        text: String,
        disposition: ShouterObservationDisposition = ShouterObservationDisposition.CONFIRMED,
        scope: ShouterMessageScope = ShouterMessageScope.DESIGNATED_ASSISTANT_MESSAGE,
        capture: ShouterTextCaptureDisposition = ShouterTextCaptureDisposition.FULLY_CAPTURED
    ) = AssistantMessageTextSnapshot(text, disposition, scope, capture)

    private fun ingress() = ShouterCommandIngress(OwnerClearanceGate {
        OwnerClearanceDecision.AUTHENTICATION_FAILED
    })

    @Test
    fun gptWebContractBindsWebIdentityAndRoutesThroughIngress() {
        val observation = FakeGptWebAdapter()
            .adapt(snapshot("Shouter-NotifyOwner"))
            .toTerminalCommandObservation()

        assertEquals(ShouterObservationSource.GPT_WEB, observation.source)
        assertEquals(
            ShouterIngressResult.Processed(
                ShouterObservationSource.GPT_WEB,
                ShouterExecutionResult.OwnerNotificationRequested(true)
            ),
            ingress().accept(observation)
        )
    }

    @Test
    fun androidContractBindsAndroidIdentityAndPreservesExactActivationPayload() {
        val observation = FakeChatGptAndroidAdapter()
            .adapt(snapshot("Shouter-ImDeactivating"))
            .toTerminalCommandObservation()

        assertEquals(ShouterObservationSource.CHATGPT_ANDROID, observation.source)
        assertEquals(
            ShouterIngressResult.Processed(
                ShouterObservationSource.CHATGPT_ANDROID,
                ShouterExecutionResult.ReactivationRequested("Wake up and read")
            ),
            ingress().accept(observation)
        )
    }

    @Test
    fun adapterContractCannotTurnUnconfirmedEvidenceIntoAnAction() {
        val observation = FakeGptWebAdapter().adapt(
            snapshot(
                "Shouter-NotifyOwner",
                disposition = ShouterObservationDisposition.NOT_CONFIRMED
            )
        ).toTerminalCommandObservation()

        assertEquals(
            ShouterIngressResult.NotConfirmed(ShouterObservationSource.GPT_WEB),
            ingress().accept(observation)
        )
    }

    @Test
    fun adapterContractPreservesMixedScopeAndTruncatedCaptureAsFailClosedEvidence() {
        val ingress = ingress()
        val adapter = FakeChatGptAndroidAdapter()

        val mixed = adapter.adapt(
            snapshot(
                "Shouter-NotifyOwner",
                scope = ShouterMessageScope.USER_OR_MIXED_OR_UNKNOWN
            )
        ).toTerminalCommandObservation()
        val truncated = adapter.adapt(
            snapshot(
                "Shouter-NotifyOwner",
                capture = ShouterTextCaptureDisposition.CLIPPED_OR_TRUNCATED
            )
        ).toTerminalCommandObservation()

        assertTrue(ingress.accept(mixed) is ShouterIngressResult.Ambiguous)
        assertEquals(
            ShouterIngressResult.NotConfirmed(ShouterObservationSource.CHATGPT_ANDROID),
            ingress.accept(truncated)
        )
        assertFalse(ingress.isPausedForOwner)
    }

    @Test
    fun adapterContractPreservesAmbiguousObservationAndCapture() {
        val ingress = ingress()
        val adapter = FakeGptWebAdapter()

        val ambiguousObservation = adapter.adapt(
            snapshot(
                "Shouter-NotifyOwner",
                disposition = ShouterObservationDisposition.AMBIGUOUS
            )
        ).toTerminalCommandObservation()
        val ambiguousCapture = adapter.adapt(
            snapshot(
                "Shouter-NotifyOwner",
                capture = ShouterTextCaptureDisposition.AMBIGUOUS
            )
        ).toTerminalCommandObservation()

        assertTrue(ingress.accept(ambiguousObservation) is ShouterIngressResult.Ambiguous)
        assertTrue(ingress.accept(ambiguousCapture) is ShouterIngressResult.Ambiguous)
        assertFalse(ingress.isPausedForOwner)
    }
}
