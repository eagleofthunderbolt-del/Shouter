package com.shouter.app

/**
 * Tracks one delayed callback and its generation. Replacing or cancelling a
 * callback removes it from its View queue and invalidates any already-running
 * stale callback before it can perform work.
 *
 * All operations are expected to run on the owning View's UI thread.
 */
internal class CancellableCallbackSlot {
    private var generation = 0
    private var pending: Runnable? = null

    fun replacePending(removeCallback: (Runnable) -> Unit): Int {
        generation += 1
        pending?.let(removeCallback)
        pending = null
        return generation
    }

    fun track(token: Int, callback: Runnable) {
        if (token == generation) pending = callback
    }

    fun isCurrent(token: Int, callback: Runnable): Boolean =
        token == generation && pending === callback

    fun clear(callback: Runnable) {
        if (pending === callback) pending = null
    }

    fun cancel(removeCallback: (Runnable) -> Unit) {
        generation += 1
        pending?.let(removeCallback)
        pending = null
    }
}
