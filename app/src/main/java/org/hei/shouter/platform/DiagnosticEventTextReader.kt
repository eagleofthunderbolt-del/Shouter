package org.hei.shouter.platform

import android.view.accessibility.AccessibilityEvent

/** Reads text from one accessibility event only; never joins fragments or traverses a tree. */
internal object DiagnosticEventTextReader {
    fun acceptsEvent(eventType: Int, contentChangeTypes: Int): Boolean =
        (eventType == AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED &&
            contentChangeTypes and AccessibilityEvent.CONTENT_CHANGE_TYPE_TEXT != 0) ||
            eventType == AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED

    /** Only one event text item is unambiguous enough to parse. */
    fun singleTextPayload(event: AccessibilityEvent, sourceIsEditable: Boolean): CharSequence? {
        if (sourceIsEditable || event.eventType != AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED) return null
        val values = event.text
        return if (values.size == 1) values[0] else null
    }
}