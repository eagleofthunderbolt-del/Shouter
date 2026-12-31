package com.shouter.app

import org.json.JSONObject
import org.json.JSONTokener

/**
 * WebView.evaluateJavascript returns JSON-encoded results. New snapshots return
 * an object directly; accepting the previous string-wrapped form keeps parsing
 * compatible with an in-flight or older snapshot script.
 */
internal fun parseBrowserSnapshotRoot(raw: String?): JSONObject? {
    if (raw.isNullOrBlank() || raw == "null") return null
    return try {
        when (val decoded = JSONTokener(raw).nextValue()) {
            is JSONObject -> decoded
            is String -> JSONObject(decoded)
            else -> null
        }
    } catch (_: Exception) {
        null
    }
}
