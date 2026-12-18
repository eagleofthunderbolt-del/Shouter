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
internal fun hasConfirmedNewTranscriptSend(transcriptMatchesBeforeClick: Int, transcriptMatchesAfterClick: Int, draftStillPresent: Boolean): Boolean =
    !draftStillPresent && transcriptMatchesAfterClick > transcriptMatchesBeforeClick

/** A dispatched Send must never be clicked again after its exact draft disappears. */
internal fun shouldRetryPendingSend(draftStillPresent: Boolean): Boolean = draftStillPresent

internal fun shouldDispatchChatGptImeSend(
    exactDraftMatches: Int,
    supportsImeEnter: Boolean,
    editorFocused: Boolean
): Boolean = exactDraftMatches == 1 && supportsImeEnter && editorFocused


internal fun isExplicitSendLabel(rawLabel: String): Boolean {
    val normalized = rawLabel.lowercase()
        .replace(Regex("[^a-z0-9 ]"), " ")
        .replace(Regex("\\s+"), " ")
        .trim()
    return normalized in setOf("send", "send message", "send prompt", "submit")
}

internal fun isExplicitSendResourceId(rawId: String): Boolean =
    rawId.lowercase().substringAfterLast('/') in setOf(
        "send", "send_button", "sendbutton", "send_message",
        "send_message_button", "send_prompt", "send_prompt_button"
    )

internal class FocusedComposerTextInserter(
    private val service: AccessibilityService,
    private val diagnostic: (String) -> Unit = {}
) : ShouterOriginAwareComposerPort {
    private data class PendingSend(
        val text: String,
        val transcriptMatchCountBeforeClick: Int,
        val firstClickAtMillis: Long
    )
    private val pendingSendByOccurrence = mutableMapOf<String, PendingSend>()

    /** Exact Android accessibility window ID captured with the command snapshot. */
    @Volatile var targetWindowId: Int = -1

    /** Clear delivery state from the previous conversation before replaying into New chat. */
    fun prepareForNewConversation(packageName: String) {
        pendingSendByOccurrence.keys.filter { it.startsWith("$packageName:") }
            .forEach(pendingSendByOccurrence::remove)
        diagnostic("PENDING_SEND_RESET package=$packageName reason=NEW_CONVERSATION")
    }

    private fun pendingSendKey(packageName: String, windowId: Int, occurrenceId: String?): String =
        "$packageName:$windowId:${occurrenceId ?: "legacy"}"

    private fun trimPendingSendState() {
        if (pendingSendByOccurrence.size <= MAX_PENDING_SEND_OCCURRENCES) return
        val oldest = pendingSendByOccurrence.minByOrNull { it.value.firstClickAtMillis }?.key ?: return
        pendingSendByOccurrence.remove(oldest)
    }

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

    override fun requestTextInsertion(text: String, origin: CommandOrigin): ComposerRequestOutcome =
        requestTextInsertion(text, origin, null)

    override fun requestTextInsertion(text: String, origin: CommandOrigin, occurrenceId: String?): ComposerRequestOutcome {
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
            // Capture the transcript baseline before changing the composer or clicking Send.
            val transcriptBaselineBeforeSend = countVisibleTranscriptMatches(initialRoot, text)

            collectEditableNodes(initialRoot, origin.packageName, initialEditors)
            val pendingKey = pendingSendKey(origin.packageName, targetWindowId, occurrenceId)
            val pendingSend = pendingSendByOccurrence[pendingKey]
            if (pendingSend?.text == text) {
                if (awaitSendConfirmation(text, origin, pendingSend.transcriptMatchCountBeforeClick)) {
                    pendingSendByOccurrence.remove(pendingKey)
                    diagnostic("PENDING_SEND_CONFIRMED package=${origin.packageName}")
                    return ComposerRequestOutcome.SEND_ACTION_DISPATCHED
                }
                val draftStillPresent = initialEditors.any { composerText(it, origin.packageName) == text }
                if (!shouldRetryPendingSend(draftStillPresent)) {
                    // Send was already dispatched and the exact draft has disappeared.
                    // Transcript matching can be ambiguous when identical text already
                    // exists in the conversation, so stop retrying without claiming
                    // transcript-confirmed delivery or clicking Send a second time.
                    pendingSendByOccurrence.remove(pendingKey)
                    diagnostic(
                        "PENDING_SEND_DISPATCHED_UNVERIFIED package=${origin.packageName} " +
                            "reason=DRAFT_DISAPPEARED transcriptBaseline=${pendingSend.transcriptMatchCountBeforeClick}"
                    )
                    return ComposerRequestOutcome.SEND_ACTION_DISPATCHED
                }
                diagnostic("PENDING_SEND_WAIT package=${origin.packageName} draftStillPresent=$draftStillPresent " +
                    "ageMillis=${System.currentTimeMillis() - pendingSend.firstClickAtMillis}")
                return ComposerRequestOutcome.SEND_NOT_CONFIRMED
            }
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

            // Native ChatGPT needs a focused Compose editor before SET_TEXT is reliable.
            // Keep the browser-specific insertion paths unchanged.
            if (origin.packageName == CHATGPT_PACKAGE) {
                // Even an exact reusable draft must be focused before invoking the
                // native IME Send action.
                if (!tryChatGptAccessibilityInsertion(text, origin.packageName)) {
                    return ComposerRequestOutcome.INSERTION_FAILED
                }
            } else if (!canReuseComposerDraft(existingText, text)) {
                val args = Bundle().apply {
                    putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
                }
                if (!target.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)) {
                    return ComposerRequestOutcome.INSERTION_FAILED
                }
            }

            // Reacquire the same originating window after the UI redraw. Do not use
            // rootInActiveWindow here: it may belong to a completely different app.
            freshRoot = targetRoot(origin.packageName)
                ?: return ComposerRequestOutcome.INSERTION_FAILED
            if (freshRoot.packageName?.toString() != origin.packageName) {
                return ComposerRequestOutcome.ORIGIN_WINDOW_MISMATCH
            }
            collectEditableNodes(freshRoot, origin.packageName, freshEditors)
            // After ACTION_SET_TEXT, WebView may reorder or replace its editor nodes.
            // Re-identify our exact draft by value instead of blindly selecting the
            // current bottommost candidate, which could now be a different field.
            var matchingDrafts = freshEditors.filter { composerText(it, origin.packageName) == text }
            // Via's WebView can acknowledge ACTION_SET_TEXT before publishing the
            // value in its accessibility tree. Wait for that same draft to become
            // observable before scheduling another activation attempt. This is
            // deliberately limited to Via; Chrome and native ChatGPT keep their
            // existing insertion paths.
            if (origin.packageName == VIA_BROWSER_PACKAGE && matchingDrafts.isEmpty()) {
                for (attempt in 1..VIA_DRAFT_VERIFY_ATTEMPTS) {
                    SystemClock.sleep(VIA_DRAFT_VERIFY_INTERVAL_MS)
                    freshEditors.forEach { runCatching { it.recycle() } }
                    freshEditors.clear()
                    freshRoot?.recycle()
                    freshRoot = targetRoot(origin.packageName) ?: break
                    if (freshRoot?.packageName?.toString() != origin.packageName) break
                    collectEditableNodes(freshRoot!!, origin.packageName, freshEditors)
                    matchingDrafts = freshEditors.filter { composerText(it, origin.packageName) == text }
                    diagnostic(
                        "VIA_DRAFT_WAIT attempt=$attempt matches=${matchingDrafts.size} " +
                            "editors=${freshEditors.size}"
                    )
                    if (matchingDrafts.isNotEmpty()) break
                }
            }
            if (matchingDrafts.size != 1 && origin.packageName == CHATGPT_PACKAGE &&
                matchingDrafts.isEmpty() && tryChatGptAccessibilityInsertion(text, origin.packageName)
            ) {
                freshEditors.forEach { runCatching { it.recycle() } }
                freshEditors.clear()
                freshRoot?.recycle()
                freshRoot = targetRoot(origin.packageName)
                    ?: return ComposerRequestOutcome.COMPOSER_TEXT_NOT_CONFIRMED
                collectEditableNodes(freshRoot!!, origin.packageName, freshEditors)
            }
            val confirmedDrafts = freshEditors.filter { composerText(it, origin.packageName) == text }
            if (confirmedDrafts.size != 1) {
                diagnostic("POST_INSERT_DRAFT_MATCHES package=${origin.packageName} count=${confirmedDrafts.size} editors=${freshEditors.size}")
                return if (confirmedDrafts.size > 1) ComposerRequestOutcome.AMBIGUOUS_EDITABLE_COMPOSERS
                    else ComposerRequestOutcome.COMPOSER_TEXT_NOT_CONFIRMED
            }

            // Native ChatGPT exposes a semantic IME_SEND action on its exact
            // composer once the draft is present. Prefer that action over guessing
            // which unlabeled Compose sibling is the Send button.
            val sendResult = if (origin.packageName == CHATGPT_PACKAGE) {
                clickChatGptImeSend(confirmedDrafts.single(), confirmedDrafts.size)
            } else {
                // Browser-specific labelled Send detection remains unchanged.
                clickFreshSendControl(freshRoot, origin.packageName)
            }
            when (sendResult) {
                FreshSendResult.CLICK_DISPATCHED -> {
                    if (awaitSendConfirmation(text, origin, transcriptBaselineBeforeSend)) {
                        pendingSendByOccurrence.remove(pendingKey)
                        ComposerRequestOutcome.SEND_ACTION_DISPATCHED
                    } else {
                        pendingSendByOccurrence[pendingKey] = PendingSend(text, transcriptBaselineBeforeSend, System.currentTimeMillis())
                        trimPendingSendState()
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

    /**
     * Native ChatGPT may briefly expose a stale Compose editor after ACTION_SET_TEXT.
     * Retry only through ACTION_SET_TEXT on a freshly acquired editor. Never click or
     * request focus here: ACTION_CLICK on EditText opens the IME on Android devices.
     */
    private fun tryChatGptAccessibilityInsertion(
        text: String,
        packageName: String
    ): Boolean {
        if (packageName != CHATGPT_PACKAGE) return false
        var root: AccessibilityNodeInfo? = null
        val editors = mutableListOf<AccessibilityNodeInfo>()

        fun reacquireEditor(): AccessibilityNodeInfo? {
            editors.forEach { runCatching { it.recycle() } }
            editors.clear()
            root?.recycle()
            root = targetRoot(packageName) ?: return null
            collectEditableNodes(root!!, packageName, editors)
            return selectChatGptEditor(editors)
        }

        fun setText(editor: AccessibilityNodeInfo, stage: String): Boolean {
            val args = Bundle().apply {
                putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
            }
            val accepted = runCatching {
                editor.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
            }.getOrDefault(false)
            diagnostic("CHATGPT_SET_TEXT_NODE_STATE stage=$stage accepted=$accepted " +
                describeChatGptEditor(editor, text))
            return accepted
        }

        // Compose may report ACTION_SET_TEXT as accepted before publishing the new
        // value through AccessibilityNodeInfo. Poll fresh snapshots rather than
        // treating that optimistic return value as proof of insertion.
        fun awaitExactDraft(stage: String): Boolean {
            repeat(CHATGPT_DRAFT_VERIFY_ATTEMPTS) { attempt ->
                val editor = reacquireEditor() ?: return false
                val matches = editors.count { composerText(it, packageName) == text }
                val observed = composerText(editor, packageName)
                diagnostic("CHATGPT_DRAFT_WAIT stage=$stage attempt=${attempt + 1} " +
                    "matches=$matches textLength=${observed?.length ?: 0}")
                if (matches == 1) return true
                if (!observed.isNullOrEmpty() && observed != text) return false
                if (attempt + 1 < CHATGPT_DRAFT_VERIFY_ATTEMPTS) {
                    SystemClock.sleep(CHATGPT_DRAFT_VERIFY_INTERVAL_MS)
                }
            }
            return false
        }

        try {
            var editor = reacquireEditor()
                ?: run {
                    diagnostic("CHATGPT_ACCESSIBILITY_INSERTION_FAILED reason=NO_UNIQUE_EDITOR")
                    return false
                }
            var current = composerText(editor, packageName)
            if (!current.isNullOrEmpty() && current != text) {
                diagnostic("CHATGPT_ACCESSIBILITY_INSERTION_FAILED reason=NONMATCHING_DRAFT")
                return false
            }

            // Focus even when reusing an exact draft: ACTION_IME_ENTER on an
            // unfocused EditText can be accepted without actually submitting it.
            if (!editor.isFocused) {
                val focusAccepted = runCatching {
                    editor.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
                }.getOrDefault(false)
                diagnostic(
                    "CHATGPT_INPUT_FOCUS_REQUEST accepted=$focusAccepted " +
                        "focusedBefore=false class=${editor.className}"
                )
                editor = reacquireEditor()
                    ?: run {
                        diagnostic("CHATGPT_ACCESSIBILITY_INSERTION_FAILED reason=EDITOR_LOST_AFTER_FOCUS")
                        return false
                    }
                current = composerText(editor, packageName)
                if (!current.isNullOrEmpty() && current != text) {
                    diagnostic("CHATGPT_ACCESSIBILITY_INSERTION_FAILED reason=DRAFT_CHANGED_AFTER_FOCUS")
                    return false
                }
            }

            if (current != text) {
                if (!setText(editor, "initial")) {
                    diagnostic("CHATGPT_ACCESSIBILITY_INSERTION_FAILED reason=SET_TEXT_REJECTED")
                    return false
                }
                if (current != text && !awaitExactDraft("initial")) {
                    editor = reacquireEditor()
                        ?: run {
                            diagnostic("CHATGPT_ACCESSIBILITY_INSERTION_FAILED reason=ROOT_LOST_AFTER_INSERT")
                            return false
                        }
                    current = composerText(editor, packageName)
                    if (!current.isNullOrEmpty() && current != text) {
                        diagnostic("CHATGPT_ACCESSIBILITY_INSERTION_FAILED reason=DRAFT_CHANGED_BEFORE_RETRY")
                        return false
                    }
                    if (current != text) {
                        if (!setText(editor, "retry")) {
                            diagnostic("CHATGPT_ACCESSIBILITY_INSERTION_FAILED reason=SET_TEXT_RETRY_REJECTED")
                            return false
                        }
                        if (!awaitExactDraft("retry")) {
                            diagnostic("CHATGPT_ACCESSIBILITY_INSERTION_FAILED reason=VERIFY_TIMEOUT")
                            return false
                        }
                    }
                }
            }

            editor = reacquireEditor()
                ?: run {
                    diagnostic("CHATGPT_ACCESSIBILITY_INSERTION_FAILED reason=ROOT_LOST_AFTER_VERIFY")
                    return false
                }
            val matches = editors.count { composerText(it, packageName) == text }
            diagnostic("CHATGPT_SET_TEXT_NODE_STATE stage=fresh_verify matches=$matches " +
                describeChatGptEditor(editor, text))
            if (matches != 1) {
                if (root != null) recordChatGptInteractiveNodes(root!!)
                diagnostic("CHATGPT_ACCESSIBILITY_INSERTION_FAILED reason=VERIFY_MISMATCH matches=$matches editors=${editors.size}")
                return false
            }
            diagnostic("CHATGPT_ACCESSIBILITY_INSERTION_VERIFIED imeAction=READY")
            return true
        } catch (_: RuntimeException) {
            diagnostic("CHATGPT_ACCESSIBILITY_INSERTION_FAILED reason=ACCESSIBILITY_EXCEPTION")
            return false
        } finally {
            editors.forEach { runCatching { it.recycle() } }
            root?.recycle()
        }
    }

    /** Dispatch Send only through the IME action advertised by the verified composer. */
    private fun clickChatGptImeSend(
        editor: AccessibilityNodeInfo,
        exactDraftMatches: Int
    ): FreshSendResult {
        val supportsImeEnter = runCatching {
            editor.actionList.any {
                it.id == AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id
            }
        }.getOrDefault(false)
        val editorFocused = runCatching { editor.isFocused }.getOrDefault(false)
        if (!shouldDispatchChatGptImeSend(exactDraftMatches, supportsImeEnter, editorFocused)) {
            diagnostic(
                "CHATGPT_IME_SEND_SKIPPED exactDraftMatches=$exactDraftMatches " +
                    "supportsImeEnter=$supportsImeEnter editorFocused=$editorFocused"
            )
            return FreshSendResult.NOT_FOUND
        }
        val accepted = runCatching {
            editor.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)
        }.getOrDefault(false)
        diagnostic("CHATGPT_IME_SEND_ACTION accepted=$accepted exactDraftMatches=$exactDraftMatches")
        if (accepted) {
            hideChatGptKeyboardIfVisible()
            return FreshSendResult.CLICK_DISPATCHED
        }
        return FreshSendResult.CLICK_FAILED
    }

    /** Hide the keyboard only when Android exposes an actual input-method window. */
    private fun hideChatGptKeyboardIfVisible() {
        val imeVisible = runCatching {
            service.windows.any { window ->
                try {
                    window.type == android.view.accessibility.AccessibilityWindowInfo.TYPE_INPUT_METHOD
                } finally {
                    window.recycle()
                }
            }
        }.getOrDefault(false)
        if (!imeVisible) {
            diagnostic("CHATGPT_IME_HIDE_SKIPPED reason=NO_INPUT_METHOD_WINDOW")
            return
        }
        val hidden = runCatching {
            service.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK)
        }.getOrDefault(false)
        diagnostic("CHATGPT_IME_HIDE_ACTION visible=true accepted=$hidden")
    }

    /**
     * Via publishes its post-send transcript update asynchronously. Poll the same
     * originating window briefly after the single Send click; never click again
     * during verification. Other apps retain their existing one-snapshot behavior.
     */
    private fun awaitSendConfirmation(
        text: String,
        origin: CommandOrigin,
        transcriptMatchCountBeforeClick: Int
    ): Boolean {
        val attempts = if (origin.packageName == VIA_BROWSER_PACKAGE) VIA_SEND_VERIFY_ATTEMPTS else 1
        repeat(attempts) { attempt ->
            if (isSendConfirmedAfterClick(text, origin, transcriptMatchCountBeforeClick)) return true
            if (attempt + 1 < attempts) SystemClock.sleep(VIA_SEND_VERIFY_INTERVAL_MS)
        }
        return false
    }

    private fun isSendConfirmedAfterClick(
        text: String,
        origin: CommandOrigin,
        transcriptMatchCountBeforeClick: Int
    ): Boolean {
        var root: AccessibilityNodeInfo? = null
        val editors = mutableListOf<AccessibilityNodeInfo>()
        return try {
            val activeRoot = targetRoot(origin.packageName) ?: return false
            root = activeRoot
            if (activeRoot.packageName?.toString() != origin.packageName) return false
            collectEditableNodes(activeRoot, origin.packageName, editors)
            // The Send click has already been dispatched. Both clients may clear
            // the composer before exposing the new transcript row, and their
            // accessibility trees often combine transcript text with action labels.
            // Treat disappearance of this exact draft from every editable surface
            // in the same originating window as send confirmation. Never click Send
            // again while a pending draft remains, to avoid duplicate submissions.
            val draftStillPresent = editors.any {
                composerText(it, origin.packageName) == text
            }
            val transcriptMatches = countVisibleTranscriptMatches(activeRoot, text)
            diagnostic(
                "SEND_VERIFICATION package=${origin.packageName} draftStillPresent=$draftStillPresent " +
                    "transcriptMatches=$transcriptMatches baseline=$transcriptMatchCountBeforeClick " +
                    "editors=${editors.size}"
            )
            // A disappearing draft alone is not delivery. Require the exact message
            // to appear in the transcript, and require it not to have existed there
            // before this send attempt.
            hasConfirmedNewTranscriptSend(transcriptMatchCountBeforeClick, transcriptMatches, draftStillPresent)
        } catch (_: RuntimeException) {
            false
        } finally {
            editors.forEach { runCatching { it.recycle() } }
            root?.recycle()
        }
    }

    /** Counts exact visible transcript occurrences outside editable fields. */
    private fun countVisibleTranscriptMatches(root: AccessibilityNodeInfo, text: String): Int {
        var visited = 0
        var matches = 0
        fun walk(node: AccessibilityNodeInfo) {
            if (++visited > MAX_NODES) return
            try {
                if (node.isVisibleToUser && !node.isEditable &&
                    (node.text?.toString()?.trim() == text || node.contentDescription?.toString()?.trim() == text)
                ) matches++
                for (index in 0 until node.childCount) {
                    if (visited >= MAX_NODES) break
                    val child = try { node.getChild(index) } catch (_: RuntimeException) { null } ?: continue
                    try { walk(child) } finally { child.recycle() }
                }
            } catch (_: RuntimeException) {
                // Ignore stale nodes and continue scanning the available tree.
            }
        }
        walk(root)
        return matches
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
        if (packageName == CHROME_PACKAGE || packageName == VIA_BROWSER_PACKAGE) {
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
        CHROME_PACKAGE -> selectChromeWebComposer(editors, root)
        VIA_BROWSER_PACKAGE -> selectViaWebComposer(editors, root)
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
            .filter { isSupportedBrowserPageNode(it, root, CHROME_PACKAGE) }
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

    private fun selectViaWebComposer(
        editors: List<AccessibilityNodeInfo>,
        root: AccessibilityNodeInfo
    ): AccessibilityNodeInfo? = editors.asSequence()
        .filter { isSupportedBrowserPageNode(it, root, VIA_BROWSER_PACKAGE) }
        .mapNotNull { editor ->
            val bounds = Rect()
            if (runCatching { editor.getBoundsInScreen(bounds) }.isSuccess && !bounds.isEmpty) {
                Triple(editor, bounds.bottom, bounds.centerY())
            } else null
        }
        .maxWithOrNull(compareBy<Triple<AccessibilityNodeInfo, Int, Int>> { it.second }.thenBy { it.third })
        ?.first

    private fun isSupportedBrowserPageNode(
        node: AccessibilityNodeInfo,
        root: AccessibilityNodeInfo,
        packageName: String
    ): Boolean = when (packageName) {
        CHROME_PACKAGE -> isChromePageNode(node, root)
        VIA_BROWSER_PACKAGE -> isViaBrowserPageNode(node)
        else -> false
    }

    private fun isViaBrowserPageNode(node: AccessibilityNodeInfo): Boolean {
        var current: AccessibilityNodeInfo? = AccessibilityNodeInfo.obtain(node)
        var depth = 0
        return try {
            while (current != null && depth <= MAX_ANCESTOR_DEPTH + 4) {
                val active = current
                val id = runCatching { active.viewIdResourceName.orEmpty().lowercase() }.getOrDefault("")
                if (VIA_BROWSER_CHROME_ID_TOKENS.any(id::contains)) return false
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
                    isSupportedBrowserPageNode(node, freshRoot, packageName)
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
            val candidateSummary = candidates.values.take(MAX_DIAGNOSTIC_CANDIDATES).joinToString(";") { candidate ->
                val bounds = Rect()
                runCatching { candidate.getBoundsInScreen(bounds) }
                val label = listOfNotNull(
                    runCatching { candidate.text?.toString() }.getOrNull(),
                    runCatching { candidate.contentDescription?.toString() }.getOrNull()
                ).joinToString("/").take(80)
                val id = runCatching { candidate.viewIdResourceName.orEmpty() }.getOrDefault("")
                val clazz = runCatching { candidate.className?.toString().orEmpty() }.getOrDefault("")
                "class=$clazz,id=$id,label=$label,bounds=${bounds.flattenToString()}"
            }
            diagnostic("SEND_CONTROL_CANDIDATES package=$packageName count=${candidates.size} [$candidateSummary]")
            if (packageName == CHATGPT_PACKAGE && candidates.isEmpty()) {
                recordChatGptInteractiveNodes(freshRoot)
            }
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

    /** Metadata-only snapshot of the native composer; never logs the draft itself. */
    private fun describeChatGptEditor(editor: AccessibilityNodeInfo, expectedText: String): String {
        val value = runCatching { editor.text?.toString().orEmpty() }.getOrDefault("")
        val actions = runCatching {
            editor.actionList.joinToString(",") { action ->
                "${action.id}:${action.label?.toString()?.take(24).orEmpty()}"
            }.take(240)
        }.getOrDefault("unavailable")
        val bounds = Rect()
        runCatching { editor.getBoundsInScreen(bounds) }
        return "class=${editor.className},id=${editor.viewIdResourceName.orEmpty()}," +
            "textLength=${value.length},textEqualsExpected=${value == expectedText}," +
            "textHash=${value.hashCode()},inputType=${editor.inputType}," +
            "focused=${editor.isFocused},focusable=${editor.isFocusable}," +
            "clickable=${editor.isClickable},selected=${editor.isSelected}," +
            "actions=[$actions],bounds=${bounds.flattenToString()}"
    }

    /**
     * Native ChatGPT can expose its Send affordance as an unlabeled Compose node.
     * Record only interactive-node metadata so the next device report can identify
     * a semantic action without resorting to blind coordinate taps.
     */
    private fun recordChatGptInteractiveNodes(root: AccessibilityNodeInfo) {
        val nodes = mutableListOf<String>()
        var visited = 0
        fun walk(node: AccessibilityNodeInfo) {
            if (++visited > MAX_NODES) return
            try {
                val clazz = node.className?.toString().orEmpty()
                val actions = runCatching { node.actionList }.getOrDefault(emptyList())
                val hasImeEnter = actions.any {
                    it.id == AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id
                }
                if (node.packageName?.toString() == CHATGPT_PACKAGE &&
                    node.isVisibleToUser && (node.isClickable || clazz.contains("Button", true) || hasImeEnter)
                ) {
                    val bounds = Rect()
                    runCatching { node.getBoundsInScreen(bounds) }
                    val id = runCatching { node.viewIdResourceName.orEmpty() }.getOrDefault("")
                    val textLength = runCatching { node.text?.length ?: 0 }.getOrDefault(-1)
                    val descriptionLength = runCatching { node.contentDescription?.length ?: 0 }.getOrDefault(-1)
                    val actionIds = actions.joinToString(",") { action ->
                        "${action.id}:${action.label?.toString()?.take(20).orEmpty()}"
                    }.take(120)
                    nodes += "class=$clazz,id=$id,clickable=${node.isClickable},enabled=${node.isEnabled}," +
                        "focusable=${node.isFocusable},textLength=$textLength,descLength=$descriptionLength," +
                        "imeEnter=$hasImeEnter,actions=[$actionIds],bounds=${bounds.flattenToString()}"
                }
                for (index in 0 until node.childCount) {
                    if (visited >= MAX_NODES) break
                    val child = try { node.getChild(index) } catch (_: RuntimeException) { null } ?: continue
                    try { walk(child) } finally { child.recycle() }
                }
            } catch (_: RuntimeException) {
                // Ignore stale nodes while the native screen is changing.
            }
        }
        walk(root)
        diagnostic("CHATGPT_INTERACTIVE_NODES visited=$visited count=${nodes.size} " +
            nodes.take(MAX_DIAGNOSTIC_CANDIDATES).joinToString(";"))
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
        // Compose and WebView expose the same Send action in different ways:
        // some provide a spoken label, others expose only a resource identifier.
        // Normalize whitespace/punctuation and accept a clear Send-prefixed label,
        // but never infer Send from position or from an unlabeled generic button.
        val labels = listOfNotNull(
            runCatching { node.text?.toString() }.getOrNull(),
            runCatching { node.contentDescription?.toString() }.getOrNull()
        ).map { raw ->
            raw.lowercase()
                .replace(Regex("[^a-z0-9 ]"), " ")
                .replace(Regex("\\s+"), " ")
                .trim()
        }
        val explicitLabel = labels.any(::isExplicitSendLabel)
        val resourceId = runCatching {
            node.viewIdResourceName.orEmpty().lowercase()
        }.getOrDefault("")
        val explicitResourceId = isExplicitSendResourceId(resourceId.substringAfterLast('/'))
        return explicitLabel || explicitResourceId
    }

    override fun requestTextInsertion(text: String): ComposerRequestOutcome =
        ComposerRequestOutcome.REJECTED

    private enum class FreshSendResult {
        CLICK_DISPATCHED, CLICK_FAILED, AMBIGUOUS, NOT_FOUND
    }

    companion object {
        private const val MAX_PENDING_SEND_OCCURRENCES = 64
        private const val CHATGPT_DRAFT_VERIFY_ATTEMPTS = 24
        private const val CHATGPT_DRAFT_VERIFY_INTERVAL_MS = 150L
        private const val VIA_DRAFT_VERIFY_ATTEMPTS = 10
        private const val VIA_DRAFT_VERIFY_INTERVAL_MS = 100L
        private const val VIA_SEND_VERIFY_ATTEMPTS = 12
        private const val VIA_SEND_VERIFY_INTERVAL_MS = 125L
        private const val MAX_NODES = 3000
        private const val MAX_DIAGNOSTIC_CANDIDATES = 12
        private const val MAX_ANCESTOR_DEPTH = 4
        private const val CHATGPT_PACKAGE = "com.openai.chatgpt"
        private const val CHROME_PACKAGE = "com.android.chrome"
        private const val VIA_BROWSER_PACKAGE = "mark.via.gp"
        private val VIA_BROWSER_CHROME_ID_TOKENS = setOf(
            "address", "url", "search", "toolbar", "navigation", "menu", "tab",
            "home", "back", "forward"
        )
        private val CHROME_BROWSER_CHROME_IDS = setOf(
            "url_bar", "location_bar", "toolbar", "top_controls",
            "tab_switcher", "search_box_text", "menu_button"
        )
    }
}
