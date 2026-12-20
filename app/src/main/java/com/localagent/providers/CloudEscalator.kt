package com.localagent.providers

import com.localagent.data.entity.EgressLog
import com.localagent.intent.ControlPlane
import com.localagent.log.FridayLog
import com.localagent.research.EgressPolicy
import com.localagent.research.PiiScrubber
import com.localagent.security.UrlGuard

/**
 * 0.6.1: the cloud side of escalation (Gemini, provider id "gemini" in providers.json, key in the vault entry
 * "gemini"). Only the user's question goes out:
 *
 *   question -> PiiScrubber -> EgressPolicy (OTPs, passwords, PINs, own-data questions are blocked) -> URL guard
 *            -> egress log (host + scrubbed question, never the answer or the key) -> Gemini -> placeholders restored locally
 *
 * Screen text, knowledge notes, memories and vault data are never part of the request. The key is read from the
 * vault at dispatch (ProviderRegistry resolves {{vault:gemini}} into the x-goog-api-key header) and never logged.
 */
class CloudEscalator(
    private val registry: () -> ProviderRegistry,
    private val hasSecret: (String) -> Boolean,
    private val cloudOn: () -> Boolean,
    private val askBefore: () -> Boolean,
    personalTerms: () -> Map<String, PiiScrubber.Kind>,
    private val logEgress: suspend (EgressLog) -> Unit,
    private val allowLan: () -> Boolean
) : ControlPlane.Cloud {
    private val scrubber = PiiScrubber(personalTerms)

    override fun enabled() = cloudOn()
    override fun hasKey() = hasSecret(KEY_NAME)
    override fun askFirst() = askBefore()

    override suspend fun precheck(question: String): String? {
        val s = scrubber.scrub(question)
        return when (val v = EgressPolicy.check(question, s)) {
            is EgressPolicy.Verdict.Block -> {
                logEgress(EgressLog(host = "-", scrubbedQuery = s.text, redactions = s.redactions, blocked = true))
                FridayLog.i("CLOUD", "blocked by egress policy: ${v.reason}")
                v.reason
            }
            EgressPolicy.Verdict.Allow -> null
        }
    }

    override suspend fun ask(question: String): String {
        if (!hasKey()) return "Sorry, I can't look that up right now."
        val s = scrubber.scrub(question)
        // Checked again here: a consented question may be asked some seconds after the precheck.
        (EgressPolicy.check(question, s) as? EgressPolicy.Verdict.Block)?.let { b ->
            logEgress(EgressLog(host = "-", scrubbedQuery = s.text, redactions = s.redactions, blocked = true))
            return "I won't send that online because it's ${b.reason}."
        }
        val reg = registry()
        val p = reg.all.firstOrNull { it.id == PROVIDER_ID && it.enabled }
            ?: return "Sorry, I can't look that up right now.".also { FridayLog.w("CLOUD", "no enabled \"$PROVIDER_ID\" provider in providers.json") }
        val url = Dialects.build(p, s.text, stream = false, system = SYSTEM).url
        val host = runCatching { java.net.URI(url).host }.getOrNull() ?: "-"
        when (val v = UrlGuard.check(url, allowLan())) {
            is UrlGuard.Verdict.Block -> {
                logEgress(EgressLog(host = host, scrubbedQuery = s.text, redactions = s.redactions, blocked = true))
                FridayLog.w("CLOUD", "URL guard blocked $host: ${v.reason}")
                return "Sorry, I can't reach the cloud right now."
            }
            UrlGuard.Verdict.Allow -> Unit
        }
        logEgress(EgressLog(host = host, scrubbedQuery = s.text, redactions = s.redactions, blocked = false))
        FridayLog.i("CLOUD", "asking $PROVIDER_ID (${s.redactions} redaction(s), ${s.text.length} chars)")
        val r = reg.complete(s.text, SYSTEM, only = setOf(PROVIDER_ID))
        return r.fold(
            onSuccess = { (_, text) -> s.restore(speakable(text)).ifBlank { "Sorry, I didn't get an answer." } },
            onFailure = { FridayLog.w("CLOUD", "$PROVIDER_ID failed: ${it.javaClass.simpleName}"); "Sorry, I couldn't reach Gemini right now." })
    }

    companion object {
        const val PROVIDER_ID = "gemini"
        const val KEY_NAME = "gemini"
        const val SYSTEM = "You answer one spoken question for a voice assistant. Reply in at most two short sentences, " +
            "in the same language and script as the question (Hindi, Hinglish or English). Plain text, no lists or markdown. " +
            "Words in square brackets like [PERSON_1] are hidden names; keep them as they are."

        /** First two sentences, at most ~280 characters, no markdown: short enough to speak. */
        fun speakable(t: String): String {
            val plain = t.replace(Regex("[*_#`>]+"), " ").replace(Regex("\\s+"), " ").trim()
            val sentences = plain.split(Regex("(?<=[.!?।])\\s+"))
            return sentences.take(2).joinToString(" ").take(280)
        }
    }
}
