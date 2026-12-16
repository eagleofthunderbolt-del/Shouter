package org.hei.shouter.core

/**
 * Viewport-follow state shared by host adapters.
 *
 * Output updates follow only while enabled. A user scroll away from the bottom
 * immediately yields control; reaching the bottom explicitly resumes following.
 * This controller never requests focus or changes composer contents.
 */
class AutoFollowController(initiallyFollowing: Boolean = true) {
    var isFollowing: Boolean = initiallyFollowing
        private set

    fun onUserViewportChanged(isAtBottom: Boolean) {
        isFollowing = isAtBottom
    }

    fun shouldFollowOutputUpdate(): Boolean = isFollowing

    fun onComposerInsertionCompleted() {
        // Composer focus/insertion must not change transcript-follow state.
    }
}
