package com.shouter.app

/**
 * Releases every owned candidate unless ownership is explicitly transferred
 * to the caller. Cleanup runs even when traversal or selection throws.
 */
internal fun <T, R> withOwnedAccessibilityCandidates(
    ownedCandidates: MutableCollection<T>,
    release: (T) -> Unit,
    action: ((T) -> Unit) -> R
): R {
    var transferred: T? = null
    try {
        return action { transferred = it }
    } finally {
        ownedCandidates.forEach { candidate ->
            if (candidate !== transferred) {
                try { release(candidate) } catch (_: RuntimeException) { }
            }
        }
        ownedCandidates.clear()
    }
}
