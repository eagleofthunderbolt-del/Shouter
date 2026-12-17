package org.hei.shouter.core

/**
 * Parses the Owner-approved command grammar from a supplied conversation-text snapshot.
 *
 * A command must be a standalone, column-zero line beginning exactly with
 * `> //Shouter-`. Ordinary blockquotes and fenced code are ignored. This
 * parser does not wait for generation completion and has no platform effects.
 */
enum class ShouterAction {
    INSERT_ACTIVATION_TEXT,
    NOTIFY_OWNER,
    NOTIFY_BUT_CONTINUE
}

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

    fun parse(response: String): CommandParseResult {
        val lines = response.split('\n')
        val activeLines = collectActiveCommandLines(lines)
        if (activeLines.isEmpty()) return CommandParseResult.NoCommand
        if (activeLines.size > 1) {
            return CommandParseResult.Rejected("Message contains multiple active command lines")
        }

        val active = activeLines.single()
        val commandText = active.text.removePrefix("> //").trimEnd()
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
     * The reserved command marker is itself a blockquote-looking prefix. It is
     * accepted only as a standalone paragraph, not as a continuation of an
     * ordinary quoted paragraph. Consecutive reserved command lines remain
     * separate active commands so ambiguity is detected.
     */
    private fun collectActiveCommandLines(lines: List<String>): List<ActiveCommandLine> {
        val active = mutableListOf<ActiveCommandLine>()
        var ordinaryBlockquoteParagraphActive = false
        var fenceCharacter: Char? = null
        var fenceLength = 0

        lines.forEachIndexed { index, line ->
            val trimmedForFence = line.dropWhile { it == ' ' }
            val leadingSpaces = line.length - trimmedForFence.length
            val fenceRun = trimmedForFence.takeWhile { it == '`' || it == '~' }
            val isFenceOpening = leadingSpaces <= 3 && fenceRun.length >= 3 &&
                (fenceRun.all { it == '`' } || fenceRun.all { it == '~' })

            if (fenceCharacter != null) {
                val closingRun = trimmedForFence.takeWhile { it == fenceCharacter }
                if (leadingSpaces <= 3 && closingRun.length >= fenceLength &&
                    trimmedForFence.drop(closingRun.length).isBlank()
                ) {
                    fenceCharacter = null
                    fenceLength = 0
                }
                return@forEachIndexed
            }

            if (isFenceOpening) {
                fenceCharacter = fenceRun.first()
                fenceLength = fenceRun.length
                return@forEachIndexed
            }

            if (line.isBlank()) {
                ordinaryBlockquoteParagraphActive = false
                return@forEachIndexed
            }

            if (line.startsWith("> //Shouter-")) {
                if (!ordinaryBlockquoteParagraphActive) {
                    active += ActiveCommandLine(index, line)
                }
                return@forEachIndexed
            }

            if (line.startsWith(">")) {
                ordinaryBlockquoteParagraphActive = true
                return@forEachIndexed
            }

            ordinaryBlockquoteParagraphActive = false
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
