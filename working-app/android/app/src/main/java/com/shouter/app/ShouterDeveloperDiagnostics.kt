package com.shouter.app

import android.app.ActivityManager
import android.content.ComponentName
import android.content.Context
import android.net.Uri
import android.provider.Settings

/** Read-only native diagnostics shared by Android instrumentation commands. */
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
            ShouterDeveloperProtocol.statusFor(command, data) to data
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
        put("page_model_received", "true")
        put("visible_control_count", page.controls.size.toString())
        put("note", "Reports the supplied native page model; does not independently prove a live WebView inspection.")
    }

    private fun inspectAccessibility(context: Context) = buildMap {
        val status = prefs(context)
        put("service_enabled_in_android_settings", accessibilityEnabled(context).toString())
        put("service_running_flag", status.getBoolean(ShouterState.SERVICE_RUNNING, false).toString())
        put("scan_count", status.getLong(ShouterState.SCAN_COUNT, 0L).toString())
        put("last_scan_epoch_ms", status.getLong(ShouterState.LAST_SCAN, 0L).toString())
        put("last_event_package", status.getString(ShouterState.LAST_EVENT_APP, "UNKNOWN").orEmpty().take(100))
        val enabled = accessibilityEnabled(context)
        val running = status.getBoolean(ShouterState.SERVICE_RUNNING, false)
        put("state", when {
            enabled && running -> "ENABLED_RUNNING_FLAG_SET"
            enabled -> "ENABLED_RUNNING_FLAG_NOT_SET"
            else -> "DISABLED"
        })
        put("running_flag_is_authoritative", "false")
        put("note", "Android settings confirms enablement; the persisted service-running flag is diagnostic evidence, not proof of current process liveness.")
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
        val checks = linkedMapOf<String, Boolean>()
        checks["package_identity"] = context.packageName == "com.shouter.app"
        checks["status_preferences_readable"] = runCatching { status.all.keys.all { it.isNotBlank() } }.getOrDefault(false)
        checks["diagnostics_store_readable"] = runCatching { ShouterDiagnostics.read(context); true }.getOrDefault(false)
        checks["browser_profile_repository_readable"] = runCatching { BrowserProfileRepository.find(context, browserId); true }.getOrDefault(false)
        checks["accessibility_settings_readable"] = runCatching { accessibilityEnabled(context); true }.getOrDefault(false)
        checks["memory_probe_readable"] = runCatching {
            val manager = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
            val memory = ActivityManager.MemoryInfo()
            manager.getMemoryInfo(memory)
            memory.totalMem > 0L
        }.getOrDefault(false)
        checks["page_snapshot_fixture_schema_valid"] = page.url.isNotBlank() && page.documentReadyState in setOf("loading", "interactive", "complete")
        checks.forEach { (name, passed) -> put(name, passed.toString()) }
        val failed = checks.filterValues { !it }.keys
        put("passed", (checks.size - failed.size).toString())
        put("failed", failed.size.toString())
        put("result", if (failed.isEmpty()) "PASS" else "FAIL")
        put("read_only", "true")
        put("evidence_scope", "native diagnostic provider, local app state, and supplied page-model schema only; no live target-app interaction")
        put("note", "A PASS confirms these local probes only. It does not certify accessibility delivery, live browser DOM, composer readiness, Send behavior, or physical-device compatibility.")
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
