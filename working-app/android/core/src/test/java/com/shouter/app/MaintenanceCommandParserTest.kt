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


class BrowserCommandInspectionTest {
    private fun legacyDiagnostics(text: String): List<String> =
        text.lineSequence()
            .filter { it.contains("Shouter-", ignoreCase = true) }
            .map { CommandParser.diagnostic(it) }
            .distinct()
            .toList()

    private fun legacyCommands(text: String): List<ShouterCommand> =
        text.lineSequence()
            .mapNotNull(CommandParser::parse)
            .distinctBy { it.id }
            .toList()

    @Test fun singlePassInspectionMatchesLegacyPipelines() {
        val text = listOf(
            "ordinary page text",
            "//Shouter-Diagnostics id=8d2f6a31-4c79-45b0-a8e1-7f3c9d205641",
            "embedded Shouter- marker is diagnostic-only",
            "//Shouter-NotifyOwner id=8d2f6a31-4c79-45b0-a8e1-7f3c9d205642 (private payload)",
            "//Shouter-Diagnostics id=8d2f6a31-4c79-45b0-a8e1-7f3c9d205641",
            "//Shouter-UpdateStage id=8d2f6a31-4c79-45b0-a8e1-7f3c9d205643 (unexpected)",
            "//shouter-Diagnostics id=8d2f6a31-4c79-45b0-a8e1-7f3c9d205644",
            "//Shouter-NotifyButContinue id=8d2f6a31-4c79-45b0-a8e1-7f3c9d205642 (another payload)",
            "",
            "//Shouter-ImDeactivating id=8d2f6a31-4c79-45b0-a8e1-7f3c9d205645"
        ).joinToString("\n")

        val actual = inspectBrowserCommands(text)
        assertEquals(legacyDiagnostics(text), actual.markerDiagnostics)
        assertEquals(legacyCommands(text), actual.commands)
    }

    @Test fun emptyAndMarkerFreeTextProducesEmptyResults() {
        for (text in listOf("", "ordinary text\nmore ordinary text", "\n\r\n")) {
            val actual = inspectBrowserCommands(text)
            assertEquals(emptyList<String>(), actual.markerDiagnostics)
            assertEquals(emptyList<ShouterCommand>(), actual.commands)
        }
    }

    @Test fun lineSeparatorAndDuplicateOrderingMatchesLegacyPipelines() {
        val text = "//Shouter-Diagnostics id=8d2f6a31-4c79-45b0-a8e1-7f3c9d205641\r" +
            "//Shouter-UpdateCheck id=8d2f6a31-4c79-45b0-a8e1-7f3c9d205642\r\n" +
            "//Shouter-Diagnostics id=8d2f6a31-4c79-45b0-a8e1-7f3c9d205641"
        val actual = inspectBrowserCommands(text)
        assertEquals(legacyDiagnostics(text), actual.markerDiagnostics)
        assertEquals(legacyCommands(text), actual.commands)
    }
}
