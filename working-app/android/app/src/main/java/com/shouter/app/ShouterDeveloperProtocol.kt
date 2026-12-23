package com.shouter.app

import java.time.Instant
import java.util.UUID

/** Separate protocol for the AI developer channel. Never feed these requests to CommandParser. */
internal object ShouterDeveloperProtocol {
    const val MAX_RESPONSE_CHARS = 6_000
    private const val MAX_SCAN_LINES = 500
    private const val MAX_REQUESTS_PER_SNAPSHOT = 8
    private val requestPattern = Regex(
        """^//Shouter-Dev id=([0-9a-fA-F]{8}-[0-9a-fA-F]{4}-4[0-9a-fA-F]{3}-[89aAbB][0-9a-fA-F]{3}-[0-9a-fA-F]{12}) command=([a-z_]{2,40})$"""
    )

    enum class Permission { READ, TEST, MODIFY }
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

    /**
     * Parse exact developer markers. Conflicting payloads sharing an ID are
     * rejected as a group. Reserved IDs are filtered before the execution
     * quota, so old visible markers cannot consume every available slot.
     */
    fun parseRequests(
        visibleText: String,
        reservedIds: Set<String> = emptySet()
    ): List<Request> {
        if (visibleText.isEmpty()) return emptyList()
        val grouped = visibleText.lineSequence()
            .take(MAX_SCAN_LINES)
            .mapNotNull { line ->
                val match = requestPattern.matchEntire(line.trim()) ?: return@mapNotNull null
                val id = match.groupValues[1].lowercase()
                val command = Command.fromWireName(match.groupValues[2]) ?: return@mapNotNull null
                val parsedId = runCatching { UUID.fromString(id) }.getOrNull()
                    ?: return@mapNotNull null
                if (parsedId.version() != 4 || parsedId.toString() != id) return@mapNotNull null
                Request(id, command)
            }
            .groupBy { it.id }

        return grouped.values.mapNotNull { occurrences ->
            val commands = occurrences.map { it.command }.distinct()
            if (commands.size == 1) occurrences.first() else null
        }
            .filterNot { it.id in reservedIds }
            .take(MAX_REQUESTS_PER_SNAPSHOT)
    }

    /** Select the next request not already reserved across monitor/process restarts. */
    fun firstUnreserved(requests: List<Request>, reservedIds: Set<String>): Request? =
        requests.firstOrNull { it.id !in reservedIds }

    /** Top-level status must not claim success when a diagnostic has no reliable target evidence. */
    fun statusFor(command: Command, data: Map<String, String>): Status = when (command) {
        Command.RUN_SELF_TEST -> if (data["result"] == "PASS") Status.OK else Status.FAIL
        Command.INSPECT_ACCESSIBILITY ->
            if (data["state"] == "UNKNOWN") Status.UNKNOWN else Status.OK
        Command.INSPECT_COMPOSER ->
            if (data["composer_state"] == "UNIQUE_CANDIDATE") Status.OK else Status.UNKNOWN
        Command.INSPECT_SEND ->
            if (data["send_state"] == "UNIQUE_CANDIDATE") Status.OK else Status.UNKNOWN
        Command.INSPECT_BROWSER ->
            if (data["live_host"] == null || data["live_host"] == "UNKNOWN") Status.UNKNOWN else Status.OK
        else -> Status.OK
    }

    /** JSON is deliberately string-valued and bounded so diagnostics cannot balloon chat context. */
    fun responseJson(
        request: Request,
        status: Status,
        data: Map<String, String> = emptyMap(),
        error: String? = null,
        capturedAt: String = Instant.now().toString()
    ): String {
        val safeData = data.entries.take(10).associate { entry ->
            entry.key.filterNot(Char::isISOControl).take(64) to
                entry.value.filterNot(Char::isISOControl).take(350)
        }
        val payload = buildString {
            append("{")
            append("\"request_id\":").append(jsonString(request.id)).append(",")
            append("\"command\":").append(jsonString(request.command.wireName)).append(",")
            append("\"status\":").append(jsonString(status.name)).append(",")
            append("\"captured_at\":").append(jsonString(capturedAt)).append(",")
            append("\"data\":{")
            safeData.entries.forEachIndexed { index, entry ->
                if (index > 0) append(",")
                append(jsonString(entry.key)).append(":").append(jsonString(entry.value))
            }
            append("}")
            if (error != null) append(",\"error\":").append(jsonString(error.filterNot(Char::isISOControl).take(350)))
            append("}")
        }
        return if (payload.length <= MAX_RESPONSE_CHARS) payload else {
            buildString {
                append("{\"request_id\":").append(jsonString(request.id))
                append(",\"command\":").append(jsonString(request.command.wireName))
                append(",\"status\":").append(jsonString(Status.UNKNOWN.name))
                append(",\"captured_at\":").append(jsonString(capturedAt))
                append(",\"data\":{},\"truncated\":true}")
            }
        }
    }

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

/** Bounded UUID ledger; callers persist completed responses separately when needed. */
internal class ShouterDeveloperRequestLedger(private val capacity: Int = 256) {
    private val requests = LinkedHashMap<String, String>()
    init { require(capacity > 0) }

    @Synchronized
    fun reserve(requestId: String): Boolean {
        if (requests.containsKey(requestId)) return false
        requests[requestId] = "IN_PROGRESS"
        trim()
        return true
    }

    @Synchronized
    fun complete(requestId: String, responseJson: String) {
        if (requests.containsKey(requestId)) {
            requests[requestId] = responseJson.take(ShouterDeveloperProtocol.MAX_RESPONSE_CHARS)
        }
    }

    @Synchronized
    fun cachedResponse(requestId: String): String? =
        requests[requestId]?.takeUnless { it == "IN_PROGRESS" }

    @Synchronized
    fun isInProgress(requestId: String): Boolean = requests[requestId] == "IN_PROGRESS"

    private fun trim() {
        while (requests.size > capacity) {
            val oldest = requests.keys.firstOrNull() ?: break
            requests.remove(oldest)
        }
    }
}
