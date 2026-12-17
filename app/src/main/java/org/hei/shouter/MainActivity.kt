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
            text = "Shouter recognises explicit commands in text exposed by ChatGPT's Android accessibility events. It reads only the text of the single changed source node, with a 100,000-character limit, while master is ON and this consent remains accepted. It does not retrieve the window root, traverse child nodes, reconstruct the conversation, combine separate events, store conversation text, or transmit it. A command is recognised only if its complete command line is present in that one node.\n\nCurrent diagnostic build: the service listens for ChatGPT window-content-changed events marked as text changes. It processes at most one eligible event every 500 ms (two per second), before obtaining the source node. Events inside that interval are dropped and counted; a command may therefore be missed during rapid interface updates. Android also applies a 500 ms event notification timeout. Source-node text is read transiently and passed directly to the shared command parser. Only diagnostic counters are retained. The Clear history button resets these counters; no command or conversation history is stored. Notifications, composer insertion, and Auto Follow are not connected."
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
            append("\nMatching ChatGPT events this process: ")
            append(DiagnosticObserverStatus.matchingEvents)
            append("\nMatching Chrome events this process: ")
            append(DiagnosticObserverStatus.matchingChromeEvents)
            append("\nIgnored events this process: ")
            append(DiagnosticObserverStatus.ignoredEvents)
            append("\nRate-limited events this process: ")
            append(DiagnosticObserverStatus.throttledEvents)
            append("\nRecognized ImDeactivating: ")
            append(DiagnosticObserverStatus.activationCommandsRecognized)
            append("\nRecognized NotifyOwner: ")
            append(DiagnosticObserverStatus.notifyOwnerCommandsRecognized)
            append("\nRecognized NotifyButContinue: ")
            append(DiagnosticObserverStatus.notifyButContinueCommandsRecognized)
            append("\nEvent text is transient; no conversation text is stored or transmitted.")
        }
        rendering = false
    }

    /** Shareable settings and counters only. Captured conversation text is never included. */
    private fun buildDiagnosticsReport(): String = buildString {
        appendLine("Shouter diagnostics")
        appendLine("Android: " + android.os.Build.VERSION.RELEASE + " (API " + android.os.Build.VERSION.SDK_INT + ")")
        appendLine("Device: " + android.os.Build.MANUFACTURER + " " + android.os.Build.MODEL)
        appendLine("Master: " + if (preferences.masterEnabled()) "ON" else "OFF")
        appendLine("Accessibility consent: " + if (preferences.accessibilityDisclosureAccepted()) "accepted" else "not accepted")
        val autoFollowState = if (!preferences.autoFollowConfigured()) "not chosen" else if (preferences.autoFollowEnabled()) "ON" else "OFF"
        appendLine("Auto Follow: " + autoFollowState)
        appendLine("Diagnostic service connected: " + DiagnosticObserverStatus.serviceConnected)
        appendLine("Matching ChatGPT events: " + DiagnosticObserverStatus.matchingEvents)
        appendLine("Matching Chrome events: " + DiagnosticObserverStatus.matchingChromeEvents)
        appendLine("Ignored events: " + DiagnosticObserverStatus.ignoredEvents)
        appendLine("Rate-limited events: " + DiagnosticObserverStatus.throttledEvents)
        appendLine("Recognized ImDeactivating: " + DiagnosticObserverStatus.activationCommandsRecognized)
        appendLine("Recognized NotifyOwner: " + DiagnosticObserverStatus.notifyOwnerCommandsRecognized)
        appendLine("Recognized NotifyButContinue: " + DiagnosticObserverStatus.notifyButContinueCommandsRecognized)
        appendLine("Captured conversation text is not included.")
    }

    private fun showError(message: String?) {
        if (::status.isInitialized) status.text = "Could not save setting: ${message ?: "unknown error"}"
    }
}
