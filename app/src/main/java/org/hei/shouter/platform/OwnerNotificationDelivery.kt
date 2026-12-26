package org.hei.shouter.platform

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build

sealed class OwnerNotificationDeliveryResult {
    data object SubmittedToSystem : OwnerNotificationDeliveryResult()
    data object PermissionNotGranted : OwnerNotificationDeliveryResult()
    data object NotificationsDisabled : OwnerNotificationDeliveryResult()
    data class Failed(val reason: String) : OwnerNotificationDeliveryResult()
}

/** Delivers a generic Owner alert without exposing conversation or command payloads. */
class OwnerNotificationDelivery(context: Context) {
    private val appContext = context.applicationContext
    private val manager = appContext.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

    fun deliver(): OwnerNotificationDeliveryResult {
        return try {
            if (!clearLegacyPayloadNotificationOnce()) {
                return OwnerNotificationDeliveryResult.Failed(
                    "Could not clear the legacy payload-bearing notification."
                )
            }
            ensureChannel()
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                appContext.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
            ) {
                OwnerNotificationDeliveryResult.PermissionNotGranted
            } else if (!manager.areNotificationsEnabled()) {
                OwnerNotificationDeliveryResult.NotificationsDisabled
            } else {
                val notification = Notification.Builder(appContext, CHANNEL_ID)
                    .setSmallIcon(android.R.drawable.ic_dialog_info)
                    .setContentTitle("Shouter event ready")
                    .setContentText("A Shouter event is ready for review.")
                    .setStyle(Notification.BigTextStyle().bigText("A Shouter event is ready for review."))
                    .setCategory(Notification.CATEGORY_STATUS)
                    .setVisibility(Notification.VISIBILITY_PRIVATE)
                    .setAutoCancel(true)
                    .build()
                manager.notify(NOTIFICATION_ID, notification)
                OwnerNotificationDeliveryResult.SubmittedToSystem
            }
        } catch (_: SecurityException) {
            OwnerNotificationDeliveryResult.PermissionNotGranted
        } catch (failure: RuntimeException) {
            OwnerNotificationDeliveryResult.Failed(failure.message ?: failure.javaClass.simpleName)
        }
    }

    /**
     * Removes the pre-generic, payload-bearing notification once after upgrade.
     * The old and current adapters share the untagged notification ID; the
     * durable marker prevents later service restarts from cancelling new alerts.
     */
    fun clearLegacyPayloadNotificationOnce(): Boolean = synchronized(MIGRATION_LOCK) {
        val prefs = appContext.getSharedPreferences(MIGRATION_PREFS, Context.MODE_PRIVATE)
        runLegacyPayloadNotificationMigration(
            isMarked = { prefs.getBoolean(KEY_LEGACY_PAYLOAD_NOTIFICATION_CLEARED, false) },
            cancelLegacy = { manager.cancel(NOTIFICATION_ID) },
            persistMarker = {
                prefs.edit()
                    .putBoolean(KEY_LEGACY_PAYLOAD_NOTIFICATION_CLEARED, true)
                    .commit()
            }
        )
    }

    private fun ensureChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && manager.getNotificationChannel(CHANNEL_ID) == null) {
            manager.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, "Shouter alerts", NotificationManager.IMPORTANCE_DEFAULT).apply {
                    description = "Private alerts that a Shouter event needs your attention."
                    lockscreenVisibility = Notification.VISIBILITY_PRIVATE
                }
            )
        }
    }

    companion object {
        const val CHANNEL_ID = "shouter_owner_alerts"
        const val NOTIFICATION_ID = 4101
        internal const val MIGRATION_PREFS = "shouter_notification_migrations"
        internal const val KEY_LEGACY_PAYLOAD_NOTIFICATION_CLEARED = "legacy_payload_notification_cleared_v1"
        private val MIGRATION_LOCK = Any()
    }
}


/** Testable production ordering for the one-time legacy notification migration. */
internal fun runLegacyPayloadNotificationMigration(
    isMarked: () -> Boolean,
    cancelLegacy: () -> Unit,
    persistMarker: () -> Boolean
): Boolean {
    val alreadyCleared = runCatching { isMarked() }.getOrDefault(false)
    if (alreadyCleared) return true

    return try {
        cancelLegacy()
        persistMarker()
    } catch (_: RuntimeException) {
        false
    }
}
