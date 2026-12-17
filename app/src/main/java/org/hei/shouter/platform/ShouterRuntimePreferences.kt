package org.hei.shouter.platform

import android.content.Context

/**
 * Durable Owner controls.
 *
 * Fresh installs are master-OFF and leave Auto Follow unconfigured until the
 * Owner makes an explicit choice. Every state-changing write is synchronous
 * and verified before the method reports success.
 */
class ShouterRuntimePreferences(context: Context) {
    private val app = context.applicationContext
    private val prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun masterEnabled(): Boolean =
        (readBoolean(KEY_MASTER) ?: false) && accessibilityDisclosureAccepted()

    fun autoFollowConfigured(): Boolean = readBoolean(KEY_AUTO_FOLLOW) != null

    fun autoFollowEnabled(): Boolean = readBoolean(KEY_AUTO_FOLLOW) ?: false

    fun accessibilityDisclosureAccepted(): Boolean =
        readBoolean(KEY_ACCESSIBILITY_DISCLOSURE_ACCEPTED) ?: false

    @Synchronized
    fun setAccessibilityDisclosureAccepted(accepted: Boolean) {
        writeAndVerify(KEY_ACCESSIBILITY_DISCLOSURE_ACCEPTED, accepted)
        if (!accepted) setMasterEnabled(false)
    }

    @Synchronized
    fun setMasterEnabled(enabled: Boolean) {
        require(!enabled || accessibilityDisclosureAccepted()) {
            "Accessibility disclosure must be accepted before enabling Shouter"
        }
        writeAndVerify(KEY_MASTER, enabled)
    }

    /** This call records the Owner's explicit Auto Follow choice. */
    @Synchronized
    fun setAutoFollowEnabled(enabled: Boolean) {
        writeAndVerify(KEY_AUTO_FOLLOW, enabled)
    }

    /**
     * Migrates the old pause preference exactly once. A failed or unverifiable
     * write leaves master effectively OFF and does not mark migration complete.
     */
    @Synchronized
    fun migrateLegacyStateIfNeeded(): MigrationResult {
        val existing = readBoolean(KEY_MASTER)
        if (existing != null) return MigrationResult.AlreadyMigrated(existing)

        val legacy = app.getSharedPreferences(LEGACY_PREFS, Context.MODE_PRIVATE)
        val legacyState = when {
            !legacy.contains(LEGACY_PAUSED) -> LegacyPauseState.ABSENT
            else -> try {
                if (legacy.getBoolean(LEGACY_PAUSED, true)) {
                    LegacyPauseState.PAUSED
                } else {
                    LegacyPauseState.ACTIVE
                }
            } catch (_: RuntimeException) {
                LegacyPauseState.CORRUPT
            }
        }
        val migrated = LegacyPauseMigration.masterEnabled(legacyState)

        return try {
            val committed = prefs.edit()
                .putBoolean(KEY_MASTER, migrated)
                .putBoolean(KEY_MIGRATION_DONE, true)
                .commit()
            if (!committed || readBoolean(KEY_MASTER) != migrated ||
                prefs.getBoolean(KEY_MIGRATION_DONE, false).not()
            ) {
                // Best-effort fail-closed repair. Migration remains incomplete.
                prefs.edit().putBoolean(KEY_MASTER, false).putBoolean(KEY_MIGRATION_DONE, false).commit()
                MigrationResult.Failed
            } else {
                MigrationResult.Migrated(migrated, legacyState)
            }
        } catch (_: RuntimeException) {
            runCatching { prefs.edit().putBoolean(KEY_MASTER, false).putBoolean(KEY_MIGRATION_DONE, false).commit() }
            MigrationResult.Failed
        }
    }

    private fun readBoolean(key: String): Boolean? = try {
        if (!prefs.contains(key)) null else prefs.getBoolean(key, false)
    } catch (_: RuntimeException) {
        null
    }

    private fun writeAndVerify(key: String, value: Boolean) {
        check(prefs.edit().putBoolean(key, value).commit()) { "Could not persist $key" }
        check(readBoolean(key) == value) { "Persistence verification failed for $key" }
    }

    sealed class MigrationResult {
        data class AlreadyMigrated(val masterEnabled: Boolean) : MigrationResult()
        data class Migrated(val masterEnabled: Boolean, val legacyState: LegacyPauseState) : MigrationResult()
        data object Failed : MigrationResult()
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
