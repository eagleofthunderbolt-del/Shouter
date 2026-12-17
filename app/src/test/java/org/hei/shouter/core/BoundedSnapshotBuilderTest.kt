package org.hei.shouter.core

import org.junit.Assert.*
import org.junit.Test

class BoundedSnapshotBuilderTest {
    @Test fun completeCaptureStaysCompleteBelowBothLimits() {
        val builder = BoundedSnapshotBuilder(maxNodes = 3, maxCharacters = 20)
        assertTrue(builder.visitNode())
        builder.appendText("Hello")
        assertTrue(builder.visitNode())
        builder.appendText("world")
        val capture = builder.build()
        assertTrue(capture.complete)
        assertEquals("Hello\nworld", capture.text)
        assertEquals(2, capture.visitedNodes)
        assertNull(capture.incompleteReason)
    }

    @Test fun exceedingNodeLimitMarksCaptureIncomplete() {
        val builder = BoundedSnapshotBuilder(maxNodes = 1, maxCharacters = 20)
        assertTrue(builder.visitNode())
        assertFalse(builder.visitNode())
        val capture = builder.build()
        assertFalse(capture.complete)
        assertEquals(BoundedSnapshotBuilder.NODE_LIMIT, capture.incompleteReason)
    }

    @Test fun exceedingCharacterLimitMarksCaptureIncomplete() {
        val builder = BoundedSnapshotBuilder(maxNodes = 2, maxCharacters = 5)
        assertTrue(builder.visitNode())
        builder.appendText("12345")
        builder.appendText("6")
        val capture = builder.build()
        assertFalse(capture.complete)
        assertEquals("12345", capture.text)
        assertEquals(BoundedSnapshotBuilder.CHARACTER_LIMIT, capture.incompleteReason)
    }

    @Test fun exactCharacterLimitIsNotMistakenForTruncation() {
        val builder = BoundedSnapshotBuilder(maxNodes = 1, maxCharacters = 5)
        assertTrue(builder.visitNode())
        builder.appendText("12345")
        assertTrue(builder.build().complete)
    }

    @Test fun incompleteCaptureCannotBeMadeCompleteByLaterInput() {
        val builder = BoundedSnapshotBuilder(maxNodes = 1, maxCharacters = 5)
        builder.markIncomplete("child_unavailable")
        assertFalse(builder.visitNode())
        builder.appendText("> //Shouter-NotifyOwner (unsafe)")
        val capture = builder.build()
        assertFalse(capture.complete)
        assertEquals("", capture.text)
        assertEquals("child_unavailable", capture.incompleteReason)
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsZeroNodeBudget() {
        BoundedSnapshotBuilder(maxNodes = 0)
    }
}
