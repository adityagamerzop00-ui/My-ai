package com.localagent.security

import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.net.UnknownHostException

/**
 * Server-side request forgery guard for every outbound request Friday makes.
 *
 *  - Private, loopback, link-local (incl. cloud metadata 169.254.169.254), CGNAT, unique-local IPv6,
 *    multicast and unspecified addresses are blocked...
 *  - ...unless the user opted in to LAN access in Settings AND listed that host.
 *  - Cleartext http:// is allowed only to such opted-in LAN hosts; everything else must be https.
 *  - The check runs on the addresses actually used to connect ([GuardedDns]), so DNS rebinding can't slip past it.
 */
object SsrfGuard {
    data class Policy(val lanOptIn: Boolean = false, val lanHosts: Set<String> = emptySet())

    @Volatile var policy = Policy()

    sealed interface Verdict {
        object Allow : Verdict
        data class Block(val reason: String) : Verdict
    }

    enum class Scope { PUBLIC, PRIVATE, LOOPBACK, LINK_LOCAL, CGNAT, MULTICAST, UNSPECIFIED, RESERVED }

    fun isLanAllowed(host: String, p: Policy = policy) = p.lanOptIn && host.lowercase().trim('[', ']') in p.lanHosts

    /** Scheme + host check before any lookup. */
    fun checkUrl(scheme: String, host: String, p: Policy = policy): Verdict {
        val h = host.lowercase().trim('[', ']')
        return when (scheme.lowercase()) {
            "https" -> Verdict.Allow
            "http" -> if (isLanAllowed(h, p)) Verdict.Allow else Verdict.Block("cleartext http is only allowed to opted-in LAN hosts")
            else -> Verdict.Block("scheme $scheme not allowed")
        }
    }

    /** Address check after DNS. */
    fun checkAddresses(host: String, addrs: List<InetAddress>, p: Policy = policy): Verdict {
        if (addrs.isEmpty()) return Verdict.Block("no address for $host")
        val lan = isLanAllowed(host, p)
        for (a in addrs) {
            val s = scope(a)
            if (s == Scope.PUBLIC) continue
            if (lan && s in setOf(Scope.PRIVATE, Scope.LOOPBACK, Scope.LINK_LOCAL, Scope.CGNAT)) continue
            return Verdict.Block("$host resolves to a ${s.name.lowercase()} address")
        }
        // An opted-in LAN host must actually be on the LAN: never let a LAN name reach the internet over cleartext.
        return Verdict.Allow
    }

    fun check(scheme: String, host: String, resolve: (String) -> List<InetAddress>, p: Policy = policy): Verdict {
        val u = checkUrl(scheme, host, p); if (u is Verdict.Block) return u
        val addrs = try { resolve(host) } catch (e: UnknownHostException) { return Verdict.Block("unknown host $host") }
        val a = checkAddresses(host, addrs, p); if (a is Verdict.Block) return a
        if (scheme.equals("http", true) && addrs.any { scope(it) == Scope.PUBLIC })
            return Verdict.Block("cleartext to a public address is not allowed")
        return Verdict.Allow
    }

    fun scope(a: InetAddress): Scope = when (a) {
        is Inet4Address -> scope4(a.address)
        is Inet6Address -> scope6(a)
        else -> Scope.RESERVED
    }

    private fun scope4(b: ByteArray): Scope {
        val o0 = b[0].toInt() and 0xff; val o1 = b[1].toInt() and 0xff
        return when {
            o0 == 0 -> Scope.UNSPECIFIED
            o0 == 10 -> Scope.PRIVATE
            o0 == 127 -> Scope.LOOPBACK
            o0 == 169 && o1 == 254 -> Scope.LINK_LOCAL
            o0 == 172 && o1 in 16..31 -> Scope.PRIVATE
            o0 == 192 && o1 == 168 -> Scope.PRIVATE
            o0 == 100 && o1 in 64..127 -> Scope.CGNAT
            o0 == 192 && o1 == 0 && (b[2].toInt() and 0xff) == 0 -> Scope.RESERVED   // 192.0.0.0/24 IETF
            o0 == 198 && (o1 == 18 || o1 == 19) -> Scope.RESERVED                      // benchmarking
            o0 in 224..239 -> Scope.MULTICAST
            o0 >= 240 -> Scope.RESERVED
            else -> Scope.PUBLIC
        }
    }

    private fun scope6(a: Inet6Address): Scope {
        val b = a.address
        // IPv4-mapped (::ffff:a.b.c.d) and IPv4-compatible: judge the embedded IPv4 address.
        if (b.take(10).all { it.toInt() == 0 } && ((b[10].toInt() and 0xff) == 0xff && (b[11].toInt() and 0xff) == 0xff))
            return scope4(b.copyOfRange(12, 16))
        val first = b[0].toInt() and 0xff; val second = b[1].toInt() and 0xff
        return when {
            a.isAnyLocalAddress -> Scope.UNSPECIFIED
            a.isLoopbackAddress -> Scope.LOOPBACK
            first == 0xfe && (second and 0xc0) == 0x80 -> Scope.LINK_LOCAL      // fe80::/10
            (first and 0xfe) == 0xfc -> Scope.PRIVATE                           // fc00::/7 unique local
            first == 0xff -> Scope.MULTICAST
            first == 0x20 && second == 0x01 && b[2].toInt() == 0x0d && (b[3].toInt() and 0xff) == 0xb8 -> Scope.RESERVED // 2001:db8::/32
            first == 0x00 && second == 0x64 && b[2].toInt() == 0xff && (b[3].toInt() and 0xff) == 0x9b -> // 64:ff9b::/96 NAT64
                scope4(b.copyOfRange(12, 16))
            else -> Scope.PUBLIC
        }
    }
}
