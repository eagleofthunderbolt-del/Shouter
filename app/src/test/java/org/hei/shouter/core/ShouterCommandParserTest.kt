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

    @Test fun recognizesExactColumnZeroPrefixAnywhereInMessage() {
        val result = parser.parse("Earlier text\n//$notifyOwner (Need input)\nTrailing text")
        assertTrue(result is CommandParseResult.Recognized)
        assertEquals(ShouterAction.NOTIFY_OWNER, (result as CommandParseResult.Recognized).action)
        assertEquals(notifyOwner, result.commandToken)
        assertEquals("Need input", result.payload)
    }

    @Test fun recognizesActivationCommandWithoutPayload() {
        val result = parser.parse("Finished.\n//$reactivate")
        assertTrue(result is CommandParseResult.Recognized)
        assertEquals(ShouterAction.INSERT_ACTIVATION_TEXT, (result as CommandParseResult.Recognized).action)
        assertEquals(null, result.payload)
    }

    @Test fun recognizesNotifyButContinueAndExtractsPayload() {
        val result = parser.parse("//$notifyButContinue (New task received)")
        assertTrue(result is CommandParseResult.Recognized)
        assertEquals(ShouterAction.NOTIFY_BUT_CONTINUE, (result as CommandParseResult.Recognized).action)
        assertEquals("New task received", result.payload)
    }

    @Test fun ignoresInlineAndIndentedCommandMentions() {
        assertEquals(CommandParseResult.NoCommand, parser.parse("Some prose //$notifyOwner (not standalone)"))
        assertEquals(CommandParseResult.NoCommand, parser.parse("  //$notifyOwner (not column zero)"))
    }

    @Test fun ignoresQuotedAndNestedBlockquotedCommands() {
        assertEquals(CommandParseResult.NoCommand, parser.parse("> //$notifyOwner (quoted)"))
        assertEquals(CommandParseResult.NoCommand, parser.parse("> > //$notifyOwner (nested quote)"))
        assertEquals(CommandParseResult.NoCommand, parser.parse("> quoted paragraph\n//$notifyOwner (still quoted)"))
    }

    @Test fun recognizesCommandAfterQuotedParagraphBoundary() {
        assertTrue(parser.parse("> quoted paragraph\n\n//$notifyOwner (active)") is CommandParseResult.Recognized)
    }

    @Test fun ignoresCommandsInsideBacktickAndTildeFencedCode() {
        val fence = 96.toChar().toString().repeat(3)
        assertEquals(CommandParseResult.NoCommand, parser.parse("$fence\n//$notifyOwner (quoted)\n$fence"))
        assertEquals(CommandParseResult.NoCommand, parser.parse("~~~text\n//$notifyOwner (quoted)\n~~~"))
    }

    @Test fun rejectsMultipleActiveCommandsAsAmbiguous() {
        assertTrue(parser.parse("//$reactivate\n\n//$notifyOwner (ambiguous)") is CommandParseResult.Rejected)
    }

    @Test fun acceptsBalancedNestedParenthesesInNotificationPayload() {
        val result = parser.parse("//$notifyOwner (outer (inner) text)")
        assertEquals("outer (inner) text", (result as CommandParseResult.Recognized).payload)
    }

    @Test fun rejectsMalformedNotificationPayloads() {
        assertTrue(parser.parse("//$notifyOwner (unfinished") is CommandParseResult.Rejected)
        assertTrue(parser.parse("//$notifyOwner unfinished)") is CommandParseResult.Rejected)
        assertTrue(parser.parse("//$notifyOwner ()") is CommandParseResult.Rejected)
        assertTrue(parser.parse("//$notifyOwner (valid) trailing") is CommandParseResult.Rejected)
        assertTrue(parser.parse("//$notifyOwner") is CommandParseResult.Rejected)
    }

    @Test fun rejectsPayloadOnActivationCommand() {
        assertTrue(parser.parse("//$reactivate (unexpected)") is CommandParseResult.Rejected)
    }

    @Test fun rejectsUnknownReservedCommand() {
        assertTrue(parser.parse("//Shouter-Unknown") is CommandParseResult.Rejected)
    }

    @Test fun rejectsDuplicateAndBlankTokenConfiguration() {
        assertTrue(runCatching {
            ShouterCommandParser(listOf(
                CommandDefinition("same", ShouterAction.INSERT_ACTIVATION_TEXT),
                CommandDefinition("same", ShouterAction.NOTIFY_OWNER)
            ))
        }.exceptionOrNull() is IllegalArgumentException)
        assertTrue(runCatching {
            ShouterCommandParser(listOf(CommandDefinition("  ", ShouterAction.INSERT_ACTIVATION_TEXT)))
        }.exceptionOrNull() is IllegalArgumentException)
        assertTrue(runCatching { ShouterCommandParser(emptyList()) }.exceptionOrNull() is IllegalArgumentException)
    }
}
