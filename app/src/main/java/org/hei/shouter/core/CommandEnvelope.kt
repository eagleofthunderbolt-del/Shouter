package org.hei.shouter.core

/** App identity supplied by Android for the accessibility event. */
enum class CommandOrigin(val packageName: String) {
    CHATGPT_ANDROID("com.openai.chatgpt"),
    CHROME_ANDROID("com.android.chrome");

    companion object {
        fun fromPackageName(packageName: String?): CommandOrigin? =
            values().firstOrNull { it.packageName == packageName }
    }
}

/** Structured ingress metadata kept separate from the app-agnostic command parser. */
data class CommandEnvelope(
    val command: CommandParseResult,
    val origin: CommandOrigin,
    val observedAtMillis: Long,
    val eventType: Int,
    /** Stable identity of this specific message occurrence, independent of command text. */
    val occurrenceId: String? = null,
    /** Unique diagnostic identity for this recognition and its delayed execution lifecycle. */
    val executionId: String = "",
    /** Originating accessibility window, kept with the execution rather than inferred later. */
    val windowId: Int = -1
)
