package com.shouter.app

/** Runs an action with a caller-owned accessibility root and releases it exactly once. */
internal fun <N, R> withOwnedRoot(
    root: N,
    releaseNode: (N) -> Unit,
    action: (N) -> R
): R {
    var primaryFailure: Throwable? = null
    try {
        return action(root)
    } catch (failure: Throwable) {
        primaryFailure = failure
        throw failure
    } finally {
        try {
            releaseNode(root)
        } catch (cleanupFailure: Throwable) {
            if (primaryFailure == null) throw cleanupFailure
            if (primaryFailure !== cleanupFailure) primaryFailure.addSuppressed(cleanupFailure)
        }
    }
}
