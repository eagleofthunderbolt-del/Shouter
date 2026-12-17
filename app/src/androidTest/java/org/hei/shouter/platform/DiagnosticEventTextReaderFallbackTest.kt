package org.hei.shouter.platform

import android.view.accessibility.AccessibilityEvent
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class DiagnosticEventTextReaderFallbackTest {
    @Test
    fun windowContentChangedReadsOneEventTextItemWithoutSourceMetadata() {
        val event = AccessibilityEvent.obtain(AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED)
        try {
            event.contentChangeTypes = AccessibilityEvent.CONTENT_CHANGE_TYPE_TEXT
            event.text.add("//Shouter-NotifyButContinue (single item)")
            assertTrue(DiagnosticEventTextReader.acceptsEvent(event.eventType, event.contentChangeTypes))
            assertEquals(
                "//Shouter-NotifyButContinue (single item)",
                DiagnosticEventTextReader.singleTextPayload(event).toString()
            )
            event.text.add("second item")
            assertNull(DiagnosticEventTextReader.singleTextPayload(event))
        } finally {
            event.recycle()
        }
    }

    @Test
    fun viewTextChangedReadsOneEventTextItemAndRejectsFragments() {
        val event = AccessibilityEvent.obtain(AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED)
        try {
            event.text.add("//Shouter-NotifyOwner (view event)")
            assertEquals(
                "//Shouter-NotifyOwner (view event)",
                DiagnosticEventTextReader.singleTextPayload(event).toString()
            )
            event.text.add("fragment")
            assertNull(DiagnosticEventTextReader.singleTextPayload(event))
        } finally {
            event.recycle()
        }
    }

    @Test
    fun unsupportedEventTypeAndWindowEventsWithoutTextFlagAreRejected() {
        val unsupported = AccessibilityEvent.obtain(AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED)
        val windowWithoutTextFlag = AccessibilityEvent.obtain(AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED)
        try {
            unsupported.text.add("//Shouter-ImDeactivating")
            windowWithoutTextFlag.text.add("//Shouter-ImDeactivating")
            assertNull(DiagnosticEventTextReader.singleTextPayload(unsupported))
            assertNull(DiagnosticEventTextReader.singleTextPayload(windowWithoutTextFlag))
        } finally {
            unsupported.recycle()
            windowWithoutTextFlag.recycle()
        }
    }
}