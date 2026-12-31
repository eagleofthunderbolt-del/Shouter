package com.shouter.app

/**
 * Keeps the per-service command-consumption and duplicate-log flags in one
 * entry per command ID instead of retaining the same ID in two hash sets.
 */
internal class CommandDeduplicationState {
    private val flagsByCommandId = mutableMapOf<String, Int>()

    fun isHandled(commandId: String): Boolean =
        ((flagsByCommandId[commandId] ?: 0) and HANDLED_FLAG) != 0

    fun markHandled(commandId: String) {
        flagsByCommandId[commandId] =
            (flagsByCommandId[commandId] ?: 0) or HANDLED_FLAG
    }

    /** Returns true only for the first duplicate observation of a handled ID. */
    fun markDuplicateLogged(commandId: String): Boolean {
        val currentFlags = flagsByCommandId[commandId] ?: return false
        if ((currentFlags and DUPLICATE_LOGGED_FLAG) != 0) return false
        flagsByCommandId[commandId] = currentFlags or DUPLICATE_LOGGED_FLAG
        return true
    }

    fun clear() {
        flagsByCommandId.clear()
    }

    private companion object {
        const val HANDLED_FLAG = 1
        const val DUPLICATE_LOGGED_FLAG = 1 shl 1
    }
}
