package com.shouter.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper

/**
 * Raises Shouter's process importance while its monitoring feature is enabled.
 *
 * The browser WebViews and their command monitors remain owned by the existing
 * BrowserWorkspaceActivity. This service deliberately does not create, move, or
 * retain WebViews; it only keeps the app process in foreground-service priority
 * while Android has the workspace task in the background.
 */
class ShouterKeepAliveService : Service() {
    private val handler = Handler(Looper.getMainLooper())

    private val enabledCheck = object : Runnable {
        override fun run() {
            if (!isMonitoringEnabled()) {
                stopForegroundCompat()
                stopSelf()
                return
            }
            handler.postDelayed(this, ENABLED_CHECK_INTERVAL_MS)
        }
    }

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
        startForeground(NOTIFICATION_ID, buildNotification())
        ShouterDiagnostics.record(
            this,
            "FOREGROUND_SERVICE",
            "Keep-alive foreground service started"
        )
        handler.removeCallbacks(enabledCheck)
        handler.postDelayed(enabledCheck, ENABLED_CHECK_INTERVAL_MS)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (!isMonitoringEnabled()) {
            stopForegroundCompat()
            stopSelf(startId)
            return START_NOT_STICKY
        }
        // Repost if Android recreated the service after process reclamation.
        startForeground(NOTIFICATION_ID, buildNotification())
        return START_STICKY
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        // Leaving Shouter or swiping its task away must not disable monitoring.
        super.onTaskRemoved(rootIntent)
    }

    override fun onDestroy() {
        handler.removeCallbacks(enabledCheck)
        ShouterDiagnostics.record(
            this,
            "FOREGROUND_SERVICE",
            "Keep-alive foreground service stopped"
        )
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun isMonitoringEnabled(): Boolean {
        val prefs = getSharedPreferences(ShouterState.PREFS, MODE_PRIVATE)
        if (!prefs.getBoolean(ShouterState.SHOUTER_ENABLED, true)) return false
        return AppPluginRegistry.isInternalMonitoringEnabled(this) ||
            AppPluginRegistry.hasEnabledExternalPlugins(this)
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(
            NotificationChannel(
                CHANNEL_ID,
                "Shouter background monitoring",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Keeps Shouter's monitoring process active"
                setShowBadge(false)
            }
        )
    }

    private fun buildNotification(): Notification {
        val openApp = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java).addFlags(
                Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            ),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Notification.Builder(this, CHANNEL_ID)
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(this)
        }
        return builder
            .setSmallIcon(android.R.drawable.ic_lock_idle_lock)
            .setContentTitle("Shouter background service active")
            .setContentText("Keeping Shouter available while monitoring is enabled")
            .setContentIntent(openApp)
            .setCategory(Notification.CATEGORY_SERVICE)
            .setOngoing(true)
            .setShowWhen(false)
            .build()
    }

    private fun stopForegroundCompat() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            stopForeground(STOP_FOREGROUND_REMOVE)
        } else {
            @Suppress("DEPRECATION")
            stopForeground(true)
        }
    }

    companion object {
        private const val CHANNEL_ID = "shouter_background_monitoring"
        private const val NOTIFICATION_ID = 5101
        private const val ENABLED_CHECK_INTERVAL_MS = 2_000L

        /** Call from a visible Shouter Activity when its monitoring state changes. */
        fun sync(context: Context) {
            val appContext = context.applicationContext
            val enabled = appContext.getSharedPreferences(
                ShouterState.PREFS,
                Context.MODE_PRIVATE
            ).getBoolean(ShouterState.SHOUTER_ENABLED, true) &&
                (AppPluginRegistry.isInternalMonitoringEnabled(appContext) ||
                    AppPluginRegistry.hasEnabledExternalPlugins(appContext))

            val serviceIntent = Intent(appContext, ShouterKeepAliveService::class.java)
            if (enabled) {
                try {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                        appContext.startForegroundService(serviceIntent)
                    } else {
                        appContext.startService(serviceIntent)
                    }
                } catch (error: RuntimeException) {
                    ShouterDiagnostics.record(
                        appContext,
                        "FOREGROUND_SERVICE_START_FAILED",
                        error.javaClass.simpleName + ": " + (error.message ?: "unknown")
                    )
                }
            } else {
                appContext.stopService(serviceIntent)
            }
        }
    }
}
