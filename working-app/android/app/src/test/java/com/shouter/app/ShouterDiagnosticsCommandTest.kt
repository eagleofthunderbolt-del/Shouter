package com.shouter.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ShouterDiagnosticsCommandTest {
    @Test
    fun parsesDiagnosticsCommandWithUuidV4() {
        val command = CommandParser.parse("//Shouter-Diagnostics id=550e8400-e29b-41d4-a716-446655440000")
        assertEquals(CommandType.DIAGNOSTICS, command?.type)
        assertEquals("550e8400-e29b-41d4-a716-446655440000", command?.id)
    }

    @Test
    fun diagnosticsAuditRecognizesTheNewCommand() {
        val audit = CommandParser.diagnostic("//Shouter-Diagnostics id=550e8400-e29b-41d4-a716-446655440000")
        assertTrue(audit.startsWith("accepted:DIAGNOSTICS:"))
    }

    @Test
    fun rejectsDiagnosticsCommandWithMessage() {
        assertNull(CommandParser.parse("//Shouter-Diagnostics id=550e8400-e29b-41d4-a716-446655440000 (include chat text)"))
    }

    @Test
    fun rejectsDiagnosticsCommandWithNonV4Uuid() {
        assertNull(CommandParser.parse("//Shouter-Diagnostics id=550e8400-e29b-11d4-a716-446655440000"))
    }

    @Test
    fun diagnosticsAuditNeverIncludesMessageText() {
        val audit = CommandParser.diagnostic(
            "//Shouter-NotifyButContinue id=550e8400-e29b-41d4-a716-446655440000 (private message)"
        )
        assertTrue(audit.startsWith("accepted:NOTIFY_BUT_CONTINUE:"))
        assertTrue(!audit.contains("private message"))
    }
}
