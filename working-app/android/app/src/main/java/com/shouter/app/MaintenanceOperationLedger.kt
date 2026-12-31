package com.shouter.app

import android.content.Context
import java.security.MessageDigest
import java.util.UUID

internal enum class MaintenanceOperationState {
    RUNNING,
    COMPLETED,
    FAILED,
    QUARANTINED
}

internal data class MaintenanceOperation(
    val profileId: String,
    val commandUuid: String,
    val kind: String,
    val state: MaintenanceOperationState,
    val generation: String,
    val createdAtMs: Long,
    val updatedAtMs: Long
)

internal sealed class MaintenanceOperationClaim {
    data class Claimed(val operation: MaintenanceOperation) : MaintenanceOperationClaim()
    data class Existing(val operation: MaintenanceOperation) : MaintenanceOperationClaim()
    object Unavailable : MaintenanceOperationClaim()
}

internal interface MaintenanceOperationStore {
    fun keys(): Set<String>
    fun read(key: String): String?
    fun write(key: String, value: String): Boolean
}

/** Stable per-profile key namespace used by the persistent maintenance ledger. */
internal fun maintenanceOperationPreferenceKeyPrefix(profileId: String): String {
    val digest = MessageDigest.getInstance("SHA-256").digest(profileId.toByteArray())
    val hash = digest.joinToString("") { "%02x".format(it) }
    return "maintenance_operation_v1_${hash.take(24)}_"
}

/** Returns null for malformed or unknown-version records, otherwise exact profile ownership. */
internal fun maintenanceOperationRecordBelongsToProfile(raw: String, profileId: String): Boolean? {
    val versionEnd = raw.indexOf('|')
    if (versionEnd <= 0 || raw.substring(0, versionEnd) != "1") return null
    val profileEnd = raw.indexOf('|', versionEnd + 1)
    if (profileEnd < 0) return null
    return raw.substring(versionEnd + 1, profileEnd) == profileId
}

/**
 * Persistent, fail-closed idempotency ledger for agent maintenance commands.
 *
 * A timestamp is metadata, never a lease expiry. RUNNING entries remain claimed
 * until their owner completes them or the next process quarantines them.
 */
internal class MaintenanceOperationLedgerCore(
    private val store: MaintenanceOperationStore,
    private val nowMs: () -> Long,
    private val newGeneration: () -> String = { UUID.randomUUID().toString() }
) {
    private var recoverySucceeded = recoverOrphanedRunning()

    fun claim(profileId: String, commandUuid: String, kind: String): MaintenanceOperationClaim =
        synchronized(LOCK) {
            if (!recoverySucceeded || profileId.isBlank() || commandUuid.isBlank() ||
                kind.isBlank() || listOf(profileId, commandUuid, kind).any { it.contains('|') }) {
                return@synchronized MaintenanceOperationClaim.Unavailable
            }
            val key = keyFor(profileId, commandUuid)
            val existingRaw = store.read(key)
            if (existingRaw != null) {
                val existing = decode(existingRaw) ?: return@synchronized MaintenanceOperationClaim.Unavailable
                if (existing.profileId != profileId || existing.commandUuid != commandUuid) {
                    return@synchronized MaintenanceOperationClaim.Unavailable
                }
                return@synchronized MaintenanceOperationClaim.Existing(existing)
            }
            val now = nowMs()
            val operation = MaintenanceOperation(
                profileId = profileId,
                commandUuid = commandUuid,
                kind = kind,
                state = MaintenanceOperationState.RUNNING,
                generation = newGeneration(),
                createdAtMs = now,
                updatedAtMs = now
            )
            if (!store.write(key, encode(operation))) {
                MaintenanceOperationClaim.Unavailable
            } else {
                MaintenanceOperationClaim.Claimed(operation)
            }
        }

    /** Compare-and-set completion. A stale worker generation cannot finish a newer claim. */
    fun complete(
        profileId: String,
        commandUuid: String,
        generation: String,
        terminalState: MaintenanceOperationState
    ): Boolean = synchronized(LOCK) {
        if (!recoverySucceeded || terminalState == MaintenanceOperationState.RUNNING) return@synchronized false
        val key = keyFor(profileId, commandUuid)
        val current = store.read(key)?.let(::decode) ?: return@synchronized false
        if (current.profileId != profileId || current.commandUuid != commandUuid ||
            current.generation != generation || current.state != MaintenanceOperationState.RUNNING) {
            return@synchronized false
        }
        store.write(key, encode(current.copy(state = terminalState, updatedAtMs = nowMs())))
    }

    private fun recoverOrphanedRunning(): Boolean = synchronized(LOCK) {
        for (key in store.keys().filter { it.startsWith(KEY_PREFIX) }) {
            val raw = store.read(key) ?: continue
            val operation = decode(raw) ?: return@synchronized false
            if (operation.state == MaintenanceOperationState.RUNNING) {
                val quarantined = operation.copy(
                    state = MaintenanceOperationState.QUARANTINED,
                    updatedAtMs = nowMs()
                )
                if (!store.write(key, encode(quarantined))) return@synchronized false
            }
        }
        true
    }

    private fun keyFor(profileId: String, commandUuid: String): String =
        KEY_PREFIX + sha256(profileId).take(24) + "_" + commandUuid

    private fun encode(operation: MaintenanceOperation): String = listOf(
        "1",
        operation.profileId,
        operation.commandUuid,
        operation.kind,
        operation.state.name,
        operation.generation,
        operation.createdAtMs.toString(),
        operation.updatedAtMs.toString()
    ).joinToString("|")

    private fun decode(raw: String): MaintenanceOperation? {
        val fields = raw.split('|')
        if (fields.size != 8 || fields[0] != "1") return null
        return try {
            MaintenanceOperation(
                profileId = fields[1],
                commandUuid = fields[2],
                kind = fields[3],
                state = MaintenanceOperationState.valueOf(fields[4]),
                generation = fields[5],
                createdAtMs = fields[6].toLong(),
                updatedAtMs = fields[7].toLong()
            )
        } catch (_: Exception) {
            null
        }
    }

    private fun sha256(value: String): String =
        MessageDigest.getInstance("SHA-256").digest(value.toByteArray())
            .joinToString("") { "%02x".format(it) }

    companion object {
        private const val KEY_PREFIX = "maintenance_operation_v1_"
        private val LOCK = Any()
    }
}

/**
 * Shared launch seam used by production dispatch and deterministic idempotency tests.
 * Existing, quarantined, and unavailable claims must never invoke the worker launcher.
 */
internal fun claimAndLaunchMaintenanceOperation(
    claim: () -> MaintenanceOperationClaim,
    launch: (MaintenanceOperation) -> Unit
): MaintenanceOperationClaim {
    val result = claim()
    if (result is MaintenanceOperationClaim.Claimed) launch(result.operation)
    return result
}

/** Process-wide ledger instance. Its first construction quarantines orphan RUNNING entries. */
internal object MaintenanceOperationLedger {
    private const val PREFS_NAME = "shouter_maintenance_operations"
    @Volatile private var instance: MaintenanceOperationLedgerCore? = null

    fun claim(
        context: Context,
        profileId: String,
        commandUuid: String,
        kind: String
    ): MaintenanceOperationClaim = core(context).claim(profileId, commandUuid, kind)

    fun complete(
        context: Context,
        profileId: String,
        commandUuid: String,
        generation: String,
        terminalState: MaintenanceOperationState
    ): Boolean = core(context).complete(profileId, commandUuid, generation, terminalState)

    /** Removes only ledger records whose hashed namespace belongs to this profile. */
    fun clearProfile(context: Context, profileId: String): Boolean = synchronized(this) {
        if (profileId.isBlank()) return@synchronized false
        val preferences = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val prefix = maintenanceOperationPreferenceKeyPrefix(profileId)
        val ownedKeys = mutableListOf<String>()
        for (key in preferences.all.keys.filter { it.startsWith(prefix) }) {
            val raw = runCatching { preferences.getString(key, null) }.getOrNull()
                ?: return@synchronized false
            when (maintenanceOperationRecordBelongsToProfile(raw, profileId)) {
                true -> ownedKeys.add(key)
                false -> Unit // A truncated-hash collision must not delete another profile's record.
                null -> return@synchronized false
            }
        }
        val editor = preferences.edit()
        ownedKeys.forEach(editor::remove)
        editor.commit()
    }

    private fun core(context: Context): MaintenanceOperationLedgerCore {
        instance?.let { return it }
        return synchronized(this) {
            instance ?: run {
                val preferences = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                val store = object : MaintenanceOperationStore {
                    override fun keys(): Set<String> =
                        preferences.all.keys.filter { it.startsWith("maintenance_operation_v1_") }.toSet()

                    override fun read(key: String): String? = preferences.getString(key, null)

                    override fun write(key: String, value: String): Boolean =
                        preferences.edit().putString(key, value).commit()
                }
                MaintenanceOperationLedgerCore(store, System::currentTimeMillis).also { instance = it }
            }
        }
    }
}
