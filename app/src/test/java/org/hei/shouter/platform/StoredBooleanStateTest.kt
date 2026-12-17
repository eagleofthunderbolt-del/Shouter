package org.hei.shouter.platform

import org.junit.Assert.assertEquals
import org.junit.Test

class StoredBooleanStateTest {
    @Test fun missingPreferenceIsNotRead() {
        assertEquals(
            StoredBooleanState.Missing,
            StoredBooleanState.read(present = false) {
                throw AssertionError("Missing preference must not be read")
            }
        )
    }

    @Test fun validFalseValueIsPreserved() {
        assertEquals(StoredBooleanState.Value(false), StoredBooleanState.read(true) { false })
    }

    @Test fun validTrueValueIsPreserved() {
        assertEquals(StoredBooleanState.Value(true), StoredBooleanState.read(true) { true })
    }

    @Test fun wrongTypeOrUnreadableValueIsCorrupt() {
        assertEquals(
            StoredBooleanState.Corrupt,
            StoredBooleanState.read(present = true) {
                throw ClassCastException("Stored value is not a Boolean")
            }
        )
    }
}
