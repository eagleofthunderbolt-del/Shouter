package com.shouter.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

class WebViewEvaluationTest {
    @Test fun forwardsTheWebViewResultExactlyOnce() {
        var callbackCount = 0
        var received: String? = null

        deliverWebViewEvaluation(
            evaluate = { resultCallback ->
                resultCallback("true")
                resultCallback("false")
            },
            callback = {
                callbackCount++
                received = it
            }
        )

        assertEquals(1, callbackCount)
        assertEquals("true", received)
    }

    @Test fun convertsSynchronousWebViewFailureIntoNullResult() {
        var callbackCount = 0
        var received: String? = "not-null"

        deliverWebViewEvaluation(
            evaluate = { throw IllegalStateException("WebView already destroyed") },
            callback = {
                callbackCount++
                received = it
            }
        )

        assertEquals(1, callbackCount)
        assertNull(received)
    }

    @Test fun rethrowsAnExceptionAfterTheWebViewAlreadyDeliveredAResult() {
        val failure = IllegalStateException("callback path failed")
        var callbackCount = 0
        val thrown = runCatching {
            deliverWebViewEvaluation(
                evaluate = { resultCallback ->
                    resultCallback("true")
                    throw failure
                },
                callback = { callbackCount++ }
            )
        }.exceptionOrNull()

        assertSame(failure, thrown)
        assertEquals(1, callbackCount)
    }

    @Test fun doesNotSwallowExceptionsThrownByTheCallerCallback() {
        val failure = IllegalArgumentException("caller callback failed")
        val thrown = runCatching {
            deliverWebViewEvaluation(
                evaluate = { resultCallback -> resultCallback("true") },
                callback = { throw failure }
            )
        }.exceptionOrNull()

        assertSame(failure, thrown)
    }
}
