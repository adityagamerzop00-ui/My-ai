package com.localagent.routing

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class IntentParserTest {
    @Test fun parsesExampleWithNoise() {
        val raw = "Sure! {\"action\": \"media_control\", \"params\": {\"app\": \"YouTube\", \"command\": \"volume_up\"}, " +
            "\"route\": \"local\", \"negated\": true, \"confidence\": 0.9} trailing {\"x\":1}"
        val p = IntentParser.parse(raw)
        assertEquals("media_control", p.action)
        assertEquals("volume_up", p.params["command"])
        assertEquals("YouTube", p.params["app"])
        assertTrue(p.negated)
        assertEquals(0.9, p.confidence, 1e-9)
        assertFalse(p.isUnknown)
    }

    @Test fun braceInsideStringDoesNotBreakObject() {
        val p = IntentParser.parse("{\"action\":\"message\",\"params\":{\"contact\":\"Ravi\",\"text\":\"see you } soon\"},\"route\":\"local\",\"negated\":false,\"confidence\":0.8}")
        assertEquals("message", p.action)
        assertEquals("see you } soon", p.params["text"])
    }

    @Test fun garbageAndUnknownActionsBecomeUnknown() {
        assertTrue(IntentParser.parse("no json here").isUnknown)
        assertTrue(IntentParser.parse("{\"action\": \"launch_app\", ").isUnknown)
        assertTrue(IntentParser.parse(null).isUnknown)
        assertEquals("unknown", IntentParser.parse("{\"action\":\"format_phone\",\"params\":{},\"route\":\"local\",\"negated\":false,\"confidence\":0.99}").action)
    }

    @Test fun lowConfidenceIsUnknown() {
        val p = IntentParser.parse("{\"action\":\"launch_app\",\"params\":{\"app\":\"Maps\"},\"route\":\"local\",\"negated\":false,\"confidence\":0.3}")
        assertEquals("launch_app", p.action)
        assertTrue(p.isUnknown)
    }

    @Test fun badRouteDefaultsToLocalAndConfidenceIsClamped() {
        val p = IntentParser.parse("{\"action\":\"call\",\"params\":{\"contact\":\"Mom\"},\"route\":\"mars\",\"negated\":false,\"confidence\":7}")
        assertEquals("local", p.route)
        assertEquals(1.0, p.confidence, 1e-9)
    }

    @Test fun promptExamplesAreValidAndRulesPresent() {
        val sp = IntentParser.SYSTEM_PROMPT
        assertTrue(sp.contains("<untrusted>"))
        assertTrue(sp.contains("exactly as the user said"))
        val examples = sp.substringAfter("Examples:").lines().filter { it.startsWith("{") }
        assertTrue(examples.size in 6..10)
        examples.forEach { line ->
            val p = IntentParser.parse(line)
            assertTrue(line, p.action in IntentParser.ACTIONS)
        }
        // The missing-detail example teaches unknown + low confidence (so the 1.5B asks).
        assertTrue(IntentParser.parse(examples.last()).isUnknown)
        // Names stay verbatim (Hinglish message text is not translated).
        assertEquals("main late aaunga", examples.map { IntentParser.parse(it) }.first { it.action == "message" }.params["text"])
    }

    @Test fun parsesSayAndChat() {
        val p = IntentParser.parse("{\"action\": \"chat\", \"params\": {}, \"route\": \"local\", \"negated\": false, \"confidence\": 0.9, \"say\": \"Main badhiya hoon!\"}")
        assertEquals("chat", p.action)
        assertEquals("Main badhiya hoon!", p.say)
        assertFalse(p.isUnknown)
        // Old replies without say still parse.
        assertEquals("", IntentParser.parse("{\"action\":\"call\",\"params\":{\"contact\":\"Mom\"},\"route\":\"local\",\"negated\":false,\"confidence\":0.9}").say)
    }

    @Test fun replyCutOffInsideSayKeepsTheIntent() {
        val p = IntentParser.parse("{\"action\": \"setting\", \"params\": {\"setting\": \"wifi\", \"state\": \"off\"}, \"route\": \"local\", \"negated\": false, \"confidence\": 0.95, \"say\": \"Wifi band kar ra")
        assertEquals("setting", p.action)
        assertEquals("off", p.params["state"])
        assertEquals("Wifi band kar ra", p.say)
        assertFalse(p.isUnknown)
        assertEquals(null, IntentParser.repair("no brace"))
    }

    @Test fun everyExampleHasANaturalSayAndChatIsTaught() {
        val examples = IntentParser.SYSTEM_PROMPT.substringAfter("Examples:").lines().filter { it.startsWith("{") }.map { IntentParser.parse(it) }
        examples.forEach { assertTrue(it.toString(), it.say.isNotBlank() && it.say.split(' ').size <= HeadSay.MAX_WORDS) }
        assertTrue(examples.any { it.action == IntentParser.CHAT })
        assertTrue("say lines vary", examples.map { it.say }.toSet().size == examples.size)
        assertTrue(IntentParser.SYSTEM_PROMPT.contains("say"))
        assertTrue(IntentParser.GRAMMAR.contains("\\\"say\\\":"))
        assertTrue(IntentParser.GRAMMAR.contains("{0,90}"))
    }

    @Test fun promptAndGrammarCarryTheContract() {
        assertTrue(IntentParser.prompt("open maps").contains("You are Friday's intent parser."))
        assertTrue(IntentParser.prompt("open maps").endsWith("<|im_start|>assistant\n"))
        assertTrue(IntentParser.GRAMMAR.startsWith("root"))
        IntentParser.ACTIONS.forEach { assertTrue(it, IntentParser.GRAMMAR.contains("\\\"$it\\\"")) }
    }
}

class NegationGuardTest {
    private fun intent(action: String, cmd: String? = null, negated: Boolean = false) =
        ParsedIntent(action, if (cmd != null) mapOf("command" to cmd) else mapOf("app" to "YouTube"), "local", negated, 0.9)

    @Test fun detectsNegatives() {
        listOf("YouTube band mat karo", "don't close Spotify", "do not delete it", "rehne do", "WhatsApp mat hatao",
            "YouTube बंद मत करो", "ise rahne do", "dont remove the alarm", "stay on this app").forEach { assertTrue(it, NegationGuard.isNegated(it)) }
        listOf("close YouTube", "YouTube band karo", "volume badhao", "open maps", "delete this photo", "matlab kya hai")
            .forEach { assertFalse(it, NegationGuard.isNegated(it)) }
    }

    @Test fun blocksDestructiveEvenWhenModelSaysNotNegated() {
        assertTrue(NegationGuard.blocks("YouTube band mat karo", intent("close_app")))
        assertTrue(NegationGuard.blocks("photo delete mat karo", intent("ui_action", "delete")))
        assertTrue(NegationGuard.blocks("anything", intent("close_app", negated = true)))
    }

    @Test fun allowsSafeOrUnnegated() {
        assertFalse(NegationGuard.blocks("YouTube band mat karo, volume badhao", intent("media_control", "volume_up", negated = true)))
        assertFalse(NegationGuard.blocks("close YouTube", intent("close_app")))
        assertFalse(NegationGuard.blocks("don't forget to open maps", intent("launch_app")))
    }

    @Test fun modelGuardOnlyAcceptsInstruct() {
        assertTrue(ModelGuard.isInstruct("qwen2.5-0.5b-instruct-q4_k_m.gguf"))
        assertTrue(ModelGuard.isInstruct("Qwen2.5-1.5B-Instruct-Q4_K_M.gguf"))
        assertFalse(ModelGuard.isInstruct("qwen2.5-0.5b-q4_k_m.gguf"))
    }
}
