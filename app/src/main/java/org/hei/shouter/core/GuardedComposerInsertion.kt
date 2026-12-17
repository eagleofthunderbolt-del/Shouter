package org.hei.shouter.core

/** Snapshot of the focused composer before a guarded insertion is attempted. */
data class ComposerSnapshot(
    val text: String,
    val selectionStart: Int,
    val selectionEnd: Int,
    val editable: Boolean,
    val focused: Boolean,
    val expectedTarget: Boolean
)

sealed class ComposerInsertionResult {
    data class Inserted(val text: String, val cursor: Int) : ComposerInsertionResult()
    data class Blocked(val reason: Reason) : ComposerInsertionResult()

    enum class Reason {
        NOT_EDITABLE,
        NOT_FOCUSED,
        WRONG_TARGET,
        INVALID_SELECTION,
        SELECTION_NOT_COLLAPSED
    }
}

/**
 * Plans insertion of the fixed reactivation payload without replacing a draft
 * or submitting the composer. The platform adapter must revalidate the target
 * immediately before applying the returned text and must never invoke Send.
 */
object GuardedComposerInsertion {
    const val PAYLOAD = "Wake up and read"

    fun plan(snapshot: ComposerSnapshot): ComposerInsertionResult {
        if (!snapshot.editable) {
            return ComposerInsertionResult.Blocked(ComposerInsertionResult.Reason.NOT_EDITABLE)
        }
        if (!snapshot.focused) {
            return ComposerInsertionResult.Blocked(ComposerInsertionResult.Reason.NOT_FOCUSED)
        }
        if (!snapshot.expectedTarget) {
            return ComposerInsertionResult.Blocked(ComposerInsertionResult.Reason.WRONG_TARGET)
        }
        if (snapshot.selectionStart !in 0..snapshot.text.length ||
            snapshot.selectionEnd !in 0..snapshot.text.length ||
            snapshot.selectionStart > snapshot.selectionEnd
        ) {
            return ComposerInsertionResult.Blocked(ComposerInsertionResult.Reason.INVALID_SELECTION)
        }
        if (snapshot.selectionStart != snapshot.selectionEnd) {
            return ComposerInsertionResult.Blocked(
                ComposerInsertionResult.Reason.SELECTION_NOT_COLLAPSED
            )
        }

        val cursor = snapshot.selectionStart
        val updated = snapshot.text.substring(0, cursor) +
            PAYLOAD +
            snapshot.text.substring(cursor)
        return ComposerInsertionResult.Inserted(updated, cursor + PAYLOAD.length)
    }
}
