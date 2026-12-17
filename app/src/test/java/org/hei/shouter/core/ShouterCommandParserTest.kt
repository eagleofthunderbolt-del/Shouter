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
            CommandParseResult.Recognized(
                ShouterAction.INSERT_ACTIVATION_TEXT,
                reactivate,
                "Finished.",
                null
            ),
            parser.parse("Finished.\n> //$reactivate")
        )
    }

    @Test fun recognizesNotifyOwnerAndExtractsOnlyParenthesizedPayload() {
        assertEquals(
            CommandParseResult.Recognized(
                ShouterAction.NOTIFY_OWNER,
                notifyOwner,
                "The work is complete.",
                "App is complete"
            ),
            parser.parse("The work is complete.\n> //$notifyOwner (App is complete)")
        )
    }

    @Test fun recognizesNotifyButContinueAndExtractsPayload() {
        assertEquals(
            CommandParseResult.Recognized(
                ShouterAction.NOTIFY_BUT_CONTINUE,
                notifyButContinue,
                "",
                "New task received"
            ),
            parser.parse("> //$notifyButContinue (New task received)")
        )
    }

    @Test fun commandMayAppearBeforeAdditionalAssistantText() {
        val result = parser.parse("> //$notifyOwner (Done)\nAdditional assistant text")
        assertTrue(result is CommandParseResult.Recognized)
        assertEquals("Done", (result as CommandParseResult.Recognized).payload)
    }

    @Test fun ignoresPlainDoubleSlashCommandWithoutRequiredBlockPrefix() {
        assertEquals(
            CommandParseResult.NoCommand,
            parser.parse("//$notifyOwner (not active)")
        )
    }

    @Test fun ignoresInlineCommandMention() {
        assertEquals(
            CommandParseResult.NoCommand,
            parser.parse("Some prose > //$notifyOwner (not standalone)")
        )
    }

    @Test fun ignoresIndentedCommandLine() {
        assertEquals(
            CommandParseResult.NoCommand,
            parser.parse("  > //$notifyOwner (not column zero)")
        )
    }

    @Test fun ignoresOrdinaryQuotedCommandLikeContent() {
        assertEquals(
            CommandParseResult.NoCommand,
            parser.parse("> quoted paragraph\n> //$notifyOwner (quoted payload)")
        )
    }

    @Test fun acceptsReservedCommandAfterQuotedParagraphBoundary() {
        assertTrue(
            parser.parse("> quoted paragraph\n\n> //$notifyOwner (active payload)") is
                CommandParseResult.Recognized
        )
    }

    @Test fun ignoresNestedBlockquoteCommandLikeContent() {
        assertEquals(
            CommandParseResult.NoCommand,
            parser.parse("> > //$notifyOwner (nested quote)")
        )
    }

    @Test fun ignoresCommandInsideBacktickFencedCode() {
        assertEquals(
            CommandParseResult.NoCommand,
            parser.parse("Example:\n\u0060\u0060\u0060text\n> //$notifyOwner (not active)\n\u0060\u0060\u0060")
        )
    }

    @Test fun ignoresCommandInsideTildeFencedCode() {
        assertEquals(
            CommandParseResult.NoCommand,
            parser.parse("~~~text\n> //$notifyOwner (not active)\n~~~")
        )
    }

    @Test fun rejectsMultipleConsecutiveActiveCommandLines() {
        assertTrue(
            parser.parse("> //$reactivate\n> //$notifyOwner (ambiguous)") is
                CommandParseResult.Rejected
        )
    }

    @Test fun rejectsMultipleCommandsSeparatedByParagraphBoundary() {
        assertTrue(
            parser.parse("> //$reactivate\n\n> //$notifyOwner (ambiguous)") is
                CommandParseResult.Rejected
        )
    }

    @Test fun acceptsBalancedNestedParenthesesInNotificationPayload() {
        val result = parser.parse("> //$notifyOwner (outer (inner) text)")
        assertEquals("outer (inner) text", (result as CommandParseResult.Recognized).payload)
    }

    @Test fun rejectsUnbalancedNotificationPayload() {
        assertTrue(parser.parse("> //$notifyOwner (unfinished").let {
            it is CommandParseResult.Rejected
        })
        assertTrue(parser.parse("> //$notifyOwner unfinished)").let {
            it is CommandParseResult.Rejected
        })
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
