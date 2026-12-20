package com.localagent.routing

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RouterLineTest {
    @Test fun formatsSmartRouterHit() {
        val l = RouterLine("open youtube", RouterLog.Model.QWEN_05B, "launch_app", "local", RouterLog.Status.ok, 0.9, 412, 38, null)
        val line = l.full()
        assertTrue(line.startsWith("ROUTER ts="))
        assertTrue(line.contains("cmd=\"open youtube\" complexity="))
        assertTrue(line.contains("model=Qwen 0.5B action=launch_app route=local status=ok outcome=ok conf=0.90"))
        assertTrue(line.endsWith("parse_ms=412 exec_ms=38 reason=-"))
    }

    @Test fun truncatesAndCleansCommand() {
        val long = "please   \"turn\" on\nthe " + "x".repeat(100)
        val c = RouterLog.cmd(long)
        assertEquals(RouterLog.MAX_CMD, c.length)
        assertTrue(c.startsWith("please 'turn' on the x"))
        assertTrue(c.endsWith("…"))
        assertEquals("short", RouterLog.cmd("  short "))
    }

    @Test fun traceFallbackTo15bWithReason() {
        val t = RouterTrace("what is the capital of france")
        t.parseMs = 300; t.conf = 0.3
        t.fallback("low_conf")
        t.model = RouterLog.Model.QWEN_15B; t.route = "local"
        val line = t.take()!!
        assertTrue(line.startsWith("ts="))
        assertTrue(line.contains("cmd=\"what is the capital of france\" complexity="))
        assertTrue(line.contains("model=Qwen 1.5B action=chat route=local status=fallback outcome=fallback conf=0.30"))
        assertTrue(line.endsWith("parse_ms=300 exec_ms=0 reason=low_conf"))
        assertNull("emits once", t.take())
    }

    @Test fun statusEscalatesAndReasonsJoin() {
        val t = RouterTrace("call mom")
        t.fallback("timeout"); t.needsConfirm(); t.fallback("timeout")
        assertEquals(RouterLog.Status.needs_confirm, t.line().status)
        t.failed("exec_failed"); t.needsConfirm()
        val l = t.line()
        assertEquals(RouterLog.Status.failed, l.status)
        assertEquals("timeout,exec_failed", l.reason)
    }

    @Test fun clampsConfidenceAndTimes() {
        val f = RouterLine("x", RouterLog.Model.RULES, "", "", RouterLog.Status.ok, 1.7, -5, -1, " ").format()
        assertTrue(f, f.contains("action=- route=- status=ok outcome=ok conf=1.00 latency_ms=0 parse_ms=0 exec_ms=0 reason=-"))
    }
}
