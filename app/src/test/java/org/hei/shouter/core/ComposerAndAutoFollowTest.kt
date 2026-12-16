package org.hei.shouter.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GuardedComposerInsertionTest {
    @Test
    fun insertsExactPayloadAtCursorAndPreservesExistingDraft() {
        val result = GuardedComposerInsertion.plan(
            ComposerSnapshot(
                text = "Keep this draft",
                selectionStart = 5,
                selectionEnd = 5,
                editable = true,
                focused = true,
                expectedTarget = true
            )
        )

        assertTrue(result is ComposerInsertionResult.Inserted)
        result as ComposerInsertionResult.Inserted
        assertEquals("Keep Wake up and readthis draft", result.text)
        assertEquals(5 + GuardedComposerInsertion.PAYLOAD.length, result.cursor)
    }

    @Test
    fun refusesToReplaceSelectedDraftText() {
        val result = GuardedComposerInsertion.plan(
            ComposerSnapshot("draft", 0, 5, true, true, true)
        )
        assertEquals(
            ComposerInsertionResult.Blocked.Reason.SELECTION_NOT_COLLAPSED,
            (result as ComposerInsertionResult.Blocked).reason
        )
    }

    @Test
    fun refusesWrongOrUnfocusedTargets() {
        val base = ComposerSnapshot("", 0, 0, true, true, true)
        assertEquals(
            ComposerInsertionResult.Blocked.Reason.WRONG_TARGET,
            (GuardedComposerInsertion.plan(base.copy(expectedTarget = false))
                as ComposerInsertionResult.Blocked).reason
        )
        assertEquals(
            ComposerInsertionResult.Blocked.Reason.NOT_FOCUSED,
            (GuardedComposerInsertion.plan(base.copy(focused = false))
                as ComposerInsertionResult.Blocked).reason
        )
    }

    @Test
    fun refusesInvalidSelectionAndNonEditableComposer() {
        val base = ComposerSnapshot("abc", 4, 4, true, true, true)
        assertEquals(
            ComposerInsertionResult.Blocked.Reason.INVALID_SELECTION,
            (GuardedComposerInsertion.plan(base) as ComposerInsertionResult.Blocked).reason
        )
        assertEquals(
            ComposerInsertionResult.Blocked.Reason.NOT_EDITABLE,
            (GuardedComposerInsertion.plan(base.copy(selectionStart = 1, selectionEnd = 1, editable = false))
                as ComposerInsertionResult.Blocked).reason
        )
    }
}

class AutoFollowControllerTest {
    @Test
    fun yieldsOnManualScrollUpAndResumesAtBottom() {
        val controller = AutoFollowController()
        assertTrue(controller.shouldFollowOutputUpdate())

        controller.onUserViewportChanged(isAtBottom = false)
        assertFalse(controller.shouldFollowOutputUpdate())

        controller.onUserViewportChanged(isAtBottom = true)
        assertTrue(controller.shouldFollowOutputUpdate())
    }

    @Test
    fun composerInsertionDoesNotStealTranscriptFollowState() {
        val controller = AutoFollowController()
        controller.onUserViewportChanged(isAtBottom = false)
        controller.onComposerInsertionCompleted()
        assertFalse(controller.shouldFollowOutputUpdate())
    }
}
