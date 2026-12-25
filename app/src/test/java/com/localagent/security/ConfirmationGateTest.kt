package com.localagent.security

import com.localagent.intent.Action
import com.localagent.intent.MediaType
import com.localagent.intent.Setting
import com.localagent.security.ConfirmationGate.Level
import org.junit.Assert.*
import org.junit.Test
import kotlin.random.Random

class ConfirmationGateTest {
    @Test fun callsAndMessagesAreSensitive() {
        assertEquals(Level.SENSITIVE, ConfirmationGate.classify(Action.Call("Mom", "123")))
        assertEquals(Level.SENSITIVE, ConfirmationGate.classify(Action.SendMessage("Rahul", "1", "hi", null)))
    }

    @Test fun safeActionsPassEvenWithScaryWords() {
        assertEquals(Level.NONE, ConfirmationGate.classify(Action.OpenApp("com.x", "X"), "open the app to delete photos"))
        assertEquals(Level.NONE, ConfirmationGate.classify(Action.WebSearch("how to delete instagram"), "search how to delete instagram"))
        assertEquals(Level.NONE, ConfirmationGate.classify(Action.SearchMedia("pay day", MediaType.MUSIC, null), "play pay day"))
        assertEquals(Level.NONE, ConfirmationGate.classify(Action.ToggleSetting(Setting.FLASHLIGHT, true)))
    }

    @Test fun connectivityCutsNeedAYes() {
        assertEquals(Level.CONFIRM, ConfirmationGate.classify(Action.ToggleSetting(Setting.WIFI, false)))
        assertEquals(Level.NONE, ConfirmationGate.classify(Action.ToggleSetting(Setting.WIFI, true)))
    }

    @Test fun routinesJudgedByWords() {
        assertEquals(Level.SENSITIVE, ConfirmationGate.classify(Action.RunHabit(1, "clear data"), "run clear data"))
        assertEquals(Level.SENSITIVE, ConfirmationGate.classifyText("uninstall whatsapp"))
        assertEquals(Level.SENSITIVE, ConfirmationGate.classifyText("factory reset the phone"))
        assertEquals(Level.SENSITIVE, ConfirmationGate.classifyText("send money to rahul"))
        assertEquals(Level.SENSITIVE, ConfirmationGate.classifyText("photos delete karo"))
        assertEquals(Level.NONE, ConfirmationGate.classifyText("what's the weather"))
    }

    @Test fun challengeMatchesDigitsAndWords() {
        val c = ConfirmationGate.Challenge("orange", 42)
        assertTrue(c.matches("orange 42"))
        assertTrue(c.matches("Orange forty two"))
        assertTrue(c.matches("ऑरेंज 42"))
        assertFalse(c.matches("yes"))
        assertFalse(c.matches("orange 24"))
        assertFalse(c.matches("mango 42"))
    }

    @Test fun uiTapsJudgedByLabelAndTranscript() {
        assertEquals(Level.SENSITIVE, ConfirmationGate.classify(Action.UiAction("tap", "Delete"), "video delete karo"))
        assertEquals(Level.SENSITIVE, ConfirmationGate.classify(Action.UiAction("tap", "Delete"), "clip delete karo"))
        assertEquals(Level.CONFIRM, ConfirmationGate.classify(Action.UiAction("tap", "Share")))
        assertEquals(Level.CONFIRM, ConfirmationGate.classify(Action.UiAction("tap", "Send")))
        assertEquals(Level.NONE, ConfirmationGate.classify(Action.UiAction("tap", "Text"), "CapCut mein text add karo"))
        assertEquals(Level.NONE, ConfirmationGate.classify(Action.UiAction("tap", "Export"), "export karo"))
        assertEquals(Level.NONE, ConfirmationGate.classify(Action.UiAction("scroll_down"), "scroll down"))
        assertEquals(Level.NONE, ConfirmationGate.classify(Action.UiAction("back"), "back karo"))
    }

    @Test fun challengesAreRandom() {
        val r = Random(7)
        val set = (1..20).map { ConfirmationGate.newChallenge(r).phrase }.toSet()
        assertTrue(set.size > 10)
        assertEquals("forty two", ConfirmationGate.numberWords(42))
        assertEquals("thirty", ConfirmationGate.numberWords(30))
    }
}
