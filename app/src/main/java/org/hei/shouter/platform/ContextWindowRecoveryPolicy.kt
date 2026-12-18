package org.hei.shouter.platform

/** Pure guard for the narrowly scoped context-window recovery click. */
internal object ContextWindowRecoveryPolicy {
    fun shouldInspectEvent(eventType: Int): Boolean =
        eventType == android.view.accessibility.AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED

    fun canAttempt(packageName: String?, contextWindowFullVisible: Boolean, uniqueClickableNewChatButtons: Int): Boolean =
        packageName in setOf("com.openai.chatgpt", "com.android.chrome") &&
            contextWindowFullVisible && uniqueClickableNewChatButtons == 1
}
