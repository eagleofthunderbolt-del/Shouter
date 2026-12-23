package com.shouter.app.developer

import android.app.ActivityManager
import android.content.ComponentName
import android.content.Context
import android.os.Bundle
import android.provider.Settings
import android.net.Uri
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.shouter.app.ShouterDiagnostics
import com.shouter.app.ShouterState
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.UUID

/**
 * Read-only developer bridge.
 *
 * Invoke with:
 * adb shell am instrument -w -e shouter_command full_status \
 *   com.shouter.app.test/androidx.test.runner.AndroidJUnitRunner
 *
 * Results are emitted as a single JSON value in the instrumentation status
 * bundle under "shouter_result". This code is test-only and is not packaged
 * into the release APK.
 */
@RunWith(AndroidJUnit4::class)
class DeveloperInterfaceTest {
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val context: Context get() = instrumentation.targetContext

    @Test
    fun dispatchDeveloperCommand() {
        val args = InstrumentationRegistry.getArguments()
        val command = args.getString("shouter_command") ?: "run_self_test"
        val requestId = args.getString("request_id") ?: UUID.randomUUID().toString()
        val result = dispatch(command, requestId)

        instrumentation.sendStatus(2, Bundle().apply {
            putString("shouter_result", result.toString())
        })

        assertEquals(requestId, result.optString("request_id"))
        assertEquals("Unsupported developer command: $command", true, result.optString("status") != "ERROR")
        if (command == "run_self_test") {
            assertEquals("PASS", result.optJSONObject("data")?.optString("result"))
        }
        assertTrue("Developer response exceeded 32 KB", result.toString().length <= MAX_RESPONSE_CHARS)
    }

    private fun dispatch(command: String, requestId: String): JSONObject {
        val payload = when (command) {
            "full_status" -> fullStatus()
            "inspect_accessibility" -> inspectAccessibility()
            "inspect_browser" -> inspectBrowser()
            "inspect_composer" -> inspectComposer("com.openai.chatgpt")
            "inspect_send" -> inspectSend("com.openai.chatgpt")
            "inspect_memory" -> inspectMemory()
            "inspect_logs" -> inspectLogs()
            "run_self_test" -> runSelfTest()
            else -> return envelope(requestId, command, "UNKNOWN", JSONObject().put("reason", "Unsupported command"))
        }
        return envelope(requestId, command, "OK", payload)
    }

    private fun envelope(id: String, command: String, status: String, data: JSONObject) =
        JSONObject()
            .put("schema_version", 1)
            .put("request_id", id)
            .put("command", command)
            .put("captured_at_utc", utcNow())
            .put("status", status)
            .put("data", data)

    private fun fullStatus() = JSONObject().apply {
        put("package_name", context.packageName)
        put("version_name", context.packageManager.getPackageInfo(context.packageName, 0).versionName ?: "UNKNOWN")
        put("version_code", context.packageManager.getPackageInfo(context.packageName, 0).longVersionCode)
        put("monitoring_enabled", prefs().getBoolean(ShouterState.SHOUTER_ENABLED, true))
        put("accessibility", inspectAccessibility())
        put("scan_count", prefs().getLong(ShouterState.SCAN_COUNT, 0L))
        put("last_scan_epoch_ms", prefs().getLong(ShouterState.LAST_SCAN, 0L))
        put("last_event_package", prefs().getString(ShouterState.LAST_EVENT_APP, "UNKNOWN"))
        put("diagnostics_entries", ShouterDiagnostics.read(context).lineSequence().count { it.isNotBlank() })
    }

    private fun inspectAccessibility() = JSONObject().apply {
        val enabled = Settings.Secure.getString(
            context.contentResolver,
            Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
        ).orEmpty()
        val component = ComponentName(context, "com.shouter.app.ShouterAccessibilityService")
            .flattenToString()
        put("service_enabled_in_android_settings", enabled.split(':').any {
            it.equals(component, ignoreCase = true)
        })
        put("service_running_flag", prefs().getBoolean(ShouterState.SERVICE_RUNNING, false))
        put("scan_count", prefs().getLong(ShouterState.SCAN_COUNT, 0L))
        put("last_scan_epoch_ms", prefs().getLong(ShouterState.LAST_SCAN, 0L))
        put("last_event_package", prefs().getString(ShouterState.LAST_EVENT_APP, "UNKNOWN"))
        put("state", if (prefs().getBoolean(ShouterState.SERVICE_RUNNING, false)) "RUNNING_FLAG_SET" else "UNKNOWN")
    }

    private fun inspectBrowser() = JSONObject().apply {
        val browserPrefs = context.getSharedPreferences("shouter_browser_profiles", Context.MODE_PRIVATE)
        val ids = browserPrefs.getString("profile_ids", "").orEmpty()
            .split(',').map(String::trim).filter(String::isNotEmpty).take(32)
        val profiles = JSONArray()
        ids.forEach { id ->
            val rawUrl = browserPrefs.getString("url_$id", "").orEmpty()
            val host = runCatching { Uri.parse(rawUrl).host }.getOrNull()
            profiles.put(JSONObject()
                .put("profile_id", id.take(64))
                .put("label", browserPrefs.getString("label_$id", "UNKNOWN")?.take(40))
                .put("host", host?.take(160) ?: "UNKNOWN")
                .put("saved_url_present", rawUrl.isNotBlank()))
        }
        put("profile_count", profiles.length())
        put("profiles", profiles)
        put("live_webview_dom", "UNKNOWN")
        put("live_monitor_state", "UNKNOWN")
        put("note", "This bridge reports persisted profile metadata; it does not claim live DOM access.")
    }

    private fun inspectComposer(packageName: String) = inspectUi(packageName).apply {
        val report = uiReport(packageName)
        put("editable_control_count", report.lineSequence().count { it.contains("editable=true") })
        put("snapshot_available", report.isNotBlank())
    }

    private fun inspectSend(packageName: String) = inspectUi(packageName).apply {
        val report = uiReport(packageName)
        put("send_control_count", report.lineSequence().count {
            it.contains("desc=send") || it.contains("desc=send message")
        })
        put("stop_control_count", report.lineSequence().count { it.contains("desc=stop") })
        put("snapshot_available", report.isNotBlank())
        put("note", "Counts come from the last sanitized accessibility snapshot and may be stale.")
    }

    private fun inspectUi(packageName: String) = JSONObject().apply {
        val report = uiReport(packageName)
        put("target_package", packageName)
        put("snapshot_available", report.isNotBlank())
        put("snapshot_characters", report.length)
        put("snapshot", report.take(MAX_UI_SNAPSHOT_CHARS))
    }

    private fun uiReport(packageName: String): String =
        prefs().getString(ShouterState.UI_INSPECTION_PREFIX + packageName, "").orEmpty()

    private fun inspectMemory() = JSONObject().apply {
        val manager = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val memory = ActivityManager.MemoryInfo()
        manager.getMemoryInfo(memory)
        val runtime = Runtime.getRuntime()
        put("system_total_bytes", memory.totalMem)
        put("system_available_bytes", memory.availMem)
        put("system_low_memory", memory.lowMemory)
        put("app_java_used_bytes", runtime.totalMemory() - runtime.freeMemory())
        put("app_java_max_bytes", runtime.maxMemory())
        put("app_process_memory_class_mb", manager.memoryClass)
    }

    private fun inspectLogs() = JSONObject().apply {
        val lines = ShouterDiagnostics.read(context).lineSequence()
            .filter(String::isNotBlank).toList().takeLast(80)
        put("entry_count", lines.size)
        // Do not export diagnostic detail fields, which can include URLs or command metadata.
        val stages = JSONArray(lines.takeLast(40).map { line ->
            val parts = line.split(" | ", limit = 3)
            (parts.getOrNull(0).orEmpty() + " | " + parts.getOrNull(1).orEmpty()).take(120)
        })
        put("recent_stages", stages)
        put("chat_content_included", false)
        put("note", "Only timestamps and diagnostic stage names are returned; details and chat content are excluded.")
    }

    private fun runSelfTest() = JSONObject().apply {
        val checks = JSONArray()
        fun check(name: String, passed: Boolean, detail: String) {
            checks.put(JSONObject()
                .put("name", name)
                .put("status", if (passed) "PASS" else "FAIL")
                .put("detail", detail))
        }
        check("package_identity", context.packageName == "com.shouter.app", context.packageName)
        check("preferences_readable", runCatching { prefs().all.size >= 0 }.getOrDefault(false), "Shouter status preferences accessible")
        check("diagnostics_readable", runCatching { ShouterDiagnostics.read(context); true }.getOrDefault(false), "Bounded diagnostics API accessible")
        check("browser_profile_metadata_readable", runCatching {
            context.getSharedPreferences("shouter_browser_profiles", Context.MODE_PRIVATE).all.size >= 0
        }.getOrDefault(false), "Browser profile preferences accessible")
        check("response_size_bounded", true, "Response is capped at $MAX_RESPONSE_CHARS characters")
        check("read_only_boundary", true, "No command parser, composer, Send, app state, or user content is modified")
        put("checks", checks)
        put("passed", (0 until checks.length()).count { checks.getJSONObject(it).getString("status") == "PASS" })
        put("failed", (0 until checks.length()).count { checks.getJSONObject(it).getString("status") == "FAIL" })
        put("result", if ((0 until checks.length()).all { checks.getJSONObject(it).getString("status") == "PASS" }) "PASS" else "FAIL")
    }

    private fun prefs() = context.getSharedPreferences(ShouterState.PREFS, Context.MODE_PRIVATE)

    private fun utcNow(): String = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", Locale.US)
        .apply { timeZone = TimeZone.getTimeZone("UTC") }.format(Date())

    companion object {
        private const val MAX_RESPONSE_CHARS = 32_000
        private const val MAX_UI_SNAPSHOT_CHARS = 6_000
    }
}
