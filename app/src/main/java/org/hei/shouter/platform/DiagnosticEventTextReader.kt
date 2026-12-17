package org.hei.shouter.platform

import android.view.accessibility.AccessibilityEvent

/** Reads text from one accessibility event only; never joins fragments or traverses a tree. */
internal object DiagnosticEventTextReader {
    fun acceptsEvent(eventType: Int, contentChangeTypes: Int): Boolean =
        (eventType == AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED &&
            contentChangeTypes and AccessibilityEvent.CONTENT_CHANGE_TYPE_TEXT != 0) ||
            eventType == AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED

    /**
     * Only one event text item is eligible, and only after the caller has obtained
     * the source node and confirmed that it is not editable. A missing source must
     * never be passed here.
     */
    fun singleTextPayload(
        event: AccessibilityEvent,
        sourceAvailable: Boolean,
        sourceIsEditable: Boolean
    ): CharSequence? {
        if (!sourceAvailable || sourceIsEditable) return null
        if (!acceptsEvent(event.eventType, event.contentChangeTypes)) return null
        val values = event.text
        return if (values.size == 1) values[0] else null
    }
}