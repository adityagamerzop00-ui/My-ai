package com.localagent.routing

import org.junit.Assert.*
import org.junit.Test
import com.localagent.voice.SpeechLanguage

class SmallTalkTest {
    @Test fun englishGreeting() {
        val r = SmallTalk.replyFor("Hello!", SpeechLanguage.ENGLISH)!!
        assertTrue(r.startsWith("Hello") || r.startsWith("Hi"))
    }
    @Test fun wakeNameStripped() {
        assertNotNull(SmallTalk.replyFor("Jarvis hello", SpeechLanguage.ENGLISH))
        assertNotNull(SmallTalk.replyFor("hey friday hello", SpeechLanguage.ENGLISH))
        assertNotNull(SmallTalk.replyFor("hello friday", SpeechLanguage.ENGLISH))
        assertNotNull(SmallTalk.replyFor("hey friday, namaste", SpeechLanguage.HINGLISH))
    }
    @Test fun hinglishHowAreYou() {
        val r = SmallTalk.replyFor("kaise ho", SpeechLanguage.HINGLISH)!!
        assertTrue(r.contains("badhiya") || r.contains("theek"))
    }
    @Test fun hindiGreetingAndHowAreYou() {
        val r = SmallTalk.replyFor("नमस्ते", SpeechLanguage.HINDI)!!
        assertTrue(r.contains("नमस्ते") || r.contains("हेलो"))
        val h = SmallTalk.replyFor("कैसे हो", SpeechLanguage.HINDI)!!
        assertTrue(h.contains("ठीक") || h.contains("बढ़िया"))
    }
    @Test fun nameQuestion() {
        assertTrue(SmallTalk.replyFor("tumhara naam kya hai", SpeechLanguage.HINGLISH)!!.contains("Friday"))
        assertTrue(SmallTalk.replyFor("what is your name", SpeechLanguage.ENGLISH)!!.contains("Friday"))
        assertTrue(SmallTalk.replyFor("तुम कौन हो", SpeechLanguage.HINDI)!!.contains("Friday"))
    }
    @Test fun thanksByeOkSorry() {
        assertNotNull(SmallTalk.replyFor("dhanyavaad", SpeechLanguage.HINGLISH))
        assertNotNull(SmallTalk.replyFor("bye", SpeechLanguage.ENGLISH))
        assertNotNull(SmallTalk.replyFor("अलविदा", SpeechLanguage.HINDI))
        assertNotNull(SmallTalk.replyFor("theek hai", SpeechLanguage.HINGLISH))
        assertNotNull(SmallTalk.replyFor("sorry", SpeechLanguage.ENGLISH))
    }
    @Test fun longerCommandsDoNotMatch() {
        assertNull(SmallTalk.replyFor("hello play music", SpeechLanguage.ENGLISH))
        assertNull(SmallTalk.replyFor("thank you open whatsapp", SpeechLanguage.ENGLISH))
        assertNull(SmallTalk.replyFor("how are you feeling about the match today", SpeechLanguage.ENGLISH))
        assertNull(SmallTalk.replyFor("what is your name please also open youtube", SpeechLanguage.ENGLISH))
        assertNull(SmallTalk.replyFor("", SpeechLanguage.ENGLISH))
        assertNull(SmallTalk.replyFor("friday", SpeechLanguage.ENGLISH))
    }
}
