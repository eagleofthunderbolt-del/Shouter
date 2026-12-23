package com.shouter.app

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast

/** A lightweight, dynamic list of isolated browser profiles. Starts with zero profiles. */
class BrowserManagerActivity : Activity() {
    private var dark = false
    private var backgroundColor = Color.rgb(245, 241, 232)
    private var surfaceColor = Color.rgb(255, 252, 245)
    private var raisedColor = Color.rgb(238, 232, 220)
    private var textColor = Color.rgb(43, 40, 34)
    private var mutedColor = Color.rgb(111, 105, 94)
    private var accentColor = Color.rgb(148, 117, 68)
    private var borderColor = Color.rgb(224, 216, 199)

    override fun onCreate(savedInstanceState: Bundle?) {
        setTheme(resolveTheme())
        super.onCreate(savedInstanceState)
        resolveColors()
        render()
    }

    override fun onResume() {
        super.onResume()
        if (backgroundColor != 0) render()
    }

    private fun render() {
        val scroll = ScrollView(this).apply {
            isFillViewport = true
            setBackgroundColor(backgroundColor)
        }
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(24), dp(20), dp(28))
        }
        scroll.addView(content)

        content.addView(text("BROWSER WORKSPACE", 11f, accentColor, true).apply {
            letterSpacing = 0.16f
        }, matchWrap())
        content.addView(text("Your browsers", 30f, textColor, true), matchWrap().apply {
            topMargin = dp(6)
        })
        content.addView(text(
            "Each browser has its own website logins and saved session. Add only the profiles you need.",
            14f, mutedColor
        ), matchWrap().apply { topMargin = dp(6); bottomMargin = dp(18) })

        val supported = BrowserProfileRepository.supportsIsolatedProfiles()
        val addButton = actionButton("+  Add browser", true) { addBrowser() }
        addButton.isEnabled = supported
        content.addView(addButton, matchWrap().apply { bottomMargin = dp(14) })

        if (!supported) {
            val provider = android.webkit.WebView.getCurrentWebViewPackage()?.versionName ?: "unknown"
            content.addView(card().apply {
                addView(text("ISOLATED PROFILES UNAVAILABLE", 11f, accentColor, true), matchWrap())
                addView(text(
                    "This device's Android System WebView does not report multi-profile support. " +
                        "Shouter will not create shared-session browsers as a fallback. " +
                        "Update Android System WebView and reopen this screen. Current provider: $provider",
                    13f, mutedColor
                ), matchWrap().apply { topMargin = dp(8) })
            }, matchWrap().apply { bottomMargin = dp(14) })
        }

        val profiles = BrowserProfileRepository.profiles(this)
        if (profiles.isEmpty()) {
            content.addView(card().apply {
                gravity = Gravity.CENTER
                addView(text("No browsers yet", 19f, textColor, true).apply {
                    gravity = Gravity.CENTER
                }, matchWrap())
                addView(text(
                    "The workspace starts at zero. Press + Add browser to create an independent login session.",
                    14f, mutedColor
                ).apply { gravity = Gravity.CENTER }, matchWrap().apply {
                    topMargin = dp(8)
                })
            }, matchWrap())
        } else {
            profiles.forEach { profile ->
                content.addView(profileCard(profile), matchWrap().apply {
                    bottomMargin = dp(12)
                })
            }
        }

        content.addView(actionButton("Back to Shouter", false) { finish() }, matchWrap().apply {
            topMargin = dp(10)
        })
        setContentView(scroll)
    }

    private fun profileCard(profile: BrowserProfile): LinearLayout = card().apply {
        addView(text(profile.label, 18f, textColor, true), matchWrap())
        addView(text(
            profile.lastUrl.ifBlank { "Not visited yet" },
            12f, mutedColor
        ), matchWrap().apply { topMargin = dp(5) })

        val row = LinearLayout(this@BrowserManagerActivity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        row.addView(actionButton("Open", true) { open(profile) }, LinearLayout.LayoutParams(0, dp(46), 1f))
        row.addView(actionButton("Rename", false) { rename(profile) }, LinearLayout.LayoutParams(0, dp(46), 1f).apply {
            leftMargin = dp(6)
        })
        row.addView(actionButton("Remove", false) { confirmRemove(profile) }, LinearLayout.LayoutParams(0, dp(46), 1f).apply {
            leftMargin = dp(6)
        })
        addView(row, matchWrap().apply { topMargin = dp(12) })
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
                    createAndOpen(site.name, site.url)
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun addCustomWebsite() {
        val field = EditText(this).apply {
            setSingleLine(true)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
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
                    val host = android.net.Uri.parse(url).host.orEmpty().removePrefix("www.")
                    val label = host.ifBlank { "Custom website" }
                    createAndOpen(label, url)
                    dialog.dismiss()
                } catch (error: Exception) {
                    field.error = error.message ?: "Enter a valid website address."
                    field.requestFocus()
                }
            }
        }
        dialog.show()
    }

    private fun createAndOpen(label: String, url: String) {
        try {
            val profile = BrowserProfileRepository.create(this, label, url)
            open(profile)
        } catch (error: Exception) {
            Toast.makeText(this, error.message ?: "Could not create browser profile.", Toast.LENGTH_LONG).show()
            render()
        }
    }

    private fun open(profile: BrowserProfile) {
        startActivity(Intent(this, BrowserWorkspaceActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)
            .putExtra(BrowserWorkspaceActivity.EXTRA_PROFILE_ID, profile.id)
            .putExtra(BrowserWorkspaceActivity.EXTRA_RETURN_TO_MANAGER, true))
    }

    private fun rename(profile: BrowserProfile) {
        val field = EditText(this).apply {
            setSingleLine(true)
            inputType = InputType.TYPE_CLASS_TEXT
            setText(profile.label)
            setSelection(text.length)
        }
        AlertDialog.Builder(this)
            .setTitle("Rename browser")
            .setView(field)
            .setPositiveButton("Save") { _, _ ->
                try {
                    BrowserProfileRepository.rename(this, profile.id, field.text.toString())
                    render()
                } catch (error: Exception) {
                    Toast.makeText(this, error.message, Toast.LENGTH_SHORT).show()
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun confirmRemove(profile: BrowserProfile) {
        AlertDialog.Builder(this)
            .setTitle("Remove ${profile.label}?")
            .setMessage("This deletes this browser's saved website data and login sessions. Other browser profiles are not affected.")
            .setPositiveButton("Remove") { _, _ ->
                try {
                    // Closing the live panel is best-effort. The explicit Remove action
                    // must not be blocked by a renderer that Android has not released yet.
                    runCatching {
                        BrowserWorkspaceActivity.releaseProfileForRemoval(this, profile.id)
                    }
                    BrowserProfileRepository.delete(this, profile.id)
                    Toast.makeText(this, "Browser profile removed.", Toast.LENGTH_SHORT).show()
                    render()
                } catch (error: Exception) {
                    Toast.makeText(this, error.message ?: "Could not remove profile.", Toast.LENGTH_LONG).show()
                    render()
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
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
        val selected = getSharedPreferences(ShouterState.PREFS, MODE_PRIVATE)
            .getString("ui_theme", "system")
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

    private fun card(): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(16), dp(16), dp(16), dp(16))
        background = rounded(surfaceColor, dp(16), borderColor)
    }

    private fun text(value: String, size: Float, color: Int, bold: Boolean = false) =
        TextView(this).apply {
            text = value
            textSize = size
            setTextColor(color)
            if (bold) setTypeface(typeface, Typeface.BOLD)
            includeFontPadding = true
        }

    private fun actionButton(label: String, primary: Boolean, action: () -> Unit) =
        Button(this).apply {
            text = label
            isAllCaps = false
            textSize = 14f
            setTextColor(if (primary) if (dark) Color.rgb(24, 22, 18) else Color.WHITE else textColor)
            background = rounded(if (primary) accentColor else raisedColor, dp(12), if (primary) accentColor else borderColor)
            minimumHeight = dp(46)
            stateListAnimator = null
            setOnClickListener { action() }
        }

    private fun rounded(color: Int, radius: Int, stroke: Int) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = radius.toFloat()
        setStroke(dp(1), stroke)
    }

    private fun matchWrap() = LinearLayout.LayoutParams(-1, -2)
    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()
}
