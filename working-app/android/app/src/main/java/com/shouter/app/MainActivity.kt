package com.shouter.app

import android.accessibilityservice.AccessibilityServiceInfo
import android.app.Activity
import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.provider.Settings
import android.view.accessibility.AccessibilityManager
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.FileProvider
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.text.DateFormat
import java.util.Date
import java.util.UUID

class MainActivity : Activity() {
    private val uiInspectionApps = listOf(
        "GPT Android" to "com.openai.chatgpt",
        "GPT Web (Chrome)" to "com.android.chrome",
        "GPT Web (Via Browser)" to "mark.via.gp"
    )
    private lateinit var statusView: TextView
    private lateinit var detailView: TextView
    private lateinit var diagnosticsView: TextView
    private val handler = Handler(Looper.getMainLooper())
    @Volatile private var updateCheckRunning = false
    private val refresh = object : Runnable {
        override fun run() {
            renderStatus()
            handler.postDelayed(this, 1000)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val title = TextView(this).apply {
            text = "Shouter"
            textSize = 28f
            setPadding(0, 0, 0, 12)
        }
        statusView = TextView(this).apply {
            textSize = 18f
            setPadding(0, 8, 0, 16)
        }
        detailView = TextView(this).apply {
            textSize = 15f
            setPadding(0, 8, 0, 16)
        }
        diagnosticsView = TextView(this).apply { textSize = 13f; setPadding(0, 8, 0, 16) }
        val prefs = getSharedPreferences(ShouterState.PREFS, MODE_PRIVATE)
        val shouterSwitch = Switch(this).apply {
            text = "Shouter"
            isChecked = prefs.getBoolean(ShouterState.SHOUTER_ENABLED, true)
            setOnCheckedChangeListener { _, checked ->
                prefs.edit().putBoolean(ShouterState.SHOUTER_ENABLED, checked).apply()
                Toast.makeText(this@MainActivity, if (checked) "Shouter ON" else "Shouter OFF", Toast.LENGTH_SHORT).show()
                renderStatus()
            }
        }
        val autoScrollSwitch = Switch(this).apply {
            text = "Auto-scroll"
            isChecked = prefs.getBoolean(ShouterState.AUTO_SCROLL_ENABLED, true)
            setOnCheckedChangeListener { _, checked ->
                prefs.edit().putBoolean(ShouterState.AUTO_SCROLL_ENABLED, checked).apply()
                Toast.makeText(this@MainActivity, if (checked) "Auto-scroll ON" else "Auto-scroll OFF", Toast.LENGTH_SHORT).show()
            }
        }
        val activationTextHeading = TextView(this).apply {
            text = "Injection text (also used for context recovery)"
            textSize = 18f
            setPadding(0, 20, 0, 8)
        }
        val activationTextInput = EditText(this).apply {
            setText(prefs.getString(ShouterState.ACTIVATION_TEXT, ShouterState.DEFAULT_ACTIVATION_TEXT))
            hint = ShouterState.DEFAULT_ACTIVATION_TEXT
            minLines = 2
            maxLines = 4
            setSingleLine(false)
        }
        val saveActivationText = Button(this).apply {
            text = "Save injection text"
            setOnClickListener {
                val value = activationTextInput.text.toString()
                if (value.isBlank()) {
                    Toast.makeText(this@MainActivity, "Injection text cannot be empty.", Toast.LENGTH_SHORT).show()
                } else {
                    prefs.edit().putString(ShouterState.ACTIVATION_TEXT, value).apply()
                    Toast.makeText(this@MainActivity, "Injection text saved.", Toast.LENGTH_SHORT).show()
                }
            }
        }
        val enable = Button(this).apply {
            text = "Enable / check Accessibility"
            setOnClickListener {
                startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
            }
        }
        val pluginHeading = TextView(this).apply {
            text = "App plugins"
            textSize = 18f
            setPadding(0, 20, 0, 8)
        }
        val gptAndroidPlugin = Switch(this).apply {
            text = "GPT Android plugin"
            isChecked = AppPluginRegistry.isEnabled(this@MainActivity, "gpt_android")
            setOnCheckedChangeListener { _, checked ->
                AppPluginRegistry.setEnabled(this@MainActivity, "gpt_android", checked)
                Toast.makeText(this@MainActivity, if (checked) "GPT Android plugin enabled" else "GPT Android plugin disabled", Toast.LENGTH_SHORT).show()
            }
        }
        val gptWebPlugin = Switch(this).apply {
            text = "GPT Web (Chrome) plugin"
            isChecked = AppPluginRegistry.isEnabled(this@MainActivity, "gpt_web")
            setOnCheckedChangeListener { _, checked ->
                AppPluginRegistry.setEnabled(this@MainActivity, "gpt_web", checked)
                Toast.makeText(this@MainActivity, if (checked) "GPT Web plugin enabled" else "GPT Web plugin disabled", Toast.LENGTH_SHORT).show()
            }
        }
        val viaBrowserPlugin = Switch(this).apply {
            text = "GPT Web (Via Browser) plugin"
            isChecked = AppPluginRegistry.isEnabled(this@MainActivity, "via_browser")
            setOnCheckedChangeListener { _, checked ->
                AppPluginRegistry.setEnabled(this@MainActivity, "via_browser", checked)
                Toast.makeText(this@MainActivity, if (checked) "Via Browser plugin enabled" else "Via Browser plugin disabled", Toast.LENGTH_SHORT).show()
            }
        }
        val batteryButton = Button(this).apply {
            text = "Allow unrestricted battery"
            setOnClickListener { requestBatteryExemption() }
        }
        val samsungNeverSleep = Button(this).apply {
            text = "Samsung: Never sleeping apps"
            setOnClickListener { showSamsungNeverSleepingHelp() }
        }
        val testPrompt = Button(this).apply {
            text = "Copy monitoring test prompt"
            setOnClickListener { copyMonitoringTestPrompt() }
        }
        val copyDiagnostics = Button(this).apply {
            text = "Copy diagnostics"
            setOnClickListener {
                val report = buildDiagnosticsReport()
                val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                clipboard.setPrimaryClip(ClipData.newPlainText("Shouter diagnostics", report))
                Toast.makeText(this@MainActivity, "Diagnostics copied. Chat text is excluded.", Toast.LENGTH_LONG).show()
            }
        }
        fun uiInspectionSection(appLabel: String, appPackage: String): LinearLayout {
            val reportView = TextView(this).apply {
                textSize = 12f
                setPadding(0, 4, 0, 8)
                text = buildUiInspectionReport(appPackage, appLabel)
            }
            val copyButton = Button(this).apply {
                text = "Copy UI Inspection"
                setOnClickListener {
                    val report = buildUiInspectionReport(appPackage, appLabel)
                    reportView.text = report
                    val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                    clipboard.setPrimaryClip(ClipData.newPlainText("Shouter UI inspection: $appLabel", report))
                    Toast.makeText(this@MainActivity, "$appLabel UI inspection copied.", Toast.LENGTH_LONG).show()
                }
            }
            return LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                addView(TextView(this@MainActivity).apply {
                    text = appLabel
                    textSize = 17f
                    setPadding(0, 12, 0, 4)
                })
                addView(reportView)
                addView(copyButton)
            }
        }
        val gptAndroidInspection = uiInspectionSection("GPT Android", "com.openai.chatgpt")
        val chromeInspection = uiInspectionSection("GPT Web in Chrome", "com.android.chrome")
        val viaInspection = uiInspectionSection("GPT Web in Via Browser", "mark.via.gp")
        val clearDiagnostics = Button(this).apply {
            text = "Clear diagnostics"
            setOnClickListener { ShouterDiagnostics.clear(this@MainActivity); renderStatus() }
        }
        val clearDeduplication = Button(this).apply {
            text = "Clear deduplication memory"
            setOnClickListener {
                val cleared = ShouterAccessibilityService.clearDeduplicationMemory()
                Toast.makeText(
                    this@MainActivity,
                    if (cleared) "Deduplication memory cleared." else "Monitoring service is not running.",
                    Toast.LENGTH_SHORT
                ).show()
            }
        }
        val checkUpdatesButton = Button(this).apply {
            text = "Check for updates"
            setOnClickListener { checkForUpdates() }
        }
        val refreshButton = Button(this).apply {
            text = "Refresh status"
            setOnClickListener { renderStatus() }
        }
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(24, 24, 24, 24)
            addView(title)
            addView(statusView)
            addView(detailView)
            addView(shouterSwitch)
            addView(autoScrollSwitch)
            addView(activationTextHeading)
            addView(activationTextInput)
            addView(saveActivationText)
            addView(enable)
            addView(pluginHeading)
            addView(gptAndroidPlugin)
            addView(gptWebPlugin)
            addView(viaBrowserPlugin)
            addView(batteryButton)
            addView(samsungNeverSleep)
            addView(testPrompt)
            addView(copyDiagnostics)
            addView(TextView(this@MainActivity).apply {
                text = "UI inspections"
                textSize = 18f
                setPadding(0, 20, 0, 8)
            })
            addView(gptAndroidInspection)
            addView(chromeInspection)
            addView(viaInspection)
            addView(clearDiagnostics)
            addView(clearDeduplication)
            addView(checkUpdatesButton)
            addView(refreshButton)
            addView(TextView(this@MainActivity).apply { text = "Recent diagnostics"; textSize = 18f; setPadding(0, 20, 0, 8) })
            addView(diagnosticsView)
        }
        setContentView(ScrollView(this).apply { addView(content) })
    }


    private fun checkForUpdates() {
        if (updateCheckRunning) return
        updateCheckRunning = true
        Toast.makeText(this, "Checking for Shouter updates...", Toast.LENGTH_SHORT).show()
        Thread {
            try {
                val api = URL("https://api.github.com/repos/eagleofthunderbolt-del/Shouter/releases/latest")
                val connection = (api.openConnection() as HttpURLConnection).apply {
                    connectTimeout = 15000
                    readTimeout = 20000
                    requestMethod = "GET"
                    setRequestProperty("Accept", "application/vnd.github+json")
                    setRequestProperty("User-Agent", "Shouter-Android-Updater")
                }
                val release = try {
                    if (connection.responseCode != HttpURLConnection.HTTP_OK) {
                        throw IllegalStateException("GitHub returned HTTP ${connection.responseCode}")
                    }
                    JSONObject(connection.inputStream.bufferedReader().use { it.readText() })
                } finally {
                    connection.disconnect()
                }

                val releaseVersion = release.optString("tag_name").removePrefix("v").trim()
                if (releaseVersion.isBlank() || compareVersions(releaseVersion, BuildConfig.VERSION_NAME) <= 0) {
                    runOnUiThread {
                        Toast.makeText(this, "Shouter is up to date.", Toast.LENGTH_LONG).show()
                    }
                    return@Thread
                }

                val assets = release.optJSONArray("assets")
                    ?: throw IllegalStateException("The latest release has no APK assets.")
                var apkUrl: String? = null
                for (index in 0 until assets.length()) {
                    val asset = assets.getJSONObject(index)
                    if (asset.optString("name") == "Shouter.apk") {
                        apkUrl = asset.optString("browser_download_url")
                        break
                    }
                }
                val downloadUrl = apkUrl
                    ?: throw IllegalStateException("The latest release does not contain Shouter.apk.")
                if (!downloadUrl.startsWith("https://github.com/")) {
                    throw IllegalStateException("The release APK URL is not a trusted GitHub download.")
                }

                val apkFile = File(cacheDir, "shouter-update.apk")
                val apkConnection = (URL(downloadUrl).openConnection() as HttpURLConnection).apply {
                    connectTimeout = 15000
                    readTimeout = 60000
                    requestMethod = "GET"
                    setRequestProperty("User-Agent", "Shouter-Android-Updater")
                }
                try {
                    if (apkConnection.responseCode != HttpURLConnection.HTTP_OK) {
                        throw IllegalStateException("APK download failed: HTTP ${apkConnection.responseCode}")
                    }
                    apkConnection.inputStream.use { input ->
                        apkFile.outputStream().use { output -> input.copyTo(output) }
                    }
                } finally {
                    apkConnection.disconnect()
                }

                val archive = packageManager.getPackageArchiveInfo(apkFile.absolutePath, 0)
                    ?: throw IllegalStateException("Downloaded file is not a valid Android APK.")
                if (archive.packageName != packageName) {
                    throw IllegalStateException("Downloaded APK is not a Shouter update.")
                }
                @Suppress("DEPRECATION")
                val downloadedVersionCode = archive.versionCode.toLong()
                @Suppress("DEPRECATION")
                val installedVersionCode = packageManager.getPackageInfo(packageName, 0).versionCode.toLong()
                if (downloadedVersionCode <= installedVersionCode) {
                    throw IllegalStateException("Release APK version code is not newer than the installed app.")
                }

                runOnUiThread {
                    AlertDialog.Builder(this)
                        .setTitle("Shouter update available")
                        .setMessage("Version $releaseVersion is available. The APK was downloaded and checked. Install it now?")
                        .setPositiveButton("Install") { _, _ -> installDownloadedUpdate() }
                        .setNegativeButton("Later", null)
                        .show()
                }
            } catch (error: Exception) {
                runOnUiThread {
                    Toast.makeText(
                        this,
                        "Update check failed: ${error.message ?: "unknown error"}",
                        Toast.LENGTH_LONG
                    ).show()
                }
            } finally {
                updateCheckRunning = false
            }
        }.start()
    }

    private fun compareVersions(first: String, second: String): Int {
        val left = first.substringBefore('-').split('.').map { it.toIntOrNull() ?: 0 }
        val right = second.substringBefore('-').split('.').map { it.toIntOrNull() ?: 0 }
        for (index in 0 until maxOf(left.size, right.size)) {
            val a = left.getOrElse(index) { 0 }
            val b = right.getOrElse(index) { 0 }
            if (a != b) return a.compareTo(b)
        }
        return 0
    }

    private fun installDownloadedUpdate() {
        val apkFile = File(cacheDir, "shouter-update.apk")
        if (!apkFile.isFile || apkFile.length() == 0L) {
            Toast.makeText(this, "No downloaded update is available. Check again.", Toast.LENGTH_LONG).show()
            return
        }
        if (android.os.Build.VERSION.SDK_INT >= 26 && !packageManager.canRequestPackageInstalls()) {
            AlertDialog.Builder(this)
                .setTitle("Allow Shouter to install updates")
                .setMessage("Android requires permission to install updates downloaded by Shouter. Enable Allow from this source, then return and tap Check for updates again.")
                .setPositiveButton("Open settings") { _, _ ->
                    startActivity(
                        Intent(
                            Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                            Uri.parse("package:$packageName")
                        )
                    )
                }
                .setNegativeButton("Cancel", null)
                .show()
            return
        }
        try {
            val apkUri = FileProvider.getUriForFile(this, "$packageName.fileprovider", apkFile)
            val installIntent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(apkUri, "application/vnd.android.package-archive")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            startActivity(installIntent)
        } catch (error: Exception) {
            Toast.makeText(this, "Could not open Android installer: ${error.message}", Toast.LENGTH_LONG).show()
        }
    }

    private fun requestBatteryExemption() {
        val powerManager = getSystemService(Context.POWER_SERVICE) as PowerManager
        if (powerManager.isIgnoringBatteryOptimizations(packageName)) {
            Toast.makeText(this, "Battery optimization is already disabled for Shouter.", Toast.LENGTH_LONG).show()
            return
        }
        try {
            startActivity(
                Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
                    data = Uri.parse("package:$packageName")
                }
            )
        } catch (_: Exception) {
            startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
        }
    }

    private fun showSamsungNeverSleepingHelp() {
        AlertDialog.Builder(this)
            .setTitle("Add Shouter to Never sleeping apps")
            .setMessage(
                "In Samsung Device Care, open Battery > Background usage limits > Never sleeping apps. " +
                    "Tap +, select Shouter, then tap Add. This Samsung list must be changed manually."
            )
            .setPositiveButton("Open Device Care") { _, _ ->
                val deviceCare = packageManager.getLaunchIntentForPackage("com.samsung.android.lool")
                if (deviceCare != null) {
                    startActivity(deviceCare)
                } else {
                    startActivity(Intent(Settings.ACTION_SETTINGS))
                }
            }
            .setNegativeButton("Close", null)
            .show()
    }

    override fun onResume() {
        super.onResume()
        renderStatus()
        handler.removeCallbacks(refresh)
        handler.post(refresh)
    }

    override fun onPause() {
        handler.removeCallbacks(refresh)
        super.onPause()
    }

    private fun copyMonitoringTestPrompt() {
        val id = UUID.randomUUID().toString()
        val command = "//Shouter-ImDeactivating id=$id"
        val prompt = "Reply with exactly this line as the final line of your response, with no changes: $command"
        val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        clipboard.setPrimaryClip(ClipData.newPlainText("Shouter monitoring test", prompt))
        Toast.makeText(this, "Test prompt copied. Paste it into GPT Android or GPT Web.", Toast.LENGTH_LONG).show()
    }

    private fun buildUiInspectionReport(packageName: String, appLabel: String): String {
        val prefs = getSharedPreferences(ShouterState.PREFS, MODE_PRIVATE)
        val report = prefs.getString(ShouterState.UI_INSPECTION_PREFIX + packageName, null)
        val missingMessage = when (packageName) {
            "com.openai.chatgpt" -> "No inspection captured yet. Open ChatGPT Android while Shouter monitoring is running."
            "com.android.chrome" -> "No inspection captured yet. Open ChatGPT in Chrome while Shouter monitoring is running."
            "mark.via.gp" -> "No inspection captured yet. Open ChatGPT in Via Browser while Shouter monitoring is running."
            else -> "No inspection captured for this app."
        }
        return buildString {
            appendLine("SHOUTER UI INSPECTION")
            appendLine("APP: $appLabel")
            appendLine("Only control metadata is collected. Accessibility node text is never included.")
            appendLine()
            append(report ?: missingMessage)
        }
    }

    private fun renderStatus() {
        val prefs = getSharedPreferences(ShouterState.PREFS, MODE_PRIVATE)
        val enabled = isShouterAccessibilityEnabled()
        val running = prefs.getBoolean(ShouterState.SERVICE_RUNNING, false)
        val androidSeen = prefs.getLong(ShouterState.GPT_ANDROID_SEEN, 0L)
        val webSeen = prefs.getLong(ShouterState.GPT_WEB_SEEN, 0L)
        val lastScan = prefs.getLong(ShouterState.LAST_SCAN, 0L)
        val lastEventApp = prefs.getString(ShouterState.LAST_EVENT_APP, "None")
        val command = prefs.getString(ShouterState.LAST_COMMAND, "No command detected yet")
        val commandApp = prefs.getString(ShouterState.LAST_COMMAND_APP, "None")
        val action = prefs.getString(ShouterState.LAST_ACTION, "No action yet")
        val events = prefs.getLong(ShouterState.SCAN_COUNT, 0L)
        val detections = prefs.getLong(ShouterState.COMMAND_COUNT, 0L)
        val powerManager = getSystemService(Context.POWER_SERVICE) as PowerManager
        val batteryUnrestricted = powerManager.isIgnoringBatteryOptimizations(packageName)

        statusView.text = buildString {
            appendLine("Accessibility permission: " + if (enabled) "ENABLED" else "DISABLED")
            appendLine("Monitoring service: " + if (running) "RUNNING" else "NOT RUNNING")
            appendLine("Battery optimization: " + if (batteryUnrestricted) "UNRESTRICTED" else "RESTRICTED")
            appendLine("Shouter: " + if (prefs.getBoolean(ShouterState.SHOUTER_ENABLED, true)) "ON" else "OFF")
            appendLine("Auto-scroll: " + if (prefs.getBoolean(ShouterState.AUTO_SCROLL_ENABLED, true)) "ON" else "OFF")
            appendLine("GPT Android: " + seenLabel(androidSeen))
            append("GPT Web (Chrome): " + seenLabel(webSeen))
        }
        detailView.text = buildString {
            appendLine("Last accessibility event: " + timeLabel(lastScan))
            appendLine("Last app observed: $lastEventApp")
            appendLine("Accessibility events processed: $events")
            appendLine("Commands detected: $detections")
            appendLine()
            appendLine("Last command: $command")
            appendLine("Command source: $commandApp")
            append("Last action: $action")
        }
        diagnosticsView.text = ShouterDiagnostics.read(this).ifBlank { "No diagnostic events recorded yet." }
    }

    private fun buildDiagnosticsReport(): String = buildString {
        appendLine("SHOUTER DIAGNOSTICS")
        appendLine("Accessibility enabled: " + isShouterAccessibilityEnabled())
        val prefs = getSharedPreferences(ShouterState.PREFS, MODE_PRIVATE)
        val powerManager = getSystemService(Context.POWER_SERVICE) as PowerManager
        appendLine("Battery optimization ignored: " + powerManager.isIgnoringBatteryOptimizations(packageName))
        appendLine("Service running: " + prefs.getBoolean(ShouterState.SERVICE_RUNNING, false))
        appendLine("Accessibility events: " + prefs.getLong(ShouterState.SCAN_COUNT, 0L))
        appendLine("Commands detected: " + prefs.getLong(ShouterState.COMMAND_COUNT, 0L))
        appendLine("Last observed app: " + prefs.getString(ShouterState.LAST_EVENT_APP, "None"))
        appendLine()
        append(ShouterDiagnostics.read(this@MainActivity).ifBlank { "No diagnostic events recorded." })
    }

    private fun seenLabel(timestamp: Long): String =
        if (timestamp == 0L) "NOT SEEN" else "SEEN at " + timeLabel(timestamp)

    private fun timeLabel(timestamp: Long): String =
        if (timestamp == 0L) "Never" else DateFormat.getTimeInstance().format(Date(timestamp))

    private fun isShouterAccessibilityEnabled(): Boolean {
        val manager = getSystemService(ACCESSIBILITY_SERVICE) as AccessibilityManager
        val expected = ComponentName(this, ShouterAccessibilityService::class.java)
            .flattenToString().lowercase()
        return manager.getEnabledAccessibilityServiceList(AccessibilityServiceInfo.FEEDBACK_ALL_MASK)
            .any { info ->
                ComponentName(
                    info.resolveInfo.serviceInfo.packageName,
                    info.resolveInfo.serviceInfo.name
                ).flattenToString().lowercase() == expected
            }
    }
}
