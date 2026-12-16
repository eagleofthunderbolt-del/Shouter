package org.hei.shouter.core

/**
 * Minimal command-driven Shouter core.
 *
 * The Owner-defined literal Shouter commands are actionable only at the end
 * of a completed response. Platform adapters must establish generation completion
 * and terminal finality before invoking this parser; uncertainty must fail closed.
 * This module invents no alternate syntax and has no platform side effects.
 * Parsing is pure and has no persistence or platform side effects.
 */
enum class ShouterAction {
    REACTIVATE,
    NOTIFY_OWNER_PAUSE,
    NOTIFY_OWNER_CONTINUE
}

data class CommandDefinition(val token: String, val action: ShouterAction)

sealed class CommandParseResult {
    data class Recognized(
        val action: ShouterAction,
        val commandToken: String,
        val responseText: String
    ) : CommandParseResult()
    data object NoCommand : CommandParseResult()
    data class Rejected(val reason: String) : CommandParseResult()
}

class ShouterCommandParser(definitions: List<CommandDefinition>) {
    private val commands: List<CommandDefinition>

    init {
        require(definitions.isNotEmpty()) { "At least one configured command is required" }
        require(definitions.all { it.token.isNotBlank() && it.token == it.token.trim() }) {
            "Command tokens must be nonblank and have no surrounding whitespace"
        }
        require(definitions.map { it.token }.distinct().size == definitions.size) {
            "Command tokens must be unique"
        }
        commands = definitions.toList()
    }

    /** Only an exact configured token at response end is actionable. */
    fun parse(response: String): CommandParseResult {
        val candidate = response.trimEnd()
        if (candidate.isEmpty()) return CommandParseResult.NoCommand
        val matches = commands.filter { candidate.endsWith(it.token) }
        if (matches.isEmpty()) return CommandParseResult.NoCommand
        if (matches.size != 1) {
            return CommandParseResult.Rejected("Response matches multiple configured command tokens")
        }
        val command = matches.single()
        val tokenStart = candidate.length - command.token.length
        if (tokenStart > 0 && !candidate[tokenStart - 1].isWhitespace()) {
            return CommandParseResult.Rejected("Command token is not separated from response text")
        }
        return CommandParseResult.Recognized(
            action = command.action,
            commandToken = command.token,
            responseText = candidate.substring(0, tokenStart).trimEnd()
        )
    }
}
