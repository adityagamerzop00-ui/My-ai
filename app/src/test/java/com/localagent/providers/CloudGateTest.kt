package com.localagent.providers

import com.localagent.providers.CloudGate.Decision
import com.localagent.research.EgressPolicy
import com.localagent.research.PiiScrubber
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CloudGateTest {
    @Test fun onlyWhenLocalDoesntKnowCloudIsOnAndKeyExists() {
        assertEquals(Decision.LOCAL, CloudGate.decide(localDontKnow = false, cloudEnabled = true, hasKey = true, askFirst = false, blockReason = null))
        assertEquals(Decision.OFF, CloudGate.decide(true, cloudEnabled = false, hasKey = true, askFirst = false, blockReason = null))
        assertEquals(Decision.NO_KEY, CloudGate.decide(true, cloudEnabled = true, hasKey = false, askFirst = false, blockReason = null))
        assertEquals(Decision.BLOCKED, CloudGate.decide(true, true, true, askFirst = false, blockReason = "contains a secret"))
        assertEquals(Decision.ASK, CloudGate.decide(true, true, true, askFirst = true, blockReason = null))
        assertEquals(Decision.SEND, CloudGate.decide(true, true, true, askFirst = false, blockReason = null))
    }

    @Test fun blockedBeatsAsking() {
        assertEquals(Decision.BLOCKED, CloudGate.decide(true, true, true, askFirst = true, blockReason = "about your own data"))
    }

    @Test fun dontKnowDetection() {
        listOf("I don't know that.", "I do not know who won.", "I'm not sure about that.", "Sorry, I can't find that.",
            "Mujhe pata nahi.", "मुझे नहीं पता।", "इसकी जानकारी नहीं है", "I don’t have that information.", "No idea, sorry.")
            .forEach { assertTrue(it, DontKnow.matches(it)) }
        listOf("Paris is the capital of France.", "It's 4:30.", "Sure, opening YouTube.", null, "Knowledge is power.")
            .forEach { assertFalse(it.toString(), DontKnow.matches(it)) }
    }

    private fun verdict(q: String) = EgressPolicy.check(q, PiiScrubber { emptyMap() }.scrub(q))

    @Test fun egressBlocksSecretsAndOwnData() {
        listOf("what is my OTP", "send my password", "upi pin kya hai", "mera otp batao", "मेरा पासवर्ड क्या है",
            "what's my phone number", "read my messages", "where do I live", "meri location kya hai", "summarise my notes")
            .forEach { assertTrue(it, verdict(it) is EgressPolicy.Verdict.Block) }
    }

    @Test fun egressAllowsGeneralQuestions() {
        listOf("who won the 2011 cricket world cup", "what is the capital of Australia", "how far is the moon",
            "latest iphone price in india")
            .forEach { assertEquals(it, EgressPolicy.Verdict.Allow, verdict(it)) }
    }

    @Test fun speakableTrimsToTwoSentences() {
        val s = CloudEscalator.speakable("**Canberra** is the capital. It was chosen in 1908. Sydney and Melbourne competed.")
        assertEquals("Canberra is the capital. It was chosen in 1908.", s)
    }
}
