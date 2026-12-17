package org.hei.shouter.platform

import android.Manifest
import android.app.Notification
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
        val result = OwnerNotificationDelivery(context).deliver("Integration test notification payload")

        val channel = manager.getNotificationChannel(OwnerNotificationDelivery.CHANNEL_ID)
        assertNotNull(channel)
        assertEquals(Notification.VISIBILITY_PRIVATE, channel!!.lockscreenVisibility)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            assertEquals(OwnerNotificationDeliveryResult.PermissionNotGranted, result)
        } else if (!manager.areNotificationsEnabled()) {
            assertEquals(OwnerNotificationDeliveryResult.NotificationsDisabled, result)
        } else {
            assertEquals(OwnerNotificationDeliveryResult.SubmittedToSystem, result)
        }
    }

    @Test
    fun notificationChannelHasDefaultImportance() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        OwnerNotificationDelivery(context).deliver("Integration test notification payload")
        val channel = manager.getNotificationChannel(OwnerNotificationDelivery.CHANNEL_ID)
        assertNotNull(channel)
        assertEquals(NotificationManager.IMPORTANCE_DEFAULT, channel!!.importance)
        assertTrue(channel.name.toString().isNotBlank())
    }
}
