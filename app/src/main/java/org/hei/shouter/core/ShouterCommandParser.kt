package org.hei.shouter.core

/** Structured Shouter command grammar. Commands are final standalone lines. */
enum class ShouterAction { INSERT_ACTIVATION_TEXT, NOTIFY_OWNER, NOTIFY_BUT_CONTINUE }

data class CommandDefinition(val token: String, val action: ShouterAction)

sealed class CommandParseResult {
    data class Recognized(
        val action: ShouterAction,
        val commandToken: String,
        val responseText: String,
        val payload: String? = null
    ) : CommandParseResult()
    data object NoCommand : CommandParseResult()
    data class Rejected(val reason: String) : CommandParseResult()
}

class ShouterCommandParser(definitions: List<CommandDefinition>) {
    private data class ActiveCommandLine(val index: Int, val text: String)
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

    /** Window snapshots may contain older commands; only the last active command is considered. */
    fun parseBottommost(response: String): CommandParseResult {
        val lines = response.split('\n')
        val active = collectActiveCommandLines(lines).lastOrNull()
            ?: return CommandParseResult.NoCommand
        return parseSelectedLine(lines, active, requireTerminal = false)
    }

    /** Parses one assistant response. Any prose after a command invalidates it. */
    fun parse(response: String): CommandParseResult {
        val lines = response.split('\n')
        val activeLines = collectActiveCommandLines(lines)
        if (activeLines.isEmpty()) return CommandParseResult.NoCommand
        if (activeLines.size > 1) {
            return CommandParseResult.Rejected("Message contains multiple active command lines")
        }
        return parseSelectedLine(lines, activeLines.single(), requireTerminal = true)
    }

    private fun parseSelectedLine(lines: List<String>, active: ActiveCommandLine, requireTerminal: Boolean): CommandParseResult {
        if (requireTerminal && lines.drop(active.index + 1).any { it.isNotBlank() }) {
            return CommandParseResult.Rejected("Command must be the final non-whitespace content")
        }
        val commandText = active.text.removePrefix("//").trimEnd()
        val matches = commands.filter { candidate ->
            commandText == candidate.token ||
                (commandText.startsWith(candidate.token) &&
                    commandText.getOrNull(candidate.token.length)?.isWhitespace() == true)
        }
        if (matches.isEmpty()) return CommandParseResult.Rejected("Unknown Shouter command")
        if (matches.size != 1) return CommandParseResult.Rejected("Command line matches multiple configured tokens")

        val command = matches.single()
        val suffix = commandText.removePrefix(command.token)
        val payload = when (command.action) {
            ShouterAction.INSERT_ACTIVATION_TEXT -> {
                if (suffix.isNotBlank()) return CommandParseResult.Rejected("Activation command does not accept a payload")
                null
            }
            ShouterAction.NOTIFY_OWNER,
            ShouterAction.NOTIFY_BUT_CONTINUE -> parseParenthesizedPayload(suffix)
                ?: return CommandParseResult.Rejected(
                    "Notification command requires one balanced, non-empty parenthesized payload"
                )
        }
        val responseText = lines.take(active.index).joinToString("\n").trim()
        return CommandParseResult.Recognized(command.action, command.token, responseText, payload)
    }

    /** Only column-zero //Shouter- lines outside Markdown fences and blockquotes are active. */
    private fun collectActiveCommandLines(lines: List<String>): List<ActiveCommandLine> {
        val active = mutableListOf<ActiveCommandLine>()
        var fenceCharacter: Char? = null
        var fenceLength = 0
        val openingFence = Regex("^ {0,3}(`{3,}|~{3,})(.*)$")
        val closingFence = Regex("^ {0,3}(`{3,}|~{3,})[ \\t]*$")
        for ((index, rawLine) in lines.withIndex()) {
            val line = rawLine.removeSuffix("\r")
            if (fenceCharacter != null) {
                val close = closingFence.matchEntire(line)
                if (close != null) {
                    val marker = close.groupValues[1]
                    if (marker.first() == fenceCharacter && marker.length >= fenceLength) {
                        fenceCharacter = null
                        fenceLength = 0
                    }
                }
                continue
            }
            val opening = openingFence.matchEntire(line)
            if (opening != null) {
                val marker = opening.groupValues[1]
                val info = opening.groupValues[2]
                if (marker.first() != '`' || '`' !in info) {
                    fenceCharacter = marker.first()
                    fenceLength = marker.length
                }
                continue
            }
            if (line.startsWith(">")) continue
            if (line.startsWith("//Shouter-")) active += ActiveCommandLine(index, line)
        }
        return active
    }

    /** Parses a single balanced parenthesized payload, allowing nested parentheses and escapes. */
    private fun parseParenthesizedPayload(suffix: String): String? {
        if (suffix.length < 3 || !suffix.first().isWhitespace()) return null
        val value = suffix.trimStart()
        if (!value.startsWith("(")) return null
        var depth = 0
        var escaped = false
        var closingIndex = -1
        for (index in value.indices) {
            val character = value[index]
            if (closingIndex >= 0) {
                if (!character.isWhitespace()) return null
                continue
            }
            if (escaped) { escaped = false; continue }
            if (character == '\\') { escaped = true; continue }
            when (character) {
                '(' -> depth++
                ')' -> {
                    depth--
                    if (depth < 0) return null
                    if (depth == 0) closingIndex = index
                }
            }
        }
        if (closingIndex < 0 || depth != 0 || escaped) return null
        return value.substring(1, closingIndex).takeIf { it.isNotBlank() }
    }
}
