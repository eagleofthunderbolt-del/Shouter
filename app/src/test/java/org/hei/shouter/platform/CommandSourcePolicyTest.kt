package org.hei.shouter.platform

import android.view.accessibility.AccessibilityEvent
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CommandSourcePolicyTest {
    @Test fun ignoresEditableComposerSources() {
        assertFalse(CommandSourcePolicy.shouldParseSource(isEditable = true))
        assertTrue(CommandSourcePolicy.shouldParseSource(isEditable = false))
    }

    @Test fun doesNotUseTextItemFallbackForSourceUnavailableKeystrokeEvents() {
        assertFalse(CommandSourcePolicy.shouldUseEventTextFallback(
            AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED, sourceAvailable = false
        ))
    }

    @Test fun keepsFallbackForNonKeystrokeEventsWhenSourceIsUnavailable() {
        assertTrue(CommandSourcePolicy.shouldUseEventTextFallback(
            AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED, sourceAvailable = false
        ))
    }

    @Test fun sourceBackedViewTextChangedEventsRemainEligibleForNonEditableSourceCheck() {
        assertTrue(CommandSourcePolicy.shouldUseEventTextFallback(
            AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED, sourceAvailable = true
        ))
    }
}
