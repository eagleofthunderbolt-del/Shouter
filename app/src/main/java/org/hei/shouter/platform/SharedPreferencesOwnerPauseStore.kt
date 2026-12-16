package org.hei.shouter.platform

import android.content.Context
import org.hei.shouter.core.OwnerPauseStore

/** SharedPreferences-backed pause and one-shot clearance state. */
class SharedPreferencesOwnerPauseStore(context: Context) : OwnerPauseStore {
    private val preferences = context.applicationContext.getSharedPreferences(
        PREFERENCES_NAME,
        Context.MODE_PRIVATE
    )

    @Synchronized
    override fun isPausedForOwner(): Boolean =
        preferences.getBoolean(KEY_PAUSED, false)

    @Synchronized
    override fun setPausedForOwner(paused: Boolean) {
        val committed = preferences.edit()
            .putBoolean(KEY_PAUSED, paused)
            .putBoolean(KEY_CLEARANCE_PENDING, false)
            .commit()
        check(committed) { "Unable to persist Shouter Owner pause state" }
    }

    /** Records explicit local Owner clearance for the next confirmed command. */
    @Synchronized
    fun grantExplicitOwnerClearance(): Boolean {
        if (!isPausedForOwner()) return false
        return preferences.edit().putBoolean(KEY_CLEARANCE_PENDING, true).commit()
    }

    @Synchronized
    override fun consumeExplicitOwnerClearance(): Boolean {
        if (!isPausedForOwner() ||
            !preferences.getBoolean(KEY_CLEARANCE_PENDING, false)
        ) return false

        return preferences.edit()
            .putBoolean(KEY_PAUSED, false)
            .putBoolean(KEY_CLEARANCE_PENDING, false)
            .commit()
    }

    companion object {
        private const val PREFERENCES_NAME = "shouter_owner_control"
        private const val KEY_PAUSED = "owner_pause_active"
        private const val KEY_CLEARANCE_PENDING = "owner_clearance_pending"
    }
}
