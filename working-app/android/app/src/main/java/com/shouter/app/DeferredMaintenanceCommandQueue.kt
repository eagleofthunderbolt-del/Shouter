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
        return encoded.lineSequence().mapNotNull { line ->
            val parts = line.split('|')
            if (parts.size != 2 || !uuidV4.matches(parts[1])) return@mapNotNull null
            val type = runCatching { CommandType.valueOf(parts[0]) }.getOrNull()
                ?.takeIf { it in allowedTypes } ?: return@mapNotNull null
            ShouterCommand(type = type, id = parts[1])
        }.distinctBy { it.id }.toList()
    }

    fun add(encoded: String, command: ShouterCommand): String {
        if (command.type !in allowedTypes || !uuidV4.matches(command.id)) return encoded
        val commands = decode(encoded).filterNot { it.id == command.id } + command
        return commands.joinToString("\n") { "${it.type.name}|${it.id}" }
    }

    fun remove(encoded: String, commandId: String): String =
        decode(encoded).filterNot { it.id == commandId }
            .joinToString("\n") { "${it.type.name}|${it.id}" }
}
