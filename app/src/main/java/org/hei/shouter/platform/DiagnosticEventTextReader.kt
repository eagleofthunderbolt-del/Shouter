package org.hei.shouter.platform

import android.view.accessibility.AccessibilityEvent

/** Reads event text items independently; it never joins items or combines events. */
internal object DiagnosticEventTextReader {
    fun acceptsEvent(eventType: Int, contentChangeTypes: Int): Boolean =
        (eventType == AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED &&
            contentChangeTypes and AccessibilityEvent.CONTENT_CHANGE_TYPE_TEXT != 0) ||
            eventType == AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED

    /** No source-node or editability check is needed to read the event's own text items. */
    fun textPayloads(event: AccessibilityEvent): List<CharSequence> {
        if (!acceptsEvent(event.eventType, event.contentChangeTypes)) return emptyList()
        return event.text.toList()
    }
}
