package org.hei.shouter.core

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Test-only adapters. These exercise the contract boundary; they do not
 * observe ChatGPT Web or Android and are not platform verification.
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

    private fun ingress() = ShouterCommandIngress()

    @Test
    fun gptWebSnapshotPassesDirectlyToIngressWithTypedAdapterIdentity() {
        val observation = FakeGptWebAdapter()
            .adapt(AssistantMessageTextSnapshot("> //Shouter-NotifyOwner (Owner payload)"))
            .toTerminalCommandObservation()

        assertEquals(ShouterObservationSource.GPT_WEB, observation.source)
        assertEquals(
            ShouterIngressResult.Processed(
                ShouterObservationSource.GPT_WEB,
                ShouterExecutionResult.OwnerNotificationRequested("Owner payload", true)
            ),
            ingress().accept(observation)
        )
    }

    @Test
    fun androidSnapshotPassesDirectlyToIngressAndPreservesExactActivationPayload() {
        val observation = FakeChatGptAndroidAdapter()
            .adapt(AssistantMessageTextSnapshot("> //Shouter-ImDeactivating"))
            .toTerminalCommandObservation()

        assertEquals(ShouterObservationSource.CHATGPT_ANDROID, observation.source)
        assertEquals(
            ShouterIngressResult.Processed(
                ShouterObservationSource.CHATGPT_ANDROID,
                ShouterExecutionResult.ActivationTextRequested("Wake up and read")
            ),
            ingress().accept(observation)
        )
    }
}
