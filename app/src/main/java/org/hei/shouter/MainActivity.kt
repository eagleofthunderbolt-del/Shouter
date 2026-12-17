package org.hei.shouter

import android.app.Activity
import android.os.Bundle
import android.view.ViewGroup
import android.widget.CheckBox
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import org.hei.shouter.platform.ShouterRuntimePreferences

/** Owner settings surface. Platform observation is deliberately not wired in this increment. */
class MainActivity : Activity() {
    private lateinit var preferences: ShouterRuntimePreferences
    private lateinit var master: Switch
    private lateinit var autoFollow: RadioGroup
    private lateinit var consent: CheckBox
    private lateinit var status: TextView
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
            orientation = RadioGroup.VERTICAL
            addView(RadioButton(this@MainActivity).apply { id = ID_AUTO_FOLLOW_ON; text = "Auto Follow ON" })
            addView(RadioButton(this@MainActivity).apply { id = ID_AUTO_FOLLOW_OFF; text = "Auto Follow OFF" })
            setOnCheckedChangeListener { _, checkedId ->
                if (!rendering) {
                    val result = runCatching {
                        when (checkedId) {
                            ID_AUTO_FOLLOW_ON -> preferences.setAutoFollowEnabled(true)
                            ID_AUTO_FOLLOW_OFF -> preferences.setAutoFollowEnabled(false)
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
            text = "The future ChatGPT Android observer will inspect visible conversation text only while Shouter master is ON. It will recognize explicit Shouter commands, place the exact text “Wake up and read” in the composer without sending it, and optionally follow new content. NotifyOwner will display its validated parenthesized payload as a local notification. Captured conversation text will not be stored or transmitted by Shouter."
            textSize = 14f
        })
        consent = CheckBox(this).apply {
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

        status = TextView(this).apply { textSize = 14f; setPadding(0, 24, 0, 0) }
        content.addView(status)
        content.addView(TextView(this).apply {
            text = "Integration status: settings and durable preferences only. ChatGPT observation, Android notifications, and composer insertion are not connected in this build."
            textSize = 13f
            setPadding(0, 22, 0, 0)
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
                preferences.autoFollowEnabled() -> ID_AUTO_FOLLOW_ON
                else -> ID_AUTO_FOLLOW_OFF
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
        rendering = false
    }

    private fun showError(message: String?) {
        if (::status.isInitialized) status.text = "Could not save setting: ${message ?: "unknown error"}"
    }

    companion object {
        private const val ID_AUTO_FOLLOW_ON = 5101
        private const val ID_AUTO_FOLLOW_OFF = 5102
    }
}
