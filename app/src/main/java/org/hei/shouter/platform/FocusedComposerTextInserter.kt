package org.hei.shouter.platform

import android.accessibilityservice.AccessibilityService
import android.graphics.Rect
import android.os.Bundle
import android.os.SystemClock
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
    private val diagnostic: (String) -> Unit = {}
) : ShouterOriginAwareComposerPort {
    private data class PendingSend(val text: String, val transcriptContainedTextBeforeClick: Boolean)
    private val pendingSendByPackage = mutableMapOf<String, PendingSend>()

    /** Exact Android accessibility window ID captured with the command snapshot. */
    @Volatile var targetWindowId: Int = -1

    private fun targetRoot(packageName: String): AccessibilityNodeInfo? {
        val expectedId = targetWindowId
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
        var freshRoot: AccessibilityNodeInfo? = null
        val freshEditors = mutableListOf<AccessibilityNodeInfo>()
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

            // Reacquire the same originating window after the UI redraw. Do not use
            // rootInActiveWindow here: it may belong to a completely different app.
            // Accessibility can publish ACTION_SET_TEXT one or more UI frames later.
            // Poll the same originating window briefly before treating a stale tree as failure.
            val insertTimeout = if (origin.packageName == CHATGPT_PACKAGE) CHATGPT_INSERTION_CONFIRM_TIMEOUT_MS else INSERTION_CONFIRM_TIMEOUT_MS
            val insertDeadline = SystemClock.uptimeMillis() + insertTimeout
            var matchingDrafts = emptyList<AccessibilityNodeInfo>()
            do {
                freshRoot?.recycle()
                val currentRoot = targetRoot(origin.packageName)
                    ?: return ComposerRequestOutcome.INSERTION_FAILED
                freshRoot = currentRoot
                if (currentRoot.packageName?.toString() != origin.packageName) {
                    return ComposerRequestOutcome.ORIGIN_WINDOW_MISMATCH
                }
                freshEditors.forEach { runCatching { it.recycle() } }
                freshEditors.clear()
                collectEditableNodes(currentRoot, origin.packageName, freshEditors)
                // Match the exact inserted value, not whichever editor is currently bottommost.
                matchingDrafts = freshEditors.filter { composerText(it, origin.packageName) == text }
                if (matchingDrafts.size == 1 || matchingDrafts.size > 1) break
                if (SystemClock.uptimeMillis() < insertDeadline) SystemClock.sleep(POLL_INTERVAL_MS)
            } while (SystemClock.uptimeMillis() < insertDeadline)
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
        val sendTimeout = if (origin.packageName == CHATGPT_PACKAGE) CHATGPT_SEND_CONFIRM_TIMEOUT_MS else SEND_CONFIRM_TIMEOUT_MS
        val deadline = SystemClock.uptimeMillis() + sendTimeout
        var confirmed = false
        var lastVerificationState: String? = null
        do {
            var root: AccessibilityNodeInfo? = null
            val editors = mutableListOf<AccessibilityNodeInfo>()
            try {
                val activeRoot = targetRoot(origin.packageName)
                root = activeRoot
                if (activeRoot != null && activeRoot.packageName?.toString() == origin.packageName) {
                    collectEditableNodes(activeRoot, origin.packageName, editors)
                    val draftStillPresent = editors.any {
                        composerText(it, origin.packageName) == text
                    }
                    val transcriptMatch = containsVisibleTranscriptText(activeRoot, text)
                    val verificationState =
                        "SEND_VERIFICATION package=${origin.packageName} draftStillPresent=$draftStillPresent " +
                            "transcriptMatch=$transcriptMatch editors=${editors.size}"
                    if (verificationState != lastVerificationState) {
                        diagnostic(verificationState)
                        lastVerificationState = verificationState
                    }
                    // Require both signals. A cleared editor alone can mean the UI is
                    // still processing the send; the transcript may appear on a later frame.
                    if (!draftStillPresent && (transcriptMatch || transcriptContainedTextBeforeClick)) {
                        confirmed = true
                        break
                    }
                    // If the exact draft remains, keep waiting. The caller records a pending
                    // send and will not dispatch another click while that draft is present.
                }
            } catch (_: RuntimeException) {
                // Retry against a fresh accessibility snapshot until the bounded deadline.
            } finally {
                editors.forEach { runCatching { it.recycle() } }
                root?.recycle()
            }
            if (SystemClock.uptimeMillis() < deadline) SystemClock.sleep(POLL_INTERVAL_MS)
        } while (SystemClock.uptimeMillis() < deadline)
        return confirmed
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
                candidates.values.single().let { target ->
                    val bounds = Rect()
                    runCatching { target.getBoundsInScreen(bounds) }
                    val dispatched = target.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                    diagnostic(
                        "SEND_CLICK_RESULT package=$packageName dispatched=$dispatched " +
                            "class=${target.className} id=${target.viewIdResourceName.orEmpty()} bounds=${bounds.flattenToString()}"
                    )
                    if (dispatched) FreshSendResult.CLICK_DISPATCHED else FreshSendResult.CLICK_FAILED
                }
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
        private const val POLL_INTERVAL_MS = 100L
        private const val INSERTION_CONFIRM_TIMEOUT_MS = 1_500L
        private const val SEND_CONFIRM_TIMEOUT_MS = 2_000L
        // Native ChatGPT publishes composer text and transcript updates more slowly
        // than the other supported surface. Keep the longer wait app-specific.
        private const val CHATGPT_INSERTION_CONFIRM_TIMEOUT_MS = 3_500L
        private const val CHATGPT_SEND_CONFIRM_TIMEOUT_MS = 5_000L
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
