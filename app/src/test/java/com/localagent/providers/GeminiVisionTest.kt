package com.localagent.providers

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GeminiVisionTest {
    private val gemini = Provider("gemini", Dialect.GEMINI, "https://generativelanguage.googleapis.com",
        model = "gemini-2.0-flash", headers = mapOf("x-goog-api-key" to "{{vault:gemini_key}}"))

    @Test fun visionRequestCarriesImagePart() {
        val w = Dialects.buildVision(gemini, "tap Text", "sys", "QUJD", "image/png")
        assertTrue(w.url.contains("gemini-2.0-flash:generateContent"))
        assertTrue(w.body!!.contains("\"inlineData\""))
        assertTrue(w.body!!.contains("QUJD"))
        assertTrue(w.body!!.contains("tap Text"))
        assertTrue(w.body!!.contains("image/png"))
        assertEquals("application/json", w.headers["Content-Type"])
    }

    @Test fun visionFallsBackToTextForNonGemini() {
        val openai = Provider("openai", Dialect.OPENAI, "https://api.openai.com", model = "gpt-4o-mini")
        val w = Dialects.buildVision(openai, "hi", null, "QUJD")
        assertTrue(w.body!!.contains("hi"))
        assertFalse(w.body!!.contains("inlineData"))
    }
}
