package org.hei.shouter.platform

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ComposerEditorSelectionPolicyTest {
    @Test
    fun selectsLowestEditorEvenWhenAnUpperEditorHasFocus() {
        val selected = ComposerEditorSelectionPolicy.bottommostIndex(
            listOf(
                ComposerEditorPosition(editorIndex = 0, bottom = 420, centerY = 390),
                ComposerEditorPosition(editorIndex = 1, bottom = 980, centerY = 940)
            )
        )
        assertEquals(1, selected)
    }

    @Test
    fun usesCenterYToBreakEqualBottomBounds() {
        val selected = ComposerEditorSelectionPolicy.bottommostIndex(
            listOf(
                ComposerEditorPosition(editorIndex = 2, bottom = 800, centerY = 700),
                ComposerEditorPosition(editorIndex = 5, bottom = 800, centerY = 760)
            )
        )
        assertEquals(5, selected)
    }

    @Test
    fun returnsNullWhenNoEditorHasUsableBounds() {
        assertNull(ComposerEditorSelectionPolicy.bottommostIndex(emptyList()))
    }

    @Test
    fun preservesOriginalEditorIndex() {
        assertEquals(
            7,
            ComposerEditorSelectionPolicy.bottommostIndex(
                listOf(ComposerEditorPosition(editorIndex = 7, bottom = 900, centerY = 850))
            )
        )
    }
}
