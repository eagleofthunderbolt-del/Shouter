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
        (storedBoolean(KEY_MASTER) as? StoredBooleanState.Value)?.value == true &&
            accessibilityDisclosureAccepted()

    fun autoFollowConfigured(): Boolean =
        storedBoolean(KEY_AUTO_FOLLOW) is StoredBooleanState.Value

    fun autoFollowEnabled(): Boolean =
        (storedBoolean(KEY_AUTO_FOLLOW) as? StoredBooleanState.Value)?.value ?: false

    fun accessibilityDisclosureAccepted(): Boolean {
        val accepted = (storedBoolean(KEY_ACCESSIBILITY_DISCLOSURE_ACCEPTED) as? StoredBooleanState.Value)?.value ?: false
        val version = try {
            prefs.getInt(KEY_ACCESSIBILITY_DISCLOSURE_VERSION, 0)
        } catch (_: RuntimeException) {
            0
        }
        return accepted && version == CURRENT_ACCESSIBILITY_DISCLOSURE_VERSION
    }

    @Synchronized
    fun setAccessibilityDisclosureAccepted(accepted: Boolean) {
        // A newly accepted disclosure never silently reactivates a previously enabled Master.
        // The Owner must explicitly turn Master ON again after reviewing the new scope.
        writeAndVerify(KEY_MASTER, false)
        writeAndVerify(KEY_ACCESSIBILITY_DISCLOSURE_ACCEPTED, accepted)
        writeAndVerify(
            KEY_ACCESSIBILITY_DISCLOSURE_VERSION,
            if (accepted) CURRENT_ACCESSIBILITY_DISCLOSURE_VERSION else 0
        )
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
        when (val existing = storedBoolean(KEY_MASTER)) {
            is StoredBooleanState.Value ->
                return MigrationResult.AlreadyMigrated(existing.value)
            StoredBooleanState.Corrupt -> {
                // A malformed current value is not the same as a fresh install.
                // Never let an old ACTIVE value turn a corrupted current state ON.
                runCatching {
                    prefs.edit()
                        .putBoolean(KEY_MASTER, false)
                        .putBoolean(KEY_MIGRATION_DONE, false)
                        .commit()
                }
                return MigrationResult.Failed
            }
            StoredBooleanState.Missing -> Unit
        }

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
            if (!committed || storedBoolean(KEY_MASTER) != StoredBooleanState.Value(migrated) ||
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

    private fun storedBoolean(key: String): StoredBooleanState =
        StoredBooleanState.read(prefs.contains(key)) { prefs.getBoolean(key, false) }

    private fun writeAndVerify(key: String, value: Boolean) {
        check(prefs.edit().putBoolean(key, value).commit()) { "Could not persist $key" }
        check(storedBoolean(key) == StoredBooleanState.Value(value)) {
            "Persistence verification failed for $key"
        }
    }

    private fun writeAndVerify(key: String, value: Int) {
        check(prefs.edit().putInt(key, value).commit()) { "Could not persist $key" }
        check(prefs.getInt(key, 0) == value) {
            "Persistence verification failed for $key"
        }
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
        private const val KEY_ACCESSIBILITY_DISCLOSURE_VERSION = "accessibility_disclosure_version"
        private const val CURRENT_ACCESSIBILITY_DISCLOSURE_VERSION = 11
        private const val KEY_MIGRATION_DONE = "legacy_migration_done"
        private const val LEGACY_PREFS = "shouter_owner_control"
        private const val LEGACY_PAUSED = "owner_pause_active"
    }
}
