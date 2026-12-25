package com.shouter.app

enum class CommandType { DIAGNOSTICS, IM_DEACTIVATING, NOTIFY_BUT_CONTINUE, NOTIFY_OWNER }

data class ShouterCommand(
    val type: CommandType,
    val id: String,
    val message: String? = null
)

object CommandParser {
    private val pattern = Regex(
        """^//Shouter-(Diagnostics|ImDeactivating|NotifyButContinue|NotifyOwner)\s+id=([0-9a-fA-F-]{36})(?:\s+\((.*)\))?$"""
    )
    private val uuidV4 = Regex(
        """^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-4[0-9a-fA-F]{3}-[89abAB][0-9a-fA-F]{3}-[0-9a-fA-F]{12}$"""
    )

    fun parse(text: String): ShouterCommand? {
        val match = pattern.matchEntire(text.trim()) ?: return null
        val (name, rawId, message) = match.destructured
        if (!uuidV4.matches(rawId)) return null
        val type = when (name) {
            "Diagnostics" -> CommandType.DIAGNOSTICS
            "ImDeactivating" -> CommandType.IM_DEACTIVATING
            "NotifyButContinue" -> CommandType.NOTIFY_BUT_CONTINUE
            "NotifyOwner" -> CommandType.NOTIFY_OWNER
            else -> return null
        }
        if (type in setOf(CommandType.IM_DEACTIVATING, CommandType.DIAGNOSTICS) && message.isNotEmpty()) return null
        if (type !in setOf(CommandType.IM_DEACTIVATING, CommandType.DIAGNOSTICS) && message.isEmpty()) return null
        return ShouterCommand(type, rawId.lowercase(), message.ifEmpty { null })
    }

    /** Returns a privacy-safe explanation for diagnostics; never includes message text. */
    fun diagnostic(text: String): String {
        val line = text.trim()
        val match = pattern.matchEntire(line) ?: return "rejected:format"
        val (name, rawId, message) = match.destructured
        if (!uuidV4.matches(rawId)) return "rejected:uuid"
        val type = when (name) {
            "Diagnostics" -> CommandType.DIAGNOSTICS
            "ImDeactivating" -> CommandType.IM_DEACTIVATING
            "NotifyButContinue" -> CommandType.NOTIFY_BUT_CONTINUE
            "NotifyOwner" -> CommandType.NOTIFY_OWNER
            else -> return "rejected:type"
        }
        if (type in setOf(CommandType.IM_DEACTIVATING, CommandType.DIAGNOSTICS) && message.isNotEmpty()) return "rejected:unexpected_message"
        if (type !in setOf(CommandType.IM_DEACTIVATING, CommandType.DIAGNOSTICS) && message.isEmpty()) return "rejected:missing_message"
        return "accepted:${type.name}:${rawId.lowercase()}"
    }
}
