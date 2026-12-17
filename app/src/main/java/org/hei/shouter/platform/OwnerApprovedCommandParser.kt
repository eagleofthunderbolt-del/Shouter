package org.hei.shouter.platform

/** Parsed command from one complete accessibility text snapshot. */
enum class OwnerCommand { INSERT_ACTIVATION_TEXT, NOTIFY_OWNER, NOTIFY_BUT_CONTINUE }

data class OwnerCommandMatch(
    val command: OwnerCommand,
    val payload: String?,
    val activeLine: String
)

sealed class OwnerCommandParse {
    data object None : OwnerCommandParse()
    data class Accepted(val value: OwnerCommandMatch) : OwnerCommandParse()
    data class Rejected(val reason: String) : OwnerCommandParse()
}

/** Exact one-command-per-snapshot parser. Reserved commands require column-zero '> //'. */
object OwnerApprovedCommandParser {
    fun parse(snapshot: String): OwnerCommandParse {
        val lines = snapshot.split('\n')
        val active = collectActiveLines(lines)
        if (active.isEmpty()) return OwnerCommandParse.None
        if (active.size > 1) return OwnerCommandParse.Rejected("Multiple active command lines are ambiguous")

        val line = active.single()
        val body = line.removePrefix("> //").trimEnd()
        val command = when {
            body == "Shouter-ImDeactivating" -> OwnerCommand.INSERT_ACTIVATION_TEXT
            body.startsWith("Shouter-NotifyOwner") &&
                body.getOrNull("Shouter-NotifyOwner".length)?.isWhitespace() == true -> OwnerCommand.NOTIFY_OWNER
            body.startsWith("Shouter-NotifyButContinue") &&
                body.getOrNull("Shouter-NotifyButContinue".length)?.isWhitespace() == true -> OwnerCommand.NOTIFY_BUT_CONTINUE
            else -> return OwnerCommandParse.Rejected("Unknown or malformed Shouter command")
        }
        val token = when (command) {
            OwnerCommand.INSERT_ACTIVATION_TEXT -> "Shouter-ImDeactivating"
            OwnerCommand.NOTIFY_OWNER -> "Shouter-NotifyOwner"
            OwnerCommand.NOTIFY_BUT_CONTINUE -> "Shouter-NotifyButContinue"
        }
        val suffix = body.removePrefix(token)
        val payload = when (command) {
            OwnerCommand.INSERT_ACTIVATION_TEXT -> {
                if (suffix.isNotBlank()) return OwnerCommandParse.Rejected("Activation command takes no payload")
                null
            }
            else -> parsePayload(suffix)
                ?: return OwnerCommandParse.Rejected("Notification requires one balanced, non-empty parenthesized payload")
        }
        return OwnerCommandParse.Accepted(OwnerCommandMatch(command, payload, line))
    }

    private fun collectActiveLines(lines: List<String>): List<String> {
        val commands = mutableListOf<String>()
        var quoteActive = false
        var fenceChar: Char? = null
        var fenceLength = 0
        val opener = Regex("^ {0,3}(`{3,}|~{3,})(.*)$")
        val closer = Regex("^ {0,3}(`{3,}|~{3,})[ \\t]*$")
        for (raw in lines) {
            val line = raw.removeSuffix("\r")
            if (fenceChar != null) {
                val match = closer.matchEntire(line)
                if (match != null) {
                    val marker = match.groupValues[1]
                    if (marker.first() == fenceChar && marker.length >= fenceLength) {
                        fenceChar = null
                        fenceLength = 0
                        quoteActive = false
                    }
                }
                continue
            }
            val open = opener.matchEntire(line)
            if (open != null) {
                val marker = open.groupValues[1]
                val info = open.groupValues[2]
                if (marker.first() != '`' || '`' !in info) {
                    quoteActive = false
                    fenceChar = marker.first()
                    fenceLength = marker.length
                }
                continue
            }
            if (line.startsWith("> //Shouter-")) {
                if (!quoteActive) commands += line
                continue
            }
            if (line.startsWith(">")) {
                quoteActive = true
                continue
            }
            if (line.isBlank()) {
                quoteActive = false
                continue
            }
            if (isTopLevelBoundary(line)) {
                quoteActive = false
                continue
            }
            if (quoteActive) continue
        }
        return commands
    }

    private fun isTopLevelBoundary(line: String): Boolean {
        val heading = Regex("^ {0,3}#{1,6}(?:[ \\t]+.*)?$")
        val thematic = Regex("^ {0,3}(?:(?:\\*[ \\t]*){3,}|(?:-[ \\t]*){3,}|(?:_[ \\t]*){3,})$")
        val unordered = Regex("^ {0,3}[-+*](?:[ \\t]+.*)?$")
        val ordered = Regex("^ {0,3}[0-9]{1,9}[.)](?:[ \\t]+.*)?$")
        return heading.matches(line) || thematic.matches(line) || unordered.matches(line) || ordered.matches(line)
    }

    private fun parsePayload(suffix: String): String? {
        if (suffix.length < 3 || !suffix.first().isWhitespace()) return null
        val value = suffix.trimStart()
        if (!value.startsWith("(")) return null
        var depth = 0
        var escaped = false
        var close = -1
        for (i in value.indices) {
            val c = value[i]
            if (close >= 0) {
                if (!c.isWhitespace()) return null
                continue
            }
            if (escaped) { escaped = false; continue }
            if (c == '\\\\') { escaped = true; continue }
            when (c) {
                '(' -> depth++
                ')' -> {
                    depth--
                    if (depth < 0) return null
                    if (depth == 0) close = i
                }
            }
        }
        if (close < 0 || depth != 0 || escaped) return null
        return value.substring(1, close).takeIf { it.isNotBlank() }
    }
}
