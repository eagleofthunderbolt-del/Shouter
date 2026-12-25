package com.shouter.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MaintenanceCallbackFenceTest {
    @Test
    fun stopThenRestartInvalidatesOldWorkerGeneration() {
        val fence = expectedFence()
        val restarted = authorizedState().copy(monitorGeneration = fence.monitorGeneration + 1)

        assertFalse(maintenanceCallbackIsAuthorized(fence, restarted))
        assertFalse(maintenanceCallbackIsAuthorized(
            fence,
            authorizedState().copy(monitorInstanceId = "replacement-monitor-instance")
        ))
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
        assertFalse(maintenanceCallbackIsAuthorized(fence, authorizedState().copy(
            activeCommandUuid = "different-command"
        )))
        assertFalse(maintenanceCallbackIsAuthorized(fence, authorizedState().copy(
            profileId = "different-profile"
        )))
    }

    @Test
    fun ownerToggleRevocationInvalidatesCallback() {
        val fence = expectedFence()

        assertFalse(maintenanceCallbackIsAuthorized(fence, authorizedState().copy(ownerEnabled = false)))
        // Turning the switch off and back on must not revive an older worker.
        assertFalse(maintenanceCallbackIsAuthorized(
            fence,
            authorizedState().copy(ownerAuthorizationGeneration = fence.ownerAuthorizationGeneration + 1L)
        ))
    }

    @Test
    fun revokedFenceDoesNotInvokeProductionSideEffect() {
        val fence = expectedFence()
        val revoked = authorizedState().copy(
            ownerEnabled = false,
            ownerAuthorizationGeneration = fence.ownerAuthorizationGeneration + 1L
        )
        var sideEffectCalls = 0

        val allowed = runMaintenanceSideEffectIfAuthorized(fence, revoked) {
            sideEffectCalls += 1
        }

        assertFalse(allowed)
        assertEquals(0, sideEffectCalls)
    }

    @Test
    fun authorizedFenceInvokesProductionSideEffectExactlyOnce() {
        val fence = expectedFence()
        var sideEffectCalls = 0

        val allowed = runMaintenanceSideEffectIfAuthorized(fence, authorizedState()) {
            sideEffectCalls += 1
        }

        assertTrue(allowed)
        assertEquals(1, sideEffectCalls)
    }

    @Test
    fun revocationBetweenResultSubmissionAndInstallerCheckBlocksInstaller() {
        val fence = expectedFence()
        val beforeResultSubmission = authorizedState()
        val afterResultSubmissionButBeforeInstaller = authorizedState().copy(
            ownerEnabled = false,
            ownerAuthorizationGeneration = fence.ownerAuthorizationGeneration + 1L
        )
        var installerCalls = 0

        assertTrue(runMaintenanceSideEffectIfAuthorized(fence, beforeResultSubmission) {
            // Represents the already-authorized result submission.
        })
        val installerAllowed = runMaintenanceSideEffectIfAuthorized(
            fence,
            afterResultSubmissionButBeforeInstaller
        ) {
            installerCalls += 1
        }

        assertFalse(installerAllowed)
        assertEquals(0, installerCalls)
    }

    private fun expectedFence() = MaintenanceCallbackFence(
        commandUuid = "4f2b8a10-6d3c-4e91-9a72-8b5c1d0e3f64",
        profileId = "profile-123",
        monitorGeneration = 7L,
        monitorInstanceId = "monitor-instance-1",
        origin = "https://chatgpt.com",
        conversationId = "conversation-abc",
        documentIdentity = "document-token-xyz",
        ownerAuthorizationGeneration = 11L
    )

    private fun authorizedState() = MaintenanceCallbackState(
        active = true,
        monitorGeneration = 7L,
        monitorInstanceId = "monitor-instance-1",
        activeCommandUuid = "4f2b8a10-6d3c-4e91-9a72-8b5c1d0e3f64",
        profileId = "profile-123",
        pageOrigin = "https://chatgpt.com",
        webViewOrigin = "https://chatgpt.com",
        pageConversationId = "conversation-abc",
        webViewConversationId = "conversation-abc",
        documentIdentity = "document-token-xyz",
        ownerEnabled = true,
        ownerAuthorizationGeneration = 11L
    )
}
