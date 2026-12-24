package com.localagent.providers

import com.localagent.data.kb.ManifestStore
import com.localagent.log.FridayLog
import com.localagent.security.GuardedDns
import com.localagent.security.UrlGuard
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/**
 * Provider registry and dispatcher. Providers come from providers.json manifests (bundled + app files, hot-reloaded),
 * are tried in priority order, and each has a circuit breaker so a failing endpoint is skipped (failover).
 * Every URL passes [UrlGuard]; DNS goes through [GuardedDns]; headers are resolved from the vault at dispatch time
 * and are never logged (only provider id, HTTP status and timing are).
 */
class ProviderRegistry(
    private val manifests: ManifestStore,
    private val secret: (String) -> String?,
    private val allowLan: () -> Boolean
) {
    @Volatile var all: List<Provider> = emptyList(); private set
    private val breakers = ConcurrentHashMap<String, CircuitBreaker>()

    private val guard = Interceptor { chain ->
        val url = chain.request().url.toString()
        when (val v = UrlGuard.check(url, allowLan())) {
            is UrlGuard.Verdict.Block -> throw IOException("blocked by URL guard: ${v.reason}")
            UrlGuard.Verdict.Allow -> chain.proceed(chain.request())
        }
    }
    private val client: OkHttpClient = OkHttpClient.Builder()
        .dns(com.localagent.security.GuardedDns)     // Module 1 SSRF guard (LAN only when opted in)
        .addNetworkInterceptor(guard)                      // every hop, including redirects
        .connectTimeout(10, TimeUnit.SECONDS).readTimeout(60, TimeUnit.SECONDS)
        .build()

    fun reload(): List<Provider> {
        val loaded = manifests.load(KIND).mapNotNull { Provider.decode(it) ?: run { FridayLog.w("PROV", "invalid provider ${it.optString("id")}"); null } }
        // Built-in Gemini (vision + chat) so saving one vault key — gemini_key — is enough; it only
        // becomes usable once that key exists (see usable()). Model overridable via vault gemini_model.
        val gemini = if (loaded.any { it.id == "gemini" }) emptyList() else listOf(
            Provider(id = "gemini", dialect = Dialect.GEMINI,
                baseUrl = "https://generativelanguage.googleapis.com",
                model = secret("gemini_model")?.takeIf { it.isNotBlank() } ?: "gemini-2.5-flash",
                headers = mapOf("x-goog-api-key" to "{{vault:gemini_key}}"),
                priority = 50, maxTokens = 512))
        all = (loaded + gemini).sortedBy { it.priority }
        FridayLog.i("PROV", "loaded ${all.size} provider(s): ${all.joinToString { "${it.id}(${it.dialect.name.lowercase()})" }}")
        return all
    }

    /** Enabled, with every vault secret its headers need present. */
    fun usable(): List<Provider> = all.filter { p -> p.enabled && p.headers.values.flatMap(Templates::secretsIn).all { secret(it) != null } }

    fun breaker(id: String) = breakers.getOrPut(id) { CircuitBreaker() }

    /** Complete with failover. [onDelta] gets streamed text when given (SSE / NDJSON).
     *  With [imageBase64] (Gemini vision), Gemini providers are tried first and get the image part;
     *  other providers still receive the (text) prompt, which carries the screen dump. */
    suspend fun complete(prompt: String, system: String? = null, onDelta: ((String) -> Unit)? = null, imageBase64: String? = null): Result<Pair<String, String>> {
        val usableNow = usable()
        val candidates = if (imageBase64 != null) usableNow.filter { it.dialect == Dialect.GEMINI } + usableNow.filter { it.dialect != Dialect.GEMINI } else usableNow
        if (candidates.isEmpty()) return Result.failure(IllegalStateException("no usable provider (check providers.json and API keys)"))
        var last: Throwable? = null
        for (p in candidates) {
            val b = breaker(p.id)
            if (!b.allow()) { FridayLog.i("PROV", "${p.id}: circuit open, skipped"); continue }
            val t0 = System.currentTimeMillis()
            val r = runCatching { call(p, prompt, system, onDelta, imageBase64) }
            if (r.isSuccess) {
                b.onSuccess(); FridayLog.i("PROV", "${p.id}: ok in ${System.currentTimeMillis() - t0} ms")
                return Result.success(p.id to r.getOrThrow())
            }
            b.onFailure(); last = r.exceptionOrNull()
            FridayLog.w("PROV", "${p.id}: failed in ${System.currentTimeMillis() - t0} ms (${last?.javaClass?.simpleName}: ${last?.message?.take(120)}), breaker=${b.state}")
        }
        return Result.failure(last ?: IllegalStateException("all providers unavailable"))
    }

    private suspend fun call(p: Provider, prompt: String, system: String?, onDelta: ((String) -> Unit)?, imageBase64: String? = null): String = withContext(Dispatchers.IO) {
        val wire = if (imageBase64 != null && p.dialect == Dialect.GEMINI) Dialects.buildVision(p, prompt, system, imageBase64)
            else Dialects.build(p, prompt, stream = onDelta != null, system = system)
        when (val v = UrlGuard.check(wire.url, allowLan())) {
            is UrlGuard.Verdict.Block -> throw IOException("blocked: ${v.reason}")
            UrlGuard.Verdict.Allow -> {}
        }
        val vars = mapOf("model" to p.model)
        val rb = Request.Builder().url(wire.url)
        for ((k, tmpl) in wire.headers) rb.header(k, Templates.resolve(tmpl, vars, secret))
        val body = wire.body?.toRequestBody("application/json; charset=utf-8".toMediaType())
        rb.method(wire.method, if (wire.method == "GET") null else (body ?: ByteArray(0).toRequestBody()))
        val c = client.newBuilder().callTimeout(p.timeoutMs, TimeUnit.MILLISECONDS).build()
        c.newCall(rb.build()).execute().use { resp ->
            FridayLog.i("PROV", "${p.id}: HTTP ${resp.code}")
            if (!resp.isSuccessful) throw IOException("HTTP ${resp.code}")
            val src = resp.body?.source() ?: throw IOException("empty body")
            if (onDelta == null) return@withContext Dialects.parse(p, src.readUtf8()) ?: throw IOException("response path not found")
            val sb = StringBuilder()
            while (true) {
                val line = src.readUtf8Line() ?: break
                val d = Dialects.delta(p, line) ?: continue
                if (d == Dialects.DONE) break
                sb.append(d); onDelta(d)
            }
            sb.toString()
        }
    }

    companion object { const val KIND = "providers" }
}
