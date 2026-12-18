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

    @Test fun newTranscriptMatchAndClearedDraftConfirmSend() {
        assertTrue(hasConfirmedNewTranscriptSend(1, 2, false))
    }
}
