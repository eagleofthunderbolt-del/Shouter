package org.hei.shouter.platform

import android.view.accessibility.AccessibilityEvent
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class DiagnosticEventTextReaderFallbackTest {
    @Test
    fun windowContentChangedReturnsEachEventTextItemIndependently() {
        val event = AccessibilityEvent.obtain(AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED)
        try {
            event.contentChangeTypes = AccessibilityEvent.CONTENT_CHANGE_TYPE_TEXT
            event.text.add("ordinary text")
            event.text.add("//Shouter-NotifyButContinue (single item among several)")
            val payloads = DiagnosticEventTextReader.textPayloads(event)
            assertEquals(2, payloads.size)
            assertEquals("ordinary text", payloads[0].toString())
            assertEquals("//Shouter-NotifyButContinue (single item among several)", payloads[1].toString())
            assertTrue(payloads[0] !== payloads[1])
        } finally {
            event.recycle()
        }
    }

    @Test
    fun viewTextChangedReturnsItemsWithoutJoiningThem() {
        val event = AccessibilityEvent.obtain(AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED)
        try {
            event.text.add("//Shouter-NotifyOwner")
            event.text.add("(payload)")
            val payloads = DiagnosticEventTextReader.textPayloads(event)
            assertEquals(2, payloads.size)
            assertEquals("//Shouter-NotifyOwner", payloads[0].toString())
            assertEquals("(payload)", payloads[1].toString())
        } finally {
            event.recycle()
        }
    }

    @Test
    fun emptyUnsupportedAndWindowEventsWithoutTextFlagReturnNoItems() {
        val empty = AccessibilityEvent.obtain(AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED)
        val unsupported = AccessibilityEvent.obtain(AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED)
        val windowWithoutTextFlag = AccessibilityEvent.obtain(AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED)
        try {
            assertTrue(DiagnosticEventTextReader.textPayloads(empty).isEmpty())
            unsupported.text.add("//Shouter-ImDeactivating")
            windowWithoutTextFlag.text.add("//Shouter-ImDeactivating")
            assertTrue(DiagnosticEventTextReader.textPayloads(unsupported).isEmpty())
            assertEquals(
                listOf("//Shouter-ImDeactivating"),
                DiagnosticEventTextReader.textPayloads(windowWithoutTextFlag).map { it.toString() }
            )
        } finally {
            empty.recycle()
            unsupported.recycle()
            windowWithoutTextFlag.recycle()
        }
    }
}