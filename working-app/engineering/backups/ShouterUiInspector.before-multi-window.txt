package com.shouter.app

import android.content.Context
import android.graphics.Rect
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo

/**
 * Captures UI control metadata without reading node.text or storing arbitrary descriptions.
 */
object ShouterUiInspector {
    private const val MAX_VISITED = 2500
    private const val MAX_ROWS = 120
    private const val MIN_CAPTURE_INTERVAL_MS = 500L
    private val lastCaptureAt = mutableMapOf<String, Long>()

    private val safeControlDescriptions = setOf(
        "send", "send message", "stop", "voice", "microphone", "attach",
        "add", "new chat", "menu", "more", "submit", "search", "close",
        "cancel", "retry", "continue", "edit", "copy", "share", "settings",
        "back", "regenerate", "read aloud", "open navigation menu", "add files"
    )

    @Synchronized
    fun capture(context: Context, root: AccessibilityNodeInfo, packageName: String, windowId: Int, force: Boolean = false) {
        val now = SystemClock.elapsedRealtime()
        val previousCapture = lastCaptureAt[packageName] ?: 0L
        if (!force && now - previousCapture < MIN_CAPTURE_INTERVAL_MS) return
        lastCaptureAt[packageName] = now

        val rows = mutableListOf<String>()
        var visited = 0

        fun visit(node: AccessibilityNodeInfo, path: String, parentClass: String) {
            if (visited >= MAX_VISITED || rows.size >= MAX_ROWS) return
            visited++
            val className = node.className?.toString().orEmpty()
            val isControl = node.isClickable || node.isLongClickable || node.isFocusable ||
                node.isEditable || className.endsWith("Button") ||
                className.endsWith("EditText") || className.contains("ImageButton")

            if (isControl) {
                val bounds = Rect()
                node.getBoundsInScreen(bounds)
                val description = node.contentDescription?.toString()
                    ?.trim()
                    ?.lowercase()
                    ?.takeIf { it in safeControlDescriptions }
                    ?: "-"
                val viewId = node.viewIdResourceName
                    ?.takeIf { it.length <= 120 && it.none(Char::isISOControl) }
                    ?: "-"
                rows += "path=$path | parentClass=${parentClass.ifEmpty { "-" }} | class=$className" +
                    " | desc=$description | viewId=$viewId | children=${node.childCount}" +
                    " | clickable=${node.isClickable} | longClickable=${node.isLongClickable}" +
                    " | focusable=${node.isFocusable} | editable=${node.isEditable}" +
                    " | enabled=${node.isEnabled} | bounds=${bounds.flattenToString()}"
            }

            for (index in 0 until node.childCount) {
                if (visited >= MAX_VISITED || rows.size >= MAX_ROWS) break
                val child = node.getChild(index) ?: continue
                visit(child, if (path.isEmpty()) index.toString() else "$path.$index", className)
            }
        }

        visit(root, "", "")
        val prefs = context.getSharedPreferences(ShouterState.PREFS, Context.MODE_PRIVATE)
        val key = ShouterState.UI_INSPECTION_PREFIX + packageName
        val report = buildString {
            appendLine("APP: $packageName")
            appendLine("WINDOW_ID: $windowId")
            appendLine("CAPTURED_AT: ${System.currentTimeMillis()}")
            appendLine("VISITED_NODES: $visited")
            appendLine("CONTROL_ROWS: ${rows.size}")
            appendLine("NOTE: Node text and arbitrary descriptions are excluded. Only allowlisted control labels are shown.")
            rows.forEach(::appendLine)
            if (visited >= MAX_VISITED) appendLine("[Traversal limit reached]")
            if (rows.size >= MAX_ROWS) appendLine("[Control row limit reached]")
        }

        val previous = prefs.getString(key, null)
        if (previous == null || previous.substringAfter("CAPTURED_AT: ", "").substringAfter('\n', "") !=
            report.substringAfter("CAPTURED_AT: ", "").substringAfter('\n', "")) {
            prefs.edit().putString(key, report).apply()
        }
    }
}
