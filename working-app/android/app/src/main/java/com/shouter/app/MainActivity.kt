package com.shouter.app

import android.accessibilityservice.AccessibilityServiceInfo
import android.app.Activity
import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.Context
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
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
        val prefs = getSharedPreferences(ShouterState.PREFS, MODE_PRIVATE)

        val page = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(18), dp(20), dp(20))
            setBackgroundColor(uiBackgroundColor)
        }

        val title = makeText("Shouter", 30f, uiTextColor, true)
        val subtitle = makeText(
            "Monitors supported AI chats for Shouter commands",
            15f,
            uiMutedColor
        )
        page.addView(title)
        page.addView(subtitle)
        addSpace(page, 18)

        val statusCard = makeCard()
        statusView = makeText("Checking monitoring status…", 20f, uiTextColor, true)
        statusView.accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        detailView = makeText("", 14f, uiMutedColor)
        detailView.setLineSpacing(dp(3).toFloat(), 1f)
        statusCard.addView(statusView)
        addSpace(statusCard, 6)
        statusCard.addView(detailView)
        addDivider(statusCard)
        val shouterSwitch = makeSwitch(
            "Shouter monitoring",
            prefs.getBoolean(ShouterState.SHOUTER_ENABLED, true)
        ) { checked ->
            prefs.edit().putBoolean(ShouterState.SHOUTER_ENABLED, checked).apply()
            ShouterKeepAliveService.sync(this@MainActivity)
            Toast.makeText(
                this@MainActivity,
                if (checked) "Shouter monitoring is on." else "Shouter monitoring is off.",
                Toast.LENGTH_SHORT
            ).show()
            renderStatus()
        }
        statusCard.addView(shouterSwitch)
        addCard(page, statusCard)

        val permissionsCard = makeCard()
        addSectionHeader(
            permissionsCard,
            "Keep Shouter running",
            "Android needs accessibility access. Battery restrictions can also stop background monitoring."
        )
        addAction(
            permissionsCard,
            makeButton("Open accessibility settings", true) {
                startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
            }
        )
        addAction(
            permissionsCard,
            makeButton("Battery optimization settings") { requestBatteryExemption() }
        )
        addAction(
            permissionsCard,
            makeButton("Samsung background settings") { showSamsungNeverSleepingHelp() }
        )
        addCard(page, permissionsCard)

        val automationCard = makeCard()
        addSectionHeader(
            automationCard,
            "Automation",
            "Choose whether Shouter follows the conversation and what message it sends when activated."
        )
        val autoScrollSwitch = makeSwitch(
            "Automatically follow new messages",
            prefs.getBoolean(ShouterState.AUTO_SCROLL_ENABLED, true)
        ) { checked ->
            prefs.edit().putBoolean(ShouterState.AUTO_SCROLL_ENABLED, checked).apply()
            Toast.makeText(
                this@MainActivity,
                if (checked) "Auto-scroll is on." else "Auto-scroll is off.",
                Toast.LENGTH_SHORT
            ).show()
        }
        automationCard.addView(autoScrollSwitch)
        addDivider(automationCard)
        automationCard.addView(makeText("Injection message", 16f, uiTextColor, true))
        addSpace(automationCard, 4)
        automationCard.addView(
            makeText(
                "Used when a command activates a chat and when Shouter resumes after a new chat.",
                14f,
                uiMutedColor
            )
        )
        addSpace(automationCard, 10)
        val activationTextInput = EditText(this).apply {
            setText(prefs.getString(ShouterState.ACTIVATION_TEXT, ShouterState.DEFAULT_ACTIVATION_TEXT))
            hint = ShouterState.DEFAULT_ACTIVATION_TEXT
            minLines = 2
            maxLines = 4
            setSingleLine(false)
            textSize = 16f
            setTextColor(uiTextColor)
            setHintTextColor(uiMutedColor)
            setPadding(dp(14), dp(12), dp(14), dp(12))
            minHeight = dp(64)
            gravity = Gravity.TOP or Gravity.START
            background = roundedDrawable(uiInputColor, 14f, uiBorderColor)
        }
        automationCard.addView(
            activationTextInput,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        )
        addAction(
            automationCard,
            makeButton("Save injection message", true) {
                val value = activationTextInput.text.toString()
                if (value.isBlank()) {
                    Toast.makeText(
                        this@MainActivity,
                        "The injection message cannot be empty.",
                        Toast.LENGTH_SHORT
                    ).show()
                } else {
                    prefs.edit().putString(ShouterState.ACTIVATION_TEXT, value).apply()
                    Toast.makeText(
                        this@MainActivity,
                        "Injection message saved.",
                        Toast.LENGTH_SHORT
                    ).show()
                }
            }
        )
        addCard(page, automationCard)

        val memoryCard = makeCard()
        addSectionHeader(
            memoryCard,
            "Memory management",
            "Let Shouter respond to Android memory pressure by releasing its own disposable WebView cache. This does not clear other apps' data or close browser sessions."
        )
        memoryCard.addView(makeSwitch(
            "Automatic memory-pressure management",
            prefs.getBoolean(ShouterMemoryPressureManager.PREF_ENABLED, true)
        ) { checked ->
            prefs.edit().putBoolean(ShouterMemoryPressureManager.PREF_ENABLED, checked).apply()
            Toast.makeText(
                this@MainActivity,
                if (checked) "Memory-pressure management is on." else "Memory-pressure management is off.",
                Toast.LENGTH_SHORT
            ).show()
        })
        addCard(page, memoryCard)

        val appsCard = makeCard()
        addSectionHeader(
            appsCard,
            "Supported apps",
            "Turn monitoring on or off separately for each app."
        )
        val appSwitches = listOf(
            Triple("ChatGPT app", "gpt_android", AppPluginRegistry.isEnabled(this, "gpt_android")),
            Triple("ChatGPT in Chrome", "gpt_web", AppPluginRegistry.isEnabled(this, "gpt_web")),
            Triple("ChatGPT in Via Browser", "via_browser", AppPluginRegistry.isEnabled(this, "via_browser"))
        )
        appSwitches.forEachIndexed { index, item ->
            if (index > 0) addDivider(appsCard)
            appsCard.addView(makeSwitch(item.first, item.third) { checked ->
                AppPluginRegistry.setEnabled(this@MainActivity, item.second, checked)
                ShouterKeepAliveService.sync(this@MainActivity)
                Toast.makeText(
                    this@MainActivity,
                    item.first + if (checked) " enabled." else " disabled.",
                    Toast.LENGTH_SHORT
                ).show()
            })
        }
        addCard(page, appsCard)

        val internalMonitoringCard = makeCard()
        addSectionHeader(
            internalMonitoringCard,
            "Internal browser monitoring",
            "Controls command monitoring inside Shouter's own browser workspace. External app plugins above are independent."
        )
        internalMonitoringCard.addView(makeSwitch(
            "Monitor internal browser profiles",
            AppPluginRegistry.isInternalMonitoringEnabled(this)
        ) { checked ->
            getSharedPreferences(ShouterState.PREFS, MODE_PRIVATE).edit()
                .putBoolean(AppPluginRegistry.PREF_INTERNAL_MONITORING_ENABLED, checked)
                .apply()
            ShouterKeepAliveService.sync(this@MainActivity)
            Toast.makeText(
                this@MainActivity,
                if (checked) "Internal browser monitoring is on." else "Internal browser monitoring is off.",
                Toast.LENGTH_SHORT
            ).show()
        })
        addCard(page, internalMonitoringCard)

        val toolsCard = makeCard()
        addSectionHeader(
            toolsCard,
            "Quick tools",
            "Useful actions for testing and keeping Shouter up to date."
        )
        toolsCard.addView(makeText("Discord diagnostics destination", 16f, uiTextColor, true))
        addSpace(toolsCard, 4)
        toolsCard.addView(makeText(
            "Paste a Discord channel webhook once. Shouter stores it encrypted and only uploads diagnostics after an explicit command.",
            14f,
            uiMutedColor
        ))
        addSpace(toolsCard, 8)
        val discordWebhookInput = EditText(this).apply {
            hint = "https://discord.com/api/webhooks/…"
            inputType = android.text.InputType.TYPE_CLASS_TEXT or
                android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD
            setSingleLine(true)
            textSize = 14f
            setTextColor(uiTextColor)
            setHintTextColor(uiMutedColor)
            setPadding(dp(14), dp(12), dp(14), dp(12))
            background = roundedDrawable(uiInputColor, 14f, uiBorderColor)
        }
        toolsCard.addView(
            discordWebhookInput,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        )
        addAction(toolsCard, makeButton("Save Discord webhook", true) {
            try {
                DiscordDiagnostics.saveWebhookUrl(this@MainActivity, discordWebhookInput.text.toString())
                discordWebhookInput.text.clear()
                Toast.makeText(this@MainActivity, "Discord webhook saved encrypted on this device.", Toast.LENGTH_LONG).show()
                DiscordDiagnostics.retryPending(this@MainActivity)
            } catch (error: Exception) {
                Toast.makeText(this@MainActivity, error.message ?: "Invalid Discord webhook.", Toast.LENGTH_LONG).show()
            }
        })
        addSpace(toolsCard, 8)
        addAction(
            toolsCard,
            makeButton("Open browser workspace", true) {
                startActivity(Intent(this@MainActivity, BrowserWorkspaceActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT))
            }
        )
        addAction(
            toolsCard,
            makeButton("Check for updates", true) { checkForUpdates() }
        )
        addAction(
            toolsCard,
            makeButton("Copy monitoring test prompt") { copyMonitoringTestPrompt() }
        )
        addAction(
            toolsCard,
            makeButton("Copy diagnostics") {
                val report = buildDiagnosticsReport()
                val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                clipboard.setPrimaryClip(ClipData.newPlainText("Shouter diagnostics", report))
                Toast.makeText(
                    this@MainActivity,
                    "Diagnostics copied. Chat text is excluded.",
                    Toast.LENGTH_LONG
                ).show()
            }
        )
        addCard(page, toolsCard)

        val advancedCard = makeCard()
        addSectionHeader(
            advancedCard,
            "Advanced diagnostics",
            "Detailed app inspections and diagnostic history. Most people will not need these."
        )
        val advancedContent = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
        }
        val advancedToggle = makeButton("Show advanced details") {
            val expanded = advancedContent.visibility != View.VISIBLE
            advancedContent.visibility = if (expanded) View.VISIBLE else View.GONE
            (it as Button).text = if (expanded) "Hide advanced details" else "Show advanced details"
        }
        addAction(advancedCard, advancedToggle)

        advancedContent.addView(makeText("App UI inspections", 16f, uiTextColor, true))
        addSpace(advancedContent, 6)
        fun uiInspectionSection(appLabel: String, appPackage: String): LinearLayout {
            val section = makeCard()
            val reportView = makeText(buildUiInspectionReport(appPackage, appLabel), 13f, uiMutedColor)
            reportView.setTextIsSelectable(true)
            section.addView(makeText(appLabel, 15f, uiTextColor, true))
            addSpace(section, 6)
            section.addView(reportView)
            addAction(
                section,
                makeButton("Copy inspection") {
                    val report = buildUiInspectionReport(appPackage, appLabel)
                    reportView.text = report
                    val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                    clipboard.setPrimaryClip(
                        ClipData.newPlainText("Shouter UI inspection: $appLabel", report)
                    )
                    Toast.makeText(
                        this@MainActivity,
                        "$appLabel inspection copied.",
                        Toast.LENGTH_LONG
                    ).show()
                }
            )
            return section
        }
        addCard(advancedContent, uiInspectionSection("ChatGPT app", "com.openai.chatgpt"))
        addCard(advancedContent, uiInspectionSection("ChatGPT in Chrome", "com.android.chrome"))
        addCard(advancedContent, uiInspectionSection("ChatGPT in Via Browser", "mark.via.gp"))

        addSpace(advancedContent, 8)
        addAction(
            advancedContent,
            makeButton("Refresh status") { renderStatus() }
        )
        addAction(
            advancedContent,
            makeButton("Clear diagnostics") {
                ShouterDiagnostics.clear(this@MainActivity)
                renderStatus()
            }
        )
        addAction(
            advancedContent,
            makeButton("Clear deduplication memory") {
                val cleared = ShouterAccessibilityService.clearDeduplicationMemory()
                Toast.makeText(
                    this@MainActivity,
                    if (cleared) "Deduplication memory cleared." else "Monitoring service is not running.",
                    Toast.LENGTH_SHORT
                ).show()
            }
        )
        advancedContent.addView(makeText("Recent activity", 16f, uiTextColor, true))
        addSpace(advancedContent, 6)
        diagnosticsView = makeText("", 13f, uiMutedColor)
        diagnosticsView.setTextIsSelectable(true)
        advancedContent.addView(diagnosticsView)
        advancedCard.addView(advancedContent)
        addCard(page, advancedCard)

        setContentView(ScrollView(this).apply {
            isFillViewport = true
            clipToPadding = false
            addView(page)
        })
        renderStatus()
        ShouterKeepAliveService.sync(this)
    }

    private fun isDarkTheme(): Boolean =
        (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
            Configuration.UI_MODE_NIGHT_YES

    private val uiBackgroundColor: Int
        get() = if (isDarkTheme()) Color.rgb(15, 23, 42) else Color.rgb(245, 247, 251)
    private val uiSurfaceColor: Int
        get() = if (isDarkTheme()) Color.rgb(30, 41, 59) else Color.WHITE
    private val uiInputColor: Int
        get() = if (isDarkTheme()) Color.rgb(15, 23, 42) else Color.rgb(248, 250, 252)
    private val uiTextColor: Int
        get() = if (isDarkTheme()) Color.rgb(248, 250, 252) else Color.rgb(23, 32, 51)
    private val uiMutedColor: Int
        get() = if (isDarkTheme()) Color.rgb(203, 213, 225) else Color.rgb(71, 85, 105)
    private val uiBorderColor: Int
        get() = if (isDarkTheme()) Color.rgb(51, 65, 85) else Color.rgb(220, 228, 239)
    private val uiAccentColor: Int
        get() = if (isDarkTheme()) Color.rgb(96, 165, 250) else Color.rgb(37, 99, 235)
    private val uiRippleColor: Int
        get() = if (isDarkTheme()) Color.rgb(51, 65, 85) else Color.rgb(219, 234, 254)
    private val uiSuccessColor: Int
        get() = if (isDarkTheme()) Color.rgb(74, 222, 128) else Color.rgb(22, 101, 52)

    private fun dp(value: Int): Int =
        (value * resources.displayMetrics.density + 0.5f).toInt()

    private fun makeText(
        value: CharSequence,
        sizeSp: Float,
        color: Int = uiTextColor,
        bold: Boolean = false
    ): TextView = TextView(this).apply {
        text = value
        textSize = sizeSp
        setTextColor(color)
        if (bold) typeface = Typeface.DEFAULT_BOLD
        setLineSpacing(dp(2).toFloat(), 1f)
    }

    private fun roundedDrawable(
        color: Int,
        radiusDp: Float = 16f,
        strokeColor: Int? = null
    ): GradientDrawable = GradientDrawable().apply {
        setColor(color)
        cornerRadius = dp(radiusDp.toInt()).toFloat()
        if (strokeColor != null) setStroke(dp(1), strokeColor)
    }

    private fun makeCard(): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(18), dp(16), dp(18), dp(16))
        background = roundedDrawable(uiSurfaceColor, 18f, uiBorderColor)
        elevation = dp(1).toFloat()
        clipToOutline = true
    }

    private fun addCard(parent: LinearLayout, card: View) {
        parent.addView(
            card,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(14) }
        )
    }

    private fun addSectionHeader(parent: LinearLayout, title: String, description: String) {
        parent.addView(makeText(title, 18f, uiTextColor, true))
        addSpace(parent, 4)
        parent.addView(makeText(description, 14f, uiMutedColor))
        addSpace(parent, 10)
    }

    private fun addDivider(parent: LinearLayout) {
        parent.addView(
            View(this).apply { setBackgroundColor(uiBorderColor) },
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                dp(1)
            ).apply {
                topMargin = dp(8)
                bottomMargin = dp(8)
            }
        )
    }

    private fun addSpace(parent: LinearLayout, heightDp: Int) {
        parent.addView(
            View(this),
            LinearLayout.LayoutParams(1, dp(heightDp))
        )
    }

    private fun addAction(parent: LinearLayout, button: Button) {
        parent.addView(
            button,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(8) }
        )
    }

    private fun makeButton(
        label: String,
        primary: Boolean = false,
        action: (View) -> Unit
    ): Button = Button(this).apply {
        text = label
        isAllCaps = false
        textSize = 15f
        minHeight = dp(48)
        setPadding(dp(16), dp(10), dp(16), dp(10))
        setTextColor(if (primary) Color.WHITE else uiAccentColor)
        val fill = if (primary) uiAccentColor else uiSurfaceColor
        val stroke = if (primary) null else uiBorderColor
        background = RippleDrawable(
            ColorStateList.valueOf(uiRippleColor),
            roundedDrawable(fill, 14f, stroke),
            null
        )
        backgroundTintList = null
        setOnClickListener { action(it) }
    }

    private fun makeSwitch(
        label: String,
        checked: Boolean,
        onChange: (Boolean) -> Unit
    ): Switch = Switch(this).apply {
        text = label
        textSize = 16f
        setTextColor(uiTextColor)
        minHeight = dp(52)
        setPadding(0, dp(8), 0, dp(8))
        isChecked = checked
        setOnCheckedChangeListener { _, value -> onChange(value) }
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
        ShouterKeepAliveService.sync(this)
        renderStatus()
        DiscordDiagnostics.retryPending(this)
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
        val accessibilityEnabled = isShouterAccessibilityEnabled()
        val running = prefs.getBoolean(ShouterState.SERVICE_RUNNING, false)
        val shouterEnabled = prefs.getBoolean(ShouterState.SHOUTER_ENABLED, true)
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

        statusView.text = when {
            !shouterEnabled -> "Shouter monitoring is off"
            !accessibilityEnabled -> "Enable accessibility to start monitoring"
            !running -> "Waiting for the monitoring service"
            else -> "Shouter is monitoring"
        }
        statusView.setTextColor(
            if (shouterEnabled && accessibilityEnabled && running) uiSuccessColor
            else uiTextColor
        )

        detailView.text = buildString {
            appendLine("Accessibility access: " + if (accessibilityEnabled) "Enabled" else "Needs enabling")
            appendLine("Monitoring service: " + if (running) "Running" else "Not running")
            appendLine("Battery restrictions: " + if (batteryUnrestricted) "Unrestricted" else "Restricted")
            appendLine("Auto-scroll: " + if (prefs.getBoolean(ShouterState.AUTO_SCROLL_ENABLED, true)) "On" else "Off")
            appendLine("ChatGPT app: " + seenLabel(androidSeen))
            appendLine("ChatGPT in Chrome: " + seenLabel(webSeen))
            appendLine("Last activity: " + timeLabel(lastScan) + " · " + (lastEventApp ?: "Unknown app"))
            appendLine("Last command: " + (command ?: "None"))
            appendLine("Command source: " + (commandApp ?: "Unknown"))
            appendLine("Last action: " + (action ?: "None"))
            append("Activity: $events events · $detections commands")
        }
        // Diagnostics can contain many entries and this view is hidden by
        // default. Avoid rebuilding its text on every one-second status refresh.
        if (diagnosticsView.isShown) {
            diagnosticsView.text = ShouterDiagnostics.read(this).ifBlank {
                "No diagnostic events recorded yet."
            }
        }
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
        appendLine("=== ACCESSIBILITY DIAGNOSTICS ===")
        append(ShouterDiagnostics.read(this@MainActivity).ifBlank { "No diagnostic events recorded." })
    }

    private fun seenLabel(timestamp: Long): String =
        if (timestamp == 0L) "NOT SEEN" else "SEEN at " + timeLabel(timestamp)

    private fun timeLabel(timestamp: Long): String =
        if (timestamp == 0L) "Never" else DateFormat.getTimeInstance().format(Date(timestamp))

    @Suppress("DEPRECATION")
    override fun onBackPressed() {
        // Keep the task, including its live browser workspace, in the background
        // instead of finishing the Activity stack when the user leaves Shouter.
        moveTaskToBack(true)
    }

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
