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
    private val lastCommandIdentityByWindow = mutableMapOf<String, String>()
    private val pendingCommandIdentityByWindow = mutableMapOf<String, String>()
    private val pendingCommandRunnables = mutableMapOf<String, Runnable>()
    private val pendingCommandEnvelopes = mutableMapOf<String, CommandEnvelope>()
    private val pendingCommandRetryCounts = mutableMapOf<String, Int>()
    private val lastActivationEnvelopeByPackage = mutableMapOf<String, CommandEnvelope>()
    private val contextRecoveryInProgress = mutableSetOf<String>()
    private val emptyWindowSnapshotRetries = mutableSetOf<String>()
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
        DiagnosticObserverStatus.recordObservation(
            null,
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
            autoFollowController = AutoFollowController(
                service = this,
                isEnabled = {
                    preferences.masterEnabled() && preferences.autoFollowConfigured() && preferences.autoFollowEnabled()
                },
                diagnostic = { detail ->
                    val diagnosticPackage = Regex("package=([^\\s]+)").find(detail)?.groupValues?.get(1)
                    DiagnosticObserverStatus.recordObservation(
                        diagnosticPackage,
                        AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED,
                        0,
                        System.currentTimeMillis(),
                        detail,
                        textSource = "AUTO_FOLLOW",
                        bypassDelay = true
                    )
                }
            )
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
        autoFollowController?.onAccessibilityEvent(
            packageName,
            contentChanged = AutoFollowActivitySignal.isMeaningfulContentChange(eventType, contentChangeTypes)
        )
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
        emptyWindowSnapshotRetries.clear()
    }

    private fun cancelPendingCommands(reason: String? = null) {
        if (reason == "MASTER_OFF") {
            // Invalidate callbacks already posted for context recovery as well as
            // pending command sends. Turning Master back on must not revive stale work.
            pendingCommandGeneration++
            lastActivationEnvelopeByPackage.clear()
        }
        if (reason != null) {
            pendingCommandEnvelopes.values.forEach { envelope ->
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
        pendingCommandRetryCounts.clear()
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
                    composerInserter.targetWindowId = expectedWindowId
                    val outcome = try {
                        executeIfNeeded(envelope)
                    } finally {
                        composerInserter.targetWindowId = -1
                    }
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
                        DiagnosticObserverStatus.recordObservation(
                            envelope.origin.packageName, envelope.eventType, 0, System.currentTimeMillis(),
                            "ORIGIN_WINDOW_NOT_EXPOSED: RETRYING_SAME_WINDOW",
                            textSource = "DELAYED_COMMAND"
                        )
                        schedulePendingCommand(key, ORIGIN_WINDOW_RETRY_DELAY_MS)
                        return@Runnable
                    }
                    val activationNeedsRetry = isActivationCommand &&
                        !outcome.contains("SEND_ACTION_DISPATCHED") && !outcome.contains("COMPOSER_INSERTION_AND_SEND: SENT")
                    if (activationNeedsRetry) {
                        // Keep this occurrence pending until delivery is confirmed.
                        // The composer adapter guards against duplicate sends while
                        // the exact draft remains visible.
                        val retries = (pendingCommandRetryCounts[key] ?: 0) + 1
                        if (retries <= MAX_ACTIVATION_DELIVERY_RETRIES) {
                            pendingCommandRetryCounts[key] = retries
                            pendingCommandIdentityByWindow[key] = commandIdentity
                            pendingCommandEnvelopes[key] = envelope
                            DiagnosticObserverStatus.recordObservation(
                                envelope.origin.packageName, envelope.eventType, 0, System.currentTimeMillis(),
                                "ACTIVATION_DELIVERY_RETRY_SCHEDULED: attempt=$retries outcome=$outcome",
                                textSource = "DELAYED_COMMAND"
                            )
                            schedulePendingCommand(key, ACTIVATION_DELIVERY_RETRY_DELAY_MS)
                        } else {
                            pendingCommandRetryCounts.remove(key)
                            lastCommandIdentityByWindow[key] = commandIdentity
                            DiagnosticObserverStatus.recordObservation(
                                envelope.origin.packageName, envelope.eventType, 0, System.currentTimeMillis(),
                                "ACTIVATION_DELIVERY_RETRIES_EXHAUSTED: attempts=$retries outcome=$outcome",
                                textSource = "DELAYED_COMMAND"
                            )
                        }
                    } else {
                        pendingCommandRetryCounts.remove(key)
                        // NotifyButContinue must never repeat its owner notification
                        // merely because its composer send could not be confirmed.
                        lastCommandIdentityByWindow[key] = commandIdentity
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
                    lastCommandIdentityByWindow.clear()
                    // A previous conversation's unconfirmed send must not block the
                    // same activation text from being inserted into the fresh composer.
                    composerInserter.prepareForNewConversation(targetPackage)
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
                        occurrenceId = "context-replay:${targetPackage}:${windowId}:${System.currentTimeMillis()}"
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
        return command?.commandToken.orEmpty() + "\u0000" + (command?.payload ?: "")
    }

    /**
     * Re-reads the currently visible accessibility tree on a timer. This is independent
     * of Android's change-event delivery, so a command that remains visible is retried.
     * Bounds prevent a large or pathological UI tree from monopolizing the service.
     */
    private fun inspectCurrentScreenForCommands() {
        // Prefer the active app window, but also inspect every visible accessibility
        // window. Some Android 12/WebView transitions expose ChatGPT only through
        // AccessibilityService.windows, not rootInActiveWindow.
        val roots = linkedMapOf<Int, AccessibilityNodeInfo>()
        var activeWindowId = -1
        try {
            val active = try { rootInActiveWindow } catch (_: RuntimeException) { null }
            if (active != null) {
                val id = runCatching { active.windowId }.getOrDefault(-1)
                activeWindowId = id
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
                // Keep any active root already collected above.
            }
            if (roots.isEmpty()) {
                DiagnosticObserverStatus.recordObservation(
                    null, AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED, 0,
                    System.currentTimeMillis(), "WINDOW_SCAN_NO_ROOTS",
                    textSource = "WINDOW_SCAN"
                )
                return
            }
            val rootDetails = roots.entries.joinToString(";") { (id, root) ->
                val pkg = runCatching { root.packageName?.toString() }.getOrNull() ?: "unknown"
                val clazz = runCatching { root.className?.toString() }.getOrNull() ?: "unknown"
                val children = runCatching { root.childCount }.getOrDefault(-1)
                "$pkg#$id:$clazz:children=$children:active=${id == activeWindowId}"
            }
            DiagnosticObserverStatus.recordObservation(
                null, AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED, 0,
                System.currentTimeMillis(),
                "WINDOW_SCAN: roots=${roots.size} activeWindowId=$activeWindowId windows=[$rootDetails]",
                textSource = "WINDOW_SCAN"
            )
            roots.values.forEach { root ->
                inspectWindowRootForCommands(root)
            }
        } finally {
            roots.values.forEach { root -> runCatching { releaseSourceNode(root) } }
        }
    }

    private fun inspectWindowRootForCommands(root: AccessibilityNodeInfo, retryAttempt: Boolean = false) {
        val rootPackage = try { root.packageName?.toString() } catch (_: RuntimeException) { null }
        if (rootPackage != null && !DiagnosticObservationGate.accepts(true, rootPackage)) return
        val windowId = try { root.windowId } catch (_: RuntimeException) { -1 }
        val text = StringBuilder()
        var visited = 0
        var textNodes = 0
        var descriptionNodes = 0
        var metadataNodes = 0
        var discoveredPackage: String? = rootPackage

        fun appendValue(value: CharSequence?, counter: (() -> Unit)? = null) {
            val normalized = value?.toString()?.trim().orEmpty()
            if (normalized.isEmpty() || text.length >= ChatGptCommandEventBridge.DEFAULT_MAX_TEXT_CHARACTERS) return
            counter?.invoke()
            if (text.isNotEmpty()) text.append('\n')
            val remaining = ChatGptCommandEventBridge.DEFAULT_MAX_TEXT_CHARACTERS - text.length
            text.append(normalized.take(remaining.coerceAtLeast(0)))
        }

        fun collect(node: AccessibilityNodeInfo) {
            if (visited >= MAX_SCREEN_NODES || text.length >= ChatGptCommandEventBridge.DEFAULT_MAX_TEXT_CHARACTERS) return
            visited++
            try {
                if (discoveredPackage.isNullOrBlank()) {
                    discoveredPackage = runCatching { node.packageName?.toString() }.getOrNull()
                }
                appendValue(node.text) { textNodes++ }
                appendValue(node.contentDescription) { descriptionNodes++ }
                // Compose and WebView sometimes expose visible labels as accessibility
                // metadata rather than node.text/contentDescription.
                appendValue(node.hintText) { metadataNodes++ }
                appendValue(node.paneTitle) { metadataNodes++ }
                appendValue(node.stateDescription) { metadataNodes++ }
                appendValue(node.tooltipText) { metadataNodes++ }

                for (index in 0 until node.childCount) {
                    if (visited >= MAX_SCREEN_NODES || text.length >= ChatGptCommandEventBridge.DEFAULT_MAX_TEXT_CHARACTERS) break
                    val child = try { node.getChild(index) } catch (_: RuntimeException) { null } ?: continue
                    try { collect(child) } finally { releaseSourceNode(child) }
                }
            } catch (_: RuntimeException) {
                // Ignore stale virtual nodes and continue scanning the remaining tree.
            }
        }
        collect(root)
        val packageName = discoveredPackage
        if (!DiagnosticObservationGate.accepts(true, packageName)) return
        resumePendingCommandForActiveWindow(packageName, windowId)
        val retryKey = "${packageName ?: "unknown"}:$windowId"

        if (text.isEmpty()) {
            DiagnosticObserverStatus.recordObservation(
                packageName, AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED, 0,
                System.currentTimeMillis(),
                "WINDOW_SNAPSHOT_EMPTY: windowId=$windowId rootClass=${runCatching { root.className?.toString() }.getOrNull()} " +
                    "rootChildren=${runCatching { root.childCount }.getOrDefault(-1)} visited=$visited " +
                    "textNodes=$textNodes descriptions=$descriptionNodes metadata=$metadataNodes retry=$retryAttempt",
                textSource = "WINDOW_SCAN_EMPTY",
                bypassDelay = true
            )
            if (!retryAttempt && emptyWindowSnapshotRetries.add(retryKey)) {
                DiagnosticObserverStatus.recordObservation(
                    packageName, AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED, 0,
                    System.currentTimeMillis(),
                    "WINDOW_SNAPSHOT_RETRY_SCHEDULED: windowId=$windowId delayMs=$EMPTY_SNAPSHOT_RETRY_DELAY_MS",
                    textSource = "WINDOW_SCAN_RETRY",
                    bypassDelay = true
                )
                screenInspectionHandler.postDelayed({
                    retryWindowSnapshot(packageName, windowId, retryKey)
                }, EMPTY_SNAPSHOT_RETRY_DELAY_MS)
            } else {
                emptyWindowSnapshotRetries.remove(retryKey)
                if (retryAttempt) {
                    DiagnosticObserverStatus.recordObservation(
                        packageName, AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED, 0,
                        System.currentTimeMillis(),
                        "WINDOW_SNAPSHOT_RETRY_EMPTY: windowId=$windowId visited=$visited",
                        textSource = "WINDOW_SCAN_RETRY",
                        bypassDelay = true
                    )
                }
            }
            return
        }

        emptyWindowSnapshotRetries.remove(retryKey)
        val snapshot = text.toString()
        DiagnosticObserverStatus.recordObservation(
            packageName, AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED, 0,
            System.currentTimeMillis(),
            "WINDOW_SNAPSHOT_READ: windowId=$windowId visited=$visited textNodes=$textNodes " +
                "descriptions=$descriptionNodes metadata=$metadataNodes chars=${snapshot.length}",
            observedText = snapshot,
            textSource = "WINDOW_SCAN_SNAPSHOT"
        )
        if (snapshot.contains(CONTEXT_WINDOW_FULL_LABEL, ignoreCase = true)) {
            DiagnosticObserverStatus.recordObservation(
                packageName, AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED, 0,
                System.currentTimeMillis(),
                "CONTEXT_WINDOW_FULL_VISIBLE: windowId=$windowId",
                observedText = snapshot,
                textSource = "PERIODIC_WINDOW_TREE",
                bypassDelay = true
            )
            if (lastActivationEnvelopeByPackage.containsKey(packageName)) {
                scheduleContextRecoveryAfterInjection(packageName, windowId, snapshot)
            } else {
                DiagnosticObserverStatus.recordObservation(
                    packageName, AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED, 0,
                    System.currentTimeMillis(),
                    "CONTEXT_RECOVERY_SKIPPED: NO_PENDING_ACTIVATION_TO_REPLAY",
                    textSource = "POST_INJECTION_RECOVERY",
                    bypassDelay = true
                )
            }
            return
        }
        val now = System.currentTimeMillis()
        val result = processObservedEnvelope(
            packageName, AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED, 0, now, snapshot,
            textSource = "PERIODIC_WINDOW_TREE",
            windowId = windowId
        )
        if (result is CommandParseResult.Recognized) {
            DiagnosticObserverStatus.recordRecognizedCommand(result.action)
        }
    }

    private fun retryWindowSnapshot(packageName: String?, windowId: Int, retryKey: String) {
        if (!preferences.masterEnabled()) {
            emptyWindowSnapshotRetries.remove(retryKey)
            return
        }
        var retryRoot: AccessibilityNodeInfo? = null
        val visibleWindows = try { windows } catch (_: RuntimeException) { emptyList() }
        try {
            val matchingWindow = visibleWindows.firstOrNull { window ->
                runCatching { window.id == windowId }.getOrDefault(false)
            }
            retryRoot = try { matchingWindow?.root } catch (_: RuntimeException) { null }
            if (retryRoot == null) {
                val active = try { rootInActiveWindow } catch (_: RuntimeException) { null }
                if (active != null && runCatching { active.windowId == windowId }.getOrDefault(false)) {
                    retryRoot = active
                } else {
                    active?.let(::releaseSourceNode)
                }
            }
            if (retryRoot == null || runCatching { retryRoot?.packageName?.toString() }.getOrNull() != packageName) {
                DiagnosticObserverStatus.recordObservation(
                    packageName, AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED, 0,
                    System.currentTimeMillis(),
                    "WINDOW_SNAPSHOT_RETRY_ROOT_UNAVAILABLE: windowId=$windowId",
                    textSource = "WINDOW_SCAN_RETRY",
                    bypassDelay = true
                )
                emptyWindowSnapshotRetries.remove(retryKey)
                return
            }
            inspectWindowRootForCommands(requireNotNull(retryRoot), retryAttempt = true)
        } finally {
            retryRoot?.let { runCatching { releaseSourceNode(it) } }
            visibleWindows.forEach { runCatching { it.recycle() } }
        }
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
        // Include nearby transcript context in the command identity. A later
        // identical command is a new occurrence, while the same old assistant
        // echo remains the same occurrence even if the tree briefly omits it.
        val identity = commandOccurrenceIdentity(snapshot, result.commandToken, result.payload)
        val origin = CommandOrigin.fromPackageName(packageName)
        val disposition = classifyCommandOccurrence(
            identity,
            lastCommandIdentityByWindow[key],
            pendingCommandIdentityByWindow[key]
        )
        val effect = when (disposition) {
            CommandOccurrenceDisposition.ALREADY_PENDING -> {
                if (!pendingCommandRunnables.containsKey(key)) {
                    schedulePendingCommand(key, COMMAND_EXECUTION_DELAY_MS)
                }
                "; EFFECT_SKIPPED: COMMAND_ALREADY_PENDING"
            }
            CommandOccurrenceDisposition.ALREADY_CONSUMED -> "; EFFECT_SKIPPED: DUPLICATE_CONSUMED_COMMAND"
            CommandOccurrenceDisposition.NEW -> if (origin != null) {
                val envelope = CommandEnvelope(
                    result, origin, observedAtMillis, eventType, occurrenceId = identity
                )
                pendingCommandIdentityByWindow[key] = identity
                pendingCommandEnvelopes[key] = envelope
                schedulePendingCommand(key, COMMAND_EXECUTION_DELAY_MS)
                "; COMMAND_SCHEDULED: IMMEDIATE"
            } else {
                lastCommandIdentityByWindow[key] = identity
                ""
            }
        }
        DiagnosticObserverStatus.recordObservation(
            packageName, eventType, contentChangeTypes, observedAtMillis,
            describe(result) + effect,
            observedText = snapshot,
            textSource = textSource
        )
        return result
    }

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
        private const val ACTIVATION_DELIVERY_RETRY_DELAY_MS = 2_000L
        private const val MAX_ACTIVATION_DELIVERY_RETRIES = 5
        private const val MAX_SCREEN_NODES = 3000
        private const val COMMAND_EXECUTION_DELAY_MS = 0L
        private const val WINDOW_FOCUS_SETTLE_DELAY_MS = 100L
        private const val ORIGIN_WINDOW_RETRY_DELAY_MS = 1_000L
        private const val CONTEXT_RECOVERY_SETTLE_DELAY_MS = 1_000L
        private const val POST_INJECTION_CONTEXT_CHECK_DELAY_MS = 350L
        private const val EMPTY_SNAPSHOT_RETRY_DELAY_MS = 250L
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

/** Process-local counters and a observation log bounded to 250 recognition-result entries. */
object DiagnosticObserverStatus {
    private const val MAX_DIAGNOSTIC_TEXT_PREVIEW = 4000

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

    @Synchronized fun observationsSnapshot(): List<DiagnosticObservation> = observations.toList()
    @Synchronized fun configureObservationSettings(cap: Int, delayMillis: Int) {
        maxObservations = cap.coerceIn(50, 1000)
        minimumObservationDelayMillis = delayMillis.coerceIn(0, 5000)
        while (observations.size > maxObservations) observations.removeAt(0)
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
        observations.clear(); lastObservationAtMillis = null; matchingEvents = 0; matchingChromeEvents = 0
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

internal object DiagnosticObservationGate {
    fun preferencesAllowObservation(readMasterEnabled: () -> Boolean): Boolean =
        try { readMasterEnabled() } catch (_: RuntimeException) { false }
    fun accepts(masterEnabled: Boolean, eventPackageName: String?): Boolean =
        masterEnabled && eventPackageName in ALLOWED_PACKAGES
    const val CHATGPT_PACKAGE = "com.openai.chatgpt"
    const val CHROME_PACKAGE = "com.android.chrome"
    const val VIA_BROWSER_PACKAGE = "mark.via.gp"
    val ALLOWED_PACKAGES = setOf(CHATGPT_PACKAGE, CHROME_PACKAGE, VIA_BROWSER_PACKAGE)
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

/** Failure markers are deliberately explicit to avoid archiving ordinary parser rejections. */
internal fun isFailureDiagnosticOutcome(outcome: String): Boolean {
    val value = outcome.uppercase(java.util.Locale.ROOT)
    return listOf(
        "FAILED", "FAILURE", "ERROR", "NOT_CONFIRMED", "NOT_COMPLETED",
        "NO_EDITABLE_COMPOSER", "ROOT_UNAVAILABLE", "DRAFTSTILLPRESENT=TRUE",
        "CANCELLED:", "EXCEPTION:"
    ).any { marker -> value.contains(marker) }
}
