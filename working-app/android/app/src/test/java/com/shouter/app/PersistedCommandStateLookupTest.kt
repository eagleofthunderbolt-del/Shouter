package com.shouter.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PersistedCommandStateLookupTest {


    @Test
    fun parsedIdListsMatchLegacySplitAndFilterAcrossDeterministicFixtures() {
        val random = kotlin.random.Random(0x51D5)
        val fragments = listOf("", "id", "command-1", " ", "\\t", "\\r", "é", "雪", "\\u2003", "x\\ry")
        repeat(20_000) { fixture ->
            val lines = List(random.nextInt(0, 18)) { fragments.random(random) }
            val serialized = lines.joinToString("\\n")
            val expected = serialized.split('\\n').filter(String::isNotBlank)
            assertEquals("fixture=$fixture serialized=$serialized", expected, parsePersistedCommandIds(serialized))
        }
    }

    @Test
    fun parsedIdListsPreserveCarriageReturnsAndDoNotTrimEntries() {
        val serialized = "  first  \\r\\n\\u2003\\nsecond\\n"
        assertEquals(
            serialized.split('\\n').filter(String::isNotBlank),
            parsePersistedCommandIds(serialized)
        )
        assertEquals(listOf("  first  \\r", "second"), parsePersistedCommandIds(serialized))
    }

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
    fun inFlightTimestampLookupPreservesSignedLongParsingAndOverflowRejection() {
        val serialized = "positive|+42\nnegative|-42\nmax|9223372036854775807\nmin|-9223372036854775808\noverflow|9223372036854775808\nunderflow|-9223372036854775809"
        assertEquals(42L, persistedInFlightTimestamp(serialized, "positive"))
        assertEquals(-42L, persistedInFlightTimestamp(serialized, "negative"))
        assertEquals(Long.MAX_VALUE, persistedInFlightTimestamp(serialized, "max"))
        assertEquals(Long.MIN_VALUE, persistedInFlightTimestamp(serialized, "min"))
        assertNull(persistedInFlightTimestamp(serialized, "overflow"))
        assertNull(persistedInFlightTimestamp(serialized, "underflow"))
    }

    @Test
    fun inFlightLookupPreservesLineHandlingOfCrLfAndCarriageReturns() {
        val serialized = "command-a|100\r\ncommand-b|200\rcommand-c|300"
        assertEquals(100L, persistedInFlightTimestamp(serialized, "command-a"))
        assertEquals(200L, persistedInFlightTimestamp(serialized, "command-b"))
        assertEquals(300L, persistedInFlightTimestamp(serialized, "command-c"))
    }
}
