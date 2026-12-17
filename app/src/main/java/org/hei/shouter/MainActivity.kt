package org.hei.shouter

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.os.Bundle
import android.provider.Settings
import android.view.ViewGroup
import android.widget.Button
import android.widget.CheckBox
import android.widget.Toast
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import java.text.DateFormat
import java.util.Date
import org.hei.shouter.platform.DiagnosticObserverStatus
import org.hei.shouter.platform.ShouterRuntimePreferences

/** Owner settings surface. Accessibility permission is always enabled manually by the Owner. */
class MainActivity : Activity() {
    private lateinit var preferences: ShouterRuntimePreferences
    private lateinit var master: Switch
    private lateinit var autoFollow: RadioGroup
    private lateinit var consent: CheckBox
    private lateinit var status: TextView
    private lateinit var integrationStatus: TextView
    private var rendering = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        preferences = ShouterRuntimePreferences(this)
        val migration = preferences.migrateLegacyStateIfNeeded()

        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(28, 32, 28, 28)
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }
        content.addView(TextView(this).apply { text = "Shouter"; textSize = 30f })
        content.addView(TextView(this).apply {
            text = "Owner controls"
            textSize = 18f
            setPadding(0, 4, 0, 20)
        })

        master = Switch(this).apply {
            id = R.id.master_switch
            text = "Shouter master"
            textSize = 18f
            setOnCheckedChangeListener { _, enabled ->
                if (!rendering) {
                    val result = runCatching { preferences.setMasterEnabled(enabled) }
                    if (result.isSuccess) renderControls()
                    else {
                        renderControls()
                        showError(result.exceptionOrNull()?.message)
                    }
                }
            }
        }
        content.addView(master)

        content.addView(TextView(this).apply {
            text = "Auto Follow"
            textSize = 18f
            setPadding(0, 22, 0, 4)
        })
        content.addView(TextView(this).apply {
            text = "Choose ON or OFF explicitly. Shouter does not guess your preference."
            textSize = 14f
        })
        autoFollow = RadioGroup(this).apply {
            id = R.id.auto_follow_group
            orientation = RadioGroup.VERTICAL
            addView(RadioButton(this@MainActivity).apply { id = R.id.auto_follow_on; text = "Auto Follow ON" })
            addView(RadioButton(this@MainActivity).apply { id = R.id.auto_follow_off; text = "Auto Follow OFF" })
            setOnCheckedChangeListener { _, checkedId ->
                if (!rendering) {
                    val result = runCatching {
                        when (checkedId) {
                            R.id.auto_follow_on -> preferences.setAutoFollowEnabled(true)
                            R.id.auto_follow_off -> preferences.setAutoFollowEnabled(false)
                        }
                    }
                    if (result.isSuccess) renderControls()
                    else {
                        renderControls()
                        showError(result.exceptionOrNull()?.message)
                    }
                }
            }
        }
        content.addView(autoFollow)

        content.addView(TextView(this).apply {
            text = "Accessibility disclosure"
            textSize = 18f
            setPadding(0, 22, 0, 6)
        })
        content.addView(TextView(this).apply {
            text = "Shouter observes text exposed by ChatGPT and Chrome Android accessibility events while master is ON and this consent remains accepted. For TYPE_WINDOW_CONTENT_CHANGED events it reads only the text of the single changed source node. Shouter skips editable source nodes for every event type. When either supported text-change event type has a source node that is available and confirmed non-editable but its text is null, it may read exactly one text item supplied by that same event. If the source node is unavailable, no event text is read. It never joins multiple event text items, traverses child nodes or siblings, reconstructs the conversation, or combines separate events. When an ImDeactivating command is recognised, Shouter uses the active window root only to locate the currently focused input in the same app that emitted the command. It checks that this input is editable, focused, and empty by reading only its text length. If the input is non-empty or cannot be verified, insertion is rejected so an existing draft is never overwritten. For an empty input, Shouter requests ACTION_SET_TEXT with the exact text Wake up and read. It does not read or store existing input text, and it never submits or sends. Text processing is limited to 100,000 characters.\n\nDiagnostics retain the latest 100 eligible observations in memory, up to 100,000 characters each. Copy diagnostics includes observed event/source text and may contain private page or conversation content. Anyone you share the copied report with can read it. Clear history erases the observation log and counters. Shouter does not write this log to disk or transmit it. Events dropped by the 50 ms rate limit are recorded as skipped, and their text is not read. A command is recognised only if its complete command line is present in one source node or one unambiguous event text item from a confirmed non-editable source. Only ImDeactivating composer insertion is connected. Notifications and Auto Follow are not connected."
            textSize = 14f
        })
        consent = CheckBox(this).apply {
            id = R.id.accessibility_consent
            text = "I have read and consent to this Accessibility use."
            setOnCheckedChangeListener { _, accepted ->
                if (!rendering) {
                    val result = runCatching { preferences.setAccessibilityDisclosureAccepted(accepted) }
                    if (result.isSuccess) renderControls()
                    else {
                        renderControls()
                        showError(result.exceptionOrNull()?.message)
                    }
                }
            }
        }
        content.addView(consent)
        content.addView(Button(this).apply {
            text = "Open Android Accessibility Settings"
            setOnClickListener {
                startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
            }
        })

        status = TextView(this).apply { textSize = 14f; setPadding(0, 24, 0, 0) }
        content.addView(status)
        integrationStatus = TextView(this).apply {
            textSize = 13f
            setPadding(0, 22, 0, 0)
        }
        content.addView(integrationStatus)
        content.addView(Button(this).apply {
            id = R.id.clear_history_button
            text = "Clear history"
            setOnClickListener {
                DiagnosticObserverStatus.clearHistory()
                renderControls()
                Toast.makeText(this@MainActivity, "Diagnostic history cleared", Toast.LENGTH_SHORT).show()
            }
        })
        content.addView(Button(this).apply {
            id = R.id.copy_diagnostics_button
            text = "Copy diagnostics"
            setOnClickListener {
                val report = buildDiagnosticsReport()
                val clipboard = getSystemService(CLIPBOARD_SERVICE) as ClipboardManager
                clipboard.setPrimaryClip(ClipData.newPlainText("Shouter diagnostics", report))
                Toast.makeText(this@MainActivity, "Diagnostics copied", Toast.LENGTH_SHORT).show()
            }
        })

        setContentView(ScrollView(this).apply { addView(content) })
        renderControls()
        if (migration is ShouterRuntimePreferences.MigrationResult.Failed) {
            showError("Legacy settings migration failed. Shouter remains OFF.")
        }
    }

    override fun onResume() {
        super.onResume()
        if (::preferences.isInitialized) renderControls()
    }

    private fun renderControls() {
        if (!::master.isInitialized) return
        rendering = true
        master.isChecked = preferences.masterEnabled()
        consent.isChecked = preferences.accessibilityDisclosureAccepted()
        autoFollow.check(
            when {
                !preferences.autoFollowConfigured() -> -1
                preferences.autoFollowEnabled() -> R.id.auto_follow_on
                else -> R.id.auto_follow_off
            }
        )
        status.text = buildString {
            append("Master: ")
            append(if (preferences.masterEnabled()) "ON" else "OFF")
            append("\nAuto Follow: ")
            append(
                when {
                    !preferences.autoFollowConfigured() -> "not chosen"
                    preferences.autoFollowEnabled() -> "ON"
                    else -> "OFF"
                }
            )
            append("\nAccessibility consent: ")
            append(if (preferences.accessibilityDisclosureAccepted()) "accepted" else "not accepted")
        }
        integrationStatus.text = buildString {
            append("Diagnostic service: ")
            append(if (DiagnosticObserverStatus.serviceConnected) "connected" else "not connected")
            append("\nRecent text observations: ")
            append(DiagnosticObserverStatus.observationsSnapshot().size)
            append("\nSee Copy diagnostics for the actual observed text and parser result.")
        }
        rendering = false
    }

    /** Copies a bounded in-memory observation log; entries can contain private page text. */
    private fun buildDiagnosticsReport(): String = buildString {
        appendLine("Shouter diagnostics")
        appendLine("Android: " + android.os.Build.VERSION.RELEASE + " (API " + android.os.Build.VERSION.SDK_INT + ")")
        appendLine("Device: " + android.os.Build.MANUFACTURER + " " + android.os.Build.MODEL)
        appendLine("Master: " + if (preferences.masterEnabled()) "ON" else "OFF")
        appendLine("Accessibility consent: " + if (preferences.accessibilityDisclosureAccepted()) "accepted" else "not accepted")
        val autoFollowState = if (!preferences.autoFollowConfigured()) "not chosen" else if (preferences.autoFollowEnabled()) "ON" else "OFF"
        appendLine("Auto Follow: " + autoFollowState)
        appendLine("Diagnostic service connected: " + DiagnosticObserverStatus.serviceConnected)
        appendLine()
        appendLine("OBSERVATIONS (latest 100; observed text capped at 100,000 characters each)")
        val observations = DiagnosticObserverStatus.observationsSnapshot()
        if (observations.isEmpty()) appendLine("No eligible accessibility observations recorded.")
        observations.forEachIndexed { index, observation ->
            appendLine()
            appendLine("#${index + 1} " + DateFormat.getDateTimeInstance().format(Date(observation.observedAtMillis)))
            appendLine("App package: " + observation.packageName)
            appendLine("Event type: " + eventTypeLabel(observation.eventType))
            appendLine("Content-change flags: " + contentChangeLabels(observation.contentChangeTypes))
            appendLine("Parser result: " + observation.outcome)
            appendLine("Observed text" + (if (observation.textTruncated) " (first 100,000 chars; TRUNCATED)" else "") + ":")
            appendLine(observation.sourceText ?: "<not available or not read>")
        }
        appendLine()
        appendLine("OBSERVATION SUMMARY")
        appendLine("Matching ChatGPT events: " + DiagnosticObserverStatus.matchingEvents)
        appendLine("Matching Chrome events: " + DiagnosticObserverStatus.matchingChromeEvents)
        appendLine("Ignored events: " + DiagnosticObserverStatus.ignoredEvents)
        appendLine("Rate-limited events: " + DiagnosticObserverStatus.throttledEvents)
        appendLine("Recognized ImDeactivating: " + DiagnosticObserverStatus.activationCommandsRecognized)
        appendLine("Recognized NotifyOwner: " + DiagnosticObserverStatus.notifyOwnerCommandsRecognized)
        appendLine("Recognized NotifyButContinue: " + DiagnosticObserverStatus.notifyButContinueCommandsRecognized)
        appendLine()
        appendLine("Privacy: this copied report contains observed event/source text and may include private content.")
        appendLine("The in-app observation log is memory-only, bounded to 100 entries, and cleared by Clear history.")
    }

    private fun eventTypeLabel(value: Int): String =
        when (value) {
            android.view.accessibility.AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED ->
                "TYPE_WINDOW_CONTENT_CHANGED ($value)"
            android.view.accessibility.AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED ->
                "TYPE_VIEW_TEXT_CHANGED ($value)"
            else -> value.toString()
        }

    private fun contentChangeLabels(value: Int): String =
        if (value and android.view.accessibility.AccessibilityEvent.CONTENT_CHANGE_TYPE_TEXT != 0) {
            "CONTENT_CHANGE_TYPE_TEXT ($value)"
        } else value.toString()

    private fun showError(message: String?) {
        if (::status.isInitialized) status.text = "Could not save setting: ${message ?: "unknown error"}"
    }
}
