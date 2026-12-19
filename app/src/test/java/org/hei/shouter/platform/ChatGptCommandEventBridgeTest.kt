package org.hei.shouter.platform

import org.hei.shouter.core.*
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatGptCommandEventBridgeTest {
    private val parser = ShouterCommandParser(listOf(
        CommandDefinition("Shouter-ImDeactivating", ShouterAction.INSERT_ACTIVATION_TEXT),
        CommandDefinition("Shouter-NotifyOwner", ShouterAction.NOTIFY_OWNER),
        CommandDefinition("Shouter-NotifyButContinue", ShouterAction.NOTIFY_BUT_CONTINUE)
    ))
    private val bridge = ChatGptCommandEventBridge(
        parser, setOf("com.openai.chatgpt", "com.android.chrome"),
        2048, 0, 16, 100
    )

    private fun recognize(
        pkg: String = "com.openai.chatgpt",
        type: Int = 2048,
        flags: Int = 2,
        text: String? = "//Shouter-NotifyOwner (payload)",
        master: Boolean = true,
        disclosure: Boolean = true,
        completion: TerminalDisposition = TerminalDisposition.CONFIRMED,
        finality: TerminalDisposition = TerminalDisposition.CONFIRMED
    ) = bridge.recognize(pkg, type, flags, text, master, disclosure, completion, finality)

    @Test fun recognizesOneEligibleNodeOnlyWhenBothTerminalDispositionsAreConfirmed() {
        val result = recognize(text = "Earlier text\n//Shouter-NotifyOwner (Need help)")
        val command = result as CommandParseResult.Recognized
        assertEquals(ShouterAction.NOTIFY_OWNER, command.action)
        assertEquals("Need help", command.payload)
        assertNull(recognize(completion = TerminalDisposition.NOT_CONFIRMED))
        assertNull(recognize(finality = TerminalDisposition.NOT_CONFIRMED))
        assertNull(recognize(completion = TerminalDisposition.AMBIGUOUS))
    }

    @Test fun acceptsWindowContentChangedEventsRegardlessOfChangeSubtype() {
        for (flags in listOf(0, 1, 2, 4)) assertTrue(recognize(flags = flags) is CommandParseResult.Recognized)
    }

    @Test fun acceptsViewTextChangedEventWithoutWindowContentFlags() {
        val result = recognize(type = 16, flags = 0, text = "//Shouter-NotifyOwner (view text event)")
        assertEquals("view text event", (result as CommandParseResult.Recognized).payload)
    }

    @Test fun rejectsWrongPackageUnsupportedEventAndDisabledGates() {
        assertNull(recognize(pkg = "other.app"))
        assertNull(recognize(type = 32))
        assertNull(recognize(master = false))
        assertNull(recognize(disclosure = false))
    }

    @Test fun envelopePreservesOriginAndMetadataOnlyAfterConfirmation() {
        val app = bridge.recognizeEnvelope(
            "com.openai.chatgpt", 16, 0, "//Shouter-NotifyOwner (from app)",
            true, true, 1234L, TerminalDisposition.CONFIRMED, TerminalDisposition.CONFIRMED
        )!!
        assertEquals(CommandOrigin.CHATGPT_ANDROID, app.origin)
        assertEquals(1234L, app.observedAtMillis)
        assertEquals(16, app.eventType)

        val chrome = bridge.recognizeEnvelope(
            "com.android.chrome", 2048, 2, "//Shouter-NotifyButContinue (from browser)",
            true, true, 5678L, TerminalDisposition.CONFIRMED, TerminalDisposition.CONFIRMED
        )!!
        assertEquals(CommandOrigin.CHROME_ANDROID, chrome.origin)
        assertNull(bridge.recognizeEnvelope(
            "com.android.chrome", 2048, 2, "//Shouter-ImDeactivating",
            true, true, 5679L, TerminalDisposition.CONFIRMED, TerminalDisposition.NOT_CONFIRMED
        ))
    }

    @Test fun rejectsMissingOversizedAndDisallowedText() {
        assertNull(recognize(text = null))
        assertNull(recognize(text = "x".repeat(101)))
        assertNull(recognize(pkg = "org.mozilla.firefox"))
    }

    @Test fun ignoresQuotedFencedAndOrdinaryText() {
        assertEquals(CommandParseResult.NoCommand, recognize(text = "> > //Shouter-NotifyOwner (quoted)"))
        assertEquals(CommandParseResult.NoCommand, recognize(text = "ordinary prose"))
        val fence = "`".repeat(3)
        assertEquals(CommandParseResult.NoCommand, recognize(text = "$fence\n//Shouter-ImDeactivating\n$fence"))
    }

    @Test fun malformedPayloadIsRejectedWithoutDispatch() {
        assertTrue(recognize(text = "//Shouter-NotifyOwner (missing") is CommandParseResult.Rejected)
    }
}
