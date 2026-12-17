package org.hei.shouter.platform

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build

/** Result of attempting to deliver an Owner-facing system notification. */
sealed class OwnerNotificationDeliveryResult {
    data object SubmittedToSystem : OwnerNotificationDeliveryResult()
    data object PermissionNotGranted : OwnerNotificationDeliveryResult()
    data object NotificationsDisabled : OwnerNotificationDeliveryResult()
    data class Failed(val reason: String) : OwnerNotificationDeliveryResult()
}

/**
 * Delivers privacy-preserving local notifications.
 *
 * It deliberately does not request runtime permission. The Owner remains in control
 * of granting POST_NOTIFICATIONS through Android settings or the app's own UX.
 */
class OwnerNotificationDelivery(context: Context) {
    private val appContext = context.applicationContext
    private val manager = appContext.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

    fun deliver(): OwnerNotificationDeliveryResult {
        return try {
            ensureChannel()
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                appContext.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) !=
                PackageManager.PERMISSION_GRANTED
            ) {
                return OwnerNotificationDeliveryResult.PermissionNotGranted
            }
            if (!manager.areNotificationsEnabled()) {
                return OwnerNotificationDeliveryResult.NotificationsDisabled
            }

            val notification = Notification.Builder(appContext, CHANNEL_ID)
                .setSmallIcon(android.R.drawable.ic_dialog_info)
                .setContentTitle("Shouter needs your attention")
                .setContentText("A Shouter event is ready for review.")
                .setCategory(Notification.CATEGORY_STATUS)
                .setVisibility(Notification.VISIBILITY_PRIVATE)
                .setAutoCancel(true)
                .build()

            manager.notify(NOTIFICATION_ID, notification)
            OwnerNotificationDeliveryResult.SubmittedToSystem
        } catch (security: SecurityException) {
            OwnerNotificationDeliveryResult.PermissionNotGranted
        } catch (failure: RuntimeException) {
            OwnerNotificationDeliveryResult.Failed(
                failure.message ?: failure.javaClass.simpleName
            )
        }
    }

    private fun ensureChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
            manager.getNotificationChannel(CHANNEL_ID) == null
        ) {
            manager.createNotificationChannel(
                NotificationChannel(
                    CHANNEL_ID,
                    "Shouter alerts",
                    NotificationManager.IMPORTANCE_DEFAULT
                ).apply {
                    description = "Private alerts that a Shouter event needs your attention."
                    lockscreenVisibility = Notification.VISIBILITY_PRIVATE
                }
            )
        }
    }

    companion object {
        const val CHANNEL_ID = "shouter_owner_alerts"
        private const val NOTIFICATION_ID = 4101
    }
}
