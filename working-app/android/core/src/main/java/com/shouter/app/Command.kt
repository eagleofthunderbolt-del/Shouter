package com.shouter.app

enum class CommandType { IM_DEACTIVATING, NOTIFY_BUT_CONTINUE, NOTIFY_OWNER, MAINTENANCE_DIAGNOSTICS, MAINTENANCE_UPDATE_CHECK, MAINTENANCE_UPDATE_STAGE }

data class ShouterCommand(
    val type: CommandType,
    val id: String,
    val message: String? = null
)

object CommandParser {
    private val pattern = Regex(
        """^//Shouter-(ImDeactivating|NotifyButContinue|NotifyOwner|Diagnostics|UpdateCheck|UpdateStage)\\s+id=([0-9a-fA-F-]{36})(?:\\s+\\((.*)\\))?$"""
    )
    private val uuidV4 = Regex(
        """^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-4[0-9a-fA-F]{3}-[89abAB][0-9a-fA-F]{3}-[0-9a-fA-F]{12}$"""
    )

    fun parse(text: String): ShouterCommand? {
        val match = pattern.matchEntire(text.trim()) ?: return null
        val (name, rawId, message) = match.destructured
        if (!uuidV4.matches(rawId)) return null
        val type = when (name) {
            "ImDeactivating" -> CommandType.IM_DEACTIVATING
            "NotifyButContinue" -> CommandType.NOTIFY_BUT_CONTINUE
            "NotifyOwner" -> CommandType.NOTIFY_OWNER
            "Diagnostics" -> CommandType.MAINTENANCE_DIAGNOSTICS
            "UpdateCheck" -> CommandType.MAINTENANCE_UPDATE_CHECK
            "UpdateStage" -> CommandType.MAINTENANCE_UPDATE_STAGE
            else -> return null
        }
        val messageRequired = type == CommandType.NOTIFY_BUT_CONTINUE || type == CommandType.NOTIFY_OWNER
        if (!messageRequired && message.isNotEmpty()) return null
        if (messageRequired && message.isEmpty()) return null
        return ShouterCommand(type, rawId.lowercase(), message.ifEmpty { null })
    }

    /** Returns a privacy-safe explanation for diagnostics; never includes message text. */
    fun diagnostic(text: String): String {
        val line = text.trim()
        val match = pattern.matchEntire(line) ?: return "rejected:format"
        val (name, rawId, message) = match.destructured
        if (!uuidV4.matches(rawId)) return "rejected:uuid"
        val type = when (name) {
            "ImDeactivating" -> CommandType.IM_DEACTIVATING
            "NotifyButContinue" -> CommandType.NOTIFY_BUT_CONTINUE
            "NotifyOwner" -> CommandType.NOTIFY_OWNER
            "Diagnostics" -> CommandType.MAINTENANCE_DIAGNOSTICS
            "UpdateCheck" -> CommandType.MAINTENANCE_UPDATE_CHECK
            "UpdateStage" -> CommandType.MAINTENANCE_UPDATE_STAGE
            else -> return "rejected:type"
        }
        val messageRequired = type == CommandType.NOTIFY_BUT_CONTINUE || type == CommandType.NOTIFY_OWNER
        if (!messageRequired && message.isNotEmpty()) return "rejected:unexpected_message"
        if (messageRequired && message.isEmpty()) return "rejected:missing_message"
        return "accepted:${type.name}:${rawId.lowercase()}"
    }
}

/**
 * Parses command lines and builds privacy-safe marker diagnostics in one traversal.
 * Each result preserves the original pipeline's first-seen ordering and deduplication.
 *
 * Public because the browser monitor lives in the app module while command parsing
 * and this inspection helper live in the core module.
 */
data class BrowserCommandInspection(
    val markerDiagnostics: List<String>,
    val commands: List<ShouterCommand>
)

fun inspectBrowserCommands(text: String): BrowserCommandInspection {
    val markerDiagnostics = ArrayList<String>()
    val seenDiagnostics = HashSet<String>()
    val commands = ArrayList<ShouterCommand>()
    val seenCommandIds = HashSet<String>()

    for (line in text.lineSequence()) {
        if (line.contains("Shouter-", ignoreCase = true)) {
            val diagnostic = CommandParser.diagnostic(line)
            if (seenDiagnostics.add(diagnostic)) markerDiagnostics.add(diagnostic)
        }
        val command = CommandParser.parse(line)
        if (command != null && seenCommandIds.add(command.id)) commands.add(command)
    }

    return BrowserCommandInspection(markerDiagnostics, commands)
}
