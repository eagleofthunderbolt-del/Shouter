package com.shouter.app

/**
 * A WebView permission request is valid only for the WebView that created it.
 * Keep that identity alongside the profile so teardown can release requests
 * before the old WebView is destroyed.
 */
internal data class PendingWebPermissionRequest<T, O : Any>(
    val request: T,
    val profileId: String,
    val owner: O
)

/**
 * Remove and cancel requests belonging to one exact owner instance.
 *
 * Removal happens before cancellation because deny() may synchronously cause
 * the WebChromeClient cancellation callback to run. Stale WebView requests can
 * already have been cancelled by Chromium, so a RuntimeException from the
 * cancellation callback must not prevent cleanup of the remaining requests.
 */
internal fun <T, O : Any> cancelPendingWebPermissionRequests(
    pending: MutableMap<Int, PendingWebPermissionRequest<T, O>>,
    owner: O,
    cancel: (T) -> Unit
) {
    val requestCodes = pending.entries
        .filter { it.value.owner === owner }
        .map { it.key }

    requestCodes.forEach { requestCode ->
        val request = pending.remove(requestCode)?.request ?: return@forEach
        try {
            cancel(request)
        } catch (_: RuntimeException) {
            // The WebView may have cancelled the request before teardown reached it.
        }
    }
}
