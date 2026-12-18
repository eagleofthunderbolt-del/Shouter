package org.hei.shouter.platform

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import org.hei.shouter.core.NotificationOutcome
import org.hei.shouter.core.ShouterNotificationPort

/** Posts owner-visible notifications without retaining the supplied payload. */
internal class AndroidShouterNotificationPort(context: Context) : ShouterNotificationPort {
    private val appContext = context.applicationContext

    override fun post(payload: String): NotificationOutcome {
        return try {
            if (Build.VERSION.SDK_INT >= 33 &&
                appContext.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
            ) return NotificationOutcome.DENIED

            val manager = appContext.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
                ?: return NotificationOutcome.FAILED
            if (!manager.areNotificationsEnabled()) return NotificationOutcome.DENIED

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                manager.createNotificationChannel(
                    NotificationChannel(CHANNEL_ID, CHANNEL_NAME, NotificationManager.IMPORTANCE_DEFAULT).apply {
                        description = "Shouter command notifications"
                    }
                )
            }

            val safePayload = payload.take(MAX_NOTIFICATION_CHARACTERS)
            val notification = Notification.Builder(appContext, CHANNEL_ID)
                .setSmallIcon(android.R.drawable.ic_dialog_info)
                .setContentTitle("Shouter")
                .setContentText(safePayload)
                .setStyle(Notification.BigTextStyle().bigText(safePayload))
                .setAutoCancel(true)
                .build()
            manager.notify(NOTIFICATION_ID, notification)
            NotificationOutcome.POSTED
        } catch (_: SecurityException) {
            NotificationOutcome.DENIED
        } catch (_: RuntimeException) {
            NotificationOutcome.FAILED
        }
    }

    private companion object {
        const val CHANNEL_ID = "shouter_commands"
        const val CHANNEL_NAME = "Shouter commands"
        const val NOTIFICATION_ID = 7301
        const val MAX_NOTIFICATION_CHARACTERS = 2000
    }
}
