package com.shouter.app

import java.time.Instant
import java.util.UUID

/** Typed protocol for native-only developer diagnostics. Page text is not an input channel. */
internal object ShouterDeveloperProtocol {
    const val MAX_RESPONSE_CHARS = 6_000

    enum class Permission { READ, TEST }
    enum class Command(val wireName: String, val permission: Permission) {
        FULL_STATUS("full_status", Permission.READ),
        INSPECT_BROWSER("inspect_browser", Permission.READ),
        INSPECT_ACCESSIBILITY("inspect_accessibility", Permission.READ),
        INSPECT_COMPOSER("inspect_composer", Permission.READ),
        INSPECT_SEND("inspect_send", Permission.READ),
        INSPECT_MEMORY("inspect_memory", Permission.READ),
        INSPECT_LOGS("inspect_logs", Permission.READ),
        RUN_SELF_TEST("run_self_test", Permission.TEST);

        companion object {
            fun fromWireName(value: String): Command? = values().firstOrNull { it.wireName == value }
        }
    }

    enum class Status { OK, FAIL, UNKNOWN }
    data class Request(val id: String, val command: Command)

    fun isValidRequestId(value: String): Boolean {
        val parsed = runCatching { UUID.fromString(value) }.getOrNull() ?: return false
        return parsed.version() == 4 && parsed.toString() == value
    }

    /** Unknown evidence must never be upgraded to success. */
    fun statusFor(command: Command, data: Map<String, String>): Status = when (command) {
        Command.RUN_SELF_TEST -> if (data["result"] == "PASS") Status.OK else Status.FAIL
        Command.INSPECT_ACCESSIBILITY -> if (data.containsKey("service_enabled_in_android_settings")) Status.OK else Status.UNKNOWN
        Command.INSPECT_COMPOSER -> if (data["composer_state"] == "UNIQUE_CANDIDATE") Status.OK else Status.UNKNOWN
        Command.INSPECT_SEND -> if (data["send_state"] == "UNIQUE_CANDIDATE") Status.OK else Status.UNKNOWN
        Command.INSPECT_BROWSER -> if (!data["live_host"].isNullOrBlank() && data["live_host"] != "UNKNOWN") Status.OK else Status.UNKNOWN
        Command.FULL_STATUS -> if (!data["package_name"].isNullOrBlank()) Status.OK else Status.UNKNOWN
        Command.INSPECT_MEMORY -> if ((data["system_total_bytes"]?.toLongOrNull() ?: 0L) > 0L) Status.OK else Status.UNKNOWN
        Command.INSPECT_LOGS -> if (data["entry_count"] != null && data["chat_content_included"] == "false") Status.OK else Status.UNKNOWN
    }

    /** One bounded JSON envelope for unit and instrumentation paths. */
    fun responseJson(
        requestId: String,
        commandName: String,
        status: Status,
        data: Map<String, String> = emptyMap(),
        evidenceSource: String = "android_instrumentation_fixture",
        error: String? = null,
        capturedAt: String = Instant.now().toString()
    ): String {
        val safeRequestId = requestId.filterNot(Char::isISOControl).take(64)
        val safeCommandName = commandName.filterNot(Char::isISOControl).take(64)
        val safeCapturedAt = capturedAt.filterNot(Char::isISOControl).take(64)
        val safeEvidenceSource = evidenceSource.filterNot(Char::isISOControl).take(80)
        val safeData = data.entries.take(10).associate { entry ->
            entry.key.filterNot(Char::isISOControl).take(64) to
                entry.value.filterNot(Char::isISOControl).take(350)
        }
        val payload = buildString {
            append("{")
            append("\"schema_version\":2,")
            append("\"request_id\":").append(jsonString(safeRequestId)).append(",")
            append("\"command\":").append(jsonString(safeCommandName)).append(",")
            append("\"captured_at\":").append(jsonString(safeCapturedAt)).append(",")
            append("\"status\":").append(jsonString(status.name)).append(",")
            append("\"evidence_source\":").append(jsonString(safeEvidenceSource)).append(",")
            append("\"data\":{")
            safeData.entries.forEachIndexed { index, entry ->
                if (index > 0) append(",")
                append(jsonString(entry.key)).append(":").append(jsonString(entry.value))
            }
            append("}")
            if (error != null) append(",\"error\":").append(jsonString(error.filterNot(Char::isISOControl).take(350)))
            append("}")
        }
        return if (payload.length <= MAX_RESPONSE_CHARS) payload else buildString {
            append("{")
            append("\"schema_version\":2,")
            append("\"request_id\":").append(jsonString(safeRequestId)).append(",")
            append("\"command\":").append(jsonString(safeCommandName)).append(",")
            append("\"captured_at\":").append(jsonString(safeCapturedAt)).append(",")
            append("\"status\":\"UNKNOWN\",")
            append("\"evidence_source\":").append(jsonString(safeEvidenceSource)).append(",")
            append("\"data\":{},\"truncated\":true}")
        }
    }

    fun responseJson(
        request: Request,
        status: Status,
        data: Map<String, String> = emptyMap(),
        error: String? = null,
        capturedAt: String = Instant.now().toString()
    ): String = responseJson(
        requestId = request.id,
        commandName = request.command.wireName,
        status = status,
        data = data,
        evidenceSource = "android_instrumentation_fixture",
        error = error,
        capturedAt = capturedAt
    )

    private fun jsonString(value: String): String = buildString {
        append('"')
        value.forEach { char ->
            when (char) {
                '"' -> append("\\\"")
                '\\' -> append("\\\\")
                '\b' -> append("\\b")
                '\u000C' -> append("\\f")
                '\n' -> append("\\n")
                '\r' -> append("\\r")
                '\t' -> append("\\t")
                else -> if (char.code < 0x20) append("\\u%04x".format(char.code)) else append(char)
            }
        }
        append('"')
    }
}
