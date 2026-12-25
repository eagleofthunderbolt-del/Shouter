package com.shouter.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class MaintenanceCommandParserTest {
    @Test fun diagnosticsCommandParses() {
        val command = CommandParser.parse("//Shouter-Diagnostics id=8d2f6a31-4c79-45b0-a8e1-7f3c9d205641")
        assertEquals(CommandType.MAINTENANCE_DIAGNOSTICS, command?.type)
    }

    @Test fun updateCheckCommandParses() {
        val command = CommandParser.parse("//Shouter-UpdateCheck id=8d2f6a31-4c79-45b0-a8e1-7f3c9d205642")
        assertEquals(CommandType.MAINTENANCE_UPDATE_CHECK, command?.type)
    }

    @Test fun updateStageCommandParses() {
        val command = CommandParser.parse("//Shouter-UpdateStage id=8d2f6a31-4c79-45b0-a8e1-7f3c9d205643")
        assertEquals(CommandType.MAINTENANCE_UPDATE_STAGE, command?.type)
    }

    @Test fun maintenanceCommandsRejectArguments() {
        assertNull(CommandParser.parse("//Shouter-UpdateStage id=8d2f6a31-4c79-45b0-a8e1-7f3c9d205643 (https://attacker.invalid)"))
    }

    @Test fun maintenanceCommandDiagnosticsAreAcceptedWithoutPayload() {
        assertEquals(
            "accepted:MAINTENANCE_DIAGNOSTICS:8d2f6a31-4c79-45b0-a8e1-7f3c9d205641",
            CommandParser.diagnostic("//Shouter-Diagnostics id=8d2f6a31-4c79-45b0-a8e1-7f3c9d205641")
        )
    }

    @Test fun nonV4UuidIsRejected() {
        assertNull(CommandParser.parse("//Shouter-Diagnostics id=8d2f6a31-4c79-15b0-a8e1-7f3c9d205641"))
    }
}
