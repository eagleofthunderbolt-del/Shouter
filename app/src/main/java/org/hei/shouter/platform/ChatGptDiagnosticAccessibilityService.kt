package org.hei.shouter.platform

import android.accessibilityservice.AccessibilityService
import android.content.Intent
import android.view.accessibility.AccessibilityEvent

/**
 * Metadata-only diagnostic integration.
 *
 * This service deliberately cannot retrieve window content. It never reads event text,
 * source nodes, active windows, node descriptions, or conversation content.
 */
class ChatGptDiagnosticAccessibilityService : AccessibilityService() {
    private lateinit var preferences: ShouterRuntimePreferences

    override fun onServiceConnected() {
        super.onServiceConnected()
        try {
            preferences = ShouterRuntimePreferences(this)
            DiagnosticObserverStatus.serviceConnected = true
        } catch (_: RuntimeException) {
            // A broken preference store must never leave the observer marked as connected.
            DiagnosticObserverStatus.serviceConnected = false
        }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (!::preferences.isInitialized) {
            DiagnosticObserverStatus.recordIgnored()
            return
        }

        // Read both gates before inspecting any event properties. Any storage failure denies.
        val eligible = DiagnosticObservationGate.preferencesAllowObservation(
            readMasterEnabled = { preferences.masterEnabled() },
            readDisclosureAccepted = { preferences.accessibilityDisclosureAccepted() }
        )
        if (!eligible) {
            DiagnosticObserverStatus.recordIgnored()
            return
        }

        val packageName = try {
            event?.packageName?.toString()
        } catch (_: RuntimeException) {
            null
        }
        if (!DiagnosticObservationGate.accepts(
                masterEnabled = true,
                disclosureAccepted = true,
                eventPackageName = packageName
            )
        ) {
            DiagnosticObserverStatus.recordIgnored()
            return
        }

        // Intentionally metadata only. No event text or AccessibilityNodeInfo is accessed.
        DiagnosticObserverStatus.recordChatGptEvent()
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

/** Process-local diagnostics only. No conversation data or event text is retained. */
object DiagnosticObserverStatus {
    @Volatile var serviceConnected: Boolean = false
        internal set
    @Volatile var matchingEvents: Long = 0
        private set
    @Volatile var ignoredEvents: Long = 0
        private set

    @Synchronized
    internal fun recordChatGptEvent() {
        matchingEvents++
    }

    @Synchronized
    internal fun recordIgnored() {
        ignoredEvents++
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
