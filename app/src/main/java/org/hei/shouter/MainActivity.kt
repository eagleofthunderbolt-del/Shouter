package org.hei.shouter

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.provider.Settings
import android.view.ViewGroup
import android.widget.Button
import android.widget.CheckBox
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
            text = "Shouter's planned ChatGPT observer will inspect visible conversation text only while master is ON and this consent remains accepted. It will recognize explicit Shouter commands, place the exact text “Wake up and read” in the composer without sending it, and optionally follow new content. NotifyOwner will display its validated parenthesized payload as a local notification. Captured conversation text will not be stored or transmitted by Shouter.\n\nCurrent diagnostic build: while master is ON and this consent remains accepted, the service reads only a single text value attached to a ChatGPT text-change accessibility event (maximum 100,000 characters) and passes it directly to the shared command parser. It does not retrieve window or accessibility-node trees or combine text across events. The recognized command type is counted locally only; notifications, composer insertion, and Auto Follow are not connected. Event text is processed transiently and is not stored or transmitted."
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
            append("\nIgnored events this process: ")
            append(DiagnosticObserverStatus.ignoredEvents)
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

    private fun showError(message: String?) {
        if (::status.isInitialized) status.text = "Could not save setting: ${message ?: "unknown error"}"
    }
}
