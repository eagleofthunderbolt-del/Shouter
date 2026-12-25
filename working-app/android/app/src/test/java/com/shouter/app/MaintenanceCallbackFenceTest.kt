package com.shouter.app

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MaintenanceCallbackFenceTest {
    @Test
    fun stopThenRestartInvalidatesOldWorkerGeneration() {
        val fence = expectedFence()
        val restarted = authorizedState().copy(monitorGeneration = fence.monitorGeneration + 1)

        assertFalse(maintenanceCallbackIsAuthorized(fence, restarted))
    }

    @Test
    fun navigationConversationOrDocumentReplacementInvalidatesCallback() {
        val fence = expectedFence()

        assertFalse(maintenanceCallbackIsAuthorized(fence, authorizedState().copy(
            pageOrigin = "https://example.com",
            webViewOrigin = "https://example.com"
        )))
        assertFalse(maintenanceCallbackIsAuthorized(fence, authorizedState().copy(
            pageConversationId = "different-conversation",
            webViewConversationId = "different-conversation"
        )))
        assertFalse(maintenanceCallbackIsAuthorized(fence, authorizedState().copy(
            documentIdentity = "replacement-document"
        )))
    }

    @Test
    fun ownerToggleRevocationInvalidatesCallback() {
        val fence = expectedFence()

        assertFalse(maintenanceCallbackIsAuthorized(fence, authorizedState().copy(ownerEnabled = false)))
    }

    @Test
    fun revocationBetweenResultSubmissionAndInstallerCheckBlocksInstaller() {
        val fence = expectedFence()
        val beforeResultSubmission = authorizedState()
        val afterResultSubmissionButBeforeInstaller = authorizedState().copy(ownerEnabled = false)

        assertTrue(maintenanceCallbackIsAuthorized(fence, beforeResultSubmission))
        assertFalse(maintenanceCallbackIsAuthorized(fence, afterResultSubmissionButBeforeInstaller))
    }

    private fun expectedFence() = MaintenanceCallbackFence(
        commandUuid = "4f2b8a10-6d3c-4e91-9a72-8b5c1d0e3f64",
        profileId = "profile-123",
        monitorGeneration = 7L,
        origin = "https://chatgpt.com",
        conversationId = "conversation-abc",
        documentIdentity = "document-token-xyz"
    )

    private fun authorizedState() = MaintenanceCallbackState(
        active = true,
        monitorGeneration = 7L,
        activeCommandUuid = "4f2b8a10-6d3c-4e91-9a72-8b5c1d0e3f64",
        profileId = "profile-123",
        pageOrigin = "https://chatgpt.com",
        webViewOrigin = "https://chatgpt.com",
        pageConversationId = "conversation-abc",
        webViewConversationId = "conversation-abc",
        documentIdentity = "document-token-xyz",
        ownerEnabled = true
    )
}
