package com.shouter.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class InternalBrowserNotificationIdentityTest {
    @Test
    fun distinctCommandsWithCollidingStringHashesRemainDistinctInOneProfile() {
        val firstCommand = "00000000-0000-4000-8000-e8811895eef2"
        val secondCommand = "00000000-0000-4000-8000-684d9f087182"

        assertEquals(firstCommand.hashCode(), secondCommand.hashCode())

        val first = internalBrowserNotificationIdentity("profile-a", firstCommand)
        val second = internalBrowserNotificationIdentity("profile-a", secondCommand)

        assertNotEquals(first, second)
        assertNotEquals(first.tag, second.tag)
        assertEquals(0, first.id)
        assertEquals(0, second.id)
    }

    @Test
    fun sameCommandInDifferentProfilesUsesDifferentNotificationTags() {
        val first = internalBrowserNotificationIdentity("profile-a", "command-123")
        val second = internalBrowserNotificationIdentity("profile-b", "command-123")

        assertNotEquals(first.tag, second.tag)
        assertEquals(first.id, second.id)
        assertEquals(0, first.id)
    }

    @Test
    fun sameProfileAndCommandUsesStableNotificationIdentity() {
        val first = internalBrowserNotificationIdentity("profile-a", "command-123")
        val repeated = internalBrowserNotificationIdentity("profile-a", "command-123")

        assertEquals(first, repeated)
    }

    @Test
    fun profileAndCommandUuidCaseVariantsUseTheSameIdentity() {
        val lowercase = internalBrowserNotificationIdentity(
            "aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa",
            "bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb"
        )
        val uppercase = internalBrowserNotificationIdentity(
            "AAAAAAAA-AAAA-4AAA-8AAA-AAAAAAAAAAAA",
            "BBBBBBBB-BBBB-4BBB-8BBB-BBBBBBBBBBBB"
        )

        assertEquals(lowercase, uppercase)
    }

    @Test
    fun notificationBodyIsGenericAndContainsNoCommandPayload() {
        val distinctivePayload = "private-command-payload-7f4c91"
        val body = internalBrowserNotificationBody()

        assertEquals("A Shouter event is ready for review.", body)
        assertNotEquals(distinctivePayload, body)
    }
}
