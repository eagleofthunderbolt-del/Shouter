package org.hei.shouter.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ShouterCommandParserTest {
    private val reactivate = "[[FIXTURE_REACTIVATE]]"
    private val attention = "[[FIXTURE_ATTENTION]]"
    private val notifyButContinue = "[[FIXTURE_NOTIFY_BUT_CONTINUE]]"
    private val parser = ShouterCommandParser(listOf(
        CommandDefinition(reactivate, ShouterAction.REACTIVATE),
        CommandDefinition(attention, ShouterAction.NOTIFY_OWNER_PAUSE),
        CommandDefinition(notifyButContinue, ShouterAction.NOTIFY_OWNER_CONTINUE)
    ))

    @Test fun recognizesConfiguredEndOfResponseReactivationAndPreservesBody() {
        assertEquals(
            CommandParseResult.Recognized(ShouterAction.REACTIVATE, reactivate, "Finished."),
            parser.parse("Finished. $reactivate")
        )
    }

    @Test fun recognizesOwnerAttentionCommand() {
        val result = parser.parse("Need human input $attention")
        assertTrue(result is CommandParseResult.Recognized)
        assertEquals(ShouterAction.NOTIFY_OWNER_PAUSE, (result as CommandParseResult.Recognized).action)
    }

    @Test fun recognizesNotifyButContinueCommand() {
        val result = parser.parse("Repeated output detected $notifyButContinue")
        assertTrue(result is CommandParseResult.Recognized)
        assertEquals(ShouterAction.NOTIFY_OWNER_CONTINUE, (result as CommandParseResult.Recognized).action)
    }

    @Test fun ignoresOrdinaryResponseWithoutCommand() {
        assertEquals(CommandParseResult.NoCommand, parser.parse("Ordinary response."))
    }

    @Test fun ignoresCommandLikeTextThatIsNotAtResponseEnd() {
        assertEquals(
            CommandParseResult.NoCommand,
            parser.parse("$reactivate followed by ordinary text")
        )
    }

    @Test fun acceptsTrailingWhitespaceAfterCommand() {
        val result = parser.parse("Done. $reactivate  \n")
        assertTrue(result is CommandParseResult.Recognized)
    }

    @Test fun rejectsCommandTokenAttachedToBodyWithoutSeparator() {
        val result = parser.parse("body$reactivate")
        assertTrue(result is CommandParseResult.Rejected)
    }

    @Test fun rejectsAmbiguousOverlappingConfiguredTokens() {
        val ambiguous = ShouterCommandParser(listOf(
            CommandDefinition("!END", ShouterAction.REACTIVATE),
            CommandDefinition("END", ShouterAction.NOTIFY_OWNER_PAUSE)
        ))
        assertTrue(ambiguous.parse("body !END") is CommandParseResult.Rejected)
    }

    @Test fun rejectsDuplicateTokenConfiguration() {
        val thrown = runCatching {
            ShouterCommandParser(listOf(
                CommandDefinition("same", ShouterAction.REACTIVATE),
                CommandDefinition("same", ShouterAction.NOTIFY_OWNER_PAUSE)
            ))
        }.exceptionOrNull()
        assertTrue(thrown is IllegalArgumentException)
    }

    @Test fun rejectsBlankTokenConfiguration() {
        val thrown = runCatching {
            ShouterCommandParser(listOf(CommandDefinition("  ", ShouterAction.REACTIVATE)))
        }.exceptionOrNull()
        assertTrue(thrown is IllegalArgumentException)
    }

    @Test fun emptyResponseHasNoCommand() {
        assertEquals(CommandParseResult.NoCommand, parser.parse(""))
        assertEquals(CommandParseResult.NoCommand, parser.parse("  \n"))
    }

    @Test fun parserDoesNotInventDefaultCommandTokens() {
        val thrown = runCatching { ShouterCommandParser(emptyList()) }.exceptionOrNull()
        assertTrue(thrown is IllegalArgumentException)
    }
}
