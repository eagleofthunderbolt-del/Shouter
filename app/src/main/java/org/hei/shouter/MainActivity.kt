package org.hei.shouter

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.ViewGroup
import android.view.accessibility.AccessibilityManager
import android.accessibilityservice.AccessibilityServiceInfo
import android.widget.Button
import android.widget.CheckBox
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import org.hei.shouter.platform.ChatGptAccessibilityService
import org.hei.shouter.platform.OwnerNotificationDelivery
import org.hei.shouter.platform.ShouterRuntimePreferences

/** Owner control surface for the integrated Shouter Android runtime. */
class MainActivity : Activity() {
    private lateinit var preferences: ShouterRuntimePreferences
    private lateinit var masterSwitch: Switch
    private lateinit var autoFollowChoices: RadioGroup
    private lateinit var status: TextView
    private lateinit var accessibilityConsent: CheckBox
    private var updatingControls = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        preferences = ShouterRuntimePreferences(this).also { it.migrateLegacyStateIfNeeded() }
        OwnerNotificationDelivery(this).clearLegacyPayloadNotificationOnce()
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(28, 32, 28, 28)
            layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        }
        content.addView(TextView(this).apply { text = "Shouter"; textSize = 30f })
        content.addView(TextView(this).apply {
            text = "Command handling and separately configured Auto Follow for ChatGPT Android. Auto Follow runs only while master is ON."
            textSize = 15f
            setPadding(0, 8, 0, 24)
        })
        masterSwitch = Switch(this).apply {
            text = "Shouter master"
            textSize = 19f
            setOnCheckedChangeListener { _, checked ->
                if (!updatingControls) {
                    if (checked && !preferences.accessibilityDisclosureAccepted()) {
                        updatingControls = true
                        masterSwitch.isChecked = false
                        updatingControls = false
                        Toast.makeText(this@MainActivity, "Review and accept the Accessibility disclosure first.", Toast.LENGTH_LONG).show()
                    } else {
                        preferences.setMasterEnabled(checked)
                        refreshStatus()
                    }
                }
            }
        }
        content.addView(masterSwitch)
        content.addView(TextView(this).apply {
            text = "Auto Follow is independent. Choose its initial preference explicitly."
            textSize = 15f
            setPadding(0, 18, 0, 6)
        })
        autoFollowChoices = RadioGroup(this).apply {
            orientation = RadioGroup.VERTICAL
            val on = RadioButton(this@MainActivity).apply { id = ID_AUTO_FOLLOW_ON; text = "Auto Follow ON" }
            val off = RadioButton(this@MainActivity).apply { id = ID_AUTO_FOLLOW_OFF; text = "Auto Follow OFF" }
            addView(on)
            addView(off)
            setOnCheckedChangeListener { _, checkedId ->
                if (!updatingControls) {
                    when (checkedId) {
                        ID_AUTO_FOLLOW_ON -> preferences.setAutoFollowEnabled(true)
                        ID_AUTO_FOLLOW_OFF -> preferences.setAutoFollowEnabled(false)
                    }
                    refreshStatus()
                }
            }
        }
        content.addView(autoFollowChoices)
        status = TextView(this).apply { textSize = 15f; setPadding(0, 18, 0, 20) }
        content.addView(status)
        content.addView(TextView(this).apply {
            text = "Accessibility disclosure"
            textSize = 18f
            setPadding(0, 20, 0, 8)
        })
        content.addView(TextView(this).apply {
            text = "When you accept this disclosure, enable the Shouter Accessibility service in Android Settings, and turn Shouter master ON, Shouter will inspect visible ChatGPT Android conversation text to recognize the exact commands described above. If an activation command is recognized, it inserts the fixed text into the currently focused ChatGPT composer without sending it. If Auto Follow is enabled, it scrolls the ChatGPT conversation as new content appears. A NotifyOwner command displays a generic Android notification that does not include conversation or command content. Shouter processes this content on this device and does not store or transmit captured conversation text. It does not inspect other apps or password fields. Turning Shouter master OFF stops window inspection and all Shouter actions; disabling the Android Accessibility service stops its event access."
            textSize = 13f
        })
        accessibilityConsent = CheckBox(this).apply {
            text = "I have read and consent to this Accessibility access and use."
            isChecked = preferences.accessibilityDisclosureAccepted()
            setOnCheckedChangeListener { _, checked ->
                preferences.setAccessibilityDisclosureAccepted(checked)
                refreshStatus()
            }
        }
        content.addView(accessibilityConsent)
        content.addView(Button(this).apply {
            text = "Open Android Accessibility Settings"
            setOnClickListener {
                if (!preferences.accessibilityDisclosureAccepted()) {
                    Toast.makeText(this@MainActivity, "Accept the disclosure before enabling the service.", Toast.LENGTH_LONG).show()
                } else {
                    startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                }
            }
        })
        content.addView(Button(this).apply {
            text = "Grant notification permission"
            setOnClickListener {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                    checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
                ) requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), REQUEST_NOTIFICATIONS)
                else refreshStatus()
            }
        })
        content.addView(TextView(this).apply {
            text = "Shouter reads visible ChatGPT Android content only while master is ON. Commands must be standalone lines beginning exactly with > //Shouter-. A snapshot containing multiple active commands is rejected. Composer insertion never sends the message."
            textSize = 13f
            setPadding(0, 20, 0, 0)
        })
        setContentView(ScrollView(this).apply { addView(content) })
        refreshStatus()
    }

    override fun onResume() { super.onResume(); refreshStatus() }

    private fun refreshStatus() {
        updatingControls = true
        masterSwitch.isChecked = preferences.masterEnabled()
        autoFollowChoices.check(
            when {
                !preferences.autoFollowConfigured() -> -1
                preferences.autoFollowEnabled() -> ID_AUTO_FOLLOW_ON
                else -> ID_AUTO_FOLLOW_OFF
            }
        )
        updatingControls = false
        val accessibilityOn = isChatGptObserverEnabled()
        val notificationsAllowed = Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
        status.text = buildString {
            append("Master: "); append(if (preferences.masterEnabled()) "ON" else "OFF")
            append("\nAuto Follow: ")
            append(if (!preferences.autoFollowConfigured()) "not chosen" else if (preferences.autoFollowEnabled()) "ON" else "OFF")
            append("\nAccessibility consent: "); append(if (preferences.accessibilityDisclosureAccepted()) "accepted" else "not accepted")
            append("\nChatGPT observer: "); append(if (accessibilityOn) "enabled" else "not enabled")
            append("\nNotifications: "); append(if (notificationsAllowed) "permission granted" else "permission not granted")
        }
    }

    private fun isChatGptObserverEnabled(): Boolean {
        val manager = getSystemService(ACCESSIBILITY_SERVICE) as AccessibilityManager
        return manager.getEnabledAccessibilityServiceList(AccessibilityServiceInfo.FEEDBACK_ALL_MASK).any { info ->
            info.resolveInfo.serviceInfo.packageName == packageName &&
                info.resolveInfo.serviceInfo.name == ChatGptAccessibilityService::class.java.name
        }
    }

    companion object {
        private const val REQUEST_NOTIFICATIONS = 41
        private const val ID_AUTO_FOLLOW_ON = 4102
        private const val ID_AUTO_FOLLOW_OFF = 4103
    }
}
