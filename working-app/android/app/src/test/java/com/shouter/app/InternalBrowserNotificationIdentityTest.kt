package com.shouter.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class InternalBrowserNotificationIdentityTest {
    @Test
    fun sameCommandInDifferentProfilesUsesDifferentNotificationTags() {
        val first = internalBrowserNotificationIdentity("profile-a", "command-123")
        val second = internalBrowserNotificationIdentity("profile-b", "command-123")

        assertNotEquals(first.tag, second.tag)
        assertEquals(first.id, second.id)
    }

    @Test
    fun sameProfileAndCommandUsesStableNotificationIdentity() {
        val first = internalBrowserNotificationIdentity("profile-a", "command-123")
        val repeated = internalBrowserNotificationIdentity("profile-a", "command-123")

        assertEquals(first, repeated)
    }
}
