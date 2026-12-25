package com.localagent.routing

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ResumePhrasesTest {
    @Test fun englishResume() {
        assertTrue(ResumePhrases.matches("continue"))
        assertTrue(ResumePhrases.matches("Continue."))
        assertTrue(ResumePhrases.matches("continue karo"))
        assertTrue(ResumePhrases.matches("retry"))
    }

    @Test fun hinglishAndHindiResume() {
        assertTrue(ResumePhrases.matches("aage badhao"))
        assertTrue(ResumePhrases.matches("phir se shuru karo"))
        assertTrue(ResumePhrases.matches("आगे बढ़ाओ"))
        assertTrue(ResumePhrases.matches("जारी रखो"))
    }

    @Test fun midSentenceMentionsDoNotResume() {
        assertFalse(ResumePhrases.matches("continue playing music please right now"))
        assertFalse(ResumePhrases.matches("what is the capital of france"))
        assertFalse(ResumePhrases.matches("open whatsapp"))
        assertFalse(ResumePhrases.matches("kal subah 8 baje call karna"))
    }
}
