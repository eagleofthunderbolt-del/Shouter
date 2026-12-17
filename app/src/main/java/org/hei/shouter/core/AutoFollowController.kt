package org.hei.shouter.core

/**
 * Auto Follow is controlled only by the explicit persisted Owner preference.
 * It deliberately does not infer intent from manual scrolling or viewport position.
 */
class AutoFollowController(initiallyFollowing: Boolean = true) {
    var isFollowing: Boolean = initiallyFollowing
        private set

    fun shouldFollowOutputUpdate(): Boolean = isFollowing

    fun onComposerInsertionCompleted() {
        // Composer insertion does not alter the Owner's Auto Follow preference.
    }
}
