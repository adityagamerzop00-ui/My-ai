package com.localagent.security

import com.localagent.security.SsrfGuard.Policy
import com.localagent.security.SsrfGuard.Scope
import com.localagent.security.SsrfGuard.Verdict
import org.junit.Assert.*
import org.junit.Test
import java.net.InetAddress

class SsrfGuardTest {
    private fun ip(s: String) = InetAddress.getByName(s)   // literals only: no DNS
    private fun resolver(vararg ips: String): (String) -> List<InetAddress> = { ips.map(::ip) }

    @Test fun classifiesIpv4() {
        assertEquals(Scope.LOOPBACK, SsrfGuard.scope(ip("127.0.0.1")))
        assertEquals(Scope.PRIVATE, SsrfGuard.scope(ip("10.1.2.3")))
        assertEquals(Scope.PRIVATE, SsrfGuard.scope(ip("172.16.0.1")))
        assertEquals(Scope.PUBLIC, SsrfGuard.scope(ip("172.32.0.1")))
        assertEquals(Scope.PRIVATE, SsrfGuard.scope(ip("192.168.1.20")))
        assertEquals(Scope.LINK_LOCAL, SsrfGuard.scope(ip("169.254.169.254")))
        assertEquals(Scope.CGNAT, SsrfGuard.scope(ip("100.64.0.1")))
        assertEquals(Scope.UNSPECIFIED, SsrfGuard.scope(ip("0.0.0.0")))
        assertEquals(Scope.MULTICAST, SsrfGuard.scope(ip("224.0.0.1")))
        assertEquals(Scope.PUBLIC, SsrfGuard.scope(ip("8.8.8.8")))
    }

    @Test fun classifiesIpv6() {
        assertEquals(Scope.LOOPBACK, SsrfGuard.scope(ip("::1")))
        assertEquals(Scope.LINK_LOCAL, SsrfGuard.scope(ip("fe80::1")))
        assertEquals(Scope.PRIVATE, SsrfGuard.scope(ip("fd12:3456::1")))
        assertEquals(Scope.LOOPBACK, SsrfGuard.scope(ip("::ffff:127.0.0.1")))
        assertEquals(Scope.PUBLIC, SsrfGuard.scope(ip("2606:4700:4700::1111")))
    }

    @Test fun blocksPrivateTargetsByDefault() {
        val p = Policy()
        assertTrue(SsrfGuard.check("https", "evil.example", resolver("127.0.0.1"), p) is Verdict.Block)
        assertTrue(SsrfGuard.check("https", "meta", resolver("169.254.169.254"), p) is Verdict.Block)
        assertTrue(SsrfGuard.check("https", "x", resolver("8.8.8.8", "10.0.0.5"), p) is Verdict.Block)   // any bad address blocks
        assertEquals(Verdict.Allow, SsrfGuard.check("https", "en.wikipedia.org", resolver("208.80.154.224"), p))
    }

    @Test fun cleartextOnlyToOptedInLan() {
        val off = Policy()
        val on = Policy(lanOptIn = true, lanHosts = setOf("mypc.local"))
        assertTrue(SsrfGuard.check("http", "example.com", resolver("93.184.216.34"), on) is Verdict.Block)
        assertTrue(SsrfGuard.check("http", "mypc.local", resolver("192.168.1.9"), off) is Verdict.Block)
        assertEquals(Verdict.Allow, SsrfGuard.check("http", "mypc.local", resolver("192.168.1.9"), on))
        // A LAN name that resolves to the internet must not get cleartext.
        assertTrue(SsrfGuard.check("http", "mypc.local", resolver("93.184.216.34"), on) is Verdict.Block)
        // Opt-in without listing the host is not enough.
        assertTrue(SsrfGuard.check("https", "other.local", resolver("192.168.1.10"), on) is Verdict.Block)
        assertTrue(SsrfGuard.checkUrl("ftp", "x", on) is Verdict.Block)
    }
}
