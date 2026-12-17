package org.hei.shouter.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ShouterCommandParserTest {
    private val reactivate = "Shouter-ImDeactivating"
    private val notifyOwner = "Shouter-NotifyOwner"
    private val notifyButContinue = "Shouter-NotifyButContinue"
    private val parser = ShouterCommandParser(
        listOf(
            CommandDefinition(reactivate, ShouterAction.INSERT_ACTIVATION_TEXT),
            CommandDefinition(notifyOwner, ShouterAction.NOTIFY_OWNER),
            CommandDefinition(notifyButContinue, ShouterAction.NOTIFY_BUT_CONTINUE)
        )
    )

    @Test fun recognizesRequiredStandaloneActivationLine() {
        assertEquals(
            CommandParseResult.Recognized(ShouterAction.INSERT_ACTIVATION_TEXT, reactivate, "Finished.", null),
            parser.parse("Finished.\n> //$reactivate")
        )
    }

    @Test fun recognizesNotifyOwnerAndExtractsOnlyParenthesizedPayload() {
        assertEquals(
            CommandParseResult.Recognized(ShouterAction.NOTIFY_OWNER, notifyOwner, "The work is complete.", "App is complete"),
            parser.parse("The work is complete.\n> //$notifyOwner (App is complete)")
        )
    }

    @Test fun recognizesNotifyButContinueAndExtractsPayload() {
        assertEquals(
            CommandParseResult.Recognized(ShouterAction.NOTIFY_BUT_CONTINUE, notifyButContinue, "", "New task received"),
            parser.parse("> //$notifyButContinue (New task received)")
        )
    }

    @Test fun commandMayAppearBeforeAdditionalAssistantText() {
        val result = parser.parse("> //$notifyOwner (Done)\nAdditional assistant text")
        assertTrue(result is CommandParseResult.Recognized)
        assertEquals("Done", (result as CommandParseResult.Recognized).payload)
    }

    @Test fun ignoresPlainDoubleSlashCommandWithoutRequiredBlockPrefix() {
        assertEquals(CommandParseResult.NoCommand, parser.parse("//$notifyOwner (not active)"))
    }

    @Test fun ignoresInlineCommandMention() {
        assertEquals(CommandParseResult.NoCommand, parser.parse("Some prose > //$notifyOwner (not standalone)"))
    }

    @Test fun ignoresIndentedCommandLine() {
        assertEquals(CommandParseResult.NoCommand, parser.parse("  > //$notifyOwner (not column zero)"))
    }

    @Test fun ignoresOrdinaryQuotedCommandLikeContent() {
        assertEquals(
            CommandParseResult.NoCommand,
            parser.parse("> quoted paragraph\n> //$notifyOwner (quoted payload)")
        )
    }

    @Test fun acceptsReservedCommandAfterQuotedParagraphBoundary() {
        assertTrue(parser.parse("> quoted paragraph\n\n> //$notifyOwner (active payload)") is CommandParseResult.Recognized)
    }

    @Test fun topLevelHeadingTerminatesQuotedParagraphBeforeActiveCommand() {
        val result = parser.parse(
            "> quoted paragraph\n# A new top-level section\n> //${notifyOwner} (active command)"
        )
        assertEquals(
            CommandParseResult.Recognized(
                ShouterAction.NOTIFY_OWNER,
                notifyOwner,
                "> quoted paragraph\n# A new top-level section",
                "active command"
            ),
            result
        )
    }

    @Test fun topLevelThematicBreakTerminatesQuotedParagraphBeforeActiveCommand() {
        val result = parser.parse(
            "> quoted paragraph\n---\n> //${notifyOwner} (active command)"
        )
        assertEquals(
            CommandParseResult.Recognized(
                ShouterAction.NOTIFY_OWNER,
                notifyOwner,
                "> quoted paragraph\n---",
                "active command"
            ),
            result
        )
    }

    @Test fun topLevelUnorderedListTerminatesQuotedParagraphBeforeActiveCommand() {
        val result = parser.parse(
            "> quoted paragraph\\n- a new top-level list item\\n> //$notifyOwner (active command)"
        )
        assertEquals(
            CommandParseResult.Recognized(
                ShouterAction.NOTIFY_OWNER,
                notifyOwner,
                "> quoted paragraph\\n- a new top-level list item",
                "active command"
            ),
            result
        )
    }

    @Test fun topLevelOrderedListTerminatesQuotedParagraphBeforeActiveCommand() {
        val result = parser.parse(
            "> quoted paragraph\\n1. a new top-level list item\\n> //$notifyOwner (active command)"
        )
        assertEquals(
            CommandParseResult.Recognized(
                ShouterAction.NOTIFY_OWNER,
                notifyOwner,
                "> quoted paragraph\\n1. a new top-level list item",
                "active command"
            ),
            result
        )
    }

    @Test fun ignoresNestedBlockquoteCommandLikeContent() {
        assertEquals(CommandParseResult.NoCommand, parser.parse("> > //$notifyOwner (nested quote)"))
    }

    @Test fun ignoresCommandInsideBacktickFencedCode() {
        val fence = 96.toChar().toString().repeat(3)
        assertEquals(
            CommandParseResult.NoCommand,
            parser.parse("Example:\n$fence" + "text\n> //$notifyOwner (not active)\n$fence")
        )
    }

    @Test fun ignoresCommandInsideTildeFencedCode() {
        assertEquals(CommandParseResult.NoCommand, parser.parse("~~~text\n> //$notifyOwner (not active)\n~~~"))
    }

    @Test fun commandAfterTopLevelFenceDoesNotInheritQuotedParagraphState() {
        val fence = 96.toChar().toString().repeat(3)
        val result = parser.parse("> quoted paragraph\n$fence" + "text\ncode sample\n$fence\n> //$notifyOwner (active payload)")
        assertEquals(
            CommandParseResult.Recognized(
                ShouterAction.NOTIFY_OWNER,
                notifyOwner,
                "> quoted paragraph\n$fence" + "text\ncode sample\n$fence",
                "active payload"
            ),
            result
        )
    }

    @Test fun recognizesCommandAfterCrLfFencedBlockAndIgnoresFenceContents() {
        val fence = 96.toChar().toString().repeat(3)
        val result = parser.parse("Intro\r\n$fence" + "text\r\n> //$notifyOwner (must stay ignored)\r\n$fence\r\n> //$notifyOwner (active payload)\r\n")
        assertEquals(
            CommandParseResult.Recognized(
                ShouterAction.NOTIFY_OWNER,
                notifyOwner,
                "Intro\r\n$fence" + "text\r\n> //$notifyOwner (must stay ignored)\r\n$fence",
                "active payload"
            ),
            result
        )
    }

    @Test fun rejectsMultipleConsecutiveActiveCommandLines() {
        assertTrue(parser.parse("> //$reactivate\n> //$notifyOwner (ambiguous)") is CommandParseResult.Rejected)
    }

    @Test fun rejectsMultipleCommandsSeparatedByParagraphBoundary() {
        assertTrue(parser.parse("> //$reactivate\n\n> //$notifyOwner (ambiguous)") is CommandParseResult.Rejected)
    }

    @Test fun acceptsBalancedNestedParenthesesInNotificationPayload() {
        val result = parser.parse("> //$notifyOwner (outer (inner) text)")
        assertEquals("outer (inner) text", (result as CommandParseResult.Recognized).payload)
    }

    @Test fun rejectsUnbalancedNotificationPayload() {
        assertTrue(parser.parse("> //$notifyOwner (unfinished") is CommandParseResult.Rejected)
        assertTrue(parser.parse("> //$notifyOwner unfinished)") is CommandParseResult.Rejected)
    }

    @Test fun rejectsEmptyNotificationPayload() {
        assertTrue(parser.parse("> //$notifyOwner ()") is CommandParseResult.Rejected)
    }

    @Test fun rejectsTextAfterClosingPayloadParenthesis() {
        assertTrue(parser.parse("> //$notifyOwner (valid) trailing") is CommandParseResult.Rejected)
    }

    @Test fun rejectsPayloadOnActivationCommand() {
        assertTrue(parser.parse("> //$reactivate (unexpected)") is CommandParseResult.Rejected)
    }

    @Test fun rejectsUnknownReservedCommand() {
        assertTrue(parser.parse("> //Shouter-Unknown") is CommandParseResult.Rejected)
    }

    @Test fun ignoresCommandAfterQuotedLazyContinuationLine() {
        assertEquals(
            CommandParseResult.NoCommand,
            parser.parse("> quoted paragraph\nlazy continuation text\n> //$notifyOwner (still quoted)")
        )
    }

    @Test fun rejectsNotificationCommandWithoutPayload() {
        assertTrue(parser.parse("> //$notifyOwner") is CommandParseResult.Rejected)
    }

    @Test fun rejectsDuplicateTokenConfiguration() {
        val thrown = runCatching {
            ShouterCommandParser(
                listOf(
                    CommandDefinition("same", ShouterAction.INSERT_ACTIVATION_TEXT),
                    CommandDefinition("same", ShouterAction.NOTIFY_OWNER)
                )
            )
        }.exceptionOrNull()
        assertTrue(thrown is IllegalArgumentException)
    }

    @Test fun rejectsBlankTokenConfiguration() {
        val thrown = runCatching {
            ShouterCommandParser(listOf(CommandDefinition("  ", ShouterAction.INSERT_ACTIVATION_TEXT)))
        }.exceptionOrNull()
        assertTrue(thrown is IllegalArgumentException)
    }

    @Test fun parserDoesNotInventDefaultCommandTokens() {
        val thrown = runCatching { ShouterCommandParser(emptyList()) }.exceptionOrNull()
        assertTrue(thrown is IllegalArgumentException)
    }
}
