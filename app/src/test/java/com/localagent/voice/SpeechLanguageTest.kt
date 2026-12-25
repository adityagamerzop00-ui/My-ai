package com.localagent.voice

import org.junit.Assert.assertEquals
import org.junit.Test

class SpeechLanguageTest {
    @Test fun english() = assertEquals(SpeechLanguage.ENGLISH, SpeechLanguage.of("Opening YouTube now."))
    @Test fun englishCommandStaysEnglish() = assertEquals(SpeechLanguage.ENGLISH, SpeechLanguage.of("open youtube and play music"))
    @Test fun hindi() = assertEquals(SpeechLanguage.HINDI, SpeechLanguage.of("यूट्यूब खोल रही हूँ।"))
    @Test fun romanisedHindiIsHinglish() = assertEquals(SpeechLanguage.HINGLISH, SpeechLanguage.of("kal milte hain"))
    @Test fun hinglishCapCutCommand() = assertEquals(SpeechLanguage.HINGLISH, SpeechLanguage.of("capcut mein video edit karo"))
    @Test fun hinglishShortCommand() = assertEquals(SpeechLanguage.HINGLISH, SpeechLanguage.of("youtube kholo"))
    @Test fun mixedMostlyHindi() = assertEquals(SpeechLanguage.HINDI, SpeechLanguage.of("आपका alarm सुबह 7 बजे लगा दिया है।"))
    @Test fun emptyIsEnglish() = assertEquals(SpeechLanguage.ENGLISH, SpeechLanguage.of("..."))
}
