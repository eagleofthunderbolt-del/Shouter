package com.shouter.app

import android.app.Activity
import android.app.AlertDialog
import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.view.Gravity
import android.view.inputmethod.EditorInfo
import android.webkit.PermissionRequest
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.GridLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors
import java.util.concurrent.Executor

/**
 * Multi-panel workspace for isolated browser profiles.
 * Saved profiles and expanded browser panels are not artificially capped.
 * Collapsing a panel destroys its WebView but retains its named WebKit data.
 */
class BrowserWorkspaceActivity : Activity() {
    private var dark = false
    private var backgroundColor = Color.rgb(245, 241, 232)
    private var surfaceColor = Color.rgb(255, 252, 245)
    private var raisedColor = Color.rgb(238, 232, 220)
    private var textColor = Color.rgb(43, 40, 34)
    private var mutedColor = Color.rgb(111, 105, 94)
    private var accentColor = Color.rgb(148, 117, 68)
    private var borderColor = Color.rgb(224, 216, 199)
    private lateinit var panelList: GridLayout
    private lateinit var emptyState: TextView
    private lateinit var workspaceTopBar: LinearLayout
    private lateinit var topBarToggle: Button
    private var topBarCollapsed = false
    private var focusedPanelId: String? = null
    private var returnToManager = false
    private val panels = linkedMapOf<String, Panel>()
    private val rendererRecoveryBudgetPersistence: RendererRecoveryBudgetPersistence
        get() = processRendererRecoveryBudgetPersistence(applicationContext)
    private val expandedOrder = mutableListOf<String>()
    private val hiddenChromePanelIds = mutableSetOf<String>()
    private val pendingAudioPermissionRequests = mutableMapOf<Int, Pair<PermissionRequest, String>>()
    private var nextAudioPermissionRequestCode = 4100
    private var globalQueueInput: EditText? = null
    private var globalQueueTargetsContainer: LinearLayout? = null
    private var globalQueueAllCheck: CheckBox? = null
    private var globalQueueStatus: TextView? = null
    private val globalQueueTargets = linkedMapOf<String, CheckBox>()

    private inner class Panel(var profile: BrowserProfile) {
        lateinit var card: LinearLayout
        lateinit var body: LinearLayout
        lateinit var toggle: Button
        lateinit var focusButton: Button
        lateinit var chromeToggle: Button
        var webView: WebView? = null
        var address: EditText? = null
        var addressRow: LinearLayout? = null
        var navRow: LinearLayout? = null
        var status: TextView? = null
        var monitor: InternalBrowserCommandMonitor? = null
        var chromeHidden = false
        var expanded = false
        var rendererRecoveryAttempts = readRendererRecoveryAttempts(profile.id)
        var rendererRecoveryScheduled = false
        var rendererRecoveryPaused =
            RendererRecoveryPolicy.shouldPauseBeforeNextAttempt(rendererRecoveryAttempts)
        val rendererRecoveryCallback = CancellableCallbackSlot()
        val rendererStabilityCallback = CancellableCallbackSlot()
        var lastWebTouchAtMs = 0L

        fun removeCallback(callback: Runnable) {
            if (::body.isInitialized) body.removeCallbacks(callback)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        setTheme(resolveTheme())
        super.onCreate(savedInstanceState)
        window.setSoftInputMode(
            android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN or
                android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
        )
        ShouterKeepAliveService.sync(this)
        activeWorkspace = java.lang.ref.WeakReference(this)
        recordProcessStart()
        resolveColors()
        if (!BrowserProfileRepository.supportsIsolatedProfiles()) {
            AlertDialog.Builder(this)
                .setTitle("Isolated browser profiles unavailable")
                .setMessage("Update Android System WebView. Shouter will not mix website logins by falling back to a shared session.")
                .setPositiveButton("Close") { _, _ -> finish() }
                .show()
            return
        }
        buildShell()
        BrowserProfileRepository.profiles(this).forEach { profile ->
            InternalBrowserDiagnostics.record(
                this, profile.id, "WORKSPACE_ACTIVITY_CREATED",
                "pid=${android.os.Process.myPid()} restoredState=${savedInstanceState != null} " +
                    "taskRoot=${isTaskRoot} finishing=$isFinishing"
            )
        }
        hiddenChromePanelIds.clear()
        hiddenChromePanelIds.addAll(savedInstanceState?.getStringArrayList(STATE_HIDDEN).orEmpty())
        BrowserProfileRepository.profiles(this).forEach { addPanel(it) }
        updateEmptyState()
        val workspacePrefs = getSharedPreferences(WORKSPACE_PREFS, MODE_PRIVATE)
        val restoreIds = if (workspacePrefs.contains(STATE_EXPANDED_PREF)) {
            readPersistedExpandedPanels()
        } else {
            savedInstanceState?.getStringArrayList(STATE_EXPANDED).orEmpty()
        }
        returnToManager = intent.getBooleanExtra(EXTRA_RETURN_TO_MANAGER, false)
        val initialId = intent.getStringExtra(EXTRA_PROFILE_ID)
        val requested = (restoreIds + listOfNotNull(initialId)).distinct()
        requested.forEach { id ->
            panels[id]?.let { panel ->
                if (!panel.rendererRecoveryPaused) expandPanel(panel)
            }
        }
        focusedPanelId = savedInstanceState?.getString(STATE_FOCUSED)
            ?.takeIf { id -> panels[id]?.expanded == true }
        refreshPanelLayout()
    }

    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        // Keep the existing Activity and WebView instances through rotation.
        // Re-measure the workspace grid for the new screen dimensions without
        // rebuilding browser panels or navigating their current documents.
        refreshPanelLayout()
    }

    override fun onNewIntent(intent: android.content.Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        returnToManager = intent.getBooleanExtra(EXTRA_RETURN_TO_MANAGER, false)
        intent.getStringExtra(EXTRA_PROFILE_ID)?.let { id ->
            panels[id]?.let { panel ->
                if (panel.rendererRecoveryPaused) togglePanel(id) else expandPanel(panel)
            }
        }
    }

    private fun buildShell() {
        val scroll = ScrollView(this).apply {
            isFillViewport = true
            setBackgroundColor(backgroundColor)
        }
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(10), dp(8), dp(10), dp(12))
        }
        scroll.addView(content)
        val topRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        topRow.addView(text("SHOUTER BROWSER WORKSPACE", 10f, accentColor, true),
            LinearLayout.LayoutParams(0, -2, 1f))
        topBarToggle = actionButton("⌃", false) { toggleTopBar() }.apply {
            contentDescription = "Collapse workspace top bar"
        }
        topRow.addView(topBarToggle, LinearLayout.LayoutParams(dp(42), dp(36)))
        content.addView(topRow, matchWrap())

        workspaceTopBar = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        workspaceTopBar.addView(text("Your browser panels", 21f, textColor, true), matchWrap())
        workspaceTopBar.addView(text(
            "Each panel has its own login session.", 12f, mutedColor
        ), matchWrap().apply { topMargin = dp(3); bottomMargin = dp(8) })

        val actions = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        actions.addView(actionButton("+ Add browser", true) { addBrowser() },
            LinearLayout.LayoutParams(0, dp(46), 1f))
        actions.addView(actionButton("Manage", false) {
            // Keep the live WebViews attached to this Activity while the manager
            // is on top. A profile can be removed only after its panel is closed.
            startActivity(android.content.Intent(this@BrowserWorkspaceActivity, BrowserManagerActivity::class.java))
        }, LinearLayout.LayoutParams(dp(104), dp(46)).apply { leftMargin = dp(8) })
        workspaceTopBar.addView(actions, matchWrap().apply { bottomMargin = dp(8) })
        buildGlobalQueueCard()

        val memoryCard = card()
        memoryCard.addView(text("Memory management", 15f, textColor, true), matchWrap())
        memoryCard.addView(text(
            "Release Shouter cache under Android memory pressure. Other apps and browser sessions are not cleared.",
            12f, mutedColor
        ), matchWrap().apply { topMargin = dp(3); bottomMargin = dp(6) })
        val memorySwitch = Switch(this).apply {
            text = "Automatic memory-pressure management"
            isChecked = getSharedPreferences(ShouterState.PREFS, MODE_PRIVATE)
                .getBoolean(ShouterMemoryPressureManager.PREF_ENABLED, true)
            setTextColor(textColor)
            setOnCheckedChangeListener { _, checked ->
                getSharedPreferences(ShouterState.PREFS, MODE_PRIVATE).edit()
                    .putBoolean(ShouterMemoryPressureManager.PREF_ENABLED, checked)
                    .apply()
                Toast.makeText(
                    this@BrowserWorkspaceActivity,
                    if (checked) "Memory-pressure management is on." else "Memory-pressure management is off.",
                    Toast.LENGTH_SHORT
                ).show()
            }
        }
        memoryCard.addView(memorySwitch, matchWrap())
        workspaceTopBar.addView(memoryCard, matchWrap().apply { topMargin = dp(8); bottomMargin = dp(8) })
        content.addView(workspaceTopBar, matchWrap())

        emptyState = text(
            "No browsers yet. Add a browser to create an independent website login.",
            14f, mutedColor
        ).apply {
            gravity = Gravity.CENTER
            setPadding(dp(18), dp(30), dp(18), dp(30))
            background = rounded(surfaceColor, dp(14), borderColor)
        }
        content.addView(emptyState, matchWrap())
        panelList = GridLayout(this).apply {
            columnCount = 1
            useDefaultMargins = false
            alignmentMode = GridLayout.ALIGN_BOUNDS
        }
        content.addView(panelList, matchWrap())
        setContentView(scroll)
    }

    private fun addPanel(profile: BrowserProfile) {
        if (panels.containsKey(profile.id)) return
        val panel = Panel(profile)
        panel.card = card()
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        header.addView(text(profile.label, 14f, textColor, true).apply {
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
        }, LinearLayout.LayoutParams(0, -2, 1f))
        panel.focusButton = actionButton("Expand", false) { toggleFocusPanel(profile.id) }.apply {
            isEnabled = false
            contentDescription = "Expand ${profile.label} browser"
        }
        header.addView(panel.focusButton, LinearLayout.LayoutParams(dp(76), dp(38)).apply {
            leftMargin = dp(4)
        })
        panel.toggle = actionButton(if (panel.rendererRecoveryPaused) "Retry" else "Open", true) {
            togglePanel(profile.id)
        }
        header.addView(panel.toggle, LinearLayout.LayoutParams(dp(68), dp(38)).apply {
            leftMargin = dp(4)
        })
        panel.chromeHidden = profile.id in hiddenChromePanelIds
        panel.chromeToggle = actionButton(if (panel.chromeHidden) "Show" else "Hide", false) {
            toggleBrowserChrome(profile.id)
        }.apply {
            contentDescription = if (panel.chromeHidden) "Show browser URL and toolbar" else "Hide browser URL and toolbar"
        }
        header.addView(panel.chromeToggle, LinearLayout.LayoutParams(dp(64), dp(38)).apply {
            leftMargin = dp(4)
        })
        panel.card.addView(header, matchWrap())

        panel.body = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        panel.card.addView(panel.body, LinearLayout.LayoutParams(-1, 0, 1f))
        panels[profile.id] = panel
        refreshGlobalQueueTargets()
        refreshPanelLayout()
    }

    private fun buildGlobalQueueCard() {
        val queueCard = card()
        queueCard.addView(text("Send a message to selected browsers", 15f, textColor, true), matchWrap())
        queueCard.addView(text("One message is added to each selected browser's next-activation queue.", 12f, mutedColor), matchWrap().apply { topMargin = dp(3); bottomMargin = dp(6) })
        globalQueueInput = EditText(this).apply {
            hint = "Enter message to queue"
            textSize = 13f
            setSingleLine(false)
            minLines = 2
            maxLines = 4
            setTextColor(textColor)
            setHintTextColor(mutedColor)
            setPadding(dp(9), dp(7), dp(9), dp(7))
            background = rounded(surfaceColor, dp(9), borderColor)
        }
        queueCard.addView(globalQueueInput, matchWrap())
        globalQueueAllCheck = CheckBox(this).apply {
            text = "All browsers"
            setTextColor(textColor)
            setOnCheckedChangeListener { _, checked -> setAllGlobalQueueTargets(checked) }
        }
        queueCard.addView(globalQueueAllCheck, matchWrap().apply { topMargin = dp(4) })
        globalQueueTargetsContainer = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        queueCard.addView(globalQueueTargetsContainer, matchWrap())
        queueCard.addView(actionButton("Send to queue", true) { enqueueGlobalMessage() }, LinearLayout.LayoutParams(-1, dp(44)).apply { topMargin = dp(6) })
        globalQueueStatus = text("Select one or more browsers.", 11f, mutedColor)
        queueCard.addView(globalQueueStatus, matchWrap().apply { topMargin = dp(4) })
        workspaceTopBar.addView(queueCard, matchWrap().apply { bottomMargin = dp(8) })
    }

    private fun setAllGlobalQueueTargets(checked: Boolean) {
        globalQueueTargets.values.forEach { target ->
            target.setOnCheckedChangeListener(null)
            target.isChecked = checked
            target.setOnCheckedChangeListener { _, _ -> updateGlobalQueueSelection() }
        }
        updateGlobalQueueSelection()
    }

    private fun refreshGlobalQueueTargets() {
        val container = globalQueueTargetsContainer ?: return
        val selected = globalQueueTargets.filterValues { it.isChecked }.keys
        container.removeAllViews()
        globalQueueTargets.clear()
        panels.values.forEach { panel ->
            val check = CheckBox(this).apply {
                text = panel.profile.label
                setTextColor(textColor)
                isChecked = panel.profile.id in selected
                setOnCheckedChangeListener { _, _ -> updateGlobalQueueSelection() }
            }
            globalQueueTargets[panel.profile.id] = check
            container.addView(check, matchWrap())
        }
        updateGlobalQueueSelection()
    }

    private fun updateGlobalQueueSelection() {
        val all = globalQueueTargets.isNotEmpty() && globalQueueTargets.values.all { it.isChecked }
        globalQueueAllCheck?.setOnCheckedChangeListener(null)
        globalQueueAllCheck?.isChecked = all
        globalQueueAllCheck?.setOnCheckedChangeListener { _, checked -> setAllGlobalQueueTargets(checked) }
        val count = globalQueueTargets.values.count { it.isChecked }
        globalQueueStatus?.text = if (count == 0) "Select one or more browsers."
            else "$count browser(s) selected. Sending replaces any existing queued message for those browsers."
    }

    private fun enqueueGlobalMessage() {
        val message = globalQueueInput?.text?.toString()?.trim().orEmpty()
        if (message.isBlank()) {
            Toast.makeText(this, "Enter a message first.", Toast.LENGTH_SHORT).show()
            return
        }
        val selectedIds = globalQueueTargets.filterValues { it.isChecked }.keys.toList()
        if (selectedIds.isEmpty()) {
            Toast.makeText(this, "Select at least one browser.", Toast.LENGTH_SHORT).show()
            return
        }
        val editor = getSharedPreferences(ShouterState.PREFS, MODE_PRIVATE).edit()
        selectedIds.forEach { id -> editor.putString(queuedMessageKey(id), message) }
        editor.apply()
        globalQueueInput?.text?.clear()
        globalQueueStatus?.text = "Queued for " + selectedIds.mapNotNull { panels[it]?.profile?.label }.joinToString(", ") + "."
        Toast.makeText(this, "Message added to ${selectedIds.size} browser queue(s).", Toast.LENGTH_LONG).show()
    }
    private fun queuedMessageKey(profileId: String): String = "workspace_queued_message_$profileId"

    private fun queuedMessageForProfile(profileId: String): String? =
        getSharedPreferences(ShouterState.PREFS, MODE_PRIVATE)
            .getString(queuedMessageKey(profileId), null)
            ?.takeIf { it.isNotBlank() }


    private fun showBrowserDiagnostics(panel: Panel) {
        val report = InternalBrowserDiagnostics.read(this, panel.profile.id)
            .ifBlank { "No events recorded for this browser yet." }
        AlertDialog.Builder(this)
            .setTitle("${panel.profile.label} · browser log")
            .setMessage(report)
            .setPositiveButton("Copy this browser's log") { _, _ -> copyBrowserDiagnostics(panel) }
            .setNeutralButton("Clear this browser's log") { _, _ ->
                InternalBrowserDiagnostics.clear(this, panel.profile.id)
                Toast.makeText(this, "${panel.profile.label} log cleared.", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("Close", null)
            .show()
    }

    private fun copyBrowserDiagnostics(panel: Panel) {
        val report = buildString {
            appendLine("SHOUTER BROWSER DIAGNOSTICS")
            appendLine("Browser: ${panel.profile.label}")
            appendLine("Profile: ${panel.profile.id}")
            appendLine("Captured: " + java.text.DateFormat.getDateTimeInstance().format(java.util.Date()))
            appendLine()
            append(InternalBrowserDiagnostics.read(this@BrowserWorkspaceActivity, panel.profile.id)
                .ifBlank { "No events recorded for this browser yet." })
        }
        val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        clipboard.setPrimaryClip(ClipData.newPlainText("${panel.profile.label} browser diagnostics", report))
        Toast.makeText(this, "${panel.profile.label} log copied.", Toast.LENGTH_LONG).show()
    }
    private fun toggleTopBar() {
        topBarCollapsed = !topBarCollapsed
        workspaceTopBar.visibility = if (topBarCollapsed) android.view.View.GONE else android.view.View.VISIBLE
        topBarToggle.text = if (topBarCollapsed) "⌄" else "⌃"
        topBarToggle.contentDescription = if (topBarCollapsed) "Expand workspace top bar" else "Collapse workspace top bar"
        refreshPanelLayout()
    }

    private fun updateEmptyState() {
        emptyState.visibility = if (panels.isEmpty()) android.view.View.VISIBLE else android.view.View.GONE
    }

    /**
     * Two panels share the screen in two equal rows; four use a 2x2 grid;
     * six use a 2x3 grid. Expanding one panel temporarily gives it the full
     * workspace, and Grid returns to the adaptive arrangement.
     */
    private fun refreshPanelLayout() {
        if (!::panelList.isInitialized) return
        val ids = panels.keys.toList()
        if (focusedPanelId !in panels.keys) focusedPanelId = null
        val focused = focusedPanelId
        val displayIds = if (focused != null) listOf(focused) else ids
        val columns = if (displayIds.size <= 2) 1 else 2
        panelList.columnCount = columns
        panelList.removeAllViews()
        if (ids.isEmpty()) return
        val rows = (displayIds.size + columns - 1) / columns
        val screenHeightDp = (resources.displayMetrics.heightPixels / resources.displayMetrics.density).toInt()
        val topChrome = if (topBarCollapsed) 64 else 190
        val availableHeight = (screenHeightDp - topChrome - 24).coerceAtLeast(160)
        val cellHeight = (availableHeight / rows).coerceAtLeast(160)

        panels.values.forEach { panel ->
            val isFocused = focused == panel.profile.id
            panel.focusButton.isEnabled = panel.expanded
            panel.focusButton.text = if (isFocused) "Grid" else "Expand"
            panel.focusButton.contentDescription =
                if (isFocused) "Return to browser grid" else "Expand ${panel.profile.label} browser"
        }
        displayIds.forEach { id ->
            val panel = panels[id] ?: return@forEach
            panel.card.visibility = android.view.View.VISIBLE
            panelList.addView(panel.card, GridLayout.LayoutParams(
                GridLayout.spec(GridLayout.UNDEFINED, 1f),
                GridLayout.spec(GridLayout.UNDEFINED, 1f)
            ).apply {
                width = 0
                height = dp(cellHeight)
                setMargins(dp(4), dp(4), dp(4), dp(4))
            })
        }
    }

    private fun toggleFocusPanel(id: String) {
        val panel = panels[id] ?: return
        if (!panel.expanded) return
        focusedPanelId = if (focusedPanelId == id) null else id
        refreshPanelLayout()
    }
    private fun addBrowser() {
        val sites = AiChatbotCatalog.sites
        val grid = GridLayout(this).apply {
            columnCount = 4
            useDefaultMargins = false
            alignmentMode = GridLayout.ALIGN_BOUNDS
            setPadding(dp(8), dp(8), dp(8), dp(8))
        }
        val dialog = AlertDialog.Builder(this)
            .setTitle("Choose an AI")
            .setView(grid)
            .setNegativeButton("Cancel", null)
            .create()

        sites.forEach { site ->
            val tile = LinearLayout(this).apply {
                gravity = Gravity.CENTER
                background = rounded(surfaceColor, dp(12), borderColor)
                contentDescription = site.name
                isClickable = true
                isFocusable = true
            }
            val logo = ImageView(this).apply {
                contentDescription = site.name
                scaleType = ImageView.ScaleType.FIT_CENTER
                setImageResource(android.R.drawable.ic_menu_search)
            }
            tile.addView(logo, LinearLayout.LayoutParams(dp(42), dp(42)))
            tile.setOnClickListener {
                dialog.dismiss()
                createBrowserPanel(site.name, site.url)
            }
            grid.addView(tile, logoTileParams())
            loadAiLogo(site.url, logo)
        }

        val customTile = LinearLayout(this).apply {
            gravity = Gravity.CENTER
            background = rounded(raisedColor, dp(12), borderColor)
            contentDescription = "Custom website"
            isClickable = true
            isFocusable = true
        }
        customTile.addView(ImageView(this).apply {
            contentDescription = "Add custom website"
            setImageResource(android.R.drawable.ic_menu_add)
            imageTintList = android.content.res.ColorStateList.valueOf(textColor)
            scaleType = ImageView.ScaleType.FIT_CENTER
        }, LinearLayout.LayoutParams(dp(42), dp(42)))
        customTile.setOnClickListener {
            dialog.dismiss()
            addCustomWebsite()
        }
        grid.addView(customTile, logoTileParams())
        dialog.show()
    }

    private fun browserHost(rawUrl: String): String =
        try { Uri.parse(rawUrl).host ?: "unknown" } catch (_: Exception) { "unknown" }

    private fun logoTileParams() = GridLayout.LayoutParams(
        GridLayout.spec(GridLayout.UNDEFINED, 1f),
        GridLayout.spec(GridLayout.UNDEFINED, 1f)
    ).apply {
        width = 0
        height = dp(76)
        setMargins(dp(4), dp(4), dp(4), dp(4))
    }

    private fun loadAiLogo(siteUrl: String, target: ImageView) {
        val host = Uri.parse(siteUrl).host ?: return
        target.tag = host
        Thread {
            var connection: HttpURLConnection? = null
            try {
                val logoUrl = URL("https://www.google.com/s2/favicons?domain=${Uri.encode(host)}&sz=128")
                connection = (logoUrl.openConnection() as HttpURLConnection).apply {
                    connectTimeout = 5000
                    readTimeout = 5000
                    instanceFollowRedirects = true
                }
                val bitmap = connection.inputStream.use { BitmapFactory.decodeStream(it) }
                if (bitmap != null) runOnUiThread {
                    if (target.tag == host) target.setImageBitmap(bitmap)
                }
            } catch (_: Exception) {
                // Keep the neutral built-in fallback icon if a favicon is unavailable.
            } finally {
                connection?.disconnect()
            }
        }.apply { isDaemon = true }.start()
    }

    private fun addCustomWebsite() {
        val field = EditText(this).apply {
            setSingleLine(true)
            inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_URI
            hint = "https://example.com"
        }
        val dialog = AlertDialog.Builder(this)
            .setTitle("Add custom website")
            .setMessage("Enter the chatbot website address. Shouter will create a separate login session for it.")
            .setView(field)
            .setPositiveButton("Open website", null)
            .setNegativeButton("Cancel", null)
            .create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                try {
                    val url = BrowserProfileRepository.normalizeWebUrl(field.text.toString())
                    val host = Uri.parse(url).host.orEmpty().removePrefix("www.")
                    createBrowserPanel(host.ifBlank { "Custom website" }, url)
                    dialog.dismiss()
                } catch (error: Exception) {
                    field.error = error.message ?: "Enter a valid website address."
                    field.requestFocus()
                }
            }
        }
        dialog.show()
    }

    private fun createBrowserPanel(label: String, url: String) {
        try {
            val profile = BrowserProfileRepository.create(this, label, url)
            addPanel(profile)
            updateEmptyState()
            panels[profile.id]?.let(::expandPanel)
            Toast.makeText(this, "Created ${profile.label}", Toast.LENGTH_SHORT).show()
        } catch (error: Exception) {
            Toast.makeText(this, error.message ?: "Could not create browser.", Toast.LENGTH_LONG).show()
        }
    }

    private fun togglePanel(id: String) {
        val panel = panels[id] ?: return
        if (panel.rendererRecoveryPaused) {
            rendererRecoveryBudgetPersistence.reset(id) { persisted, attempts ->
                runOnUiThread {
                    if (panels[id] !== panel || isFinishing || isDestroyed) return@runOnUiThread
                    if (!persisted) {
                        panel.rendererRecoveryAttempts = attempts
                        panel.rendererRecoveryPaused = true
                        panel.toggle.text = "Retry"
                        InternalBrowserDiagnostics.record(
                            this, id, "RENDERER_RECOVERY_BUDGET_WRITE_FAILED",
                            "manual reset failed; retained durable budget=$attempts"
                        )
                        Toast.makeText(this, "Could not reset recovery budget. Retry remains paused.", Toast.LENGTH_LONG).show()
                        return@runOnUiThread
                    }
                    panel.rendererRecoveryPaused = false
                    panel.rendererRecoveryAttempts = 0
                    panel.toggle.text = "Open"
                    InternalBrowserDiagnostics.record(
                        this, id, "RENDERER_RECOVERY_MANUAL_RETRY",
                        "Owner initiated a retry after automatic recovery paused; budget reset committed"
                    )
                    expandPanel(panel)
                    if (panel.webView == null && id in expandedOrder) scheduleRendererRecovery(panel)
                }
            }
        } else if (panel.expanded || panel.rendererRecoveryScheduled) {
            collapsePanel(panel)
        } else {
            expandPanel(panel)
        }
    }

    private fun expandPanel(panel: Panel) {
        if (panel.expanded) return
        panel.profile = BrowserProfileRepository.find(this, panel.profile.id) ?: panel.profile
        val webView = WebView(this).apply {
            setOnFocusChangeListener { _, hasFocus ->
                if (hasFocus && android.os.SystemClock.uptimeMillis() - panel.lastWebTouchAtMs > 900L) {
                    postDelayed({
                        if (android.os.SystemClock.uptimeMillis() - panel.lastWebTouchAtMs > 900L) {
                            hideWorkspaceIme(this)
                        }
                    }, 80L)
                }
            }
        }
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
            // Keep the hidden renderer at important priority while Shouter is
            // backgrounded. This improves the chance that the live page remains
            // available to the existing command monitor; Android can still reclaim
            // it under critical system memory pressure.
            webView.setRendererPriorityPolicy(WebView.RENDERER_PRIORITY_IMPORTANT, false)
            InternalBrowserDiagnostics.record(
                this, panel.profile.id, "BACKGROUND_RENDERER_PRIORITY",
                "Renderer priority=IMPORTANT; waiveWhenNotVisible=false"
            )
        }
        try {
            WebViewCompat.setProfile(webView, BrowserProfileRepository.profileName(panel.profile.id))
        } catch (error: Exception) {
            webView.destroy()
            Toast.makeText(this, error.message ?: "Could not open isolated browser profile.", Toast.LENGTH_LONG).show()
            return
        }

        val address = EditText(this).apply {
            setSingleLine(true)
            textSize = 13f
            setTextColor(textColor)
            setHintTextColor(mutedColor)
            hint = "Website address"
            inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_URI
            imeOptions = EditorInfo.IME_ACTION_GO
            setText(panel.profile.lastUrl)
            background = rounded(surfaceColor, dp(10), borderColor)
            setPadding(dp(10), dp(6), dp(10), dp(6))
            setOnEditorActionListener { _, actionId, _ ->
                if (actionId == EditorInfo.IME_ACTION_GO) { navigate(panel); true } else false
            }
        }
        val addressRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(address, LinearLayout.LayoutParams(0, dp(36), 1f))
            addView(actionButton("Go", true) { navigate(panel) },
                LinearLayout.LayoutParams(dp(48), dp(36)).apply { leftMargin = dp(5) })
        }
        val nav = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        nav.addView(iconButton(android.R.drawable.ic_media_previous, "Back") {
            panel.webView?.let { if (it.canGoBack()) it.goBack() }
        }, equalButton())
        nav.addView(iconButton(android.R.drawable.ic_media_next, "Forward") {
            panel.webView?.let { if (it.canGoForward()) it.goForward() }
        }, equalButton())
        nav.addView(iconButton(android.R.drawable.ic_popup_sync, "Refresh") { panel.webView?.reload() }, equalButton())
        nav.addView(iconButton(android.R.drawable.ic_menu_view, "Understand page", primary = true) { inspectPage(panel) }, equalButton())
        nav.addView(iconButton(android.R.drawable.ic_menu_info_details, "This browser's diagnostics") {
            showBrowserDiagnostics(panel)
        }, equalButton())
        nav.addView(iconButton(android.R.drawable.ic_menu_save, "Copy this browser's diagnostics") {
            copyBrowserDiagnostics(panel)
        }, equalButton())

        // Restore the last first-layer state so the workspace shadow is accurate
        // immediately, even when the workspace was recreated after backgrounding.
        val status = text(
            InternalBrowserDiagnostics.readStatus(this, panel.profile.id) ?: "Page interpreter ready",
            11f,
            mutedColor
        )
        webView.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            loadsImagesAutomatically = true
            allowFileAccess = false
            allowContentAccess = false
            javaScriptCanOpenWindowsAutomatically = false
            setSupportMultipleWindows(false)
            mixedContentMode = android.webkit.WebSettings.MIXED_CONTENT_NEVER_ALLOW
            safeBrowsingEnabled = true
        }
        webView.webChromeClient = object : WebChromeClient() {
            override fun onPermissionRequest(request: PermissionRequest) {
                runOnUiThread {
                    val audioOnly = request.resources.filter {
                        it == PermissionRequest.RESOURCE_AUDIO_CAPTURE
                    }.toTypedArray()
                    if (audioOnly.isEmpty() || !request.origin.scheme.equals("https", ignoreCase = true)) {
                        request.deny()
                        InternalBrowserDiagnostics.record(
                            this@BrowserWorkspaceActivity, panel.profile.id, "WEB_PERMISSION_DENIED",
                            "Only microphone capture from HTTPS pages is supported"
                        )
                        return@runOnUiThread
                    }

                    if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) ==
                        PackageManager.PERMISSION_GRANTED) {
                        request.grant(audioOnly)
                        InternalBrowserDiagnostics.record(
                            this@BrowserWorkspaceActivity, panel.profile.id, "MICROPHONE_GRANTED",
                            "Website microphone request granted"
                        )
                        return@runOnUiThread
                    }

                    var requestCode = nextAudioPermissionRequestCode++
                    while (pendingAudioPermissionRequests.containsKey(requestCode)) {
                        requestCode = nextAudioPermissionRequestCode++
                    }
                    pendingAudioPermissionRequests[requestCode] = request to panel.profile.id
                    InternalBrowserDiagnostics.record(
                        this@BrowserWorkspaceActivity, panel.profile.id, "MICROPHONE_PERMISSION",
                        "Android microphone permission requested by website"
                    )
                    requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), requestCode)
                }
            }

            override fun onPermissionRequestCanceled(request: PermissionRequest) {
                pendingAudioPermissionRequests.entries.removeAll { it.value.first === request }
            }
        }
        webView.webViewClient = object : WebViewClient() {
            override fun onPageStarted(view: WebView?, url: String?, favicon: android.graphics.Bitmap?) {
                super.onPageStarted(view, url, favicon)
                if (!url.isNullOrBlank()) {
                    address.setText(url)
                    BrowserProfileRepository.saveLastUrl(this@BrowserWorkspaceActivity, panel.profile.id, url)
                    InternalBrowserDiagnostics.record(
                        this@BrowserWorkspaceActivity, panel.profile.id, "PAGE_START", browserHost(url)
                    )
                }
                status.text = "Loading page…"
            }
            override fun onPageFinished(view: WebView?, url: String?) {
                super.onPageFinished(view, url)
                scheduleWorkspaceImeSuppression(panel, webView)
                scheduleRendererStabilityReset(panel, webView)
                if (!url.isNullOrBlank()) {
                    address.setText(url)
                    BrowserProfileRepository.saveLastUrl(this@BrowserWorkspaceActivity, panel.profile.id, url)
                    InternalBrowserDiagnostics.record(
                        this@BrowserWorkspaceActivity, panel.profile.id, "PAGE_FINISHED", browserHost(url)
                    )
                }
                BrowserAutomationEngine.inspect(webView) { model ->
                    if (panel.webView === webView && model != null) {
                        val buttonCount = model.controls.count { control ->
                            control.tag == "button" || control.role == "button"
                        }
                        status.text = "Understood · $buttonCount buttons"
                    }
                    else if (panel.webView === webView) status.text = "Page loaded · interpretation unavailable"
                }
            }

            override fun onReceivedError(
                view: WebView?,
                request: android.webkit.WebResourceRequest?,
                error: android.webkit.WebResourceError?
            ) {
                super.onReceivedError(view, request, error)
                if (request?.isForMainFrame == true) {
                    InternalBrowserDiagnostics.record(
                        this@BrowserWorkspaceActivity, panel.profile.id, "PAGE_ERROR",
                        "code=${error?.errorCode ?: "unknown"} host=${browserHost(request.url.toString())}"
                    )
                    status.text = "Page load error · ${error?.errorCode ?: "unknown"}"
                }
            }

            override fun onReceivedHttpError(
                view: WebView?,
                request: android.webkit.WebResourceRequest?,
                response: android.webkit.WebResourceResponse?
            ) {
                super.onReceivedHttpError(view, request, response)
                if (request?.isForMainFrame == true) {
                    InternalBrowserDiagnostics.record(
                        this@BrowserWorkspaceActivity, panel.profile.id, "HTTP_ERROR",
                        "status=${response?.statusCode ?: "unknown"} host=${browserHost(request.url.toString())}"
                    )
                }
            }

            override fun onRenderProcessGone(
                view: WebView?,
                detail: android.webkit.RenderProcessGoneDetail?
            ): Boolean {
                InternalBrowserDiagnostics.record(
                    this@BrowserWorkspaceActivity, panel.profile.id, "RENDERER_GONE",
                    "crashed=${detail?.didCrash() ?: "unknown"}"
                )
                if (view === panel.webView) {
                    // A dead renderer cannot be reused. Keep the panel's open intent,
                    // rebuild the WebView, and reload the last saved URL. Retries are
                    // unlimited; exponential backoff prevents a rapid crash/recreate loop.
                    panel.rendererStabilityCallback.cancel(panel::removeCallback)
                    discardCrashedPanel(panel, view ?: panel.webView, keepOpen = true)
                    InternalBrowserDiagnostics.record(
                        this@BrowserWorkspaceActivity, panel.profile.id, "RENDERER_RECOVERY",
                        "Renderer terminated; scheduling saved-URL recovery"
                    )
                    Toast.makeText(
                        this@BrowserWorkspaceActivity,
                        "${panel.profile.label} renderer stopped. Restoring its saved page…",
                        Toast.LENGTH_LONG
                    ).show()
                    scheduleRendererRecovery(panel)
                } else {
                    view?.destroy()
                }
                return true
            }
        }

        panel.body.removeAllViews()
        panel.addressRow = addressRow
        panel.navRow = nav
        panel.body.addView(addressRow, matchWrap().apply { topMargin = dp(10) })
        panel.body.addView(nav, matchWrap().apply { topMargin = dp(6) })
        applyBrowserChromeVisibility(panel)
        panel.body.addView(webView, LinearLayout.LayoutParams(-1, 0, 1f).apply { topMargin = dp(5) })
        panel.body.addView(status, matchWrap().apply { topMargin = dp(3) })
        webView.setOnTouchListener { view, event ->
            when (event.actionMasked) {
                android.view.MotionEvent.ACTION_DOWN -> {
                    panel.lastWebTouchAtMs = android.os.SystemClock.uptimeMillis()
                    view.parent?.requestDisallowInterceptTouchEvent(true)
                }
                android.view.MotionEvent.ACTION_MOVE ->
                    view.parent?.requestDisallowInterceptTouchEvent(true)
                android.view.MotionEvent.ACTION_UP,
                android.view.MotionEvent.ACTION_CANCEL ->
                    view.parent?.requestDisallowInterceptTouchEvent(false)
            }
            false
        }
        panel.webView = webView
        panel.address = address
        panel.status = status
        panel.expanded = true
        InternalBrowserDiagnostics.record(
            this, panel.profile.id, "WEBVIEW_INSTANCE_CREATED",
            "pid=${android.os.Process.myPid()} urlHost=${browserHost(panel.profile.lastUrl)} " +
                "rendererRecoveryAttempt=${panel.rendererRecoveryAttempts}"
        )
        panel.toggle.text = "Close"
        panel.focusButton.isEnabled = true
        expandedOrder.remove(panel.profile.id)
        expandedOrder.add(panel.profile.id)
        persistExpandedPanels()

        panel.monitor = InternalBrowserCommandMonitor(this, webView, panel.profile.id) { message ->
            // Passive shadow: mirror first-layer state without triggering actions
            // or interruptive UI while the workspace is in the background.
            runOnUiThread {
                if (panel.webView === webView) status.text = message
            }
        }
        panel.profile.lastUrl.takeIf(String::isNotBlank)?.let(webView::loadUrl)
        refreshPanelLayout()
        // Panels can be added while this Activity is already resumed. Starting
        // here ensures their command monitor is active immediately; start() is
        // idempotent, so onResume may safely call it again.
        panel.monitor?.start()
    }

    private fun toggleBrowserChrome(id: String) {
        val panel = panels[id] ?: return
        panel.chromeHidden = !panel.chromeHidden
        if (panel.chromeHidden) hiddenChromePanelIds.add(id) else hiddenChromePanelIds.remove(id)
        applyBrowserChromeVisibility(panel)
    }

    private fun applyBrowserChromeVisibility(panel: Panel) {
        val visibility = if (panel.chromeHidden) android.view.View.GONE else android.view.View.VISIBLE
        panel.addressRow?.visibility = visibility
        panel.navRow?.visibility = visibility
        panel.chromeToggle.text = if (panel.chromeHidden) "Show" else "Hide"
        panel.chromeToggle.contentDescription = if (panel.chromeHidden) {
            "Show browser URL and toolbar"
        } else {
            "Hide browser URL and toolbar"
        }
    }

    private fun collapsePanel(panel: Panel, updatePersistedState: Boolean = true) {
        // Explicit close/removal releases queued renderer callbacks immediately.
        cancelRendererCallbacks(panel)
        val webView = panel.webView
        panel.monitor?.stop()
        panel.monitor = null
        if (webView != null) {
            savePanel(panel)
            webView.onPause()
            (webView.parent as? android.view.ViewGroup)?.removeView(webView)
            webView.stopLoading()
            webView.destroy()
        }
        // A renderer crash can leave a panel marked open after its WebView has
        // already been destroyed. Closing must still clear every open-state entry.
        panel.webView = null
        panel.address = null
        panel.addressRow = null
        panel.navRow = null
        panel.status = null
        panel.expanded = false
        panel.toggle.text = if (panel.rendererRecoveryPaused) "Retry" else "Open"
        panel.focusButton.isEnabled = false
        if (focusedPanelId == panel.profile.id) focusedPanelId = null
        expandedOrder.remove(panel.profile.id)
        if (updatePersistedState) persistExpandedPanels()
        refreshPanelLayout()
    }

    /**
     * A renderer that has reported onRenderProcessGone is no longer safe to
     * query or pause. Its last URL was persisted in onPageStarted, so detach
     * and destroy it directly without touching WebView state again.
     */
    private fun discardCrashedPanel(
        panel: Panel,
        crashedView: WebView?,
        keepOpen: Boolean = false
    ) {
        panel.monitor?.stop()
        panel.monitor = null
        val target = crashedView ?: panel.webView
        (target?.parent as? android.view.ViewGroup)?.removeView(target)
        target?.destroy()
        panel.body.removeAllViews()
        panel.webView = null
        panel.address = null
        panel.addressRow = null
        panel.navRow = null
        panel.status = null
        panel.expanded = false
        panel.toggle.text = if (keepOpen) "Close" else "Open"
        panel.focusButton.isEnabled = false
        if (focusedPanelId == panel.profile.id) focusedPanelId = null
        if (!keepOpen) expandedOrder.remove(panel.profile.id)
        persistExpandedPanels()
        refreshPanelLayout()
    }

    /**
     * Keep the user's open/closed choice across leaving and reopening the
     * workspace. A destroyed Activity must recreate open WebViews from their
     * isolated profile and last URL instead of silently collapsing every panel.
     */
    private fun readPersistedExpandedPanels(): List<String> =
        getSharedPreferences(WORKSPACE_PREFS, MODE_PRIVATE)
            .getString(STATE_EXPANDED_PREF, "")
            .orEmpty()
            .split(',')
            .map(String::trim)
            .filter(String::isNotEmpty)

    private fun persistExpandedPanels(ids: List<String> = expandedOrder) {
        getSharedPreferences(WORKSPACE_PREFS, MODE_PRIVATE)
            .edit()
            .putString(STATE_EXPANDED_PREF, ids.distinct().joinToString(","))
            .apply()
    }

    private fun savePanel(panel: Panel) {
        val current = panel.webView?.url
        val entered = panel.address?.text?.toString()?.trim()
        val url = current?.takeIf(String::isNotBlank) ?: entered
        if (!url.isNullOrBlank()) BrowserProfileRepository.saveLastUrl(this, panel.profile.id, url)
        // Do not call WebViewCompat.getProfile() here. ProfileStore.deleteProfile()
        // rejects profiles explicitly loaded through getProfile/getOrCreateProfile.
        // WebView's profile storage remains provider-managed as the WebView is destroyed.
    }

    private fun navigate(panel: Panel) {
        val entered = panel.address?.text?.toString()?.trim().orEmpty()
        if (entered.isBlank()) return
        val target = when {
            entered.startsWith("https://", true) || entered.startsWith("http://", true) -> entered
            entered.any(Char::isWhitespace) -> "https://www.google.com/search?q=" + Uri.encode(entered)
            else -> "https://$entered"
        }
        panel.webView?.loadUrl(target)
    }

    private fun verifyContextContinuation(webView: WebView, attempt: Int = 0) {
        if (attempt >= 24 || isFinishing || isDestroyed) {
            Toast.makeText(
                this,
                "New Chat was clicked, but ChatGPT's continuation banner was not detected.",
                Toast.LENGTH_LONG
            ).show()
            return
        }
        BrowserAutomationEngine.inspect(webView) { page ->
            if (page == null || isFinishing || isDestroyed) {
                webView.postDelayed({ verifyContextContinuation(webView, attempt + 1) }, 500)
                return@inspect
            }
            val visible = page.visibleText.lowercase()
                .replace(Regex("\\s+"), " ")
            if (visible.contains("continued from your past chat") ||
                visible.contains("continued from")) {
                Toast.makeText(
                    this,
                    "New Chat opened. ChatGPT confirmed the previous conversation was continued.",
                    Toast.LENGTH_LONG
                ).show()
            } else {
                webView.postDelayed({ verifyContextContinuation(webView, attempt + 1) }, 500)
            }
        }
    }

    private fun inspectPage(panel: Panel) {
        val webView = panel.webView ?: return
        BrowserAutomationEngine.inspect(webView) { model ->
            if (model == null || panel.webView !== webView) {
                Toast.makeText(this, "Page model is not available yet.", Toast.LENGTH_SHORT).show()
                return@inspect
            }

            // Understand Page is an explicit fresh inspection. Refresh the browser
            // status from this exact snapshot instead of leaving the previous
            // page's button count visible after SPA navigation or page updates.
            val buttonCount = model.controls.count { control ->
                control.tag == "button" || control.role == "button"
            }
            panel.status?.text = "Understood · $buttonCount buttons"

            val page = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(16), dp(12), dp(16), dp(16))
            }
            page.addView(text(model.title.ifBlank { model.url }, 18f, textColor, true), matchWrap())
            page.addView(text(model.url, 11f, mutedColor), matchWrap().apply { topMargin = dp(4) })
            page.addView(text("PAGE CONTENT", 10f, accentColor, true), matchWrap().apply { topMargin = dp(16) })
            page.addView(text(
                model.visibleText.take(1800).ifBlank { "No readable page text was found." },
                12f, mutedColor
            ), matchWrap().apply { topMargin = dp(5) })
            page.addView(text("INTERACTIVE ELEMENTS · ${model.controls.size}", 10f, accentColor, true),
                matchWrap().apply { topMargin = dp(18); bottomMargin = dp(8) })

            if (model.controls.isEmpty()) {
                page.addView(text("No visible buttons, links or input fields were detected.", 12f, mutedColor), matchWrap())
            } else {
                model.controls.forEachIndexed { index, control ->
                    val rawLabel = control.label.ifBlank { control.placeholder }
                        .ifBlank { "${control.tag.uppercase()} element ${index + 1}" }
                    // In the inspector only, reserve "New Chat" for the context-window action.
                    // The separate upper-left/global action is presented as "New Conversation".
                    val normalizedLabel = rawLabel.lowercase()
                        .replace(Regex("[^a-z0-9]+"), " ").trim()
                    val label = if (!control.inContextPanel &&
                        normalizedLabel.startsWith("new chat")
                    ) "New Conversation" else rawLabel
                    val row = LinearLayout(this).apply {
                        orientation = LinearLayout.HORIZONTAL
                        gravity = Gravity.CENTER_VERTICAL
                        setPadding(0, dp(5), 0, dp(5))
                    }
                    row.addView(text(label.take(90), 12f, textColor), LinearLayout.LayoutParams(0, -2, 1f))
                    if (control.inContextPanel) {
                        row.addView(text("CONTEXT PANEL", 9f, accentColor, true),
                            LinearLayout.LayoutParams(-2, -2).apply { leftMargin = dp(6) })
                    }
                    val actionLabel = if (control.editable) "Fill" else "Click"
                    val action = actionButton(actionLabel, control.enabled) {
                        if (!control.enabled) {
                            Toast.makeText(this, "This page element is disabled.", Toast.LENGTH_SHORT).show()
                        } else if (control.editable) {
                            val field = EditText(this).apply {
                                setSingleLine(false)
                                hint = control.placeholder.ifBlank { "Text to enter" }
                                setTextColor(textColor)
                            }
                            AlertDialog.Builder(this)
                                .setTitle("Enter text")
                                .setView(field)
                                .setNegativeButton("Cancel", null)
                                .setPositiveButton("Insert") { _, _ ->
                                    BrowserAutomationEngine.enterText(webView, control.selector, field.text.toString()) { result ->
                                        Toast.makeText(
                                            this,
                                            if (result.inserted) "Text inserted into page." else "Could not insert text: ${result.reason}",
                                            Toast.LENGTH_LONG
                                        ).show()
                                    }
                                }
                                .show()
                        } else if (control.inContextPanel && normalizedLabel == "new chat") {
                            // Always reacquire the context-panel action from the live DOM.
                            // Then verify ChatGPT's continuation banner before reporting success.
                            BrowserAutomationEngine.clickContextNewChat(webView) { clicked ->
                                if (!clicked) {
                                    Toast.makeText(
                                        this,
                                        "Context-panel New Chat was not found or could not be clicked.",
                                        Toast.LENGTH_LONG
                                    ).show()
                                } else {
                                    Toast.makeText(
                                        this,
                                        "New Chat clicked. Waiting for the continuation confirmation…",
                                        Toast.LENGTH_SHORT
                                    ).show()
                                    verifyContextContinuation(webView)
                                }
                            }
                        } else {
                            BrowserAutomationEngine.click(webView, control.selector) { clicked ->
                                Toast.makeText(
                                    this,
                                    if (clicked) "Page element activated." else "Could not activate page element.",
                                    Toast.LENGTH_SHORT
                                ).show()
                            }
                        }
                    }
                    row.addView(action, LinearLayout.LayoutParams(dp(76), dp(38)).apply { leftMargin = dp(8) })
                    page.addView(row, matchWrap())
                    page.addView(android.view.View(this).apply {
                        setBackgroundColor(borderColor)
                    }, LinearLayout.LayoutParams(-1, dp(1)))
                }
            }

            val scroll = ScrollView(this).apply {
                addView(page)
                isFillViewport = false
            }
            AlertDialog.Builder(this)
                .setTitle("${panel.profile.label} · page interpreter")
                .setView(scroll)
                .setPositiveButton("Close", null)
                .show()
        }
    }

    private fun cancelRendererCallbacks(panel: Panel) {
        panel.rendererRecoveryCallback.cancel(panel::removeCallback)
        panel.rendererStabilityCallback.cancel(panel::removeCallback)
        panel.rendererRecoveryScheduled = false
        panel.rendererRecoveryPaused =
            RendererRecoveryPolicy.shouldPauseBeforeNextAttempt(panel.rendererRecoveryAttempts)
    }

    private fun scheduleRendererRecovery(panel: Panel) {
        if (panel.rendererRecoveryScheduled || panel.rendererRecoveryPaused || isFinishing || isDestroyed) return
        if (RendererRecoveryPolicy.shouldPauseBeforeNextAttempt(panel.rendererRecoveryAttempts)) {
            panel.rendererRecoveryPaused = true
            panel.toggle.text = "Retry"
            panel.body.removeAllViews()
            panel.body.addView(text(
                "Automatic recovery paused after ${RendererRecoveryPolicy.MAX_AUTOMATIC_ATTEMPTS} failed attempts. Tap Retry to try again.",
                12f, mutedColor
            ), matchWrap().apply { topMargin = dp(8) })
            InternalBrowserDiagnostics.record(
                this, panel.profile.id, "RENDERER_RECOVERY_PAUSED",
                "attempts=${panel.rendererRecoveryAttempts}; manual retry required"
            )
            Toast.makeText(
                this,
                "${panel.profile.label} recovery paused. Tap Retry to try again.",
                Toast.LENGTH_LONG
            ).show()
            return
        }
        panel.rendererRecoveryScheduled = true
        val token = panel.rendererRecoveryCallback.replacePending(panel::removeCallback)
        val profileId = panel.profile.id
        val persistRunnable = object : Runnable {
            var persisted = false
            var attempt = panel.rendererRecoveryAttempts

            override fun run() {
                if (!panel.rendererRecoveryCallback.isCurrent(token, this)) return
                panel.rendererRecoveryCallback.clear(this)
                if (isFinishing || isDestroyed || panels[profileId] !== panel) {
                    panel.rendererRecoveryScheduled = false
                    return
                }
                panel.rendererRecoveryAttempts = attempt
                if (!persisted) {
                    panel.rendererRecoveryScheduled = false
                    panel.rendererRecoveryPaused = true
                    panel.toggle.text = "Retry"
                    panel.body.removeAllViews()
                    panel.body.addView(text(
                        "Automatic recovery could not save its retry budget. Tap Retry to try again.",
                        12f, mutedColor
                    ), matchWrap().apply { topMargin = dp(8) })
                    InternalBrowserDiagnostics.record(
                        this@BrowserWorkspaceActivity, profileId, "RENDERER_RECOVERY_BUDGET_WRITE_FAILED",
                        "attempt reservation failed; durable budget=$attempt"
                    )
                    return
                }
                schedulePersistedRendererRecovery(panel, profileId, attempt, token)
            }
        }
        panel.rendererRecoveryCallback.track(token, persistRunnable)
        rendererRecoveryBudgetPersistence.increment(profileId) { persisted, attempts ->
            runOnUiThread {
                persistRunnable.persisted = persisted
                persistRunnable.attempt = attempts
                panel.body.post(persistRunnable)
            }
        }
    }

    private fun schedulePersistedRendererRecovery(
        panel: Panel,
        profileId: String,
        attempt: Int,
        token: Int
    ) {
        val delayMs = RendererRecoveryPolicy.delayMillis(attempt)
        InternalBrowserDiagnostics.record(
            this, profileId, "RENDERER_RECOVERY_SCHEDULED",
            "attempt=$attempt delayMs=$delayMs; automatic attempts bounded at ${RendererRecoveryPolicy.MAX_AUTOMATIC_ATTEMPTS}; budget durably committed"
        )
        panel.toggle.text = "Close"
        val recoveryRunnable = object : Runnable {
            override fun run() {
                if (!panel.rendererRecoveryCallback.isCurrent(token, this)) return
                panel.rendererRecoveryCallback.clear(this)
                panel.rendererRecoveryScheduled = false
                if (isFinishing || isDestroyed || panels[profileId] !== panel ||
                    panel.webView != null || profileId !in expandedOrder) {
                    return
                }

                val latestProfile = BrowserProfileRepository.find(this@BrowserWorkspaceActivity, profileId)
                if (latestProfile == null) {
                    expandedOrder.remove(profileId)
                    persistExpandedPanels()
                    panel.toggle.text = "Open"
                    return
                }

                panel.profile = latestProfile
                InternalBrowserDiagnostics.record(
                    this@BrowserWorkspaceActivity, profileId, "RENDERER_RECOVERY_RETRY",
                    "attempt=$attempt; reopening isolated WebView at saved URL"
                )
                expandPanel(panel)

                // Also retry if WebView/profile initialization itself failed before a
                // renderer could be created. A successful expansion makes this a no-op.
                val retryRunnable = object : Runnable {
                    override fun run() {
                        if (!panel.rendererRecoveryCallback.isCurrent(token, this)) return
                        panel.rendererRecoveryCallback.clear(this)
                        if (panel.webView == null && profileId in expandedOrder &&
                            panels[profileId] === panel) {
                            scheduleRendererRecovery(panel)
                        }
                    }
                }
                panel.rendererRecoveryCallback.track(token, retryRunnable)
                panel.body.postDelayed(retryRunnable, 1_500L)
            }
        }
        panel.rendererRecoveryCallback.track(token, recoveryRunnable)
        panel.body.postDelayed(recoveryRunnable, delayMs)
    }

    private fun scheduleRendererStabilityReset(panel: Panel, webView: WebView) {
        if (panel.webView !== webView || isFinishing || isDestroyed) return
        val token = panel.rendererStabilityCallback.replacePending(panel::removeCallback)
        val resetRunnable = object : Runnable {
            override fun run() {
                if (!panel.rendererStabilityCallback.isCurrent(token, this)) return
                panel.rendererStabilityCallback.clear(this)
                if (panel.webView === webView) {
                    val previousAttempts = panel.rendererRecoveryAttempts
                    rendererRecoveryBudgetPersistence.reset(panel.profile.id) { persisted, attempts ->
                        runOnUiThread {
                            if (panels[panel.profile.id] !== panel || panel.webView !== webView) return@runOnUiThread
                            panel.rendererRecoveryAttempts = attempts
                            panel.rendererRecoveryPaused = !persisted &&
                                RendererRecoveryPolicy.shouldPauseBeforeNextAttempt(attempts)
                            if (persisted && previousAttempts > 0) {
                                InternalBrowserDiagnostics.record(
                                    this@BrowserWorkspaceActivity, panel.profile.id, "RENDERER_STABLE",
                                    "Main page remained loaded for 30 seconds; retry budget reset committed"
                                )
                            } else if (!persisted) {
                                InternalBrowserDiagnostics.record(
                                    this@BrowserWorkspaceActivity, panel.profile.id, "RENDERER_RECOVERY_BUDGET_WRITE_FAILED",
                                    "stability reset failed; durable budget=$attempts"
                                )
                            }
                        }
                    }
                }
            }
        }
        panel.rendererStabilityCallback.track(token, resetRunnable)
        panel.body.postDelayed(resetRunnable, 30_000L)
    }

    private fun scheduleWorkspaceImeSuppression(panel: Panel, webView: WebView) {
        if (panel.webView !== webView || isFinishing || isDestroyed) return
        // Chat pages sometimes autofocus their composer well after onPageFinished.
        // Retry briefly, but never override a recent deliberate touch inside the page.
        listOf(180L, 600L, 1_400L, 2_800L).forEach { delay ->
            webView.postDelayed({
                if (panel.webView === webView &&
                    android.os.SystemClock.uptimeMillis() - panel.lastWebTouchAtMs > 900L) {
                    hideWorkspaceIme(webView)
                }
            }, delay)
        }
    }

    private fun hideWorkspaceIme(webView: WebView) {
        // Web pages can autofocus their composer after navigation, especially
        // when ChatGPT creates a fresh conversation. Keep the workspace keyboard
        // closed unless the user deliberately focused one of Shouter's native
        // EditText controls (address bar or queued-message field).
        if (currentFocus is EditText) return
        val inputMethod = getSystemService(Context.INPUT_METHOD_SERVICE)
            as? android.view.inputmethod.InputMethodManager ?: return
        inputMethod.hideSoftInputFromWindow(webView.windowToken, 0)
    }

    private fun rendererRecoveryAttemptsKey(profileId: String): String =
        "renderer_recovery_attempts_$profileId"

    private fun readRendererRecoveryAttempts(profileId: String): Int =
        rendererRecoveryBudgetPersistence.read(profileId)

    private fun recordProcessStart() {
        val prefs = getSharedPreferences(WORKSPACE_PREFS, MODE_PRIVATE)
        val currentPid = android.os.Process.myPid()
        val previousPid = prefs.getInt(STATE_PROCESS_PID, -1)
        if (previousPid > 0 && previousPid != currentPid) {
            val detail = "previousPid=$previousPid currentPid=$currentPid; process restarted, cause not determined"
            BrowserProfileRepository.profiles(this).forEach { profile ->
                InternalBrowserDiagnostics.record(this, profile.id, "PROCESS_RESTART", detail)
            }
        }
        prefs.edit().putInt(STATE_PROCESS_PID, currentPid).apply()
    }

    private fun recordMemoryPressure(stage: String, level: Int?) {
        val livePanels = panels.values.filter { it.webView != null }
        ShouterMemoryPressureManager.handle(
            context = this,
            stage = stage,
            level = level,
            webViews = livePanels.mapNotNull { it.webView },
            profileIds = BrowserProfileRepository.profiles(this).map { it.id },
            webViewProfileIds = livePanels.map { it.profile.id }
        )
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        recordMemoryPressure("TRIM_MEMORY", level)
    }

    override fun onLowMemory() {
        super.onLowMemory()
        recordMemoryPressure("LOW_MEMORY", null)
    }

    override fun onResume() {
        super.onResume()
        panels.values.mapNotNull { it.webView }.forEach { webView ->
            webView.postDelayed({ hideWorkspaceIme(webView) }, 180L)
        }
        ShouterKeepAliveService.sync(this)
        // The manager can add, rename, or remove profiles while this Activity
        // remains on the back stack. Reconcile its cards with persisted profiles
        // before resuming monitors, otherwise a deleted profile can reappear.
        val currentProfiles = BrowserProfileRepository.profiles(this)
        val currentIds = currentProfiles.mapTo(mutableSetOf()) { it.id }
        panels.keys.toList().filterNot { it in currentIds }.forEach { id ->
            panels.remove(id)?.let { panel ->
                panel.monitor?.stop()
                // A profile may have been removed from another manager while
                // this Activity was paused. Dispose any stale WebView as well,
                // or it can keep the deleted WebKit profile alive in memory.
                panel.webView?.let { webView ->
                    (webView.parent as? android.view.ViewGroup)?.removeView(webView)
                    webView.stopLoading()
                    webView.destroy()
                }
                panel.webView = null
                panel.monitor = null
                panel.address = null
                panel.status = null
                panel.expanded = false
                panel.card.parent?.let { parent ->
                    (parent as? android.view.ViewGroup)?.removeView(panel.card)
                }
                expandedOrder.remove(id)
            }
        }
        refreshGlobalQueueTargets()
        currentProfiles.forEach { profile ->
            val existing = panels[profile.id]
            if (existing == null) {
                addPanel(profile)
            } else {
                existing.profile = profile
                (existing.card.getChildAt(0) as? LinearLayout)
                    ?.let { header -> (header.getChildAt(0) as? TextView)?.text = profile.label }
            }
        }
        updateEmptyState()
        refreshPanelLayout()
        // Recreate any panels temporarily released while visiting the browser
        // manager, as well as after returning from another Activity.
        val desiredOpenIds = readPersistedExpandedPanels().filter { it in currentIds }
        if (desiredOpenIds != readPersistedExpandedPanels()) {
            persistExpandedPanels(desiredOpenIds)
        }
        desiredOpenIds.forEach { id ->
            panels[id]?.let { panel ->
                if (!panel.expanded && !panel.rendererRecoveryPaused) expandPanel(panel)
                else if (panel.expanded) {
                    panel.webView?.onResume()
                    panel.monitor?.setBackgrounded(false)
                    panel.monitor?.start()
                }
                InternalBrowserDiagnostics.record(
                    this, id, "WORKSPACE_PANEL_RESUMED",
                    "pid=${android.os.Process.myPid()} expanded=${panel.expanded} " +
                        "hasWebView=${panel.webView != null} " +
                        "rendererRecoveryScheduled=${panel.rendererRecoveryScheduled}"
                )
            }
        }
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        val pending = pendingAudioPermissionRequests.remove(requestCode) ?: return
        val request = pending.first
        val browserId = pending.second
        val granted = grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED &&
            permissions.contains(Manifest.permission.RECORD_AUDIO)
        if (granted && request.resources.contains(PermissionRequest.RESOURCE_AUDIO_CAPTURE) &&
            request.origin.scheme.equals("https", ignoreCase = true)) {
            request.grant(arrayOf(PermissionRequest.RESOURCE_AUDIO_CAPTURE))
            InternalBrowserDiagnostics.record(
                this, browserId, "MICROPHONE_GRANTED", "Android microphone permission granted"
            )
        } else {
            request.deny()
            InternalBrowserDiagnostics.record(
                this, browserId, "MICROPHONE_DENIED", "Android microphone permission denied"
            )
        }
    }

    @Suppress("DEPRECATION")
    override fun onBackPressed() {
        if (focusedPanelId != null) {
            focusedPanelId = null
            refreshPanelLayout()
            return
        }
        // Move the existing destination screen to the foreground without
        // finishing this Activity. The browser WebViews remain alive in the
        // task back stack and are reused when the workspace is opened again.
        val destination = if (returnToManager) BrowserManagerActivity::class.java
            else MainActivity::class.java
        startActivity(android.content.Intent(this, destination).addFlags(
            android.content.Intent.FLAG_ACTIVITY_REORDER_TO_FRONT
        ))
    }

    override fun onPause() {
        // Do not stop the page or its command monitor when another Shouter
        // Activity is shown. Keeping this Activity in the task back stack keeps
        // the same WebView document, JavaScript state and current conversation.
        expandedOrder.toList().forEach { id ->
            panels[id]?.let { panel ->
                savePanel(panel)
                panel.monitor?.setBackgrounded(true)
            }
        }
        super.onPause()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putStringArrayList(STATE_EXPANDED, ArrayList(expandedOrder))
        outState.putStringArrayList(STATE_HIDDEN, ArrayList(hiddenChromePanelIds))
        outState.putString(STATE_FOCUSED, focusedPanelId)
        super.onSaveInstanceState(outState)
    }

    override fun onDestroy() {
        val detail = "pid=${android.os.Process.myPid()} finishing=$isFinishing " +
            "changingConfigurations=$isChangingConfigurations " +
            "destroyedPanels=${panels.values.count { it.webView == null }} " +
            "liveWebViews=${panels.values.count { it.webView != null }}"
        BrowserProfileRepository.profiles(this).forEach { profile ->
            InternalBrowserDiagnostics.record(
                this, profile.id, "WORKSPACE_ACTIVITY_DESTROYED", detail
            )
        }
        if (activeWorkspace?.get() === this) activeWorkspace = null
        panels.values.toList().forEach { panel ->
            cancelRendererCallbacks(panel)
            panel.monitor?.stop()
            panel.webView?.let { webView ->
                savePanel(panel)
                (webView.parent as? android.view.ViewGroup)?.removeView(webView)
                webView.stopLoading()
                webView.destroy()
            }
            panel.webView = null
        }
        super.onDestroy()
    }

    private fun resolveTheme(): Int {
        val selected = getSharedPreferences(ShouterState.PREFS, MODE_PRIVATE)
            .getString("ui_theme", "system")
        val night = (resources.configuration.uiMode and
            android.content.res.Configuration.UI_MODE_NIGHT_MASK) ==
            android.content.res.Configuration.UI_MODE_NIGHT_YES
        return if (selected == "dark" || (selected == "system" && night)) {
            android.R.style.Theme_Material_NoActionBar
        } else {
            android.R.style.Theme_Material_Light_NoActionBar
        }
    }
    private fun resolveColors() {
        val selected = getSharedPreferences(ShouterState.PREFS, MODE_PRIVATE).getString("ui_theme", "system")
        dark = selected == "dark" || (selected == "system" &&
            (resources.configuration.uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK) ==
            android.content.res.Configuration.UI_MODE_NIGHT_YES)
        if (dark) {
            backgroundColor = Color.rgb(16, 17, 20)
            surfaceColor = Color.rgb(25, 26, 31)
            raisedColor = Color.rgb(34, 36, 43)
            textColor = Color.rgb(242, 237, 225)
            mutedColor = Color.rgb(174, 169, 157)
            accentColor = Color.rgb(198, 166, 107)
            borderColor = Color.rgb(61, 58, 51)
        }
    }

    private fun card() = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(12), dp(12), dp(12), dp(12))
        background = rounded(surfaceColor, dp(14), borderColor)
    }
    private fun text(value: String, size: Float, color: Int, bold: Boolean = false) =
        TextView(this).apply {
            text = value
            textSize = size
            setTextColor(color)
            if (bold) setTypeface(typeface, Typeface.BOLD)
            includeFontPadding = true
        }
    private fun iconButton(icon: Int, description: String, primary: Boolean = false, action: () -> Unit) =
        ImageButton(this).apply {
            contentDescription = description
            setImageResource(icon)
            imageTintList = android.content.res.ColorStateList.valueOf(
                if (primary) if (dark) Color.rgb(24, 22, 18) else Color.WHITE else textColor
            )
            background = rounded(if (primary) accentColor else raisedColor, dp(8), if (primary) accentColor else borderColor)
            setPadding(dp(5), dp(5), dp(5), dp(5))
            scaleType = ImageView.ScaleType.FIT_CENTER
            minimumWidth = 0
            minimumHeight = 0
            setOnClickListener { action() }
        }

    private fun actionButton(label: String, primary: Boolean, action: () -> Unit) =
        Button(this).apply {
            text = label
            isAllCaps = false
            textSize = 12f
            setTextColor(if (primary) if (dark) Color.rgb(24, 22, 18) else Color.WHITE else textColor)
            background = rounded(if (primary) accentColor else raisedColor, dp(10), if (primary) accentColor else borderColor)
            minimumHeight = dp(38)
            stateListAnimator = null
            setOnClickListener { action() }
        }
    private fun rounded(color: Int, radius: Int, stroke: Int) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = radius.toFloat()
        setStroke(dp(1), stroke)
    }
    private fun matchWrap() = LinearLayout.LayoutParams(-1, -2)
    private fun equalButton() = LinearLayout.LayoutParams(dp(36), dp(32)).apply { rightMargin = dp(4) }
    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()

    private fun releaseProfileForRemoval(id: String): Boolean {
        val panel = panels[id] ?: return true
        collapsePanel(panel)
        val released = panel.webView == null && !panel.expanded && id !in expandedOrder
        InternalBrowserDiagnostics.record(
            this, id, "PROFILE_RELEASE_FOR_REMOVAL",
            if (released) "Workspace panel closed and WebView destroyed before profile deletion"
            else "Workspace panel did not fully release its WebView"
        )
        return released
    }

    companion object {
        @Volatile private var activeWorkspace: java.lang.ref.WeakReference<BrowserWorkspaceActivity>? = null
        private val rendererRecoveryPersistenceExecutor = Executors.newSingleThreadExecutor { task ->
            Thread(task, "shouter-renderer-recovery-budget").apply { isDaemon = true }
        }
        @Volatile private var processRendererRecoveryBudget: RendererRecoveryBudgetPersistence? = null

        private fun processRendererRecoveryBudgetPersistence(
            context: Context
        ): RendererRecoveryBudgetPersistence =
            processRendererRecoveryBudget ?: synchronized(this) {
                processRendererRecoveryBudget ?: RendererRecoveryBudgetPersistence(
                    rendererRecoveryPersistenceExecutor,
                    read = { profileId ->
                        context.getSharedPreferences(WORKSPACE_PREFS, Context.MODE_PRIVATE)
                            .getInt("renderer_recovery_attempts_$profileId", 0)
                    },
                    write = { profileId, attempts ->
                        try {
                            context.getSharedPreferences(WORKSPACE_PREFS, Context.MODE_PRIVATE).edit()
                                .putInt("renderer_recovery_attempts_$profileId", attempts)
                                .commit()
                        } catch (_: Exception) {
                            false
                        }
                    }
                ).also { processRendererRecoveryBudget = it }
            }

        fun releaseProfileForRemoval(context: android.content.Context, id: String): Boolean {
            val workspace = activeWorkspace?.get() ?: return true
            if (workspace.isFinishing || workspace.isDestroyed) return true
            return workspace.releaseProfileForRemoval(id)
        }

        const val EXTRA_PROFILE_ID = "com.shouter.app.extra.WORKSPACE_PROFILE_ID"
        const val EXTRA_RETURN_TO_MANAGER = "com.shouter.app.extra.RETURN_TO_MANAGER"
        private const val WORKSPACE_PREFS = "shouter_browser_workspace"
        private const val STATE_EXPANDED_PREF = "expanded_profiles"
        private const val STATE_EXPANDED = "workspace_expanded_profiles"
        private const val STATE_HIDDEN = "workspace_hidden_browser_chrome"
        private const val STATE_FOCUSED = "workspace_focused_profile"
        private const val STATE_PROCESS_PID = "last_workspace_process_pid"
    }
}
