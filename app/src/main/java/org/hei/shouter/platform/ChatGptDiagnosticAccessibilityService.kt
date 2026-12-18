package org.hei.shouter.platform

import android.accessibilityservice.AccessibilityService
import android.content.Intent
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import org.hei.shouter.core.*

/** Text-only command ingress with origin-scoped composer send and Android notification effects. */
class ChatGptDiagnosticAccessibilityService : AccessibilityService() {
    private lateinit var preferences: ShouterRuntimePreferences
    private val eventRateLimiter = DiagnosticEventRateLimiter(50L)
    private val contextWindowRecovery by lazy { ContextWindowFullRecovery(this) }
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
        FocusedComposerTextInserter(this)
    ) }

    override fun onServiceConnected() {
        super.onServiceConnected()
        try {
            preferences = ShouterRuntimePreferences(this)
            eventRateLimiter.reset()
            DiagnosticObserverStatus.serviceConnected = true
        } catch (_: RuntimeException) { DiagnosticObserverStatus.serviceConnected = false }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (!::preferences.isInitialized || event == null) {
            DiagnosticObserverStatus.recordIgnored(); return
        }
        if (!DiagnosticObservationGate.preferencesAllowObservation { preferences.masterEnabled() }) {
            eventRateLimiter.reset(); DiagnosticObserverStatus.recordIgnored(); return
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
        if (!eventRateLimiter.tryAcquire(android.os.SystemClock.elapsedRealtime())) {
            DiagnosticObserverStatus.recordThrottled()
            DiagnosticObserverStatus.recordObservation(packageName, eventType, contentChangeTypes, observedAt,
                "SKIPPED: 50 ms rate limit; source text was not read")
            return
        }
        if (ContextWindowRecoveryPolicy.shouldInspectEvent(eventType)) {
            val recoveryOutcome = contextWindowRecovery.inspectAndRecover(packageName, event.windowId)
            if (recoveryOutcome == ContextWindowFullRecovery.Outcome.NEW_CHAT_CLICKED) {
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

    private fun recognizeChangedNode(
        event: AccessibilityEvent, packageName: String?, eventType: Int,
        contentChangeTypes: Int, observedAtMillis: Long
    ): CommandParseResult? {
        val source = try { event.source } catch (_: RuntimeException) {
            return recordEventTextFallback(event, packageName, eventType, contentChangeTypes, observedAtMillis, "SOURCE_ACCESS_FAILED")
        }
        if (source == null) {
            if (!CommandSourcePolicy.shouldUseEventTextFallback(eventType, sourceAvailable = false)) {
                DiagnosticObserverStatus.recordObservation(
                    packageName, eventType, contentChangeTypes, observedAtMillis,
                    "EDITABLE_SOURCE_UNAVAILABLE: EVENT_TEXT_FALLBACK_SKIPPED"
                )
                return null
            }
            return recordEventTextFallback(
                event, packageName, eventType, contentChangeTypes, observedAtMillis, "SOURCE_UNAVAILABLE"
            )
        }
        return try {
            // Text-change events commonly originate from the live composer while
            // the Owner is still typing the command. Never execute commands from
            // editable inputs; only a non-editable posted-message source qualifies.
            if (!CommandSourcePolicy.shouldParseSource(source.isEditable)) {
                DiagnosticObserverStatus.recordObservation(
                    packageName, eventType, contentChangeTypes, observedAtMillis,
                    "EDITABLE_SOURCE_IGNORED"
                )
                return null
            }
            val text = source.text
            when {
                text == null -> recordEventTextFallback(
                    event, packageName, eventType, contentChangeTypes, observedAtMillis, "SOURCE_TEXT_NULL"
                )
                text.length > ChatGptCommandEventBridge.DEFAULT_MAX_TEXT_CHARACTERS -> {
                    DiagnosticObserverStatus.recordObservation(packageName, eventType, contentChangeTypes,
                        observedAtMillis, "SOURCE_TEXT_TOO_LARGE: exceeds 100,000-character parser limit",
                        listOf(text.take(ChatGptCommandEventBridge.DEFAULT_MAX_TEXT_CHARACTERS).toString() + " [TRUNCATED]"))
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
        if (!CommandSourcePolicy.shouldUseEventTextFallback(eventType, sourceAvailable = false)) {
            DiagnosticObserverStatus.recordObservation(
                packageName, eventType, contentChangeTypes, observedAtMillis,
                sourceFailure + "; EDITABLE_SOURCE_UNAVAILABLE: EVENT_TEXT_FALLBACK_SKIPPED"
            )
            return null
        }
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
        val capturedItems = items.map { item ->
            if (item.length > ChatGptCommandEventBridge.DEFAULT_MAX_TEXT_CHARACTERS)
                item.take(ChatGptCommandEventBridge.DEFAULT_MAX_TEXT_CHARACTERS).toString() + " [TRUNCATED]"
            else item.toString()
        }
        val outcome = when {
            unique.size == 1 -> "EVENT_TEXT_ITEMS (" + items.size + "; parsed independently): " +
                describe(unique.single().command) + executeIfNeeded(unique.single())
            unique.size > 1 -> "EVENT_TEXT_ITEMS_AMBIGUOUS: " + unique.size + " different commands recognized"
            oversized == items.size -> "EVENT_TEXT_ITEMS_TOO_LARGE: all " + items.size + " items exceed 100,000 characters"
            else -> sourceFailure + "; EVENT_TEXT_ITEMS_NO_COMMAND (items=" + items.size + ", oversized=" + oversized + ")" +
                (parsed.filterIsInstance<CommandParseResult.Rejected>().firstOrNull()?.let { "; " + describe(it) } ?: "")
        }
        DiagnosticObserverStatus.recordObservation(packageName, eventType, contentChangeTypes, observedAtMillis, outcome, capturedItems)
        return unique.singleOrNull()?.command
    }

    private fun processObservedEnvelope(
        packageName: String?, eventType: Int, contentChangeTypes: Int,
        observedAtMillis: Long, text: CharSequence
    ): CommandParseResult? {
        val envelope = parseEnvelope(packageName, eventType, contentChangeTypes, observedAtMillis, text)
        val result = envelope?.command
        DiagnosticObserverStatus.recordObservation(
            packageName, eventType, contentChangeTypes, observedAtMillis,
            describe(result) + (envelope?.let { executeIfNeeded(it) } ?: ""),
            listOf(text.take(ChatGptCommandEventBridge.DEFAULT_MAX_TEXT_CHARACTERS).toString() +
                if (text.length > ChatGptCommandEventBridge.DEFAULT_MAX_TEXT_CHARACTERS) " [TRUNCATED]" else "")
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
            is ShouterEffectResult.OwnerNotifiedAndDisabled ->
                "; NOTIFICATION: " + result.notification + "; MASTER_OFF_PERSISTED: " + result.masterDisabledPersisted
            ShouterEffectResult.MasterOff -> "; EFFECT_SKIPPED: MASTER_OFF"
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
    override fun onUnbind(intent: Intent?): Boolean {
        DiagnosticObserverStatus.serviceConnected = false
        return super.onUnbind(intent)
    }
    override fun onDestroy() {
        eventRateLimiter.reset()
        DiagnosticObserverStatus.serviceConnected = false
        super.onDestroy()
    }
}

/** Process-local counters and a observation log bounded to 1,000 entries with temporary raw text capture. */
object DiagnosticObserverStatus {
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
    @Synchronized fun recordObservation(
        packageName: String?, eventType: Int, contentChangeTypes: Int,
        observedAtMillis: Long, outcome: String, observedTexts: List<String> = emptyList()
    ) {
        observations += DiagnosticObservation(packageName ?: "unknown", eventType, contentChangeTypes,
            observedAtMillis, outcome, observedTexts.toList())
        while (observations.size > 1000) observations.removeAt(0)
    }
    @Synchronized fun clearHistory() {
        observations.clear(); matchingEvents = 0; matchingChromeEvents = 0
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
    val observedAtMillis: Long, val outcome: String, val observedTexts: List<String> = emptyList()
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
