package org.hei.shouter.platform

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FocusedComposerSendConfirmationTest {
    @Test fun draftDisappearingWithoutTranscriptEvidenceIsNotSuccess() {
        assertFalse(hasConfirmedNewTranscriptSend(0, 0, false))
    }

    @Test fun transcriptEvidenceWithDraftStillPresentIsNotSuccess() {
        assertFalse(hasConfirmedNewTranscriptSend(0, 1, true))
    }

    @Test fun preExistingTranscriptMatchCannotConfirmANewSend() {
        assertFalse(hasConfirmedNewTranscriptSend(1, 1, false))
    }

    @Test fun pendingSendStopsRetryingOnceDraftDisappears() {
        assertFalse(shouldRetryPendingSend(draftStillPresent = false))
    }

    @Test fun pendingSendCanRetryWhileExactDraftRemains() {
        assertTrue(shouldRetryPendingSend(draftStillPresent = true))
    }

    @Test fun newTranscriptMatchAndClearedDraftConfirmSend() {
        assertTrue(hasConfirmedNewTranscriptSend(1, 2, false))
    }
    @Test fun exactSendLabelsAreAccepted() {
        assertTrue(isExplicitSendLabel("Send"))
        assertTrue(isExplicitSendLabel("Send message"))
        assertTrue(isExplicitSendLabel(" Send   Prompt "))
    }

    @Test fun unrelatedLabelsContainingSendAreRejected() {
        assertFalse(isExplicitSendLabel("Resend"))
        assertFalse(isExplicitSendLabel("Send history"))
        assertFalse(isExplicitSendLabel("Send feedback"))
        assertFalse(isExplicitSendLabel("Send message options"))
    }

    @Test fun onlyKnownSendResourceIdsAreAccepted() {
        assertTrue(isExplicitSendResourceId("send_button"))
        assertTrue(isExplicitSendResourceId("send_message"))
        assertFalse(isExplicitSendResourceId("resend_button"))
        assertFalse(isExplicitSendResourceId("toolbar_send_action"))
    }

    @Test fun chatGptImeSendRequiresExactDraftAdvertisedActionAndFocusedEditor() {
        assertTrue(shouldDispatchChatGptImeSend(1, true, true))
        assertFalse(shouldDispatchChatGptImeSend(0, true, true))
        assertFalse(shouldDispatchChatGptImeSend(2, true, true))
        assertFalse(shouldDispatchChatGptImeSend(1, false, true))
        assertFalse(shouldDispatchChatGptImeSend(1, true, false))
    }
}
