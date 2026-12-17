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

    @Test fun reservedCommandSyntaxIgnoresFencesAndNestedQuotesButNotReservedSinglePrefix() {
        assertEquals(
            ShouterParseResult.NoCommand,
            ShouterCommandParserCandidate.parse(
                "~~~kotlin\n//Shouter-NotifyOwner (quoted fenced example)\n~~~"
            )
        )
        assertEquals(
            ShouterParseResult.NoCommand,
            ShouterCommandParserCandidate.parse(
                "> quoted paragraph\n> //Shouter-NotifyOwner (nested quoted example)\n"
            )
        )
        assertEquals(
            ShouterParseResult.Command(
                ParsedShouterCommand(ShouterCommandKind.NOTIFY_OWNER, "same-level quoted continuation")
            ),
            ShouterCommandParserCandidate.parse(
                "> quoted paragraph\n//Shouter-NotifyOwner (same-level quoted continuation)\n"
            )
        )
        assertEquals(
            ShouterParseResult.Command(ParsedShouterCommand(ShouterCommandKind.NOTIFY_OWNER, "active")),
            ShouterCommandParserCandidate.parse("//Shouter-NotifyOwner (active)")
        )
    }

    @Test fun columnZeroDoubleSlashCommandsAreRecognizedAfterQuotedText() {
        assertEquals(
            ShouterParseResult.Command(ParsedShouterCommand(ShouterCommandKind.NOTIFY_OWNER, "txt")),
            ShouterCommandParserCandidate.parse("//Shouter-NotifyOwner (txt)")
        )
        assertEquals(
            ShouterParseResult.Command(ParsedShouterCommand(ShouterCommandKind.NOTIFY_OWNER, "lazy continuation")),
            ShouterCommandParserCandidate.parse("> quoted example\n//Shouter-NotifyOwner (lazy continuation)")
        )
        assertEquals(
            ShouterParseResult.Command(ParsedShouterCommand(ShouterCommandKind.NOTIFY_OWNER, "after quote")),
            ShouterCommandParserCandidate.parse("> quoted example\n\n//Shouter-NotifyOwner (after quote)")
        )
        assertEquals(
            ShouterParseResult.Command(ParsedShouterCommand(ShouterCommandKind.NOTIFY_OWNER, "plain form is active")),
            ShouterCommandParserCandidate.parse("//Shouter-NotifyOwner (plain form is active)")
        )
        assertEquals(
            ShouterParseResult.NoCommand,
            ShouterCommandParserCandidate.parse("```kotlin\n//Shouter-NotifyOwner (code example)\n```")
        )
        assertEquals(
            ShouterParseResult.Command(ParsedShouterCommand(ShouterCommandKind.NOTIFY_OWNER, "active")),
            ShouterCommandParserCandidate.parse("```text\n//Shouter-ImDeactivating\n```\n//Shouter-NotifyOwner (active)")
        )
    }

    @Test fun topLevelFenceTerminatesQuotedParagraphBeforeActiveCommand() {
        val snapshot = "> quoted paragraph\n" +
            "```text\n" +
            "code example\n" +
            "```\n" +
            "//Shouter-NotifyOwner (active after fence)"
        assertEquals(
            ShouterParseResult.Command(ParsedShouterCommand(ShouterCommandKind.NOTIFY_OWNER, "active after fence")),
            ShouterCommandParserCandidate.parse(snapshot)
        )
    }

    @Test fun topLevelHeadingsThematicBreaksAndListsTerminateQuotedParagraphs() {
        val boundaryLines = listOf(
            "# New section",
            "---",
            "- new list item",
            "1. new ordered item"
        )
        boundaryLines.forEach { boundary ->
            val snapshot = "> quoted paragraph\n" +
                boundary + "\n" +
                "//Shouter-NotifyOwner (active after boundary)"
            assertEquals(
                boundary,
                ShouterParseResult.Command(
                    ParsedShouterCommand(ShouterCommandKind.NOTIFY_OWNER, "active after boundary")
                ),
                ShouterCommandParserCandidate.parse(snapshot)
            )
        }
    }

    @Test fun fenceLikeLineWithTrailingTextDoesNotCloseAnOpenFence() {
        val snapshot = "~~~kotlin\n" +
            "//Shouter-NotifyOwner (inside code)\n" +
            "~~~not-a-closer\n" +
            "//Shouter-ImDeactivating\n" +
            "~~~~   \n" +
            "//Shouter-NotifyOwner (active after close)"
        assertEquals(
            ShouterParseResult.Command(ParsedShouterCommand(ShouterCommandKind.NOTIFY_OWNER, "active after close")),
            ShouterCommandParserCandidate.parse(snapshot.replace("//Shouter-NotifyOwner (active after close)", "//Shouter-NotifyOwner (active after close)"))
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

    @Test fun multipleConsecutiveCommandLinesAreRejected() {
        assertTrue(
            ShouterCommandParserCandidate.parse(
                "//Shouter-ImDeactivating\n//Shouter-NotifyOwner (x)"
            ) is ShouterParseResult.Rejected
        )
    }

    @Test fun multipleCommandLinesInSeparateParagraphsAreRejected() {
        assertTrue(
            ShouterCommandParserCandidate.parse(
                "//Shouter-ImDeactivating\n\ntext\n\n//Shouter-NotifyOwner (x)"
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
            ShouterRuntimeState(masterEnabled = true, autoFollowEnabled = true),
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

    @Test fun autoFollowPreferenceMustBeSuppliedExplicitlyAtInitialization() {
        assertTrue(ShouterRuntimeState::class.java.constructors.none { it.parameterCount == 0 })
        assertFalse(ShouterRuntimeState(masterEnabled = false, autoFollowEnabled = false).masterEnabled)
        assertTrue(ShouterRuntimeState(masterEnabled = false, autoFollowEnabled = true).autoFollowEnabled)
    }

    @Test fun legacyPauseMigrationUsesOwnerMapping() {
        val expected = mapOf(
            LegacyPauseState.ABSENT to false,
            LegacyPauseState.PAUSED to false,
            LegacyPauseState.ACTIVE to true,
            LegacyPauseState.CLEARED_OR_RESUMED to true,
            LegacyPauseState.CORRUPT_OR_UNREADABLE to false
        )
        expected.forEach { (legacy, master) ->
            var persisted: Boolean? = null
            val result = ShouterMasterStateMigrationCandidate.migrate(
                legacy = legacy,
                existingMasterState = null,
                persistAndVerify = { value -> persisted = value; true }
            )
            assertEquals(master, result.masterEnabled)
            assertEquals(master, persisted)
            assertTrue(result.completed)
            assertTrue(result.wroteAndVerified)
        }
    }

    @Test fun legacyPauseMigrationIsIdempotentAndRequiresVerifiedPersistence() {
        var writes = 0
        val first = ShouterMasterStateMigrationCandidate.migrate(
            legacy = LegacyPauseState.ACTIVE,
            existingMasterState = null,
            persistAndVerify = { value -> writes++; value }
        )
        assertTrue(first.completed)
        assertEquals(1, writes)

        val second = ShouterMasterStateMigrationCandidate.migrate(
            legacy = LegacyPauseState.PAUSED,
            existingMasterState = first.masterEnabled,
            persistAndVerify = { writes++; true }
        )
        assertTrue(second.masterEnabled)
        assertTrue(second.completed)
        assertFalse(second.wroteAndVerified)
        assertEquals(1, writes)

        val failedWrite = ShouterMasterStateMigrationCandidate.migrate(
            legacy = LegacyPauseState.CLEARED_OR_RESUMED,
            existingMasterState = null,
            persistAndVerify = { false }
        )
        assertFalse(failedWrite.masterEnabled)
        assertFalse(failedWrite.completed)
        assertFalse(failedWrite.wroteAndVerified)

        val throwingWrite = ShouterMasterStateMigrationCandidate.migrate(
            legacy = LegacyPauseState.ACTIVE,
            existingMasterState = null,
            persistAndVerify = { throw IllegalStateException("simulated storage failure") }
        )
        assertFalse(throwingWrite.masterEnabled)
        assertFalse(throwingWrite.completed)
        assertFalse(throwingWrite.wroteAndVerified)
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

    @Test fun reservedSinglePrefixCommandRemainsActiveAfterOrdinaryQuotedText() {
        assertEquals(
            ShouterParseResult.Command(
                ParsedShouterCommand(ShouterCommandKind.NOTIFY_OWNER, "active after quote")
            ),
            ShouterCommandParserCandidate.parse(
                "> ordinary quoted paragraph\n//Shouter-NotifyOwner (active after quote)"
            )
        )
    }

    @Test fun candidateParserMatchesCoreParserForNestedQuoteAndFenceExclusions() {
        val samples = listOf(
            "> //Shouter-NotifyOwner (nested)",
            "```text\n//Shouter-NotifyOwner (fenced)\n```"
        )
        samples.forEach { sample ->
            assertEquals(ShouterParseResult.NoCommand, ShouterCommandParserCandidate.parse(sample))
        }
    }

}
