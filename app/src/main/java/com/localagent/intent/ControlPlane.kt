package com.localagent.intent

import com.localagent.log.FridayLog
import com.localagent.security.ConfirmationGate
import com.localagent.voice.ContextReranker
import com.localagent.voice.IntentSink
import com.localagent.voice.Phrases
import com.localagent.voice.SpeechLanguage
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject

/**
 * Module C entry point. Plugs into Module B as its IntentSink.
 *
 *  candidates ─► confirmation pending? ─► rule fast path ─► LLM (grammar-constrained) ─► validate/resolve
 *             ─► policy gate (CONFIRM risk asks first) ─► planner ─► executor (Module D) ─► spoken reply
 */
class ControlPlane(
    private val llm: LlmEngine,
    private val validator: Validator,
    private val executor: Executor,
    private val context: suspend () -> PromptBuilder.Ctx,   // foreground app, time, prefs (Module A)
    private val log: suspend (Decision) -> Unit = {},
    private val llmTimeoutMs: Long = 6000,
    /** Stage-1 router (skills, memory, teach mode, deterministic deletes); null = rules + LLM only. */
    private val fastPath: FastPath? = null,
    /** Extra check before a voice "yes" releases a destructive action (speaker verification); true = pass. */
    private val voiceCheck: (suspend () -> Boolean)? = null,
    /** Called after each executed device action (habit counting). */
    private val onExecuted: suspend (Action, Boolean) -> Unit = { _, _ -> }
) : IntentSink {

    /** Module D implements this: runs steps with verification and returns a short outcome. */
    interface Executor { suspend fun run(decision: Decision, steps: List<Step>): Outcome }
    data class Outcome(val ok: Boolean, val say: String? = null)

    private val rules = RuleRouter()
    private val prompts = PromptBuilder()
    private val grammar = GrammarBuilder.build()
    private var pendingClarify: String? = null
    private var lang = SpeechLanguage.ENGLISH                // language of the current turn; replies use it

    override suspend fun handle(candidates: List<ContextReranker.Candidate>, language: SpeechLanguage): String? {
        lang = language
        val t0 = System.currentTimeMillis()
        val texts = candidates.map { it.text }.take(3)
        if (texts.isEmpty()) return null

        // 1. A yes/no for a destructive action waiting in the confirmation gate (voice path; the UI has buttons).
        ConfirmationGate.current()?.let { _ ->
            val answer = yesNo(texts[0])
            FridayLog.i("ROUTE", "confirmation answer \"${texts[0]}\" -> ${answer ?: "new command"}")
            return when (answer) {
                true -> {
                    val check = voiceCheck
                    if (check != null && !check()) {
                        ConfirmationGate.cancel("voice check failed")
                        if (lang == SpeechLanguage.HINDI) "आवाज़ मेल नहीं खाई, इसलिए मैंने यह नहीं किया।" else "That didn't sound like you, so I didn't do it."
                    } else ConfirmationGate.approve("voice")?.let { Phrases.localize(lang, it) }
                }
                false -> { ConfirmationGate.cancel("voice"); Phrases.cancelled(lang) }
                null -> { ConfirmationGate.cancel("new command"); route(texts, t0) }
            }
        }
        return route(texts, t0)
    }

    private suspend fun route(texts: List<String>, t0: Long): String? {
        // 2. Fast paths, only when there's no open clarification (that needs the model's context).
        //    Stage 1 (skills, memory, teach mode, deletes) runs before the rules so "start teaching" isn't "open teaching".
        if (pendingClarify == null && fastPath != null) {
            for (t in texts.take(2)) {
                val hit = runCatching { fastPath!!.route(t, lang) }.getOrElse {
                    if (it is kotlinx.coroutines.CancellationException) throw it
                    FridayLog.e("ROUTE", "stage1 failed", it); null
                } ?: continue
                when (hit) {
                    is FastResult.Reply -> { FridayLog.i("DECIDE", "STAGE1 in ${ms(t0)} ms on \"$t\""); return hit.text }
                    is FastResult.Tool -> {
                        FridayLog.i("RULE", "stage1 ${hit.why}: ${hit.tool} ${hit.args}")
                        return decide(validator.toAction(Validator.Raw(0, hit.tool, hit.args)), t, Decision.Source.RULE, t0)
                    }
                }
            }
        }
        if (pendingClarify == null) {
            for (t in texts) rules.route(t)?.let { hit ->
                FridayLog.i("RULE", "hit on \"$t\": ${hit.tool} ${hit.args}")
                val action = validator.toAction(Validator.Raw(0, hit.tool, hit.args))
                return decide(action, t, Decision.Source.RULE, t0)
            }
        }
        // 3. Model path.
        FridayLog.i("RULE", "no rule matched, asking the LLM (${llm.javaClass.simpleName})")
        val tLoad = System.currentTimeMillis()
        if (!llm.isLoaded) { llm.load(); FridayLog.i("LLM", "loaded in ${System.currentTimeMillis() - tLoad} ms") }
        val ctx = context().copy(transcripts = texts, pendingClarify = pendingClarify, hindi = lang == SpeechLanguage.HINDI)
        val tLlm = System.currentTimeMillis()
        val out = withTimeoutOrNull(llmTimeoutMs) { llm.complete(prompts.build(ctx), grammar) }
        if (out == null) { FridayLog.w("LLM", "timed out after ${System.currentTimeMillis() - tLlm} ms"); return Phrases.tooSlow(lang) }
        FridayLog.i("LLM", "${System.currentTimeMillis() - tLlm} ms, raw: $out")
        val raw = validator.parse(out)
        if (raw == null) { FridayLog.w("LLM", "could not parse output"); return Phrases.didntGet(lang) }
        FridayLog.i("LLM", "parsed: pick=${raw.pick} tool=${raw.tool} args=${raw.args}")
        val transcript = texts.getOrElse(raw.pick) { texts[0] }
        return decide(validator.toAction(raw), transcript, Decision.Source.LLM, t0)
    }

    private suspend fun decide(action: Action, transcript: String, src: Decision.Source, t0: Long): String? {
        val d = Decision(action, transcript, src, ms(t0))
        FridayLog.i("DECIDE", "$src in ${d.latencyMs} ms on \"$transcript\": $action")
        pendingClarify = null
        return when (action) {
            is Action.Reply -> { log(d); action.text }
            is Action.Clarify -> { log(d); pendingClarify = action.question; action.question }
            is Action.Unsupported -> { log(d); Phrases.cantYet(lang) }
            else -> {
                val kind = ConfirmationGate.classify(action)
                if (action.risk == Risk.CONFIRM || kind != null) {
                    log(d)
                    val prompt = confirmPrompt(action)
                    ConfirmationGate.ask(kind ?: ConfirmationGate.Kind.OTHER, prompt) {
                        execute(action, d.copy(source = Decision.Source.CONFIRMATION))
                    }
                    prompt
                } else execute(action, d)
            }
        }
    }

    private suspend fun execute(action: Action, d: Decision): String? {
        log(d)
        val steps = Planner.plan(action)
        FridayLog.i("EXEC", "plan: ${steps.size} step(s) ${steps.joinToString { it.kind.name }}")
        val tRun = System.currentTimeMillis()
        val outcome = executor.run(d, steps)
        runCatching { onExecuted(action, outcome.ok) }.onFailure { FridayLog.w("EXEC", "onExecuted hook failed: ${it.message}") }
        FridayLog.i("EXEC", "outcome ok=${outcome.ok} in ${System.currentTimeMillis() - tRun} ms${outcome.say?.let { ", say \"$it\"" } ?: ""}")
        return outcome.say?.let { Phrases.localize(lang, it) } ?: if (outcome.ok) doneLine(action) else Phrases.failed(lang)
    }

    private fun confirmPrompt(a: Action) = when (a) {
        is Action.Call -> Phrases.call(lang, a.contactName)
        is Action.SendMessage -> Phrases.send(lang, a.contactName, a.text)
        else -> Phrases.goAhead(lang)
    }

    private fun doneLine(a: Action): String? = when (a) {
        is Action.SetAlarm -> Phrases.alarm(lang, a.hour, a.minute)
        is Action.SetTimer -> Phrases.timer(lang)
        is Action.ToggleSetting -> Phrases.toggled(lang, a.setting.name, a.on)
        is Action.SendMessage -> Phrases.sent(lang)
        else -> null           // opening an app or starting navigation speaks for itself
    }

    private fun yesNo(t: String): Boolean? {
        val w = t.lowercase().trim().trimEnd('.', '!', '।')
        return when {
            w in YES || w.startsWith("yes") || w.startsWith("haan") || w.startsWith("हाँ") || w.startsWith("हां") -> true
            w in NO || w.startsWith("no ") || w.startsWith("nahi") || w.startsWith("नहीं") || w.startsWith("नही") -> false
            else -> null
        }
    }

    private fun ms(t0: Long) = System.currentTimeMillis() - t0

    companion object {
        private val YES = setOf("yes", "yeah", "yep", "sure", "ok", "okay", "do it", "send it", "go ahead", "haan", "ha", "theek hai", "kar do",
            "हाँ", "हां", "हा", "ठीक है", "कर दो", "भेज दो", "हाँ जी")
        private val NO = setOf("no", "nope", "cancel", "stop", "don't", "nahi", "mat karo", "rehne do",
            "नहीं", "नही", "मत करो", "रहने दो", "कैंसल")
    }
}

/** Serialises a decision for Module A's TaskRecord.params. */
fun Action.toParamsJson(): String = JSONObject().apply {
    put("type", this@toParamsJson::class.simpleName)
    put("value", this@toParamsJson.toString())
}.toString()
