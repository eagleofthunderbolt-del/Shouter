package org.hei.shouter.platform

import android.accessibilityservice.AccessibilityService
import android.os.Build
import android.os.Bundle
import android.view.accessibility.AccessibilityNodeInfo
import org.hei.shouter.core.CommandOrigin
import org.hei.shouter.core.ComposerRequestOutcome
import org.hei.shouter.core.ShouterOriginAwareComposerPort

/**
 * Inserts the activation text into only the currently focused, empty, editable
 * input in the app that emitted the command, then invokes that input's IME
 * editor action. It never clicks arbitrary controls or traverses the view tree.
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
            // Read length only; never convert or retain the existing composer text.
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
            if (!target.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, arguments)) {
                return ComposerRequestOutcome.REJECTED
            }

            // ACTION_IME_ENTER invokes the focused editor's IME action (normally
            // Send for chat composers). Do not fall back to blind clicks or keys.
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
                ComposerRequestOutcome.SEND_FAILED
            } else if (target.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)) {
                ComposerRequestOutcome.SENT
            } else {
                ComposerRequestOutcome.SEND_FAILED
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
