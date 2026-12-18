package org.hei.shouter

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.pm.PackageManager
import android.os.Build
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.content.ComponentName
import android.net.Uri
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.Toast
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.Switch
import android.widget.TextView
import java.text.DateFormat
import java.util.Date
import org.hei.shouter.platform.DiagnosticObserverStatus
import org.hei.shouter.platform.FailureDiagnosticArchive
import org.hei.shouter.platform.ConversationHistoryRecorder
import org.hei.shouter.platform.ShouterRuntimePreferences

/** Owner settings surface. Accessibility permission is always enabled manually by the Owner. */
class MainActivity : Activity() {
    private lateinit var preferences: ShouterRuntimePreferences
    private lateinit var master: Switch
    private lateinit var autoFollow: RadioGroup
    private lateinit var status: TextView
    private lateinit var integrationStatus: TextView
    private lateinit var capSlider: SeekBar
    private lateinit var delaySlider: SeekBar
    private lateinit var frequencySlider: SeekBar
    private lateinit var failureArchiveCapSlider: SeekBar
    private lateinit var capValue: TextView
    private lateinit var delayValue: TextView
    private lateinit var frequencyValue: TextView
    private lateinit var failureArchiveCapValue: TextView
    private lateinit var activationTextEditor: EditText
    private lateinit var backgroundReadinessStatus: TextView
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

        content.addView(TextView(this).apply { text = "Tuning controls"; textSize = 20f; setPadding(0, 24, 0, 8) })
        content.addView(TextView(this).apply { text = "Adjust these sliders. Values are saved automatically."; textSize = 14f })
        val capPair = addSlider(content, "Diagnostic cap", "Maximum diagnostic entries kept (50–1,000).", 50, 1000, 10, preferences.observationCap(), { "$it entries" }) { value ->
            runCatching { preferences.setObservationCap(value) }.onFailure { showError(it.message) }
        }
        capSlider = capPair.first
        capValue = capPair.second
        val delayPair = addSlider(content, "Diagnostic delay", "Minimum time between saved diagnostic entries.", 0, 5000, 100, preferences.diagnosticDelayMillis(), { if (it == 0) "No delay" else "$it ms" }) { value ->
            runCatching { preferences.setDiagnosticDelayMillis(value) }.onFailure { showError(it.message) }
        }
        delaySlider = delayPair.first
        delayValue = delayPair.second
        val frequencyPair = addSlider(content, "Accessibility frequency", "Maximum accessibility events Shouter processes each second.", 1, 30, 1, preferences.accessibilityEventsPerSecond(), { "$it events/second" }) { value ->
            runCatching { preferences.setAccessibilityEventsPerSecond(value) }.onFailure { showError(it.message) }
        }
        frequencySlider = frequencyPair.first
        frequencyValue = frequencyPair.second

        val failureCapPair = addSlider(content, "Saved failure archive cap", "Maximum failures preserved on disk, independently of the live diagnostic log (50–1,000).", 50, 1000, 10, preferences.failureArchiveCap(), { "$it records" }) { value ->
            runCatching { preferences.setFailureArchiveCap(value) }.onFailure { showError(it.message) }
        }
        failureArchiveCapSlider = failureCapPair.first
        failureArchiveCapValue = failureCapPair.second

        content.addView(TextView(this).apply {
            text = "Reaction text"
            textSize = 20f
            setPadding(0, 24, 0, 6)
        })
        content.addView(TextView(this).apply {
            text = "Text Shouter inserts and sends after detecting //Shouter-ImDeactivating or //Shouter-NotifyButContinue."
            textSize = 14f
        })
        activationTextEditor = EditText(this).apply {
            setText(preferences.activationText())
            minLines = 2
            maxLines = 5
            gravity = android.view.Gravity.TOP or android.view.Gravity.START
            inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE or android.text.InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            setSelection(text.length)
        }
        content.addView(activationTextEditor)
        content.addView(Button(this).apply {
            text = "Save reaction text"
            setOnClickListener {
                runCatching { preferences.setActivationText(activationTextEditor.text.toString()) }
                    .onSuccess {
                        Toast.makeText(this@MainActivity, "Reaction text saved", Toast.LENGTH_SHORT).show()
                    }
                    .onFailure { showError(it.message) }
            }
        })

        content.addView(Button(this).apply {
            text = "Open Android Accessibility Settings"
            setOnClickListener {
                startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
            }
        })
        content.addView(TextView(this).apply {
            text = "Background readiness"
            textSize = 20f
            setPadding(0, 24, 0, 6)
        })
        content.addView(TextView(this).apply {
            text = "Checks the Android settings Shouter can verify. Samsung's Unrestricted battery mode and Never sleeping apps list are not exposed through a reliable public Android API, so those need a manual check."
            textSize = 14f
        })
        backgroundReadinessStatus = TextView(this).apply {
            textSize = 14f
            setPadding(0, 12, 0, 12)
            setTextIsSelectable(true)
        }
        content.addView(backgroundReadinessStatus)
        content.addView(Button(this).apply {
            text = "Refresh background readiness"
            setOnClickListener { refreshBackgroundReadiness() }
        })
        content.addView(Button(this).apply {
            text = "Open Shouter battery settings"
            setOnClickListener {
                startActivity(
                    Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS)
                        .setData(Uri.parse("package:$packageName"))
                )
                Toast.makeText(
                    this@MainActivity,
                    "In App info, open Battery and choose Unrestricted.",
                    Toast.LENGTH_LONG
                ).show()
            }
        })
        content.addView(Button(this).apply {
            text = "How to add Shouter to Never sleeping apps"
            setOnClickListener {
                AlertDialog.Builder(this@MainActivity)
                    .setTitle("Samsung background settings")
                    .setMessage(
                        "On Samsung Android 12:\n\n" +
                        "1. Open Settings > Battery and device care > Battery.\n" +
                        "2. Open Background usage limits.\n" +
                        "3. Open Never sleeping apps.\n" +
                        "4. Add Shouter.\n\n" +
                        "Also open Settings > Apps > Shouter > Battery and select Unrestricted. " +
                        "Menu names can vary by One UI version."
                    )
                    .setPositiveButton("Open Settings") { _, _ ->
                        startActivity(Intent(Settings.ACTION_SETTINGS))
                    }
                    .setNegativeButton("Close", null)
                    .show()
            }
        })
        content.addView(Button(this).apply {
            text = "Open Android battery optimization settings"
            setOnClickListener {
                runCatching { startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)) }
                    .onFailure { showError(it.message) }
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
            text = "View saved conversation history"
            setOnClickListener { showConversationHistoryPicker() }
        })
        content.addView(Button(this).apply {
            text = "View recognized command history"
            setOnClickListener { showCommandHistory() }
        })
        content.addView(Button(this).apply {
            text = "View saved failure records"
            setOnClickListener { showFailureArchive() }
        })
        content.addView(Button(this).apply {
            text = "Clear saved failure records"
            setOnClickListener {
                FailureDiagnosticArchive.clear(this@MainActivity)
                Toast.makeText(this@MainActivity, "Saved failure archive cleared", Toast.LENGTH_SHORT).show()
                renderControls()
            }
        })
        content.addView(Button(this).apply {
            id = R.id.clear_history_button
            text = "Clear diagnostic history"
            setOnClickListener {
                DiagnosticObserverStatus.clearHistory()
                renderControls()
                Toast.makeText(this@MainActivity, "Diagnostic history cleared; conversation files were kept", Toast.LENGTH_SHORT).show()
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
        refreshBackgroundReadiness()
    }

    private fun refreshBackgroundReadiness() {
        if (!::backgroundReadinessStatus.isInitialized) return
        val accessibilityEnabled = accessibilityServiceEnabled()
        val batteryExempt = runCatching {
            (getSystemService(POWER_SERVICE) as PowerManager)
                .isIgnoringBatteryOptimizations(packageName)
        }.getOrDefault(false)
        val serviceConnected = DiagnosticObserverStatus.serviceConnected
        val coreReady = accessibilityEnabled && batteryExempt
        val manufacturer = Build.MANUFACTURER.ifBlank { "This device" }
        backgroundReadinessStatus.text = buildString {
            append(if (coreReady) "ANDROID-EXPOSED CHECKS: READY" else "ANDROID-EXPOSED CHECKS: ACTION NEEDED")
            append("\n\n")
            append(if (accessibilityEnabled) "✓" else "✗")
            append(" Accessibility service enabled: ")
            append(if (accessibilityEnabled) "yes" else "no")
            append("\n")
            append(if (serviceConnected) "✓" else "!")
            append(" Accessibility process: ")
            append(if (serviceConnected) "connected now" else "not currently connected")
            append("\n")
            append(if (batteryExempt) "✓" else "✗")
            append(" Android battery-optimization exemption: ")
            append(if (batteryExempt) "enabled" else "not enabled")
            append("\n! ")
            append(manufacturer)
            append(" Unrestricted battery mode: verify manually in App info > Battery")
            append("\n! ")
            append(manufacturer)
            append(" Never sleeping apps list: verify manually in Battery > Background usage limits")
            append("\n")
            append(if (preferences.masterEnabled()) "✓" else "!")
            append(" Shouter master switch: ")
            append(if (preferences.masterEnabled()) "ON" else "OFF")
            append("\n\n")
            append(
                if (coreReady) {
                    "The settings Android exposes are configured. Keep the two manufacturer-specific settings above enabled for stronger background reliability."
                } else {
                    "Enable the missing accessibility or battery-optimization setting using the buttons below, then return here and refresh."
                }
            )
            append("\n\n")
            append("The live process check is only a snapshot. Android may reconnect the accessibility service after a process restart.")
            append("\nForce stop is different: Android blocks automatic restart until you launch Shouter again.")
        }
    }

    private fun renderControls() {
        if (!::master.isInitialized) return
        rendering = true
        master.isChecked = preferences.masterEnabled()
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
        }
        integrationStatus.text = buildString {
            append("Accessibility service enabled: ")
            append(if (accessibilityServiceEnabled()) "yes" else "no")
            append("\nDiagnostic service process: ")
            append(if (DiagnosticObserverStatus.serviceConnected) "connected" else "not connected / reconnecting")
            append("\nBattery optimization ignored: ")
            append(if ((getSystemService(POWER_SERVICE) as PowerManager).isIgnoringBatteryOptimizations(packageName)) "yes" else "no")
            append("\nRecent observations: ")
            append(DiagnosticObserverStatus.observationsSnapshot().size)
            append("\nSaved failure records: ")
            append(FailureDiagnosticArchive.snapshot(this@MainActivity).size)
            append("\nConversation history folder: ")
            append(ConversationHistoryRecorder(this@MainActivity).historyDirectory().absolutePath)
            append("\nHistory is stored locally in separate ChatGPT Android and Chrome files.")
        }
        if (::capSlider.isInitialized) capSlider.progress = preferences.observationCap() - 50
        if (::delaySlider.isInitialized) delaySlider.progress = preferences.diagnosticDelayMillis() / 100
        if (::frequencySlider.isInitialized) frequencySlider.progress = preferences.accessibilityEventsPerSecond() - 1
        if (::failureArchiveCapSlider.isInitialized) failureArchiveCapSlider.progress = (preferences.failureArchiveCap() - 50) / 10
        if (::capValue.isInitialized) capValue.text = "${preferences.observationCap()} entries"
        if (::delayValue.isInitialized) delayValue.text = if (preferences.diagnosticDelayMillis() == 0) "No delay" else "${preferences.diagnosticDelayMillis()} ms"
        if (::frequencyValue.isInitialized) frequencyValue.text = "${preferences.accessibilityEventsPerSecond()} events/second"
        if (::failureArchiveCapValue.isInitialized) failureArchiveCapValue.text = "${preferences.failureArchiveCap()} records"
        if (::activationTextEditor.isInitialized && !activationTextEditor.hasFocus()) {
            activationTextEditor.setText(preferences.activationText())
            activationTextEditor.setSelection(activationTextEditor.text.length)
        }
        rendering = false
    }

    private fun addSlider(
        parent: LinearLayout, heading: String, explanation: String,
        min: Int, max: Int, step: Int, initial: Int,
        display: (Int) -> String, onValueChanged: (Int) -> Unit
    ): Pair<SeekBar, TextView> {
        parent.addView(TextView(this).apply { text = heading; textSize = 17f; setPadding(0, 18, 0, 2) })
        parent.addView(TextView(this).apply { text = explanation; textSize = 13f })
        val value = TextView(this).apply { text = display(initial); textSize = 14f; setPadding(0, 2, 0, 0) }
        parent.addView(value)
        val slider = SeekBar(this).apply {
            this.max = (max - min) / step
            progress = (initial - min) / step
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                    val selected = min + progress * step
                    value.text = display(selected)
                    if (fromUser && !rendering) onValueChanged(selected)
                }
                override fun onStartTrackingTouch(seekBar: SeekBar?) {}
                override fun onStopTrackingTouch(seekBar: SeekBar?) {}
            })
        }
        parent.addView(slider)
        return slider to value
    }

    private fun showCommandHistory() {
        val records = DiagnosticObserverStatus.commandExecutionsSnapshot()
        val report = buildString {
            appendLine("Shouter recognized command history")
            appendLine("Retained: ${records.size} / ${preferences.observationCap()}")
            records.forEachIndexed { index, record ->
                appendLine()
                appendLine("#${index + 1} ID: ${record.executionId}")
                appendLine("Recognized: " + DateFormat.getDateTimeInstance().format(Date(record.recognizedAtMillis)))
                if (record.updatedAtMillis != record.recognizedAtMillis) {
                    appendLine("Last update: " + DateFormat.getDateTimeInstance().format(Date(record.updatedAtMillis)))
                }
                appendLine("Command: //${record.commandToken}")
                appendLine("App package: ${record.packageName}")
                appendLine("Event type: ${eventTypeLabel(record.eventType)}")
                appendLine("Window ID: ${record.windowId}")
                appendLine("Status: ${record.status}")
            }
        }
        val textView = TextView(this).apply {
            text = if (records.isEmpty()) "No commands have been recognized in this service session." else report
            textSize = 13f
            setTextIsSelectable(true)
            setPadding(20, 16, 20, 16)
            typeface = android.graphics.Typeface.MONOSPACE
        }
        val scrollView = ScrollView(this).apply {
            addView(textView)
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                (resources.displayMetrics.density * 520).toInt()
            )
        }
        AlertDialog.Builder(this)
            .setTitle("Recognized command history")
            .setView(scrollView)
            .setPositiveButton("Close", null)
            .setNeutralButton("Copy") { _, _ ->
                val clipboard = getSystemService(CLIPBOARD_SERVICE) as ClipboardManager
                clipboard.setPrimaryClip(ClipData.newPlainText("Shouter command history", report))
                Toast.makeText(this, "Command history copied", Toast.LENGTH_SHORT).show()
            }
            .show()
    }

    private fun showFailureArchive() {
        val records = FailureDiagnosticArchive.snapshot(this@MainActivity)
        val report = buildString {
            appendLine("Shouter saved failure archive")
            appendLine("Retained: ${records.size} / ${preferences.failureArchiveCap()}")
            records.forEachIndexed { index, observation ->
                appendLine()
                appendLine("#${index + 1} " + DateFormat.getDateTimeInstance().format(Date(observation.observedAtMillis)))
                appendLine("App package: " + observation.packageName)
                appendLine("Event type: " + eventTypeLabel(observation.eventType))
                appendLine("Content-change flags: " + contentChangeLabels(observation.contentChangeTypes))
                appendLine("Text source: " + (observation.textSource ?: "not available"))
                appendLine("Failure: " + observation.outcome)
                appendLine("Text read (last 4,000 characters):")
                appendLine(observation.textPreview ?: "<no text available>")
            }
        }
        val textView = TextView(this).apply {
            text = if (records.isEmpty()) "No failures have been archived yet." else report
            textSize = 13f
            setTextIsSelectable(true)
            setPadding(20, 16, 20, 16)
            typeface = android.graphics.Typeface.MONOSPACE
        }
        val scrollView = ScrollView(this).apply {
            addView(textView)
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                (resources.displayMetrics.density * 520).toInt()
            )
        }
        AlertDialog.Builder(this)
            .setTitle("Saved failure records")
            .setView(scrollView)
            .setPositiveButton("Close", null)
            .setNeutralButton("Copy") { _, _ ->
                val clipboard = getSystemService(CLIPBOARD_SERVICE) as ClipboardManager
                clipboard.setPrimaryClip(ClipData.newPlainText("Shouter failure archive", report))
                Toast.makeText(this, "Failure archive copied", Toast.LENGTH_SHORT).show()
            }
            .show()
    }

    private fun showConversationHistoryPicker() {
        val directory = ConversationHistoryRecorder(this).historyDirectory()
        val files = listOf(
            "ChatGPT Android" to java.io.File(directory, "chatgpt-android-history.txt"),
            "ChatGPT in Chrome" to java.io.File(directory, "chatgpt-chrome-history.txt")
        )
        AlertDialog.Builder(this)
            .setTitle("Saved conversation history")
            .setItems(files.map { (label, _) -> label }.toTypedArray()) { _, which ->
                val (label, file) = files[which]
                showConversationHistory(label, file)
            }
            .setNegativeButton("Close", null)
            .show()
    }

    private fun showConversationHistory(label: String, file: java.io.File) {
        val history = runCatching {
            if (file.isFile) file.readText() else ""
        }.getOrElse {
            showError("Could not read conversation history: ${it.message}")
            return
        }
        val displayText = if (history.isBlank()) {
            "No conversation history has been saved for this app yet."
        } else {
            history
        }
        val textView = TextView(this).apply {
            text = displayText
            textSize = 14f
            setTextIsSelectable(true)
            setPadding(20, 16, 20, 16)
            typeface = android.graphics.Typeface.MONOSPACE
        }
        val scrollView = ScrollView(this).apply {
            addView(textView)
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                (resources.displayMetrics.density * 520).toInt()
            )
        }
        AlertDialog.Builder(this)
            .setTitle(label)
            .setView(scrollView)
            .setPositiveButton("Close", null)
            .setNeutralButton("Copy") { _, _ ->
                val clipboard = getSystemService(CLIPBOARD_SERVICE) as ClipboardManager
                clipboard.setPrimaryClip(ClipData.newPlainText("$label history", history))
                Toast.makeText(this, "Conversation history copied", Toast.LENGTH_SHORT).show()
            }
            .show()
    }

    /** Copies a bounded in-memory recognition-result log; raw page text is never retained. */
    private fun buildDiagnosticsReport(): String = buildString {
        appendLine("Shouter diagnostics")
        appendLine("Android: " + android.os.Build.VERSION.RELEASE + " (API " + android.os.Build.VERSION.SDK_INT + ")")
        appendLine("Device: " + android.os.Build.MANUFACTURER + " " + android.os.Build.MODEL)
        appendLine("Master: " + if (preferences.masterEnabled()) "ON" else "OFF")
        val autoFollowState = if (!preferences.autoFollowConfigured()) "not chosen" else if (preferences.autoFollowEnabled()) "ON" else "OFF"
        appendLine("Auto Follow: " + autoFollowState)
        appendLine("Accessibility service enabled in Android settings: " + accessibilityServiceEnabled())
        appendLine("Diagnostic service process connected: " + DiagnosticObserverStatus.serviceConnected)
        appendLine("Battery optimization ignored: " + (getSystemService(POWER_SERVICE) as PowerManager).isIgnoringBatteryOptimizations(packageName))
        appendLine("Background readiness:")
        appendLine(if (accessibilityServiceEnabled()) "Accessibility enabled: yes" else "Accessibility enabled: no")
        appendLine(if (DiagnosticObserverStatus.serviceConnected) "Accessibility process: connected" else "Accessibility process: not connected at report time")
        appendLine("Manufacturer-specific Unrestricted battery mode: manual verification required")
        appendLine("Manufacturer-specific Never sleeping apps list: manual verification required")
        appendLine("Force-stop limitation: Android prevents automatic restart until the user launches the app again.")
        appendLine("Diagnostic cap: " + preferences.observationCap())
        appendLine("Failure archive cap: " + preferences.failureArchiveCap())
        appendLine("Saved failure records: " + FailureDiagnosticArchive.snapshot(this@MainActivity).size)
        appendLine("Diagnostic delay: " + preferences.diagnosticDelayMillis() + " ms")
        appendLine("Accessibility frequency: " + preferences.accessibilityEventsPerSecond() + " events/second")
        appendLine()
        appendLine("OBSERVATIONS (latest entries; includes bounded text read previews)")
        val observations = DiagnosticObserverStatus.observationsSnapshot()
        if (observations.isEmpty()) appendLine("No eligible accessibility observations recorded.")
        observations.forEachIndexed { index, observation ->
            appendLine()
            appendLine("#${index + 1} " + DateFormat.getDateTimeInstance().format(Date(observation.observedAtMillis)))
            appendLine("App package: " + observation.packageName)
            appendLine("Event type: " + eventTypeLabel(observation.eventType))
            appendLine("Content-change flags: " + contentChangeLabels(observation.contentChangeTypes))
            appendLine("Text source: " + (observation.textSource ?: "not available"))
            appendLine("Parser result: " + observation.outcome)
            appendLine("Text read (last 4,000 characters):")
            appendLine(observation.textPreview ?: "<no text available>")
        }
        appendLine()
        appendLine("RECOGNIZED COMMAND EXECUTION HISTORY (metadata only; current service session)")
        val commandRecords = DiagnosticObserverStatus.commandExecutionsSnapshot()
        appendLine("Retained: ${commandRecords.size} / ${preferences.observationCap()}")
        commandRecords.forEachIndexed { index, record ->
            appendLine()
            appendLine("#${index + 1} ID: ${record.executionId}")
            appendLine("Recognized: " + DateFormat.getDateTimeInstance().format(Date(record.recognizedAtMillis)))
            appendLine("Command: //${record.commandToken}")
            appendLine("App package: ${record.packageName}")
            appendLine("Window ID: ${record.windowId}")
            if (record.updatedAtMillis != record.recognizedAtMillis) {
                appendLine("Last update: " + DateFormat.getDateTimeInstance().format(Date(record.updatedAtMillis)))
            }
            appendLine("Status: ${record.status}")
        }
        appendLine()
        appendLine("SAVED FAILURE ARCHIVE (persistent across process restarts)")
        val failures = FailureDiagnosticArchive.snapshot(this@MainActivity)
        appendLine("Retained: ${failures.size} / ${preferences.failureArchiveCap()}")
        failures.forEachIndexed { index, failure ->
            appendLine()
            appendLine("#${index + 1} " + DateFormat.getDateTimeInstance().format(Date(failure.observedAtMillis)))
            appendLine("App package: " + failure.packageName)
            appendLine("Failure: " + failure.outcome)
            appendLine("Text source: " + (failure.textSource ?: "not available"))
            appendLine(failure.textPreview ?: "<no text available>")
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
        appendLine("Diagnostics retain up to 4,000 trailing characters of text read per observation, bounded by the observation cap.")
        appendLine("Text previews are kept in memory only, included when you copy diagnostics, and are not written to conversation history or transmitted by Shouter.")
        appendLine("Clear diagnostic history erases only the live in-memory log. Saved failure records are stored locally on disk until cleared or trimmed by their own cap.")
    }

    private fun accessibilityServiceEnabled(): Boolean {
        val component = ComponentName(
            this,
            org.hei.shouter.platform.ChatGptDiagnosticAccessibilityService::class.java
        )
        val enabled = Settings.Secure.getString(
            contentResolver,
            Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
        ) ?: return false
        return enabled.split(':').any { entry ->
            ComponentName.unflattenFromString(entry.trim()) == component
        }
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
