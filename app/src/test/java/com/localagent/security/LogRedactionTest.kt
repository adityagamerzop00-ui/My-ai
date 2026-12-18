package com.localagent.security

import com.localagent.log.FridayLog
import com.localagent.research.EgressRedactor
import com.localagent.research.PiiScrubber
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.*
import org.junit.Test

class LogRedactionTest {
    @Test fun logLinesLosePii() {
        FridayLog.personalTerms = { mapOf("Rahul Sharma" to PiiScrubber.Kind.PERSON) }
        val s = FridayLog.redactLine("STT [0] \"call rahul sharma on 98765 43210 or mail a@b.com\" (0.91) in 120 ms")
        assertFalse(s, s.contains("98765")); assertFalse(s.contains("a@b.com")); assertFalse(s.contains("rahul sharma", ignoreCase = true))
        assertTrue(s.contains("120 ms")); assertTrue(s.contains("(0.91)"))
        FridayLog.personalTerms = { emptyMap() }
    }

    @Test fun timingsAndVersionsSurvive() {
        val line = "APP service build, version 0.5.0, SDK 34, piper en 22050 samples in 340 ms"
        assertEquals(line, FridayLog.redactLine(line))
    }

    @Test fun egressQueryRedacted() {
        val u = "https://api.duckduckgo.com/?q=who+owns+9876543210&format=json".toHttpUrl()
        val r = EgressRedactor.redact(u)
        assertFalse(r.toString().contains("9876543210"))
        assertEquals("json", r.queryParameter("format"))
        val clean = "https://api.duckduckgo.com/?q=taj+mahal&format=json".toHttpUrl()
        assertSame(clean, EgressRedactor.redact(clean))
    }
}
