package org.hei.shouter.platform

import android.Manifest
import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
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
        val visibleText = extras.keySet().mapNotNull { key ->
            extras.get(key) as? CharSequence
        }.map { it.toString() } + listOfNotNull(notification.tickerText?.toString())
        assertEquals("Shouter event ready", extras.getCharSequence(android.app.Notification.EXTRA_TITLE))
        assertEquals("A Shouter event is ready for review.", extras.getCharSequence(android.app.Notification.EXTRA_TEXT))
        assertEquals("A Shouter event is ready for review.", extras.getCharSequence(android.app.Notification.EXTRA_BIG_TEXT))
        val allowedVisibleText = setOf(
            "Shouter event ready",
            "A Shouter event is ready for review."
        )
        assertTrue(visibleText.isNotEmpty())
        assertTrue(visibleText.all { it in allowedVisibleText })
    }
    @Test
    fun packageUpdateReceiverClearsLegacyPayloadOnceAndPreservesLaterGenericAlert() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            InstrumentationRegistry.getInstrumentation().uiAutomation
                .grantRuntimePermission(context.packageName, Manifest.permission.POST_NOTIFICATIONS)
        }
        assertTrue(manager.areNotificationsEnabled())

        val migrationPrefs = context.getSharedPreferences(
            OwnerNotificationDelivery.MIGRATION_PREFS,
            Context.MODE_PRIVATE
        )
        val previousMarker = runCatching {
            migrationPrefs.getBoolean(
                OwnerNotificationDelivery.KEY_LEGACY_PAYLOAD_NOTIFICATION_CLEARED,
                false
            )
        }.getOrDefault(false)

        try {
            migrationPrefs.edit()
                .putBoolean(OwnerNotificationDelivery.KEY_LEGACY_PAYLOAD_NOTIFICATION_CLEARED, false)
                .commit()
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
                manager.getNotificationChannel(OwnerNotificationDelivery.CHANNEL_ID) == null
            ) {
                manager.createNotificationChannel(
                    android.app.NotificationChannel(
                        OwnerNotificationDelivery.CHANNEL_ID,
                        "Shouter alerts",
                        NotificationManager.IMPORTANCE_DEFAULT
                    )
                )
            }
            val legacy = Notification.Builder(context, OwnerNotificationDelivery.CHANNEL_ID)
                .setSmallIcon(android.R.drawable.ic_dialog_info)
                .setContentTitle("Shouter needs your attention")
                .setContentText("LEGACY-PRIVATE-COMMAND-PAYLOAD")
                .setStyle(Notification.BigTextStyle().bigText("LEGACY-PRIVATE-COMMAND-PAYLOAD"))
                .setVisibility(Notification.VISIBILITY_PRIVATE)
                .build()
            manager.notify(OwnerNotificationDelivery.NOTIFICATION_ID, legacy)
            assertTrue(manager.activeNotifications.any { it.id == OwnerNotificationDelivery.NOTIFICATION_ID })

            val receiver = ShouterPackageUpdatedReceiver()
            receiver.onReceive(context, Intent("com.shouter.UNRELATED_ACTION"))
            assertTrue(manager.activeNotifications.any { it.id == OwnerNotificationDelivery.NOTIFICATION_ID })
            assertFalse(
                migrationPrefs.getBoolean(
                    OwnerNotificationDelivery.KEY_LEGACY_PAYLOAD_NOTIFICATION_CLEARED,
                    false
                )
            )

            receiver.onReceive(context, Intent(Intent.ACTION_MY_PACKAGE_REPLACED))
            assertTrue(manager.activeNotifications.none { it.id == OwnerNotificationDelivery.NOTIFICATION_ID })
            assertTrue(
                migrationPrefs.getBoolean(
                    OwnerNotificationDelivery.KEY_LEGACY_PAYLOAD_NOTIFICATION_CLEARED,
                    false
                )
            )

            val firstAdapter = OwnerNotificationDelivery(context)
            assertTrue(firstAdapter.clearLegacyPayloadNotificationOnce())
            assertTrue(manager.activeNotifications.none { it.id == OwnerNotificationDelivery.NOTIFICATION_ID })

            assertEquals(
                OwnerNotificationDeliveryResult.SubmittedToSystem,
                firstAdapter.deliver()
            )
            assertTrue(manager.activeNotifications.any { it.id == OwnerNotificationDelivery.NOTIFICATION_ID })

            val restartedAdapter = OwnerNotificationDelivery(context)
            assertTrue(restartedAdapter.clearLegacyPayloadNotificationOnce())
            assertTrue(manager.activeNotifications.any { it.id == OwnerNotificationDelivery.NOTIFICATION_ID })
        } finally {
            manager.cancel(OwnerNotificationDelivery.NOTIFICATION_ID)
            migrationPrefs.edit()
                .putBoolean(OwnerNotificationDelivery.KEY_LEGACY_PAYLOAD_NOTIFICATION_CLEARED, previousMarker)
                .commit()
        }
    }
 
    @Test
    fun migrationWithNoLegacyCardMarksCompleteWithoutPostingNotification() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val migrationPrefs = context.getSharedPreferences(
            OwnerNotificationDelivery.MIGRATION_PREFS,
            Context.MODE_PRIVATE
        )
        val previousMarker = runCatching {
            migrationPrefs.getBoolean(
                OwnerNotificationDelivery.KEY_LEGACY_PAYLOAD_NOTIFICATION_CLEARED,
                false
            )
        }.getOrDefault(false)

        try {
            manager.cancel(OwnerNotificationDelivery.NOTIFICATION_ID)
            migrationPrefs.edit()
                .putBoolean(OwnerNotificationDelivery.KEY_LEGACY_PAYLOAD_NOTIFICATION_CLEARED, false)
                .commit()

            ShouterPackageUpdatedReceiver().onReceive(
                context,
                Intent(Intent.ACTION_MY_PACKAGE_REPLACED)
            )

            assertTrue(
                migrationPrefs.getBoolean(
                    OwnerNotificationDelivery.KEY_LEGACY_PAYLOAD_NOTIFICATION_CLEARED,
                    false
                )
            )
            assertTrue(manager.activeNotifications.none { it.id == OwnerNotificationDelivery.NOTIFICATION_ID })
        } finally {
            manager.cancel(OwnerNotificationDelivery.NOTIFICATION_ID)
            migrationPrefs.edit()
                .putBoolean(OwnerNotificationDelivery.KEY_LEGACY_PAYLOAD_NOTIFICATION_CLEARED, previousMarker)
                .commit()
        }
    }

}
