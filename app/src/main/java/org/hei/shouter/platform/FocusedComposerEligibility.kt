package org.hei.shouter.platform

import org.hei.shouter.core.CommandOrigin

/** Pure, fail-closed eligibility rule for a one-shot focused composer insertion. */
internal object FocusedComposerEligibility {
    fun accepts(
        origin: CommandOrigin,
        targetPackage: String?,
        editable: Boolean,
        focused: Boolean,
        textLength: Int?
    ): Boolean =
        targetPackage == origin.packageName &&
            editable &&
            focused &&
            textLength == 0
}
