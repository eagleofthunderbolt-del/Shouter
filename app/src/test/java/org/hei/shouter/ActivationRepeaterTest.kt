package org.hei.shouter

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertNotNull
import org.junit.Test

class ActivationRepeaterTest {
    @Test
    fun emitsExactActivationTextForFirstCompletedResponse() {
        val repeater = ActivationRepeater()
        val message = repeater.onResponseFinished(ParticipantApp.GPT_WEB, "r-1")

        assertNotNull(message)
        assertEquals("Wake up and read", message?.text)
        assertEquals("r-1", message?.responseId)
    }

    @Test
    fun duplicateFinishEventDoesNotEmitTwice() {
        val repeater = ActivationRepeater()

        assertNotNull(repeater.onResponseFinished(ParticipantApp.GPT_WEB, "r-1"))
        assertNull(repeater.onResponseFinished(ParticipantApp.GPT_WEB, "r-1"))
        assertEquals(1, repeater.emittedCount(ParticipantApp.GPT_WEB))
    }

    @Test
    fun eachNewResponseCanTriggerTheNextActivation() {
        val repeater = ActivationRepeater()

        assertNotNull(repeater.onResponseFinished(ParticipantApp.GPT_WEB, "r-1"))
        assertNotNull(repeater.onResponseFinished(ParticipantApp.GPT_WEB, "r-2"))
        assertEquals(2, repeater.emittedCount(ParticipantApp.GPT_WEB))
    }

    @Test
    fun participantAppsHaveIndependentDeduplicationNamespaces() {
        val repeater = ActivationRepeater()

        assertNotNull(repeater.onResponseFinished(ParticipantApp.GPT_WEB, "same-id"))
        assertNotNull(repeater.onResponseFinished(ParticipantApp.CHATGPT_ANDROID, "same-id"))
        assertEquals(2, repeater.emittedCount())
    }

    @Test
    fun blankResponseIdsFailClosed() {
        val repeater = ActivationRepeater()

        assertNull(repeater.onResponseFinished(ParticipantApp.GPT_WEB, "  "))
        assertEquals(0, repeater.emittedCount())
    }
}
