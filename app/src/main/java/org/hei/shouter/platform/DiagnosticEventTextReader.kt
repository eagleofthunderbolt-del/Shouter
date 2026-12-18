package org.hei.shouter.platform

import android.view.accessibility.AccessibilityEvent

/** Reads one text item from one supported accessibility event; never joins fragments. */
internal object DiagnosticEventTextReader {
    fun acceptsEvent(eventType: Int, contentChangeTypes: Int): Boolean =
        (eventType == AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED &&
            contentChangeTypes and AccessibilityEvent.CONTENT_CHANGE_TYPE_TEXT != 0) ||
            eventType == AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED

    /** No source-node or editability check is needed to read the event's own text payload. */
    fun singleTextPayload(event: AccessibilityEvent): CharSequence? {
        if (!acceptsEvent(event.eventType, event.contentChangeTypes)) return null
        val values = event.text
        return if (values.size == 1) values[0] else null
    }
}