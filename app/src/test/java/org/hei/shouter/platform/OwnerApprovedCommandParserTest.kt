package org.hei.shouter.platform

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class OwnerApprovedCommandParserTest {
    @Test fun parsesNotifyOwnerPayloadExactly() {
        val result = OwnerApprovedCommandParser.parse("Status text\n> //Shouter-NotifyOwner (Please review (the build))")
        assertTrue(result is OwnerCommandParse.Accepted)
        val command = (result as OwnerCommandParse.Accepted).value
        assertEquals(OwnerCommand.NOTIFY_OWNER, command.command)
        assertEquals("Please review (the build)", command.payload)
    }

    @Test fun parsesNotifyButContinue() {
        val result = OwnerApprovedCommandParser.parse("> //Shouter-NotifyButContinue (Repeated output)")
        assertEquals(
            OwnerCommand.NOTIFY_BUT_CONTINUE,
            (result as OwnerCommandParse.Accepted).value.command
        )
    }

    @Test fun parsesExactActivationCommand() {
        val result = OwnerApprovedCommandParser.parse("> //Shouter-ImDeactivating")
        assertEquals(
            OwnerCommand.INSERT_ACTIVATION_TEXT,
            (result as OwnerCommandParse.Accepted).value.command
        )
    }

    @Test fun rejectsMultipleActiveCommandLines() {
        val result = OwnerApprovedCommandParser.parse(
            "> //Shouter-NotifyOwner (one)\n\n> //Shouter-ImDeactivating"
        )
        assertTrue(result is OwnerCommandParse.Rejected)
    }

    @Test fun ignoresOrdinaryQuotesAndFencedCode() {
        val result = OwnerApprovedCommandParser.parse(
            "> quoted text\n> //Shouter-NotifyOwner (quoted)\n\n```text\n> //Shouter-NotifyOwner (code)\n```"
        )
        assertEquals(OwnerCommandParse.None, result)
    }

    @Test fun topLevelHeadingEndsQuotedParagraph() {
        val result = OwnerApprovedCommandParser.parse(
            "> quoted paragraph\n# New section\n> //Shouter-NotifyOwner (active)"
        )
        assertTrue(result is OwnerCommandParse.Accepted)
    }

    @Test fun crlfInputIsRecognized() {
        val result = OwnerApprovedCommandParser.parse("> //Shouter-NotifyOwner (body)\r\n")
        assertTrue(result is OwnerCommandParse.Accepted)
    }

    @Test fun plainCommandWithoutReservedPrefixIsIgnored() {
        assertEquals(OwnerCommandParse.None, OwnerApprovedCommandParser.parse("//Shouter-NotifyOwner (body)"))
    }
}
