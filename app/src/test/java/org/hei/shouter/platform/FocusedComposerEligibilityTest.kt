package org.hei.shouter.platform

import org.hei.shouter.core.CommandOrigin
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FocusedComposerEligibilityTest {
    @Test fun acceptsOnlyEmptyFocusedEditableInputInCommandOriginApp() {
        assertTrue(
            FocusedComposerEligibility.accepts(
                CommandOrigin.CHATGPT_ANDROID,
                "com.openai.chatgpt",
                editable = true,
                focused = true,
                textLength = 0
            )
        )
    }

    @Test fun rejectsInputFromDifferentApp() {
        assertFalse(
            FocusedComposerEligibility.accepts(
                CommandOrigin.CHATGPT_ANDROID,
                "com.android.chrome",
                editable = true,
                focused = true,
                textLength = 0
            )
        )
    }

    @Test fun rejectsNonEditableOrUnfocusedTargets() {
        assertFalse(FocusedComposerEligibility.accepts(CommandOrigin.CHATGPT_ANDROID, "com.openai.chatgpt", false, true, 0))
        assertFalse(FocusedComposerEligibility.accepts(CommandOrigin.CHATGPT_ANDROID, "com.openai.chatgpt", true, false, 0))
    }

    @Test fun rejectsNonEmptyOrUnreadableComposerWithoutOverwriting() {
        assertFalse(FocusedComposerEligibility.accepts(CommandOrigin.CHATGPT_ANDROID, "com.openai.chatgpt", true, true, 1))
        assertFalse(FocusedComposerEligibility.accepts(CommandOrigin.CHATGPT_ANDROID, "com.openai.chatgpt", true, true, null))
    }
}
