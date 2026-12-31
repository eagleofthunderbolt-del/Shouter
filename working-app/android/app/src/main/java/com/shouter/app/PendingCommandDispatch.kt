package com.shouter.app

/**
 * Runs the existing pending-command list traversal through an injectable callback.
 *
 * The caller remains responsible for removing the pending list from its map.
 * A normally returning callback allows iteration to continue; an exception
 * propagates unchanged and stops the traversal, matching Kotlin's forEach.
 */
internal inline fun <T> dispatchPendingCommandsInOrder(
    pending: List<T>,
    dispatch: (T) -> Unit
) {
    pending.forEach(dispatch)
}
