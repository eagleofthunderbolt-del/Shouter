package com.shouter.app

import android.content.Context

/** Exact diagnostic preferences owned by one deleted browser profile. */
internal fun internalBrowserDiagnosticPreferenceKeys(browserId: String): List<String> = listOf(
    "events_$browserId",
    "status_$browserId",
    "status_time_$browserId"
)

/**
 * Drops only Shouter diagnostic metadata for a profile that the user explicitly deleted.
 * Synchronizing on the diagnostics object serializes cleanup with record() writes.
 */
internal fun clearDeletedBrowserProfileDiagnostics(context: Context, browserId: String) {
    synchronized(InternalBrowserDiagnostics) {
        val editor = context.getSharedPreferences(
            "shouter_internal_browser_diagnostics",
            Context.MODE_PRIVATE
        ).edit()
        internalBrowserDiagnosticPreferenceKeys(browserId).forEach(editor::remove)
        editor.apply()
    }
}
