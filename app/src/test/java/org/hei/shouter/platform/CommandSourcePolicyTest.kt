package org.hei.shouter.platform

import android.view.accessibility.AccessibilityEvent
import org.junit.Assert.assertTrue
import org.junit.Test

class CommandSourcePolicyTest {
    @Test fun includesEditableComposerSources() {
        assertTrue(CommandSourcePolicy.shouldParseSource(isEditable = true))
        assertTrue(CommandSourcePolicy.shouldParseSource(isEditable = false))
    }

    @Test fun allowsEventTextFallbackForKeystrokeEventsWithoutSource() {
        assertTrue(CommandSourcePolicy.shouldUseEventTextFallback(
            AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED, sourceAvailable = false
        ))
    }

    @Test fun allowsEventTextFallbackForEverySupportedEventType() {
        assertTrue(CommandSourcePolicy.shouldUseEventTextFallback(
            AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED, sourceAvailable = false
        ))
        assertTrue(CommandSourcePolicy.shouldUseEventTextFallback(
            AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED, sourceAvailable = true
        ))
    }
}
