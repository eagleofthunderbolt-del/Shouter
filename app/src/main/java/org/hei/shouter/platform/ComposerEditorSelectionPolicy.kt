package org.hei.shouter.platform

/** Screen position for an editable node, retaining its original index in the accessibility tree. */
internal data class ComposerEditorPosition(
    val editorIndex: Int,
    val bottom: Int,
    val centerY: Int
)

/** Native and web composers can coexist with other editable surfaces; select the lowest one. */
internal object ComposerEditorSelectionPolicy {
    fun bottommostIndex(positions: List<ComposerEditorPosition>): Int? =
        positions.maxWithOrNull(
            compareBy<ComposerEditorPosition> { it.bottom }
                .thenBy { it.centerY }
        )?.editorIndex
}
