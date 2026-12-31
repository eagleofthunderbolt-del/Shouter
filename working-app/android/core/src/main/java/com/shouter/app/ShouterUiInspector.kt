package com.shouter.app

import android.content.Context
import android.graphics.Rect
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo

/**
 * Captures UI control metadata without reading node.text or storing arbitrary descriptions.
 * Reports are kept separately per accessibility window, then combined for the existing Copy UI Inspection button.
 */
/**
 * Bounds the per-window capture-throttle map to keys used in the recent
 * inspection window. This map only suppresses captures for one second, so
 * entries older than ten seconds cannot affect behavior.
 *
 * Caller serializes access; ShouterUiInspector.capture is synchronized.
 */
internal object UiInspectionCaptureThrottle {
    private const val MIN_CAPTURE_INTERVAL_MS = 1_000L
    private const val MAX_ENTRY_AGE_MS = 10_000L

    fun shouldCapture(
        lastCaptureAt: MutableMap<String, Long>,
        captureKey: String,
        nowElapsedMs: Long,
        force: Boolean
    ): Boolean {
        lastCaptureAt.entries.removeAll { nowElapsedMs - it.value >= MAX_ENTRY_AGE_MS }
        val previousCapture = lastCaptureAt[captureKey] ?: 0L
        if (!force && nowElapsedMs - previousCapture < MIN_CAPTURE_INTERVAL_MS) return false
        lastCaptureAt[captureKey] = nowElapsedMs
        return true
    }
}

object ShouterUiInspector {
    private const val MAX_VISITED = 1200
    private const val MAX_ROWS = 120
    private const val MAX_WINDOWS = 8
    private const val MIN_CAPTURE_INTERVAL_MS = 1_000L
    private const val WINDOW_REPORT_MAX_AGE_MS = 10_000L

    private data class WindowReport(
        val capturedAtElapsed: Long,
        val content: String
    )

    private val lastCaptureAt = mutableMapOf<String, Long>()
    private val windowReports = mutableMapOf<String, LinkedHashMap<Int, WindowReport>>()

    private val safeControlDescriptions = setOf(
        "send", "send message", "stop", "voice", "microphone", "attach",
        "add", "new chat", "menu", "more", "submit", "search", "close",
        "cancel", "retry", "continue", "edit", "copy", "share", "settings",
        "back", "regenerate", "read aloud", "open navigation menu", "add files"
    )

    @Synchronized
    fun capture(
        context: Context,
        root: AccessibilityNodeInfo,
        packageName: String,
        windowId: Int,
        force: Boolean = false
    ) {
        val now = SystemClock.elapsedRealtime()
        val captureKey = "$packageName:$windowId"
        if (!UiInspectionCaptureThrottle.shouldCapture(lastCaptureAt, captureKey, now, force)) return

        val rows = mutableListOf<String>()
        var visited = 0
        var editableFound = false

        fun visit(node: AccessibilityNodeInfo, path: String, parentClass: String) {
            if (visited >= MAX_VISITED || rows.size >= MAX_ROWS) return
            visited++
            val className = node.className?.toString().orEmpty()
            if (node.isEditable) editableFound = true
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
                val child = try { node.getChild(index) } catch (_: RuntimeException) { null } ?: continue
                try {
                    visit(child, if (path.isEmpty()) index.toString() else "$path.$index", className)
                } finally {
                    try { child.recycle() } catch (_: RuntimeException) { }
                }
            }
        }

        visit(root, "", "")
        val rootBounds = Rect()
        root.getBoundsInScreen(rootBounds)
        val windowReport = buildString {
            appendLine("WINDOW_ID: $windowId")
            appendLine("CAPTURED_AT: ${System.currentTimeMillis()}")
            appendLine("ROOT_CLASS: ${root.className?.toString().orEmpty()}")
            appendLine("ROOT_CHILDREN: ${root.childCount}")
            appendLine("ROOT_BOUNDS: ${rootBounds.flattenToString()}")
            appendLine("VISITED_NODES: $visited")
            appendLine("EDITABLE_NODE_FOUND: $editableFound")
            appendLine("CONTROL_ROWS: ${rows.size}")
            rows.forEach(::appendLine)
            if (visited >= MAX_VISITED) appendLine("[Traversal limit reached]")
            if (rows.size >= MAX_ROWS) appendLine("[Control row limit reached]")
        }

        val reports = windowReports.getOrPut(packageName) { linkedMapOf() }
        reports.entries.removeAll { now - it.value.capturedAtElapsed > WINDOW_REPORT_MAX_AGE_MS }
        reports[windowId] = WindowReport(now, windowReport)
        while (reports.size > MAX_WINDOWS) {
            val oldest = reports.minByOrNull { it.value.capturedAtElapsed }?.key ?: break
            reports.remove(oldest)
        }

        val combinedReport = buildString {
            appendLine("APP: $packageName")
            appendLine("WINDOWS_CAPTURED: ${reports.size}")
            appendLine("NOTE: Node text and arbitrary descriptions are excluded. Only allowlisted control labels are shown.")
            reports.values
                .sortedBy { it.content.substringAfter("WINDOW_ID: ").substringBefore('\n').toIntOrNull() ?: Int.MAX_VALUE }
                .forEach { report ->
                    appendLine()
                    append(report.content)
                }
        }

        val prefs = context.getSharedPreferences(ShouterState.PREFS, Context.MODE_PRIVATE)
        prefs.edit()
            .putString(ShouterState.UI_INSPECTION_PREFIX + packageName, combinedReport)
            .apply()
    }
}
