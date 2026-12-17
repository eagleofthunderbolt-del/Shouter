package org.hei.shouter.platform

import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.TextView
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.hei.shouter.core.BoundedConversationSnapshotBuilder
import org.hei.shouter.core.ConversationCaptureResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AccessibilityConversationNodeTest {
    private val context
        get() = InstrumentationRegistry.getInstrumentation().targetContext

    @Test
    fun adapterExposesOnlyTheSuppliedNodeTextToBoundedBuilder() {
        val view = TextView(context).apply {
            text = "controlled test text"
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
        }
        val info = view.createAccessibilityNodeInfo()

        val result = BoundedConversationSnapshotBuilder().capture(
            AccessibilityConversationNode.takeOwnership(info)
        )

        assertEquals(
            ConversationCaptureResult.Complete("controlled test text"),
            result
        )
    }

    @Test
    fun oversizedAccessibilityTextIsRejectedByBoundedBuilder() {
        val view = TextView(context).apply {
            text = "x".repeat(101)
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
        }

        val result = BoundedConversationSnapshotBuilder(maxTextCharacters = 100).capture(
            AccessibilityConversationNode.takeOwnership(view.createAccessibilityNodeInfo())
        )

        assertEquals(
            ConversationCaptureResult.Incomplete("text character limit reached"),
            result
        )
    }

    @Test
    fun releaseIsIdempotent() {
        val view = TextView(context).apply { text = "release test" }
        val adapter = AccessibilityConversationNode.takeOwnership(
            view.createAccessibilityNodeInfo()
        )!!

        adapter.release()
        adapter.release()
    }

    @Test
    fun nullNodeIsUnavailable() {
        assertEquals(
            ConversationCaptureResult.Unavailable,
            BoundedConversationSnapshotBuilder().capture(
                AccessibilityConversationNode.takeOwnership(null)
            )
        )
    }
}
