package com.localagent.voice

import org.junit.Assert.assertEquals
import org.junit.Test

class SentenceChunkerTest {
    @Test fun emitsSentencesAsTheyComplete() {
        val c = SentenceChunker()
        assertEquals(emptyList<String>(), c.push("Opening YouTube"))
        assertEquals(emptyList<String>(), c.push("."))                 // ender not yet followed by a space
        assertEquals(listOf("Opening YouTube."), c.push(" It is ready"))
        assertEquals(emptyList<String>(), c.push("!"))
        assertEquals(listOf("It is ready!"), c.push(" Any"))
    }

    @Test fun flushReturnsTheRest() {
        val c = SentenceChunker()
        assertEquals(listOf("Done."), c.push("Done. Anything"))
        assertEquals(listOf("Anything else?"), c.push(" else?") + c.flush())
        assertEquals(emptyList<String>(), c.flush())
    }

    @Test fun decimalsAndHindiDanda() {
        val c = SentenceChunker()
        assertEquals(listOf("It is 3.5 degrees."), c.push("It is 3.5 degrees. ").map { it })
        assertEquals(listOf("ठीक है।"), c.push("ठीक है। "))
    }

    @Test fun longRunOnIsCutForFastFirstAudio() {
        val c = SentenceChunker(softLimit = 40, firstChunkLimit = 20)
        val out = c.push("here are the results for your search about cats and dogs")
        assertEquals(true, out.isNotEmpty())
        assertEquals(true, out.first().length <= 20)
        assertEquals("here are the results for your search about cats and dogs", (out + c.flush()).joinToString(" "))
    }
}
