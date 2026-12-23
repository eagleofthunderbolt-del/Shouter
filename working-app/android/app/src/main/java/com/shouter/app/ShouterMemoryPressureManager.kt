package com.shouter.app

import android.app.ActivityManager
import android.content.ComponentCallbacks2
import android.content.Context
import android.os.Debug
import android.os.SystemClock
import android.webkit.WebView

/**
 * Responds to Android memory-pressure callbacks without trying to manage other
 * applications. WebView.clearCache(false) clears the WebView resource memory
 * cache for this app; it does not clear cookies, site storage, or conversations.
 *
 * The WebViews themselves are deliberately retained so live browser sessions
 * and command monitors are not disrupted.
 */
internal object ShouterMemoryPressureManager {
    const val PREF_ENABLED = "memory_pressure_manager_enabled"
    private const val CACHE_TRIM_COOLDOWN_MS = 60_000L
    private val lock = Any()
    private var lastCacheTrimAtMs = 0L

    fun handle(
        context: Context,
        stage: String,
        level: Int?,
        webViews: Collection<WebView>,
        profileIds: Collection<String>
    ) {
        val appContext = context.applicationContext
        val activityManager = appContext.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val memory = ActivityManager.MemoryInfo()
        activityManager.getMemoryInfo(memory)

        val runtime = Runtime.getRuntime()
        val heapUsed = runtime.totalMemory() - runtime.freeMemory()
        val debugMemory = Debug.MemoryInfo()
        Debug.getMemoryInfo(debugMemory)
        val appPssKb = debugMemory.totalPss

        val moderateLevel = level == ComponentCallbacks2.TRIM_MEMORY_RUNNING_MODERATE
        val highLevel = level == ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW
        val criticalLevel = level == ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL ||
            (level != null && level >= ComponentCallbacks2.TRIM_MEMORY_BACKGROUND)

        val threshold = memory.threshold.coerceAtLeast(1L)
        val critical = memory.lowMemory || criticalLevel || memory.availMem <= threshold
        val high = !critical && (highLevel || memory.availMem <= threshold + threshold / 2)
        val moderate = !critical && !high &&
            (moderateLevel || memory.availMem <= threshold * 2)

        val pressure = when {
            critical -> "CRITICAL"
            high -> "HIGH"
            moderate -> "MODERATE"
            else -> "NORMAL"
        }

        val detail = buildString {
            append("pressure=$pressure ")
            if (level != null) append("level=$level ")
            append("availMemMb=${toMb(memory.availMem)} ")
            append("totalMemMb=${toMb(memory.totalMem)} ")
            append("lowMemory=${memory.lowMemory} ")
            append("thresholdMb=${toMb(memory.threshold)} ")
            append("appPssMb=${appPssKb / 1024} ")
            append("appHeapUsedMb=${toMb(heapUsed)} ")
            append("appHeapMaxMb=${toMb(runtime.maxMemory())}")
        }

        val enabled = appContext.getSharedPreferences(ShouterState.PREFS, Context.MODE_PRIVATE)
            .getBoolean(PREF_ENABLED, true)
        profileIds.distinct().forEach { profileId ->
            InternalBrowserDiagnostics.record(
                appContext,
                profileId,
                stage,
                detail + if (enabled) " managerEnabled=true" else " managerEnabled=false"
            )
        }

        if (!enabled) return

        // Moderate signals are recorded but do not trigger cache work. At high
        // or critical pressure, release only Shouter's disposable WebView cache.
        if (!high && !critical) return

        val webView = webViews.firstOrNull()
        if (webView == null) {
            profileIds.distinct().forEach { profileId ->
                InternalBrowserDiagnostics.record(
                    appContext,
                    profileId,
                    "MEMORY_CACHE_TRIM_SKIPPED",
                    "pressure=$pressure; no live WebView available; no session was created or destroyed"
                )
            }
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
            profileIds.distinct().forEach { profileId ->
                InternalBrowserDiagnostics.record(
                    appContext,
                    profileId,
                    "MEMORY_CACHE_TRIM_SKIPPED",
                    "pressure=$pressure; cache trim cooldown active"
                )
            }
            return
        }

        val cleared = try {
            // WebView resource cache is shared by this app's WebViews.
            // includeDiskFiles=false avoids deleting disk cache contents.
            webView.clearCache(false)
            true
        } catch (error: RuntimeException) {
            profileIds.distinct().forEach { profileId ->
                InternalBrowserDiagnostics.record(
                    appContext,
                    profileId,
                    "MEMORY_CACHE_TRIM_FAILED",
                    error.javaClass.simpleName + ": " + (error.message ?: "unknown")
                )
            }
            false
        }

        if (cleared) {
            profileIds.distinct().forEach { profileId ->
                InternalBrowserDiagnostics.record(
                    appContext,
                    profileId,
                    "MEMORY_CACHE_TRIM",
                    "pressure=$pressure; Shouter WebView in-memory resource cache cleared; " +
                        "cookies, local storage, login sessions, page documents and conversations untouched"
                )
            )
        }
    }

    private fun toMb(bytes: Long): Long = bytes / (1024L * 1024L)
}
