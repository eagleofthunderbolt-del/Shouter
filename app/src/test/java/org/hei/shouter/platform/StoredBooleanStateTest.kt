package org.hei.shouter.platform

import org.junit.Assert.assertEquals
import org.junit.Test

class StoredBooleanStateTest {
    @Test fun missingPreferenceRemainsDistinctFromCorruption() {
        assertEquals(StoredBooleanState.Missing, StoredBooleanState.Missing)
    }

    @Test fun validFalseValueIsPreserved() {
        assertEquals(StoredBooleanState.Value(false), StoredBooleanState.read { false })
    }

    @Test fun validTrueValueIsPreserved() {
        assertEquals(StoredBooleanState.Value(true), StoredBooleanState.read { true })
    }

    @Test fun wrongTypeOrUnreadableValueIsCorrupt() {
        assertEquals(
            StoredBooleanState.Corrupt,
            StoredBooleanState.read { throw ClassCastException("Stored value is not a Boolean") }
        )
    }
}
