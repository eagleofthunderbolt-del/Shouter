package org.hei.shouter.platform

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ContextWindowRecoveryPolicyTest {
    @Test
    fun recoveryInspectionIgnoresPerKeystrokeTextChangedEvents() {
        assertFalse(ContextWindowRecoveryPolicy.shouldInspectEvent(
            android.view.accessibility.AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED,
            listOf("Context window full")
        ))
    }

    @Test
    fun ordinaryWindowContentChangesDoNotTriggerRecoveryInspection() {
        assertFalse(ContextWindowRecoveryPolicy.shouldInspectEvent(
            android.view.accessibility.AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED,
            emptyList()
        ))
        assertFalse(ContextWindowRecoveryPolicy.shouldInspectEvent(
            android.view.accessibility.AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED,
            listOf("A normal ChatGPT message", "New chat")
        ))
    }

    @Test
    fun exactContextFullNoticeTriggersRecoveryInspection() {
        assertTrue(ContextWindowRecoveryPolicy.shouldInspectEvent(
            android.view.accessibility.AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED,
            listOf("Context window full")
        ))
        assertTrue(ContextWindowRecoveryPolicy.shouldInspectEvent(
            android.view.accessibility.AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED,
            listOf("  CONTEXT WINDOW FULL  ")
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

    @Test
    fun commandWaitsWhenVisibleContextWarningCannotBeRecoveredYet() {
        assertTrue(
            ContextWindowRecoveryPolicy.shouldDeferComposerCommand(
                ContextWindowFullRecovery.Outcome.BUTTON_NOT_UNIQUE
            )
        )
        assertTrue(
            ContextWindowRecoveryPolicy.shouldDeferComposerCommand(
                ContextWindowFullRecovery.Outcome.ROOT_UNAVAILABLE
            )
        )
        assertTrue(
            ContextWindowRecoveryPolicy.shouldDeferComposerCommand(
                ContextWindowFullRecovery.Outcome.CLICK_REJECTED
            )
        )
    }

    @Test
    fun commandMayProceedOnlyWhenNoWarningExistsOrNewChatWasAlreadyClicked() {
        assertFalse(
            ContextWindowRecoveryPolicy.shouldDeferComposerCommand(
                ContextWindowFullRecovery.Outcome.NOT_VISIBLE
            )
        )
        assertFalse(
            ContextWindowRecoveryPolicy.shouldDeferComposerCommand(
                ContextWindowFullRecovery.Outcome.ALREADY_CLICKED
            )
        )
        assertFalse(
            ContextWindowRecoveryPolicy.shouldDeferComposerCommand(
                ContextWindowFullRecovery.Outcome.NEW_CHAT_CLICKED
            )
        )
    }
}
