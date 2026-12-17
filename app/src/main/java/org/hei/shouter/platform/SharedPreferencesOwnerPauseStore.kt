package org.hei.shouter.platform

import android.content.Context
import org.hei.shouter.core.OwnerPauseStore

/** SharedPreferences-backed pause and one-shot clearance state. */
class SharedPreferencesOwnerPauseStore(context: Context) : OwnerPauseStore {
    private val preferences = context.applicationContext.getSharedPreferences(
        PREFERENCES_NAME,
        Context.MODE_PRIVATE
    )

    override fun isPausedForOwner(): Boolean = synchronized(stateLock) {
        preferences.getBoolean(KEY_PAUSED, false)
    }

    override fun setPausedForOwner(paused: Boolean) = synchronized(stateLock) {
        val committed = preferences.edit()
            .putBoolean(KEY_PAUSED, paused)
            .putBoolean(KEY_CLEARANCE_PENDING, false)
            .commit()
        check(committed) { "Unable to persist Shouter Owner pause state" }
    }

    /** Records explicit local Owner clearance for the next confirmed command. */
    fun grantExplicitOwnerClearance(): Boolean = synchronized(stateLock) {
        if (!preferences.getBoolean(KEY_PAUSED, false)) return@synchronized false
        preferences.edit().putBoolean(KEY_CLEARANCE_PENDING, true).commit()
    }

    override fun consumeExplicitOwnerClearance(): Boolean = synchronized(stateLock) {
        if (!preferences.getBoolean(KEY_PAUSED, false) ||
            !preferences.getBoolean(KEY_CLEARANCE_PENDING, false)
        ) return@synchronized false

        preferences.edit()
            .putBoolean(KEY_PAUSED, false)
            .putBoolean(KEY_CLEARANCE_PENDING, false)
            .commit()
    }

    companion object {
        private const val PREFERENCES_NAME = "shouter_owner_control"
        private const val KEY_PAUSED = "owner_pause_active"
        private const val KEY_CLEARANCE_PENDING = "owner_clearance_pending"

        // Shared by every store instance so read-modify-write operations cannot race.
        private val stateLock = Any()
    }
}
