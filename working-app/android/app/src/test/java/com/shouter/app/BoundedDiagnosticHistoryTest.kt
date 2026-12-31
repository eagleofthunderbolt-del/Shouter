package com.shouter.app

import org.junit.Assert.assertEquals
import org.junit.Test
import java.util.Random

class BoundedDiagnosticHistoryTest {
    @Test fun retainsOnlyNewestNonBlankExistingLinesAndAppendsEntry() {
        assertMatchesLegacy("first\\n\\n second \\r\\n\\t\\rthird", "new event", 3)
    }

    @Test fun preservesMultilineAppendedEntryAsOneCurrentEntry() {
        assertMatchesLegacy("old-1\\nold-2\\nold-3", "new\\nembedded\\nlines", 2)
    }

    @Test fun handlesZeroAndOneEntryLimits() {
        assertEquals("", appendBoundedDiagnosticEvent("old-1\\nold-2", "new", 0))
        assertEquals("new", appendBoundedDiagnosticEvent("old-1\\nold-2", "new", 1))
    }

    @Test fun handlesEmptyWhitespaceAndTrailingLineSeparators() {
        val fixtures = listOf(
            "",
            "\\n",
            "\\r",
            "\\r\\n",
            "  \\t\\n\\u2003\\r\\n",
            "one\\n",
            "one\\r\\ntwo\\r",
            "one\\r two\\nthree"
        )
        fixtures.forEach { existing -> assertMatchesLegacy(existing, "event", 4) }
    }

    @Test fun matchesLegacyImplementationAcrossDeterministicRandomFixtures() {
        val random = Random(0x5E1A)
        val alphabet = charArrayOf('a', 'b', ' ', '\\t', '\\n', '\\r', '\\u2003', '|')
        repeat(10_000) {
            val existing = buildString {
                repeat(random.nextInt(180)) { append(alphabet[random.nextInt(alphabet.size)]) }
            }
            val appended = buildString {
                repeat(random.nextInt(40)) { append(alphabet[random.nextInt(alphabet.size)]) }
            }
            val maxEntries = random.nextInt(9)
            assertMatchesLegacy(existing, appended, maxEntries)
        }
    }

    private fun assertMatchesLegacy(existing: String, appended: String, maxEntries: Int) {
        val expected = (existing.lineSequence().filter(String::isNotBlank).toList() + appended)
            .takeLast(maxEntries)
            .joinToString("\\n")
        assertEquals(expected, appendBoundedDiagnosticEvent(existing, appended, maxEntries))
    }
}
