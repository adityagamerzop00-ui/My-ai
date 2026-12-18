package com.localagent.security

import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.net.URI
import java.net.UnknownHostException

/**
 * Outbound URL policy for user-configured endpoints (providers, sync).
 *  - HTTPS only. Plain http is allowed only for LAN hosts and only when the user opted in (e.g. Ollama on a PC).
 *  - No user-info in URLs, no odd schemes, no empty hosts.
 *  - Private, loopback, link-local, CGNAT, multicast and metadata addresses are refused unless LAN is allowed,
 *    both for literal IPs and for what a hostname resolves to (SSRF / DNS-rebinding defence, see [GuardedDns]).
 */
object UrlGuard {
    sealed interface Verdict {
        object Allow : Verdict
        data class Block(val reason: String) : Verdict
    }

    private val LOCAL_SUFFIXES = listOf(".local", ".lan", ".internal", ".home", ".localdomain", ".home.arpa")

    fun check(url: String, allowLan: Boolean): Verdict {
        val u = runCatching { URI(url.trim()) }.getOrElse { return Verdict.Block("not a valid URL") }
        val scheme = u.scheme?.lowercase() ?: return Verdict.Block("no scheme")
        if (scheme != "https" && scheme != "http") return Verdict.Block("scheme $scheme not allowed")
        if (u.rawUserInfo != null) return Verdict.Block("credentials in URL")
        val host = u.host?.trim('[', ']')?.lowercase()?.takeIf { it.isNotEmpty() } ?: return Verdict.Block("no host")
        val lanHost = isLanHostName(host) || (isIpLiteral(host) && isPrivateLiteral(host))
        if (host == "169.254.169.254" || host == "metadata.google.internal") return Verdict.Block("cloud metadata address")
        if (lanHost && !allowLan) return Verdict.Block("local network address (turn on LAN access in Settings)")
        if (scheme == "http" && !(allowLan && lanHost)) return Verdict.Block("cleartext http is only allowed for LAN hosts with LAN access on")
        return Verdict.Allow
    }

    fun isLanHostName(host: String): Boolean {
        val h = host.lowercase().trimEnd('.')
        return h == "localhost" || h.endsWith(".localhost") || LOCAL_SUFFIXES.any { h.endsWith(it) } || (!h.contains('.') && !isIpLiteral(h))
    }

    fun isIpLiteral(host: String): Boolean = IPV4.matches(host) || (host.contains(':') && host.all { it.isLetterOrDigit() || it == ':' || it == '.' })

    /** Literal IPv4/IPv6 check without any DNS lookup. */
    fun isPrivateLiteral(host: String): Boolean {
        IPV4.matchEntire(host)?.let { m ->
            val o = m.groupValues.drop(1).map { it.toInt() }
            if (o.any { it > 255 }) return true                     // malformed: treat as unsafe
            return isPrivateV4(o[0], o[1])
        }
        if (!host.contains(':')) return false
        val addr = runCatching { InetAddress.getByName(host) }.getOrNull() ?: return true   // literal: no DNS involved
        return isPrivate(addr)
    }

    fun isPrivate(a: InetAddress): Boolean {
        if (a.isAnyLocalAddress || a.isLoopbackAddress || a.isLinkLocalAddress || a.isSiteLocalAddress || a.isMulticastAddress) return true
        val b = a.address
        if (a is Inet4Address) return isPrivateV4(b[0].toInt() and 0xff, b[1].toInt() and 0xff)
        if (a is Inet6Address) {
            val first = b[0].toInt() and 0xff
            if (first and 0xfe == 0xfc) return true                 // fc00::/7 unique local
            // IPv4-mapped ::ffff:a.b.c.d
            if (b.size == 16 && (0 until 10).all { b[it].toInt() == 0 } && b[10].toInt() == -1 && b[11].toInt() == -1)
                return isPrivateV4(b[12].toInt() and 0xff, b[13].toInt() and 0xff)
        }
        return false
    }

    private fun isPrivateV4(a: Int, b: Int): Boolean = a == 0 || a == 10 || a == 127 || (a == 169 && b == 254) ||
        (a == 172 && b in 16..31) || (a == 192 && b == 168) || (a == 100 && b in 64..127) || a >= 224

    /** Resolve [host] and refuse if any address is private (unless LAN allowed). Returns the addresses. */
    fun resolveChecked(host: String, allowLan: Boolean, lookup: (String) -> List<InetAddress> = { InetAddress.getAllByName(it).toList() }): List<InetAddress> {
        val addrs = lookup(host)
        if (!allowLan && addrs.any { isPrivate(it) }) throw UnknownHostException("$host resolves to a private address (blocked)")
        return addrs
    }

    private val IPV4 = Regex("^(\\d{1,3})\\.(\\d{1,3})\\.(\\d{1,3})\\.(\\d{1,3})$")
}

/** OkHttp DNS that applies [UrlGuard.resolveChecked], so redirects and rebinding can't reach the LAN. */
class GuardedDns(private val allowLan: () -> Boolean) : okhttp3.Dns {
    override fun lookup(hostname: String): List<InetAddress> = UrlGuard.resolveChecked(hostname, allowLan())
}
