package com.shouter.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class InternalBrowserPendingRetryTest {

    @Test
    fun parsesSuccessfulWebViewInsertionResult() {
        assertEquals(
            BrowserAutomationEngine.TextEntryResult(true, "contenteditable_dom", true),
            BrowserAutomationEngine.parseTextEntryResult("\"ok:contenteditable_dom|stage=verified|focus=1\"")
        )
    }

    @Test
    fun parsesStructuredWebViewInsertionFailure() {
        assertEquals(
            BrowserAutomationEngine.TextEntryResult(false, "ambiguous_live_composer", false),
            BrowserAutomationEngine.parseTextEntryResult("\"fail:ambiguous_live_composer|stage=target_resolution|focus=0\"")
        )
    }

    @Test
    fun parsesJavaScriptExceptionStageAndFocusState() {
        assertEquals(
            BrowserAutomationEngine.TextEntryResult(false, "javascript_exception_TypeError", false),
            BrowserAutomationEngine.parseTextEntryResult(
                "\"fail:javascript_exception_TypeError|stage=focus|focus=0\""
            )
        )
    }

    @Test
    fun unreadableWebViewResultRemainsAnExplicitFailure() {
        val cases = listOf(
            null to "javascript_callback_null",
            "" to "javascript_callback_blank",
            "null" to "javascript_returned_null",
            "undefined" to "javascript_returned_undefined",
            "not-json" to "javascript_result_not_json_string"
        )
        cases.forEach { (raw, expectedReason) ->
            assertEquals(
                BrowserAutomationEngine.TextEntryResult(false, expectedReason),
                BrowserAutomationEngine.parseTextEntryResult(raw)
            )
        }
    }


    @Test
    fun hiddenStaleComposersDoNotBlockTheVisibleNewChatComposer() {
        val hidden = composerControl(
            selector = "#old-composer",
            ariaLabel = "Message",
            visible = false
        )
        val active = composerControl(
            selector = "#new-composer",
            ariaLabel = "Message",
            visible = true
        )
        assertSame(active, resolveChatGPTComposer(listOf(hidden, active)))
    }

    @Test
    fun retriesSavedPendingSendAfterBackoffEvenWhenCommentIsGone() {
        assertTrue(
            internalBrowserPendingSendRetryDue(
                hasPendingSend = true,
                handled = false,
                inFlight = false,
                retryAtMs = 8_000L,
                nowMs = 8_001L
            )
        )
    }

    @Test
    fun doesNotRetryBeforeBackoffExpires() {
        assertFalse(
            internalBrowserPendingSendRetryDue(
                hasPendingSend = true,
                handled = false,
                inFlight = false,
                retryAtMs = 8_000L,
                nowMs = 7_999L
            )
        )
    }

    @Test
    fun doesNotRetryWhenAlreadyHandledOrInFlight() {
        assertFalse(
            internalBrowserPendingSendRetryDue(
                hasPendingSend = true,
                handled = true,
                inFlight = false,
                retryAtMs = 0L,
                nowMs = 1L
            )
        )
        assertFalse(
            internalBrowserPendingSendRetryDue(
                hasPendingSend = true,
                handled = false,
                inFlight = true,
                retryAtMs = 0L,
                nowMs = 1L
            )
        )
    }

    @Test
    fun doesNotRetryWithoutSavedPendingSend() {
        assertFalse(
            internalBrowserPendingSendRetryDue(
                hasPendingSend = false,
                handled = false,
                inFlight = false,
                retryAtMs = 0L,
                nowMs = 1L
            )
        )
    }
    @Test
    fun refusesSendWhenLiveComposerDidNotReceiveText() {
        assertFalse(internalBrowserComposerTextVerified(listOf(""), "Wake up and read"))
        assertFalse(internalBrowserComposerTextVerified(emptyList(), "Wake up and read"))
    }

    @Test
    fun verifiesExpectedTextInExactlyOneLiveComposer() {
        assertTrue(internalBrowserComposerTextVerified(listOf("Wake up and read"), "Wake up and read"))
        assertTrue(internalBrowserComposerTextVerified(listOf("  Wake   up and read  "), "Wake up and read"))
        assertFalse(
            internalBrowserComposerTextVerified(
                listOf("Wake up and read", ""),
                "Wake up and read"
            )
        )
    }

    @Test
    fun rejectsBlankExpectedText() {
        assertFalse(internalBrowserComposerTextVerified(listOf("anything"), "   "))
    }

    @Test
    fun onlyExplicitlyReadableEmptyComposerAllowsReinsertionAfterVerificationFailure() {
        assertTrue(internalBrowserCanRetryInsertionAfterVerificationFailure(1, true, "  "))
        assertFalse(internalBrowserCanRetryInsertionAfterVerificationFailure(0, false, ""))
        assertFalse(internalBrowserCanRetryInsertionAfterVerificationFailure(2, true, ""))
        assertFalse(internalBrowserCanRetryInsertionAfterVerificationFailure(1, false, ""))
        assertFalse(internalBrowserCanRetryInsertionAfterVerificationFailure(1, true, "message already inserted"))
    }

    @Test
    fun redispatchesSameCommandAfterInsertionFailureBackoff() {
        assertTrue(
            internalBrowserCommandRetryDue(
                handled = false,
                inFlight = false,
                retryAtMs = 8_000L,
                nowMs = 8_001L
            )
        )
        assertFalse(
            internalBrowserCommandRetryDue(
                handled = false,
                inFlight = false,
                retryAtMs = 8_000L,
                nowMs = 7_999L
            )
        )
    }

    @Test
    fun commandRetryStillRespectsHandledAndInFlightState() {
        assertFalse(internalBrowserCommandRetryDue(handled = true, inFlight = false, retryAtMs = 0L, nowMs = 1L))
        assertFalse(internalBrowserCommandRetryDue(handled = false, inFlight = true, retryAtMs = 0L, nowMs = 1L))
    }

    @Test
    fun rejectsComposerTextWithUnexpectedPrefixOrSuffix() {
        assertFalse(internalBrowserComposerTextVerified(listOf("prefix Wake up and read"), "Wake up and read"))
        assertFalse(internalBrowserComposerTextVerified(listOf("Wake up and read suffix"), "Wake up and read"))
    }



    private fun composerControl(
        selector: String,
        rootSelector: String = selector,
        ariaLabel: String = "",
        placeholder: String = "",
        id: String = "",
        name: String = "",
        dataTestId: String = "",
        tag: String = "div",
        role: String = "textbox",
        type: String = "",
        contenteditable: String = "true",
        value: String = "Wake up and read",
        submissionScope: String = "",
        submissionScopeKind: String = "form",
        visible: Boolean = true
    ) = BrowserControl(
        tag = tag,
        role = role,
        label = "diagnostic label is not identity",
        placeholder = placeholder,
        value = value,
        type = type,
        selector = selector,
        enabled = true,
        editable = true,
        contentEditable = contenteditable.isNotBlank(),
        href = "",
        top = 0.0,
        inContextPanel = false,
        ariaLabel = ariaLabel,
        id = id,
        name = name,
        dataTestId = dataTestId,
        tagName = tag,
        inputType = type,
        contenteditableAttribute = contenteditable,
        composerRootSelector = rootSelector,
        submissionScopeSelector = submissionScope,
        isSendControl = false,
        isVisible = visible,
        submissionScopeKind = submissionScopeKind
    )

    @Test
    fun rejectsSearchChatsInputEvenThoughItContainsChatKeyword() {
        val search = composerControl(
            selector = "#search",
            ariaLabel = "Search chats",
            placeholder = "Search chats",
            dataTestId = "search-chats",
            tag = "input",
            role = "",
            type = "search",
            contenteditable = ""
        )
        assertEquals(null, resolveChatGPTComposer(listOf(search)))
    }

    @Test
    fun acceptsGenericLabelWhenStableComposerHostIdentityIsPresent() {
        val composer = composerControl(
            selector = "#composer",
            ariaLabel = "Editor",
            dataTestId = "composer-textarea"
        )
        assertSame(composer, resolveChatGPTComposer(listOf(composer)))
    }

    @Test
    fun keywordOnlyInLiveValueDoesNotEstablishComposerIdentity() {
        val decoy = composerControl(
            selector = "#editor",
            ariaLabel = "Editor",
            value = "Please send a chat message"
        )
        assertEquals(null, resolveChatGPTComposer(listOf(decoy)))
    }

    @Test
    fun nestedEditableHostAndTextboxResolveToOneLogicalComposer() {
        val host = composerControl(
            selector = "#composer",
            rootSelector = "#composer",
            ariaLabel = "Editor",
            dataTestId = "composer-textarea"
        )
        val descendant = composerControl(
            selector = "#composer > [role=textbox]",
            rootSelector = "#composer",
            ariaLabel = "Editor",
            dataTestId = "composer-textarea"
        )
        assertSame(host, resolveChatGPTComposer(listOf(host, descendant)))
    }

    @Test
    fun rejectsTwoDistinctGenuineComposersAsAmbiguous() {
        val first = composerControl(
            selector = "#composer-one",
            ariaLabel = "Message",
            dataTestId = "composer-one"
        )
        val second = composerControl(
            selector = "#composer-two",
            ariaLabel = "Message",
            dataTestId = "composer-two"
        )
        assertEquals(null, resolveChatGPTComposer(listOf(first, second)))
    }

    @Test
    fun recognizesPlaintextOnlyComposerByStableHostIdentity() {
        val composer = composerControl(
            selector = "#composer",
            ariaLabel = "Editor",
            dataTestId = "composer-textarea",
            contenteditable = "plaintext-only"
        )
        assertSame(composer, resolveChatGPTComposer(listOf(composer)))
    }

    @Test
    fun missingStableComposerIdentityPreventsSendAuthorization() {
        val unknown = composerControl(
            selector = "#unknown",
            ariaLabel = "Editor",
            value = "Wake up and read"
        )
        val resolved = resolveChatGPTComposer(listOf(unknown))
        assertEquals(null, resolved)
        assertFalse(internalBrowserComposerTextVerified(listOfNotNull(resolved?.value), "Wake up and read"))
    }

    @Test
    fun generalComposerResolverUsesStableIdentityForNonChatGPTPages() {
        val search = composerControl(
            selector = "#search",
            ariaLabel = "Search chats",
            placeholder = "Search chats",
            dataTestId = "search-chats",
            tag = "input",
            role = "",
            type = "search",
            contenteditable = ""
        )
        val composer = composerControl(
            selector = "#composer",
            ariaLabel = "Editor",
            dataTestId = "composer-textarea"
        )
        assertEquals(listOf(composer), resolveBrowserComposerCandidates(listOf(search, composer)))
    }

    @Test
    fun excludesNonTextInputEvenWithComposerLikeIdentifier() {
        val submit = composerControl(
            selector = "#submit",
            tag = "input",
            role = "",
            type = "submit",
            dataTestId = "composer-submit",
            contenteditable = ""
        )
        assertEquals(null, resolveChatGPTComposer(listOf(submit)))
    }

    private fun sendControl(
        selector: String,
        submissionScope: String,
        label: String = "Send",
        enabled: Boolean = true,
        submissionScopeKind: String = "form"
    ) = BrowserControl(
        tag = "button",
        role = "button",
        label = label,
        placeholder = "",
        value = "",
        type = "",
        selector = selector,
        enabled = enabled,
        editable = false,
        contentEditable = false,
        href = "",
        top = 0.0,
        inContextPanel = false,
        tagName = "BUTTON",
        submissionScopeSelector = submissionScope,
        isSendControl = true,
        isVisible = true,
        submissionScopeKind = submissionScopeKind
    )

    @Test
    fun pairsSendOnlyWithUniqueComposerInSameSubmissionScope() {
        val composer = composerControl(
            selector = "#composer",
            ariaLabel = "Message",
            submissionScope = "#composer-form"
        )
        val send = sendControl("#send", "#composer-form")
        val pair = resolveBrowserSubmissionPair(listOf(composer, send))
        assertSame(composer, pair?.composer)
        assertSame(send, pair?.send)
    }

    @Test
    fun rejectsPageGlobalSendWithoutComposerSubmissionScope() {
        val composer = composerControl(selector = "#composer", ariaLabel = "Message", submissionScope = "#form")
        val globalSend = sendControl("#global-send", "", submissionScopeKind = "")
        assertEquals(null, resolveBrowserSubmissionPair(listOf(composer, globalSend)))
    }

    @Test
    fun rejectsMultipleSendControlsInSameSubmissionScope() {
        val composer = composerControl(selector = "#composer", ariaLabel = "Message", submissionScope = "#form")
        val first = sendControl("#send-one", "#form")
        val second = sendControl("#send-two", "#form")
        assertEquals(null, resolveBrowserSubmissionPair(listOf(composer, first, second)))
    }

    @Test
    fun rejectsMultipleComposersInOneSubmissionScope() {
        val firstComposer = composerControl(
            selector = "#composer-one", ariaLabel = "Message",
            dataTestId = "composer-one", submissionScope = "#form"
        )
        val secondComposer = composerControl(
            selector = "#composer-two", ariaLabel = "Message",
            dataTestId = "composer-two", submissionScope = "#form"
        )
        val send = sendControl("#send", "#form")
        assertEquals(null, resolveBrowserSubmissionPair(listOf(firstComposer, secondComposer, send)))
    }

    @Test
    fun rejectsDisabledSendControl() {
        val composer = composerControl(selector = "#composer", ariaLabel = "Message", submissionScope = "#form")
        val send = sendControl("#send", "#form", enabled = false)
        assertEquals(null, resolveBrowserSubmissionPair(listOf(composer, send)))
    }

    @Test
    fun rejectsStopControlEvenIfItSharesSendIdentityAndScope() {
        val composer = composerControl(selector = "#composer", ariaLabel = "Message", submissionScope = "#form")
        val stop = sendControl("#send", "#form", label = "Stop generating").copy(isSendControl = false)
        assertEquals(null, resolveBrowserSubmissionPair(listOf(composer, stop)))
    }

    @Test
    fun rejectsHiddenSendControlEvenWhenIdentityAndScopeMatch() {
        val composer = composerControl(selector = "#composer", ariaLabel = "Message", submissionScope = "#form")
        val hiddenSend = sendControl("#send", "#form").copy(isVisible = false)
        assertEquals(null, resolveBrowserSubmissionPair(listOf(composer, hiddenSend)))
    }

    @Test
    fun rejectsBroadApplicationRootEvenWhenItContainsOneComposerAndOneSend() {
        val composer = composerControl(
            selector = "#composer",
            ariaLabel = "Message",
            submissionScope = "#app-root",
            submissionScopeKind = "app-root"
        )
        val unrelatedSend = sendControl(
            "#other-widget-send",
            "#app-root",
            submissionScopeKind = "app-root"
        )
        assertEquals(null, resolveBrowserSubmissionPair(listOf(composer, unrelatedSend)))
    }

    @Test
    fun acceptsComposerSpecificContainerScope() {
        val composer = composerControl(
            selector = "#composer",
            ariaLabel = "Message",
            submissionScope = "#composer-container",
            submissionScopeKind = "composer-container"
        )
        val send = sendControl(
            "#send",
            "#composer-container",
            submissionScopeKind = "composer-container"
        )
        assertSame(send, resolveBrowserSubmissionPair(listOf(composer, send))?.send)
    }

    @Test
    fun legacyPendingSendReinsertsOnlyOnceWhenNoInsertionOrSubmissionIsVisible() {
        assertTrue(
            internalBrowserShouldReinsertLegacyPendingSend(
                insertionVerified = false,
                alreadyReinserted = false,
                contextRecovery = false,
                transcriptFound = false,
                composerTextPresent = false,
                composerHasUnexpectedText = false,
                composerAmbiguous = false,
                sameConversation = true,
                composerExplicitlyEmpty = true,
                composerValueReadable = true
            )
        )
        assertFalse(
            internalBrowserShouldReinsertLegacyPendingSend(
                insertionVerified = true,
                alreadyReinserted = false,
                contextRecovery = false,
                transcriptFound = false,
                composerTextPresent = false,
                composerHasUnexpectedText = false,
                composerAmbiguous = false,
                sameConversation = true,
                composerExplicitlyEmpty = true,
                composerValueReadable = true
            )
        )
        assertFalse(
            internalBrowserShouldReinsertLegacyPendingSend(
                insertionVerified = false,
                alreadyReinserted = true,
                contextRecovery = false,
                transcriptFound = false,
                composerTextPresent = false,
                composerHasUnexpectedText = false,
                composerAmbiguous = false,
                sameConversation = true,
                composerExplicitlyEmpty = true,
                composerValueReadable = true
            )
        )
        assertFalse(
            internalBrowserShouldReinsertLegacyPendingSend(
                insertionVerified = false,
                alreadyReinserted = false,
                contextRecovery = true,
                transcriptFound = false,
                composerTextPresent = false,
                composerHasUnexpectedText = false,
                composerAmbiguous = false,
                sameConversation = true,
                composerExplicitlyEmpty = true,
                composerValueReadable = true
            )
        )
        assertFalse(
            internalBrowserShouldReinsertLegacyPendingSend(
                insertionVerified = false,
                alreadyReinserted = false,
                contextRecovery = false,
                transcriptFound = true,
                composerTextPresent = false,
                composerHasUnexpectedText = false,
                composerAmbiguous = false,
                sameConversation = true,
                composerExplicitlyEmpty = true,
                composerValueReadable = true
            )
        )
        assertFalse(
            internalBrowserShouldReinsertLegacyPendingSend(
                insertionVerified = false,
                alreadyReinserted = false,
                contextRecovery = false,
                transcriptFound = false,
                composerTextPresent = true,
                composerHasUnexpectedText = false,
                composerAmbiguous = false,
                sameConversation = true,
                composerExplicitlyEmpty = true,
                composerValueReadable = true
            )
        )
        assertFalse(
            internalBrowserShouldReinsertLegacyPendingSend(
                insertionVerified = false,
                alreadyReinserted = false,
                contextRecovery = false,
                transcriptFound = false,
                composerTextPresent = false,
                composerHasUnexpectedText = true,
                composerAmbiguous = false,
                sameConversation = true,
                composerExplicitlyEmpty = true,
                composerValueReadable = true
            )
        )
        assertFalse(
            internalBrowserShouldReinsertLegacyPendingSend(
                insertionVerified = false,
                alreadyReinserted = false,
                contextRecovery = false,
                transcriptFound = false,
                composerTextPresent = false,
                composerHasUnexpectedText = false,
                composerAmbiguous = true,
                sameConversation = true,
                composerExplicitlyEmpty = false,
                composerValueReadable = false
            )
        )
        assertFalse(
            internalBrowserShouldReinsertLegacyPendingSend(
                insertionVerified = false,
                alreadyReinserted = false,
                contextRecovery = false,
                transcriptFound = false,
                composerTextPresent = false,
                composerHasUnexpectedText = false,
                composerAmbiguous = false,
                sameConversation = false,
                composerExplicitlyEmpty = true,
                composerValueReadable = true
            )
        )
        // A missing/unreadable composer is not evidence that insertion failed.
        assertFalse(
            internalBrowserShouldReinsertLegacyPendingSend(
                insertionVerified = false,
                alreadyReinserted = false,
                contextRecovery = false,
                transcriptFound = false,
                composerTextPresent = false,
                composerHasUnexpectedText = false,
                composerAmbiguous = false,
                sameConversation = true,
                composerExplicitlyEmpty = false,
                composerValueReadable = false
            )
        )

        // A blank fallback string is not proof that the DOM value was readable.
        assertFalse(
            internalBrowserShouldReinsertLegacyPendingSend(
                insertionVerified = false,
                alreadyReinserted = false,
                contextRecovery = false,
                transcriptFound = false,
                composerTextPresent = false,
                composerHasUnexpectedText = false,
                composerAmbiguous = false,
                sameConversation = true,
                composerExplicitlyEmpty = true,
                composerValueReadable = false
            )
        )

    }

    @Test
    fun retriesActiveVisibleCommandBeforeDispatchingLaterCommands() {
        assertTrue(
            internalBrowserActiveCommandRetryDue(
                activeCommandId = "A",
                commandVisible = true,
                handled = false,
                inFlight = false,
                retryAtMs = 8_000L,
                nowMs = 8_001L
            )
        )
        assertFalse(
            internalBrowserActiveCommandRetryDue(
                activeCommandId = "A",
                commandVisible = false,
                handled = false,
                inFlight = false,
                retryAtMs = 0L,
                nowMs = 1L
            )
        )
        assertTrue(
            internalBrowserShouldSerializeBehindActiveCommand(
                activeCommandId = "A",
                candidateCommandId = "B",
                inFlight = false,
                hasPendingSend = false,
                contextRecoveryActive = false,
                retryAtMs = 8_000L,
                nowMs = 7_999L
            )
        )
        assertFalse(
            internalBrowserShouldSerializeBehindActiveCommand(
                activeCommandId = "A",
                candidateCommandId = "A",
                inFlight = false,
                hasPendingSend = false,
                contextRecoveryActive = false,
                retryAtMs = 0L,
                nowMs = 1L
            )
        )
    }

}