package com.localagent.intent

import com.localagent.log.FridayLog
import com.localagent.routing.RouterLog
import com.localagent.routing.RouterTrace
import com.localagent.routing.VisionStage
import com.localagent.routing.ResumePhrases
import com.localagent.routing.SmallTalk
import com.localagent.security.ConfirmationGate
import com.localagent.security.ConfirmPrompt
import com.localagent.security.TrustTiers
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
    private val security: Security? = null,
    /** Stage-1 router (skills, memory, teach mode, deterministic deletes); null = rules + LLM only. */
    private val fastPath: FastPath? = null,
    /** Called after each executed device action (habit counting). */
    private val onExecuted: suspend (Action, Boolean) -> Unit = { _, _ -> },
    /** 0.5.1 two-stage router (Qwen 0.5B parser + Kotlin dispatcher); null or a null result = rules + 1.5B. */
    private val smartRouter: com.localagent.routing.SmartRouter? = null,
    /** 0.5.4 vision stage (screen eyes + Gemini planner); null result = rules + 1.5B as before. */
    private val visionStage: VisionStage? = null,
    /** 0.6.0 trust tiers: true when this exact action has succeeded enough times to skip its CONFIRM prompt. */
    private val trustedAction: (suspend (Action) -> Boolean)? = null,
    /** 0.6.0: resume an interrupted touch sequence ("continue"); returns what to say, null = nothing resumed. */
    private val taskResumer: (suspend () -> String?)? = null,
    private val hasPendingTask: () -> Boolean = { false }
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

    private data class Pending(val action: Action, val level: ConfirmationGate.Level, val challenge: ConfirmationGate.Challenge?,
                               val transcript: String, val lang: SpeechLanguage)

    /** Module D implements this: runs steps with verification and returns a short outcome. */
    interface Executor { suspend fun run(decision: Decision, steps: List<Step>): Outcome }
    data class Outcome(val ok: Boolean, val say: String? = null)

    private val rules = RuleRouter()
    private val prompts = PromptBuilder()
    private val grammar = GrammarBuilder.build()
    @Volatile private var pending: Pending? = null
    private var pendingClarify: String? = null
    private var lang = SpeechLanguage.ENGLISH                // language of the current turn; replies use it
    /** 0.5.2: the current command's ROUTER record; emitted exactly once when [handle] returns. */
    @Volatile private var trace: RouterTrace? = null

    override suspend fun handle(candidates: List<ContextReranker.Candidate>, language: SpeechLanguage, audio: FloatArray?): String? {
        val texts = candidates.map { it.text }.take(3)
        if (texts.isEmpty()) return null
        val tr = RouterTrace(texts[0])
        trace = tr
        try {
            return handleTurn(texts, language, audio)
        } catch (t: Throwable) {
            tr.failed(if (t is kotlinx.coroutines.CancellationException) "cancelled" else "error")
            throw t
        } finally {
            tr.take()?.let { FridayLog.i(RouterLog.TAG, it) }
            if (trace === tr) trace = null
        }
    }

    /** A yes/no to a pending confirmation: handled by the rules, not a model. */
    private fun confirmTrace() { trace?.apply { model = RouterLog.Model.RULES; action = "confirm"; route = "local" } }

    private suspend fun handleTurn(texts: List<String>, language: SpeechLanguage, audio: FloatArray?): String? {
        lang = language
        val t0 = System.currentTimeMillis()

        // 1. An answer to a confirmation we asked for.
        pending?.let { p ->
            pending = null
            confirmTrace()
            security?.cancelTap()
            val ch = p.challenge
            if (ch != null) {
                val said = texts.firstOrNull { ch.matches(it) }
                val answer = yesNo(texts[0])
                FridayLog.i("ROUTE", "challenge answer \"${texts[0]}\" -> ${if (said != null) "phrase ok" else answer ?: "new command"}")
                if (said == null) return when (answer) {
                    false -> Phrases.cancelled(lang)
                    true -> { pending = p; trace?.needsConfirm(); Phrases.challenge(lang, ch.phrase) }      // a bare "yes" isn't enough here
                    null -> route(texts, t0)
                }
                if (audio == null) {
                    // Google STT gives us text only: fall back to a tap for the voice factor.
                    pending = p.copy(challenge = null)
                    security?.requestTap(confirmPrompt(p.action))
                    trace?.needsConfirm()
                    return Phrases.tapToConfirm(lang)
                }
                if (security?.verify(audio) != true) { trace?.failed("voice_mismatch"); return Phrases.voiceMismatch(lang) }
                return execute(p.action, Decision(p.action, said, Decision.Source.CONFIRMATION, ms(t0)))
            }
            val answer = yesNo(texts[0])
            FridayLog.i("ROUTE", "confirmation answer \"${texts[0]}\" -> ${answer ?: "new command"}")
            val sec = security
            if (sec != null && sec.voiceMatchRequired()) {
                // 0.6.0: with a voiceprint enrolled, a plain spoken "yes" is never enough on its
                // own — at ANY level. The utterance itself must match the voice (when the engine
                // provides audio), or the on-screen tap becomes the second factor (Google STT is
                // text-only). A spoken "no" still cancels; a new command moves on.
                return when (answer) {
                    false -> Phrases.cancelled(lang)
                    null -> route(texts, t0)
                    true -> if (audio != null) {
                        if (sec.verify(audio)) execute(p.action, Decision(p.action, texts[0], Decision.Source.CONFIRMATION, ms(t0)))
                        else { trace?.failed("voice_mismatch"); Phrases.voiceMismatch(lang) }
                    } else {
                        pending = p; sec.requestTap(confirmPrompt(p.action)); trace?.needsConfirm(); Phrases.tapToConfirm(lang)
                    }
                }
            }
            return when (answer) {
                true -> execute(p.action, Decision(p.action, texts[0], Decision.Source.CONFIRMATION, ms(t0)))
                false -> Phrases.cancelled(lang)
                null -> route(texts, t0)          // they moved on: treat it as a new command
            }
        }

        // 1b. A yes/no for a destructive action waiting in the confirmation gate (voice path; the UI has buttons).
        ConfirmPrompt.current()?.let { _ ->
            confirmTrace()
            val answer = yesNo(texts[0])
            FridayLog.i("ROUTE", "confirmation answer \"${texts[0]}\" -> ${answer ?: "new command"}")
            return when (answer) {
                true -> {
                    val sec = security
                    if (sec != null && sec.voiceMatchRequired() && audio == null) {
                        // No audio from this engine: the on-screen Yes is the second factor.
                        trace?.needsConfirm(); Phrases.tapToConfirm(lang)
                    } else if (sec != null && sec.voiceMatchRequired() && !sec.verify(audio!!)) {
                        trace?.failed("voice_mismatch"); ConfirmPrompt.cancel("voice check failed"); Phrases.voiceMismatch(lang)
                    } else ConfirmPrompt.approve("voice")?.let { Phrases.localize(lang, it) }
                }
                false -> { ConfirmPrompt.cancel("voice"); Phrases.cancelled(lang) }
                null -> { ConfirmPrompt.cancel("new command"); route(texts, t0) }
            }
        }

        // 1c. Resume an interrupted touch sequence ("aage badhao" / "continue") — only when one is actually pending.
        val resumer = taskResumer
        if (pendingClarify == null && resumer != null && hasPendingTask() && ResumePhrases.matches(texts[0])) {
            confirmTrace()
            val spoken = runCatching { resumer.invoke() }.getOrElse {
                if (it is kotlinx.coroutines.CancellationException) throw it
                FridayLog.e("ROUTE", "task resume failed", it); null
            }
            if (spoken != null) { FridayLog.i("ROUTE", "resumed pending task on \"${texts[0]}\""); return spoken }
        }
        return route(texts, t0)
    }

    /** The user tapped Confirm or Cancel on the notification. Returns what to say. */
    suspend fun answerTap(yes: Boolean): String? {
        val p = pending ?: return null
        pending = null
        if (!yes) return Phrases.cancelled(p.lang)
        lang = p.lang
        return execute(p.action, Decision(p.action, p.transcript, Decision.Source.CONFIRMATION, 0))
    }

    private suspend fun route(texts: List<String>, t0: Long): String? {
        val tr = trace
        // 2. Fast paths, only when there's no open clarification (that needs the model's context).
        //    Stage 1 (skills, memory, teach mode, deletes) runs before the rules so "start teaching" isn't "open teaching".
        if (pendingClarify == null && fastPath != null) {
            for (t in texts.take(2)) {
                val hit = runCatching { fastPath!!.route(t, lang) }.getOrElse {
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
        // 2a. Small talk: greetings / thanks / bye (EN/HI/Hinglish) answered locally and instantly —
        //     no model load, so a cold-start "hello" can never fall through to a 1.5B timeout.
        if (pendingClarify == null) {
            for (t in texts.take(2)) {
                val reply = SmallTalk.replyFor(t, lang) ?: continue
                tr?.apply { model = RouterLog.Model.RULES; action = "chat"; route = "local" }
                FridayLog.i("DECIDE", "SMALLTALK in ${ms(t0)} ms on \"$t\""); return reply
            }
        }
        // 2b. Smart router: 0.5B intent parser -> deterministic dispatcher. Unknown / low confidence falls through.
        val sr = smartRouter
        if (pendingClarify != null) tr?.fallback("clarify_pending")
        else if (sr == null) tr?.fallback("parser_not_loaded")
        else {
            val hit = runCatching { sr.route(texts, tr) }.getOrElse {
                if (it is kotlinx.coroutines.CancellationException) throw it
                FridayLog.e("PARSE", "smart router failed", it); tr?.fallback("router_error"); null
            }
            when (hit) {
                is FastResult.Reply -> { FridayLog.i("DECIDE", "ROUTER in ${ms(t0)} ms on \"${texts[0]}\""); return hit.text }
                is FastResult.Tool -> {
                    val tExec = System.currentTimeMillis()
                    val reply = decide(validator.toAction(Validator.Raw(0, hit.tool, hit.args)), texts[0], Decision.Source.RULE, t0)
                    FridayLog.i("EXEC", "smart router ${hit.tool} finished in ${System.currentTimeMillis() - tExec} ms, total ${ms(t0)} ms")
                    return reply
                }
                null -> {}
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
        // 2c. Vision stage (0.5.4): see the screen, ask Gemini (user's API key) how to tap/edit, tap locally.
        //     Opt-in and silent when unconfigured; a null result keeps the chain below intact.
        if (pendingClarify == null) {
            val vs = visionStage
            if (vs != null) {
                val hit = runCatching { vs.run(texts[0], tr) }.getOrElse {
                    if (it is kotlinx.coroutines.CancellationException) throw it
                    FridayLog.e("VISION", "vision stage failed", it); null
                }
                when (hit) {
                    is FastResult.Reply -> { FridayLog.i("DECIDE", "VISION in ${ms(t0)} ms on \"${texts[0]}\""); return hit.text }
                    is FastResult.Tool -> return decide(validator.toAction(Validator.Raw(0, hit.tool, hit.args)), texts[0], Decision.Source.RULE, t0)
                    null -> {}
                }
            }
        }
        // 3. Model path.
        tr?.apply { model = RouterLog.Model.QWEN_15B; action = "chat"; route = if (parsedRoute == "cloud_gemini") "cloud_gemini" else "local" }
        FridayLog.i("RULE", "no rule matched, asking the LLM (${llm.javaClass.simpleName})")
        val tLoad = System.currentTimeMillis()
        if (!llm.isLoaded) {
            withTimeoutOrNull(45_000) { llm.load() }
            FridayLog.i("LLM", "loaded in ${System.currentTimeMillis() - tLoad} ms (ready=${llm.isLoaded})")
        }
        if (!llm.isLoaded) { tr?.failed("llm_not_loaded"); FridayLog.w("LLM", "model still not loaded after the 45 s wait"); return Phrases.tooSlow(lang) }
        val ctx = context().copy(transcripts = texts, pendingClarify = pendingClarify, hindi = lang == SpeechLanguage.HINDI)
        val tLlm = System.currentTimeMillis()
        val out = withTimeoutOrNull(llmTimeoutMs) { llm.complete(prompts.build(ctx), grammar) }
        if (out == null) { tr?.failed("llm_timeout"); FridayLog.w("LLM", "timed out after ${System.currentTimeMillis() - tLlm} ms"); return Phrases.tooSlow(lang) }
        FridayLog.i("LLM", "${System.currentTimeMillis() - tLlm} ms, raw: $out")
        val raw = validator.parse(out)
        if (raw == null) { tr?.failed("llm_unparsed"); FridayLog.w("LLM", "could not parse output")
            // Learnable (0.6.4): a totally unparsed command is the moment to offer teach mode.
            return Phrases.didntGet(lang) + " " + Phrases.hintTeach(lang) }
        FridayLog.i("LLM", "parsed: pick=${raw.pick} tool=${raw.tool} args=${raw.args}")
        tr?.action = raw.tool
        val transcript = texts.getOrElse(raw.pick) { texts[0] }
        return decide(validator.toAction(raw), transcript, Decision.Source.LLM, t0)
    }

    private suspend fun decide(action: Action, transcript: String, src: Decision.Source, t0: Long): String? {
        // 0.6.3: an open_app resolving to Friday itself (the 1.5B once answered app="com.localagent"
        // for "edit video on CapCut") must never launch — ask which app instead.
        if (action is Action.OpenApp && action.packageName == "com.localagent") { // applicationId (BuildConfig generation is off in this build)
            FridayLog.w("DECIDE", "refused self-open (package=${action.packageName}) on \"$transcript\"")
            return decide(Action.Clarify("Which app should I open?", "open_app"), transcript, src, t0)
        }
        val d = Decision(action, transcript, src, ms(t0))
        FridayLog.i("DECIDE", "$src in ${d.latencyMs} ms on \"$transcript\": $action")
        pendingClarify = null
        return when (action) {
            is Action.Reply -> { trace?.action = "chat"; log(d); action.text }
            is Action.Clarify -> { trace?.action = "chat"; log(d); pendingClarify = action.question; action.question }
            is Action.Unsupported -> { trace?.failed("unsupported"); log(d); Phrases.cantYet(lang) }
            else -> {
                val level = ConfirmationGate.classify(action, transcript)
                if (level == ConfirmationGate.Level.NONE) return execute(action, d)
                // 0.6.0 trust tiers: a CONFIRM action proven 5+ times runs without asking again
                // (SENSITIVE never waived). CONFIRMATION source satisfies the executor's own guard.
                val trustedFn = trustedAction
                if (level == ConfirmationGate.Level.CONFIRM && trustedFn != null &&
                    runCatching { trustedFn.invoke(action) }.getOrDefault(false)) {
                    FridayLog.i("SEC", "trust tier: CONFIRM waived for ${TrustTiers.keyFor(action)} (proven habit)")
                    trace?.reason("trusted_habit")
                    return execute(action, d.copy(source = Decision.Source.CONFIRMATION))
                }
                log(d)
                val strong = level == ConfirmationGate.Level.SENSITIVE && security?.voiceMatchRequired() == true
                val ch = if (strong) ConfirmationGate.newChallenge() else null
                pending = Pending(action, level, ch, transcript, lang)
                trace?.needsConfirm()
                FridayLog.i("SEC", "gate $level${if (ch != null) ", challenge issued" else ""}")
                if (ch != null) confirmPrompt(action) + " " + Phrases.challenge(lang, ch.phrase) else confirmPrompt(action)
            }
        }
    }

    private suspend fun execute(action: Action, d: Decision): String? {
        log(d)
        val steps = Planner.plan(action)
        FridayLog.i("EXEC", "plan: ${steps.size} step(s) ${steps.joinToString { it.kind.name }}")
        val tRun = System.currentTimeMillis()
        val outcome = executor.run(d, steps)
        trace?.let { tr -> tr.execMs += System.currentTimeMillis() - tRun; if (!outcome.ok) tr.failed("exec_failed") }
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
