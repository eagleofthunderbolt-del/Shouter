package org.hei.shouter.core

import org.junit.Assert.assertEquals
import org.junit.Test

class ShouterCommandIngressTest {
    private fun observation(
        text: String,
        source: ShouterObservationSource = ShouterObservationSource.TEST
    ) = TerminalCommandObservation(source, text)

    private fun ingress() = ShouterCommandIngress()

    @Test fun imDeactivatingRequestsExactComposerText() {
        assertEquals(
            ShouterIngressResult.Processed(
                ShouterObservationSource.TEST,
                ShouterExecutionResult.ActivationTextRequested("Wake up and read")
            ),
            ingress().accept(observation("Assistant text\n//Shouter-ImDeactivating"))
        )
    }

    @Test fun notifyOwnerRequestsExactPayloadAndMasterShutdownAfterAttempt() {
        assertEquals(
            ShouterIngressResult.Processed(
                ShouterObservationSource.TEST,
                ShouterExecutionResult.OwnerNotificationRequested(
                    notificationBody = "App is complete",
                    turnMasterOffAfterAttempt = true
                )
            ),
            ingress().accept(observation("//Shouter-NotifyOwner (App is complete)"))
        )
    }

    @Test fun notifyButContinueRequestsPayloadWithoutMasterShutdown() {
        assertEquals(
            ShouterIngressResult.Processed(
                ShouterObservationSource.TEST,
                ShouterExecutionResult.OwnerNotificationRequested(
                    notificationBody = "New task received",
                    turnMasterOffAfterAttempt = false
                )
            ),
            ingress().accept(observation("//Shouter-NotifyButContinue (New task received)"))
        )
    }

    @Test fun gptWebAndAndroidUseTheSameTextIngressContract() {
        assertEquals(
            ShouterIngressResult.Processed(
                ShouterObservationSource.GPT_WEB,
                ShouterExecutionResult.OwnerNotificationRequested("Task complete", true)
            ),
            ingress().accept(
                observation("//Shouter-NotifyOwner (Task complete)", ShouterObservationSource.GPT_WEB)
            )
        )
        assertEquals(
            ShouterIngressResult.Processed(
                ShouterObservationSource.CHATGPT_ANDROID,
                ShouterExecutionResult.ActivationTextRequested("Wake up and read")
            ),
            ingress().accept(
                observation("//Shouter-ImDeactivating", ShouterObservationSource.CHATGPT_ANDROID)
            )
        )
    }

    @Test fun ordinaryResponseHasNoCommand() {
        assertEquals(
            ShouterIngressResult.NoCommand(ShouterObservationSource.TEST),
            ingress().accept(observation("Ordinary response"))
        )
    }

    @Test fun columnZeroDoubleSlashCommandHasEffect() {
        assertEquals(
            ShouterIngressResult.Processed(
                ShouterObservationSource.TEST,
                ShouterExecutionResult.OwnerNotificationRequested("active payload", true)
            ),
            ingress().accept(observation("//Shouter-NotifyOwner (active payload)"))
        )
    }

    @Test fun invalidNotificationPayloadHasNoEffect() {
        assertEquals(
            ShouterIngressResult.Rejected(
                ShouterObservationSource.TEST,
                "Notification command requires one balanced, non-empty parenthesized payload"
            ),
            ingress().accept(observation("//Shouter-NotifyOwner missing parentheses"))
        )
    }

    @Test fun multipleActiveCommandsHaveNoEffect() {
        assertEquals(
            ShouterIngressResult.Rejected(
                ShouterObservationSource.TEST,
                "Message contains multiple active command lines"
            ),
            ingress().accept(
                observation("//Shouter-ImDeactivating\n//Shouter-NotifyOwner (ambiguous)")
            )
        )
    }

    @Test fun reservedCommandAfterQuotedTextReachesTypedIngress() {
        assertEquals(
            ShouterIngressResult.Processed(
                ShouterObservationSource.TEST,
                ShouterExecutionResult.OwnerNotificationRequested("active payload", true)
            ),
            ingress().accept(
                observation("> quoted text\n//Shouter-NotifyOwner (active payload)")
            )
        )
    }

    @Test fun nestedQuotedCommandHasNoEffect() {
        assertEquals(
            ShouterIngressResult.NoCommand(ShouterObservationSource.TEST),
            ingress().accept(observation("> > //Shouter-NotifyOwner (nested quote)"))
        )
    }
}
