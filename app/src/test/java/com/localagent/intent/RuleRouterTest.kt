package com.localagent.intent

import org.junit.Assert.*
import org.junit.Test

class RuleRouterTest {
    private val r = RuleRouter()

    @Test fun openApp() { assertEquals(RuleRouter.Hit("open_app", mapOf("app" to "spotify")), r.route("Open Spotify")) }
    @Test fun openAppHinglish() { assertEquals("youtube", r.route("youtube kholo")!!.args["app"]) }
    @Test fun timerWords() { assertEquals(300, r.route("set a timer for five minutes")!!.args["seconds"]) }
    @Test fun alarmPm() { val h = r.route("alarm at 7:30 pm")!!; assertEquals(19, h.args["hour"]); assertEquals(30, h.args["minute"]) }
    @Test fun alarmMidnight() { assertEquals(0, r.route("set alarm for 12 am")!!.args["hour"]) }
    @Test fun toggle() { val h = r.route("turn on the torch")!!; assertEquals("flashlight", h.args["setting"]); assertEquals(true, h.args["on"]) }
    @Test fun callHinglish() { assertEquals("mummy", r.route("mummy ko call karo")!!.args["contact"]) }
    @Test fun fallsThroughToLlm() { assertNull(r.route("play something chill for studying")) }
    @Test fun tapEnglish() {
        val h = r.route("tap Text")!!
        assertEquals("ui_action", h.tool); assertEquals("tap", h.args["command"]); assertEquals("text", h.args["text"])
    }
    @Test fun tapHinglish() {
        val h = r.route("Text par tap karo")!!
        assertEquals("ui_action", h.tool); assertEquals("text", h.args["text"])
    }
    @Test fun capCutOpenHinglishAndHindi() {
        assertEquals("open_app", r.route("CapCut kholo")!!.tool)
        assertEquals("capcut", r.route("CapCut kholo")!!.args["app"])
        val hi = r.route("कैपकट खोलो")!!
        assertEquals("open_app", hi.tool); assertEquals("कैपकट", hi.args["app"])
    }
    @Test fun scrollAndBackHinglish() {
        assertEquals("scroll_down", r.route("neeche scroll karo")!!.args["command"])
        assertEquals("scroll_up", r.route("scroll up")!!.args["command"])
        assertEquals("back", r.route("back karo")!!.args["command"])
        assertEquals("back", r.route("peeche jao")!!.args["command"])
        assertEquals("home", r.route("go home")!!.args["command"])
    }
}
