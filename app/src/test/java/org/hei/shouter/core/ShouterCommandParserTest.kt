package org.hei.shouter.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ShouterCommandParserTest {
    private val reactivate = "Shouter-ImDeactivating"
    private val notifyOwner = "Shouter-NotifyOwner"
    private val notifyButContinue = "Shouter-NotifyButContinue"
    private val parser = ShouterCommandParser(listOf(
        CommandDefinition(reactivate, ShouterAction.INSERT_ACTIVATION_TEXT),
        CommandDefinition(notifyOwner, ShouterAction.NOTIFY_OWNER),
        CommandDefinition(notifyButContinue, ShouterAction.NOTIFY_BUT_CONTINUE)
    ))

    @Test fun parsesFinalActivationCommand() {
        assertEquals(
            CommandParseResult.Recognized(ShouterAction.INSERT_ACTIVATION_TEXT, reactivate, "Finished.", null),
            parser.parse("Finished.\n//$reactivate\n  ")
        )
    }

    @Test fun parsesFinalNotificationPayload() {
        assertEquals(
            CommandParseResult.Recognized(ShouterAction.NOTIFY_OWNER, notifyOwner, "Done.", "App is complete"),
            parser.parse("Done.\n//$notifyOwner (App is complete)")
        )
    }

    @Test fun parsesNotifyButContinuePayload() {
        assertEquals(
            CommandParseResult.Recognized(ShouterAction.NOTIFY_BUT_CONTINUE, notifyButContinue, "", "New task received"),
            parser.parse("//$notifyButContinue (New task received)")
        )
    }

    @Test fun allowsBalancedNestedParentheses() {
        assertEquals("outer (inner) text",
            (parser.parse("//$notifyOwner (outer (inner) text)") as CommandParseResult.Recognized).payload)
    }

    @Test fun rejectsProseAfterCommand() {
        assertTrue(parser.parse("//$notifyOwner (Done)\nAdditional assistant text") is CommandParseResult.Rejected)
    }

    @Test fun bottommostParserAlsoRequiresCommandToBeFinal() {
        assertTrue(parser.parseBottommost("Earlier\n//$notifyOwner (Done)\nCopy") is CommandParseResult.Rejected)
    }

    @Test fun bottommostChoosesLastCommandWhenSnapshotEndsThere() {
        val result = parser.parseBottommost("Earlier\n//$notifyOwner (old)\nLatest\n//$notifyButContinue (new)") as CommandParseResult.Recognized
        assertEquals(ShouterAction.NOTIFY_BUT_CONTINUE, result.action)
        assertEquals("new", result.payload)
    }

    @Test fun rejectsMultipleCommandsInOneAssistantResponse() {
        assertTrue(parser.parse("//$reactivate\n//$notifyOwner (ambiguous)") is CommandParseResult.Rejected)
    }

    @Test fun rejectsMissingOrEmptyPayload() {
        assertTrue(parser.parse("//$notifyOwner") is CommandParseResult.Rejected)
        assertTrue(parser.parse("//$notifyOwner ()") is CommandParseResult.Rejected)
    }

    @Test fun rejectsUnbalancedPayloadAndTrailingCharacters() {
        assertTrue(parser.parse("//$notifyOwner (unfinished") is CommandParseResult.Rejected)
        assertTrue(parser.parse("//$notifyOwner (valid) trailing") is CommandParseResult.Rejected)
    }

    @Test fun rejectsPayloadOnActivationCommand() {
        assertTrue(parser.parse("//$reactivate (unexpected)") is CommandParseResult.Rejected)
    }

    @Test fun ignoresQuotedAndFencedCommands() {
        val fence = "`".repeat(3)
        assertEquals(CommandParseResult.NoCommand, parser.parse("> //$notifyOwner (quoted)"))
        assertEquals(CommandParseResult.NoCommand, parser.parse("Example:\n$fence\n//$notifyOwner (code)\n$fence"))
    }

    @Test fun doesNotAcceptInlineBacktickWrapper() {
        val tick = '`'
        assertEquals(CommandParseResult.NoCommand, parser.parse("$tick//$notifyOwner (not wire syntax)$tick"))
    }

    @Test fun rejectsUnknownCommand() {
        assertTrue(parser.parse("//Shouter-Unknown") is CommandParseResult.Rejected)
    }
}
