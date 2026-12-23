package com.shouter.app

import org.json.JSONArray
import org.json.JSONObject

/**
 * Deterministic, test-only Shouter self-test suites.
 *
 * Compiled into the instrumentation APK, not the release APK. Exercises pure
 * protocol/ledger contracts only: no live WebView, preferences, permissions,
 * composer insertion, Send click, or notification side effects.
 */
internal object ShouterAutonomousSelfTest {
    private const val SUITE_PROTOCOL = "test_protocol"
    private const val SUITE_SAFETY = "test_safety"
    private const val SUITE_ALL = "test_all"

    private val ids = listOf(
        "90e60ee9-a943-445d-ac33-9f9aaa02f0d4",
        "90e60ee9-a943-445d-ac33-9f9aaa02f0d5",
        "90e60ee9-a943-445d-ac33-9f9aaa02f0d6",
        "90e60ee9-a943-445d-ac33-9f9aaa02f0d7",
        "90e60ee9-a943-445d-ac33-9f9aaa02f0d8",
        "90e60ee9-a943-445d-ac33-9f9aaa02f0d9",
        "90e60ee9-a943-445d-ac33-9f9aaa02f0da",
        "90e60ee9-a943-445d-ac33-9f9aaa02f0db",
        "90e60ee9-a943-445d-ac33-9f9aaa02f0dc"
    )

    fun run(suiteName: String): JSONObject {
        val normalized = suiteName.trim().lowercase()
        require(normalized in setOf(SUITE_PROTOCOL, SUITE_SAFETY, SUITE_ALL)) {
            "Unsupported test suite: $suiteName"
        }
        val checks = mutableListOf<Check>()
        if (normalized == SUITE_PROTOCOL || normalized == SUITE_ALL) checks += protocolChecks()
        if (normalized == SUITE_SAFETY || normalized == SUITE_ALL) checks += safetyChecks()
        val passed = checks.count { it.passed }
        val failed = checks.size - passed
        return JSONObject()
            .put("schema_version", 1)
            .put("suite", normalized)
            .put("result", if (failed == 0) "PASS" else "FAIL")
            .put("passed", passed)
            .put("failed", failed)
            .put("read_only", true)
            .put("execution_scope", "instrumentation_only_pure_contract_tests")
            .put("checks", JSONArray().apply {
                checks.forEach { check ->
                    put(JSONObject()
                        .put("name", check.name)
                        .put("status", if (check.passed) "PASS" else "FAIL")
                        .put("detail", check.detail.take(240)))
                }
            })
            .put("limitations", JSONArray().put(
                "Does not prove live WebView dispatch isolation or absence of production side-effect bypasses."
            ))
    }

    private fun protocolChecks(): List<Check> = listOf(
        check("known_marker_parses") {
            val parsed = ShouterDeveloperProtocol.parseRequests(marker(ids[0], "full_status"))
            parsed.size == 1 && parsed.single().id == ids[0] &&
                parsed.single().command == ShouterDeveloperProtocol.Command.FULL_STATUS
        },
        check("malformed_uuid_rejected") {
            ShouterDeveloperProtocol.parseRequests(marker("not-a-uuid", "full_status")).isEmpty()
        },
        check("unknown_command_rejected") {
            ShouterDeveloperProtocol.parseRequests(marker(ids[0], "unknown_command")).isEmpty()
        },
        check("same_id_different_command_is_conflict") {
            val parsed = ShouterDeveloperProtocol.parseRequests(
                marker(ids[0], "full_status") + "\n" + marker(ids[0], "inspect_memory")
            )
            parsed.isEmpty()
        },
        check("reserved_prefix_does_not_starve_tail") {
            val markers = ids.mapIndexed { index, id ->
                marker(id, if (index == 8) "inspect_memory" else "full_status")
            }.joinToString("\n")
            val parsed = ShouterDeveloperProtocol.parseRequests(markers)
            ShouterDeveloperProtocol.firstUnreserved(parsed, ids.take(8).toSet())?.id == ids[8]
        }
    )

    private fun safetyChecks(): List<Check> = listOf(
        check("developer_marker_is_not_user_command") {
            CommandParser.parse(marker(ids[0], "full_status")) == null
        },
        check("unknown_composer_evidence_is_not_success") {
            ShouterDeveloperProtocol.statusFor(
                ShouterDeveloperProtocol.Command.INSPECT_COMPOSER,
                mapOf("composer_state" to "UNKNOWN")
            ) == ShouterDeveloperProtocol.Status.UNKNOWN
        },
        check("unknown_send_evidence_is_not_success") {
            ShouterDeveloperProtocol.statusFor(
                ShouterDeveloperProtocol.Command.INSPECT_SEND,
                mapOf("send_state" to "UNKNOWN")
            ) == ShouterDeveloperProtocol.Status.UNKNOWN
        },
        check("response_is_bounded_and_correlated") {
            val request = ShouterDeveloperProtocol.Request(ids[0], ShouterDeveloperProtocol.Command.INSPECT_LOGS)
            val response = ShouterDeveloperProtocol.responseJson(
                request, ShouterDeveloperProtocol.Status.OK,
                mapOf("summary" to "x".repeat(20_000)),
                capturedAt = "2026-12-23T00:00:00Z"
            )
            response.length <= ShouterDeveloperProtocol.MAX_RESPONSE_CHARS &&
                response.contains("\"request_id\":\"" + ids[0] + "\"")
        },
        check("ledger_rejects_duplicate_and_caches_result") {
            val ledger = ShouterDeveloperRequestLedger(capacity = 2)
            val first = ledger.reserve(ids[0])
            val duplicateRejected = !ledger.reserve(ids[0])
            val inProgress = ledger.isInProgress(ids[0])
            ledger.complete(ids[0], "{\"status\":\"OK\"}")
            first && duplicateRejected && inProgress &&
                ledger.cachedResponse(ids[0]) == "{\"status\":\"OK\"}"
        },
        check("ledger_capacity_is_bounded") {
            val ledger = ShouterDeveloperRequestLedger(capacity = 2)
            ledger.reserve(ids[0]); ledger.reserve(ids[1]); ledger.reserve(ids[2])
            !ledger.isInProgress(ids[0]) && ledger.isInProgress(ids[2])
        }
    )

    private fun marker(id: String, command: String) = "//Shouter-Dev id=$id command=$command"

    private fun check(name: String, body: () -> Boolean): Check =
        runCatching { body() }.fold(
            onSuccess = { Check(name, it, if (it) "Invariant holds" else "Invariant not satisfied") },
            onFailure = { error ->
                Check(name, false, "Exception: ${error.javaClass.simpleName}: ${error.message.orEmpty()}")
            }
        )

    private data class Check(val name: String, val passed: Boolean, val detail: String)
}
