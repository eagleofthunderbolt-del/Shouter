package org.hei.shouter.platform

import android.accessibilityservice.AccessibilityService
import android.os.Bundle
import android.view.accessibility.AccessibilityNodeInfo
import org.hei.shouter.core.CommandOrigin
import org.hei.shouter.core.ComposerRequestOutcome
import org.hei.shouter.core.ShouterEffectCoordinator
import org.hei.shouter.core.ShouterOriginAwareComposerPort

/**
 * Inserts into only the currently focused, empty, editable input in the app
 * that emitted the command. It never submits or sends.
 *
 * The active root is used only for findFocus(FOCUS_INPUT); no child/sibling
 * traversal or existing input text materialization is performed. Text length
 * is checked solely to avoid overwriting a non-empty draft.
 */
internal class FocusedComposerTextInserter(
    private val service: AccessibilityService
) : ShouterOriginAwareComposerPort {
    override fun requestTextInsertion(text: String, origin: CommandOrigin): ComposerRequestOutcome {
        var root: AccessibilityNodeInfo? = null
        var target: AccessibilityNodeInfo? = null
        return try {
            root = service.rootInActiveWindow ?: return ComposerRequestOutcome.REJECTED
            if (root.packageName?.toString() != origin.packageName) {
                return ComposerRequestOutcome.REJECTED
            }

            target = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
                ?: return ComposerRequestOutcome.REJECTED
            // Do not overwrite an existing draft. Read length only; never convert
            // or retain the user's current input text.
            val targetTextLength = target.text?.length
            if (!FocusedComposerEligibility.accepts(
                    origin = origin,
                    targetPackage = target.packageName?.toString(),
                    editable = target.isEditable,
                    focused = target.isFocused,
                    textLength = targetTextLength
                )
            ) return ComposerRequestOutcome.REJECTED

            val arguments = Bundle().apply {
                putCharSequence(
                    AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE,
                    text
                )
            }
            if (target.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, arguments)) {
                ComposerRequestOutcome.ACCEPTED
            } else {
                ComposerRequestOutcome.REJECTED
            }
        } catch (_: RuntimeException) {
            ComposerRequestOutcome.FAILED
        } finally {
            target?.recycle()
            root?.recycle()
        }
    }

    override fun requestTextInsertion(text: String): ComposerRequestOutcome =
        ComposerRequestOutcome.REJECTED
}
