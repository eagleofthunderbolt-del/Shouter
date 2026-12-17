package org.hei.shouter.platform

import android.accessibilityservice.AccessibilityService
import android.content.Intent
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import org.hei.shouter.core.CommandDefinition
import org.hei.shouter.core.CommandParseResult
import org.hei.shouter.core.ShouterAction
import org.hei.shouter.core.ShouterCommandParser
import org.hei.shouter.core.ShouterEffectCoordinator
import org.hei.shouter.core.ShouterEffectResult
import org.hei.shouter.core.ShouterMasterPort
import org.hei.shouter.core.ShouterNotificationPort
import org.hei.shouter.core.NotificationOutcome
import org.hei.shouter.core.ComposerRequestOutcome

/**
 * Minimal text-only command observer.
 *
 * Command recognition reads only one changed non-editable source node. On TYPE_VIEW_TEXT_CHANGED,
 * exactly one event text item may be read only when a source node is available and confirmed non-editable.
 * For ImDeactivating only, the effect adapter locates the focused input in the same app and inserts
 * into it only when it is editable, focused, and empty. It never submits or sends. A bounded
 * in-memory log retains observed event text for diagnostics. Notifications remain disconnected.
 */
class ChatGptDiagnosticAccessibilityService : AccessibilityService() {
    private lateinit var preferences: ShouterRuntimePreferences
    private val eventRateLimiter = DiagnosticEventRateLimiter(MIN_EVENT_INTERVAL_MILLIS)

    private val effectCoordinator by lazy {
        ShouterEffectCoordinator(
            parser = ShouterCommandParser(
                listOf(
                    CommandDefinition("Shouter-ImDeactivating", ShouterAction.INSERT_ACTIVATION_TEXT),
                    CommandDefinition("Shouter-NotifyOwner", ShouterAction.NOTIFY_OWNER),
                    CommandDefinition("Shouter-NotifyButContinue", ShouterAction.NOTIFY_BUT_CONTINUE)
                )
            ),
            master = object : ShouterMasterPort {
                override fun isEnabled(): Boolean = preferences.masterEnabled()
                override fun disable(): Boolean = runCatching {
                    preferences.setMasterEnabled(false)
                    true
                }.getOrDefault(false)
            },
            notifications = ShouterNotificationPort { NotificationOutcome.FAILED },
            composer = FocusedComposerTextInserter(this)
        )
    }

    private val commandBridge by lazy {
        ChatGptCommandEventBridge(
            parser = ShouterCommandParser(
                listOf(
                    CommandDefinition("Shouter-ImDeactivating", ShouterAction.INSERT_ACTIVATION_TEXT),
                    CommandDefinition("Shouter-NotifyOwner", ShouterAction.NOTIFY_OWNER),
                    CommandDefinition("Shouter-NotifyButContinue", ShouterAction.NOTIFY_BUT_CONTINUE)
                )
            ),
            expectedPackages = DiagnosticObservationGate.ALLOWED_PACKAGES,
            expectedEventType = AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED,
            requiredContentChangeType = AccessibilityEvent.CONTENT_CHANGE_TYPE_TEXT,
            additionalExpectedEventType = AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED
        )
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        try {
            preferences = ShouterRuntimePreferences(this)
            eventRateLimiter.reset()
            DiagnosticObserverStatus.serviceConnected = true
        } catch (_: RuntimeException) {
            DiagnosticObserverStatus.serviceConnected = false
        }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (!::preferences.isInitialized || event == null) {
            DiagnosticObserverStatus.recordIgnored()
            return
        }

        // Read both gates before inspecting event metadata or obtaining its source node.
        val eligible = DiagnosticObservationGate.preferencesAllowObservation(
            readMasterEnabled = { preferences.masterEnabled() },
            readDisclosureAccepted = { preferences.accessibilityDisclosureAccepted() }
        )
        if (!eligible) {
            eventRateLimiter.reset()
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
        } catch (_: RuntimeException) {
            DiagnosticObserverStatus.recordIgnored()
            return
        }

        if (!DiagnosticObservationGate.accepts(
                masterEnabled = true,
                disclosureAccepted = true,
                eventPackageName = packageName
            ) || !DiagnosticEventTextReader.acceptsEvent(eventType, contentChangeTypes)
        ) {
            DiagnosticObserverStatus.recordIgnored()
            return
        }

        DiagnosticObserverStatus.recordMatchingEvent(packageName)
        val observedAt = System.currentTimeMillis()
        if (!eventRateLimiter.tryAcquire(android.os.SystemClock.elapsedRealtime())) {
            DiagnosticObserverStatus.recordThrottled()
            DiagnosticObserverStatus.recordObservation(
                packageName = packageName,
                eventType = eventType,
                contentChangeTypes = contentChangeTypes,
                observedAtMillis = observedAt,
                sourceText = null,
                outcome = "SKIPPED: 500 ms rate limit; source text was not read"
            )
            return
        }

        val result = try {
            recognizeChangedNode(event, packageName, eventType, contentChangeTypes, observedAt)
        } catch (_: RuntimeException) {
            DiagnosticObserverStatus.recordIgnored()
            return
        }

        if (result is CommandParseResult.Recognized) {
            DiagnosticObserverStatus.recordRecognizedCommand(result.action)
        }
    }

    private fun recognizeChangedNode(
        event: AccessibilityEvent,
        packageName: String?,
        eventType: Int,
        contentChangeTypes: Int,
        observedAtMillis: Long
    ): CommandParseResult? {
        val source = try {
            event.source
        } catch (_: RuntimeException) {
            DiagnosticObserverStatus.recordObservation(
                packageName, eventType, contentChangeTypes, observedAtMillis,
                null, "SOURCE_ACCESS_FAILED; EVENT_TEXT_NOT_READ_WITHOUT_SOURCE"
            )
            return null
        }
        if (source == null) {
            DiagnosticObserverStatus.recordObservation(
                packageName, eventType, contentChangeTypes, observedAtMillis,
                null, "SOURCE_UNAVAILABLE; EVENT_TEXT_NOT_READ_WITHOUT_SOURCE"
            )
            return null
        }
        return try {
            val sourceIsEditable = source.isEditable
            if (sourceIsEditable) {
                DiagnosticObserverStatus.recordObservation(
                    packageName, eventType, contentChangeTypes, observedAtMillis,
                    null, "SKIPPED_EDITABLE_NODE; TEXT_NOT_READ"
                )
                null
            } else {
                val sourceText = source.text
                if (sourceText == null) {
                    recordEventTextFallback(
                        event, packageName, eventType, contentChangeTypes, observedAtMillis, "SOURCE_TEXT_NULL", sourceIsEditable
                    )
                } else {
                if (sourceText.length > ChatGptCommandEventBridge.DEFAULT_MAX_TEXT_CHARACTERS) {
                    DiagnosticObserverStatus.recordObservation(
                        packageName, eventType, contentChangeTypes, observedAtMillis,
                        null, "SOURCE_TEXT_TOO_LARGE: exceeds 100,000-character parser limit"
                    )
                    null
                } else {
                    processObservedText(packageName, eventType, contentChangeTypes, observedAtMillis, sourceText)
                }
                }
            }
        } catch (_: RuntimeException) {
            DiagnosticObserverStatus.recordObservation(
                packageName, eventType, contentChangeTypes, observedAtMillis,
                null, "SOURCE_READ_OR_PARSE_FAILED; EVENT_TEXT_NOT_READ"
            )
            null
        } finally {
            releaseSourceNode(source)
        }
    }

    private fun recordEventTextFallback(
        event: AccessibilityEvent, packageName: String?, eventType: Int,
        contentChangeTypes: Int, observedAtMillis: Long, sourceFailure: String, sourceIsEditable: Boolean
    ): CommandParseResult? {
        val eventText = DiagnosticEventTextReader.singleTextPayload(event, sourceIsEditable)
        if (eventText == null) {
            DiagnosticObserverStatus.recordObservation(packageName, eventType, contentChangeTypes, observedAtMillis,
                null, "$sourceFailure; EVENT_TEXT_UNAVAILABLE_OR_AMBIGUOUS")
            return null
        }
        if (eventText.length > ChatGptCommandEventBridge.DEFAULT_MAX_TEXT_CHARACTERS) {
            DiagnosticObserverStatus.recordObservation(packageName, eventType, contentChangeTypes, observedAtMillis,
                eventText, "EVENT_TEXT_TOO_LARGE: exceeds 100,000-character parser limit")
            return null
        }
        return processObservedText(
            packageName, eventType, contentChangeTypes, observedAtMillis, eventText,
            prefix = "EVENT_TEXT_FALLBACK ($sourceFailure)"
        )
    }
    private fun processObservedText(
        packageName: String?,
        eventType: Int,
        contentChangeTypes: Int,
        observedAtMillis: Long,
        text: CharSequence,
        prefix: String? = null
    ): CommandParseResult? {
        val envelope = commandBridge.recognizeEnvelope(
            packageName = packageName,
            eventType = eventType,
            contentChangeTypes = contentChangeTypes,
            sourceText = text,
            masterEnabled = true,
            disclosureAccepted = true,
            observedAtMillis = observedAtMillis
        )
        val parsed = envelope?.command
        var outcome = describeResult(parsed)
        if (parsed is CommandParseResult.Recognized &&
            parsed.action == ShouterAction.INSERT_ACTIVATION_TEXT && envelope != null
        ) {
            val execution = effectCoordinator.process(envelope)
            val insertion = (execution.result as? ShouterEffectResult.ComposerInsertionRequested)?.outcome
                ?: ComposerRequestOutcome.FAILED
            outcome += "; COMPOSER_INSERTION: $insertion"
        }
        if (prefix != null) outcome = "$prefix: $outcome"
        DiagnosticObserverStatus.recordObservation(
            packageName, eventType, contentChangeTypes, observedAtMillis, text, outcome
        )
        return parsed
    }

    private fun describeResult(result: CommandParseResult?): String = when (result) {
        null -> "NOT_PROCESSED"
        CommandParseResult.NoCommand -> "NO_COMMAND"
        is CommandParseResult.Rejected -> "REJECTED: ${result.reason}"
        is CommandParseResult.Recognized -> "RECOGNIZED: ${result.commandToken}"
    }

    @Suppress("DEPRECATION")
    private fun releaseSourceNode(node: AccessibilityNodeInfo) {
        node.recycle()
    }

    override fun onInterrupt() {
        // No ongoing interaction or captured content to interrupt.
    }

    override fun onUnbind(intent: Intent?): Boolean {
        DiagnosticObserverStatus.serviceConnected = false
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        eventRateLimiter.reset()
        DiagnosticObserverStatus.serviceConnected = false
        super.onDestroy()
    }

    companion object {
        private const val MIN_EVENT_INTERVAL_MILLIS = 500L
    }
}

/** Process-local counters and a strictly bounded, in-memory observation log. */
object DiagnosticObserverStatus {
    @Volatile var serviceConnected: Boolean = false
        internal set
    @Volatile var matchingEvents: Long = 0
        private set
    @Volatile var ignoredEvents: Long = 0
        private set
    @Volatile var throttledEvents: Long = 0
        private set
    @Volatile var activationCommandsRecognized: Long = 0
        private set
    @Volatile var notifyOwnerCommandsRecognized: Long = 0
        private set
    @Volatile var notifyButContinueCommandsRecognized: Long = 0
        private set

    @Volatile var matchingChromeEvents: Long = 0
        private set

    private val observations = mutableListOf<DiagnosticObservation>()

    @Synchronized
    fun observationsSnapshot(): List<DiagnosticObservation> = observations.toList()

    @Synchronized
    fun recordObservation(
        packageName: String?,
        eventType: Int,
        contentChangeTypes: Int,
        observedAtMillis: Long,
        sourceText: CharSequence?,
        outcome: String
    ) {
        val originalLength = sourceText?.length ?: 0
        val truncated = originalLength > MAX_RECORDED_TEXT_CHARACTERS
        val capturedText = sourceText?.let {
            if (truncated) it.subSequence(0, MAX_RECORDED_TEXT_CHARACTERS).toString()
            else it.toString()
        }
        observations += DiagnosticObservation(
            packageName = packageName ?: "unknown",
            eventType = eventType,
            contentChangeTypes = contentChangeTypes,
            observedAtMillis = observedAtMillis,
            sourceText = capturedText,
            textTruncated = truncated,
            outcome = outcome
        )
        while (observations.size > MAX_OBSERVATIONS) observations.removeAt(0)
    }

    @Synchronized
    fun clearHistory() {
        observations.clear()
        matchingEvents = 0
        matchingChromeEvents = 0
        ignoredEvents = 0
        throttledEvents = 0
        activationCommandsRecognized = 0
        notifyOwnerCommandsRecognized = 0
        notifyButContinueCommandsRecognized = 0
    }

    private const val MAX_OBSERVATIONS = 100
    private const val MAX_RECORDED_TEXT_CHARACTERS = 100_000

    @Synchronized
    internal fun recordMatchingEvent(packageName: String?) {
        when (packageName) {
            DiagnosticObservationGate.CHATGPT_PACKAGE -> matchingEvents++
            DiagnosticObservationGate.CHROME_PACKAGE -> matchingChromeEvents++
        }
    }

    @Synchronized
    internal fun recordIgnored() {
        ignoredEvents++
    }

    @Synchronized
    internal fun recordThrottled() {
        throttledEvents++
    }

    @Synchronized
    internal fun recordRecognizedCommand(action: ShouterAction) {
        when (action) {
            ShouterAction.INSERT_ACTIVATION_TEXT -> activationCommandsRecognized++
            ShouterAction.NOTIFY_OWNER -> notifyOwnerCommandsRecognized++
            ShouterAction.NOTIFY_BUT_CONTINUE -> notifyButContinueCommandsRecognized++
        }
    }
}

data class DiagnosticObservation(
    val packageName: String,
    val eventType: Int,
    val contentChangeTypes: Int,
    val observedAtMillis: Long,
    val sourceText: String?,
    val textTruncated: Boolean,
    val outcome: String
)

/** Pure gate to make the fail-closed eligibility rule unit-testable. */
internal object DiagnosticObservationGate {
    fun preferencesAllowObservation(
        readMasterEnabled: () -> Boolean,
        readDisclosureAccepted: () -> Boolean
    ): Boolean = try {
        readMasterEnabled() && readDisclosureAccepted()
    } catch (_: RuntimeException) {
        false
    }

    fun accepts(
        masterEnabled: Boolean,
        disclosureAccepted: Boolean,
        eventPackageName: String?
    ): Boolean =
        masterEnabled &&
            disclosureAccepted &&
            eventPackageName in ALLOWED_PACKAGES

    const val CHATGPT_PACKAGE = "com.openai.chatgpt"
    const val CHROME_PACKAGE = "com.android.chrome"
    val ALLOWED_PACKAGES = setOf(CHATGPT_PACKAGE, CHROME_PACKAGE)
}
