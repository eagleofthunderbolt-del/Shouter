package org.hei.shouter.platform

/**
 * Distinguishes an absent preference from a present value with the wrong type.
 * Treating corruption as absence can accidentally reactivate stale legacy state.
 */
sealed interface StoredBooleanState {
    data object Missing : StoredBooleanState
    data object Corrupt : StoredBooleanState
    data class Value(val value: Boolean) : StoredBooleanState

    companion object {
        fun read(readValue: () -> Boolean): StoredBooleanState = try {
            Value(readValue())
        } catch (_: RuntimeException) {
            Corrupt
        }
    }
}
