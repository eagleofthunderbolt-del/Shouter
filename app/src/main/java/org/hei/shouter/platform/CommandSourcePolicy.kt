package org.hei.shouter.platform

import android.view.accessibility.AccessibilityEvent

/**
 * Fail-closed command-source rules. Commands must come from posted, non-editable
 * content, never from a composer that is still receiving keystrokes.
 */
internal object CommandSourcePolicy {
    fun shouldParseSource(isEditable: Boolean): Boolean = !isEditable

    fun shouldUseEventTextFallback(eventType: Int, sourceAvailable: Boolean): Boolean =
        sourceAvailable || eventType != AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED
}
