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
    private val screenInspectionHandler = Handler(Looper.getMainLooper())
    private var screenInspectionRunnable: Runnable? = null
    private var lastAssistantMessageIdentity: String? = null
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
    private val effectCoordinator by lazy { ShouterEffectCoordinator(
        parser,
        object : ShouterMasterPort {
            override fun isEnabled() = preferences.masterEnabled()
            override fun disable() = runCatching { preferences.setMasterEnabled(false); true }.getOrDefault(false)
        },
        AndroidShouterNotificationPort(this),
        FocusedComposerTextInserter(this),
        activationText = { preferences.activationText() }
    ) }

    override fun onServiceConnected() {
        super.onServiceConnected()
        try {
            preferences = ShouterRuntimePreferences(this)
            DiagnosticObserverStatus.configureObservationSettings(preferences.observationCap(), preferences.diagnosticDelayMillis())
            DiagnosticObserverStatus.serviceConnected = true
            startPeriodicScreenInspection()
        } catch (_: RuntimeException) { DiagnosticObserverStatus.serviceConnected = false }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (!::preferences.isInitialized || event == null) {
            DiagnosticObserverStatus.recordIgnored(); return
        }
        if (!DiagnosticObservationGate.preferencesAllowObservation { preferences.masterEnabled() }) {
            DiagnosticObserverStatus.recordIgnored(); return
        }
        val packageName: String?
        val eventType: Int
        val contentChangeTypes: Int
        try {
            packageName = event.packageName?.toString()
            eventType = event.eventType
            contentChangeTypes = event.contentChangeTypes
        } catch (_: RuntimeException) { DiagnosticObserverStatus.recordIgnored(); return }

        if (!DiagnosticObservationGate.accepts(true, packageName) ||
            !DiagnosticEventTextReader.acceptsEvent(eventType, contentChangeTypes)) {
            DiagnosticObserverStatus.recordIgnored(); return
        }
        DiagnosticObserverStatus.recordMatchingEvent(packageName)
        val observedAt = System.currentTimeMillis()
        recordAccessibilityText(event, packageName, observedAt)
        if (ContextWindowRecoveryPolicy.shouldInspectEvent(eventType, contextWindowNoticeTexts(event))) {
            val recoveryOutcome = contextWindowRecovery.inspectAndRecover(packageName, event.windowId)
            if (recoveryOutcome == ContextWindowFullRecovery.Outcome.NEW_CHAT_CLICKED) {
                conversationRecorder.startNewConversation(packageName, System.currentTimeMillis())
                DiagnosticObserverStatus.recordObservation(
                    packageName, eventType, contentChangeTypes, observedAt,
                    "CONTEXT_WINDOW_FULL: NEW_CHAT_CLICKED"
                )
                return
            }
            DiagnosticObserverStatus.recordObservation(
                packageName, eventType, contentChangeTypes, observedAt,
                "CONTEXT_WINDOW_FULL_RECOVERY: " + recoveryOutcome
            )
        }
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
    }

    /**
     * Re-reads the currently visible accessibility tree on a timer. This is independent
     * of Android's change-event delivery, so a command that remains visible is retried.
     * Bounds prevent a large or pathological UI tree from monopolizing the service.
     */
    private fun inspectCurrentScreenForCommands() {
        val root = try { rootInActiveWindow } catch (_: RuntimeException) { null } ?: return
        val packageName = try { root.packageName?.toString() } catch (_: RuntimeException) { null }
        if (!DiagnosticObservationGate.accepts(true, packageName)) {
            releaseSourceNode(root)
            return
        }
        val text = StringBuilder()
        var visited = 0
        fun collect(node: AccessibilityNodeInfo) {
            if (visited >= MAX_SCREEN_NODES || text.length >= ChatGptCommandEventBridge.DEFAULT_MAX_TEXT_CHARACTERS) return
            visited++
            try {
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
                for (index in 0 until node.childCount) {
                    if (visited >= MAX_SCREEN_NODES || text.length >= ChatGptCommandEventBridge.DEFAULT_MAX_TEXT_CHARACTERS) break
                    val child = try { node.getChild(index) } catch (_: RuntimeException) { null } ?: continue
                    try { collect(child) } finally { releaseSourceNode(child) }
                }
            } catch (_: RuntimeException) {
                // A node can become stale while the active UI changes.
            }
        }
        try {
            collect(root)
            if (text.isNotEmpty()) {
                val now = System.currentTimeMillis()
                val result = processObservedEnvelope(
                    packageName, AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED, 0, now, text,
                    textSource = "PERIODIC_SCREEN_TREE"
                )
                if (result is CommandParseResult.Recognized) {
                    DiagnosticObserverStatus.recordRecognizedCommand(result.action)
                }
            }
        } finally {
            releaseSourceNode(root)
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
    private fun recognizeChangedNode(
        event: AccessibilityEvent, packageName: String?, eventType: Int,
        contentChangeTypes: Int, observedAtMillis: Long
    ): CommandParseResult? {
        val source = try { event.source } catch (_: RuntimeException) {
            return recordEventTextFallback(event, packageName, eventType, contentChangeTypes, observedAtMillis, "SOURCE_ACCESS_FAILED")
        }
        if (source == null) {
            return recordEventTextFallback(
                event, packageName, eventType, contentChangeTypes, observedAtMillis, "SOURCE_UNAVAILABLE"
            )
        }
        return try {
            // Editable and non-editable source text are both captured and parsed.
            val text = source.text
            when {
                text == null -> recordEventTextFallback(
                    event, packageName, eventType, contentChangeTypes, observedAtMillis, "SOURCE_TEXT_NULL"
                )
                text.length > ChatGptCommandEventBridge.DEFAULT_MAX_TEXT_CHARACTERS -> {
                    DiagnosticObserverStatus.recordObservation(packageName, eventType, contentChangeTypes,
                        observedAtMillis, "SOURCE_TEXT_TOO_LARGE: exceeds 100,000-character parser limit")
                    null
                }
                else -> processObservedEnvelope(packageName, eventType, contentChangeTypes, observedAtMillis, text)
            }
        } catch (_: RuntimeException) {
            recordEventTextFallback(event, packageName, eventType, contentChangeTypes, observedAtMillis, "SOURCE_TEXT_READ_FAILED")
        } finally { releaseSourceNode(source) }
    }

    private fun recordEventTextFallback(
        event: AccessibilityEvent, packageName: String?, eventType: Int,
        contentChangeTypes: Int, observedAtMillis: Long, sourceFailure: String
    ): CommandParseResult? {
        val items = DiagnosticEventTextReader.textPayloads(event)
        if (items.isEmpty()) {
            DiagnosticObserverStatus.recordObservation(packageName, eventType, contentChangeTypes,
                observedAtMillis, sourceFailure + "; EVENT_TEXT_EMPTY")
            return null
        }
        val envelopes = mutableListOf<CommandEnvelope>()
        val parsed = mutableListOf<CommandParseResult>()
        var oversized = 0
        items.forEach { item ->
            if (item.length > ChatGptCommandEventBridge.DEFAULT_MAX_TEXT_CHARACTERS) oversized++
            else {
                val envelope = parseEnvelope(packageName, eventType, contentChangeTypes, observedAtMillis, item)
                if (envelope != null) {
                    parsed += envelope.command
                    if (envelope.command is CommandParseResult.Recognized) envelopes += envelope
                }
            }
        }
        val unique = envelopes.distinctBy {
            val c = it.command as CommandParseResult.Recognized
            Triple(c.commandToken, c.action, c.payload)
        }
        val outcome = when {
            unique.size == 1 -> "EVENT_TEXT_ITEMS (" + items.size + "; parsed independently): " +
                describe(unique.single().command) + executeIfNeeded(unique.single())
            unique.size > 1 -> "EVENT_TEXT_ITEMS_AMBIGUOUS: " + unique.size + " different commands recognized"
            oversized == items.size -> "EVENT_TEXT_ITEMS_TOO_LARGE: all " + items.size + " items exceed 100,000 characters"
            else -> sourceFailure + "; EVENT_TEXT_ITEMS_NO_COMMAND (items=" + items.size + ", oversized=" + oversized + ")" +
                (parsed.filterIsInstance<CommandParseResult.Rejected>().firstOrNull()?.let { "; " + describe(it) } ?: "")
        }
        DiagnosticObserverStatus.recordObservation(
            packageName, eventType, contentChangeTypes, observedAtMillis, outcome,
            observedText = items.joinToString("\n"), textSource = "ACCESSIBILITY_EVENT_TEXT"
        )
        return unique.singleOrNull()?.command
    }

    private fun processObservedEnvelope(
        packageName: String?, eventType: Int, contentChangeTypes: Int,
        observedAtMillis: Long, text: CharSequence,
        textSource: String = "ACCESSIBILITY_SOURCE_NODE"
    ): CommandParseResult? {
        val snapshot = text.toString()
        when (val selection = LatestAssistantMessageSelector.select(snapshot)) {
            LatestAssistantMessageSelection.AwaitingAssistant -> {
                DiagnosticObserverStatus.recordObservation(
                    packageName, eventType, contentChangeTypes, observedAtMillis,
                    "WAITING_FOR_LATEST_ASSISTANT_MESSAGE",
                    observedText = snapshot,
                    textSource = textSource
                )
                return null
            }
            is LatestAssistantMessageSelection.Ready -> {
                val previousIdentity = lastAssistantMessageIdentity
                lastAssistantMessageIdentity = selection.identity
                val envelope = parseEnvelope(
                    packageName, eventType, contentChangeTypes, observedAtMillis, selection.text
                )
                val result = envelope?.command
                val duplicateVisibleMessage = previousIdentity == selection.identity
                val effect = when {
                    result !is CommandParseResult.Recognized -> ""
                    duplicateVisibleMessage -> "; EFFECT_SKIPPED: SAME_VISIBLE_ASSISTANT_COMMAND"
                    envelope != null -> executeIfNeeded(envelope)
                    else -> ""
                }
                DiagnosticObserverStatus.recordObservation(
                    packageName, eventType, contentChangeTypes, observedAtMillis,
                    describe(result) + effect,
                    observedText = selection.text,
                    textSource = "LATEST_ASSISTANT_MESSAGE"
                )
                return result
            }
            LatestAssistantMessageSelection.NoTranscriptMarkers -> {
                // Native-app/source-node snapshots may already contain only one message.
                val envelope = parseEnvelope(packageName, eventType, contentChangeTypes, observedAtMillis, snapshot)
                val result = envelope?.command
                DiagnosticObserverStatus.recordObservation(
                    packageName, eventType, contentChangeTypes, observedAtMillis,
                    describe(result) + (envelope?.let { executeIfNeeded(it) } ?: ""),
                    observedText = snapshot,
                    textSource = textSource
                )
                return result
            }
        }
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

    companion object { private const val MAX_SCREEN_NODES = 3000 }
    override fun onUnbind(intent: Intent?): Boolean {
        DiagnosticObserverStatus.serviceConnected = false
        return super.onUnbind(intent)
    }
    override fun onDestroy() {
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
        textSource: String? = null
    ) {
        val previous = lastObservationAtMillis
        if (previous != null && observedAtMillis - previous < minimumObservationDelayMillis) return
        lastObservationAtMillis = observedAtMillis
        observations += DiagnosticObservation(packageName ?: "unknown", eventType, contentChangeTypes,
            observedAtMillis, outcome, observedText?.let(::boundedTextPreview), textSource)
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
    val ALLOWED_PACKAGES = setOf(CHATGPT_PACKAGE, CHROME_PACKAGE)
}
