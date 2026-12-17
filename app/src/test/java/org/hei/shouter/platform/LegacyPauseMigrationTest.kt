package org.hei.shouter.platform

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LegacyPauseMigrationTest {
    @Test fun absentLegacyStateDefaultsMasterOff() =
        assertFalse(LegacyPauseMigration.masterEnabled(LegacyPauseState.ABSENT))

    @Test fun pausedLegacyStateMigratesMasterOff() =
        assertFalse(LegacyPauseMigration.masterEnabled(LegacyPauseState.PAUSED))

    @Test fun activeLegacyStateMigratesMasterOn() =
        assertTrue(LegacyPauseMigration.masterEnabled(LegacyPauseState.ACTIVE))

    @Test fun clearedLegacyStateMigratesMasterOn() =
        assertTrue(LegacyPauseMigration.masterEnabled(LegacyPauseState.CLEARED))

    @Test fun corruptLegacyStateFailsClosed() =
        assertFalse(LegacyPauseMigration.masterEnabled(LegacyPauseState.CORRUPT))
}
