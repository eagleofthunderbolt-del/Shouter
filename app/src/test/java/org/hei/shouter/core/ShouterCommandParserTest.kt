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

    @Test fun parseBottommostSelectsOnlyTheLastCommandInWindowSnapshot() {
        val screen = """
            Again
            //$notifyButContinue (older notification)
            Copy
            Again
            //$notifyButContinue (Shouter recognition test)
            Copy
            Send I'm deactivating
            //$reactivate
            Copy
        """.trimIndent()
        val result = parser.parseBottommost(screen) as CommandParseResult.Recognized
        assertEquals(ShouterAction.INSERT_ACTIVATION_TEXT, result.action)
        assertEquals(reactivate, result.commandToken)
    }

    @Test fun parseBottommostRecognizesNotifyButContinueBelowOlderCommands() {
        val screen = """
            //$reactivate
            Copy
            //$notifyButContinue (bottom payload)
        """.trimIndent()
        val result = parser.parseBottommost(screen) as CommandParseResult.Recognized
        assertEquals(ShouterAction.NOTIFY_BUT_CONTINUE, result.action)
        assertEquals("bottom payload", result.payload)
    }

    @Test fun consecutiveIdenticalCommandsHaveDifferentOccurrenceIdentities() {
        val token = "Shouter-ImDeactivating"
        val first = commandOccurrenceIdentity("Earlier response\n//$token", token, null)
        val second = commandOccurrenceIdentity("Earlier response\n//$token\nIntervening message\n//$token", token, null)
        assertTrue(first != second)
    }

    @Test fun occurrenceDispositionDistinguishesPendingConsumedAndNewCommands() {
        val identity = "same-occurrence"
        assertEquals(CommandOccurrenceDisposition.ALREADY_PENDING, classifyCommandOccurrence(identity, null, identity))
        assertEquals(CommandOccurrenceDisposition.ALREADY_CONSUMED, classifyCommandOccurrence(identity, identity, null))
        assertEquals(CommandOccurrenceDisposition.NEW, classifyCommandOccurrence(identity, "older", null))
        assertEquals(CommandOccurrenceDisposition.ALREADY_PENDING, classifyCommandOccurrence(identity, identity, identity))
    }

    @Test fun recognizesRequiredStandaloneActivationLine() {
        assertEquals(
            CommandParseResult.Recognized(ShouterAction.INSERT_ACTIVATION_TEXT, reactivate, "Finished.", null),
            parser.parse("Finished.\n//$reactivate")
        )
    }

    @Test fun recognizesNotifyOwnerAndExtractsOnlyParenthesizedPayload() {
        assertEquals(
            CommandParseResult.Recognized(ShouterAction.NOTIFY_OWNER, notifyOwner, "The work is complete.", "App is complete"),
            parser.parse("The work is complete.\n//$notifyOwner (App is complete)")
        )
    }

    @Test fun recognizesNotifyButContinueAndExtractsPayload() {
        assertEquals(
            CommandParseResult.Recognized(ShouterAction.NOTIFY_BUT_CONTINUE, notifyButContinue, "", "New task received"),
            parser.parse("//$notifyButContinue (New task received)")
        )
    }

    @Test fun commandMayAppearBeforeAdditionalAssistantText() {
        val result = parser.parse("//$notifyOwner (Done)\nAdditional assistant text")
        assertTrue(result is CommandParseResult.Recognized)
        assertEquals("Done", (result as CommandParseResult.Recognized).payload)
    }

    @Test fun recognizesColumnZeroDoubleSlashCommand() {
        assertTrue(parser.parse("//$notifyOwner (valid payload)") is CommandParseResult.Recognized)
    }

    @Test fun oldMarkdownBlockquoteCommandPrefixIsNotActive() {
        assertEquals(CommandParseResult.NoCommand, parser.parse("> //$notifyOwner (old syntax)"))
    }

    @Test fun ignoresInlineCommandMention() {
        assertEquals(CommandParseResult.NoCommand, parser.parse("Some prose > //$notifyOwner (not standalone)"))
    }

    @Test fun ignoresIndentedCommandLine() {
        assertEquals(CommandParseResult.NoCommand, parser.parse("  //$notifyOwner (not column zero)"))
    }

    @Test fun recognizesReservedCommandAfterQuotedParagraphWithoutBlankBoundary() {
        assertEquals(
            CommandParseResult.Recognized(
                ShouterAction.NOTIFY_OWNER,
                notifyOwner,
                "> quoted paragraph",
                "active payload"
            ),
            parser.parse("> quoted paragraph\n//$notifyOwner (active payload)")
        )
    }

    @Test fun recognizesReservedCommandAfterQuotedParagraphBoundary() {
        assertTrue(parser.parse("> quoted paragraph\n\n//$notifyOwner (active payload)") is CommandParseResult.Recognized)
    }

    @Test fun ignoresNestedBlockquoteCommandLikeContent() {
        assertEquals(CommandParseResult.NoCommand, parser.parse("> > //$notifyOwner (nested quote)"))
    }

    @Test fun ignoresCommandInsideBacktickFencedCode() {
        val fence = 96.toChar().toString().repeat(3)
        assertEquals(
            CommandParseResult.NoCommand,
            parser.parse("Example:\n$fence" + "text\n//$notifyOwner (not active)\n$fence")
        )
    }

    @Test fun ignoresCommandInsideTildeFencedCode() {
        assertEquals(CommandParseResult.NoCommand, parser.parse("~~~text\n//$notifyOwner (not active)\n~~~"))
    }

    @Test fun commandAfterTopLevelFenceDoesNotInheritQuotedParagraphState() {
        val fence = 96.toChar().toString().repeat(3)
        val result = parser.parse("> quoted paragraph\n$fence" + "text\ncode sample\n$fence\n//$notifyOwner (active payload)")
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
        val result = parser.parse("Intro\r\n$fence" + "text\r\n//$notifyOwner (must stay ignored)\r\n$fence\r\n//$notifyOwner (active payload)\r\n")
        assertEquals(
            CommandParseResult.Recognized(
                ShouterAction.NOTIFY_OWNER,
                notifyOwner,
                "Intro\r\n$fence" + "text\r\n//$notifyOwner (must stay ignored)\r\n$fence",
                "active payload"
            ),
            result
        )
    }

    @Test fun rejectsMultipleConsecutiveActiveCommandLines() {
        assertTrue(parser.parse("//$reactivate\n//$notifyOwner (ambiguous)") is CommandParseResult.Rejected)
    }

    @Test fun rejectsMultipleCommandsSeparatedByParagraphBoundary() {
        assertTrue(parser.parse("//$reactivate\n\n//$notifyOwner (ambiguous)") is CommandParseResult.Rejected)
    }

    @Test fun acceptsBalancedNestedParenthesesInNotificationPayload() {
        val result = parser.parse("//$notifyOwner (outer (inner) text)")
        assertEquals("outer (inner) text", (result as CommandParseResult.Recognized).payload)
    }

    @Test fun rejectsUnbalancedNotificationPayload() {
        assertTrue(parser.parse("//$notifyOwner (unfinished") is CommandParseResult.Rejected)
        assertTrue(parser.parse("//$notifyOwner unfinished)") is CommandParseResult.Rejected)
    }

    @Test fun rejectsEmptyNotificationPayload() {
        assertTrue(parser.parse("//$notifyOwner ()") is CommandParseResult.Rejected)
    }

    @Test fun rejectsTextAfterClosingPayloadParenthesis() {
        assertTrue(parser.parse("//$notifyOwner (valid) trailing") is CommandParseResult.Rejected)
    }

    @Test fun rejectsPayloadOnActivationCommand() {
        assertTrue(parser.parse("//$reactivate (unexpected)") is CommandParseResult.Rejected)
    }

    @Test fun rejectsUnknownReservedCommand() {
        assertTrue(parser.parse("//Shouter-Unknown") is CommandParseResult.Rejected)
    }

    @Test fun recognizesReservedCommandAfterQuotedLazyContinuationLine() {
        assertEquals(
            CommandParseResult.Recognized(
                ShouterAction.NOTIFY_OWNER,
                notifyOwner,
                "> quoted paragraph\nlazy continuation text",
                "active payload"
            ),
            parser.parse("> quoted paragraph\nlazy continuation text\n//$notifyOwner (active payload)")
        )
    }

    @Test fun rejectsNotificationCommandWithoutPayload() {
        assertTrue(parser.parse("//$notifyOwner") is CommandParseResult.Rejected)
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
    @Test fun recognizesCommandWrappedInSingleInlineBackticks() {
        val tick = 96.toChar()
        val wrapped = "$tick//$notifyButContinue (Shouter recognition test)$tick"
        val result = parser.parseBottommost("ChatGPT said:\n$wrapped") as CommandParseResult.Recognized
        assertEquals(ShouterAction.NOTIFY_BUT_CONTINUE, result.action)
        assertEquals("Shouter recognition test", result.payload)
    }

    @Test fun ignoresInlineCodeMentionEmbeddedInProse() {
        val tick = 96.toChar()
        assertEquals(
            CommandParseResult.NoCommand,
            parser.parse("Example: $tick//$notifyButContinue (not a command)$tick")
        )
    }

    @Test fun recognizesCommandInAssistantTranscriptSection() {
        val screen = """
            You said:
            Send command
            ChatGPT said:
            //$notifyButContinue (Shouter recognition test)
        """.trimIndent()
        val result = parser.parseBottommost(screen) as CommandParseResult.Recognized
        assertEquals(ShouterAction.NOTIFY_BUT_CONTINUE, result.action)
        assertEquals("Shouter recognition test", result.payload)
    }

    @Test fun bottommostAssistantCommandWinsOverEarlierUserCommand() {
        val screen = """
            You said:
            //$notifyOwner (earlier user command)
            ChatGPT said:
            //$notifyButContinue (latest assistant command)
        """.trimIndent()
        val result = parser.parseBottommost(screen) as CommandParseResult.Recognized
        assertEquals(ShouterAction.NOTIFY_BUT_CONTINUE, result.action)
        assertEquals("latest assistant command", result.payload)
    }

}
