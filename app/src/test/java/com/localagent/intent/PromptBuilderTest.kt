package com.localagent.intent

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PromptBuilderTest {
    @Test fun screenSummaryAppearsInPrompt() {
        val p = PromptBuilder().build(PromptBuilder.Ctx(
            transcripts = listOf("tap bhej do"),
            foregroundApp = "com.whatsapp",
            screenSummary = "Button|send|Bhej dijiye"))
        assertTrue(p.contains("Visible on screen"))
        assertTrue(p.contains("Bhej dijiye"))
    }

    @Test fun noScreenSummaryNoSection() {
        val p = PromptBuilder().build(PromptBuilder.Ctx(transcripts = listOf("hello")))
        assertFalse(p.contains("Visible on screen"))
    }
}
