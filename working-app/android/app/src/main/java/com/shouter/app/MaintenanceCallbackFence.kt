package com.shouter.app

internal data class MaintenanceCallbackFence(
    val commandUuid: String,
    val profileId: String,
    val monitorGeneration: Long,
    val monitorInstanceId: String,
    val origin: String,
    val conversationId: String,
    val documentIdentity: String,
    val ownerAuthorizationGeneration: Long
)

internal data class MaintenanceCallbackState(
    val active: Boolean,
    val monitorGeneration: Long,
    val monitorInstanceId: String,
    val activeCommandUuid: String,
    val profileId: String,
    val pageOrigin: String,
    val webViewOrigin: String,
    val pageConversationId: String,
    val webViewConversationId: String,
    val documentIdentity: String,
    val ownerEnabled: Boolean,
    val ownerAuthorizationGeneration: Long
)

internal fun maintenanceCallbackIsAuthorized(
    fence: MaintenanceCallbackFence,
    state: MaintenanceCallbackState
): Boolean =
    state.active &&
        state.monitorGeneration == fence.monitorGeneration &&
        state.monitorInstanceId == fence.monitorInstanceId &&
        state.activeCommandUuid == fence.commandUuid &&
        state.profileId == fence.profileId &&
        fence.origin.isNotBlank() &&
        state.pageOrigin == fence.origin &&
        state.webViewOrigin == fence.origin &&
        state.pageConversationId == fence.conversationId &&
        state.webViewConversationId == fence.conversationId &&
        fence.documentIdentity.isNotBlank() &&
        state.documentIdentity == fence.documentIdentity &&
        state.ownerEnabled &&
        state.ownerAuthorizationGeneration == fence.ownerAuthorizationGeneration

/** Production side-effect gate; a rejected fence must never invoke the action. */
internal fun runMaintenanceSideEffectIfAuthorized(
    fence: MaintenanceCallbackFence,
    state: MaintenanceCallbackState,
    sideEffect: () -> Unit
): Boolean {
    if (!maintenanceCallbackIsAuthorized(fence, state)) return false
    sideEffect()
    return true
}
