package org.hei.shouter.core

/**
 * Parses the Owner-approved command grammar from a supplied conversation-text snapshot.
 * A command must be a standalone, column-zero line beginning exactly with //Shouter-.
 * Nested blockquotes and fenced code are ignored; the reserved column-zero //Shouter- command line is active. No generation-completion gate or platform effects.
 */
enum class ShouterAction { INSERT_ACTIVATION_TEXT, NOTIFY_OWNER, NOTIFY_BUT_CONTINUE }

data class CommandDefinition(val token: String, val action: ShouterAction)

/**
 * Selects the newest assistant turn from the transcript labels exposed by
 * ChatGPT's accessibility tree. A page-wide tree is not one message: it
 * contains the entire visible conversation, including stale command lines.
 */
sealed class LatestAssistantMessageSelection {
    data class Ready(val text: String, val identity: String) : LatestAssistantMessageSelection()
    data object AwaitingAssistant : LatestAssistantMessageSelection()
    data object NoTranscriptMarkers : LatestAssistantMessageSelection()
}

object LatestAssistantMessageSelector {
    private const val USER_MARKER = "You said:"
    private const val ASSISTANT_MARKER = "ChatGPT said:"

    fun select(pageText: String): LatestAssistantMessageSelection {
        val userIndex = pageText.lastIndexOf(USER_MARKER)
        val assistantIndex = pageText.lastIndexOf(ASSISTANT_MARKER)
        if (userIndex < 0 && assistantIndex < 0) {
            return LatestAssistantMessageSelection.NoTranscriptMarkers
        }
        if (assistantIndex < 0 || userIndex > assistantIndex) {
            return LatestAssistantMessageSelection.AwaitingAssistant
        }

        val messageStart = assistantIndex + ASSISTANT_MARKER.length
        val nextUserIndex = pageText.indexOf(USER_MARKER, messageStart)
        val messageEnd = if (nextUserIndex >= 0) nextUserIndex else pageText.length
        val message = pageText.substring(messageStart, messageEnd).trim()
        val userPrompt = if (userIndex >= 0) {
            pageText.substring(userIndex + USER_MARKER.length, assistantIndex).trim()
        } else {
            ""
        }
        val assistantTurn = ASSISTANT_MARKER_COUNT.findAll(pageText).count()
        // Include the turn number so an identical command in a later turn is new,
        // while repeated one-second reads of the same visible message stay identical.
        val identity = "$assistantTurn\u0000$userPrompt\u0000$message"
        return LatestAssistantMessageSelection.Ready(message, identity)
    }

    private val ASSISTANT_MARKER_COUNT = Regex(Regex.escape(ASSISTANT_MARKER))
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

            if (line.startsWith("//Shouter-")) {
                // This exact single-prefix form is reserved command syntax, not ordinary quote prose.
                active += ActiveCommandLine(index, line)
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
