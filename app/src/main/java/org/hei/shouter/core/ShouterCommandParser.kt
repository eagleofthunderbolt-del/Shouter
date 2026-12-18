package org.hei.shouter.core

/**
 * Parses the Owner-approved command grammar from a supplied conversation-text snapshot.
 * A command must be a standalone, column-zero line beginning exactly with //Shouter-.
 * Nested blockquotes and fenced code are ignored; the reserved column-zero //Shouter- command line is active. No generation-completion gate or platform effects.
 */
enum class ShouterAction { INSERT_ACTIVATION_TEXT, NOTIFY_OWNER, NOTIFY_BUT_CONTINUE }

data class CommandDefinition(val token: String, val action: ShouterAction)

/** Stable identity for the bottommost visible command occurrence. */
internal fun commandOccurrenceIdentity(snapshot: String, commandToken: String, payload: String?): String {
    val lines = snapshot.split('\n')
    val prefix = "//$commandToken"
    val activeLineIndex = lines.indexOfLast { raw ->
        val line = raw.trim().let { value ->
            if (value.length >= 2 && value.first() == '`' && value.last() == '`') value.substring(1, value.lastIndex).trim() else value
        }
        line.startsWith(prefix) && (line.length == prefix.length || line.getOrNull(prefix.length)?.isWhitespace() == true)
    }
    val context = if (activeLineIndex >= 0) lines.take(activeLineIndex).joinToString("\n").takeLast(240).trim() else ""
    return commandToken + "\u0000" + (payload ?: "") + "\u0000" + context
}

internal enum class CommandOccurrenceDisposition {
    NEW,
    ALREADY_PENDING,
    ALREADY_CONSUMED
}

/** Pending work takes precedence so a scheduled command is never mislabeled as consumed. */
internal fun classifyCommandOccurrence(
    identity: String,
    lastConsumedIdentity: String?,
    pendingIdentity: String?
): CommandOccurrenceDisposition = when {
    pendingIdentity == identity -> CommandOccurrenceDisposition.ALREADY_PENDING
    lastConsumedIdentity == identity -> CommandOccurrenceDisposition.ALREADY_CONSUMED
    else -> CommandOccurrenceDisposition.NEW
}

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

    /** Parses only the visually last active command line in the supplied window snapshot. */
    fun parseBottommost(response: String): CommandParseResult {
        val lines = response.split('\n')
        val active = collectActiveCommandLines(lines).lastOrNull()
            ?: return CommandParseResult.NoCommand
        return parseSelectedLine(lines, active)
    }

    fun parse(response: String): CommandParseResult {
        val lines = response.split('\n')
        val activeLines = collectActiveCommandLines(lines)
        if (activeLines.isEmpty()) return CommandParseResult.NoCommand
        if (activeLines.size > 1) {
            return CommandParseResult.Rejected("Message contains multiple active command lines")
        }
        return parseSelectedLine(lines, activeLines.single())
    }

    private fun parseSelectedLine(lines: List<String>, active: ActiveCommandLine): CommandParseResult {
        val commandText = active.text.removePrefix("//").trimEnd()
        val matches = commands.filter { candidate ->
            commandText == candidate.token ||
                (commandText.startsWith(candidate.token) &&
                    commandText.getOrNull(candidate.token.length)?.isWhitespace() == true)
        }
        if (matches.isEmpty()) return CommandParseResult.Rejected("Unknown Shouter command")
        if (matches.size != 1) {
            return CommandParseResult.Rejected("Command line matches multiple configured tokens")
        }

        val command = matches.single()
        val suffix = commandText.removePrefix(command.token)
        val payload = when (command.action) {
            ShouterAction.INSERT_ACTIVATION_TEXT -> {
                if (suffix.isNotBlank()) {
                    return CommandParseResult.Rejected("Activation command does not accept a payload")
                }
                null
            }
            ShouterAction.NOTIFY_OWNER,
            ShouterAction.NOTIFY_BUT_CONTINUE -> parseParenthesizedPayload(suffix)
                ?: return CommandParseResult.Rejected(
                    "Notification command requires one balanced, non-empty parenthesized payload"
                )
        }

        val responseText = lines.filterIndexed { index, _ -> index != active.index }
            .joinToString("\n").trim()
        return CommandParseResult.Recognized(
            action = command.action,
            commandToken = command.token,
            responseText = responseText,
            payload = payload
        )
    }

    /**
     * The reserved column-zero //Shouter- marker is active; Markdown blockquotes and fenced code are ignored.
     * Nested blockquotes and fenced code are not active command lines.
     * CRLF input is normalized per line before fence matching.
     */
    private fun collectActiveCommandLines(lines: List<String>): List<ActiveCommandLine> {
        val active = mutableListOf<ActiveCommandLine>()
        var fenceCharacter: Char? = null
        var fenceLength = 0
        val openingFence = Regex("^ {0,3}([\\x60]{3,}|~{3,})(.*)$")
        val closingFence = Regex("^ {0,3}([\\x60]{3,}|~{3,})[ \\t]*$")

        for ((index, rawLine) in lines.withIndex()) {
            // Remove the actual carriage-return character used by CRLF files.
            val line = rawLine.removeSuffix("\r")
            if (fenceCharacter != null) {
                val closingMatch = closingFence.matchEntire(line)
                if (closingMatch != null) {
                    val marker = closingMatch.groupValues[1]
                    if (marker.first() == fenceCharacter && marker.length >= fenceLength) {
                        fenceCharacter = null
                        fenceLength = 0
                    }
                }
                continue
            }

            val openingMatch = openingFence.matchEntire(line)
            if (openingMatch != null) {
                val marker = openingMatch.groupValues[1]
                val infoString = openingMatch.groupValues[2]
                if (marker.first().code != 96 || 96.toChar() !in infoString) {
                    fenceCharacter = marker.first()
                    fenceLength = marker.length
                }
                continue
            }

            val commandLine = when {
                line.startsWith("//Shouter-") -> line
                line.length >= 2 && line.first() == 96.toChar() && line.last() == 96.toChar() ->
                    line.substring(1, line.lastIndex).takeIf { it.startsWith("//Shouter-") }
                else -> null
            }
            if (commandLine != null) {
                // Commands are active regardless of transcript speaker. Some clients
                // expose a whole command line with Markdown inline-code delimiters.
                active += ActiveCommandLine(index, commandLine)
                continue
            }

            // All other blockquote-looking lines, including nested > > commands, are ordinary text.
            if (line.startsWith(">")) continue
        }
        return active
    }

    /** Returns the payload only when the entire suffix is one balanced (...) value. */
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
            if (escaped) {
                escaped = false
                continue
            }
            if (character == '\\') {
                escaped = true
                continue
            }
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
        val payload = value.substring(1, closingIndex)
        return payload.takeIf { it.isNotBlank() }
    }
}
