package org.hei.shouter.platform

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ContextWindowRecoveryPolicyTest {
    @Test
    fun recoveryInspectionIgnoresPerKeystrokeTextChangedEvents() {
        assertFalse(ContextWindowRecoveryPolicy.shouldInspectEvent(
            android.view.accessibility.AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED
        ))
        assertTrue(ContextWindowRecoveryPolicy.shouldInspectEvent(
            android.view.accessibility.AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED
        ))
    }

    @Test
    fun onlySupportedChatAppsCanBeTargets() {
        assertTrue(ContextWindowRecoveryPolicy.canAttempt("com.openai.chatgpt", true, 1))
        assertTrue(ContextWindowRecoveryPolicy.canAttempt("com.android.chrome", true, 1))
        assertFalse(ContextWindowRecoveryPolicy.canAttempt("com.example.other", true, 1))
    }

    @Test
    fun bothExactNoticeAndOneClickableNewChatButtonAreRequired() {
        assertFalse(ContextWindowRecoveryPolicy.canAttempt("com.android.chrome", false, 1))
        assertFalse(ContextWindowRecoveryPolicy.canAttempt("com.android.chrome", true, 0))
        assertFalse(ContextWindowRecoveryPolicy.canAttempt("com.android.chrome", true, 2))
        assertTrue(ContextWindowRecoveryPolicy.canAttempt("com.android.chrome", true, 1))
    }
}
