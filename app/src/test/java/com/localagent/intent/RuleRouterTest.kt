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
}
