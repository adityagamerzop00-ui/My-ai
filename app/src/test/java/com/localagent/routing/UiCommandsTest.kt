package com.localagent.routing

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import com.localagent.intent.AppCatalog

class UiCommandsTest {
    @Test fun englishCapCutFlow() {
        val steps = UiCommands.textSteps("Open CapCut, add text and export the video")
        assertEquals(UiStep.OpenApp("capcut"), steps[0])
        assertTrue(steps.contains(UiStep.Tap("Text")))
        assertTrue(steps.contains(UiStep.Tap("Add text")))
        assertTrue(steps.contains(UiStep.Tap("Export")))
        assertTrue(steps.indexOf(UiStep.Tap("Text")) < steps.indexOf(UiStep.Tap("Export")))
    }

    @Test fun hinglishCapCutFlow() {
        val steps = UiCommands.textSteps("CapCut mein naya project kholo, text add karo aur export karo")
        assertEquals(UiStep.OpenApp("capcut"), steps.first())
        assertTrue(steps.contains(UiStep.Tap("New project")))
        assertTrue(steps.contains(UiStep.Tap("Text")))
        assertTrue(steps.contains(UiStep.Tap("Add text")))
        assertTrue(steps.contains(UiStep.Tap("Export")))
    }

    @Test fun hindiDevanagariCapCutFlow() {
        val steps = UiCommands.textSteps("कैपकट खोलो, टेक्स्ट जोड़ो")
        assertEquals(UiStep.OpenApp("कैपकट"), steps.first())
        assertTrue(steps.contains(UiStep.Tap("Text")))
        assertTrue(steps.contains(UiStep.Tap("Add text")))
    }

    @Test fun foregroundAssumedWhenNoAppNamed() {
        assertEquals(listOf(UiStep.Tap("Text"), UiStep.Tap("Add text")), UiCommands.textSteps("text add karo"))
    }

    @Test fun rescueActsOnHinglishAndRefusesNegated() {
        val i = UiCommands.rescueIntent("CapCut mein text add karo, export karo")!!
        assertEquals("ui_action", i.action)
        assertEquals("local", i.route)
        assertFalse(i.isUnknown)
        assertEquals("capcut", i.params["app"])
        assertTrue(UiCommands.isLocalActionable("CapCut mein text add karo"))
        assertNull(UiCommands.rescueIntent("CapCut band mat karo"))
        assertNull(UiCommands.rescueIntent("text add mat karo"))
        assertNull(UiCommands.rescueIntent("टेक्स्ट जोड़ो मत करो"))
    }

    @Test fun rescueLaunchesNamedAppAlone() {
        val i = UiCommands.rescueIntent("youtube kholo")!!
        assertEquals("launch_app", i.action)
        assertEquals("youtube", i.params["app"])
    }

    @Test fun stepsForParserParams() {
        val intent = ParsedIntent("ui_action", mapOf("app" to "CapCut", "command" to "add_text", "text" to "Text"), "local", false, 0.9)
        val steps = UiCommands.stepsFor(intent, "CapCut mein text add karo")
        assertEquals(UiStep.OpenApp("CapCut"), steps.first())
        assertTrue(steps.contains(UiStep.Tap("Text")))
        assertTrue(steps.contains(UiStep.Tap("Add text")))
    }

    @Test fun stepsForTapScrollAndBackParams() {
        val tap = ParsedIntent("ui_action", mapOf("command" to "tap", "text" to "Export"), "local", false, 0.9)
        assertTrue(UiCommands.stepsFor(tap, "Export dabao").contains(UiStep.Tap("Export")))
        val scroll = ParsedIntent("ui_action", mapOf("command" to "scroll_down"), "local", false, 0.9)
        assertEquals(listOf(UiStep.ScrollDown), UiCommands.stepsFor(scroll, "scroll down"))
        val back = ParsedIntent("ui_action", mapOf("command" to "back"), "local", false, 0.9)
        assertEquals(listOf(UiStep.Back), UiCommands.stepsFor(back, "back karo"))
    }

    @Test fun importVideoOpensNewProject() {
        // 0.6.3 phone log follow-up inside CapCut: "import the video on it" must start a project locally.
        assertEquals(listOf(UiStep.Tap("New project")), UiCommands.textSteps("import the video on it"))
        assertTrue(UiCommands.isLocalActionable("import the video on it"))
        val i = UiCommands.rescueIntent("Friday import video karo")!!
        assertEquals("ui_action", i.action)
        assertEquals("New project", i.params["text"])
    }

    @Test fun onlyAppCommandsAreLocalActionable() {
        assertTrue(UiCommands.isLocalActionable("CapCut mein sticker lagao"))
        assertFalse(UiCommands.isLocalActionable("kal ka mausam kaisa rahega"))
        assertFalse(UiCommands.isLocalActionable("volume badhao"))
    }

    @Test fun editVideoOnGarbleOpensCapCut() {
        // The 0.6.2 phone log: "you can edit video on kepard" (CapCut misheard) dissolved to the
        // 1.5B, which opened Friday itself. The lexicon now opens the default video editor.
        assertEquals(listOf(UiStep.OpenApp("capcut")), UiCommands.textSteps("you can edit video on kepard"))
        val i = UiCommands.rescueIntent("you can edit video on kepard")!!
        assertEquals("launch_app", i.action)
        assertEquals("capcut", i.params["app"])
    }

    @Test fun editVideoNamedEditorWins() {
        val named = UiCommands.textSteps("edit video in kinemaster")
        assertEquals("kinemaster", AppCatalog.lookup((named.first() as UiStep.OpenApp).spoken)?.key)
        assertEquals(UiStep.OpenApp("capcut"), UiCommands.textSteps("make a video").first())
        assertTrue(UiCommands.isLocalActionable("video edit karo"))
    }
}
