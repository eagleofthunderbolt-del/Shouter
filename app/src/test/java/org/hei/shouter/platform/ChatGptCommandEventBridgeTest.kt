package org.hei.shouter.platform

import org.hei.shouter.core.CommandDefinition
import org.hei.shouter.core.CommandParseResult
import org.hei.shouter.core.ShouterAction
import org.hei.shouter.core.ShouterCommandParser
import org.hei.shouter.core.TerminalDisposition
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
        expectedPackages = setOf("com.openai.chatgpt", "com.android.chrome"),
        expectedEventType = 2048,
        requiredContentChangeType = 0,
        additionalExpectedEventType = 16,
        maxTextCharacters = 100
    )

    @Test fun passesOneEligibleChangedNodeTextDirectlyToTheSharedParser() {
        val result = bridge.recognize(
            packageName = "com.openai.chatgpt",
            eventType = 2048,
            contentChangeTypes = 2,
            sourceText = "Earlier text\n//Shouter-NotifyOwner (Need help)",
            masterEnabled = true,
            disclosureAccepted = true,
            responseCompletion = TerminalDisposition.CONFIRMED,
            terminalFinality = TerminalDisposition.CONFIRMED
        )
        val recognized = result as CommandParseResult.Recognized
        assertEquals(ShouterAction.NOTIFY_OWNER, recognized.action)
        assertEquals("Need help", recognized.payload)
    }

    @Test fun acceptsWindowContentChangedEventsRegardlessOfChangeSubtype() {
        for (changeFlags in listOf(0, 1, 2, 4)) {
            val result = bridge.recognize(
                "com.openai.chatgpt", 2048, changeFlags,
                "//Shouter-NotifyOwner (test payload)", true, true
            )
            assertTrue(result is CommandParseResult.Recognized)
        }
    }

    @Test fun ignoresWrongPackageAndUnsupportedEventType() {
        assertNull(bridge.recognize("other.app", 2048, 2, "//Shouter-ImDeactivating", true, true, TerminalDisposition.CONFIRMED, TerminalDisposition.CONFIRMED))
        assertNull(bridge.recognize("com.openai.chatgpt", 32, 2, "//Shouter-ImDeactivating", true, true))
    }

    @Test fun acceptsViewTextChangedEventWithoutWindowContentFlags() {
        val result = bridge.recognize(
            packageName = "com.openai.chatgpt",
            eventType = 16,
            contentChangeTypes = 0,
            sourceText = "//Shouter-NotifyOwner (view text event)",
            masterEnabled = true,
            disclosureAccepted = true
        )
        val recognized = result as CommandParseResult.Recognized
        assertEquals(ShouterAction.NOTIFY_OWNER, recognized.action)
        assertEquals("view text event", recognized.payload)
    }
    @Test fun envelopePreservesChatGptAndChromeOriginAndEventMetadata() {
        val chatGpt = bridge.recognizeEnvelope(
            packageName = "com.openai.chatgpt", eventType = 16, contentChangeTypes = 0,
            sourceText = "//Shouter-NotifyOwner (from app)", masterEnabled = true,
            disclosureAccepted = true, observedAtMillis = 1234L,
            responseCompletion = TerminalDisposition.CONFIRMED,
            terminalFinality = TerminalDisposition.CONFIRMED
        )!!
        assertEquals(org.hei.shouter.core.CommandOrigin.CHATGPT_ANDROID, chatGpt.origin)
        assertEquals(1234L, chatGpt.observedAtMillis)
        assertEquals(16, chatGpt.eventType)
        assertTrue(chatGpt.command is CommandParseResult.Recognized)

        val chrome = bridge.recognizeEnvelope(
            packageName = "com.android.chrome", eventType = 2048, contentChangeTypes = 2,
            sourceText = "//Shouter-NotifyButContinue (from browser)", masterEnabled = true,
            disclosureAccepted = true, observedAtMillis = 5678L,
            responseCompletion = TerminalDisposition.CONFIRMED,
            terminalFinality = TerminalDisposition.CONFIRMED
        )!!
        assertEquals(org.hei.shouter.core.CommandOrigin.CHROME_ANDROID, chrome.origin)
        assertEquals(5678L, chrome.observedAtMillis)
    }

    @Test fun envelopeRejectsUnknownPackageAndDisabledGates() {
        assertNull(bridge.recognizeEnvelope("other.app", 2048, 2, "//Shouter-ImDeactivating", true, true, 1L, TerminalDisposition.CONFIRMED, TerminalDisposition.CONFIRMED))
        assertNull(bridge.recognizeEnvelope("com.android.chrome", 2048, 2, "//Shouter-ImDeactivating", false, true, 1L, TerminalDisposition.CONFIRMED, TerminalDisposition.CONFIRMED))
    }

    @Test fun recognizesCommandsFromChromeChangedNodeText() {
        val result = bridge.recognize(
            packageName = "com.android.chrome",
            eventType = 2048,
            contentChangeTypes = 2,
            sourceText = "Page content\n//Shouter-NotifyButContinue (Chrome task)",
            masterEnabled = true,
            disclosureAccepted = true
        )
        val recognized = result as CommandParseResult.Recognized
        assertEquals(ShouterAction.NOTIFY_BUT_CONTINUE, recognized.action)
        assertEquals("Chrome task", recognized.payload)
    }

    @Test fun rejectsPackagesOutsideExplicitAllowlist() {
        assertNull(bridge.recognize("org.mozilla.firefox", 2048, 2, "//Shouter-ImDeactivating", true, true))
    }

    @Test fun masterAndDisclosureMustBothBeEnabled() {
        assertNull(bridge.recognize("com.openai.chatgpt", 2048, 2, "//Shouter-ImDeactivating", false, true))
        assertNull(bridge.recognize("com.openai.chatgpt", 2048, 2, "//Shouter-ImDeactivating", true, false, TerminalDisposition.CONFIRMED, TerminalDisposition.CONFIRMED))
    }

    @Test fun rejectsMissingAndOversizedSourceText() {
        assertNull(bridge.recognize("com.openai.chatgpt", 2048, 2, null, true, true))
        assertNull(bridge.recognize("com.openai.chatgpt", 2048, 2, "x".repeat(101), true, true))
    }

    @Test fun parserStillIgnoresQuotedFencedAndOrdinaryText() {
        assertEquals(
            CommandParseResult.NoCommand,
            bridge.recognize("com.openai.chatgpt", 2048, 2, "> > //Shouter-NotifyOwner (quoted)", true, true, TerminalDisposition.CONFIRMED, TerminalDisposition.CONFIRMED)
        )
        assertEquals(
            CommandParseResult.NoCommand,
            bridge.recognize("com.openai.chatgpt", 2048, 2, "ordinary prose", true, true)
        )
        val fence = 96.toChar().toString().repeat(3)
        assertEquals(
            CommandParseResult.NoCommand,
            bridge.recognize("com.openai.chatgpt", 2048, 2, "$fence\n//Shouter-ImDeactivating\n$fence", true, true)
        )
    }

    @Test fun malformedCommandIsRejectedWithoutAnyActionDispatch() {
        val result = bridge.recognize(
            "com.openai.chatgpt",
            2048,
            2,
            "//Shouter-NotifyOwner (missing",
            true,
            true,
            TerminalDisposition.CONFIRMED,
            TerminalDisposition.CONFIRMED
        )
        assertTrue(result is CommandParseResult.Rejected)
    }
}
