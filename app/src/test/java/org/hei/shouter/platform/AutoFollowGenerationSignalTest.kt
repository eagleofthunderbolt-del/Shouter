package org.hei.shouter.platform

import android.view.accessibility.AccessibilityEvent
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
    @Test fun ignoresWindowSubtreeAndUnclassifiedChangesAsGenerationActivity() {
        assertFalse(AutoFollowActivitySignal.isMeaningfulContentChange(AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED, 0))
        assertFalse(AutoFollowActivitySignal.isMeaningfulContentChange(AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED, AccessibilityEvent.CONTENT_CHANGE_TYPE_SUBTREE))
    }

    @Test fun acceptsActualTextChangesAsGenerationActivity() {
        assertTrue(AutoFollowActivitySignal.isMeaningfulContentChange(AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED, AccessibilityEvent.CONTENT_CHANGE_TYPE_TEXT))
        assertTrue(AutoFollowActivitySignal.isMeaningfulContentChange(AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED, 0))
    }
}
