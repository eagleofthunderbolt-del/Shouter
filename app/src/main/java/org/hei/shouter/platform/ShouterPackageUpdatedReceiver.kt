package org.hei.shouter.platform

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/** Clears the legacy payload-bearing notification immediately after an app update. */
class ShouterPackageUpdatedReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        if (intent?.action != Intent.ACTION_MY_PACKAGE_REPLACED) return
        OwnerNotificationDelivery(context).clearLegacyPayloadNotificationOnce()
    }
}
