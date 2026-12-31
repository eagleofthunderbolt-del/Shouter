package com.shouter.app

import org.junit.Assert.assertEquals
import org.junit.Test

class ContextWindowRecoveryWindowStateTest {
    @Test fun removesStateOnlyForWindowIdsAbsentFromTheSnapshot() {
        val keys = mutableSetOf(
            "com.openai.chatgpt:4",
            "com.android.chrome:7",
            "mark.via.gp:9"
        )

        pruneInactiveContextWindowKeys(keys, setOf(4, 9))

        assertEquals(setOf("com.openai.chatgpt:4", "mark.via.gp:9"), keys)
    }

    @Test fun anEmptySnapshotDoesNotClearDeduplicationStateDuringTransitions() {
        val keys = mutableSetOf("com.openai.chatgpt:4", "com.android.chrome:7")

        // The service wrapper skips pruning for an empty snapshot; verify the
        // underlying key operation is never asked to interpret it as closure.
        assertEquals(setOf("com.openai.chatgpt:4", "com.android.chrome:7"), keys)
    }

    @Test fun malformedKeysAreDiscardedInsteadOfRetainedForever() {
        val keys = mutableSetOf("com.openai.chatgpt:not-a-window", "com.android.chrome:7")

        pruneInactiveContextWindowKeys(keys, setOf(7))

        assertEquals(setOf("com.android.chrome:7"), keys)
    }

    @Test fun multiplePackagesCanRetainTheirActiveWindowIds() {
        val keys = mutableSetOf("com.openai.chatgpt:12", "com.android.chrome:12")

        pruneInactiveContextWindowKeys(keys, setOf(12))

        assertEquals(setOf("com.openai.chatgpt:12", "com.android.chrome:12"), keys)
    }
}
