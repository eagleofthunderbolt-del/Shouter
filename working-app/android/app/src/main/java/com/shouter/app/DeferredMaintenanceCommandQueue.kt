package com.shouter.app

/**
 * Durable, profile-local queue for maintenance commands that were observed but
 * could not start because another command still owned the browser recovery slot.
 *
 * Only fixed maintenance verbs and UUIDv4 identifiers are persisted. Notification
 * text and page content are never copied into this queue.
 */
internal object DeferredMaintenanceCommandQueue {
    private val allowedTypes = setOf(
        CommandType.MAINTENANCE_DIAGNOSTICS,
        CommandType.MAINTENANCE_UPDATE_CHECK,
        CommandType.MAINTENANCE_UPDATE_STAGE
    )
    private val uuidV4 = Regex("^[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$")

    fun decode(encoded: String): List<ShouterCommand> {
        if (encoded.isBlank()) return emptyList()
        val commands = ArrayList<ShouterCommand>()
        val seenIds = HashSet<String>()
        forEachValidCommand(encoded) { command ->
            if (seenIds.add(command.id)) commands.add(command)
        }
        return commands
    }

    fun add(encoded: String, command: ShouterCommand): String {
        if (command.type !in allowedTypes || !uuidV4.matches(command.id)) return encoded
        val result = StringBuilder(encoded.length + command.type.name.length + command.id.length + 1)
        val seenIds = HashSet<String>()
        forEachValidCommand(encoded) { existing ->
            if (existing.id != command.id && seenIds.add(existing.id)) {
                appendEncoded(result, existing)
            }
        }
        appendEncoded(result, command)
        return result.toString()
    }

    fun remove(encoded: String, commandId: String): String {
        if (encoded.isBlank()) return ""
        val result = StringBuilder(encoded.length)
        val seenIds = HashSet<String>()
        forEachValidCommand(encoded) { command ->
            if (command.id != commandId && seenIds.add(command.id)) {
                appendEncoded(result, command)
            }
        }
        return result.toString()
    }

    /**
     * Scan the persisted LF-delimited format without allocating a split list for
     * every command. Keep the same validation and first-occurrence semantics as
     * the previous lineSequence/split/distinctBy implementation.
     */
    private inline fun forEachValidCommand(
        encoded: String,
        action: (ShouterCommand) -> Unit
    ) {
        encoded.lineSequence().forEach { line ->
            val separator = line.indexOf('|')
            if (separator < 0 || separator != line.lastIndexOf('|')) return@forEach
            val type = runCatching { CommandType.valueOf(line.substring(0, separator)) }.getOrNull()
                ?.takeIf { it in allowedTypes } ?: return@forEach
            val id = line.substring(separator + 1)
            if (uuidV4.matches(id)) action(ShouterCommand(type = type, id = id))
        }
    }

    private fun appendEncoded(builder: StringBuilder, command: ShouterCommand) {
        if (builder.isNotEmpty()) builder.append('\\n')
        builder.append(command.type.name).append('|').append(command.id)
    }
}
