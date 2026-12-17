package org.hei.shouter.platform

import android.Manifest
import android.app.NotificationManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class OwnerNotificationDeliveryTest {
    @Test
    fun createsPrivateChannelAndReportsActualPermissionGate() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val result = OwnerNotificationDelivery(context).deliver()

        val channel = manager.getNotificationChannel(OwnerNotificationDelivery.CHANNEL_ID)
        assertNotNull(channel)
        assertEquals(NotificationManager.IMPORTANCE_DEFAULT, channel!!.importance)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            assertEquals(OwnerNotificationDeliveryResult.PermissionNotGranted, result)
        } else if (!manager.areNotificationsEnabled()) {
            assertEquals(OwnerNotificationDeliveryResult.NotificationsDisabled, result)
        } else {
            assertEquals(OwnerNotificationDeliveryResult.SubmittedToSystem, result)
        }
    }

    @Test
    fun submittedNotificationContainsOnlyGenericTextAndNoPayloadFields() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            InstrumentationRegistry.getInstrumentation().uiAutomation
                .grantRuntimePermission(context.packageName, Manifest.permission.POST_NOTIFICATIONS)
        }
        assertTrue(manager.areNotificationsEnabled())
        val result = OwnerNotificationDelivery(context).deliver()
        assertEquals(OwnerNotificationDeliveryResult.SubmittedToSystem, result)

        val notification = manager.activeNotifications
            .firstOrNull { it.id == OwnerNotificationDelivery.NOTIFICATION_ID }?.notification
        assertNotNull(notification)
        val extras = notification!!.extras
        val renderedText = listOf(
            extras.getCharSequence(android.app.Notification.EXTRA_TITLE),
            extras.getCharSequence(android.app.Notification.EXTRA_TEXT),
            extras.getCharSequence(android.app.Notification.EXTRA_BIG_TEXT)
        ).joinToString(" ")
        assertEquals("Shouter needs your attention", extras.getCharSequence(android.app.Notification.EXTRA_TITLE))
        assertEquals(OwnerNotificationDelivery.GENERIC_NOTIFICATION_TEXT,
            extras.getCharSequence(android.app.Notification.EXTRA_TEXT))
        assertEquals(null, extras.getCharSequence(android.app.Notification.EXTRA_BIG_TEXT))
        assertFalse(renderedText.contains("Integration test notification payload"))
        assertTrue(renderedText.contains(OwnerNotificationDelivery.GENERIC_NOTIFICATION_TEXT))
    }
}
