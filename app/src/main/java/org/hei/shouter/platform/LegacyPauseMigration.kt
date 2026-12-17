package org.hei.shouter.platform

/** Legacy pause values are translated once into the new master preference. */
enum class LegacyPauseState { ABSENT, PAUSED, ACTIVE, CLEARED, CORRUPT }

object LegacyPauseMigration {
    /** Unknown or absent history must never activate Shouter. */
    fun masterEnabled(state: LegacyPauseState): Boolean = when (state) {
        LegacyPauseState.ACTIVE, LegacyPauseState.CLEARED -> true
        LegacyPauseState.ABSENT, LegacyPauseState.PAUSED, LegacyPauseState.CORRUPT -> false
    }
}
