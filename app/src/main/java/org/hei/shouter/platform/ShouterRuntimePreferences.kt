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

    @Synchronized
    fun masterEnabled(): Boolean {
        migrateRemovedConsentGateOnce()
        return (storedBoolean(KEY_MASTER) as? StoredBooleanState.Value)?.value == true
    }

    fun autoFollowConfigured(): Boolean =
        storedBoolean(KEY_AUTO_FOLLOW) is StoredBooleanState.Value

    fun autoFollowEnabled(): Boolean =
        (storedBoolean(KEY_AUTO_FOLLOW) as? StoredBooleanState.Value)?.value ?: false

    @Synchronized
    fun setMasterEnabled(enabled: Boolean) {
        migrateRemovedConsentGateOnce()
        writeAndVerify(KEY_MASTER, enabled)
    }

    /** This call records the Owner's explicit Auto Follow choice. */
    @Synchronized
    fun setAutoFollowEnabled(enabled: Boolean) {
        writeAndVerify(KEY_AUTO_FOLLOW, enabled)
    }

    fun observationCap(): Int = prefs.getInt(KEY_OBSERVATION_CAP, DEFAULT_OBSERVATION_CAP).coerceIn(50, 1000)
    fun failureArchiveCap(): Int = prefs.getInt(KEY_FAILURE_ARCHIVE_CAP, DEFAULT_FAILURE_ARCHIVE_CAP).coerceIn(50, 1000)
    fun diagnosticDelayMillis(): Int = prefs.getInt(KEY_DIAGNOSTIC_DELAY, DEFAULT_DIAGNOSTIC_DELAY).coerceIn(0, 5000)
    fun accessibilityEventsPerSecond(): Int = prefs.getInt(KEY_ACCESSIBILITY_FREQUENCY, DEFAULT_ACCESSIBILITY_FREQUENCY).coerceIn(1, 30)
    fun activationText(): String = prefs.getString(KEY_ACTIVATION_TEXT, DEFAULT_ACTIVATION_TEXT) ?: DEFAULT_ACTIVATION_TEXT

    @Synchronized fun setActivationText(value: String) {
        require(value.isNotBlank()) { "Injection text cannot be empty" }
        require(value.length <= MAX_ACTIVATION_TEXT_LENGTH) { "Injection text is too long" }
        check(prefs.edit().putString(KEY_ACTIVATION_TEXT, value).commit()) { "Could not persist activation text" }
        check(activationText() == value) { "Persistence verification failed for activation text" }
    }

    @Synchronized fun setFailureArchiveCap(value: Int) {
        require(value in 50..1000)
        writeAndVerifyInt(KEY_FAILURE_ARCHIVE_CAP, value)
        FailureDiagnosticArchive.trimToCap(app, value)
    }

    @Synchronized fun setObservationCap(value: Int) {
        require(value in 50..1000)
        writeAndVerifyInt(KEY_OBSERVATION_CAP, value)
        DiagnosticObserverStatus.configureObservationSettings(value, diagnosticDelayMillis())
    }

    @Synchronized fun setDiagnosticDelayMillis(value: Int) {
        require(value in 0..5000)
        writeAndVerifyInt(KEY_DIAGNOSTIC_DELAY, value)
        DiagnosticObserverStatus.configureObservationSettings(observationCap(), value)
    }

    @Synchronized fun setAccessibilityEventsPerSecond(value: Int) {
        require(value in 1..30)
        writeAndVerifyInt(KEY_ACCESSIBILITY_FREQUENCY, value)
    }

    private fun writeAndVerifyInt(key: String, value: Int) {
        check(prefs.edit().putInt(key, value).commit()) { "Could not persist $key" }
        check(prefs.getInt(key, Int.MIN_VALUE) == value) { "Persistence verification failed for $key" }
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

    /** One-time upgrade: do not reactivate a Master state hidden by the old consent gate. */
    private fun migrateRemovedConsentGateOnce() {
        if (prefs.getBoolean(KEY_CONSENT_GATE_REMOVAL_MIGRATED, false)) return
        check(prefs.edit()
            .putBoolean(KEY_MASTER, false)
            .putBoolean(KEY_CONSENT_GATE_REMOVAL_MIGRATED, true)
            .commit()) { "Could not migrate removed consent gate" }
    }

    private fun storedBoolean(key: String): StoredBooleanState =
        StoredBooleanState.read(prefs.contains(key)) { prefs.getBoolean(key, false) }

    private fun writeAndVerify(key: String, value: Boolean) {
        check(prefs.edit().putBoolean(key, value).commit()) { "Could not persist $key" }
        check(storedBoolean(key) == StoredBooleanState.Value(value)) {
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
        private const val KEY_OBSERVATION_CAP = "observation_cap"
        private const val KEY_FAILURE_ARCHIVE_CAP = "failure_archive_cap"
        private const val KEY_DIAGNOSTIC_DELAY = "diagnostic_delay_ms"
        private const val KEY_ACCESSIBILITY_FREQUENCY = "accessibility_events_per_second"
        private const val KEY_ACTIVATION_TEXT = "activation_injection_text"
        const val DEFAULT_ACTIVATION_TEXT = "Wake up and read"
        private const val MAX_ACTIVATION_TEXT_LENGTH = 1000
        const val DEFAULT_OBSERVATION_CAP = 100
        const val DEFAULT_FAILURE_ARCHIVE_CAP = 50
        const val DEFAULT_DIAGNOSTIC_DELAY = 1000
        const val DEFAULT_ACCESSIBILITY_FREQUENCY = 1
        private const val KEY_MIGRATION_DONE = "legacy_migration_done"
        private const val KEY_CONSENT_GATE_REMOVAL_MIGRATED = "consent_gate_removal_migrated"
        private const val LEGACY_PREFS = "shouter_owner_control"
        private const val LEGACY_PAUSED = "owner_pause_active"
    }
}
