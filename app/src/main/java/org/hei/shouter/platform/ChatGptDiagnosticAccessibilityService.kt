package org.hei.shouter.platform

import android.accessibilityservice.AccessibilityService
import android.content.Intent
import android.view.accessibility.AccessibilityEvent
import org.hei.shouter.core.CommandDefinition
import org.hei.shouter.core.CommandParseResult
import org.hei.shouter.core.ShouterAction
import org.hei.shouter.core.ShouterCommandParser

/**
 * Minimal text-only command observer.
 *
 * It reads one bounded text value carried by a ChatGPT text-change event and passes that
 * value directly to the shared parser. It never retrieves windows or AccessibilityNodeInfo,
 * traverses a hierarchy, combines separate events, or retains conversation text.
 *
 * Recognized commands are diagnostic-only in this build. Real notifications and composer
 * insertion remain disconnected.
 */
class ChatGptDiagnosticAccessibilityService : AccessibilityService() {
    private lateinit var preferences: ShouterRuntimePreferences

    private val commandBridge by lazy {
        ChatGptCommandEventBridge(
            parser = ShouterCommandParser(
                listOf(
                    CommandDefinition("Shouter-ImDeactivating", ShouterAction.INSERT_ACTIVATION_TEXT),
                    CommandDefinition("Shouter-NotifyOwner", ShouterAction.NOTIFY_OWNER),
                    CommandDefinition("Shouter-NotifyButContinue", ShouterAction.NOTIFY_BUT_CONTINUE)
                )
            ),
            expectedPackage = DiagnosticObservationGate.CHATGPT_PACKAGE,
            expectedEventType = AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED
        )
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        try {
            preferences = ShouterRuntimePreferences(this)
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

        // Read both gates before inspecting event metadata or text. Any storage failure denies.
        val eligible = DiagnosticObservationGate.preferencesAllowObservation(
            readMasterEnabled = { preferences.masterEnabled() },
            readDisclosureAccepted = { preferences.accessibilityDisclosureAccepted() }
        )
        if (!eligible) {
            DiagnosticObserverStatus.recordIgnored()
            return
        }

        val packageName: String?
        val eventType: Int
        try {
            packageName = event.packageName?.toString()
            eventType = event.eventType
        } catch (_: RuntimeException) {
            DiagnosticObserverStatus.recordIgnored()
            return
        }

        if (!DiagnosticObservationGate.accepts(
                masterEnabled = true,
                disclosureAccepted = true,
                eventPackageName = packageName
            ) || eventType != AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED
        ) {
            DiagnosticObserverStatus.recordIgnored()
            return
        }

        DiagnosticObserverStatus.recordChatGptEvent()
        val result = try {
            commandBridge.recognize(
                packageName = packageName,
                eventType = eventType,
                eventText = event.text,
                masterEnabled = true,
                disclosureAccepted = true
            )
        } catch (_: RuntimeException) {
            DiagnosticObserverStatus.recordIgnored()
            return
        }

        if (result is CommandParseResult.Recognized) {
            DiagnosticObserverStatus.recordRecognizedCommand(result.action)
        }
    }

    override fun onInterrupt() {
        // No ongoing interaction or captured content to interrupt.
    }

    override fun onUnbind(intent: Intent?): Boolean {
        DiagnosticObserverStatus.serviceConnected = false
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        DiagnosticObserverStatus.serviceConnected = false
        super.onDestroy()
    }
}

/** Process-local counters only. No command payload or conversation text is retained. */
object DiagnosticObserverStatus {
    @Volatile var serviceConnected: Boolean = false
        internal set
    @Volatile var matchingEvents: Long = 0
        private set
    @Volatile var ignoredEvents: Long = 0
        private set
    @Volatile var activationCommandsRecognized: Long = 0
        private set
    @Volatile var notifyOwnerCommandsRecognized: Long = 0
        private set
    @Volatile var notifyButContinueCommandsRecognized: Long = 0
        private set

    @Synchronized
    internal fun recordChatGptEvent() {
        matchingEvents++
    }

    @Synchronized
    internal fun recordIgnored() {
        ignoredEvents++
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
            eventPackageName == CHATGPT_PACKAGE

    const val CHATGPT_PACKAGE = "com.openai.chatgpt"
}
