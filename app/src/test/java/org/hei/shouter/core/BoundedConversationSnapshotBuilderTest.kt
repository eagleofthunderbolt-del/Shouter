package org.hei.shouter.core

import org.junit.Assert.assertEquals
import org.junit.Test

class BoundedConversationSnapshotBuilderTest {
    private class Node(
        override val text: CharSequence? = null,
        private val children: List<ConversationNode> = emptyList(),
        private val onReadChildCount: (() -> Int)? = null,
        private val onReadText: (() -> CharSequence?)? = null,
        private val onReadChild: ((Int) -> ConversationNode?)? = null
    ) : ConversationNode {
        override val childCount: Int
            get() = onReadChildCount?.invoke() ?: children.size

        override val text: CharSequence?
            get() = onReadText?.invoke() ?: fieldValue

        private val fieldValue: CharSequence? = text

        override fun childAt(index: Int): ConversationNode? =
            onReadChild?.invoke(index) ?: children.getOrNull(index)
    }

    @Test fun capturesTextInDeterministicDepthFirstOrder() {
        val root = Node(
            "root",
            listOf(
                Node("first", listOf(Node("nested"))),
                Node("second")
            )
        )
        assertEquals(
            ConversationCaptureResult.Complete("root\nfirst\nnested\nsecond"),
            BoundedConversationSnapshotBuilder().capture(root)
        )
    }

    @Test fun nullRootIsUnavailable() {
        assertEquals(
            ConversationCaptureResult.Unavailable,
            BoundedConversationSnapshotBuilder().capture(null)
        )
    }

    @Test fun exactTextLimitIsAcceptedWhenNothingIsTruncated() {
        assertEquals(
            ConversationCaptureResult.Complete("abc"),
            BoundedConversationSnapshotBuilder(maxTextCharacters = 3)
                .capture(Node("abc"))
        )
    }

    @Test fun textOverflowRejectsEntireSnapshotInsteadOfReturningPrefix() {
        assertEquals(
            ConversationCaptureResult.Incomplete("text character limit reached"),
            BoundedConversationSnapshotBuilder(maxTextCharacters = 3)
                .capture(Node("abcd"))
        )
    }

    @Test fun nodeLimitRejectsWhenChildrenRemain() {
        val root = Node("root", listOf(Node("one"), Node("two")))
        assertEquals(
            ConversationCaptureResult.Incomplete("node limit reached while children remained"),
            BoundedConversationSnapshotBuilder(maxNodes = 2).capture(root)
        )
    }

    @Test fun exactNodeLimitIsAcceptedWhenNoMoreNodesRemain() {
        val root = Node("root", listOf(Node("child")))
        assertEquals(
            ConversationCaptureResult.Complete("root\nchild"),
            BoundedConversationSnapshotBuilder(maxNodes = 2).capture(root)
        )
    }

    @Test fun depthLimitRejectsRemainingDescendants() {
        val root = Node("root", listOf(Node("child", listOf(Node("grandchild")))))
        assertEquals(
            ConversationCaptureResult.Incomplete("maximum tree depth reached while children remained"),
            BoundedConversationSnapshotBuilder(maxDepth = 1).capture(root)
        )
    }

    @Test fun missingChildMarksCaptureIncomplete() {
        val root = Node("root", onReadChildCount = { 1 }, onReadChild = { null })
        assertEquals(
            ConversationCaptureResult.Incomplete("tree changed or child became unavailable during capture"),
            BoundedConversationSnapshotBuilder().capture(root)
        )
    }

    @Test fun staleNodeExceptionMarksCaptureIncomplete() {
        val root = Node("root", onReadChildCount = { throw IllegalStateException("stale node") })
        assertEquals(
            ConversationCaptureResult.Incomplete("tree became stale or a node could not be read"),
            BoundedConversationSnapshotBuilder().capture(root)
        )
    }

    @Test fun unreadableTextMarksCaptureIncomplete() {
        val root = Node("root", onReadText = { throw IllegalStateException("stale text") })
        assertEquals(
            ConversationCaptureResult.Incomplete("tree became stale or a node could not be read"),
            BoundedConversationSnapshotBuilder().capture(root)
        )
    }

    @Test fun invalidBoundsAreRejected() {
        org.junit.Assert.assertThrows(IllegalArgumentException::class.java) {
            BoundedConversationSnapshotBuilder(maxNodes = 0)
        }
        org.junit.Assert.assertThrows(IllegalArgumentException::class.java) {
            BoundedConversationSnapshotBuilder(maxTextCharacters = 0)
        }
        org.junit.Assert.assertThrows(IllegalArgumentException::class.java) {
            BoundedConversationSnapshotBuilder(maxDepth = -1)
        }
    }
}
