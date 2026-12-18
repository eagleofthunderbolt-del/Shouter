package org.hei.shouter.platform

import android.accessibilityservice.AccessibilityService
import android.os.Build
import android.os.Bundle
import android.view.accessibility.AccessibilityNodeInfo
import org.hei.shouter.core.CommandOrigin
import org.hei.shouter.core.ComposerRequestOutcome
import org.hei.shouter.core.ShouterOriginAwareComposerPort

/**
 * Inserts into one unambiguous composer in the command's originating app.
 * Send controls are discovered again after insertion because ChatGPT redraws
 * its composer and invalidates the pre-insertion accessibility nodes.
 */
internal class FocusedComposerTextInserter(
    private val service: AccessibilityService
) : ShouterOriginAwareComposerPort {

    override fun requestTextInsertion(text: String, origin: CommandOrigin): ComposerRequestOutcome {
        var root: AccessibilityNodeInfo? = null
        val editableCandidates = mutableListOf<AccessibilityNodeInfo>()
        return try {
            root = service.rootInActiveWindow
                ?: return ComposerRequestOutcome.ROOT_UNAVAILABLE
            if (root.packageName?.toString() != origin.packageName) {
                return ComposerRequestOutcome.ORIGIN_WINDOW_MISMATCH
            }

            var visited = 0
            fun walk(node: AccessibilityNodeInfo) {
                if (++visited > MAX_NODES) return
                try {
                    if (node.packageName?.toString() == origin.packageName &&
                        node.isVisibleToUser && node.isEnabled && node.isEditable
                    ) {
                        editableCandidates += AccessibilityNodeInfo.obtain(node)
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
            val target = when {
                focused.size == 1 -> focused.single()
                focused.size > 1 -> return ComposerRequestOutcome.AMBIGUOUS_EDITABLE_COMPOSERS
                editableCandidates.size == 1 -> editableCandidates.single()
                editableCandidates.isEmpty() -> return ComposerRequestOutcome.NO_EDITABLE_COMPOSER
                else -> return ComposerRequestOutcome.AMBIGUOUS_EDITABLE_COMPOSERS
            }

            if (!target.isFocused) {
                target.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
                target.refresh()
            }
            if (!target.isFocused) return ComposerRequestOutcome.COMPOSER_FOCUS_FAILED

            // Never replace text the user has already entered.
            if (!target.text.isNullOrEmpty()) return ComposerRequestOutcome.COMPOSER_NOT_EMPTY

            val args = Bundle().apply {
                putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
            }
            if (!target.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)) {
                return ComposerRequestOutcome.INSERTION_FAILED
            }

            // The Send button often appears or changes its accessibility node only
            // after text is inserted. Never click a node captured before that redraw.
            when (clickFreshSendControl(origin)) {
                FreshSendResult.CLICK_DISPATCHED -> ComposerRequestOutcome.SEND_ACTION_DISPATCHED
                FreshSendResult.AMBIGUOUS -> ComposerRequestOutcome.SEND_CONTROL_NOT_FOUND
                FreshSendResult.NOT_FOUND -> {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R &&
                        target.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)
                    ) ComposerRequestOutcome.SEND_ACTION_DISPATCHED
                    else ComposerRequestOutcome.SEND_CONTROL_NOT_FOUND
                }
                FreshSendResult.CLICK_FAILED -> ComposerRequestOutcome.SEND_FAILED
            }
        } catch (_: RuntimeException) {
            ComposerRequestOutcome.FAILED
        } finally {
            editableCandidates.forEach { runCatching { it.recycle() } }
            root?.recycle()
        }
    }

    private fun clickFreshSendControl(origin: CommandOrigin): FreshSendResult {
        var freshRoot: AccessibilityNodeInfo? = null
        val candidates = mutableListOf<AccessibilityNodeInfo>()
        return try {
            freshRoot = service.rootInActiveWindow ?: return FreshSendResult.NOT_FOUND
            if (freshRoot.packageName?.toString() != origin.packageName) {
                return FreshSendResult.NOT_FOUND
            }
            var visited = 0
            fun walk(node: AccessibilityNodeInfo) {
                if (++visited > MAX_NODES) return
                try {
                    if (node.packageName?.toString() == origin.packageName &&
                        node.isVisibleToUser && node.isEnabled &&
                        node.isClickable && isExplicitSendControl(node)
                    ) candidates += AccessibilityNodeInfo.obtain(node)
                    for (index in 0 until node.childCount) {
                        if (visited >= MAX_NODES) break
                        val child = try { node.getChild(index) } catch (_: RuntimeException) { null } ?: continue
                        try { walk(child) } finally { child.recycle() }
                    }
                } catch (_: RuntimeException) {
                    // Ignore stale nodes and keep searching the current tree.
                }
            }
            walk(freshRoot)
            when {
                visited > MAX_NODES -> FreshSendResult.NOT_FOUND
                candidates.isEmpty() -> FreshSendResult.NOT_FOUND
                candidates.size != 1 -> FreshSendResult.AMBIGUOUS
                candidates.single().performAction(AccessibilityNodeInfo.ACTION_CLICK) ->
                    FreshSendResult.CLICK_DISPATCHED
                else -> FreshSendResult.CLICK_FAILED
            }
        } finally {
            candidates.forEach { runCatching { it.recycle() } }
            freshRoot?.recycle()
        }
    }

    private fun isExplicitSendControl(node: AccessibilityNodeInfo): Boolean {
        val label = listOfNotNull(
            node.text?.toString(),
            node.contentDescription?.toString()
        ).joinToString(" ").trim().lowercase()
        return label in SEND_LABELS
    }

    override fun requestTextInsertion(text: String): ComposerRequestOutcome =
        ComposerRequestOutcome.REJECTED

    private enum class FreshSendResult {
        CLICK_DISPATCHED, CLICK_FAILED, AMBIGUOUS, NOT_FOUND
    }

    companion object {
        private const val MAX_NODES = 3000
        private val SEND_LABELS = setOf("send", "send message", "send prompt", "submit")
    }
}
