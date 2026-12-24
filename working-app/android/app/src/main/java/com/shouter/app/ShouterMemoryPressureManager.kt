package com.shouter.app

import android.app.ActivityManager
import android.content.ComponentCallbacks2
import android.content.Context
import android.os.Debug
import android.os.SystemClock
import android.webkit.WebView

/**
 * Responds to Android memory pressure by releasing only Shouter-owned,
 * disposable WebView resource cache. It never manages other applications.
 * Cookies, local storage, disk cache, logins and conversations are preserved.
 */
internal object ShouterMemoryPressureManager {
    const val PREF_ENABLED = "memory_pressure_manager_enabled"
    private const val CACHE_TRIM_COOLDOWN_MS = 60_000L
    private const val PROCESS_MEMORY_DIAGNOSTIC_INTERVAL_MS = 30_000L
    private val lock = Any()
    private var lastCacheTrimAtMs = 0L
    private var lastProcessMemoryDiagnosticAtMs = 0L

    fun handle(
        context: Context,
        stage: String,
        level: Int?,
        webViews: Collection<WebView>,
        profileIds: Collection<String>,
        webViewProfileIds: Collection<String> = emptyList()
    ) {
        val appContext = context.applicationContext
        val activityManager =
            appContext.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val memory = ActivityManager.MemoryInfo()
        activityManager.getMemoryInfo(memory)

        val runtime = Runtime.getRuntime()
        val heapUsed = runtime.totalMemory() - runtime.freeMemory()
        val debugMemory = Debug.MemoryInfo()
        Debug.getMemoryInfo(debugMemory)

        val criticalLevel = level == ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL ||
            (level != null && level >= ComponentCallbacks2.TRIM_MEMORY_BACKGROUND)
        val highLevel = level == ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW
        val moderateLevel = level == ComponentCallbacks2.TRIM_MEMORY_RUNNING_MODERATE
        val threshold = memory.threshold.coerceAtLeast(1L)

        val critical = memory.lowMemory || criticalLevel || memory.availMem <= threshold
        val high = !critical &&
            (highLevel || memory.availMem <= threshold + threshold / 2L)
        val moderate = !critical && !high &&
            (moderateLevel || memory.availMem <= threshold * 2L)

        val pressure = when {
            critical -> "CRITICAL"
            high -> "HIGH"
            moderate -> "MODERATE"
            else -> "NORMAL"
        }

        val detail = buildString {
            append("pressure=").append(pressure).append(' ')
            if (level != null) append("level=").append(level).append(' ')
            append("availMemMb=").append(toMb(memory.availMem)).append(' ')
            append("totalMemMb=").append(toMb(memory.totalMem)).append(' ')
            append("lowMemory=").append(memory.lowMemory).append(' ')
            append("thresholdMb=").append(toMb(memory.threshold)).append(' ')
            append("appPssMb=").append(debugMemory.totalPss / 1024).append(' ')
            append("appHeapUsedMb=").append(toMb(heapUsed)).append(' ')
            append("appHeapMaxMb=").append(toMb(runtime.maxMemory())).append(' ')
            append("liveWebViews=").append(webViews.size).append(' ')
            append("workspaceProfiles=").append(profileIds.distinct().size).append(' ')
            append("liveWebViewProfiles=").append(webViewProfileIds.distinct().joinToString(",").ifBlank { "unmapped" })
        }

        val processMemory = if (high || critical) collectProcessMemoryIfDue(appContext, activityManager) else ""
        val diagnosticDetail = if (processMemory.isBlank()) detail else "$detail $processMemory"

        val enabled = appContext.getSharedPreferences(
            ShouterState.PREFS,
            Context.MODE_PRIVATE
        ).getBoolean(PREF_ENABLED, true)

        profileIds.distinct().forEach { profileId ->
            InternalBrowserDiagnostics.record(
                appContext,
                profileId,
                stage,
                diagnosticDetail + if (enabled) " managerEnabled=true" else " managerEnabled=false"
            )
        }

        if (!enabled || (!high && !critical)) return

        val webView = webViews.firstOrNull()
        if (webView == null) {
            recordForProfiles(
                appContext,
                profileIds,
                "MEMORY_CACHE_TRIM_SKIPPED",
                "pressure=$pressure; no live WebView; browser sessions left untouched"
            )
            return
        }

        val now = SystemClock.elapsedRealtime()
        val allowed = synchronized(lock) {
            if (now - lastCacheTrimAtMs >= CACHE_TRIM_COOLDOWN_MS) {
                lastCacheTrimAtMs = now
                true
            } else {
                false
            }
        }
        if (!allowed) {
            recordForProfiles(
                appContext,
                profileIds,
                "MEMORY_CACHE_TRIM_SKIPPED",
                "pressure=$pressure; 60-second cache-trim cooldown active"
            )
            return
        }

        val cleared = runCatching { webView.clearCache(false) }.isSuccess
        if (cleared) {
            recordForProfiles(
                appContext,
                profileIds,
                "MEMORY_CACHE_TRIM",
                "pressure=$pressure; Shouter WebView in-memory resource cache cleared; " +
                    "cookies, local storage, login sessions, page documents and conversations untouched"
            )
        } else {
            recordForProfiles(
                appContext,
                profileIds,
                "MEMORY_CACHE_TRIM_FAILED",
                "pressure=$pressure; WebView cache clear threw an exception"
            )
        }
    }

    /**
     * Samples Shouter-owned processes at most once per 30 seconds during high
     * pressure. This is diagnostic only: it never changes WebView lifecycle or
     * page state. Renderer processes are included when Android exposes them.
     */
    private fun collectProcessMemoryIfDue(
        context: Context,
        activityManager: ActivityManager
    ): String {
        val now = SystemClock.elapsedRealtime()
        val allowed = synchronized(lock) {
            if (now - lastProcessMemoryDiagnosticAtMs >= PROCESS_MEMORY_DIAGNOSTIC_INTERVAL_MS) {
                lastProcessMemoryDiagnosticAtMs = now
                true
            } else false
        }
        if (!allowed) return ""

        return runCatching {
            val packageName = context.packageName
            val processes = activityManager.runningAppProcesses.orEmpty().filter { process ->
                process.processName == packageName || process.processName.startsWith("$packageName:")
            }
            if (processes.isEmpty()) {
                "processMemory=unavailable_in_running_process_list"
            } else {
                val memory = activityManager.getProcessMemoryInfo(processes.map { it.pid }.toIntArray())
                val entries = processes.zip(memory).map { (process, info) ->
                    val renderer = process.processName.contains("sandboxed_process", ignoreCase = true) ||
                        process.processName.contains("privileged_process", ignoreCase = true)
                    val kind = if (renderer) "webview_renderer_candidate" else "app_process"
                    "$kind name=${process.processName.take(120)} pid=${process.pid} importance=${process.importance} " +
                        "pssMb=${info.totalPss / 1024} dalvikPssMb=${info.dalvikPss / 1024} " +
                        "nativePssMb=${info.nativePss / 1024} otherPssMb=${info.otherPss / 1024} " +
                        "privateDirtyMb=${info.totalPrivateDirty / 1024}"
                }
                val rendererCount = processes.count { process ->
                    process.processName.contains("sandboxed_process", ignoreCase = true) ||
                        process.processName.contains("privileged_process", ignoreCase = true)
                }
                "processMemory=[$entries] rendererProcessesVisible=$rendererCount"
            }
        }.getOrElse { error ->
            "processMemory=sample_failed:${error.javaClass.simpleName}"
        }
    }

    private fun recordForProfiles(
        context: Context,
        profileIds: Collection<String>,
        event: String,
        detail: String
    ) {
        profileIds.distinct().forEach { profileId ->
            InternalBrowserDiagnostics.record(context, profileId, event, detail)
        }
    }

    private fun toMb(bytes: Long): Long = bytes / (1024L * 1024L)
}
