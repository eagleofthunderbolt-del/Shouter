package org.hei.shouter.qualification

import org.junit.Assert.assertEquals
import org.junit.Test

class ShouterAutoFollowBoundaryTest {
    private class FollowPort : AutoFollowRequestPort {
        var requests = 0
        override fun followNewConversationContent() { requests++ }
        override fun followComposerAfterInsertion() = Unit
    }

    private fun shell(state: ShouterRuntimeState, follow: FollowPort) =
        ShouterQualificationShell(
            observation = ConversationContentPort { null },
            notifications = NotificationRequestPort { NotificationPostResult.POSTED },
            composer = ComposerInsertionRequestPort { true },
            autoFollow = follow,
            initialState = state
        )

    @Test fun contentFollowOccursOnlyWhenBothMasterAndAutoFollowAreOn() {
        val active = FollowPort()
        shell(ShouterRuntimeState(masterEnabled = true, autoFollowEnabled = true), active)
            .onNewConversationContent()
        assertEquals(1, active.requests)

        val autoFollowOff = FollowPort()
        shell(ShouterRuntimeState(masterEnabled = true, autoFollowEnabled = false), autoFollowOff)
            .onNewConversationContent()
        assertEquals(0, autoFollowOff.requests)

        val masterOff = FollowPort()
        shell(ShouterRuntimeState(masterEnabled = false, autoFollowEnabled = true), masterOff)
            .onNewConversationContent()
        assertEquals(0, masterOff.requests)
    }
}
