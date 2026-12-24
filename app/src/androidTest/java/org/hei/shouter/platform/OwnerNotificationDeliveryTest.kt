package org.hei.shouter.platform

import android.Manifest
import android.app.NotificationManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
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
    fun submittedNotificationDoesNotExposeConversationPayload() {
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
        val renderedText = extras.keySet().mapNotNull { key ->
            extras.get(key) as? CharSequence
        }.joinToString(" ") + " " + notification.tickerText.orEmpty()
        assertEquals("Shouter event ready", extras.getCharSequence(android.app.Notification.EXTRA_TITLE))
        assertEquals("A Shouter event is ready for review.", extras.getCharSequence(android.app.Notification.EXTRA_TEXT))
        assertEquals("A Shouter event is ready for review.", extras.getCharSequence(android.app.Notification.EXTRA_BIG_TEXT))
        val allowedVisibleText = setOf(
            "Shouter event ready",
            "A Shouter event is ready for review."
        )
        assertTrue(
            renderedText.split(Regex("\\s{2,}")).filter { it.isNotBlank() }
                .all { visible -> allowedVisibleText.any { visible.contains(it) } }
        )
    }
}
