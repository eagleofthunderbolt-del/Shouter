package org.hei.shouter.platform

import android.accessibilityservice.AccessibilityService
import android.os.Build
import android.os.Bundle
import android.view.accessibility.AccessibilityNodeInfo
import org.hei.shouter.core.CommandOrigin
import org.hei.shouter.core.ComposerRequestOutcome
import org.hei.shouter.core.ShouterOriginAwareComposerPort

/**
 * Finds an unambiguous, visible composer in the command's originating app.
 * Existing user text is never overwritten. Only an explicitly labelled Send
 * control or the focused editor's IME action may submit the inserted text.
 */
internal class FocusedComposerTextInserter(
    private val service: AccessibilityService
) : ShouterOriginAwareComposerPort {

    override fun requestTextInsertion(text: String, origin: CommandOrigin): ComposerRequestOutcome {
        var root: AccessibilityNodeInfo? = null
        var target: AccessibilityNodeInfo? = null
        var sendControl: AccessibilityNodeInfo? = null
        return try {
            root = service.rootInActiveWindow
                ?: return ComposerRequestOutcome.ROOT_UNAVAILABLE
            if (root.packageName?.toString() != origin.packageName) {
                return ComposerRequestOutcome.ORIGIN_WINDOW_MISMATCH
            }

            val editableCandidates = mutableListOf<AccessibilityNodeInfo>()
            val sendCandidates = mutableListOf<AccessibilityNodeInfo>()
            var visited = 0

            fun walk(node: AccessibilityNodeInfo) {
                if (++visited > MAX_NODES) return
                try {
                    val samePackage = node.packageName?.toString() == origin.packageName
                    if (samePackage && node.isVisibleToUser && node.isEnabled) {
                        if (node.isEditable) {
                            editableCandidates += AccessibilityNodeInfo.obtain(node)
                        }
                        if (node.isClickable && isExplicitSendControl(node)) {
                            sendCandidates += AccessibilityNodeInfo.obtain(node)
                        }
                    }
                    for (i in 0 until node.childCount) {
                        if (visited >= MAX_NODES) break
                        val child = try { node.getChild(i) } catch (_: RuntimeException) { null } ?: continue
                        try { walk(child) } finally { child.recycle() }
                    }
                } catch (_: RuntimeException) {
                    // Accessibility nodes can become stale while the app redraws.
                }
            }

            walk(root)
            if (visited > MAX_NODES) return ComposerRequestOutcome.FAILED

            val focused = editableCandidates.filter { it.isFocused }
            target = when {
                focused.size == 1 -> focused.single()
                focused.size > 1 -> return ComposerRequestOutcome.AMBIGUOUS_EDITABLE_COMPOSERS
                editableCandidates.size == 1 -> editableCandidates.single()
                editableCandidates.isEmpty() -> return ComposerRequestOutcome.NO_EDITABLE_COMPOSER
                else -> return ComposerRequestOutcome.AMBIGUOUS_EDITABLE_COMPOSERS
            }
            editableCandidates.filter { it !== target }.forEach { it.recycle() }
            editableCandidates.clear()

            // Focus the identified composer if needed, then verify actual input focus.
            if (!target.isFocused) {
                target.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
                target.refresh()
            }
            if (!target.isFocused) return ComposerRequestOutcome.COMPOSER_FOCUS_FAILED

            // Do not overwrite text already entered by the user.
            if (target.text?.length != 0) return ComposerRequestOutcome.COMPOSER_NOT_EMPTY

            val args = Bundle().apply {
                putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
            }
            if (!target.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)) {
                return ComposerRequestOutcome.INSERTION_FAILED
            }

            // Prefer a unique, explicit Send button in this same app/window.
            if (sendCandidates.size == 1) {
                sendControl = sendCandidates.single()
                if (sendControl.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
                    return ComposerRequestOutcome.SENT
                }
                return ComposerRequestOutcome.SEND_FAILED
            }
            if (sendCandidates.size > 1) return ComposerRequestOutcome.SEND_CONTROL_NOT_FOUND

            // Some editors expose their Send action as the IME Enter action.
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R &&
                target.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)
            ) ComposerRequestOutcome.SENT else ComposerRequestOutcome.SEND_CONTROL_NOT_FOUND
        } catch (_: RuntimeException) {
            ComposerRequestOutcome.FAILED
        } finally {
            editableCandidatesCleanup(target, sendControl)
            root?.recycle()
        }
    }

    private fun isExplicitSendControl(node: AccessibilityNodeInfo): Boolean {
        val label = listOfNotNull(
            node.text?.toString(),
            node.contentDescription?.toString()
        ).joinToString(" ").trim().lowercase()
        return label in SEND_LABELS
    }

    private fun editableCandidatesCleanup(
        target: AccessibilityNodeInfo?,
        sendControl: AccessibilityNodeInfo?
    ) {
        target?.recycle()
        sendControl?.recycle()
    }

    override fun requestTextInsertion(text: String): ComposerRequestOutcome =
        ComposerRequestOutcome.REJECTED

    companion object {
        private const val MAX_NODES = 3000
        private val SEND_LABELS = setOf(
            "send", "send message", "send prompt", "submit"
        )
    }
}
