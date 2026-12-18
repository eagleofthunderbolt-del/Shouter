package org.hei.shouter.platform

/** Pure guard for the narrowly scoped context-window recovery click. */
internal object ContextWindowRecoveryPolicy {
    fun canAttempt(packageName: String?, contextWindowFullVisible: Boolean, uniqueClickableNewChatButtons: Int): Boolean =
        packageName in setOf("com.openai.chatgpt", "com.android.chrome") &&
            contextWindowFullVisible && uniqueClickableNewChatButtons == 1
}
