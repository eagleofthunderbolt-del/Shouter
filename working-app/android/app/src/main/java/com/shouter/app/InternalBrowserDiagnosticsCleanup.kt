package com.shouter.app

import android.content.Context

/** Exact diagnostic preferences owned by one deleted browser profile. */
internal fun internalBrowserDiagnosticPreferenceKeys(browserId: String): List<String> = listOf(
    "events_$browserId",
    "status_$browserId",
    "status_time_$browserId"
)

/** Delegates to the diagnostics owner so all writes and deletion share one lock. */
internal fun clearDeletedBrowserProfileDiagnostics(context: Context, browserId: String): Boolean =
    InternalBrowserDiagnostics.clearProfile(context, browserId)
