package com.localagent.research

import com.localagent.data.entity.EgressLog
import com.localagent.data.repo.AgentRepository

/**
 * Module E entry point. Module D's InternalAdapter calls [research] for web_search steps.
 *
 *  query -> PiiScrubber -> EgressPolicy -> route to one public source -> trim to a spoken answer
 *        -> restore placeholders locally -> log what left the device (Module A egress_log)
 *
 * Only the scrubbed query and the host are logged. The answer and the original query are never stored.
 */
class ResearchService(
    private val repo: AgentRepository,
    personalTerms: () -> Map<String, PiiScrubber.Kind>,
    homeCity: () -> String?,
    http: PrivateHttp = PrivateHttp()
) {
    private val scrubber = PiiScrubber(personalTerms)
    private val weather = WeatherSource(http, homeCity)
    private val currency = CurrencySource(http)
    private val wiki = WikipediaSource(http)
    private val ddg = DuckDuckGoSource(http)

    suspend fun research(query: String): String {
        val s = scrubber.scrub(query)
        when (val v = EgressPolicy.check(query, s)) {
            is EgressPolicy.Verdict.Block -> {
                repo.logEgress(EgressLog(host = "-", scrubbedQuery = s.text, redactions = s.redactions, blocked = true))
                return "I won't search that online because it's ${v.reason}."
            }
            EgressPolicy.Verdict.Allow -> Unit
        }
        val chain: List<Pair<String, Source>> = when {
            WEATHER.containsMatchIn(query) -> listOf("api.open-meteo.com" to weather)
            CURRENCY.containsMatchIn(query) -> listOf("api.frankfurter.app" to currency)
            else -> listOf("api.duckduckgo.com" to ddg, "en.wikipedia.org" to wiki)
        }
        for ((host, src) in chain) {
            val ans = runCatching { src.answer(s.text) }.getOrNull()
            repo.logEgress(EgressLog(host = host, scrubbedQuery = s.text, redactions = s.redactions, blocked = false))
            if (!ans.isNullOrBlank()) return s.restore(speakable(ans))
        }
        return "I couldn't find a clear answer to that."
    }

    /** First two sentences, at most ~280 characters: short enough to speak. */
    private fun speakable(t: String): String {
        val sentences = t.replace(Regex("\\s+"), " ").split(Regex("(?<=[.!?])\\s+"))
        return sentences.take(2).joinToString(" ").take(280)
    }

    private companion object {
        val WEATHER = Regex("(?i)\\b(weather|temperature|rain|forecast|mausam|barish)\\b")
        val CURRENCY = Regex("(?i)\\b[a-z]{3}\\s+(to|in|into)\\s+[a-z]{3}\\b")
    }
}
