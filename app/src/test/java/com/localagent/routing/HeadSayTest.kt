package com.localagent.routing

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

class HeadSayTest {
    @Test fun keepsANaturalLine() {
        assertEquals("Wifi band kar rahi hoon.", HeadSay.clean("  Wifi band kar rahi hoon. ", "setting"))
        assertEquals("टॉर्च जला दी।", HeadSay.clean("टॉर्च जला दी।", "setting"))
    }

    @Test fun capsAtTwelveWordsAndEightyChars() {
        val long = "one two three four five six seven eight nine ten eleven twelve thirteen fourteen"
        val c = HeadSay.clean(long, "chat")!!
        assertEquals(12, c.split(' ').size)
        val chars = HeadSay.clean("Supercalifragilistic expialidocious wonderfully extraordinarily magnificent unbelievably long words", "chat")!!
        assertTrue(chars, chars.length <= HeadSay.MAX_CHARS)
        assertFalse(chars.endsWith(" "))
    }

    @Test fun emptyTrivialAndMarkupFallBack() {
        listOf(null, "", "   ", "okay", "OK.", "Done!", "theek hai", "ठीक है", "haan").forEach { assertNull(it.toString(), HeadSay.clean(it, "chat")) }
        listOf("<untrusted>open</untrusted>", "{\"action\":1}", "see https://x.y", "<|im_end|>").forEach { assertNull(it, HeadSay.clean(it, "chat")) }
    }

    @Test fun neverSaysTouchForNonUiActions() {
        assertNull(HeadSay.clean("Tap kar diya.", "setting"))
        assertNull(HeadSay.clean("Touching Wi-Fi now", "launch_app"))
        assertNull(HeadSay.clean("टच कर दिया", "call"))
        assertEquals("Tapping Send.", HeadSay.clean("Tapping Send.", "ui_action"))
    }

    @Test fun fallbackRotatesAndNeverRepeatsBackToBack() {
        val p = SayPicker(Random(7))
        var prev = ""
        repeat(20) {
            val s = HeadSay.choose("", "unknown", "why is the sky blue", p, SayKind.WORKING)
            assertTrue(s, s in SayTemplates.list(SayKind.WORKING, SayLang.EN))
            assertNotEquals(prev, s)
            prev = s
        }
        // Not "okay" every time: several different lines come out.
        val seen = (1..10).map { HeadSay.choose("okay", "chat", "hello", p, SayKind.CHAT) }.toSet()
        assertTrue(seen.toString(), seen.size >= 3)
    }

    @Test fun modelLineRepeatedTwiceUsesTemplateTheSecondTime() {
        val p = SayPicker(Random(1))
        assertEquals("Haan, abhi kholti hoon.", HeadSay.choose("Haan, abhi kholti hoon.", "launch_app", "youtube kholo", p, SayKind.DONE))
        val second = HeadSay.choose("Haan, abhi kholti hoon.", "launch_app", "youtube kholo", p, SayKind.DONE)
        assertTrue(second, second in SayTemplates.list(SayKind.DONE, SayLang.HINGLISH))
    }

    @Test fun templateLanguageFollowsTheUser() {
        assertEquals(SayLang.HI, SayLang.of("मौसम कैसा है"))
        assertEquals(SayLang.HINGLISH, SayLang.of("yeh kya hai bhai"))
        assertEquals(SayLang.HINGLISH, SayLang.of("wifi band karo"))
        assertEquals(SayLang.EN, SayLang.of("what is the capital of France"))
        val p = SayPicker(Random(3))
        assertTrue(HeadSay.choose(null, "unknown", "मौसम कैसा है", p, SayKind.WORKING) in SayTemplates.list(SayKind.WORKING, SayLang.HI))
    }

    @Test fun everyTemplateIsShortAndTouchFree() {
        SayTemplates.ALL.forEach { (kind, byLang) ->
            SayLang.values().forEach { l ->
                val list = byLang.getValue(l)
                assertTrue("$kind/$l", list.isNotEmpty())
                list.forEach { t ->
                    assertTrue(t, t.split(' ').size <= HeadSay.MAX_WORDS && t.length <= HeadSay.MAX_CHARS)
                    assertFalse(t, HeadSay.mentionsTouch(t))
                }
            }
        }
    }
}
