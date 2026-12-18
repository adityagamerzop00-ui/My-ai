package com.localagent.research

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.CookieJar
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import com.localagent.security.guarded
import java.util.concurrent.TimeUnit

/**
 * The only way Module E talks to the network.
 *  - HTTPS only, allowlisted hosts only
 *  - no cookies, no cache, no Referer, a generic User-Agent, no device or app identifiers
 *  - short timeouts, response capped at 256 KB
 */
class PrivateHttp(private val allowedHosts: Set<String> = DEFAULT_HOSTS) {
    private val client = OkHttpClient.Builder()
        .guarded()                                           // SSRF guard: no private/loopback/link-local targets
        .cookieJar(CookieJar.NO_COOKIES)
        .cache(null)
        .followRedirects(false)                              // a redirect could leave the allowlist
        .connectTimeout(4, TimeUnit.SECONDS).readTimeout(6, TimeUnit.SECONDS).callTimeout(8, TimeUnit.SECONDS)
        .addNetworkInterceptor { chain ->
            chain.proceed(chain.request().newBuilder()
                .removeHeader("Referer").removeHeader("Cookie")
                .header("User-Agent", "Mozilla/5.0")
                .header("Accept-Language", "en").build())
        }
        .build()

    class EgressDenied(host: String) : Exception("host not allowed: $host")

    suspend fun getText(url: HttpUrl): String = withContext(Dispatchers.IO) {
        if (!url.isHttps || url.host !in allowedHosts) throw EgressDenied(url.host)
        val safe = EgressRedactor.redact(url)
        if (safe != url) com.localagent.log.FridayLog.w("EGRESS", "redacted PII from query to ${url.host}")
        client.newCall(Request.Builder().url(safe).get().build()).execute().use { r ->
            if (!r.isSuccessful) error("HTTP ${r.code} from ${url.host}")
            val src = r.body?.source() ?: return@use ""
            src.request(MAX_BYTES)                           // read at most MAX_BYTES (or less at EOF)
            src.buffer.readUtf8(minOf(src.buffer.size, MAX_BYTES))
        }
    }

    companion object {
        const val MAX_BYTES = 256L * 1024
        val DEFAULT_HOSTS = setOf(
            "en.wikipedia.org", "hi.wikipedia.org",
            "api.duckduckgo.com",
            "api.open-meteo.com", "geocoding-api.open-meteo.com",
            "api.frankfurter.app")
    }
}

/** Last line of defence on egress: any query value that still carries a phone, email, ID, card etc. is redacted. */
object EgressRedactor {
    private val scrubber = PiiScrubber { emptyMap() }
    fun redact(url: HttpUrl): HttpUrl {
        val b = url.newBuilder()
        var changed = false
        for (name in url.queryParameterNames) {
            val values = url.queryParameterValues(name)
            val clean = values.map { v -> v?.let { scrubber.scrub(it).text } }
            if (clean != values) { changed = true; b.removeAllQueryParameters(name); clean.forEach { b.addQueryParameter(name, it) } }
        }
        return if (changed) b.build() else url
    }
}
