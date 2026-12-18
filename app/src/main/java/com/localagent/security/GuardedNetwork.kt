package com.localagent.security

import com.localagent.log.FridayLog
import okhttp3.Dns
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Response
import java.io.IOException
import java.net.InetAddress
import java.net.UnknownHostException

/** DNS that refuses to hand OkHttp any address [SsrfGuard] blocks; runs on every connection. */
object GuardedDns : Dns {
    override fun lookup(hostname: String): List<InetAddress> {
        val addrs = Dns.SYSTEM.lookup(hostname)
        when (val v = SsrfGuard.checkAddresses(hostname, addrs)) {
            is SsrfGuard.Verdict.Block -> { FridayLog.w("NET", "blocked: ${v.reason}"); throw UnknownHostException("blocked by SSRF guard: ${v.reason}") }
            SsrfGuard.Verdict.Allow -> return addrs
        }
    }
}

/** Rejects cleartext and non-allowed schemes before a socket is opened, and on every redirect hop. */
object SchemeGuard : Interceptor {
    class Blocked(msg: String) : IOException(msg)
    override fun intercept(chain: Interceptor.Chain): Response {
        val url = chain.request().url
        when (val v = SsrfGuard.checkUrl(url.scheme, url.host)) {
            is SsrfGuard.Verdict.Block -> { FridayLog.w("NET", "blocked ${url.scheme}://${url.host}: ${v.reason}"); throw Blocked(v.reason) }
            SsrfGuard.Verdict.Allow -> {}
        }
        return chain.proceed(chain.request())
    }
}

/** Every OkHttp client in the app should start from here. */
fun OkHttpClient.Builder.guarded(): OkHttpClient.Builder = dns(GuardedDns).addInterceptor(SchemeGuard).addNetworkInterceptor(SchemeGuard)
