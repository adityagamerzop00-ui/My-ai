package com.localagent.intent

import com.localagent.log.FridayLog
import com.localagent.providers.CloudGate
import com.localagent.providers.DontKnow
import com.localagent.routing.BackgroundJobs
import com.localagent.routing.CancelWords
import com.localagent.routing.HeadSay
import com.localagent.routing.IntentDispatcher
import com.localagent.routing.IntentParser
import com.localagent.routing.ParsedIntent
import com.localagent.routing.RouterLog
import com.localagent.routing.RouterTrace
import com.localagent.routing.SayKind
import com.localagent.routing.SayLang
import com.localagent.routing.SayPicker
import com.localagent.security.ConfirmationGate
import com.localagent.security.ConfirmPrompt
import com.localagent.voice.ContextReranker
import com.localagent.voice.IntentSink
import com.localagent.voice.Phrases
import com.localagent.voice.SpeechLanguage
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.coroutineContext

/**
 * Module C entry point. Plugs into Module B as its IntentSink.
 *
 *  candidates ─► confirmation pending? ─► stage 1 ─► 0.5B head (say + intent) ─► direct action / chat
 *             ─► rules ─► 1.5B (0.6.1: background job, answer spoken when ready; "ruko"/"cancel" stops it)
 *             ─► cloud (Gemini) only when the 1.5B doesn't know, cloud is on and a key exists
 */
class ControlPlane(
    private val llm: LlmEngine,
    private val validator: Validator,
    private val executor: Executor,
    private val context: suspend () -> PromptBuilder.Ctx,   // foreground app, time, prefs (Module A)
    private val log: suspend (Decision) -> Unit = {},
    private val llmTimeoutMs: Long = 6000,
    private val security: Security? = null,
    /** Stage-1 router (skills, memory, teach mode, deterministic deletes); null = rules + LLM only. */
    private val fastPath: FastPath? = null,
    /** Called after each executed device action (habit counting). */
    private val onExecuted: suspend (Action, Boolean) -> Unit = { _, _ -> },
    /** 0.5.1 two-stage router (Qwen 0.5B parser + Kotlin dispatcher); null or a null result = rules + 1.5B. */
    private val smartRouter: com.localagent.routing.SmartRouter? = null,
    /** 0.6.0: reference notes from the bundled knowledge for question-like commands (empty = none). */
    private val knowledge: (suspend (String) -> List<com.localagent.data.kb.KnowledgeNote>)? = null,
    /** Extra time the 1.5B gets when notes were added (they add up to ~600 tokens of prefill). */
    private val notesExtraMs: Long = 15_000,
    /** 0.6.1: the 1.5B runs here in the background; null = the old synchronous path. */
    private val jobs: BackgroundJobs? = null,
    /** 0.6.1: true while the 1.5B holds the CPU; the 0.5B must not generate then (templates and rules only). */
    private val heavyBusy: () -> Boolean = { jobs?.busy == true },
    /** 0.6.1: cloud escalation when the 1.5B doesn't know; null = never. */
    private val cloud: Cloud? = null,
    private val sayPicker: SayPicker = SayPicker()
) : IntentSink {

    /**
     * Module 1 hooks. With a voiceprint enrolled (and the setting on), sensitive actions need the spoken random
     * challenge phrase plus a voice match on that utterance's audio, or a tap when the engine has no audio.
     */
    interface Security {
        fun voiceMatchRequired(): Boolean
        /** True when [audio] matches the enrolled voice and doesn't look like a replay. */
        fun verify(audio: FloatArray): Boolean
        /** Show the tap-to-confirm prompt; the tap comes back through [answerTap]. */
        fun requestTap(prompt: String)
        fun cancelTap()
    }

    /** 0.6.1: the cloud side. Only the user's question is ever passed in; never screen text, notes or vault data. */
    interface Cloud {
        fun enabled(): Boolean
        fun hasKey(): Boolean
        fun askFirst(): Boolean
        /** Egress check of the question (PII scrub + policy); returns the block reason (logged as blocked) or null. */
        suspend fun precheck(question: String): String?
        /** Sends the scrubbed question and returns a short spoken answer (or a polite failure line). */
        suspend fun ask(question: String): String
    }

    private data class Pending(val action: Action, val level: ConfirmationGate.Level, val challenge: ConfirmationGate.Challenge?,
                               val transcript: String, val lang: SpeechLanguage, val createdAt: Long = System.currentTimeMillis())

    /** Module D implements this: runs steps with verification and returns a short outcome. */
    interface Executor { suspend fun run(decision: Decision, steps: List<Step>): Outcome }
    data class Outcome(val ok: Boolean, val say: String? = null)

    /**
     * 0.6.1: per-turn state travels in the coroutine context, so a background 1.5B job and a new voice command
     * never share (or overwrite) each other's ROUTER trace and language.
     */
    private class Turn(val trace: RouterTrace?, val lang: SpeechLanguage, val text: String) : AbstractCoroutineContextElement(Turn) {
        companion object Key : CoroutineContext.Key<Turn>
        @Volatile var execOk: Boolean? = null
        @Volatile var execSaid: String? = null
    }

    private suspend fun turn(): Turn = coroutineContext[Turn] ?: Turn(null, SpeechLanguage.ENGLISH, "")
    private suspend fun lang(): SpeechLanguage = turn().lang
    private suspend fun tr(): RouterTrace? = turn().trace

    private val rules = RuleRouter()
    private val prompts = PromptBuilder()
    private val grammar = GrammarBuilder.build()
    @Volatile private var pending: Pending? = null
    @Volatile private var pendingClarify: String? = null

    override suspend fun handle(candidates: List<ContextReranker.Candidate>, language: SpeechLanguage, audio: FloatArray?): String? {
        val texts = candidates.map { it.text }.take(3)
        if (texts.isEmpty()) return null
        val tr = RouterTrace(texts[0])
        try {
            return withContext(Turn(tr, language, texts[0])) { handleTurn(texts, audio) }
        } catch (t: Throwable) {
            tr.failed(if (t is kotlinx.coroutines.CancellationException) "cancelled" else "error")
            throw t
        } finally {
            tr.take()?.let { FridayLog.i(RouterLog.TAG, it) }
        }
    }

    /** A yes/no to a pending confirmation: handled by the rules, not a model. */
    private suspend fun confirmTrace() { tr()?.apply { model = RouterLog.Model.RULES; action = "confirm"; route = "local" } }

    private suspend fun handleTurn(texts: List<String>, audio: FloatArray?): String? {
        val lang = lang()
        val t0 = System.currentTimeMillis()

        // 1. An answer to a confirmation we asked for.
        pending?.let { p ->
            pending = null
            security?.cancelTap()
            val age = System.currentTimeMillis() - p.createdAt
            val ch = p.challenge
            if (age > PendingConfirm.TTL_MS) {
                FridayLog.i("ROUTE", "confirmation expired after $age ms, treating \"${texts[0]}\" as a new command")
                return route(texts, t0)
            }
            confirmTrace()
            if (ch != null) {
                val said = texts.firstOrNull { ch.matches(it) }
                val answer = yesNo(texts[0])
                FridayLog.i("ROUTE", "challenge answer \"${texts[0]}\" -> ${if (said != null) "phrase ok" else answer ?: "new command"}")
                if (said == null) return when (answer) {
                    false -> Phrases.cancelled(lang)
                    true -> { pending = p; tr()?.needsConfirm(); Phrases.challenge(lang, ch.phrase) }      // a bare "yes" isn't enough here
                    null -> route(texts, t0)
                }
                if (audio == null) {
                    // Google STT gives us text only: fall back to a tap for the voice factor.
                    pending = p.copy(challenge = null)
                    security?.requestTap(confirmPrompt(p.action, lang))
                    tr()?.needsConfirm()
                    return Phrases.tapToConfirm(lang)
                }
                if (security?.verify(audio) != true) { tr()?.failed("voice_mismatch"); return Phrases.voiceMismatch(lang) }
                return execute(p.action, Decision(p.action, said, Decision.Source.CONFIRMATION, ms(t0)))
            }
            val answer = yesNo(texts[0])
            val waitingForTap = p.level == ConfirmationGate.Level.SENSITIVE && security?.voiceMatchRequired() == true
            val next = PendingConfirm.onAnswer(answer, age, waitingForTap)
            FridayLog.i("ROUTE", "confirmation answer \"${texts[0]}\" -> $next")
            return when (next) {
                PendingConfirm.Next.RUN -> execute(p.action, Decision(p.action, texts[0], Decision.Source.CONFIRMATION, ms(t0)))
                PendingConfirm.Next.CANCEL -> Phrases.cancelled(lang)
                PendingConfirm.Next.ASK_TAP_AGAIN -> {
                    // A spoken "yes" while only a tap can confirm: keep waiting for the tap (it still expires).
                    pending = p; security?.requestTap(confirmPrompt(p.action, lang)); tr()?.needsConfirm(); Phrases.tapToConfirm(lang)
                }
                // 0.6.1 fix: a new command is a new command. It used to re-arm the tap wait and say "tap Confirm" every time.
                PendingConfirm.Next.NEW_COMMAND, PendingConfirm.Next.EXPIRED -> route(texts, t0)
            }
        }

        // 1b. A yes/no for an action waiting in the confirmation gate (voice path; the UI has buttons).
        ConfirmPrompt.current()?.let { req ->
            confirmTrace()
            if (req.kind == ConfirmPrompt.Kind.CLOUD) tr()?.route = "cloud_gemini"
            val answer = yesNo(texts[0])
            FridayLog.i("ROUTE", "confirmation answer \"${texts[0]}\" -> ${answer ?: "new command"}")
            return when (answer) {
                true -> {
                    val sec = security
                    val voice = sec != null && sec.voiceMatchRequired() && ConfirmPrompt.needsVoiceMatch(req.kind)
                    if (voice && audio == null) {
                        // No audio from this engine: the on-screen Yes is the second factor.
                        tr()?.needsConfirm(); Phrases.tapToConfirm(lang)
                    } else if (voice && !sec!!.verify(audio!!)) {
                        tr()?.failed("voice_mismatch"); ConfirmPrompt.cancel("voice check failed"); Phrases.voiceMismatch(lang)
                    } else ConfirmPrompt.approve("voice")?.let { Phrases.localize(lang, it) }
                }
                false -> { ConfirmPrompt.cancel("voice"); Phrases.cancelled(lang) }
                null -> { ConfirmPrompt.cancel("new command"); route(texts, t0) }
            }
        }
        return route(texts, t0)
    }

    /** The user tapped Confirm or Cancel on the notification. Returns what to say. */
    suspend fun answerTap(yes: Boolean): String? {
        val p = pending ?: return null
        pending = null
        if (!yes) return Phrases.cancelled(p.lang)
        return withContext(Turn(null, p.lang, p.transcript)) {
            execute(p.action, Decision(p.action, p.transcript, Decision.Source.CONFIRMATION, 0))
        }
    }

    private fun sayLang(text: String) = SayLang.of(text)

    /** The head's line: the 0.5B's cleaned `say`, else a rotating template of [kind]. */
    private fun headSay(head: ParsedIntent?, text: String, kind: SayKind): String =
        HeadSay.choose(head?.say, head?.action ?: IntentParser.UNKNOWN, text, sayPicker, kind)

    private suspend fun route(texts: List<String>, t0: Long): String? {
        val tu = turn()
        val tr = tu.trace
        val lang = tu.lang
        val j = jobs

        // 0. 0.6.1: "ruko" / "cancel" / "stop" while the 1.5B works in the background stops it.
        if (j != null && j.busy && CancelWords.isCancel(texts[0])) {
            j.cancel("voice \"${texts[0]}\"")
            tr?.apply { model = RouterLog.Model.RULES; action = "cancel"; route = "local"; reason("job_cancelled") }
            return sayPicker.pick(SayKind.CANCELLED, sayLang(texts[0]))
        }

        // 1. Fast paths, only when there's no open clarification (that needs the model's context).
        //    Stage 1 (skills, memory, teach mode, deletes) runs before the rules so "start teaching" isn't "open teaching".
        val fp = fastPath
        if (pendingClarify == null && fp != null) {
            for (t in texts.take(2)) {
                val hit = runCatching { fp.route(t, lang) }.getOrElse {
                    if (it is kotlinx.coroutines.CancellationException) throw it
                    FridayLog.e("ROUTE", "stage1 failed", it); null
                } ?: continue
                when (hit) {
                    is FastResult.Reply -> {
                        tr?.apply { model = RouterLog.Model.FAST_PATH; action = "chat"; route = "local" }
                        FridayLog.i("DECIDE", "STAGE1 in ${ms(t0)} ms on \"$t\""); return hit.text
                    }
                    is FastResult.Tool -> {
                        tr?.apply { model = RouterLog.Model.FAST_PATH; action = hit.tool; route = "local" }
                        FridayLog.i("RULE", "stage1 ${hit.why}: ${hit.tool} ${hit.args}")
                        return decide(validator.toAction(Validator.Raw(0, hit.tool, hit.args)), t, Decision.Source.RULE, t0)
                    }
                }
            }
        }

        // 2. The head: 0.5B intent parser -> deterministic dispatcher, speaking its own short line.
        //    Skipped while the 1.5B computes (shared CPU): rules and templates only.
        var head: ParsedIntent? = null
        val sr = smartRouter
        when {
            pendingClarify != null -> tr?.fallback("clarify_pending")
            sr == null -> tr?.fallback("parser_not_loaded")
            heavyBusy() -> { tr?.fallback("llm_busy"); FridayLog.i("PARSE", "1.5B busy: 0.5B skipped, rules/templates only") }
            else -> {
                val out = runCatching { sr.route(texts[0], tr) }.getOrElse {
                    if (it is kotlinx.coroutines.CancellationException) throw it
                    FridayLog.e("PARSE", "smart router failed", it); tr?.fallback("router_error"); null
                }
                head = out?.intent
                when (val hit = out?.result) {
                    is FastResult.Reply -> {
                        FridayLog.i("DECIDE", "ROUTER in ${ms(t0)} ms on \"${texts[0]}\"")
                        return when {
                            hit.text != null -> hit.text                       // the dispatcher's own words (a question, an error)
                            out?.status == IntentDispatcher.Status.failed -> Phrases.failed(lang)
                            head?.action == IntentParser.CHAT -> headSay(head, texts[0], SayKind.CHAT)
                            else -> headSay(head, texts[0], SayKind.DONE)
                        }
                    }
                    is FastResult.Tool -> {
                        val tExec = System.currentTimeMillis()
                        tu.execOk = null; tu.execSaid = null
                        val reply = decide(validator.toAction(Validator.Raw(0, hit.tool, hit.args)), texts[0], Decision.Source.RULE, t0)
                        FridayLog.i("EXEC", "smart router ${hit.tool} finished in ${System.currentTimeMillis() - tExec} ms, total ${ms(t0)} ms")
                        // Ran fine and the executor had nothing specific to say: speak the head's line.
                        return if (tu.execOk == true && tu.execSaid == null) headSay(head, texts[0], SayKind.DONE) else reply
                    }
                    null -> {}
                }
            }
        }
        if (pendingClarify == null) {
            for (t in texts) rules.route(t)?.let { hit ->
                tr?.apply { model = RouterLog.Model.RULES; action = hit.tool; route = "local" }
                FridayLog.i("RULE", "hit on \"$t\": ${hit.tool} ${hit.args}")
                val action = validator.toAction(Validator.Raw(0, hit.tool, hit.args))
                return decide(action, t, Decision.Source.RULE, t0)
            }
        }

        // 3. The 1.5B. 0.6.1: in the background; the head speaks now and the answer is spoken when it's ready.
        val hint = head?.takeIf { it.action != IntentParser.UNKNOWN && !it.isUnknown || it.action == "query_gemini" }
            ?.let { "${it.action} ${it.params}" }
        if (j == null) {
            tr?.apply { model = RouterLog.Model.QWEN_15B; action = "chat"; route = "local" }
            return escalate(texts[0], modelPath(texts, t0, hint))
        }
        val superseded = j.busy
        val clarifying = pendingClarify != null
        val ack = when {
            clarifying -> null                                         // they're answering our question: just answer
            superseded -> sayPicker.pick(SayKind.SWITCHING, sayLang(texts[0]))
            else -> headSay(head, texts[0], SayKind.WORKING)
        }
        tr?.apply {
            model = if (head != null) RouterLog.Model.QWEN_05B else RouterLog.Model.TEMPLATE
            action = head?.action ?: "chat"; route = "local"
            reason("queued_1.5b"); if (superseded) reason("superseded")
        }
        FridayLog.i("DECIDE", "head in ${ms(t0)} ms: say \"${ack ?: ""}\", 1.5B job queued for \"${texts[0]}\"")
        j.submit(texts[0], head?.action ?: IntentParser.UNKNOWN) { runJob(texts, lang, hint) }
        return ack
    }

    /** The background 1.5B job: its own ROUTER line (model=qwen_1.5b, reason async[,…]). */
    private suspend fun runJob(texts: List<String>, lang: SpeechLanguage, hint: String?): String? {
        val jt = RouterTrace(texts[0]).apply { model = RouterLog.Model.QWEN_15B; action = "chat"; route = "local"; reason("async") }
        val t0 = System.currentTimeMillis()
        try {
            return withContext(Turn(jt, lang, texts[0])) { escalate(texts[0], modelPath(texts, t0, hint)) }
        } catch (c: kotlinx.coroutines.CancellationException) {
            jt.failed("job_cancelled"); throw c
        } catch (t: Throwable) {
            jt.failed("error"); FridayLog.e("JOB", "1.5B job failed", t); return Phrases.failed(lang)
        } finally {
            jt.execMs = System.currentTimeMillis() - t0
            jt.take()?.let { FridayLog.i(RouterLog.TAG, it) }
        }
    }

    /** The 1.5B (grammar-constrained tool call), with knowledge notes for questions. */
    private suspend fun modelPath(texts: List<String>, t0: Long, hint: String?): String? {
        val tr = tr()
        val lang = lang()
        tr?.apply { model = RouterLog.Model.QWEN_15B; action = "chat"; route = "local" }
        FridayLog.i("RULE", "no rule matched, asking the LLM (${llm.javaClass.simpleName})")
        val tLoad = System.currentTimeMillis()
        if (!llm.isLoaded) { llm.load(); FridayLog.i("LLM", "1.5B loaded in ${System.currentTimeMillis() - tLoad} ms") }
        val clarify = pendingClarify
        val kb = knowledge
        val notes = if (clarify == null && kb != null && com.localagent.data.kb.KnowledgeSearch.isQuestion(texts[0]))
            runCatching { kb.invoke(texts[0]) }.getOrElse {
                if (it is kotlinx.coroutines.CancellationException) throw it
                FridayLog.w("KB", "notes failed: ${it.message}"); emptyList()
            } else emptyList()
        if (notes.isNotEmpty()) tr?.reason("kb_notes_${notes.size}")
        val ctx = context().copy(transcripts = texts, pendingClarify = clarify, hindi = lang == SpeechLanguage.HINDI, notes = notes, routerHint = hint)
        val tLlm = System.currentTimeMillis()
        var out = withTimeoutOrNull(llmTimeoutMs + (if (notes.isEmpty()) 0L else notesExtraMs)) { llm.complete(prompts.build(ctx), grammar) }
        if (out != null && out.isBlank() && notes.isNotEmpty()) {
            // The native side returns "" when the prompt doesn't fit the context: try once more without the notes.
            FridayLog.w("KB", "empty output with notes, retrying without them")
            out = withTimeoutOrNull(llmTimeoutMs) { llm.complete(prompts.build(ctx.copy(notes = emptyList())), grammar) }
        }
        if (out == null) { tr?.failed("llm_timeout"); FridayLog.w("LLM", "timed out after ${System.currentTimeMillis() - tLlm} ms"); return Phrases.tooSlow(lang) }
        FridayLog.i("LLM", "${System.currentTimeMillis() - tLlm} ms, raw: $out")
        val raw = validator.parse(out)
        if (raw == null) { tr?.failed("llm_unparsed"); FridayLog.w("LLM", "could not parse output"); return Phrases.didntGet(lang) }
        FridayLog.i("LLM", "parsed: pick=${raw.pick} tool=${raw.tool} args=${raw.args}")
        tr?.action = raw.tool
        val transcript = texts.getOrElse(raw.pick) { texts[0] }
        return decide(validator.toAction(raw), transcript, Decision.Source.LLM, t0)
    }

    /**
     * 0.6.1: when the 1.5B's chat reply says it doesn't know, maybe ask the cloud. Only the user's [question] goes out,
     * after the PII scrub, egress policy and URL guard (inside [Cloud]); "Ask me before using cloud" asks first.
     */
    private suspend fun escalate(question: String, reply: String?): String? {
        val c = cloud ?: return reply
        val tr = tr()
        if (tr?.action != "chat" && tr?.action != "reply") return reply
        if (!DontKnow.matches(reply)) return reply
        val enabled = c.enabled(); val key = enabled && c.hasKey()
        val block = if (enabled && key) c.precheck(question) else null
        val d = CloudGate.decide(true, enabled, key, c.askFirst(), block)
        FridayLog.i("CLOUD", "1.5B doesn't know -> $d")
        val sl = sayLang(question)
        return when (d) {
            CloudGate.Decision.LOCAL, CloudGate.Decision.OFF -> reply
            CloudGate.Decision.NO_KEY -> { tr?.reason("cloud_no_key"); sayPicker.pick(SayKind.CLOUD_NO_KEY, sl) }
            CloudGate.Decision.BLOCKED -> { tr?.reason("cloud_blocked"); sayPicker.pick(SayKind.CLOUD_BLOCKED, sl) }
            CloudGate.Decision.ASK -> {
                ConfirmPrompt.ask(ConfirmPrompt.Kind.CLOUD, "Ask Gemini online") { c.ask(question) }
                tr?.apply { reason("cloud_ask"); needsConfirm() }
                sayPicker.pick(SayKind.CLOUD_ASK, sl)
            }
            CloudGate.Decision.SEND -> { tr?.apply { route = "cloud_gemini"; reason("cloud_gemini") }; c.ask(question) }
        }
    }

    private suspend fun decide(action: Action, transcript: String, src: Decision.Source, t0: Long): String? {
        val lang = lang()
        val tr = tr()
        val d = Decision(action, transcript, src, ms(t0))
        FridayLog.i("DECIDE", "$src in ${d.latencyMs} ms on \"$transcript\": $action")
        pendingClarify = null
        return when (action) {
            is Action.Reply -> { tr?.action = "chat"; log(d); action.text }
            is Action.Clarify -> { tr?.action = "chat"; log(d); pendingClarify = action.question; action.question }
            is Action.Unsupported -> { tr?.failed("unsupported"); log(d); Phrases.cantYet(lang) }
            else -> {
                val level = ConfirmationGate.classify(action, transcript)
                if (level == ConfirmationGate.Level.NONE) return execute(action, d)
                log(d)
                val strong = level == ConfirmationGate.Level.SENSITIVE && security?.voiceMatchRequired() == true
                val ch = if (strong) ConfirmationGate.newChallenge() else null
                pending = Pending(action, level, ch, transcript, lang)
                tr?.needsConfirm()
                FridayLog.i("SEC", "gate $level${if (ch != null) ", challenge issued" else ""}")
                if (ch != null) confirmPrompt(action, lang) + " " + Phrases.challenge(lang, ch.phrase) else confirmPrompt(action, lang)
            }
        }
    }

    private suspend fun execute(action: Action, d: Decision): String? {
        val tu = turn()
        val lang = tu.lang
        log(d)
        val steps = Planner.plan(action)
        FridayLog.i("EXEC", "plan: ${steps.size} step(s) ${steps.joinToString { it.kind.name }}")
        val tRun = System.currentTimeMillis()
        val outcome = executor.run(d, steps)
        tu.execOk = outcome.ok; tu.execSaid = outcome.say
        tu.trace?.let { tr -> tr.execMs += System.currentTimeMillis() - tRun; if (!outcome.ok) tr.failed("exec_failed") }
        runCatching { onExecuted(action, outcome.ok) }.onFailure { FridayLog.w("EXEC", "onExecuted hook failed: ${it.message}") }
        FridayLog.i("EXEC", "outcome ok=${outcome.ok} in ${System.currentTimeMillis() - tRun} ms${outcome.say?.let { ", say \"$it\"" } ?: ""}")
        return outcome.say?.let { Phrases.localize(lang, it) } ?: if (outcome.ok) doneLine(action, lang) else Phrases.failed(lang)
    }

    private fun confirmPrompt(a: Action, lang: SpeechLanguage) = when (a) {
        is Action.Call -> Phrases.call(lang, a.contactName)
        is Action.SendMessage -> Phrases.send(lang, a.contactName, a.text)
        else -> Phrases.goAhead(lang)
    }

    private fun doneLine(a: Action, lang: SpeechLanguage): String? = when (a) {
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
            "poochho", "puchho", "pucho", "ask", "ask it", "ask gemini",
            "हाँ", "हां", "हा", "ठीक है", "कर दो", "भेज दो", "हाँ जी", "पूछो")
        private val NO = setOf("no", "nope", "cancel", "stop", "don't", "nahi", "mat karo", "rehne do",
            "नहीं", "नही", "मत करो", "रहने दो", "कैंसल")
    }
}

/** Serialises a decision for Module A's TaskRecord.params. */
fun Action.toParamsJson(): String = JSONObject().apply {
    put("type", this@toParamsJson::class.simpleName)
    put("value", this@toParamsJson.toString())
}.toString()
