package org.hei.shouter.qualification

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ShouterStateCoreCandidateTest {
    @Test fun parsesCommandsOnCompleteLinesAnywhereInConversationContent() {
        assertEquals(
            ShouterParseResult.Command(ParsedShouterCommand(ShouterCommandKind.NOTIFY_BUT_CONTINUE, "New task received")),
            ShouterCommandParserCandidate.parse("answer before\n//Shouter-NotifyButContinue (New task received)\nadditional answer after")
        )
        assertEquals(
            ShouterParseResult.Command(ParsedShouterCommand(ShouterCommandKind.NOTIFY_OWNER, "App is complete")),
            ShouterCommandParserCandidate.parse("//Shouter-NotifyOwner (App is complete)\n")
        )
        assertEquals(
            ShouterParseResult.Command(ParsedShouterCommand(ShouterCommandKind.IM_DEACTIVATING)),
            ShouterCommandParserCandidate.parse("text before\n//Shouter-ImDeactivating\ntext after")
        )
    }

    @Test fun preservesPayloadTextIncludingNestedParentheses() {
        assertEquals(
            ShouterParseResult.Command(ParsedShouterCommand(ShouterCommandKind.NOTIFY_OWNER, "Build (v2) complete")),
            ShouterCommandParserCandidate.parse("before\n//Shouter-NotifyOwner (Build (v2) complete)\nafter")
        )
    }

    @Test fun ordinaryTextAndInlineMentionsDoNothing() {
        assertEquals(ShouterParseResult.NoCommand, ShouterCommandParserCandidate.parse("ordinary response"))
        assertEquals(
            ShouterParseResult.NoCommand,
            ShouterCommandParserCandidate.parse("quoted example: //Shouter-NotifyOwner (not a command)")
        )
        assertEquals(
            ShouterParseResult.NoCommand,
            ShouterCommandParserCandidate.parse("text\n //Shouter-ImDeactivating\ntext")
        )
    }

    @Test fun multipleCommandLinesAreRejected() {
        assertTrue(
            ShouterCommandParserCandidate.parse(
                "//Shouter-ImDeactivating\ntext\n//Shouter-NotifyOwner (x)"
            ) is ShouterParseResult.Rejected
        )
    }

    @Test fun malformedAndUnknownCommandsAreRejected() {
        assertTrue(ShouterCommandParserCandidate.parse("//Shouter-NotifyOwner") is ShouterParseResult.Rejected)
        assertTrue(ShouterCommandParserCandidate.parse("//Shouter-NotifyOwner ()") is ShouterParseResult.Rejected)
        assertTrue(ShouterCommandParserCandidate.parse("//Shouter-NotifyOwner(payload)") is ShouterParseResult.Rejected)
        assertTrue(ShouterCommandParserCandidate.parse("//Shouter-NotifyOwner (x) trailing)") is ShouterParseResult.Rejected)
        assertTrue(ShouterCommandParserCandidate.parse("//Shouter-NotifyOwner (x))") is ShouterParseResult.Rejected)
        assertTrue(ShouterCommandParserCandidate.parse("//Shouter-NotifyOwner (x") is ShouterParseResult.Rejected)
        assertTrue(ShouterCommandParserCandidate.parse("//Shouter-NotifyOwner (x (y)") is ShouterParseResult.Rejected)
        assertTrue(ShouterCommandParserCandidate.parse("//Shouter-NotifyOwner (x) (y)") is ShouterParseResult.Rejected)
        assertTrue(ShouterCommandParserCandidate.parse("//Shouter-Unknown (x)") is ShouterParseResult.Rejected)
    }

    @Test fun notifyButContinueNotifiesAndKeepsMasterOn() {
        val start = ShouterRuntimeState(masterEnabled = true, autoFollowEnabled = true)
        val result = ShouterStateMachineCandidate.execute(
            start,
            ParsedShouterCommand(ShouterCommandKind.NOTIFY_BUT_CONTINUE, "New task received")
        )
        assertEquals(start, result.state)
        assertEquals(listOf(ShouterEffect.NotifyOwner("New task received")), result.effects)
    }

    @Test fun notifyOwnerOrdersNotificationBeforeTurningMasterOff() {
        val result = ShouterStateMachineCandidate.execute(
            ShouterRuntimeState(),
            ParsedShouterCommand(ShouterCommandKind.NOTIFY_OWNER, "App is complete")
        )
        assertFalse(result.state.masterEnabled)
        assertEquals(
            listOf(
                ShouterEffect.NotifyOwner("App is complete"),
                ShouterEffect.MasterStateChanged(false)
            ),
            result.effects
        )
        assertFalse(result.state.autoFollowActive)
    }

    @Test fun masterOffSuppressesEveryCommandEffect() {
        val off = ShouterRuntimeState(masterEnabled = false, autoFollowEnabled = true)
        listOf(
            ParsedShouterCommand(ShouterCommandKind.NOTIFY_BUT_CONTINUE, "x"),
            ParsedShouterCommand(ShouterCommandKind.NOTIFY_OWNER, "x"),
            ParsedShouterCommand(ShouterCommandKind.IM_DEACTIVATING)
        ).forEach { command ->
            val result = ShouterStateMachineCandidate.execute(off, command)
            assertEquals(off, result.state)
            assertTrue(result.effects.isEmpty())
            assertTrue(result.suppressedBecauseMasterOff)
        }
    }

    @Test fun autoFollowIsIndependentButMasterOffOverridesIt() {
        val start = ShouterRuntimeState(masterEnabled = true, autoFollowEnabled = true)
        val disabled = ShouterStateMachineCandidate.setAutoFollow(start, false).state
        assertTrue(disabled.masterEnabled)
        assertFalse(disabled.autoFollowActive)
        assertTrue(ShouterStateMachineCandidate.onNewConversationContent(disabled).effects.isEmpty())

        val masterOff = ShouterStateMachineCandidate.setMaster(start, false).state
        assertTrue(masterOff.autoFollowEnabled)
        assertFalse(masterOff.autoFollowActive)
        assertTrue(ShouterStateMachineCandidate.onNewConversationContent(masterOff).effects.isEmpty())

        val restored = ShouterStateMachineCandidate.setMaster(masterOff, true).state
        assertTrue(restored.autoFollowActive)
    }

    @Test fun imDeactivatingInsertsExactTextAndFollowsComposerOnlyWhenAutoFollowOn() {
        val enabled = ShouterStateMachineCandidate.execute(
            ShouterRuntimeState(masterEnabled = true, autoFollowEnabled = true),
            ParsedShouterCommand(ShouterCommandKind.IM_DEACTIVATING)
        )
        assertEquals(
            listOf(
                ShouterEffect.InsertComposerText("Wake up and read"),
                ShouterEffect.FollowComposerAfterInsertion
            ),
            enabled.effects
        )

        val disabled = ShouterStateMachineCandidate.execute(
            ShouterRuntimeState(masterEnabled = true, autoFollowEnabled = false),
            ParsedShouterCommand(ShouterCommandKind.IM_DEACTIVATING)
        )
        assertEquals(listOf(ShouterEffect.InsertComposerText("Wake up and read")), disabled.effects)
    }
}
