package org.hei.shouter.platform

import android.content.Context
import android.os.Environment
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Append-only, per-application conversation history.
 *
 * Accessibility events often repeat the same text or expose a growing version
 * of the same message. Exact repeats are ignored; growing text appends only its
 * new suffix. A New Chat action starts a new section in the same application file.
 */
internal class ConversationHistoryRecorder(context: Context) {
    private val directory: File = File(
        context.getExternalFilesDir(Environment.DIRECTORY_DOCUMENTS) ?: context.filesDir,
        "ShouterHistory"
    ).apply { mkdirs() }

    private val lastTextByPackage = mutableMapOf<String, String>()
    private val seenTextByPackage = mutableMapOf<String, MutableSet<String>>()
    private val conversationNumberByPackage = mutableMapOf<String, Int>()

    @Synchronized
    fun record(packageName: String?, observedAtMillis: Long, text: CharSequence?) {
        val app = appKey(packageName) ?: return
        val current = text?.toString()?.trim().orEmpty()
        if (current.isEmpty()) return

        val previous = lastTextByPackage[app].orEmpty()
        if (current == previous || previous.startsWith(current)) return

        val seen = seenTextByPackage.getOrPut(app) { mutableSetOf() }
        val file = historyFile(app)

        if (previous.isNotEmpty() && current.startsWith(previous)) {
            val suffix = current.substring(previous.length)
            if (suffix.isNotEmpty()) file.appendText(suffix)
            lastTextByPackage[app] = current
            seen += current
            return
        }

        if (current in seen) return
        val timestamp = SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US)
            .format(Date(observedAtMillis))
        file.appendText("\n[$timestamp] $current\n")
        lastTextByPackage[app] = current
        seen += current
    }

    @Synchronized
    fun startNewConversation(packageName: String?, observedAtMillis: Long) {
        val app = appKey(packageName) ?: return
        val next = (conversationNumberByPackage[app] ?: countExistingSections(historyFile(app))) + 1
        conversationNumberByPackage[app] = next
        val timestamp = SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US)
            .format(Date(observedAtMillis))
        historyFile(app).appendText("\n\n========== CONVERSATION $next | $timestamp ==========\n")
        lastTextByPackage.remove(app)
        seenTextByPackage.remove(app)
    }

    fun historyDirectory(): File = directory

    private fun historyFile(app: String) = File(directory, "$app-history.txt")

    private fun countExistingSections(file: File): Int {
        if (!file.exists()) return 0
        return runCatching {
            file.readLines().count { it.startsWith("========== CONVERSATION ") }
        }.getOrDefault(0)
    }

    private fun appKey(packageName: String?): String? = when (packageName) {
        DiagnosticObservationGate.CHATGPT_PACKAGE -> "chatgpt-android"
        DiagnosticObservationGate.CHROME_PACKAGE -> "chatgpt-chrome"
        else -> null
    }
}
