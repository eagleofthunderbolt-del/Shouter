package org.hei.shouter

import android.Manifest
import android.app.Activity
import android.content.pm.PackageManager
import android.os.Build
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
            text = "Shouter observes text exposed by ChatGPT and Chrome Android accessibility events while Master is ON and this consent remains accepted. It reads text from one changed source node, or parses the text items supplied by the same supported event independently when source text is unavailable. Items are never joined and separate events are never combined. It does not manually walk child nodes or siblings or reconstruct conversations. The only targeted accessibility lookup is for the exact Context window full and New chat labels described below. Observed source text and each event text item are temporarily retained in the latest 1,000 in-memory observations, up to 100,000 characters per item. Copy diagnostics includes this text. It may contain private messages, page contents, or personal information. It is not written to disk or transmitted by Shouter; clear history or close the process to clear the in-memory log.\n\nFor the exact Shouter-ImDeactivating command only, Shouter locates the focused input in the same app that emitted the command. It reads the focused input's text length only and proceeds only when the input is editable, focused, and empty. It inserts exactly Wake up and read, then automatically invokes that input's IME editor action to attempt sending. Existing composer text is never read, retained, or overwritten. If insertion is rejected, sending is not attempted. The IME action may be unavailable or behave differently across apps; diagnostics report the action result, not proof of delivery.\n\nNotifyOwner and NotifyButContinue post Android notifications using the command payload. NotifyOwner turns Master OFF after the notification attempt, even if Android denies or the attempt fails. NotifyButContinue leaves Master ON. Android notification permission may be requested by the Owner using the Enable notifications button; Shouter does not silently request it. Auto Follow is not connected.\n\nWhen the active ChatGPT or Chrome window exposes the exact Context window full notice and exactly one clickable New chat control, Shouter clicks that control once for that notice. It uses the event's own app window (including a specific window in split-screen) and targeted accessibility text lookup for those two labels only; it does not use screen coordinates or click an ambiguous target.\n\nDiagnostics retain at most 1,000 observations in memory, including the observed text (up to 100,000 characters per item). Copy diagnostics places that text on the clipboard, so review it before sharing. The log is not written to disk or transmitted by Shouter. Clear history erases the log and counters. Events dropped by the 50 ms rate limit are recorded as skipped without reading their text. A command is recognized only when its complete command line appears in one changed source node or one item from a single event. Multiple distinct recognized commands in one event are rejected as ambiguous."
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
        content.addView(Button(this).apply {
            text = "Enable notifications"
            setOnClickListener {
                if (Build.VERSION.SDK_INT >= 33 &&
                    checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
                ) {
                    requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), REQUEST_NOTIFICATIONS)
                } else {
                    startActivity(
                        Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                            .putExtra(Settings.EXTRA_APP_PACKAGE, packageName)
                    )
                }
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

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQUEST_NOTIFICATIONS) {
            Toast.makeText(
                this,
                if (grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED)
                    "Notifications enabled" else "Notifications not granted",
                Toast.LENGTH_SHORT
            ).show()
            renderControls()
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
            append("\nRecent observations: ")
            append(DiagnosticObserverStatus.observationsSnapshot().size)
            append("\nCopy diagnostics includes observed text; review carefully before sharing.")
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
        appendLine("OBSERVATIONS (latest 1,000; captured source text and event text items)")
        val observations = DiagnosticObserverStatus.observationsSnapshot()
        if (observations.isEmpty()) appendLine("No eligible accessibility observations recorded.")
        observations.forEachIndexed { index, observation ->
            appendLine()
            appendLine("#${index + 1} " + DateFormat.getDateTimeInstance().format(Date(observation.observedAtMillis)))
            appendLine("App package: " + observation.packageName)
            appendLine("Event type: " + eventTypeLabel(observation.eventType))
            appendLine("Content-change flags: " + contentChangeLabels(observation.contentChangeTypes))
            appendLine("Parser result: " + observation.outcome)
            if (observation.observedTexts.isEmpty()) {
                appendLine("Observed text: unavailable or not read")
            } else {
                observation.observedTexts.forEachIndexed { textIndex, observedText ->
                    appendLine("Observed text item ${textIndex + 1}:")
                    appendLine(observedText)
                }
            }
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
        appendLine("Temporary development capture: observed text is retained in memory in the latest 1,000 observations, up to 100,000 characters per item.")
        appendLine("Copy diagnostics includes captured text and copies it to the clipboard. It may contain private content; inspect before sharing.")
        appendLine("Shouter does not write this observation log to disk or transmit it. Clear history clears it; process termination also clears it.")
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

    private companion object { const val REQUEST_NOTIFICATIONS = 7302 }

    private fun showError(message: String?) {
        if (::status.isInitialized) status.text = "Could not save setting: ${message ?: "unknown error"}"
    }
}
