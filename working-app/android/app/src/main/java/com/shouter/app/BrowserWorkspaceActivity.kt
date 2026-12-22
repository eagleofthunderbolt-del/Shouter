package com.shouter.app

import android.app.Activity
import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.view.Gravity
import android.view.inputmethod.EditorInfo
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.EditText
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.GridLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature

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
    private val panels = linkedMapOf<String, Panel>()
    private val expandedOrder = mutableListOf<String>()

    private inner class Panel(var profile: BrowserProfile) {
        lateinit var card: LinearLayout
        lateinit var body: LinearLayout
        lateinit var toggle: Button
        var webView: WebView? = null
        var address: EditText? = null
        var status: TextView? = null
        var monitor: InternalBrowserCommandMonitor? = null
        var expanded = false
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        setTheme(resolveTheme())
        super.onCreate(savedInstanceState)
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
        BrowserProfileRepository.profiles(this).forEach { addPanel(it) }
        updateEmptyState()
        val restoreIds = savedInstanceState?.getStringArrayList(STATE_EXPANDED)
        val initialId = intent.getStringExtra(EXTRA_PROFILE_ID)
        val requested = restoreIds ?: listOfNotNull(initialId)
        requested.distinct().forEach { id ->
            panels[id]?.let(::expandPanel)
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
        topRow.addView(actionButton("Copy diagnostics", false) {
            copyInternalBrowserDiagnostics()
        }, LinearLayout.LayoutParams(dp(116), dp(36)).apply { rightMargin = dp(6) })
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
            // ProfileStore.deleteProfile refuses to delete a profile while any
            // WebView still owns it. Release this workspace's WebViews before
            // opening the manager so removing a browser works in one visit.
            expandedOrder.toList().forEach { id ->
                panels[id]?.let(::collapsePanel)
            }
            startActivity(android.content.Intent(this@BrowserWorkspaceActivity, BrowserManagerActivity::class.java))
        }, LinearLayout.LayoutParams(dp(104), dp(46)).apply { leftMargin = dp(8) })
        workspaceTopBar.addView(actions, matchWrap().apply { bottomMargin = dp(8) })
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
            columnCount = 2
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
        header.addView(text(profile.label, 16f, textColor, true), LinearLayout.LayoutParams(0, -2, 1f))
        panel.toggle = actionButton("Open", true) { togglePanel(profile.id) }
        header.addView(panel.toggle, LinearLayout.LayoutParams(dp(94), dp(40)))
        panel.card.addView(header, matchWrap())
        panel.body = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        panel.card.addView(panel.body, LinearLayout.LayoutParams(-1, 0, 1f))
        val panelHeight = ((resources.displayMetrics.heightPixels / resources.displayMetrics.density).toInt() / 2 - 68).coerceAtLeast(300)
        panelList.addView(panel.card, GridLayout.LayoutParams(
            GridLayout.spec(GridLayout.UNDEFINED, 1f),
            GridLayout.spec(GridLayout.UNDEFINED, 1f)
        ).apply {
            width = 0
            height = dp(panelHeight)
            setMargins(dp(4), dp(4), dp(4), dp(4))
        })
        panels[profile.id] = panel
    }

    private fun copyInternalBrowserDiagnostics() {
        val report = buildString {
            appendLine("SHOUTER INTERNAL BROWSER DIAGNOSTICS")
            appendLine("Captured: " + java.text.DateFormat.getDateTimeInstance().format(java.util.Date()))
            appendLine()
            append(InternalBrowserDiagnostics.read(this@BrowserWorkspaceActivity)
                .ifBlank { "No internal browser events recorded." })
        }
        val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        clipboard.setPrimaryClip(ClipData.newPlainText("Shouter internal browser diagnostics", report))
        Toast.makeText(this, "Internal browser diagnostics copied.", Toast.LENGTH_LONG).show()
    }
    private fun toggleTopBar() {
        topBarCollapsed = !topBarCollapsed
        workspaceTopBar.visibility = if (topBarCollapsed) android.view.View.GONE else android.view.View.VISIBLE
        topBarToggle.text = if (topBarCollapsed) "⌄" else "⌃"
        topBarToggle.contentDescription = if (topBarCollapsed) "Expand workspace top bar" else "Collapse workspace top bar"
    }

    private fun updateEmptyState() {
        emptyState.visibility = if (panels.isEmpty()) android.view.View.VISIBLE else android.view.View.GONE
    }

    private fun addBrowser() {
        val sites = AiChatbotCatalog.sites
        val choices = (sites.map { "${it.name}  ·  ${it.description}" } + "Custom website…").toTypedArray()
        AlertDialog.Builder(this)
            .setTitle("Choose an AI chatbot")
            .setItems(choices) { _, which ->
                if (which == sites.size) {
                    addCustomWebsite()
                } else {
                    val site = sites[which]
                    createBrowserPanel(site.name, site.url)
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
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
        if (panel.expanded) collapsePanel(panel) else expandPanel(panel)
    }

    private fun expandPanel(panel: Panel) {
        if (panel.expanded) return
        panel.profile = BrowserProfileRepository.find(this, panel.profile.id) ?: panel.profile
        val webView = WebView(this)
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
            addView(address, LinearLayout.LayoutParams(0, dp(44), 1f))
            addView(actionButton("Go", true) { navigate(panel) },
                LinearLayout.LayoutParams(dp(62), dp(44)).apply { leftMargin = dp(6) })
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

        val status = text("Page interpreter ready", 11f, mutedColor)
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
        webView.webChromeClient = WebChromeClient()
        webView.webViewClient = object : WebViewClient() {
            override fun onPageStarted(view: WebView?, url: String?, favicon: android.graphics.Bitmap?) {
                super.onPageStarted(view, url, favicon)
                if (!url.isNullOrBlank()) {
                    address.setText(url)
                    BrowserProfileRepository.saveLastUrl(this@BrowserWorkspaceActivity, panel.profile.id, url)
                }
                status.text = "Loading page…"
            }
            override fun onPageFinished(view: WebView?, url: String?) {
                super.onPageFinished(view, url)
                if (!url.isNullOrBlank()) {
                    address.setText(url)
                    BrowserProfileRepository.saveLastUrl(this@BrowserWorkspaceActivity, panel.profile.id, url)
                }
                BrowserAutomationEngine.inspect(webView) { model ->
                    if (panel.webView === webView && model != null) status.text = "Understood · ${model.controls.size} controls"
                    else if (panel.webView === webView) status.text = "Page loaded · interpretation unavailable"
                }
            }

            override fun onRenderProcessGone(
                view: WebView?,
                detail: android.webkit.RenderProcessGoneDetail?
            ): Boolean {
                if (view === panel.webView) {
                    // Android may reclaim a renderer under memory pressure. A dead
                    // WebView cannot be reused; destroy it and retain the saved URL
                    // so the user can reopen this isolated profile.
                    panel.status?.text = "Browser paused by Android memory recovery."
                    discardCrashedPanel(panel, view ?: panel.webView)
                    Toast.makeText(
                        this@BrowserWorkspaceActivity,
                        "${panel.profile.label} was closed by Android to recover memory. Reopen it to continue.",
                        Toast.LENGTH_LONG
                    ).show()
                } else {
                    view?.destroy()
                }
                return true
            }
        }

        panel.body.removeAllViews()
        panel.body.addView(addressRow, matchWrap().apply { topMargin = dp(10) })
        panel.body.addView(nav, matchWrap().apply { topMargin = dp(6) })
        panel.body.addView(webView, LinearLayout.LayoutParams(-1, 0, 1f).apply { topMargin = dp(5) })
        panel.body.addView(status, matchWrap().apply { topMargin = dp(3) })
        webView.setOnTouchListener { view, event ->
            when (event.actionMasked) {
                android.view.MotionEvent.ACTION_DOWN,
                android.view.MotionEvent.ACTION_MOVE -> view.parent?.requestDisallowInterceptTouchEvent(true)
                android.view.MotionEvent.ACTION_UP,
                android.view.MotionEvent.ACTION_CANCEL -> view.parent?.requestDisallowInterceptTouchEvent(false)
            }
            false
        }
        panel.webView = webView
        panel.address = address
        panel.status = status
        panel.expanded = true
        panel.toggle.text = "Collapse"
        expandedOrder.remove(panel.profile.id)
        expandedOrder.add(panel.profile.id)

        panel.monitor = InternalBrowserCommandMonitor(this, webView) { message ->
            runOnUiThread {
                if (panel.webView === webView) {
                    status.text = message
                    Toast.makeText(this@BrowserWorkspaceActivity, message, Toast.LENGTH_SHORT).show()
                }
            }
        }
        panel.profile.lastUrl.takeIf(String::isNotBlank)?.let(webView::loadUrl)
        // Panels can be added while this Activity is already resumed. Starting
        // here ensures their command monitor is active immediately; start() is
        // idempotent, so onResume may safely call it again.
        panel.monitor?.start()
    }

    private fun collapsePanel(panel: Panel) {
        val webView = panel.webView ?: return
        panel.monitor?.stop()
        panel.monitor = null
        savePanel(panel)
        webView.onPause()
        (webView.parent as? android.view.ViewGroup)?.removeView(webView)
        webView.stopLoading()
        webView.destroy()
        panel.body.removeAllViews()
        panel.webView = null
        panel.address = null
        panel.status = null
        panel.expanded = false
        panel.toggle.text = "Open"
        expandedOrder.remove(panel.profile.id)
    }

    /**
     * A renderer that has reported onRenderProcessGone is no longer safe to
     * query or pause. Its last URL was persisted in onPageStarted, so detach
     * and destroy it directly without touching WebView state again.
     */
    private fun discardCrashedPanel(panel: Panel, crashedView: WebView?) {
        panel.monitor?.stop()
        panel.monitor = null
        val target = crashedView ?: panel.webView
        (target?.parent as? android.view.ViewGroup)?.removeView(target)
        target?.destroy()
        panel.body.removeAllViews()
        panel.webView = null
        panel.address = null
        panel.status = null
        panel.expanded = false
        panel.toggle.text = "Open"
        expandedOrder.remove(panel.profile.id)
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

    private fun inspectPage(panel: Panel) {
        val webView = panel.webView ?: return
        BrowserAutomationEngine.inspect(webView) { model ->
            if (model == null || panel.webView !== webView) {
                Toast.makeText(this, "Page model is not available yet.", Toast.LENGTH_SHORT).show()
                return@inspect
            }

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
                    val label = control.label.ifBlank { control.placeholder }
                        .ifBlank { "${control.tag.uppercase()} element ${index + 1}" }
                    val row = LinearLayout(this).apply {
                        orientation = LinearLayout.HORIZONTAL
                        gravity = Gravity.CENTER_VERTICAL
                        setPadding(0, dp(5), 0, dp(5))
                    }
                    row.addView(text(label.take(90), 12f, textColor), LinearLayout.LayoutParams(0, -2, 1f))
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

    override fun onResume() {
        super.onResume()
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
        expandedOrder.toList().forEach { id ->
            panels[id]?.let { it.webView?.onResume(); it.monitor?.start() }
        }
    }

    override fun onPause() {
        expandedOrder.toList().forEach { id ->
            panels[id]?.let { it.monitor?.stop(); savePanel(it); it.webView?.onPause() }
        }
        super.onPause()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putStringArrayList(STATE_EXPANDED, ArrayList(expandedOrder))
        super.onSaveInstanceState(outState)
    }

    override fun onDestroy() {
        panels.values.toList().forEach { panel ->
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
            background = rounded(if (primary) accentColor else raisedColor, dp(10), if (primary) accentColor else borderColor)
            setPadding(dp(7), dp(7), dp(7), dp(7))
            scaleType = android.widget.ImageView.ScaleType.FIT_CENTER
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
    private fun equalButton() = LinearLayout.LayoutParams(0, dp(38), 1f).apply { rightMargin = dp(4) }
    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()

    companion object {
        const val EXTRA_PROFILE_ID = "com.shouter.app.extra.WORKSPACE_PROFILE_ID"
        private const val STATE_EXPANDED = "workspace_expanded_profiles"
    }
}
