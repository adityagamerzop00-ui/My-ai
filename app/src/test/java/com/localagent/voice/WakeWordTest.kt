package com.localagent.voice

import org.junit.Assert.*
import org.junit.Test
import com.localagent.voice.WakeWord.Match

class WakeWordTest {
    @Test fun commandAfterWakeWord() = assertEquals(Match.Command("open youtube"), WakeWord.match("friday open youtube", "friday"))
    @Test fun punctuationAndCase() = assertEquals(Match.Command("call mom"), WakeWord.match("Friday, call Mom.", "friday"))
    @Test fun heyPrefix() = assertEquals(Match.Command("what time is it"), WakeWord.match("hey friday what time is it", "friday"))
    @Test fun splitByAsr() = assertEquals(Match.Command("set a timer"), WakeWord.match("fry day set a timer", "friday"))
    @Test fun fuzzyJarvis() = assertEquals(Match.Command("turn on the torch"), WakeWord.match("jervis turn on the torch", "jarvis"))
    @Test fun tommy() = assertEquals(Match.Command("play music"), WakeWord.match("ok tommy play music", "tommy"))
    @Test fun wakeOnly() = assertEquals(Match.WakeOnly, WakeWord.match("friday", "friday"))
    @Test fun heyWakeOnly() = assertEquals(Match.WakeOnly, WakeWord.match("hey jarvis", "jarvis"))
    @Test fun wordLaterDoesNotWake() = assertEquals(Match.None, WakeWord.match("set an alarm for friday", "friday"))
    @Test fun unrelatedSpeech() = assertEquals(Match.None, WakeWord.match("what are we having for dinner", "friday"))
    @Test fun similarWordRejected() = assertEquals(Match.None, WakeWord.match("fridge is empty", "friday"))
    @Test fun todayIsNotTommy() = assertEquals(Match.None, WakeWord.match("today is busy", "tommy"))
    @Test fun customWord() = assertEquals(Match.Command("lights off"), WakeWord.match("nova lights off", "nova"))
    @Test fun customTwoWords() = assertEquals(Match.Command("hello"), WakeWord.match("hey buddy boy hello", "buddy boy"))
    @Test fun empty() = assertEquals(Match.None, WakeWord.match("", "friday"))
    @Test fun validation() {
        assertTrue(WakeWord.isValid("Nova")); assertTrue(WakeWord.isValid("buddy boy"))
        assertFalse(WakeWord.isValid("ok")); assertFalse(WakeWord.isValid("a b c")); assertFalse(WakeWord.isValid("r2d2"))
    }
}

class VoiceSettingsTest {
    @Test fun sanitizeClamps() {
        val s = VoiceSettings(sensitivity = 400, silenceTimeoutMs = 10, wakeWord = "x", followUpSec = 99, ttsSpeed = 9f, palette = "neon").sanitized()
        assertEquals(100, s.sensitivity); assertEquals(VoiceSettings.SILENCE_MIN, s.silenceTimeoutMs)
        assertEquals("friday", s.wakeWord); assertEquals(VoiceSettings.FOLLOW_UP_MAX, s.followUpSec)
        assertEquals(VoiceSettings.SPEED_MAX, s.ttsSpeed, 1e-4f); assertEquals("celestial", s.palette)
    }
    @Test fun defaultsAreValid() = assertEquals(VoiceSettings(), VoiceSettings().sanitized())
    @Test fun customWordNormalized() = assertEquals("buddy boy", VoiceSettings(wakeWord = "Buddy  Boy!").sanitized().wakeWord)

    @Test fun hindiWakeWithCommand() =
        org.junit.Assert.assertEquals(WakeWord.Match.Command("यूट्यूब खोलो"), WakeWord.match("फ्राइडे, यूट्यूब खोलो।", "friday"))

    @Test fun hindiWakeOnly() =
        org.junit.Assert.assertEquals(WakeWord.Match.WakeOnly, WakeWord.match("अरे फ्राइडे", "friday"))

    @Test fun hindiWithoutWakeWord() =
        org.junit.Assert.assertEquals(WakeWord.Match.None, WakeWord.match("आज मौसम कैसा है", "friday"))
}
