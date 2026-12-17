package org.hei.shouter.platform

import android.content.Context

/** Persistent master/Auto Follow preferences with one-time fail-closed legacy migration. */
class ShouterRuntimePreferences(context: Context) {
    private val app = context.applicationContext
    private val prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    @Synchronized fun masterEnabled(): Boolean =
        runCatching { prefs.getBoolean(KEY_MASTER, false) }.getOrDefault(false)

    @Synchronized fun autoFollowConfigured(): Boolean =
        prefs.contains(KEY_AUTO_FOLLOW) && runCatching {
            prefs.getBoolean(KEY_AUTO_FOLLOW, false)
        }.isSuccess

    @Synchronized fun autoFollowEnabled(): Boolean =
        runCatching { prefs.getBoolean(KEY_AUTO_FOLLOW, false) }.getOrDefault(false)

    @Synchronized fun accessibilityDisclosureAccepted(): Boolean =
        runCatching { prefs.getBoolean(KEY_ACCESSIBILITY_DISCLOSURE_ACCEPTED, false) }.getOrDefault(false)

    @Synchronized fun setAccessibilityDisclosureAccepted(accepted: Boolean) {
        check(prefs.edit().putBoolean(KEY_ACCESSIBILITY_DISCLOSURE_ACCEPTED, accepted).commit()) {
            "Could not persist accessibility disclosure consent"
        }
        if (!accepted) setMasterEnabled(false)
    }

    @Synchronized fun setMasterEnabled(enabled: Boolean) {
        check(prefs.edit().putBoolean(KEY_MASTER, enabled).commit()) { "Could not persist Shouter master state" }
    }

    /** Calling this method is the Owner's explicit fresh-install Auto Follow choice. */
    @Synchronized fun setAutoFollowEnabled(enabled: Boolean) {
        check(prefs.edit().putBoolean(KEY_AUTO_FOLLOW, enabled).commit()) { "Could not persist Auto Follow preference" }
    }

    @Synchronized fun migrateLegacyStateIfNeeded() {
        if (prefs.contains(KEY_MASTER)) return
        val legacy = app.getSharedPreferences(LEGACY_PREFS, Context.MODE_PRIVATE)
        // A corrupt or wrong-typed legacy value is not permission to activate the runtime.
        val migratedMaster = try {
            if (!legacy.contains(LEGACY_PAUSED)) false else !legacy.getBoolean(LEGACY_PAUSED, true)
        } catch (_: ClassCastException) {
            false
        }
        check(prefs.edit()
            .putBoolean(KEY_MASTER, migratedMaster)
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
        private const val KEY_ACCESSIBILITY_DISCLOSURE_ACCEPTED = "accessibility_disclosure_accepted"
        private const val KEY_MIGRATION_DONE = "legacy_migration_done"
        private const val LEGACY_PREFS = "shouter_owner_control"
        private const val LEGACY_PAUSED = "owner_pause_active"
    }
}
