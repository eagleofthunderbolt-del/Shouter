package com.shouter.app.developer

import android.os.Bundle
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.shouter.app.BrowserPageModel
import com.shouter.app.ShouterDeveloperDiagnostics
import com.shouter.app.ShouterDeveloperProtocol
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.time.Instant
import java.util.UUID

/**
 * Native-only developer command runner.
 *
 * Example:
 * adb shell am instrument -w -e shouter_command run_self_test \
 *   com.shouter.app.test/androidx.test.runner.AndroidJUnitRunner
 *
 * Commands are supplied through instrumentation arguments, never parsed from
 * WebView/page text. Results are emitted as JSON in the shouter_result status
 * bundle. This class is test-only and is not packaged into the release APK.
 */
@RunWith(AndroidJUnit4::class)
class DeveloperInterfaceTest {
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val context get() = instrumentation.targetContext

    @Test
    fun dispatchRequestedCommandThroughProductionDiagnosticsProvider() {
        val args = InstrumentationRegistry.getArguments()
        val commandName = args.getString("shouter_command") ?: "run_self_test"
        val requestId = validRequestId(args.getString("request_id"))
        val browserId = args.getString("browser_id")
            ?.takeIf { it.matches(Regex("[A-Za-z0-9._-]{1,64}")) } ?: "instrumentation"
        val command = ShouterDeveloperProtocol.Command.fromWireName(commandName)
        val result = if (command == null) {
            envelope(requestId, commandName, "UNKNOWN", JSONObject().put("reason", "Unsupported developer command"))
        } else {
            val page = fixturePage()
            val (status, data) = ShouterDeveloperDiagnostics.inspect(context, browserId, page, command)
            val payload = JSONObject()
            data.forEach { (key, value) -> payload.put(key, value) }
            envelope(requestId, commandName, status.name, payload)
        }

        instrumentation.sendStatus(2, Bundle().apply { putString("shouter_result", result.toString()) })
        assertEquals(requestId, result.optString("request_id"))
        assertTrue("Developer response exceeded 32 KB", result.toString().length <= MAX_RESPONSE_CHARS)
        if (commandName == "run_self_test") {
            val data = result.optJSONObject("data")
            assertEquals("OK", result.optString("status"))
            assertEquals("PASS", data?.optString("result"))
            assertEquals("true", data?.optString("page_snapshot_fixture_schema_valid"))
            assertEquals(
                "native diagnostic provider, local app state, and supplied page-model schema only; no live target-app interaction",
                data?.optString("evidence_scope")
            )
        }
    }

    @Test
    fun productionDiagnosticsProviderAcceptsEveryDeclaredCommand() {
        val page = fixturePage()
        ShouterDeveloperProtocol.Command.values().forEach { command ->
            val (status, data) = ShouterDeveloperDiagnostics.inspect(context, "instrumentation", page, command)
            assertTrue("Missing diagnostic data for ${command.wireName}", data.isNotEmpty())
            assertTrue("Diagnostic payload too large for ${command.wireName}", data.entries.sumOf { it.key.length + it.value.length } <= MAX_RESPONSE_CHARS)
        }
    }

    @Test
    fun fixtureDoesNotPretendComposerOrSendIsAvailable() {
        val (composerStatus, composer) = ShouterDeveloperDiagnostics.inspect(
            context, "instrumentation", fixturePage(), ShouterDeveloperProtocol.Command.INSPECT_COMPOSER
        )
        val (sendStatus, send) = ShouterDeveloperDiagnostics.inspect(
            context, "instrumentation", fixturePage(), ShouterDeveloperProtocol.Command.INSPECT_SEND
        )
        assertEquals("NOT_FOUND", composer["composer_state"])
        assertEquals("NOT_FOUND", send["send_state"])
        assertEquals(ShouterDeveloperProtocol.Status.UNKNOWN, composerStatus)
        assertEquals(ShouterDeveloperProtocol.Status.UNKNOWN, sendStatus)
        assertEquals("false", send["send_is_clicked"])
    }

    private fun fixturePage() = BrowserPageModel(
        title = "Instrumentation fixture",
        url = "https://chatgpt.com/",
        visibleText = "",
        controls = emptyList(),
        contextDebug = "",
        documentReadyState = "complete",
        pageBusy = false,
        composerAudit = "fixture has no live controls"
    )

    private fun validRequestId(raw: String?): String =
        raw?.takeIf(ShouterDeveloperProtocol::isValidRequestId) ?: UUID.randomUUID().toString()

    private fun envelope(id: String, command: String, status: String, data: JSONObject) =
        JSONObject()
            .put("schema_version", 2)
            .put("request_id", id)
            .put("command", command)
            .put("captured_at", Instant.now().toString())
            .put("status", status)
            .put("evidence_source", "android_instrumentation_fixture")
            .put("data", data)

    companion object {
        private const val MAX_RESPONSE_CHARS = 32_000
    }
}
