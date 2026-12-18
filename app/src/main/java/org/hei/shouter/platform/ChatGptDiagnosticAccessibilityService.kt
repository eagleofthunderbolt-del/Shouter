package org.hei.shouter.platform

import android.accessibilityservice.AccessibilityService
import android.content.Intent
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import org.hei.shouter.core.CommandDefinition
import org.hei.shouter.core.CommandParseResult
import org.hei.shouter.core.ShouterAction
import org.hei.shouter.core.ShouterCommandParser

/**
 * Minimal text-only command recognizer.
 *
 * It reads text from one changed source node, or one text item from that same
 * event when source text is unavailable. It does not inspect or interact with
 * editable fields, modify the composer, or send messages.
 */
class ChatGptDiagnosticAccessibilityService : AccessibilityService() {
    private lateinit var preferences: ShouterRuntimePreferences
    private val eventRateLimiter = DiagnosticEventRateLimiter(MIN_EVENT_INTERVAL_MILLIS)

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

        if (!DiagnosticObservationGate.accepts(true, true, packageName) ||
            !DiagnosticEventTextReader.acceptsEvent(eventType, contentChangeTypes)
        ) {
            DiagnosticObserverStatus.recordIgnored()
            return
        }

        DiagnosticObserverStatus.recordMatchingEvent(packageName)
        val observedAt = System.currentTimeMillis()
        if (!eventRateLimiter.tryAcquire(android.os.SystemClock.elapsedRealtime())) {
            DiagnosticObserverStatus.recordThrottled()
            DiagnosticObserverStatus.recordObservation(
                packageName, eventType, contentChangeTypes, observedAt,
                "SKIPPED: 50 ms rate limit; source text was not read"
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
            return recordEventTextFallback(
                event, packageName, eventType, contentChangeTypes,
                observedAtMillis, "SOURCE_ACCESS_FAILED"
            )
        }
        if (source == null) {
            return recordEventTextFallback(
                event, packageName, eventType, contentChangeTypes,
                observedAtMillis, "SOURCE_UNAVAILABLE"
            )
        }
        return try {
            val sourceText = source.text
            if (sourceText == null) {
                recordEventTextFallback(
                    event, packageName, eventType, contentChangeTypes,
                    observedAtMillis, "SOURCE_TEXT_NULL"
                )
            } else if (sourceText.length > ChatGptCommandEventBridge.DEFAULT_MAX_TEXT_CHARACTERS) {
                DiagnosticObserverStatus.recordObservation(
                    packageName, eventType, contentChangeTypes, observedAtMillis,
                     "SOURCE_TEXT_TOO_LARGE: exceeds 100,000-character parser limit"
                )
                null
            } else {
                processObservedText(packageName, eventType, contentChangeTypes, observedAtMillis, sourceText)
            }
        } catch (_: RuntimeException) {
            recordEventTextFallback(
                event, packageName, eventType, contentChangeTypes,
                observedAtMillis, "SOURCE_TEXT_READ_FAILED"
            )
        } finally {
            releaseSourceNode(source)
        }
    }

    private fun recordEventTextFallback(
        event: AccessibilityEvent,
        packageName: String?,
        eventType: Int,
        contentChangeTypes: Int,
        observedAtMillis: Long,
        sourceFailure: String
    ): CommandParseResult? {
        val eventTexts = DiagnosticEventTextReader.textPayloads(event)
        if (eventTexts.isEmpty()) {
            DiagnosticObserverStatus.recordObservation(
                packageName, eventType, contentChangeTypes, observedAtMillis,
                "$sourceFailure; EVENT_TEXT_EMPTY"
            )
            return null
        }

        val parsedResults = mutableListOf<CommandParseResult>()
        var oversizedItems = 0
        eventTexts.forEach { item ->
            if (item.length > ChatGptCommandEventBridge.DEFAULT_MAX_TEXT_CHARACTERS) {
                oversizedItems++
            } else {
                parseObservedText(
                    packageName, eventType, contentChangeTypes, observedAtMillis, item
                )?.let(parsedResults::add)
            }
        }

        val recognized = parsedResults
            .filterIsInstance<CommandParseResult.Recognized>()
            .distinctBy { Triple(it.commandToken, it.action, it.payload) }

        val outcome = when {
            recognized.size == 1 ->
                "EVENT_TEXT_ITEMS (${eventTexts.size}; parsed independently): " +
                    describeResult(recognized.single())
            recognized.size > 1 ->
                "EVENT_TEXT_ITEMS_AMBIGUOUS: ${recognized.size} different commands recognized"
            oversizedItems == eventTexts.size ->
                "EVENT_TEXT_ITEMS_TOO_LARGE: all ${eventTexts.size} items exceed 100,000 characters"
            else -> {
                val rejected = parsedResults.filterIsInstance<CommandParseResult.Rejected>().firstOrNull()
                "$sourceFailure; EVENT_TEXT_ITEMS_NO_COMMAND (items=${eventTexts.size}, oversized=$oversizedItems)" +
                    (rejected?.let { "; ${describeResult(it)}" } ?: "")
            }
        }
        DiagnosticObserverStatus.recordObservation(
            packageName, eventType, contentChangeTypes, observedAtMillis, outcome
        )
        return recognized.singleOrNull()
    }

    private fun processObservedText(
        packageName: String?,
        eventType: Int,
        contentChangeTypes: Int,
        observedAtMillis: Long,
        text: CharSequence,
        prefix: String? = null
    ): CommandParseResult? {
        val parsed = parseObservedText(
            packageName, eventType, contentChangeTypes, observedAtMillis, text
        )
        var outcome = describeResult(parsed)
        if (prefix != null) outcome = "$prefix: $outcome"
        // Parse the event text in memory, then discard it. Diagnostics retain no message content.
        DiagnosticObserverStatus.recordObservation(
            packageName, eventType, contentChangeTypes, observedAtMillis, outcome
        )
        return parsed
    }

    private fun parseObservedText(
        packageName: String?,
        eventType: Int,
        contentChangeTypes: Int,
        observedAtMillis: Long,
        text: CharSequence
    ): CommandParseResult? = commandBridge.recognizeEnvelope(
        packageName = packageName,
        eventType = eventType,
        contentChangeTypes = contentChangeTypes,
        sourceText = text,
        masterEnabled = true,
        disclosureAccepted = true,
        observedAtMillis = observedAtMillis
    )?.command
    private fun describeResult(result: CommandParseResult?): String = when (result) {
        null -> "NOT_PROCESSED"
        CommandParseResult.NoCommand -> "NO_COMMAND"
        is CommandParseResult.Rejected -> "REJECTED: ${result.reason}"
        is CommandParseResult.Recognized -> "RECOGNIZED: ${result.commandToken}"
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

    companion object {
        private const val MIN_EVENT_INTERVAL_MILLIS = 50L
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
        packageName: String?, eventType: Int, contentChangeTypes: Int,
        observedAtMillis: Long, outcome: String
    ) {
        // Event text is parser input only; never retain it in diagnostic history.
        observations += DiagnosticObservation(
            packageName ?: "unknown", eventType, contentChangeTypes,
            observedAtMillis, outcome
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

    @Synchronized
    internal fun recordMatchingEvent(packageName: String?) {
        when (packageName) {
            DiagnosticObservationGate.CHATGPT_PACKAGE -> matchingEvents++
            DiagnosticObservationGate.CHROME_PACKAGE -> matchingChromeEvents++
        }
    }

    @Synchronized
    internal fun recordIgnored() { ignoredEvents++ }

    @Synchronized
    internal fun recordThrottled() { throttledEvents++ }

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
    val outcome: String
)

/** Pure gate to make the fail-closed eligibility rule unit-testable. */
internal object DiagnosticObservationGate {
    fun preferencesAllowObservation(
        readMasterEnabled: () -> Boolean,
        readDisclosureAccepted: () -> Boolean
    ): Boolean = try { readMasterEnabled() && readDisclosureAccepted() } catch (_: RuntimeException) { false }

    fun accepts(masterEnabled: Boolean, disclosureAccepted: Boolean, eventPackageName: String?): Boolean =
        masterEnabled && disclosureAccepted && eventPackageName in ALLOWED_PACKAGES

    const val CHATGPT_PACKAGE = "com.openai.chatgpt"
    const val CHROME_PACKAGE = "com.android.chrome"
    val ALLOWED_PACKAGES = setOf(CHATGPT_PACKAGE, CHROME_PACKAGE)
}
