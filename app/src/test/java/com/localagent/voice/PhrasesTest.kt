package com.localagent.voice

import org.junit.Assert.assertEquals
import org.junit.Test

class PhrasesTest {
    @Test fun hindiLinesUseHindiVoice() {
        val l = SpeechLanguage.HINDI
        listOf(Phrases.yes(l), Phrases.cancelled(l), Phrases.alarm(l, 7, 5), Phrases.timer(l), Phrases.toggled(l, "WIFI", true))
            .forEach { assertEquals(it, SpeechLanguage.HINDI, SpeechLanguage.of(it)) }
    }
    @Test fun hinglishLinesDetectAsHinglish() {
        val l = SpeechLanguage.HINGLISH
        listOf(Phrases.yes(l), Phrases.cancelled(l), Phrases.tooSlow(l), Phrases.didntGet(l), Phrases.cantYet(l),
            Phrases.failed(l), Phrases.timer(l), Phrases.toggled(l, "WIFI", true))
            .forEach { assertEquals(it, SpeechLanguage.HINGLISH, SpeechLanguage.of(it)) }
        assertEquals("Alarm 7:05 laga diya.", Phrases.alarm(l, 7, 5))
        assertEquals("Mom ko call karun?", Phrases.call(l, "Mom"))
    }
    @Test fun englishUnchanged() {
        assertEquals("Alarm set for 7:05.", Phrases.alarm(SpeechLanguage.ENGLISH, 7, 5))
        assertEquals("Wifi on.", Phrases.toggled(SpeechLanguage.ENGLISH, "WIFI", true))
    }
}
