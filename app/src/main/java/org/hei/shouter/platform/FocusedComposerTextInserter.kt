package org.hei.shouter.platform

import android.accessibilityservice.AccessibilityService
import android.graphics.Rect
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.accessibility.AccessibilityNodeInfo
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
    private val diagnostic: (String) -> Unit = {},
    private val canSend: () -> Boolean = { true }
) : ShouterOriginAwareComposerPort {
    /** Exact Android accessibility window ID captured with the command snapshot. */
    @Volatile var targetWindowId: Int = -1

    private fun targetRoot(packageName: String, expectedId: Int = targetWindowId): AccessibilityNodeInfo? {
        if (expectedId < 0) {
            val active = runCatching { service.rootInActiveWindow }.getOrNull()
            if (active?.packageName?.toString() == packageName) return active
            active?.recycle()
        }
        return try {
            service.windows.firstNotNullOfOrNull { window ->
                try {
                    if (expectedId >= 0 && window.id != expectedId) return@firstNotNullOfOrNull null
                    val root = window.root ?: return@firstNotNullOfOrNull null
                    if (root.packageName?.toString() == packageName) root
                    else { root.recycle(); null }
                } catch (_: RuntimeException) {
                    null
                } finally {
                    window.recycle()
                }
            }
        } catch (_: RuntimeException) { null }
    }

    override fun requestTextInsertion(text: String, origin: CommandOrigin): ComposerRequestOutcome {
        var initialRoot: AccessibilityNodeInfo? = null
        val initialEditors = mutableListOf<AccessibilityNodeInfo>()
        return try {
            initialRoot = targetRoot(origin.packageName)
                ?: return ComposerRequestOutcome.ROOT_UNAVAILABLE
            if (initialRoot.packageName?.toString() != origin.packageName) {
                return ComposerRequestOutcome.ORIGIN_WINDOW_MISMATCH
            }

            collectEditableNodes(initialRoot, origin.packageName, initialEditors)
            var target = selectEditorForOrigin(initialEditors, initialRoot, origin.packageName)
            recordEditorCandidates(origin.packageName, initialEditors, initialRoot, target)
            if (target == null) return if (initialEditors.isEmpty()) ComposerRequestOutcome.NO_EDITABLE_COMPOSER
                else ComposerRequestOutcome.AMBIGUOUS_EDITABLE_COMPOSERS

            // Do not click or focus the composer before inserting. ACTION_CLICK on
            // an EditText opens the input method editor, which leaves the Samsung
            // keyboard covering the screen after Shouter sends the command. Try the
            // accessibility SET_TEXT action directly on the selected editor instead.
            // This preserves the app-specific target selection while keeping the IME
            // closed. If the host rejects SET_TEXT, fail safely rather than opening it.
            diagnostic("COMPOSER_FOCUS_SKIPPED package=${origin.packageName} reason=KEEP_IME_CLOSED")

            val existingText = composerText(target, origin.packageName)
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

            // Return to the service event loop immediately. The delayed continuation
            // reacquires the originating window and Send control after the UI redraw;
            // no AccessibilityNodeInfo is retained across the delay.
            val expectedWindowId = targetWindowId
            diagnostic("COMPOSER_UPDATE_WAIT_SCHEDULED package=${origin.packageName} delayMs=$COMPOSER_UPDATE_DELAY_MS windowId=$expectedWindowId")
            Handler(Looper.getMainLooper()).postDelayed({
                sendFromFreshWindow(text, origin, expectedWindowId)
            }, COMPOSER_UPDATE_DELAY_MS)
            ComposerRequestOutcome.SEND_ACTION_SCHEDULED
        } catch (_: RuntimeException) {
            ComposerRequestOutcome.FAILED
        } finally {
            initialEditors.forEach { runCatching { it.recycle() } }
            initialRoot?.recycle()
        }
    }

    /** Runs on the main looper after the composer has had time to redraw. */
    private fun sendFromFreshWindow(text: String, origin: CommandOrigin, expectedWindowId: Int) {
        if (!runCatching { canSend() }.getOrDefault(false)) {
            diagnostic("DELAYED_SEND_RESULT package=${origin.packageName} result=CANCELLED_MASTER_OFF windowId=$expectedWindowId")
            return
        }
        var root: AccessibilityNodeInfo? = null
        val editors = mutableListOf<AccessibilityNodeInfo>()
        val result = try {
            root = targetRoot(origin.packageName, expectedWindowId)
                ?: return diagnostic("DELAYED_SEND_RESULT package=${origin.packageName} result=ROOT_UNAVAILABLE windowId=$expectedWindowId")
            if (root.packageName?.toString() != origin.packageName) {
                return diagnostic("DELAYED_SEND_RESULT package=${origin.packageName} result=ORIGIN_WINDOW_MISMATCH windowId=$expectedWindowId")
            }
            collectEditableNodes(root, origin.packageName, editors)
            val matchingDrafts = editors.count { composerText(it, origin.packageName) == text }
            diagnostic("POST_INSERT_DRAFT_MATCHES package=${origin.packageName} count=$matchingDrafts editors=${editors.size}")
            when (clickFreshSendControl(root, origin.packageName)) {
                FreshSendResult.CLICK_DISPATCHED -> "SEND_ACTION_DISPATCHED"
                FreshSendResult.AMBIGUOUS -> "SEND_CONTROL_AMBIGUOUS"
                FreshSendResult.NOT_FOUND -> "SEND_CONTROL_NOT_FOUND"
                FreshSendResult.CLICK_FAILED -> "SEND_FAILED"
            }
        } catch (_: RuntimeException) {
            "FAILED"
        } finally {
            editors.forEach { runCatching { it.recycle() } }
            root?.recycle()
        }
        diagnostic("DELAYED_SEND_RESULT package=${origin.packageName} result=$result windowId=$expectedWindowId")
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
            val page = packageName != "com.android.chrome" ||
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
        if (packageName == "com.android.chrome") {
            val placeholder = editor.hintText?.toString()?.trim().orEmpty()
            if (placeholder.isNotEmpty() && value.trim() == placeholder) return null
        }
        return value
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
        "com.android.chrome" -> selectChromeWebComposer(editors, root)
        else -> null
    }

    /** Native ChatGPT can expose more than one editable node; the lowest one is the composer. */
    private fun selectChatGptEditor(editors: List<AccessibilityNodeInfo>): AccessibilityNodeInfo? {
        if (editors.size == 1) return editors.single()
        val positions = editors.mapIndexedNotNull { index, editor ->
            val bounds = Rect()
            if (runCatching { editor.getBoundsInScreen(bounds) }.isSuccess && !bounds.isEmpty) {
                ComposerEditorPosition(index, bounds.bottom, bounds.centerY())
            } else null
        }
        val selectedIndex = ComposerEditorSelectionPolicy.bottommostIndex(positions) ?: return null
        return editors.getOrNull(selectedIndex)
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
                    (packageName != "com.android.chrome" || isChromePageNode(node, freshRoot))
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
        private const val COMPOSER_UPDATE_DELAY_MS = 1_000L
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
