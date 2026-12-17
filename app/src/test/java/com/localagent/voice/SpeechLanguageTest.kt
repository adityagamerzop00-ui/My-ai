package com.localagent.voice

import org.junit.Assert.assertEquals
import org.junit.Test

class SpeechLanguageTest {
    @Test fun english() = assertEquals(SpeechLanguage.ENGLISH, SpeechLanguage.of("Opening YouTube now."))
    @Test fun hindi() = assertEquals(SpeechLanguage.HINDI, SpeechLanguage.of("यूट्यूब खोल रही हूँ।"))
    @Test fun romanisedHindiStaysEnglish() = assertEquals(SpeechLanguage.ENGLISH, SpeechLanguage.of("kal milte hain"))
    @Test fun mixedMostlyHindi() = assertEquals(SpeechLanguage.HINDI, SpeechLanguage.of("आपका alarm सुबह 7 बजे लगा दिया है।"))
    @Test fun emptyIsEnglish() = assertEquals(SpeechLanguage.ENGLISH, SpeechLanguage.of("..."))
}
