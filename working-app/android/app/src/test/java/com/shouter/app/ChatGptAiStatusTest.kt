package com.shouter.app

import org.junit.Assert.assertEquals
import org.junit.Test

class ChatGptAiStatusTest {
    @Test fun interruptedWinsOverVisibleStopControl() {
        assertEquals("interrupted", classifyChatGptAiState("https://chatgpt.com/", "Connection interrupted. Waiting for the complete answer.", true))
    }
    @Test fun cooldownWinsOverVisibleStopControl() {
        assertEquals("rate_limited", classifyChatGptAiState("https://chatgpt.com/", "Try again in 30 minutes.", true))
    }
    @Test fun stopControlWithoutHigherPriorityNoticeMeansWorking() {
        assertEquals("working", classifyChatGptAiState("https://chatgpt.com/", "Response text", true))
    }
    @Test fun noActiveStopControlMeansIdle() {
        assertEquals("idle", classifyChatGptAiState("https://chatgpt.com/", "Response text", false))
    }
    @Test fun explicitPageErrorWinsOverStopControl() {
        assertEquals("error", classifyChatGptAiState("https://chatgpt.com/", "Something went wrong", true))
    }
    @Test fun nonChatGptPageIsIdle() {
        assertEquals("idle", classifyChatGptAiState("https://example.com/", "Loading", true))
    }
}
