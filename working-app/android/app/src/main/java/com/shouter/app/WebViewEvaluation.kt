package com.shouter.app

/**
 * Delivers exactly one result from a WebView evaluation. A synchronous
 * RuntimeException before the WebView callback is converted to a null result
 * so the caller can report failure and retry instead of wedging its poll loop.
 *
 * WebView evaluation and its callback are both expected on the main thread.
 */
internal fun deliverWebViewEvaluation(
    evaluate: (resultCallback: (String?) -> Unit) -> Unit,
    callback: (String?) -> Unit
) {
    var callbackInvoked = false
    try {
        evaluate { result ->
            if (!callbackInvoked) {
                callbackInvoked = true
                callback(result)
            }
        }
    } catch (failure: RuntimeException) {
        if (callbackInvoked) throw failure
        callbackInvoked = true
        callback(null)
    }
}
