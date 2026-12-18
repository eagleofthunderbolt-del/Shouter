package org.hei.shouter.platform

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FocusedComposerSendConfirmationTest {
    @Test fun draftDisappearingWithoutTranscriptEvidenceIsNotSuccess() {
        assertFalse(hasConfirmedNewTranscriptSend(false, false, false))
    }

    @Test fun transcriptEvidenceWithDraftStillPresentIsNotSuccess() {
        assertFalse(hasConfirmedNewTranscriptSend(false, true, true))
    }

    @Test fun preExistingTranscriptMatchCannotConfirmANewSend() {
        assertFalse(hasConfirmedNewTranscriptSend(true, true, false))
    }

    @Test fun newTranscriptMatchAndClearedDraftConfirmSend() {
        assertTrue(hasConfirmedNewTranscriptSend(false, true, false))
    }
}
