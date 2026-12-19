package org.hei.shouter.platform

import android.accessibilityservice.AccessibilityService
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import org.hei.shouter.core.*

/** Text-only command ingress with origin-scoped composer send and Android notification effects. */
class ChatGptDiagnosticAccessibilityService : AccessibilityService() {
    private lateinit var preferences: ShouterRuntimePreferences
    private var autoFollowController: AutoFollowController? = null
    private val screenInspectionHandler = Handler(Looper.getMainLooper())
    private var screenInspectionRunnable: Runnable? = null
    // Fingerprint the complete visible snapshot, not a short text fragment. A newly
    // appended command changes this fingerprint even when its command text is identical.
    private val lastCommandSnapshotDigestByWindow = mutableMapOf<String, String>()
    private val pendingCommandIdentityByWindow = mutableMapOf<String, String>()
    private val pendingCommandRunnables = mutableMapOf<String, Runnable>()
    private val pendingCommandEnvelopes = mutableMapOf<String, CommandEnvelope>()
    private val lastActivationEnvelopeByPackage = mutableMapOf<String, CommandEnvelope>()
    private val contextRecoveryInProgress = mutableSetOf<String>()
    /** Retry counts belong to the execution ID, so a delayed retry never becomes a new recognition. */
    private val activationRetryCountByExecutionId = mutableMapOf<String, Int>()
    private var pendingCommandGeneration = 0L
    private val contextWindowRecovery by lazy { ContextWindowFullRecovery(this) }
    private val conversationRecorder by lazy { ConversationHistoryRecorder(this) }
    private val parser by lazy { ShouterCommandParser(listOf(
        CommandDefinition("Shouter-ImDeactivating", ShouterAction.INSERT_ACTIVATION_TEXT),
        CommandDefinition("Shouter-NotifyOwner", ShouterAction.NOTIFY_OWNER),
        CommandDefinition("Shouter-NotifyButContinue", ShouterAction.NOTIFY_BUT_CONTINUE)
    )) }
    private val commandBridge by lazy { ChatGptCommandEventBridge(
        parser, DiagnosticObservationGate.ALLOWED_PACKAGES,
        AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED,
        0, // Posted-message updates may be reported as subtree or other content changes.
        AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED
    ) }
    private val composerInserter by lazy { FocusedComposerTextInserter(this, diagnostic = { detail ->
        // The inserter includes the originating package in its metadata. Preserve it
        // in the archive instead of labelling every composer diagnostic "unknown".
        val targetPackage = Regex("""package=([^\s]+)""")
            .find(detail)?.groupValues?.getOrNull(1)
        DiagnosticObserverStatus.recordObservation(
            targetPackage,
            AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED,
            0,
            System.currentTimeMillis(),
            detail,
            textSource = "COMPOSER_TARGET_METADATA",
            bypassDelay = true
        )
    }) }
    private val effectCoordinator by lazy { ShouterEffectCoordinator(
        parser,
        object : ShouterMasterPort {
            override fun isEnabled() = preferences.masterEnabled()
            override fun disable() = runCatching { preferences.setMasterEnabled(false); true }.getOrDefault(false)
        },
        AndroidShouterNotificationPort(this),
        composerInserter,
        activationText = { preferences.activationText() }
    ) }

    override fun onServiceConnected() {
        super.onServiceConnected()
        try {
            preferences = ShouterRuntimePreferences(this)
            FailureDiagnosticArchive.configure(this)
            autoFollowController = AutoFollowController(this) {
                preferences.masterEnabled() && preferences.autoFollowConfigured() && preferences.autoFollowEnabled()
            }
            DiagnosticObserverStatus.configureObservationSettings(preferences.observationCap(), preferences.diagnosticDelayMillis())
            DiagnosticObserverStatus.serviceConnected = true
            startPeriodicScreenInspection()
        } catch (_: RuntimeException) { DiagnosticObserverStatus.serviceConnected = false }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (!::preferences.isInitialized || event == null) {
            DiagnosticObserverStatus.recordIgnored(); return
        }
        if (!preferences.masterEnabled()) {
            autoFollowController?.cancel()
            cancelPendingCommands("MASTER_OFF")
            DiagnosticObserverStatus.recordIgnored()
            return
        }
        val packageName: String?
        val eventType: Int
        val contentChangeTypes: Int
        try {
            packageName = event.packageName?.toString()
            eventType = event.eventType
            contentChangeTypes = event.contentChangeTypes
        } catch (_: RuntimeException) { DiagnosticObserverStatus.recordIgnored(); return }

        if (!DiagnosticObservationGate.accepts(true, packageName)) {
            DiagnosticObserverStatus.recordIgnored()
            return
        }
        autoFollowController?.onAccessibilityEvent(packageName)
        // A window-state event can expose a previously hidden origin window. Retry all
        // pending commands against their saved window IDs; focus is not required.
        if (eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
            screenInspectionHandler.postDelayed(
                { resumePendingCommandForActiveWindow() },
                WINDOW_FOCUS_SETTLE_DELAY_MS
            )
            return
        }
        if (!DiagnosticEventTextReader.acceptsEvent(eventType, contentChangeTypes)) {
            DiagnosticObserverStatus.recordIgnored()
            return
        }
        DiagnosticObserverStatus.recordMatchingEvent(packageName)
        val observedAt = System.currentTimeMillis()
        recordAccessibilityText(event, packageName, observedAt)
        // Context-full recovery is deliberately not attempted on partial accessibility
        // events. A command must be injected first; the complete periodic snapshot then
        // detects the resulting context warning and performs New chat + replay.
        val result = try {
            recognizeChangedNode(event, packageName, eventType, contentChangeTypes, observedAt)
        } catch (_: RuntimeException) { DiagnosticObserverStatus.recordIgnored(); return }
        if (result is CommandParseResult.Recognized) DiagnosticObserverStatus.recordRecognizedCommand(result.action)
    }

    private fun startPeriodicScreenInspection() {
        stopPeriodicScreenInspection()
        val task = object : Runnable {
            override fun run() {
                if (::preferences.isInitialized && preferences.masterEnabled()) {
                    inspectCurrentScreenForCommands()
                } else if (::preferences.isInitialized) {
                    cancelPendingCommands("MASTER_OFF")
                }
                if (::preferences.isInitialized) {
                    val interval = 1000L / preferences.accessibilityEventsPerSecond().coerceIn(1, 30)
                    screenInspectionHandler.postDelayed(this, interval)
                }
            }
        }
        screenInspectionRunnable = task
        screenInspectionHandler.post(task)
    }

    private fun stopPeriodicScreenInspection() {
        screenInspectionRunnable?.let(screenInspectionHandler::removeCallbacks)
        screenInspectionRunnable = null
        cancelPendingCommands()
    }

    private fun cancelPendingCommands(reason: String? = null) {
        if (reason == "MASTER_OFF") {
            // Invalidate callbacks already posted for context recovery as well as
            // pending command sends. Turning Master back on must not revive stale work.
            pendingCommandGeneration++
            lastActivationEnvelopeByPackage.clear()
            activationRetryCountByExecutionId.clear()
        }
        if (reason != null) {
            pendingCommandEnvelopes.values.forEach { envelope ->
                val command = envelope.command as? CommandParseResult.Recognized
                DiagnosticObserverStatus.recordCommandExecution(
                    envelope.executionId, envelope.origin.packageName,
                    command?.commandToken.orEmpty(), envelope.eventType,
                    envelope.observedAtMillis, "CANCELLED: $reason",
                    windowId = envelope.windowId
                )
                DiagnosticObserverStatus.recordObservation(
                    envelope.origin.packageName, envelope.eventType, 0, System.currentTimeMillis(),
                    "PENDING_COMMAND_CANCELLED: $reason",
                    textSource = "DELAYED_COMMAND"
                )
            }
        }
        pendingCommandRunnables.values.forEach(screenInspectionHandler::removeCallbacks)
        pendingCommandRunnables.clear()
        pendingCommandIdentityByWindow.clear()
        pendingCommandEnvelopes.clear()
    }

    /**
     * Legacy wake-up hook. Pending commands are now dispatched directly against their
     * originating AccessibilityWindowInfo, so they do not wait for focus to return.
     */
    private fun resumePendingCommandForActiveWindow() {
        if (!preferences.masterEnabled()) {
            cancelPendingCommands("MASTER_OFF")
            return
        }
        pendingCommandEnvelopes.keys.toList().forEach { key ->
            if (!pendingCommandRunnables.containsKey(key)) {
                schedulePendingCommand(key, COMMAND_EXECUTION_DELAY_MS)
            }
        }
    }

    private fun resumePendingCommandForActiveWindow(packageName: String?, windowId: Int) {
        if (packageName.isNullOrBlank() || !preferences.masterEnabled()) return
        val key = "$packageName:$windowId"
        if (pendingCommandEnvelopes.containsKey(key) && !pendingCommandRunnables.containsKey(key)) {
            schedulePendingCommand(key, COMMAND_EXECUTION_DELAY_MS)
        }
    }

    private fun schedulePendingCommand(key: String, delayMillis: Long) {
        val envelope = pendingCommandEnvelopes[key] ?: return
        if (!preferences.masterEnabled()) {
            cancelPendingCommands("MASTER_OFF")
            return
        }
        if (pendingCommandRunnables.containsKey(key)) return
        val task = Runnable {
            if (pendingCommandEnvelopes[key] == envelope) {
                pendingCommandRunnables.remove(key)
                if (!preferences.masterEnabled()) {
                    cancelPendingCommands("MASTER_OFF")
                    return@Runnable
                }
                // Target the exact originating accessibility window, even when it is
                // not the active window. Android exposes roots for visible windows through
                // AccessibilityService.windows; the inserter performs all edits against
                // that window ID and never redirects to the foreground app.
                val expectedWindowId = key.substringAfterLast(':').toIntOrNull() ?: -1
                val commandIdentity = pendingCommandIdentityByWindow.remove(key)
                    ?: pendingCommandIdentity(envelope)
                pendingCommandEnvelopes.remove(key)
                if (preferences.masterEnabled()) {
                    val recognizedCommand = envelope.command as? CommandParseResult.Recognized
                    DiagnosticObserverStatus.recordCommandExecution(
                        envelope.executionId, envelope.origin.packageName,
                        recognizedCommand?.commandToken.orEmpty(), envelope.eventType,
                        envelope.observedAtMillis, "EXECUTING",
                        windowId = envelope.windowId
                    )
                    composerInserter.targetWindowId = expectedWindowId
                    val outcome = try {
                        executeIfNeeded(envelope)
                    } finally {
                        composerInserter.targetWindowId = -1
                    }
                    DiagnosticObserverStatus.recordCommandExecution(
                        envelope.executionId, envelope.origin.packageName,
                        recognizedCommand?.commandToken.orEmpty(), envelope.eventType,
                        envelope.observedAtMillis, "RESULT: " + outcome.trim().removePrefix("; "),
                        windowId = envelope.windowId
                    )
                    if ((envelope.command as? CommandParseResult.Recognized)?.action == ShouterAction.INSERT_ACTIVATION_TEXT ||
                        (envelope.command as? CommandParseResult.Recognized)?.action == ShouterAction.NOTIFY_BUT_CONTINUE) {
                        lastActivationEnvelopeByPackage[envelope.origin.packageName] = envelope
                    }
                    val isActivationCommand =
                        (envelope.command as? CommandParseResult.Recognized)?.action == ShouterAction.INSERT_ACTIVATION_TEXT
                    if (isActivationCommand && outcome.contains("ROOT_UNAVAILABLE")) {
                        // The app may be temporarily absent from Android's exposed
                        // accessibility windows. Keep the command bound to its original
                        // window and retry slowly; never fall back to the active app.
                        pendingCommandIdentityByWindow[key] = commandIdentity
                        pendingCommandEnvelopes[key] = envelope
                        DiagnosticObserverStatus.recordCommandExecution(
                            envelope.executionId, envelope.origin.packageName,
                            recognizedCommand?.commandToken.orEmpty(), envelope.eventType,
                            envelope.observedAtMillis, "RETRYING: ORIGIN_WINDOW_NOT_EXPOSED",
                            windowId = envelope.windowId
                        )
                        DiagnosticObserverStatus.recordObservation(
                            envelope.origin.packageName, envelope.eventType, 0, System.currentTimeMillis(),
                            "ORIGIN_WINDOW_NOT_EXPOSED: RETRYING_SAME_WINDOW",
                            textSource = "DELAYED_COMMAND"
                        )
                        schedulePendingCommand(key, ORIGIN_WINDOW_RETRY_DELAY_MS)
                        return@Runnable
                    }
                    // Retry only when insertion itself was not confirmed. SEND_NOT_CONFIRMED
                    // means the Send click was already dispatched; the inserter owns
                    // pending-send verification and must never be driven through another
                    // activation retry.
                    val activationNeedsRetry = isActivationCommand &&
                        shouldRetryChatGptActivation(outcome)
                    val retryCount = activationRetryCountByExecutionId[envelope.executionId] ?: 0
                    if (activationNeedsRetry && retryCount < MAX_CHATGPT_ACTIVATION_RETRIES &&
                        envelope.origin == CommandOrigin.CHATGPT_ANDROID && preferences.masterEnabled()) {
                        val nextRetry = retryCount + 1
                        activationRetryCountByExecutionId[envelope.executionId] = nextRetry
                        pendingCommandIdentityByWindow[key] = commandIdentity
                        pendingCommandEnvelopes[key] = envelope
                        DiagnosticObserverStatus.recordCommandExecution(
                            envelope.executionId, envelope.origin.packageName,
                            recognizedCommand?.commandToken.orEmpty(), envelope.eventType,
                            envelope.observedAtMillis, "RETRYING: SAME_EXECUTION attempt=$nextRetry/$MAX_CHATGPT_ACTIVATION_RETRIES",
                            windowId = envelope.windowId
                        )
                        DiagnosticObserverStatus.recordObservation(
                            envelope.origin.packageName, envelope.eventType, 0, System.currentTimeMillis(),
                            "ACTIVATION_RETRY_SCHEDULED: SAME_EXECUTION attempt=$nextRetry",
                            textSource = "DELAYED_COMMAND"
                        )
                        schedulePendingCommand(key, CHATGPT_ACTIVATION_RETRY_DELAY_MS)
                        return@Runnable
                    }
                    if (!activationNeedsRetry || retryCount >= MAX_CHATGPT_ACTIVATION_RETRIES ||
                        outcome.contains("SEND_ACTION_DISPATCHED") || outcome.contains("COMPOSER_INSERTION_AND_SEND: SENT")) {
                        // A final result consumes this occurrence. A retryable outcome stays
                        // pending under the original identity and execution ID.
                        lastCommandSnapshotDigestByWindow[key] = commandIdentity
                        activationRetryCountByExecutionId.remove(envelope.executionId)
                    }
                    DiagnosticObserverStatus.recordObservation(
                        envelope.origin.packageName, envelope.eventType, 0, System.currentTimeMillis(),
                        "DELAYED_COMMAND_EXECUTION: " + outcome,
                        textSource = if (delayMillis == CONTEXT_RECOVERY_SETTLE_DELAY_MS) "AFTER_CONTEXT_RECOVERY" else "DELAYED_COMMAND"
                    )
                    if (!preferences.masterEnabled()) cancelPendingCommands("MASTER_OFF")
                }
            }
        }
        pendingCommandRunnables[key] = task
        screenInspectionHandler.postDelayed(task, delayMillis)
    }

    /**
     * Run recovery only after the first activation injection has had time to execute.
     * On a successful New chat click, replay the same activation command in the new
     * conversation. Recovery is scoped to the originating app and cannot redirect Chrome
     * commands into the native app.
     */
    private fun scheduleContextRecoveryAfterInjection(
        packageName: String?,
        observedWindowId: Int,
        snapshot: String
    ) {
        val targetPackage = packageName ?: return
        if (!contextRecoveryInProgress.add(targetPackage)) return
        val scheduledGeneration = pendingCommandGeneration
        screenInspectionHandler.postDelayed({
            try {
                if (!preferences.masterEnabled() || scheduledGeneration != pendingCommandGeneration) {
                    DiagnosticObserverStatus.recordObservation(
                        targetPackage, AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED, 0,
                        System.currentTimeMillis(),
                        "CONTEXT_RECOVERY_CANCELLED: MASTER_OFF_OR_STALE_SESSION",
                        textSource = "POST_INJECTION_RECOVERY"
                    )
                    return@postDelayed
                }
                val envelope = lastActivationEnvelopeByPackage[targetPackage] ?: return@postDelayed
                val recoveryRoot = try { rootInActiveWindow } catch (_: RuntimeException) { null }
                val activePackage = try { recoveryRoot?.packageName?.toString() } catch (_: RuntimeException) { null }
                val windowId = try { recoveryRoot?.windowId } catch (_: RuntimeException) { null } ?: observedWindowId
                recoveryRoot?.let(::releaseSourceNode)
                if (activePackage != targetPackage) {
                    DiagnosticObserverStatus.recordObservation(
                        targetPackage, AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED, 0,
                        System.currentTimeMillis(),
                        "CONTEXT_RECOVERY_HELD: ORIGIN_APP_NOT_ACTIVE",
                        observedText = snapshot,
                        textSource = "POST_INJECTION_RECOVERY"
                    )
                    return@postDelayed
                }
                val outcome = contextWindowRecovery.inspectAndRecover(targetPackage, windowId)
                if (outcome == ContextWindowFullRecovery.Outcome.NEW_CHAT_CLICKED) {
                    lastCommandSnapshotDigestByWindow.clear()
                    conversationRecorder.startNewConversation(targetPackage, System.currentTimeMillis())
                    val replayKey = "$targetPackage:$windowId"
                    // Replay only the activation request. In particular, do not repeat
                    // NotifyButContinue's notification when starting the fresh conversation.
                    val replay = envelope.copy(
                        command = CommandParseResult.Recognized(
                            action = ShouterAction.INSERT_ACTIVATION_TEXT,
                            commandToken = "Shouter-ImDeactivating",
                            responseText = "",
                            payload = null
                        ),
                        observedAtMillis = System.currentTimeMillis(),
                        occurrenceId = "context-replay:${targetPackage}:${windowId}:${System.currentTimeMillis()}",
                        // Context recovery is another attempt in the same command lifecycle.
                        executionId = envelope.executionId,
                        windowId = windowId
                    )
                    DiagnosticObserverStatus.recordCommandExecution(
                        replay.executionId, targetPackage, "Shouter-ImDeactivating",
                        replay.eventType, replay.observedAtMillis, "CONTEXT_RECOVERY_REPLAY_SCHEDULED",
                        windowId = replay.windowId
                    )
                    pendingCommandIdentityByWindow[replayKey] = requireNotNull(replay.occurrenceId)
                    pendingCommandEnvelopes[replayKey] = replay
                    schedulePendingCommand(replayKey, CONTEXT_RECOVERY_SETTLE_DELAY_MS)
                }
                DiagnosticObserverStatus.recordObservation(
                    targetPackage, AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED, 0,
                    System.currentTimeMillis(),
                    "POST_INJECTION_CONTEXT_RECOVERY: $outcome" +
                        if (outcome == ContextWindowFullRecovery.Outcome.NEW_CHAT_CLICKED) "; ACTIVATION_REPLAY_SCHEDULED" else "",
                    observedText = snapshot,
                    textSource = "POST_INJECTION_RECOVERY"
                )
            } finally {
                contextRecoveryInProgress.remove(targetPackage)
            }
        }, POST_INJECTION_CONTEXT_CHECK_DELAY_MS)
    }

    private fun pendingCommandIdentity(envelope: CommandEnvelope): String {
        val command = envelope.command as? CommandParseResult.Recognized
        return commandSnapshotDigest(command?.commandToken.orEmpty() + "\u0000" + (command?.payload ?: "") + "\u0000" + envelope.observedAtMillis)
    }

    /**
     * Re-reads the currently visible accessibility tree on a timer. This is independent
     * of Android's change-event delivery, so a command that remains visible is retried.
     * Bounds prevent a large or pathological UI tree from monopolizing the service.
     */
    private fun inspectCurrentScreenForCommands() {
        // rootInActiveWindow alone can omit an app whose content is exposed in a
        // non-active accessibility window (for example during IME/window transitions).
        // Inspect every eligible visible app window and de-duplicate by window ID.
        val roots = linkedMapOf<Int, AccessibilityNodeInfo>()
        try {
            val active = try { rootInActiveWindow } catch (_: RuntimeException) { null }
            if (active != null) {
                val id = runCatching { active.windowId }.getOrDefault(-1)
                if (id >= 0) roots[id] = active else releaseSourceNode(active)
            }
            try {
                windows.forEach { window ->
                    try {
                        val root = window.root ?: return@forEach
                        val id = runCatching { root.windowId }.getOrDefault(-1)
                        if (id >= 0 && !roots.containsKey(id)) roots[id] = root
                        else releaseSourceNode(root)
                    } catch (_: RuntimeException) {
                        // A window can disappear while Android is returning its root.
                    } finally {
                        runCatching { window.recycle() }
                    }
                }
            } catch (_: RuntimeException) {
                // Fall back to the active root already collected above.
            }
            if (roots.isEmpty()) return
            DiagnosticObserverStatus.recordObservation(
                null, AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED, 0,
                System.currentTimeMillis(),
                "WINDOW_SCAN: roots=${roots.size} packages=${roots.values.mapNotNull { runCatching { it.packageName?.toString() }.getOrNull() }.distinct().joinToString(",")}",
                textSource = "WINDOW_SCAN"
            )
            roots.values.forEach { root ->
                inspectWindowRootForCommands(root)
            }
        } finally {
            roots.values.forEach { root -> runCatching { releaseSourceNode(root) } }
        }
    }

    private fun inspectWindowRootForCommands(root: AccessibilityNodeInfo) {
        val packageName = try { root.packageName?.toString() } catch (_: RuntimeException) { null }
        val windowId = try { root.windowId } catch (_: RuntimeException) { -1 }
        resumePendingCommandForActiveWindow(packageName, windowId)
        if (!DiagnosticObservationGate.accepts(true, packageName)) return
        val text = StringBuilder()
        var visited = 0
        fun collect(node: AccessibilityNodeInfo) {
            if (visited >= MAX_SCREEN_NODES || text.length >= ChatGptCommandEventBridge.DEFAULT_MAX_TEXT_CHARACTERS) return
            visited++
            try {
                // Editable composer text is not part of the conversation occurrence.
                // Excluding it keeps typing or draft clearing from changing the command
                // fingerprint and accidentally re-running an older visible command.
                if (!node.isEditable) {
                    node.text?.toString()?.takeIf { it.isNotBlank() }?.let {
                        if (text.isNotEmpty()) text.append('\n')
                        val remaining = ChatGptCommandEventBridge.DEFAULT_MAX_TEXT_CHARACTERS - text.length
                        text.append(it.take(remaining.coerceAtLeast(0)))
                    }
                    if (text.length < ChatGptCommandEventBridge.DEFAULT_MAX_TEXT_CHARACTERS) {
                        node.contentDescription?.toString()?.takeIf { it.isNotBlank() }?.let {
                            if (text.isNotEmpty()) text.append('\n')
                            val remaining = ChatGptCommandEventBridge.DEFAULT_MAX_TEXT_CHARACTERS - text.length
                            text.append(it.take(remaining.coerceAtLeast(0)))
                        }
                    }
                }
                for (index in 0 until node.childCount) {
                    if (visited >= MAX_SCREEN_NODES || text.length >= ChatGptCommandEventBridge.DEFAULT_MAX_TEXT_CHARACTERS) break
                    val child = try { node.getChild(index) } catch (_: RuntimeException) { null } ?: continue
                    try { collect(child) } finally { releaseSourceNode(child) }
                }
            } catch (_: RuntimeException) {
                // A node can become stale while the active UI changes.
            }
        }
        collect(root)
        if (text.isEmpty()) return
        val snapshot = text.toString()
        if (snapshot.contains(CONTEXT_WINDOW_FULL_LABEL, ignoreCase = true)) {
            if (lastActivationEnvelopeByPackage.containsKey(packageName)) {
                scheduleContextRecoveryAfterInjection(packageName, windowId, snapshot)
            }
            DiagnosticObserverStatus.recordObservation(
                packageName, AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED, 0,
                System.currentTimeMillis(),
                "CONTEXT_WINDOW_FULL_DETECTED_AFTER_INJECTION",
                observedText = snapshot,
                textSource = "PERIODIC_WINDOW_TREE"
            )
            return
        }
        val now = System.currentTimeMillis()
        // ChatGPT exposes a conversation containing both user and assistant messages.
        // Never parse that flattened history: attribute command text to the newest
        // user-authored message first. If the accessibility tree does not expose
        // authorship, fail closed rather than executing an assistant echo.
        val commandSnapshot = if (packageName == DiagnosticObservationGate.CHATGPT_PACKAGE) {
            val attributed = extractLatestChatGptUserMessage(root)
            if (attributed.text.isNullOrBlank()) {
                if (parser.parseBottommost(snapshot) is CommandParseResult.Recognized) {
                    val treeStructure = describeChatGptAccessibilityTree(root)
                    DiagnosticObserverStatus.recordObservation(
                        packageName, AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED, 0, now,
                        "COMMAND_IGNORED: CHATGPT_USER_AUTHOR_NOT_IDENTIFIED userMarkers=${attributed.userMarkers} assistantMarkers=${attributed.assistantMarkers}; ACCESSIBILITY_TREE=$treeStructure",
                        observedText = snapshot,
                        textSource = "CHATGPT_MESSAGE_ATTRIBUTION",
                        bypassDelay = true
                    )
                }
                return
            }
            attributed.text
        } else snapshot

        if (parser.parseBottommost(commandSnapshot) is CommandParseResult.Recognized) {
            val structure = describeCommandNodeStructure(root)
            DiagnosticObserverStatus.recordObservation(
                packageName, AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED, 0, now,
                "COMMAND_NODE_STRUCTURE: $structure",
                textSource = "COMMAND_NODE_STRUCTURE",
                bypassDelay = true
            )
        }
        processObservedEnvelope(
            packageName, AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED, 0, now, commandSnapshot,
            textSource = if (packageName == DiagnosticObservationGate.CHATGPT_PACKAGE)
                "CHATGPT_LATEST_USER_MESSAGE" else "PERIODIC_WINDOW_TREE",
            windowId = windowId
        )
    }

    private data class AttributedChatGptMessage(
        val text: String?,
        val userMarkers: Int,
        val assistantMarkers: Int
    )

    private enum class ChatGptMessageAuthor { USER, ASSISTANT }

    /**
     * Walks accessibility nodes in visual/tree order and tracks explicit message
     * author markers. Each new user marker starts a fresh candidate message;
     * assistant markers close it. Unlabelled conversation text is never eligible.
     */
    private fun extractLatestChatGptUserMessage(root: AccessibilityNodeInfo): AttributedChatGptMessage {
        var activeAuthor: ChatGptMessageAuthor? = null
        var userMarkers = 0
        var assistantMarkers = 0
        val latestUserText = StringBuilder()

        fun classifyAuthor(node: AccessibilityNodeInfo, text: String?, description: String?, viewId: String?): ChatGptMessageAuthor? {
            val id = viewId.orEmpty().lowercase(java.util.Locale.ROOT)
            if (!node.isEditable) {
                if (id.contains("user_message") || id.contains("message_user") ||
                    id.contains("outgoing_message") || id.contains("human_message")) {
                    return ChatGptMessageAuthor.USER
                }
                if (id.contains("assistant_message") || id.contains("message_assistant") ||
                    id.contains("incoming_message") || id.contains("bot_message") ||
                    id.contains("model_message")) {
                    return ChatGptMessageAuthor.ASSISTANT
                }
            }
            val labels = listOf(text.orEmpty(), description.orEmpty()).map {
                it.trim().lowercase(java.util.Locale.ROOT).replace(Regex("\\s+"), " ")
            }
            if (labels.any { it in setOf("you", "you said", "user", "user message", "your message", "sent by you") ||
                    it.startsWith("you said:") || it.startsWith("user message:") }) {
                return ChatGptMessageAuthor.USER
            }
            if (labels.any { it in setOf("chatgpt", "chatgpt said", "assistant", "assistant message", "chatgpt response", "assistant response") ||
                    it.startsWith("chatgpt said:") || it.startsWith("assistant message:") }) {
                return ChatGptMessageAuthor.ASSISTANT
            }
            return null
        }

        fun appendCandidate(value: String?) {
            val candidate = value?.trim().orEmpty()
            if (activeAuthor == ChatGptMessageAuthor.USER && candidate.isNotBlank()) {
                if (latestUserText.isNotEmpty()) latestUserText.append('\n')
                latestUserText.append(candidate)
            }
        }

        fun visit(node: AccessibilityNodeInfo, depth: Int) {
            if (depth > 100) return
            try {
                val nodeText = runCatching { node.text?.toString() }.getOrNull()
                val description = runCatching { node.contentDescription?.toString() }.getOrNull()
                val viewId = runCatching { node.viewIdResourceName }.getOrNull()
                when (classifyAuthor(node, nodeText, description, viewId)) {
                    ChatGptMessageAuthor.USER -> {
                        activeAuthor = ChatGptMessageAuthor.USER
                        userMarkers++
                        latestUserText.setLength(0)
                    }
                    ChatGptMessageAuthor.ASSISTANT -> {
                        activeAuthor = ChatGptMessageAuthor.ASSISTANT
                        assistantMarkers++
                    }
                    null -> Unit
                }

                // Parent nodes often repeat all descendant text. Read only leaf text
                // to avoid duplicate content and accidental role/menu aggregation.
                if (node.childCount == 0 && !runCatching { node.isEditable }.getOrDefault(false)) {
                    appendCandidate(nodeText)
                    if (description != nodeText) appendCandidate(description)
                }
                for (index in 0 until node.childCount) {
                    val child = try { node.getChild(index) } catch (_: RuntimeException) { null } ?: continue
                    try { visit(child, depth + 1) } finally { releaseSourceNode(child) }
                }
            } catch (_: RuntimeException) {
                // A stale node is skipped; missing attribution remains fail-closed.
            }
        }

        visit(root, 0)
        return AttributedChatGptMessage(
            latestUserText.toString().takeIf { it.isNotBlank() },
            userMarkers,
            assistantMarkers
        )
    }


    /**
     * Bounded structural snapshot used only when ChatGPT command text is visible but
     * author markers are absent. It records hierarchy and node metadata so the real
     * message containers can be identified without guessing at role labels.
     */
    private fun describeChatGptAccessibilityTree(root: AccessibilityNodeInfo): String {
        // Keep every visited node, including anonymous layout containers. Those
        // containers are often the only reliable boundary between message cards.
        // Paths encode the complete parent/child index chain.
        val entries = mutableListOf<String>()
        var visited = 0
        fun visit(node: AccessibilityNodeInfo, depth: Int, path: String) {
            if (visited >= 320 || depth > 60) return
            visited++
            try {
                val text = runCatching { node.text?.toString() }.getOrNull().orEmpty()
                val description = runCatching { node.contentDescription?.toString() }.getOrNull().orEmpty()
                val viewId = runCatching { node.viewIdResourceName }.getOrNull().orEmpty()
                val className = runCatching { node.className?.toString() }.getOrNull().orEmpty()
                val bounds = android.graphics.Rect()
                runCatching { node.getBoundsInScreen(bounds) }
                val flags = buildList {
                    if (runCatching { node.isEditable }.getOrDefault(false)) add("E")
                    if (runCatching { node.isClickable }.getOrDefault(false)) add("C")
                    if (runCatching { node.isFocusable }.getOrDefault(false)) add("F")
                    if (runCatching { node.isHeading }.getOrDefault(false)) add("H")
                    if (runCatching { node.isScrollable }.getOrDefault(false)) add("S")
                    if (runCatching { node.isVisibleToUser }.getOrDefault(false)) add("V")
                }.joinToString("")
                val ownText = text.replace(Regex("\\s+"), " ").take(100)
                val ownDescription = description.replace(Regex("\\s+"), " ").take(80)
                entries += "d$depth[$path] $className id=$viewId f=$flags b=${bounds.left},${bounds.top},${bounds.right},${bounds.bottom} c=${node.childCount} t=$ownText cd=$ownDescription"
                for (index in 0 until node.childCount) {
                    if (visited >= 320) break
                    val child = try { node.getChild(index) } catch (_: RuntimeException) { null } ?: continue
                    try { visit(child, depth + 1, if (path.isEmpty()) index.toString() else "$path.$index") }
                    finally { releaseSourceNode(child) }
                }
            } catch (_: RuntimeException) {
                entries += "d$depth[$path] <stale-node>"
            }
        }
        visit(root, 0, "")
        val header = "nodes=$visited; fields=depth/path,class,id,flags(E=editable,C=clickable,F=focusable,H=heading,S=scrollable,V=visible),bounds,childCount,text,contentDescription"
        return header + "\\n" + entries.joinToString("\\n")
    }

    /**
     * Captures only the structural path to nodes that themselves contain a command
     * token. This lets us identify ChatGPT message-author containers before enabling
     * author-aware command recognition; flattened text alone loses that relationship.
     */
    private fun describeCommandNodeStructure(root: AccessibilityNodeInfo): String {
        val tokens = listOf("Shouter-ImDeactivating", "Shouter-NotifyOwner", "Shouter-NotifyButContinue")
        val matches = mutableListOf<String>()
        fun visit(node: AccessibilityNodeInfo, ancestors: List<String>, depth: Int) {
            if (matches.size >= 12 || depth > 80) return
            try {
                val ownText = sequenceOf(
                    runCatching { node.text?.toString() }.getOrNull(),
                    runCatching { node.contentDescription?.toString() }.getOrNull()
                ).filterNotNull().joinToString(" ")
                val pathPart = listOf(
                    runCatching { node.className?.toString() }.getOrNull().orEmpty(),
                    runCatching { node.viewIdResourceName }.getOrNull().orEmpty(),
                    if (runCatching { node.isEditable }.getOrDefault(false)) "editable" else "",
                    if (runCatching { node.isClickable }.getOrDefault(false)) "clickable" else "",
                    if (runCatching { node.isHeading }.getOrDefault(false)) "heading" else "",
                    ownText.take(100)
                ).filter { it.isNotBlank() }.joinToString("|")
                if (tokens.any { ownText.contains(it, ignoreCase = true) }) {
                    matches += (ancestors + pathPart).joinToString(" > ")
                }
                val nextAncestors = ancestors + pathPart.substringBeforeLast("|", pathPart).take(180)
                for (index in 0 until node.childCount) {
                    if (matches.size >= 12) break
                    val child = try { node.getChild(index) } catch (_: RuntimeException) { null } ?: continue
                    try { visit(child, nextAncestors, depth + 1) } finally { releaseSourceNode(child) }
                }
            } catch (_: RuntimeException) {
                // Accessibility nodes can become stale while the window is updating.
            }
        }
        visit(root, emptyList(), 0)
        return if (matches.isEmpty()) "no command-bearing node found" else matches.joinToString(" || ")
    }

    private fun contextWindowNoticeTexts(event: AccessibilityEvent): List<CharSequence?> {
        val texts = mutableListOf<CharSequence?>()
        try { texts.addAll(event.text) } catch (_: RuntimeException) { }
        val source = runCatching { event.source }.getOrNull()
        if (source != null) {
            try { texts += source.text } catch (_: RuntimeException) {
                // A stale event source must not block normal command recognition.
            } finally { releaseSourceNode(source) }
        }
        return texts
    }

    private fun recordAccessibilityText(
        event: AccessibilityEvent,
        packageName: String?,
        observedAtMillis: Long
    ) {
        val source = runCatching { event.source }.getOrNull()
        if (source != null) {
            try {
                conversationRecorder.record(packageName, observedAtMillis, source.text)
            } catch (_: RuntimeException) {
                // A stale accessibility node must not interrupt command recognition.
            } finally {
                releaseSourceNode(source)
            }
        }
        try {
            event.text.forEach { item ->
                conversationRecorder.record(packageName, observedAtMillis, item)
            }
        } catch (_: RuntimeException) {
            // Event text can become unavailable while the target UI is updating.
        }
    }
    /**
     * Event source nodes are partial subtrees, not authoritative window snapshots.
     * Record them for diagnostics/history, but only the periodic full-window tree
     * is allowed to trigger a command. This prevents a fragment from overriding
     * the bottommost-command rule or clearing per-window deduplication.
     */
    private fun recognizeChangedNode(
        event: AccessibilityEvent, packageName: String?, eventType: Int,
        contentChangeTypes: Int, observedAtMillis: Long
    ): CommandParseResult? {
        val source = try { event.source } catch (_: RuntimeException) { null }
        val sourceText = try { source?.text?.toString() } catch (_: RuntimeException) { null }
        source?.let(::releaseSourceNode)
        val eventText = runCatching { DiagnosticEventTextReader.textPayloads(event).joinToString("\n") }.getOrNull()
        val hasAnyText = !sourceText.isNullOrBlank() || !eventText.isNullOrBlank()
        DiagnosticObserverStatus.recordObservation(
            packageName, eventType, contentChangeTypes, observedAtMillis,
            if (hasAnyText) "PARTIAL_EVENT_RECORDED_ONLY: command execution waits for full-window snapshot"
            else "PARTIAL_EVENT_EMPTY: command execution waits for full-window snapshot",
            observedText = sourceText ?: eventText,
            textSource = "ACCESSIBILITY_EVENT_PARTIAL"
        )
        return null
    }

    private fun processObservedEnvelope(
        packageName: String?, eventType: Int, contentChangeTypes: Int,
        observedAtMillis: Long, text: CharSequence,
        textSource: String = "ACCESSIBILITY_SOURCE_NODE",
        windowId: Int = -1
    ): CommandParseResult? {
        val snapshot = text.toString()
        val key = "${packageName ?: "unknown"}:$windowId"
        val result = parser.parseBottommost(snapshot)
        if (result !is CommandParseResult.Recognized) {
            // Do not clear the consumed identity when a periodic snapshot briefly
            // loses the command. WebView/Compose tree refreshes can hide and then
            // re-expose an old assistant echo, which must not execute again.
            DiagnosticObserverStatus.recordObservation(
                packageName, eventType, contentChangeTypes, observedAtMillis,
                describe(result), observedText = snapshot, textSource = textSource
            )
            return result
        }
        // Use the entire window snapshot as the occurrence boundary. This avoids
        // collisions caused by the former 160-character context window and allows
        // consecutive identical commands to be recognised when a new message appears.
        val identity = commandSnapshotDigest(snapshot)
        val alreadyPending = pendingCommandIdentityByWindow[key] == identity
        val alreadyProcessed = lastCommandSnapshotDigestByWindow[key] == identity
        val origin = CommandOrigin.fromPackageName(packageName)
        val effect = if (alreadyProcessed || alreadyPending) {
            if (alreadyPending && !pendingCommandRunnables.containsKey(key)) {
                schedulePendingCommand(key, COMMAND_EXECUTION_DELAY_MS)
            }
            "; EFFECT_SKIPPED: SAME_BOTTOMMOST_COMMAND_IN_WINDOW"
        } else if (origin != null) {
            val envelope = CommandEnvelope(
                result, origin, observedAtMillis, eventType,
                occurrenceId = identity,
                executionId = java.util.UUID.randomUUID().toString().take(12),
                windowId = windowId
            )
            DiagnosticObserverStatus.recordRecognizedCommand(result.action)
            DiagnosticObserverStatus.recordCommandExecution(
                envelope.executionId, origin.packageName, result.commandToken,
                eventType, observedAtMillis, "RECOGNIZED",
                windowId = windowId
            )
            pendingCommandIdentityByWindow[key] = identity
            pendingCommandEnvelopes[key] = envelope
            DiagnosticObserverStatus.recordCommandExecution(
                envelope.executionId, origin.packageName, result.commandToken,
                eventType, observedAtMillis, "SCHEDULED",
                windowId = windowId
            )
            schedulePendingCommand(key, COMMAND_EXECUTION_DELAY_MS)
            "; COMMAND_SCHEDULED: IMMEDIATE"
        } else {
            lastCommandSnapshotDigestByWindow[key] = identity
            ""
        }
        DiagnosticObserverStatus.recordObservation(
            packageName, eventType, contentChangeTypes, observedAtMillis,
            describe(result) + effect,
            observedText = snapshot,
            textSource = textSource
        )
        return result
    }

    private fun commandSnapshotDigest(snapshot: String): String =
        java.security.MessageDigest.getInstance("SHA-256")
            .digest(snapshot.toByteArray(Charsets.UTF_8))
            .joinToString("") { byte -> "%02x".format(byte) }


    private fun parseEnvelope(
        packageName: String?, eventType: Int, contentChangeTypes: Int,
        observedAtMillis: Long, text: CharSequence
    ): CommandEnvelope? = commandBridge.recognizeEnvelope(
        packageName, eventType, contentChangeTypes, text, true, true, observedAtMillis
    )

    private fun executeIfNeeded(envelope: CommandEnvelope): String {
        val command = envelope.command as? CommandParseResult.Recognized ?: return ""
        val execution = effectCoordinator.process(envelope)
        return when (val result = execution.result) {
            is ShouterEffectResult.ComposerInsertionRequested ->
                "; COMPOSER_INSERTION_AND_SEND: " + result.outcome
            is ShouterEffectResult.NotificationAttempted ->
                "; NOTIFICATION: " + result.outcome
            is ShouterEffectResult.NotificationAndComposerRequested ->
                "; NOTIFICATION_WITH_PAYLOAD: " + result.notification +
                    "; ACTIVATION_INJECTION_AND_SEND: " + result.composer
            is ShouterEffectResult.OwnerNotifiedAndDisabled ->
                "; NOTIFICATION: " + result.notification + "; MASTER_OFF_PERSISTED: " + result.masterDisabledPersisted
            ShouterEffectResult.MasterOff -> "; EFFECT_SKIPPED: MASTER_OFF"
            ShouterEffectResult.SessionDisabled -> "; EFFECT_SKIPPED: SESSION_DISABLED"
            ShouterEffectResult.DuplicateCommand -> "; EFFECT_SKIPPED: DUPLICATE_COMMAND (30-second window)"
            else -> "; EFFECT_NOT_COMPLETED: " + result::class.simpleName
        }
    }

    private fun describe(result: CommandParseResult?): String = when (result) {
        null -> "NOT_PROCESSED"
        CommandParseResult.NoCommand -> "NO_COMMAND"
        is CommandParseResult.Rejected -> "REJECTED: " + result.reason
        is CommandParseResult.Recognized -> "RECOGNIZED: " + result.commandToken
    }

    @Suppress("DEPRECATION")
    private fun releaseSourceNode(node: AccessibilityNodeInfo) { node.recycle() }
    override fun onInterrupt() {}

    companion object {
        private const val MAX_SCREEN_NODES = 3000
        private const val COMMAND_EXECUTION_DELAY_MS = 0L
        private const val CHATGPT_ACTIVATION_RETRY_DELAY_MS = 100L
        private const val MAX_CHATGPT_ACTIVATION_RETRIES = 3
        private const val WINDOW_FOCUS_SETTLE_DELAY_MS = 100L
        private const val ORIGIN_WINDOW_RETRY_DELAY_MS = 1_000L
        private const val CONTEXT_RECOVERY_SETTLE_DELAY_MS = 1_000L
        private const val POST_INJECTION_CONTEXT_CHECK_DELAY_MS = 350L
        private const val CONTEXT_WINDOW_FULL_LABEL = "Context window full"
    }
    override fun onUnbind(intent: Intent?): Boolean {
        DiagnosticObserverStatus.serviceConnected = false
        return super.onUnbind(intent)
    }
    override fun onDestroy() {
        autoFollowController?.cancel()
        stopPeriodicScreenInspection()
        DiagnosticObserverStatus.serviceConnected = false
        super.onDestroy()
    }
}

/** Process-local counters and bounded observation and command-execution histories. */
object DiagnosticObserverStatus {
    private const val MAX_DIAGNOSTIC_TEXT_PREVIEW = 12000

    @Volatile var maxObservations = ShouterRuntimePreferences.DEFAULT_OBSERVATION_CAP
        private set
    @Volatile private var minimumObservationDelayMillis = ShouterRuntimePreferences.DEFAULT_DIAGNOSTIC_DELAY
    private var lastObservationAtMillis: Long? = null
    @Volatile var serviceConnected = false
        internal set
    @Volatile var matchingEvents = 0L
        private set
    @Volatile var ignoredEvents = 0L
        private set
    @Volatile var throttledEvents = 0L
        private set
    @Volatile var activationCommandsRecognized = 0L
        private set
    @Volatile var notifyOwnerCommandsRecognized = 0L
        private set
    @Volatile var notifyButContinueCommandsRecognized = 0L
        private set
    @Volatile var matchingChromeEvents = 0L
        private set
    private val observations = mutableListOf<DiagnosticObservation>()
    private val commandExecutions = mutableListOf<CommandExecutionDiagnostic>()

    @Synchronized fun observationsSnapshot(): List<DiagnosticObservation> = observations.toList()
    @Synchronized fun commandExecutionsSnapshot(): List<CommandExecutionDiagnostic> = commandExecutions.toList()
    @Synchronized fun configureObservationSettings(cap: Int, delayMillis: Int) {
        maxObservations = cap.coerceIn(50, 1000)
        minimumObservationDelayMillis = delayMillis.coerceIn(0, 5000)
        while (observations.size > maxObservations) observations.removeAt(0)
        while (commandExecutions.size > maxObservations) commandExecutions.removeAt(0)
    }
    @Synchronized fun recordCommandExecution(
        executionId: String,
        packageName: String,
        commandToken: String,
        eventType: Int,
        recognizedAtMillis: Long,
        status: String,
        updatedAtMillis: Long = System.currentTimeMillis(),
        windowId: Int = -1
    ) {
        if (executionId.isBlank()) return
        val index = commandExecutions.indexOfLast { it.executionId == executionId }
        if (index >= 0) {
            commandExecutions[index] = commandExecutions[index].copy(
                updatedAtMillis = updatedAtMillis,
                status = status
            )
        } else {
            commandExecutions += CommandExecutionDiagnostic(
                executionId, recognizedAtMillis, updatedAtMillis,
                packageName, commandToken, eventType, windowId, status
            )
        }
        while (commandExecutions.size > maxObservations) commandExecutions.removeAt(0)
    }
    @Synchronized fun recordObservation(
        packageName: String?, eventType: Int, contentChangeTypes: Int,
        observedAtMillis: Long, outcome: String,
        observedText: String? = null,
        textSource: String? = null,
        bypassDelay: Boolean = false
    ) {
        val diagnostic = DiagnosticObservation(packageName ?: "unknown", eventType, contentChangeTypes,
            observedAtMillis, outcome, observedText?.let(::boundedTextPreview), textSource)
        // Archive failures before live-log throttling. A quiet diagnostic delay must
        // never discard the one record we need when nobody is watching.
        FailureDiagnosticArchive.recordIfFailure(
            diagnostic, ShouterRuntimePreferences.DEFAULT_FAILURE_ARCHIVE_CAP
        )
        val previous = lastObservationAtMillis
        if (!bypassDelay) {
            if (previous != null && observedAtMillis - previous < minimumObservationDelayMillis) return
            lastObservationAtMillis = observedAtMillis
        }
        observations += diagnostic
        while (observations.size > maxObservations) observations.removeAt(0)
    }
    private fun boundedTextPreview(value: String): String {
        val normalized = value.replace("\r", "")
        return if (normalized.length <= MAX_DIAGNOSTIC_TEXT_PREVIEW) normalized
        else "[...earlier text omitted...]\n" + normalized.takeLast(MAX_DIAGNOSTIC_TEXT_PREVIEW)
    }

    @Synchronized fun clearHistory() {
        observations.clear(); commandExecutions.clear(); lastObservationAtMillis = null; matchingEvents = 0; matchingChromeEvents = 0
        ignoredEvents = 0; throttledEvents = 0; activationCommandsRecognized = 0
        notifyOwnerCommandsRecognized = 0; notifyButContinueCommandsRecognized = 0
    }
    @Synchronized internal fun recordMatchingEvent(packageName: String?) {
        when (packageName) {
            DiagnosticObservationGate.CHATGPT_PACKAGE -> matchingEvents++
            DiagnosticObservationGate.CHROME_PACKAGE -> matchingChromeEvents++
        }
    }
    @Synchronized internal fun recordIgnored() { ignoredEvents++ }
    @Synchronized internal fun recordThrottled() { throttledEvents++ }
    @Synchronized internal fun recordRecognizedCommand(action: ShouterAction) {
        when (action) {
            ShouterAction.INSERT_ACTIVATION_TEXT -> activationCommandsRecognized++
            ShouterAction.NOTIFY_OWNER -> notifyOwnerCommandsRecognized++
            ShouterAction.NOTIFY_BUT_CONTINUE -> notifyButContinueCommandsRecognized++
        }
    }
}

data class DiagnosticObservation(
    val packageName: String, val eventType: Int, val contentChangeTypes: Int,
    val observedAtMillis: Long, val outcome: String,
    val textPreview: String? = null, val textSource: String? = null
)

data class CommandExecutionDiagnostic(
    val executionId: String,
    val recognizedAtMillis: Long,
    val updatedAtMillis: Long,
    val packageName: String,
    val commandToken: String,
    val eventType: Int,
    val windowId: Int,
    val status: String
)

internal object DiagnosticObservationGate {
    fun preferencesAllowObservation(readMasterEnabled: () -> Boolean): Boolean =
        try { readMasterEnabled() } catch (_: RuntimeException) { false }
    fun accepts(masterEnabled: Boolean, eventPackageName: String?): Boolean =
        masterEnabled && eventPackageName in ALLOWED_PACKAGES
    const val CHATGPT_PACKAGE = "com.openai.chatgpt"
    const val CHROME_PACKAGE = "com.android.chrome"
    val ALLOWED_PACKAGES = setOf(CHATGPT_PACKAGE, CHROME_PACKAGE)
}


/**
 * Durable ring buffer for diagnostic failures. Unlike the rolling live observation
 * list, this archive survives process death and is capped independently.
 */
object FailureDiagnosticArchive {
    private const val FILE_NAME = "shouter-failure-diagnostics.json"
    @Volatile private var appContext: android.content.Context? = null

    fun configure(context: android.content.Context) {
        appContext = context.applicationContext
    }

    @Synchronized
    fun recordIfFailure(observation: DiagnosticObservation, defaultCap: Int) {
        if (!isFailureDiagnosticOutcome(observation.outcome)) return
        val context = appContext ?: return
        val file = archiveFile(context)
        val records = readRecords(file).toMutableList()
        val previous = records.lastOrNull()
        if (previous != null && isDuplicateFailureDiagnostic(previous, observation)) return
        records += observation
        writeRecords(file, records.takeLast(currentCap(context, defaultCap)))
    }

    @Synchronized
    fun snapshot(context: android.content.Context): List<DiagnosticObservation> =
        readRecords(archiveFile(context))

    @Synchronized
    fun trimToCap(context: android.content.Context, cap: Int) {
        val file = archiveFile(context)
        writeRecords(file, readRecords(file).takeLast(cap.coerceIn(50, 1000)))
    }

    @Synchronized
    fun clear(context: android.content.Context) {
        archiveFile(context).delete()
    }

    private fun currentCap(context: android.content.Context, fallback: Int): Int =
        context.applicationContext.getSharedPreferences("shouter_runtime", android.content.Context.MODE_PRIVATE)
            .getInt("failure_archive_cap", fallback).coerceIn(50, 1000)

    private fun archiveFile(context: android.content.Context): java.io.File =
        java.io.File(context.applicationContext.filesDir, FILE_NAME)

    private fun readRecords(file: java.io.File): List<DiagnosticObservation> {
        if (!file.isFile) return emptyList()
        return runCatching {
            val array = org.json.JSONArray(file.readText())
            buildList {
                for (index in 0 until array.length()) {
                    val item = array.getJSONObject(index)
                    add(DiagnosticObservation(
                        packageName = item.optString("packageName", "unknown"),
                        eventType = item.optInt("eventType"),
                        contentChangeTypes = item.optInt("contentChangeTypes"),
                        observedAtMillis = item.optLong("observedAtMillis"),
                        outcome = item.optString("outcome"),
                        textPreview = item.optString("textPreview").takeIf { it.isNotEmpty() },
                        textSource = item.optString("textSource").takeIf { it.isNotEmpty() }
                    ))
                }
            }
        }.getOrDefault(emptyList())
    }

    private fun writeRecords(file: java.io.File, records: List<DiagnosticObservation>) {
        runCatching {
            val array = org.json.JSONArray()
            records.forEach { record ->
                array.put(org.json.JSONObject().apply {
                    put("packageName", record.packageName)
                    put("eventType", record.eventType)
                    put("contentChangeTypes", record.contentChangeTypes)
                    put("observedAtMillis", record.observedAtMillis)
                    put("outcome", record.outcome)
                    put("textPreview", record.textPreview ?: "")
                    put("textSource", record.textSource ?: "")
                })
            }
            val temporary = java.io.File(file.parentFile, "$FILE_NAME.tmp")
            temporary.writeText(array.toString())
            if (!temporary.renameTo(file)) {
                file.writeText(array.toString())
                temporary.delete()
            }
        }
    }
}

/** Suppress rapid repeats of the same terminal failure, but retain state changes and later incidents. */
internal fun isDuplicateFailureDiagnostic(
    previous: DiagnosticObservation,
    current: DiagnosticObservation
): Boolean =
    previous.packageName == current.packageName &&
        previous.eventType == current.eventType &&
        previous.contentChangeTypes == current.contentChangeTypes &&
        previous.outcome == current.outcome &&
        previous.textSource == current.textSource &&
        kotlin.math.abs(current.observedAtMillis - previous.observedAtMillis) <= 2_000L

/** Failure markers are deliberately explicit to avoid archiving ordinary parser rejections. */
internal fun isFailureDiagnosticOutcome(outcome: String): Boolean {
    val value = outcome.uppercase(java.util.Locale.ROOT)
    return listOf(
        "FAILED", "FAILURE", "ERROR", "NOT_CONFIRMED", "NOT_COMPLETED",
        "NO_EDITABLE_COMPOSER", "ROOT_UNAVAILABLE",
        "CANCELLED:", "EXCEPTION:"
    ).any { marker -> value.contains(marker) }
}


internal fun shouldRetryChatGptActivation(outcome: String): Boolean =
    outcome.contains("COMPOSER_TEXT_NOT_CONFIRMED")