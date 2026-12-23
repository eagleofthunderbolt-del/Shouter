package com.shouter.app

import java.util.UUID

/**
 * Isolated request contract for Shouter's developer diagnostics.
 *
 * This class deliberately contains no Android/browser bridge and is not used by
 * the normal user-command parser. Transport must be provided by a dedicated,
 * Shouter-owned surface with a strict origin allowlist.
 */
object DeveloperCommandProtocol {
    const val MAX_RECENT_REQUESTS = 256
    const val MAX_RESPONSE_BYTES = 16 * 1024

    enum class Permission { READ, TEST, MODIFY }
    enum class Status { OK, FAIL, UNKNOWN }

    enum class Command(val wireName: String, val minimumPermission: Permission) {
        FULL_STATUS("full_status", Permission.READ),
        INSPECT_BROWSER("inspect_browser", Permission.READ),
        INSPECT_ACCESSIBILITY("inspect_accessibility", Permission.READ),
        INSPECT_COMPOSER("inspect_composer", Permission.READ),
        INSPECT_SEND("inspect_send", Permission.READ),
        INSPECT_MEMORY("inspect_memory", Permission.READ),
        INSPECT_LOGS("inspect_logs", Permission.READ),
        RUN_SELF_TEST("run_self_test", Permission.TEST);

        companion object {
            fun fromWireName(value: String): Command? =
                entries.firstOrNull { it.wireName == value }
        }
    }

    data class Request(
        val requestId: String,
        val command: Command,
        val issuedAtEpochMs: Long,
        val permission: Permission
    )

    data class Response(
        val requestId: String,
        val capturedAtEpochMs: Long,
        val status: Status,
        val payload: Map<String, String> = emptyMap(),
        val errorCode: String? = null
    )

    sealed interface Validation {
        data class Accepted(val request: Request) : Validation
        data class Rejected(val reason: String) : Validation
    }

    private val recentIds = LinkedHashSet<String>()
    private val requestLine = Regex(
        """^\\s*//Shouter-Dev id=([0-9a-fA-F-]{36}) command=([a-z_]+) issued_at=(\\d+) permission=(READ|TEST|MODIFY)\\s*$"""
    )

    fun parseRequestLine(line: String, nowEpochMs: Long): Validation {
        val match = requestLine.matchEntire(line)
            ?: return Validation.Rejected("INVALID_REQUEST_FORMAT")
        val issuedAt = match.groupValues[3].toLongOrNull()
            ?: return Validation.Rejected("INVALID_TIMESTAMP")
        return validateAndReserve(
            requestId = match.groupValues[1].lowercase(),
            commandName = match.groupValues[2],
            issuedAtEpochMs = issuedAt,
            permissionName = match.groupValues[4],
            nowEpochMs = nowEpochMs
        )
    }

    @Synchronized
    fun validateAndReserve(
        requestId: String,
        commandName: String,
        issuedAtEpochMs: Long,
        permissionName: String,
        nowEpochMs: Long,
        maxClockSkewMs: Long = 5 * 60 * 1000L
    ): Validation {
        val id = try { UUID.fromString(requestId) } catch (_: IllegalArgumentException) {
            return Validation.Rejected("INVALID_REQUEST_ID")
        }
        if (id.version() != 4 || id.toString() != requestId.lowercase()) {
            return Validation.Rejected("INVALID_REQUEST_ID")
        }
        val command = Command.fromWireName(commandName)
            ?: return Validation.Rejected("UNKNOWN_COMMAND")
        val permission = Permission.entries.firstOrNull {
            it.name.equals(permissionName, ignoreCase = true)
        } ?: return Validation.Rejected("INVALID_PERMISSION")
        if (permission.ordinal < command.minimumPermission.ordinal) {
            return Validation.Rejected("INSUFFICIENT_PERMISSION")
        }
        if (issuedAtEpochMs <= 0L || kotlin.math.abs(nowEpochMs - issuedAtEpochMs) > maxClockSkewMs) {
            return Validation.Rejected("REQUEST_EXPIRED")
        }
        if (!recentIds.add(requestId)) return Validation.Rejected("DUPLICATE_REQUEST")
        while (recentIds.size > MAX_RECENT_REQUESTS) {
            recentIds.remove(recentIds.first())
        }
        return Validation.Accepted(Request(requestId, command, issuedAtEpochMs, permission))
    }

    @Synchronized
    fun clearRecentRequestsForTest() {
        recentIds.clear()
    }

    fun bounded(response: Response): Response {
        val safePayload = linkedMapOf<String, String>()
        var remaining = MAX_RESPONSE_BYTES
        fun utf8Size(value: String) = value.toByteArray(Charsets.UTF_8).size
        fun truncateUtf8(value: String, maxBytes: Int): String {
            if (maxBytes <= 0) return ""
            val out = StringBuilder()
            var used = 0
            for (character in value) {
                val next = character.toString()
                val size = utf8Size(next)
                if (used + size > maxBytes) break
                out.append(character)
                used += size
            }
            return out.toString()
        }
        for ((key, rawValue) in response.payload) {
            if (remaining <= 0) break
            val safeKey = key.filterNot(Char::isISOControl).take(80)
            if (safeKey.isBlank()) continue
            val keyBytes = utf8Size(safeKey)
            if (keyBytes >= remaining) break
            val safeValue = truncateUtf8(
                rawValue.filterNot(Char::isISOControl),
                minOf(2048, remaining - keyBytes)
            )
            val cost = keyBytes + utf8Size(safeValue)
            safePayload[safeKey] = safeValue
            remaining -= cost
        }
        return response.copy(
            payload = safePayload,
            errorCode = response.errorCode?.filterNot(Char::isISOControl)?.take(80)
        )
    }
}
