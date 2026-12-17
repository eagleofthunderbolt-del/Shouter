package org.hei.shouter.core

import org.hei.shouter.platform.OwnerApprovedCommandParser
import org.hei.shouter.platform.OwnerCommandParse
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ConversationAccessibilityModelTest {
    @Test
    fun separateVisibleMessagesRemainSeparateCommandScopes() {
        val messages = ConversationMessageSnapshots.fromDirectChildTextFragments(
            listOf(
                listOf("> //Shouter-NotifyOwner (first message)"),
                listOf("> //Shouter-ImDeactivating")
            )
        )
        assertEquals(2, messages.size)
        assertTrue(OwnerApprovedCommandParser.parse(messages[0].text) is OwnerCommandParse.Accepted)
        assertTrue(OwnerApprovedCommandParser.parse(messages[1].text) is OwnerCommandParse.Accepted)
    }

    @Test
    fun appendedMessagesAreNewScopesButScrolledHistoryIsNotReplayed() {
        val previous = listOf("old visible message")
        val appended = listOf("old visible message", "> //Shouter-NotifyOwner (new)")
        assertEquals(
            listOf("> //Shouter-NotifyOwner (new)"),
            ConversationMessageDelta.newOrUpdatedTail(previous, appended)
        )
        val scrolledHistory = listOf("older history", "old visible message")
        assertEquals(emptyList<String>(), ConversationMessageDelta.newOrUpdatedTail(previous, scrolledHistory))
    }

    @Test
    fun anEditToTheCurrentTailCanCompleteItsCommand() {
        assertEquals(
            listOf("> //Shouter-NotifyOwner (complete)"),
            ConversationMessageDelta.newOrUpdatedTail(
                listOf("> //Shouter-NotifyOwner (incomplete"),
                listOf("> //Shouter-NotifyOwner (complete)")
            )
        )
    }

    @Test
    fun indentationIsPreservedAndCannotActivateReservedCommand() {
        val message = ConversationMessageSnapshots.fromDirectChildTextFragments(
            listOf(listOf("  > //Shouter-NotifyOwner (must stay inactive)"))
        ).single()
        assertTrue(message.text.startsWith("  > "))
        assertEquals(OwnerCommandParse.None, OwnerApprovedCommandParser.parse(message.text))
    }

    @Test
    fun multipleActiveCommandsInsideOneMessageRemainRejected() {
        val messages = ConversationMessageSnapshots.fromDirectChildTextFragments(
            listOf(listOf("> //Shouter-NotifyOwner (one)", "> //Shouter-ImDeactivating"))
        )
        assertEquals(1, messages.size)
        assertTrue(OwnerApprovedCommandParser.parse(messages.single().text) is OwnerCommandParse.Rejected)
    }

    @Test
    fun conversationViewportWinsOverUnrelatedScrollablesAndComposer() {
        val selected = ConversationViewportSelector.select(
            listOf(
                ConversationViewportCandidate("sidebar_list", 2, true, 12),
                ConversationViewportCandidate("conversation_recycler", 3, true, 3),
                ConversationViewportCandidate("composer_input", 4, true, 0)
            )
        )
        assertEquals("conversation_recycler", selected?.viewId)
    }

    @Test
    fun noScrollableConversationCandidateFailsClosed() {
        assertEquals(
            null,
            ConversationViewportSelector.select(
                listOf(ConversationViewportCandidate("conversation_recycler", 3, false, 3))
            )
        )
    }

    @Test
    fun composerInsertionPreservesEnabledFollowForTheSelectedConversation() {
        val controller = AutoFollowController()
        val selected = ConversationViewportSelector.select(
            listOf(ConversationViewportCandidate("conversation_recycler", 3, true, 4))
        )
        controller.onComposerInsertionCompleted()
        assertEquals("conversation_recycler", selected?.viewId)
        assertTrue(controller.shouldFollowOutputUpdate())
    }
}
