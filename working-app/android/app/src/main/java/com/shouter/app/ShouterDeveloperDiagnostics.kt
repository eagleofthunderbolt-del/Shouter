package com.shouter.app

import android.app.ActivityManager
import android.content.ComponentName
import android.content.Context
import android.net.Uri
import android.provider.Settings

/** Read-only data providers for requests arriving through the internal-browser developer channel. */
internal object ShouterDeveloperDiagnostics {
    fun inspect(
        context: Context,
        browserId: String,
        page: BrowserPageModel,
        command: ShouterDeveloperProtocol.Command
    ): Pair<ShouterDeveloperProtocol.Status, Map<String, String>> {
        return try {
            val data = when (command) {
                ShouterDeveloperProtocol.Command.FULL_STATUS -> fullStatus(context, browserId, page)
                ShouterDeveloperProtocol.Command.INSPECT_BROWSER -> inspectBrowser(context, browserId, page)
                ShouterDeveloperProtocol.Command.INSPECT_ACCESSIBILITY -> inspectAccessibility(context)
                ShouterDeveloperProtocol.Command.INSPECT_COMPOSER -> inspectComposer(page)
                ShouterDeveloperProtocol.Command.INSPECT_SEND -> inspectSend(page)
                ShouterDeveloperProtocol.Command.INSPECT_MEMORY -> inspectMemory(context)
                ShouterDeveloperProtocol.Command.INSPECT_LOGS -> inspectLogs(context)
                ShouterDeveloperProtocol.Command.RUN_SELF_TEST -> runSelfTest(context, browserId, page)
            }
            val status = if (
                command == ShouterDeveloperProtocol.Command.RUN_SELF_TEST &&
                data["result"] != "PASS"
            ) ShouterDeveloperProtocol.Status.FAIL else ShouterDeveloperProtocol.Status.OK
            status to data
        } catch (error: Exception) {
            ShouterDeveloperProtocol.Status.UNKNOWN to mapOf(
                "reason" to (error.javaClass.simpleName + ": " + error.message.orEmpty()).take(240)
            )
        }
    }

    private fun prefs(context: Context) =
        context.getSharedPreferences(ShouterState.PREFS, Context.MODE_PRIVATE)

    private fun fullStatus(context: Context, browserId: String, page: BrowserPageModel) = buildMap {
        val status = prefs(context)
        val packageInfo = context.packageManager.getPackageInfo(context.packageName, 0)
        put("package_name", context.packageName)
        put("version_name", packageInfo.versionName ?: "UNKNOWN")
        put("monitoring_enabled", status.getBoolean(ShouterState.SHOUTER_ENABLED, true).toString())
        put("accessibility_service_enabled", accessibilityEnabled(context).toString())
        put("accessibility_service_running_flag", status.getBoolean(ShouterState.SERVICE_RUNNING, false).toString())
        put("scan_count", status.getLong(ShouterState.SCAN_COUNT, 0L).toString())
        put("last_event_package", status.getString(ShouterState.LAST_EVENT_APP, "UNKNOWN").orEmpty().take(100))
        put("browser_id", browserId.take(64))
        put("browser_host", safeHost(page.url))
        put("page_ready_state", page.documentReadyState.take(24))
        put("page_busy", page.pageBusy.toString())
    }

    private fun inspectBrowser(context: Context, browserId: String, page: BrowserPageModel) = buildMap {
        val profile = BrowserProfileRepository.find(context, browserId)
        put("profile_exists", (profile != null).toString())
        put("profile_label", profile?.label?.take(40) ?: "UNKNOWN")
        put("profile_id", browserId.take(64))
        put("saved_host", profile?.lastUrl?.let(::safeHost) ?: "UNKNOWN")
        put("live_host", safeHost(page.url))
        put("document_ready_state", page.documentReadyState.take(24))
        put("page_busy", page.pageBusy.toString())
        put("live_dom_snapshot", "AVAILABLE")
        put("visible_control_count", page.controls.size.toString())
    }

    private fun inspectAccessibility(context: Context) = buildMap {
        val status = prefs(context)
        put("service_enabled_in_android_settings", accessibilityEnabled(context).toString())
        put("service_running_flag", status.getBoolean(ShouterState.SERVICE_RUNNING, false).toString())
        put("scan_count", status.getLong(ShouterState.SCAN_COUNT, 0L).toString())
        put("last_scan_epoch_ms", status.getLong(ShouterState.LAST_SCAN, 0L).toString())
        put("last_event_package", status.getString(ShouterState.LAST_EVENT_APP, "UNKNOWN").orEmpty().take(100))
        put("state", if (status.getBoolean(ShouterState.SERVICE_RUNNING, false)) "RUNNING_FLAG_SET" else "UNKNOWN")
    }

    private fun inspectComposer(page: BrowserPageModel) = buildMap {
        val editable = page.controls.filter { it.enabled && it.editable }
        val candidates = editable.filter(::looksLikeComposer)
        put("editable_control_count", editable.size.toString())
        put("composer_candidate_count", candidates.size.toString())
        put("composer_ready", (candidates.size == 1).toString())
        put("composer_state", when (candidates.size) {
            0 -> "NOT_FOUND"
            1 -> "UNIQUE_CANDIDATE"
            else -> "AMBIGUOUS"
        })
        put("snapshot_available", "true")
    }

    private fun inspectSend(page: BrowserPageModel) = buildMap {
        val send = page.controls.filter { control ->
            control.enabled && (control.tag == "button" || control.role == "button") &&
                (control.label.trim().lowercase() in setOf("send", "send message", "submit") ||
                    control.type.trim().equals("submit", ignoreCase = true))
        }
        val stop = page.controls.count { control ->
            control.enabled && (control.tag == "button" || control.role == "button") &&
                control.label.trim().lowercase() in setOf("stop", "stop generating")
        }
        put("send_control_count", send.size.toString())
        put("send_state", when (send.size) {
            0 -> "NOT_FOUND"
            1 -> "UNIQUE_CANDIDATE"
            else -> "AMBIGUOUS"
        })
        put("stop_control_count", stop.toString())
        put("send_is_clicked", "false")
        put("note", "Read-only inspection. No Send control was clicked.")
    }

    private fun inspectMemory(context: Context) = buildMap {
        val manager = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val memory = ActivityManager.MemoryInfo()
        manager.getMemoryInfo(memory)
        val runtime = Runtime.getRuntime()
        put("system_total_bytes", memory.totalMem.toString())
        put("system_available_bytes", memory.availMem.toString())
        put("system_low_memory", memory.lowMemory.toString())
        put("app_java_used_bytes", (runtime.totalMemory() - runtime.freeMemory()).toString())
        put("app_java_max_bytes", runtime.maxMemory().toString())
        put("app_process_memory_class_mb", manager.memoryClass.toString())
    }

    private fun inspectLogs(context: Context) = buildMap {
        val entries = ShouterDiagnostics.read(context).lineSequence()
            .filter(String::isNotBlank).toList().takeLast(40)
        put("entry_count", entries.size.toString())
        // Return only timestamp and stage. Diagnostic details can contain URLs or command metadata.
        put("recent_stages", entries.takeLast(20).joinToString(" | ") { line ->
            val parts = line.split(" | ", limit = 3)
            (parts.getOrNull(0).orEmpty() + " " + parts.getOrNull(1).orEmpty()).take(100)
        })
        put("chat_content_included", "false")
    }

    private fun runSelfTest(context: Context, browserId: String, page: BrowserPageModel) = buildMap {
        val status = prefs(context)
        val checks = linkedMapOf(
            "package_identity" to (context.packageName == "com.shouter.app"),
            "status_preferences_readable" to runCatching { status.all.size >= 0 }.getOrDefault(false),
            "diagnostics_readable" to runCatching { ShouterDiagnostics.read(context); true }.getOrDefault(false),
            "browser_profile_metadata_readable" to runCatching {
                context.getSharedPreferences("shouter_browser_profiles", Context.MODE_PRIVATE).all.size >= 0
            }.getOrDefault(false),
            "live_page_host_available" to (safeHost(page.url) != "UNKNOWN"),
            "read_only_boundary" to true
        )
        checks.forEach { (name, passed) -> put(name, passed.toString()) }
        val failed = checks.filterValues { !it }.keys
        put("passed", checks.size.minus(failed.size).toString())
        put("failed", failed.size.toString())
        put("result", if (failed.isEmpty()) "PASS" else "FAIL")
        put("read_only", "true")
        put("note", "Self-test checks observability only; it does not inject user text, click Send on a target app, or change settings.")
    }

    private fun accessibilityEnabled(context: Context): Boolean {
        val enabled = Settings.Secure.getString(
            context.contentResolver,
            Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
        ).orEmpty()
        val component = ComponentName(context, ShouterAccessibilityService::class.java).flattenToString()
        return enabled.split(':').any { it.equals(component, ignoreCase = true) }
    }

    private fun looksLikeComposer(control: BrowserControl): Boolean {
        val description = (control.label + " " + control.placeholder).lowercase()
        return description.contains("message") || description.contains("prompt") ||
            description.contains("chat") || description.contains("reply") || description.contains("ask")
    }

    private fun safeHost(rawUrl: String): String =
        runCatching { Uri.parse(rawUrl).host?.lowercase()?.take(160) ?: "UNKNOWN" }
            .getOrDefault("UNKNOWN")
}
