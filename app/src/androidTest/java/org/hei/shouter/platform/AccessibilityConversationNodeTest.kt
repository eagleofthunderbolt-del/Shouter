package org.hei.shouter.platform

import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.LinearLayout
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
    fun adapterTransfersChildNodesAndBuilderReleasesTheTree() {
        val child = TextView(context).apply {
            text = "child test text"
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
        }
        val root = LinearLayout(context).apply {
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
            addView(child)
        }
        val info = root.createAccessibilityNodeInfo()
        assertTrue("fixture must expose its child", info.childCount > 0)

        val result = BoundedConversationSnapshotBuilder().capture(
            AccessibilityConversationNode.takeOwnership(info)
        )

        assertTrue(
            "captured result should contain the supplied child text",
            result is ConversationCaptureResult.Complete &&
                result.text.contains("child test text")
        )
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
