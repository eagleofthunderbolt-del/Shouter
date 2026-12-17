package org.hei.shouter.platform

import android.content.Context

/** Persistent master/Auto Follow preferences with one-time fail-closed legacy migration. */
class ShouterRuntimePreferences(context: Context) {
    private val app = context.applicationContext
    private val prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    @Synchronized fun masterEnabled(): Boolean = prefs.getBoolean(KEY_MASTER, false)
    @Synchronized fun autoFollowEnabled(): Boolean = prefs.getBoolean(KEY_AUTO_FOLLOW, false)

    @Synchronized fun setMasterEnabled(enabled: Boolean) {
        check(prefs.edit().putBoolean(KEY_MASTER, enabled).commit()) { "Could not persist Shouter master state" }
    }

    @Synchronized fun setAutoFollowEnabled(enabled: Boolean) {
        check(prefs.edit().putBoolean(KEY_AUTO_FOLLOW, enabled).commit()) { "Could not persist Auto Follow preference" }
    }

    @Synchronized fun migrateLegacyStateIfNeeded() {
        if (prefs.contains(KEY_MASTER)) return
        val legacy = app.getSharedPreferences(LEGACY_PREFS, Context.MODE_PRIVATE)
        val migratedMaster = if (!legacy.contains(LEGACY_PAUSED)) {
            false // absent legacy state fails closed
        } else {
            !legacy.getBoolean(LEGACY_PAUSED, true) // active/resumed -> ON; paused -> OFF
        }
        check(prefs.edit()
            .putBoolean(KEY_MASTER, migratedMaster)
            .putBoolean(KEY_AUTO_FOLLOW, false)
            .putBoolean(KEY_MIGRATION_DONE, true)
            .commit()) { "Could not persist migrated Shouter state" }
        check(prefs.getBoolean(KEY_MASTER, !migratedMaster) == migratedMaster) {
            "Shouter migration read-back verification failed"
        }
    }

    companion object {
        private const val PREFS = "shouter_runtime"
        private const val KEY_MASTER = "master_enabled"
        private const val KEY_AUTO_FOLLOW = "auto_follow_enabled"
        private const val KEY_MIGRATION_DONE = "legacy_migration_done"
        private const val LEGACY_PREFS = "shouter_owner_control"
        private const val LEGACY_PAUSED = "owner_pause_active"
    }
}
