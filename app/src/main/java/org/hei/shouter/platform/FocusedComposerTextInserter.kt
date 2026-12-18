package org.hei.shouter.platform

import android.accessibilityservice.AccessibilityService
import android.graphics.Rect
import android.os.Bundle
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import org.hei.shouter.core.CommandOrigin
import org.hei.shouter.core.canReuseComposerDraft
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
    private val service: AccessibilityService,
    private val diagnostic: (String) -> Unit = {}
) : ShouterOriginAwareComposerPort {
    private data class PendingSend(val text: String, val transcriptContainedTextBeforeClick: Boolean)
    private val pendingSendByPackage = mutableMapOf<String, PendingSend>()

    /**
     * Cross-app handoff is allowed only when Chrome's own address-bar node exposes
     * an exact supported ChatGPT host. Page text alone is not sufficient proof.
     */
    fun isChatGptChromeWindow(root: AccessibilityNodeInfo): Boolean {
        if (root.packageName?.toString() != CHROME_PACKAGE) return false
        var visited = 0
        fun walk(node: AccessibilityNodeInfo): Boolean {
            if (++visited > MAX_NODES) return false
            return try {
                val id = node.viewIdResourceName.orEmpty().lowercase()
                if (id.contains("url_bar") || id.contains("location_bar")) {
                    val address = listOfNotNull(
                        node.text?.toString(),
                        node.contentDescription?.toString()
                    ).joinToString(" ").lowercase()
                    if (address.contains("chatgpt.com") || address.contains("chat.openai.com")) return true
                }
                for (index in 0 until node.childCount) {
                    if (visited >= MAX_NODES) break
                    val child = try { node.getChild(index) } catch (_: RuntimeException) { null } ?: continue
                    val found = try { walk(child) } finally { child.recycle() }
                    if (found) return true
                }
                false
            } catch (_: RuntimeException) { false }
        }
        return walk(root)
    }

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
            val target = selectEditorForOrigin(initialEditors, initialRoot, origin.packageName)
            recordEditorCandidates(origin.packageName, initialEditors, initialRoot, target)
            if (target == null) return if (initialEditors.isEmpty()) ComposerRequestOutcome.NO_EDITABLE_COMPOSER
                else ComposerRequestOutcome.AMBIGUOUS_EDITABLE_COMPOSERS

            val existingText = composerText(target, origin.packageName)
            val pendingSend = pendingSendByPackage[origin.packageName]
            if (pendingSend?.text == text) {
                if (existingText.isNullOrEmpty()) {
                    if (isSendConfirmedAfterClick(text, origin, pendingSend.transcriptContainedTextBeforeClick)) {
                        pendingSendByPackage.remove(origin.packageName)
                        return ComposerRequestOutcome.SEND_ACTION_DISPATCHED
                    }
                    return ComposerRequestOutcome.SEND_NOT_CONFIRMED
                }
                if (canReuseComposerDraft(existingText, text)) {
                    // A previous click was dispatched. Do not click again while the
                    // same draft remains visible, since that could submit twice.
                    return ComposerRequestOutcome.SEND_NOT_CONFIRMED
                }
            }
            if (!existingText.isNullOrEmpty() && !canReuseComposerDraft(existingText, text)) {
                return ComposerRequestOutcome.COMPOSER_NOT_EMPTY
            }

            // Reuse only our exact activation draft. Never overwrite another draft.
            if (!canReuseComposerDraft(existingText, text)) {
                val args = Bundle().apply {
                    putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
                }
                if (!target.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)) {
                    return ComposerRequestOutcome.INSERTION_FAILED
                }
            }

            // Some apps/WebViews raise the soft keyboard as a side effect of ACTION_SET_TEXT.
            // Dismiss it only when Android exposes an actual input-method window; never send
            // a blind BACK action that could navigate away from the conversation.
            dismissKeyboardIfVisible()

            // Do not reuse target or any pre-insertion node after the UI redraw.
            freshRoot = service.rootInActiveWindow
                ?: return ComposerRequestOutcome.INSERTION_FAILED
            if (freshRoot.packageName?.toString() != origin.packageName) {
                return ComposerRequestOutcome.ORIGIN_WINDOW_MISMATCH
            }
            collectEditableNodes(freshRoot, origin.packageName, freshEditors)
            // After ACTION_SET_TEXT, WebView may reorder or replace its editor nodes.
            // Re-identify our exact draft by value instead of blindly selecting the
            // current bottommost candidate, which could now be a different field.
            val matchingDrafts = freshEditors.filter { composerText(it, origin.packageName) == text }
            if (matchingDrafts.size != 1) {
                diagnostic("POST_INSERT_DRAFT_MATCHES package=${origin.packageName} count=${matchingDrafts.size} editors=${freshEditors.size}")
                return if (matchingDrafts.size > 1) ComposerRequestOutcome.AMBIGUOUS_EDITABLE_COMPOSERS
                    else ComposerRequestOutcome.COMPOSER_TEXT_NOT_CONFIRMED
            }

            // Search the same fresh tree. A labelled TextView may sit inside the
            // actual clickable Button, so resolve the nearest clickable ancestor.
            when (clickFreshSendControl(freshRoot, origin.packageName)) {
                FreshSendResult.CLICK_DISPATCHED -> {
                    val alreadyVisible = containsVisibleTranscriptText(initialRoot, text)
                    if (isSendConfirmedAfterClick(text, origin, alreadyVisible)) {
                        pendingSendByPackage.remove(origin.packageName)
                        ComposerRequestOutcome.SEND_ACTION_DISPATCHED
                    } else {
                        pendingSendByPackage[origin.packageName] = PendingSend(text, alreadyVisible)
                        ComposerRequestOutcome.SEND_NOT_CONFIRMED
                    }
                }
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

    private fun isSendConfirmedAfterClick(
        text: String,
        origin: CommandOrigin,
        transcriptContainedTextBeforeClick: Boolean
    ): Boolean {
        var root: AccessibilityNodeInfo? = null
        val editors = mutableListOf<AccessibilityNodeInfo>()
        return try {
            val activeRoot = service.rootInActiveWindow ?: return false
            root = activeRoot
            if (activeRoot.packageName?.toString() != origin.packageName) return false
            collectEditableNodes(activeRoot, origin.packageName, editors)
            // Chrome can expose a second editable surface above the actual composer.
            // After Send, the composer may disappear, making that unrelated field the
            // new bottommost editor. Verify that our exact draft is gone anywhere,
            // rather than requiring the newly-bottommost editor to be empty.
            val draftStillPresent = if (origin.packageName == CHROME_PACKAGE) {
                editors.any { composerText(it, origin.packageName) == text }
            } else {
                val editor = selectEditorForOrigin(editors, activeRoot, origin.packageName)
                    ?: return false
                composerText(editor, origin.packageName) != null
            }
            !draftStillPresent &&
                !transcriptContainedTextBeforeClick &&
                containsVisibleTranscriptText(activeRoot, text)
        } catch (_: RuntimeException) {
            false
        } finally {
            editors.forEach { runCatching { it.recycle() } }
            root?.recycle()
        }
    }

    /** Exact visible transcript match outside editable fields; never logs message text. */
    private fun containsVisibleTranscriptText(root: AccessibilityNodeInfo, text: String): Boolean {
        var visited = 0
        fun walk(node: AccessibilityNodeInfo): Boolean {
            if (++visited > MAX_NODES) return false
            return try {
                if (node.isVisibleToUser && !node.isEditable &&
                    (node.text?.toString()?.trim() == text || node.contentDescription?.toString()?.trim() == text)
                ) return true
                for (index in 0 until node.childCount) {
                    if (visited >= MAX_NODES) break
                    val child = try { node.getChild(index) } catch (_: RuntimeException) { null } ?: continue
                    val found = try { walk(child) } finally { child.recycle() }
                    if (found) return true
                }
                false
            } catch (_: RuntimeException) {
                false
            }
        }
        return walk(root)
    }

    /** Logs only accessibility metadata, never composer text or page content. */
    private fun recordEditorCandidates(
        packageName: String,
        editors: List<AccessibilityNodeInfo>,
        root: AccessibilityNodeInfo,
        selected: AccessibilityNodeInfo?
    ) {
        val details = editors.take(MAX_DIAGNOSTIC_CANDIDATES).joinToString(";") { editor ->
            val bounds = Rect()
            runCatching { editor.getBoundsInScreen(bounds) }
            val id = runCatching { editor.viewIdResourceName.orEmpty() }.getOrDefault("")
            val clazz = runCatching { editor.className?.toString().orEmpty() }.getOrDefault("")
            val hint = runCatching { hasComposerHint(editor) }.getOrDefault(false)
            val focused = runCatching { editor.isFocused }.getOrDefault(false)
            val textLength = runCatching { editor.text?.length ?: 0 }.getOrDefault(-1)
            val hintLength = runCatching { editor.hintText?.length ?: 0 }.getOrDefault(-1)
            val textMatchesHint = runCatching {
                val value = editor.text?.toString()?.trim().orEmpty()
                val placeholder = editor.hintText?.toString()?.trim().orEmpty()
                value.isNotEmpty() && placeholder.isNotEmpty() && value == placeholder
            }.getOrDefault(false)
            val page = packageName != CHROME_PACKAGE ||
                runCatching { isChromePageNode(editor, root) }.getOrDefault(false)
            "class=$clazz,id=$id,focused=$focused,hint=$hint,textLength=$textLength,hintLength=$hintLength,textMatchesHint=$textMatchesHint,page=$page,bounds=${bounds.flattenToString()},selected=${editor === selected}"
        }
        runCatching {
            diagnostic("COMPOSER_CANDIDATES package=$packageName count=${editors.size} selected=${selected != null} [$details]")
        }
    }

    /**
     * Chrome/WebView can expose a contenteditable placeholder through node.text
     * instead of hintText. Treat that exact placeholder (and invisible-only text)
     * as empty, but preserve every other non-empty draft.
     */
    private fun composerText(editor: AccessibilityNodeInfo, packageName: String): String? {
        val value = editor.text?.toString().orEmpty()
        if (value.isEmpty() || value.all { it.isWhitespace() || it == '\u200B' || it == '\uFEFF' }) {
            return null
        }
        if (packageName == CHROME_PACKAGE) {
            val placeholder = editor.hintText?.toString()?.trim().orEmpty()
            if (placeholder.isNotEmpty() && value.trim() == placeholder) return null
        }
        return value
    }

    private fun dismissKeyboardIfVisible() {
        val inputMethodVisible = runCatching {
            var visible = false
            service.windows.forEach { window ->
                try {
                    if (window.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD) visible = true
                } finally {
                    window.recycle()
                }
            }
            visible
        }.getOrDefault(false)
        if (inputMethodVisible) {
            runCatching { service.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK) }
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

    /** Select with app-specific rules: native ChatGPT semantics vs Chrome webpage semantics. */
    private fun selectEditorForOrigin(
        editors: List<AccessibilityNodeInfo>,
        root: AccessibilityNodeInfo,
        packageName: String
    ): AccessibilityNodeInfo? = when (packageName) {
        CHATGPT_PACKAGE -> selectChatGptEditor(editors)
        CHROME_PACKAGE -> selectChromeWebComposer(editors, root)
        else -> null
    }

    /** The native app should expose one focused or explicitly labelled composer. */
    private fun selectChatGptEditor(editors: List<AccessibilityNodeInfo>): AccessibilityNodeInfo? {
        val focused = editors.filter { runCatching { it.isFocused }.getOrDefault(false) }
        if (focused.size == 1) return focused.single()
        if (focused.size > 1) return null

        val hinted = editors.filter(::hasComposerHint)
        if (hinted.size == 1) return hinted.single()
        if (hinted.size > 1) return null
        return editors.singleOrNull()
    }

    /**
     * Chrome exposes several editable surfaces. Exclude known browser-owned
     * controls, then always choose the page editor with the lowest screen
     * position. Focus and hint metadata must not override vertical position:
     * the ChatGPT composer can be unfocused while another surface is focused.
     */
    private fun selectChromeWebComposer(
        editors: List<AccessibilityNodeInfo>,
        root: AccessibilityNodeInfo
    ): AccessibilityNodeInfo? {
        return editors.asSequence()
            .filter { isChromePageNode(it, root) }
            .mapNotNull { editor ->
                val bounds = Rect()
                if (runCatching { editor.getBoundsInScreen(bounds) }.isSuccess && !bounds.isEmpty) {
                    Triple(editor, bounds.bottom, bounds.centerY())
                } else null
            }
            .maxWithOrNull(compareBy<Triple<AccessibilityNodeInfo, Int, Int>> { it.second }.thenBy { it.third })
            ?.first
    }

    private fun hasComposerHint(editor: AccessibilityNodeInfo): Boolean {
        val hint = runCatching { editor.hintText?.toString().orEmpty().lowercase() }.getOrDefault("")
        val description = runCatching { editor.contentDescription?.toString().orEmpty().lowercase() }.getOrDefault("")
        val identity = runCatching { editor.viewIdResourceName.orEmpty().lowercase() }.getOrDefault("")
        return listOf(hint, description, identity).any { value ->
            value.contains("message") || value.contains("prompt") ||
                value.contains("composer") || value.contains("ask")
        }
    }

    /** Reject Chrome's address bar, toolbar, and other browser-owned controls. */
    private fun isChromePageNode(node: AccessibilityNodeInfo, root: AccessibilityNodeInfo): Boolean {
        val nodeBounds = Rect()
        if (runCatching { node.getBoundsInScreen(nodeBounds) }.isFailure || nodeBounds.isEmpty) {
            return false
        }

        var current: AccessibilityNodeInfo? = AccessibilityNodeInfo.obtain(node)
        var depth = 0
        return try {
            while (current != null && depth <= MAX_ANCESTOR_DEPTH + 4) {
                val active = current ?: break
                val id = runCatching { active.viewIdResourceName.orEmpty().lowercase() }.getOrDefault("")
                if (CHROME_BROWSER_CHROME_IDS.any(id::contains)) return false
                val parent = runCatching { active.parent }.getOrNull()
                active.recycle()
                current = parent
                depth++
            }
            true
        } finally {
            current?.recycle()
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
                    node.isVisibleToUser && node.isEnabled && isExplicitSendControl(node) &&
                    (packageName != CHROME_PACKAGE || isChromePageNode(node, freshRoot))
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
        private const val MAX_DIAGNOSTIC_CANDIDATES = 12
        private const val MAX_ANCESTOR_DEPTH = 4
        private const val CHATGPT_PACKAGE = "com.openai.chatgpt"
        private const val CHROME_PACKAGE = "com.android.chrome"
        private val CHROME_BROWSER_CHROME_IDS = setOf(
            "url_bar", "location_bar", "toolbar", "top_controls",
            "tab_switcher", "search_box_text", "menu_button"
        )
        private val SEND_LABELS = setOf("send", "send message", "send prompt", "submit")
    }
}
