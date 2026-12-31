package com.shouter.app

/**
 * Owns the delayed renderer callbacks associated with one browser panel.
 *
 * View.postDelayed retains its Runnable until execution or explicit removal.
 * Keeping one callback per role and removing it when its lifecycle ends avoids
 * retaining an Activity, Panel and WebView graph after a panel is closed,
 * discarded, removed, or its Activity is destroyed.
 *
 * The injected scheduler keeps lifecycle semantics testable without Android UI
 * objects. Callers remain responsible for their existing token/identity checks.
 */
internal class RendererCallbackRegistry(
    private val postDelayed: (Runnable, Long) -> Unit,
    private val removeCallbacks: (Runnable) -> Unit
) {
    private var recoveryCallback: Runnable? = null
    private var stabilityCallback: Runnable? = null

    fun postRecovery(delayMs: Long, action: () -> Unit) {
        cancelRecovery()
        lateinit var callback: Runnable
        callback = Runnable {
            if (recoveryCallback !== callback) return@Runnable
            recoveryCallback = null
            action()
        }
        recoveryCallback = callback
        postDelayed(callback, delayMs)
    }

    fun postStability(delayMs: Long, action: () -> Unit) {
        cancelStability()
        lateinit var callback: Runnable
        callback = Runnable {
            if (stabilityCallback !== callback) return@Runnable
            stabilityCallback = null
            action()
        }
        stabilityCallback = callback
        postDelayed(callback, delayMs)
    }

    fun cancelRecovery() {
        recoveryCallback?.let(removeCallbacks)
        recoveryCallback = null
    }

    fun cancelStability() {
        stabilityCallback?.let(removeCallbacks)
        stabilityCallback = null
    }

    fun cancelAll() {
        cancelRecovery()
        cancelStability()
    }
}
