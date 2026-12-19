package org.hei.shouter.platform

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AutoFollowGenerationSignalTest {
    @Test fun recognizesChatGptStreamingControls() {
        assertTrue(AutoFollowGenerationSignal.isActiveControl("Stop generating", true))
        assertTrue(AutoFollowGenerationSignal.isActiveControl("Stop streaming", true))
        assertTrue(AutoFollowGenerationSignal.isActiveControl("Stop", true))
        assertTrue(AutoFollowGenerationSignal.isActiveControl("Stop response", true))
    }

    @Test fun ignoresOrdinaryTextAndNonButtonLabels() {
        assertFalse(AutoFollowGenerationSignal.isActiveControl("Stop generating", false))
        assertFalse(AutoFollowGenerationSignal.isActiveControl("Stop sharing", true))
        assertFalse(AutoFollowGenerationSignal.isActiveControl("Generate", true))
        assertFalse(AutoFollowGenerationSignal.isActiveControl("", true))
    }
}
