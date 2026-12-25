package com.shouter.app

/**
 * Selects one owned accessibility root. A selected root is transferred to the
 * caller; every rejected probe is released here.
 */
internal fun <W, N> acquirePreferredOrFirstMatchingRoot(
    windows: List<W>,
    preferredWindowId: Int,
    packageName: String,
    windowIdOf: (W) -> Int,
    rootOf: (W) -> N?,
    packageNameOf: (N) -> String?,
    releaseNode: (N) -> Unit
): N? {
    val preferred = windows.firstOrNull { windowIdOf(it) == preferredWindowId }
    if (preferred != null) {
        val root = rootOf(preferred) ?: return null
        val matches = try {
            packageNameOf(root) == packageName
        } catch (failure: Throwable) {
            releasePreservingPrimary(root, releaseNode, failure)
            throw failure
        }
        if (matches) return root
        releasePreservingPrimary(root, releaseNode, null)
        return null
    }

    for (window in windows) {
        val root = rootOf(window) ?: continue
        val matches = try {
            packageNameOf(root) == packageName
        } catch (failure: Throwable) {
            releasePreservingPrimary(root, releaseNode, failure)
            throw failure
        }
        if (matches) return root
        releasePreservingPrimary(root, releaseNode, null)
    }
    return null
}

/** Runs an action with an owned root and releases it exactly once. */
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
        releasePreservingPrimary(root, releaseNode, primaryFailure)
    }
}

private fun <N> releasePreservingPrimary(
    node: N,
    releaseNode: (N) -> Unit,
    primaryFailure: Throwable?
) {
    try {
        releaseNode(node)
    } catch (cleanupFailure: Throwable) {
        if (primaryFailure == null) throw cleanupFailure
        if (primaryFailure !== cleanupFailure) primaryFailure.addSuppressed(cleanupFailure)
    }
}
