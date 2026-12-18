package org.hei.shouter.platform

import android.view.accessibility.AccessibilityEvent

/**
 * Shouter captures text from every eligible ChatGPT and Chrome accessibility source.
 * Editable nodes are included so command recognition is not blind to composer events.
 */
internal object CommandSourcePolicy {
    fun shouldParseSource(isEditable: Boolean): Boolean = true

    fun shouldUseEventTextFallback(eventType: Int, sourceAvailable: Boolean): Boolean = true
}
