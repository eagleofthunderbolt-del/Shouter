package com.shouter.app

import android.content.Context

internal const val PROFILE_DELETION_TOMBSTONE_PREFIX = "delete_pending_"
internal const val PROFILE_WORKSPACE_PREFS = "shouter_browser_workspace"
internal const val PROFILE_WORKSPACE_EXPANDED_KEY = "expanded_profiles"
internal const val PROFILE_REPOSITORY_PREFS = "shouter_browser_profiles"

internal fun profileDeletionTombstoneKey(profileId: String): String =
    PROFILE_DELETION_TOMBSTONE_PREFIX + profileId

internal fun expandedPanelIdsAfterProfileDeletion(serializedIds: String, profileId: String): String =
    serializedIds.split(',')
        .map(String::trim)
        .filter { it.isNotEmpty() && it != profileId }
        .joinToString(",")

/**
 * Storage operations are split so a partially completed cleanup can be retried
 * on the next process start. The tombstone is removed only after every store
 * confirms its cleanup commit.
 */
internal interface ProfileDeletionCleanupStore {
    fun pendingProfileIds(): Set<String>
    fun clearCommandState(profileId: String): Boolean
    fun clearDiagnostics(profileId: String): Boolean
    fun clearMaintenanceOperations(profileId: String): Boolean
    fun clearWorkspaceReference(profileId: String): Boolean
    fun clearTombstone(profileId: String): Boolean
}

internal class ProfileDeletionCleanupCore(
    private val store: ProfileDeletionCleanupStore
) {
    fun cleanPendingProfiles(): Boolean {
        val pending = try {
            store.pendingProfileIds()
        } catch (_: Exception) {
            return false
        }
        var allSucceeded = true
        for (profileId in pending) {
            if (profileId.isBlank()) {
                allSucceeded = false
                continue
            }
            val outcomes = listOf(
                runCatching { store.clearCommandState(profileId) }.getOrDefault(false),
                runCatching { store.clearDiagnostics(profileId) }.getOrDefault(false),
                runCatching { store.clearMaintenanceOperations(profileId) }.getOrDefault(false),
                runCatching { store.clearWorkspaceReference(profileId) }.getOrDefault(false)
            )
            if (outcomes.all { it } &&
                runCatching { store.clearTombstone(profileId) }.getOrDefault(false)
            ) {
                continue
            }
            allSucceeded = false
        }
        return allSucceeded
    }
}

/** Runs from Application.onCreate, before any Activity or Service can restore profile state. */
internal object ProfileDeletionCleanup {
    fun onProcessStart(context: Context): Boolean {
        val appContext = context.applicationContext
        val repositoryPrefs = appContext.getSharedPreferences(PROFILE_REPOSITORY_PREFS, Context.MODE_PRIVATE)
        val statePrefs = appContext.getSharedPreferences(ShouterState.PREFS, Context.MODE_PRIVATE)
        val workspacePrefs = appContext.getSharedPreferences(PROFILE_WORKSPACE_PREFS, Context.MODE_PRIVATE)

        val store = object : ProfileDeletionCleanupStore {
            override fun pendingProfileIds(): Set<String> {
                val entries = repositoryPrefs.all
                val pending = linkedSetOf<String>()
                for ((key, value) in entries) {
                    if (!key.startsWith(PROFILE_DELETION_TOMBSTONE_PREFIX)) continue
                    if (value !is Boolean) {
                        throw IllegalStateException("Malformed browser profile deletion tombstone.")
                    }
                    if (!value) continue
                    val profileId = key.removePrefix(PROFILE_DELETION_TOMBSTONE_PREFIX)
                    if (profileId.isBlank()) {
                        throw IllegalStateException("Browser profile deletion tombstone has no profile ID.")
                    }
                    pending.add(profileId)
                }
                return pending
            }

            override fun clearCommandState(profileId: String): Boolean {
                val keys = internalBrowserProfileStatePreferenceKeys(statePrefs.all.keys, profileId)
                val editor = statePrefs.edit()
                keys.forEach(editor::remove)
                return editor.commit()
            }

            override fun clearDiagnostics(profileId: String): Boolean =
                InternalBrowserDiagnostics.clearProfile(appContext, profileId)

            override fun clearMaintenanceOperations(profileId: String): Boolean =
                MaintenanceOperationLedger.clearProfile(appContext, profileId)

            override fun clearWorkspaceReference(profileId: String): Boolean {
                val existing = workspacePrefs.getString(PROFILE_WORKSPACE_EXPANDED_KEY, null) ?: return true
                val updated = expandedPanelIdsAfterProfileDeletion(existing, profileId)
                if (updated == existing) return true
                return workspacePrefs.edit()
                    .putString(PROFILE_WORKSPACE_EXPANDED_KEY, updated)
                    .commit()
            }

            override fun clearTombstone(profileId: String): Boolean =
                repositoryPrefs.edit().remove(profileDeletionTombstoneKey(profileId)).commit()
        }
        return ProfileDeletionCleanupCore(store).cleanPendingProfiles()
    }
}
