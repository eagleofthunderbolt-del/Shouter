package org.hei.shouter.platform

/** Pure guard for the narrowly scoped context-window recovery click. */
internal object ContextWindowRecoveryPolicy {
    private const val CONTEXT_FULL_NOTICE = "context window full"

    /** Only inspect the window after an event carries the exact context-full notice. */
    fun shouldInspectEvent(eventType: Int, eventTexts: Iterable<CharSequence?>): Boolean =
        eventType == android.view.accessibility.AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED &&
            eventTexts.any { it?.toString()?.trim()?.lowercase() == CONTEXT_FULL_NOTICE }

    fun canAttempt(packageName: String?, contextWindowFullVisible: Boolean, uniqueClickableNewChatButtons: Int): Boolean =
        packageName in setOf("com.openai.chatgpt", "com.android.chrome") &&
            contextWindowFullVisible && uniqueClickableNewChatButtons == 1
}
