package org.hei.shouter.platform

import android.accessibilityservice.AccessibilityService
import android.graphics.Rect
import android.os.Bundle
import android.view.accessibility.AccessibilityNodeInfo
import org.hei.shouter.core.CommandOrigin
import org.hei.shouter.core.ComposerRequestOutcome
import org.hei.shouter.core.ShouterOriginAwareComposerPort

/**
 * Inserts into one unambiguous composer in the command's originating app.
 *
 * Every operation after ACTION_SET_TEXT uses a newly acquired accessibility
 * tree. WebView/Compose UIs can replace both the editable node and its Send
 * button while the text is being inserted.
 */
internal class FocusedComposerTextInserter(
    private val service: AccessibilityService
) : ShouterOriginAwareComposerPort {

    override fun requestTextInsertion(text: String, origin: CommandOrigin): ComposerRequestOutcome {
        var initialRoot: AccessibilityNodeInfo? = null
        val initialEditors = mutableListOf<AccessibilityNodeInfo>()
        var freshRoot: AccessibilityNodeInfo? = null
        val freshEditors = mutableListOf<AccessibilityNodeInfo>()
        return try {
            initialRoot = service.rootInActiveWindow
                ?: return ComposerRequestOutcome.ROOT_UNAVAILABLE
            if (initialRoot.packageName?.toString() != origin.packageName) {
                return ComposerRequestOutcome.ORIGIN_WINDOW_MISMATCH
            }

            collectEditableNodes(initialRoot, origin.packageName, initialEditors)
            val target = selectUniqueEditor(initialEditors)
                ?: return if (initialEditors.isEmpty()) ComposerRequestOutcome.NO_EDITABLE_COMPOSER
                else ComposerRequestOutcome.AMBIGUOUS_EDITABLE_COMPOSERS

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

            // Do not reuse target or any pre-insertion node after the UI redraw.
            freshRoot = service.rootInActiveWindow
                ?: return ComposerRequestOutcome.INSERTION_FAILED
            if (freshRoot.packageName?.toString() != origin.packageName) {
                return ComposerRequestOutcome.ORIGIN_WINDOW_MISMATCH
            }
            collectEditableNodes(freshRoot, origin.packageName, freshEditors)
            val refreshedEditor = selectUniqueEditor(freshEditors)
                ?: return if (freshEditors.size > 1) ComposerRequestOutcome.AMBIGUOUS_EDITABLE_COMPOSERS
                else ComposerRequestOutcome.COMPOSER_TEXT_NOT_CONFIRMED
            if (refreshedEditor.text?.toString() != text) {
                return ComposerRequestOutcome.COMPOSER_TEXT_NOT_CONFIRMED
            }

            // Search the same fresh tree. A labelled TextView may sit inside the
            // actual clickable Button, so resolve the nearest clickable ancestor.
            when (clickFreshSendControl(freshRoot, origin.packageName)) {
                FreshSendResult.CLICK_DISPATCHED -> ComposerRequestOutcome.SEND_ACTION_DISPATCHED
                FreshSendResult.AMBIGUOUS -> ComposerRequestOutcome.SEND_CONTROL_AMBIGUOUS
                FreshSendResult.NOT_FOUND -> ComposerRequestOutcome.SEND_CONTROL_NOT_FOUND
                FreshSendResult.CLICK_FAILED -> ComposerRequestOutcome.SEND_FAILED
            }
        } catch (_: RuntimeException) {
            ComposerRequestOutcome.FAILED
        } finally {
            initialEditors.forEach { runCatching { it.recycle() } }
            freshEditors.forEach { runCatching { it.recycle() } }
            initialRoot?.recycle()
            freshRoot?.recycle()
        }
    }

    private fun collectEditableNodes(
        root: AccessibilityNodeInfo,
        packageName: String,
        output: MutableList<AccessibilityNodeInfo>
    ) {
        var visited = 0
        fun walk(node: AccessibilityNodeInfo) {
            if (++visited > MAX_NODES) return
            try {
                if (node.packageName?.toString() == packageName &&
                    node.isVisibleToUser && node.isEnabled && node.isEditable
                ) output += AccessibilityNodeInfo.obtain(node)
                for (index in 0 until node.childCount) {
                    if (visited >= MAX_NODES) break
                    val child = try { node.getChild(index) } catch (_: RuntimeException) { null } ?: continue
                    try { walk(child) } finally { child.recycle() }
                }
            } catch (_: RuntimeException) {
                // Ignore stale nodes while the target app redraws.
            }
        }
        walk(root)
    }

    private fun selectUniqueEditor(
        editors: List<AccessibilityNodeInfo>
    ): AccessibilityNodeInfo? {
        val focused = editors.filter { runCatching { it.isFocused }.getOrDefault(false) }
        return when {
            focused.size == 1 -> focused.single()
            focused.size > 1 -> null
            editors.size == 1 -> editors.single()
            else -> null
        }
    }

    private fun clickFreshSendControl(
        freshRoot: AccessibilityNodeInfo,
        packageName: String
    ): FreshSendResult {
        val candidates = linkedMapOf<String, AccessibilityNodeInfo>()
        var visited = 0
        fun walk(node: AccessibilityNodeInfo) {
            if (++visited > MAX_NODES) return
            try {
                if (node.packageName?.toString() == packageName &&
                    node.isVisibleToUser && node.isEnabled && isExplicitSendControl(node)
                ) {
                    var clickable: AccessibilityNodeInfo? = AccessibilityNodeInfo.obtain(node)
                    var depth = 0
                    while (clickable != null && depth <= MAX_ANCESTOR_DEPTH) {
                        if (clickable.isVisibleToUser && clickable.isEnabled && clickable.isClickable) {
                            val key = nodeIdentity(clickable)
                            if (!candidates.containsKey(key)) {
                                candidates[key] = AccessibilityNodeInfo.obtain(clickable)
                            }
                            clickable.recycle()
                            clickable = null
                            break
                        }
                        val parent = try { clickable.parent } catch (_: RuntimeException) { null }
                        clickable.recycle()
                        clickable = parent
                        depth++
                    }
                    clickable?.recycle()
                }
                for (index in 0 until node.childCount) {
                    if (visited >= MAX_NODES) break
                    val child = try { node.getChild(index) } catch (_: RuntimeException) { null } ?: continue
                    try { walk(child) } finally { child.recycle() }
                }
            } catch (_: RuntimeException) {
                // Ignore stale nodes and continue scanning the current snapshot.
            }
        }

        return try {
            walk(freshRoot)
            when {
                visited > MAX_NODES -> FreshSendResult.NOT_FOUND
                candidates.isEmpty() -> FreshSendResult.NOT_FOUND
                candidates.size != 1 -> FreshSendResult.AMBIGUOUS
                candidates.values.single().performAction(AccessibilityNodeInfo.ACTION_CLICK) ->
                    FreshSendResult.CLICK_DISPATCHED
                else -> FreshSendResult.CLICK_FAILED
            }
        } finally {
            candidates.values.forEach { runCatching { it.recycle() } }
        }
    }

    private fun nodeIdentity(node: AccessibilityNodeInfo): String {
        val bounds = Rect()
        node.getBoundsInScreen(bounds)
        return listOf(
            node.packageName?.toString().orEmpty(),
            node.className?.toString().orEmpty(),
            node.viewIdResourceName.orEmpty(),
            bounds.flattenToString()
        ).joinToString("|")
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
        private const val MAX_ANCESTOR_DEPTH = 4
        private val SEND_LABELS = setOf("send", "send message", "send prompt", "submit")
    }
}
