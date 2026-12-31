package com.shouter.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PersistedCommandStateLookupTest {

    @Test
    fun findsExactPersistedIdsWithoutMatchingPrefixesOrSuffixes() {
        val serialized = "first-id\nsecond-id\nthird-id"
        assertTrue(persistedCommandIdListContains(serialized, "first-id"))
        assertTrue(persistedCommandIdListContains(serialized, "second-id"))
        assertTrue(persistedCommandIdListContains(serialized, "third-id"))
        assertFalse(persistedCommandIdListContains(serialized, "second"))
        assertFalse(persistedCommandIdListContains(serialized, "id"))
    }

    @Test
    fun ignoresBlankEntriesAndEmptyLookupIds() {
        assertTrue(persistedCommandIdListContains("\n\ncommand-id\n\n", "command-id"))
        assertFalse(persistedCommandIdListContains("\n\n", "command-id"))
        assertFalse(persistedCommandIdListContains("command-id", ""))
        assertFalse(persistedCommandIdListContains("   ", " "))
    }

    @Test
    fun preservesNewlineOnlyDelimiterSemanticsOfPersistedIdLists() {
        assertFalse(persistedCommandIdListContains("command-id\r\nother-id", "command-id"))
        assertTrue(persistedCommandIdListContains("command-id\r\nother-id", "command-id\r"))
    }

    @Test
    fun findsInFlightTimestampAndIgnoresMalformedEntries() {
        val serialized = "bad-entry\ncommand-a|1234\ncommand-b|not-a-time"
        assertEquals(1234L, persistedInFlightTimestamp(serialized, "command-a"))
        assertNull(persistedInFlightTimestamp(serialized, "command-b"))
        assertNull(persistedInFlightTimestamp(serialized, "missing"))
    }

    @Test
    fun duplicateIdsUseTheLastValidTimestamp() {
        val serialized = "command-a|100\ncommand-a|bad\ncommand-a|300"
        assertEquals(300L, persistedInFlightTimestamp(serialized, "command-a"))
    }

    @Test
    fun inFlightLookupPreservesLineSequenceHandlingOfCrLfAndCarriageReturns() {
        val serialized = "command-a|100\r\ncommand-b|200\rcommand-c|300"
        assertEquals(100L, persistedInFlightTimestamp(serialized, "command-a"))
        assertEquals(200L, persistedInFlightTimestamp(serialized, "command-b"))
        assertEquals(300L, persistedInFlightTimestamp(serialized, "command-c"))
    }
}
