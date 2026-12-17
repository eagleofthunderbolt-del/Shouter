package org.hei.shouter.platform

import org.hei.shouter.core.CommandDefinition
import org.hei.shouter.core.CommandParseResult
import org.hei.shouter.core.ShouterAction
import org.hei.shouter.core.ShouterCommandParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatGptCommandEventBridgeTest {
    private val parser = ShouterCommandParser(
        listOf(
            CommandDefinition("Shouter-ImDeactivating", ShouterAction.INSERT_ACTIVATION_TEXT),
            CommandDefinition("Shouter-NotifyOwner", ShouterAction.NOTIFY_OWNER),
            CommandDefinition("Shouter-NotifyButContinue", ShouterAction.NOTIFY_BUT_CONTINUE)
        )
    )
    private val bridge = ChatGptCommandEventBridge(
        parser = parser,
        expectedPackage = "com.openai.chatgpt",
        expectedEventType = 17,
        maxTextCharacters = 100
    )

    @Test fun passesOneEligibleEventTextDirectlyToTheSharedParser() {
        val result = bridge.recognize(
            packageName = "com.openai.chatgpt",
            eventType = 17,
            eventText = listOf("Earlier text\n> //Shouter-NotifyOwner (Need help)"),
            masterEnabled = true,
            disclosureAccepted = true
        )
        val recognized = result as CommandParseResult.Recognized
        assertEquals(ShouterAction.NOTIFY_OWNER, recognized.action)
        assertEquals("Need help", recognized.payload)
    }

    @Test fun ignoresWrongPackageAndEventType() {
        assertNull(bridge.recognize("other.app", 17, listOf("> //Shouter-ImDeactivating"), true, true))
        assertNull(bridge.recognize("com.openai.chatgpt", 18, listOf("> //Shouter-ImDeactivating"), true, true))
    }

    @Test fun masterAndDisclosureMustBothBeEnabled() {
        assertNull(bridge.recognize("com.openai.chatgpt", 17, listOf("> //Shouter-ImDeactivating"), false, true))
        assertNull(bridge.recognize("com.openai.chatgpt", 17, listOf("> //Shouter-ImDeactivating"), true, false))
    }

    @Test fun rejectsAmbiguousOrMissingEventTextValues() {
        assertNull(bridge.recognize("com.openai.chatgpt", 17, emptyList(), true, true))
        assertNull(bridge.recognize("com.openai.chatgpt", 17, listOf("first", "second"), true, true))
    }

    @Test fun rejectsOversizedEventTextBeforeParsing() {
        assertNull(bridge.recognize("com.openai.chatgpt", 17, listOf("x".repeat(101)), true, true))
    }

    @Test fun parserStillIgnoresQuotedFencedAndOrdinaryText() {
        assertEquals(
            CommandParseResult.NoCommand,
            bridge.recognize("com.openai.chatgpt", 17, listOf("> > //Shouter-NotifyOwner (quoted)"), true, true)
        )
        assertEquals(
            CommandParseResult.NoCommand,
            bridge.recognize("com.openai.chatgpt", 17, listOf("ordinary prose"), true, true)
        )
        val fence = 96.toChar().toString().repeat(3)
        assertEquals(
            CommandParseResult.NoCommand,
            bridge.recognize("com.openai.chatgpt", 17, listOf("$fence\n> //Shouter-ImDeactivating\n$fence"), true, true)
        )
    }

    @Test fun malformedCommandIsRejectedWithoutAnyActionDispatch() {
        val result = bridge.recognize(
            "com.openai.chatgpt",
            17,
            listOf("> //Shouter-NotifyOwner (missing"),
            true,
            true
        )
        assertTrue(result is CommandParseResult.Rejected)
    }
}
