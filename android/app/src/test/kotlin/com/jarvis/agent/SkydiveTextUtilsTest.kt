package com.jarvis.agent

import com.jarvis.agent.overlay.SkydiveTextUtils
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SkydiveTextUtilsTest {

    @Test
    fun detectsSpokenStopOnPartialAndFinal() {
        assertTrue(SkydiveTextUtils.isSpokenStop("stop", isPartial = true))
        assertTrue(SkydiveTextUtils.isSpokenStop("Jarvis, stop!", isPartial = true))
        assertTrue(SkydiveTextUtils.isSpokenStop("cancel", isPartial = false))
        assertTrue(SkydiveTextUtils.isSpokenStop("stop everything", isPartial = false))
        assertFalse(SkydiveTextUtils.isSpokenStop("stop by the coffee shop on the way", isPartial = false))
        assertFalse(SkydiveTextUtils.isSpokenStop("what is the weather in London", isPartial = true))
    }

    @Test
    fun stripsUrlsMarkdownAndRawJsonForNaturalSpeech() {
        val webReply = "Weather in Chennai: **30.1°C**, clear sky.\n\nSources:\n[1] Open-Meteo — https://open-meteo.com/"
        val spoken = SkydiveTextUtils.toNaturalSpeech(webReply)
        assertFalse("Must not read URLs aloud: $spoken", spoken.contains("http"))
        assertFalse("Must not read Sources block: $spoken", spoken.contains("Sources"))
        assertFalse("Must not read markdown stars: $spoken", spoken.contains("**"))
        assertTrue(spoken.contains("30.1°C"))

        assertEquals("Done.", SkydiveTextUtils.toNaturalSpeech("{\"tool\":\"sensors.snapshot\",\"args\":{}}"))
    }

    @Test
    fun producesConciseHumanStepLabels() {
        assertEquals("Checking battery...", SkydiveTextUtils.friendlyStepLabel("ACT", "device.battery_status -> ok=true"))
        assertEquals("Opening app...", SkydiveTextUtils.friendlyStepLabel("ACT", "app.launch -> ok=true"))
        assertEquals("Searching the web...", SkydiveTextUtils.friendlyStepLabel("OBSERVE", "Detected live internet query"))
        assertEquals("Thinking...", SkydiveTextUtils.friendlyStepLabel("PLAN", "Local LLM (12 tok)"))
    }
}
