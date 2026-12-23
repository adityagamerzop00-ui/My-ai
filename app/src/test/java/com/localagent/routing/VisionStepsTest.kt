package com.localagent.routing

import com.localagent.accessibility.Bounds
import com.localagent.accessibility.NodeSnap
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VisionStepsTest {
    @Test fun parsesTapByLabelAndCoords() {
        val s = VisionSteps.parseStep("""{"action":"tap","label":"Text","x":500,"y":842}""")!!
        assertEquals("tap", s.action); assertEquals("Text", s.label); assertEquals(500, s.x); assertEquals(842, s.y)
    }

    @Test fun coordsAreClampedAndNegativeDropped() {
        val s = VisionSteps.parseStep("""{"action":"tap","x":1500,"y":-5}""")!!
        assertEquals(1000, s.x); assertNull(s.y)
    }

    @Test fun fencesAndTypeStep() {
        val s = VisionSteps.parseStep("```json\n{\"action\":\"type\",\"text\":\"hello caption\"}\n```")!!
        assertEquals("type", s.action); assertEquals("hello caption", s.text)
    }

    @Test fun garbageAndUnknownActionsAreNull() {
        assertNull(VisionSteps.parseStep("no json at all"))
        assertNull(VisionSteps.parseStep(null))
        assertNull(VisionSteps.parseStep("""{"action":"explode"}"""))
    }

    @Test fun doneStepCarriesSay() {
        val s = VisionSteps.parseStep("""{"action":"done","say":"Export started"}""")!!
        assertEquals("done", s.action); assertEquals("Export started", s.say)
    }

    @Test fun dumpFormatsLabelsFlagsAndRelativeCoords() {
        val nodes = listOf(
            NodeSnap("android.widget.TextView", text = "Text", clickable = true, bounds = Bounds(0, 800, 100, 900)),
            NodeSnap("android.widget.EditText", desc = "Search", editable = true, bounds = Bounds(0, 0, 1000, 100)),
            NodeSnap("android.view.View") // nothing: filtered out
        )
        val d = VisionSteps.formatDump("com.lemon.lvoverseas", nodes, 1000, 2000)
        assertTrue(d.text.contains("com.lemon.lvoverseas"))
        assertTrue(d.text.contains("\"Text\" [clickable] @(50,425)"))
        assertTrue(d.text.contains("\"Search\" [editable] @(500,25)"))
        assertFalse(d.text.contains("#2"))
    }

    @Test fun promptCarriesTaskScreenAndHistory() {
        val p = VisionSteps.buildPrompt("CapCut mein text add karo", "App package: com.lemon.lvoverseas\nElements:\n#0 \"Text\"", listOf("tapped \"New project\""), hasImage = true)
        assertTrue(p.contains("CapCut mein text add karo"))
        assertTrue(p.contains("com.lemon.lvoverseas"))
        assertTrue(p.contains("tapped \"New project\""))
        assertTrue(p.contains("exactly one JSON"))
        assertTrue(p.contains("photo attached"))
    }

    @Test fun touchTaskHeuristic() {
        assertTrue(VisionSteps.looksLikeTouchTask("video ko slow motion banao"))
        assertTrue(VisionSteps.looksLikeTouchTask("CapCut mein sticker lagao"))
        assertTrue(VisionSteps.looksLikeTouchTask("टेक्स्ट जोड़ो"))
        assertFalse(VisionSteps.looksLikeTouchTask("kal ka mausam kaisa rahega"))
        assertFalse(VisionSteps.looksLikeTouchTask("what is the capital of france"))
    }
}
