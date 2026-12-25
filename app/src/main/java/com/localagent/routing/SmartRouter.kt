package com.localagent.routing

import android.accessibilityservice.AccessibilityService
import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.os.SystemClock
import android.view.KeyEvent
import com.localagent.accessibility.Selector
import com.localagent.accessibility.UiDriver
import com.localagent.exec.AgentAccessibilityService
import com.localagent.exec.ScreenReader
import com.localagent.intent.AppCatalog
import com.localagent.intent.FastResult
import com.localagent.intent.LlmEngine
import com.localagent.log.FridayLog
import com.localagent.security.ConfirmPrompt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull

/**
 * 0.5.1 two-stage router. Stage A: Qwen2.5-0.5B-Instruct turns the command into one JSON intent (GBNF-constrained).
 * Stage B: [IntentDispatcher] (deterministic Kotlin) runs it with the existing local functions.
 *
 * 0.5.3 reliability: up to two speech alternatives are tried; a parser timeout, an unknown/low-confidence
 * parse, a cloud route for plainly local work, or an unsupported dispatch all take a deterministic
 * lexicon rescue ([UiCommands.rescueIntent]) before giving up, so an actionable English/Hindi/Hinglish
 * command is acted on instead of dissolving into chat. Only then does it fall through to the rules
 * and the 1.5B model (cloud_gemini -> rules -> 1.5B). The negation guard still aborts everything.
 */
class SmartRouter(
    private val parser: suspend () -> LlmEngine?,
    private val dispatcher: IntentDispatcher,
    private val enabled: () -> Boolean,
    private val timeoutMs: Long = 10_000,
    private val parserWaitMs: Long = 20_000
) {
    /** Fills [trace] (which model, action, timings, why it fell back); ControlPlane emits the single ROUTER line. */
    suspend fun route(text: String, trace: RouterTrace? = null): FastResult? = route(listOf(text), trace)

    suspend fun route(texts: List<String>, trace: RouterTrace? = null): FastResult? {
        if (!enabled()) { trace?.fallback("toggle_off"); return null }
        // 0.6.2: the 0.5B parser is the main routing brain — wait (bounded) for a still-running
        // cold load instead of bypassing it straight to the 1.5B. If the parser never comes up,
        // the deterministic lexicon rescue still routes local commands on-device.
        val llm = withTimeoutOrNull(parserWaitMs) { parser() }?.takeIf { it.isLoaded }
        if (llm == null) {
            trace?.fallback("parser_not_loaded")
            for (t in texts.take(2)) rescue(t, trace, "parser_down_rescue")?.let { return it }
            return null
        }
        val attempts = texts.take(2)
        for ((idx, text) in attempts.withIndex()) {
            val (hit, code) = routeOne(llm, text, trace)
            if (hit != null) return hit
            if (code == CODE_ABORT) return null
            if (code == CODE_CLOUD) {
                // Confident cloud/chat parse: don't burn seconds parsing more alternatives.
                for (t in attempts.drop(idx + 1)) rescue(t, trace, "cloud_rescue")?.let { return it }
                return null
            }
            if (code == CODE_TIMEOUT && idx < attempts.lastIndex) {
                // The parser just burned a full timeout: don't make the user wait through a second
                // one for the next alternative — rescue those from their words alone.
                val rest = attempts.drop(idx + 1)
                for (t in rest) rescue(t, trace, "timeout_rescue")?.let { return it }
                return null
            }
        }
        return null
    }

    // routeOne outcome codes: 0 = try next candidate, 1 = abort (negation), 2 = parser timed out.
    private companion object {
        const val CODE_NEXT = 0; const val CODE_ABORT = 1; const val CODE_TIMEOUT = 2; const val CODE_CLOUD = 3
        val DISPATCHABLE = setOf("launch_app", "close_app", "media_control", "call", "message", "setting", "ui_action")
    }

    /** Returns the result (or null to try the next candidate / fall through) and an outcome code. */
    private suspend fun routeOne(llm: LlmEngine, text: String, trace: RouterTrace?): Pair<FastResult?, Int> {
        val t0 = SystemClock.elapsedRealtime()
        var errored = false
        val raw = try {
            withTimeoutOrNull(timeoutMs) { llm.complete(IntentParser.prompt(text), IntentParser.GRAMMAR, 96) }
        } catch (e: CancellationException) { throw e } catch (t: Throwable) {
            FridayLog.w("PARSE", "parser error: ${t.message}"); errored = true; null
        }
        val tParse = SystemClock.elapsedRealtime() - t0
        trace?.let { it.parseMs += tParse }
        if (raw == null) {
            FridayLog.w("PARSE", "parser gave nothing in $tParse ms -> lexicon rescue")
            val why = if (errored) "parser_error" else "timeout"
            rescue(text, trace, "${why}_rescue")?.let { return it to CODE_NEXT }
            trace?.fallback(why); return null to if (errored) CODE_NEXT else CODE_TIMEOUT
        }
        val intent = IntentParser.parse(raw)
        trace?.apply { conf = intent.confidence; parsedRoute = intent.route }
        FridayLog.i("PARSE", "parsed in $tParse ms: ${intent.action} ${intent.params} route=${intent.route} neg=${intent.negated} conf=${intent.confidence}")
        if (NegationGuard.blocks(text, intent)) {
            FridayLog.w("PARSE", "negation guard blocked ${intent.action} -> fallback")
            trace?.fallback("negation_blocked"); return null to CODE_ABORT
        }
        if (intent.isUnknown) {
            FridayLog.i("PARSE", "unknown / low confidence -> lexicon rescue")
            rescue(text, trace, "low_conf_rescue")?.let { return it to CODE_NEXT }
            trace?.fallback(if (intent.action == IntentParser.UNKNOWN) "unknown" else "low_conf"); return null to CODE_NEXT
        }
        // 0.6.5 intent-first: a confident ACTION parse executes locally even if the parser lazily
        // labelled it cloud_gemini — the verb beats the route label. Only genuine questions
        // (query_gemini and other non-dispatchable intents) take the cloud-question path.
        if ((intent.route == "cloud_gemini" || intent.action == "query_gemini") && intent.action !in DISPATCHABLE) {
            if (UiCommands.isLocalActionable(text)) {
                FridayLog.i("PARSE", "cloud route for a local command -> lexicon rescue")
                rescue(text, trace, "local_override")?.let { return it to CODE_NEXT }
            }
            FridayLog.i("PARSE", "cloud question -> 1.5B chat (no cloud engine wired)"); trace?.fallback("cloud_unwired")
            return null to if (intent.confidence >= 0.85f) CODE_CLOUD else CODE_NEXT
        }
        val t1 = SystemClock.elapsedRealtime()
        val r = dispatcher.dispatch(intent, text)
        val tExec = SystemClock.elapsedRealtime() - t1
        FridayLog.i("PARSE", "dispatch ${r.status} in $tExec ms${r.note?.let { " ($it)" } ?: ""}")
        if (r.status == IntentDispatcher.Status.fallback || r.result == null) {
            rescue(text, trace, "unsupported_rescue")?.let { return it to CODE_NEXT }
            trace?.fallback("unsupported"); return null to CODE_NEXT
        }
        trace?.apply {
            model = RouterLog.Model.QWEN_05B
            action = intent.action
            route = if (intent.route == "cloud_gemini") "local" else intent.route
            if (intent.route == "cloud_gemini") reason("cloud_label_local_dispatch")
            execMs += tExec
            status(RouterLog.Status.valueOf(r.status.name))
            if (r.status == IntentDispatcher.Status.failed) r.note?.let { reason(it) }
        }
        return r.result to CODE_NEXT
    }

    /** Deterministic Stage B rescue from the words alone; the negation guard is re-checked here too. */
    private suspend fun rescue(text: String, trace: RouterTrace?, why: String): FastResult? {
        val intent = UiCommands.rescueIntent(text) ?: return null
        if (NegationGuard.blocks(text, intent)) { trace?.fallback("negation_blocked"); return null }
        val t1 = SystemClock.elapsedRealtime()
        val r = dispatcher.dispatch(intent, text)
        val tExec = SystemClock.elapsedRealtime() - t1
        if (r.status == IntentDispatcher.Status.fallback || r.result == null) return null
        FridayLog.i("PARSE", "lexicon rescue ($why) ${intent.action} ${intent.params} -> ${r.status} in $tExec ms")
        trace?.apply {
            model = RouterLog.Model.RULES
            action = intent.action
            route = "local"
            conf = maxOf(conf, intent.confidence)
            parsedRoute = "local"
            execMs += tExec
            reason(why)
            status(RouterLog.Status.valueOf(r.status.name))
            if (r.status == IntentDispatcher.Status.failed) r.note?.let { reason(it) }
        }
        return r.result
    }
}

/** Stage B: maps action + params onto the existing local functions. Everything stays on-device:
 *  app launches via [AppCatalog] packages and physical touches in the foreground app. */
class IntentDispatcher(private val ctx: Context, private val journal: TaskJournal? = null) {
    enum class Status { ok, failed, needs_confirm, fallback }
    data class Result(val status: Status, val result: FastResult?, val note: String? = null)

    private fun fallback(why: String) = Result(Status.fallback, null, why)
    /** Validated + confirmation-gated by ControlPlane.decide like any other tool call. */
    private fun tool(name: String, args: Map<String, Any?>) = Result(Status.ok, FastResult.Tool(name, args, "smart router"), "-> $name")

    suspend fun dispatch(i: ParsedIntent, text: String): Result {
        val p = i.params
        fun s(vararg keys: String) = keys.firstNotNullOfOrNull { k -> p[k]?.toString()?.trim()?.takeIf { it.isNotEmpty() } }
        return when (i.action) {
            "launch_app" -> s("app", "name", "package")?.let { tool("open_app", mapOf("app" to it)) } ?: fallback("no app named")
            "call" -> s("contact", "name", "to", "number")?.let { tool("call", mapOf("contact" to it)) } ?: fallback("no contact")
            "message" -> {
                val to = s("contact", "name", "to"); val body = s("text", "message", "body")
                if (to == null || body == null) fallback("message needs contact and text")
                else tool("send_message", mapOf("contact" to to, "text" to body, "app" to s("app")))
            }
            "setting" -> setting(s("setting", "name"), s("state", "value", "on", "command"))
            "media_control" -> media(s("command", "action")?.lowercase(), s("query", "song", "title"), s("app"))
            "ui_action" -> {
                val steps = UiCommands.stepsFor(i, text)
                if (steps.isEmpty()) fallback("no touch steps for ui_action") else executeSteps(steps)
            }
            "close_app" -> close()
            else -> fallback("unhandled ${i.action}")
        }
    }

    private sealed interface TapOutcome {
        object Done : TapOutcome
        object Missing : TapOutcome
        object Refused : TapOutcome
        data class Gated(val label: String) : TapOutcome
    }

    /** Runs touch steps in order on the foreground app; stops (and says so) at the first step that fails or needs a yes.
     *  0.6.0: every step is verified (foreground app after launch, screen signature after taps,
     *  one coordinate retry for refused taps) and the remaining tail is journaled before each
     *  step so an interrupted sequence resumes at the failed step via [resume]. */
    private suspend fun executeSteps(steps: List<UiStep>): Result {
        val svc = AgentAccessibilityService.instance ?: return Result(Status.failed, FastResult.Reply("Turn on screen control for Friday first."), "a11y off")
        fun global(a: Int) = svc.performGlobalAction(a)
        journal?.save(steps, 0, steps.size)
        for ((idx, step) in steps.withIndex()) {
            when (step) {
                is UiStep.OpenApp -> {
                    if (!openApp(step.spoken)) return Result(Status.failed, FastResult.Reply("I couldn't open ${step.spoken}."), "open failed")
                    delay(1_500)
                    verifyForeground(step.spoken)
                }
                is UiStep.Tap -> when (val t = tapLabelVerified(svc, step.label)) {
                    TapOutcome.Done -> if (idx < steps.lastIndex) delay(900)
                    is TapOutcome.Gated -> return Result(Status.needs_confirm, FastResult.Reply("Should I tap \"${t.label}\"?"), "destructive tap")
                    TapOutcome.Missing -> return Result(Status.failed, FastResult.Reply("I can't see ${step.label} on the screen."), "no node")
                    TapOutcome.Refused -> return Result(Status.failed, FastResult.Reply(null), "tap refused")
                }
                UiStep.ScrollDown -> { if (!UiDriver.swipe(svc, up = true)) return Result(Status.failed, FastResult.Reply(null), "scroll_down"); delay(400) }
                UiStep.ScrollUp -> { if (!UiDriver.swipe(svc, up = false)) return Result(Status.failed, FastResult.Reply(null), "scroll_up"); delay(400) }
                UiStep.Back -> if (!global(AccessibilityService.GLOBAL_ACTION_BACK)) return Result(Status.failed, FastResult.Reply(null), "back")
                UiStep.Home -> if (!global(AccessibilityService.GLOBAL_ACTION_HOME)) return Result(Status.failed, FastResult.Reply(null), "home")
                UiStep.Recents -> if (!global(AccessibilityService.GLOBAL_ACTION_RECENTS)) return Result(Status.failed, FastResult.Reply(null), "recents")
                UiStep.Notifications -> if (!global(AccessibilityService.GLOBAL_ACTION_NOTIFICATIONS)) return Result(Status.failed, FastResult.Reply(null), "notifications")
            }
            journal?.save(steps.subList(idx + 1, steps.size), idx + 1, steps.size)
        }
        journal?.clear()
        return Result(Status.ok, FastResult.Reply(null), "touch ${steps.size} step(s)")
    }

    /** After launching, confirm the expected app actually reached the foreground; retry the launch once if not. */
    private suspend fun verifyForeground(spoken: String) {
        val expected = AppCatalog.lookup(spoken)?.packages ?: return
        if (expected.isEmpty()) return
        val fg = AgentAccessibilityService.foreground.value
        if (fg.isEmpty() || fg in expected) return
        FridayLog.w("VERIFY", "open \"$spoken\": foreground is $fg, expected one of $expected — retrying launch")
        if (openApp(spoken)) delay(1_200)
        FridayLog.i("VERIFY", "open retry -> foreground ${AgentAccessibilityService.foreground.value}")
    }

    /** Verify+retry wrapper around [tapLabel]: a refused tap retries at the node's centre, a
     *  missing label re-finds after a settle, and a Done tap whose screen didn't change is
     *  logged (never re-tapped — a toggle would flip twice). Gated outcomes pass through untouched. */
    private suspend fun tapLabelVerified(svc: AgentAccessibilityService, label: String): TapOutcome {
        val pre = screenSig()
        var t = tapLabel(svc, label)
        if (t == TapOutcome.Refused) {
            val node = UiDriver.find(svc, Selector(text = label, desc = label))
            if (node != null) {
                val r = android.graphics.Rect(); node.getBoundsInScreen(r)
                if (!r.isEmpty && UiDriver.tapAt(svc, r.exactCenterX(), r.exactCenterY())) t = TapOutcome.Done
            }
            FridayLog.i("VERIFY", "tap \"$label\" refused -> coordinate retry -> $t")
        } else if (t == TapOutcome.Missing) {
            delay(800)
            t = tapLabel(svc, label)
            FridayLog.i("VERIFY", "tap \"$label\" missing -> re-find after settle -> $t")
        }
        if (t == TapOutcome.Done) {
            delay(500)
            val post = screenSig()
            if (pre != null && post == pre) FridayLog.w("VERIFY", "tap \"$label\" reported Done but the screen is unchanged (focus/no-op tap?)")
        }
        return t
    }

    private suspend fun screenSig(): String? = runCatching { ScreenReader().read()?.hash }.getOrNull()

    /** Resume the journaled tail of an interrupted touch sequence (0.6.0). */
    suspend fun resume(): Result {
        val j = journal ?: return Result(Status.fallback, null, "no journal")
        val pending = j.load() ?: return Result(Status.fallback, null, "nothing to resume")
        FridayLog.i("PARSE", "resuming touch sequence: ${pending.steps.size} step(s) left (${pending.done}/${pending.total} done)")
        return executeSteps(pending.steps)
    }

    /** Bring the named app forward (AppCatalog packages in order, else the spoken name as a package). */
    private fun openApp(spoken: String): Boolean {
        val packages = AppCatalog.lookup(spoken)?.packages ?: listOf(spoken)
        for (pkg in packages) {
            val intent = ctx.packageManager.getLaunchIntentForPackage(pkg) ?: continue
            try {
                ctx.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                FridayLog.i("PARSE", "touch: opened $pkg for \"${spoken}\"")
                return true
            } catch (e: Exception) {
                FridayLog.w("PARSE", "touch: could not open $pkg (${e.message})")
            }
        }
        return false
    }

    private suspend fun tapLabel(svc: AgentAccessibilityService, label: String): TapOutcome {
        val node = svc.rootInActiveWindow?.findAccessibilityNodeInfosByText(label)?.firstOrNull { it.isVisibleToUser }
            ?: UiDriver.find(svc, Selector(text = label, desc = label))
            ?: return TapOutcome.Missing
        val kind = ConfirmPrompt.classifyLabel(label)
        if (kind != null) {
            ConfirmPrompt.ask(kind, "Tap \"$label\"") { if (UiDriver.tap(svc, node)) "Done." else "That didn't work." }
            return TapOutcome.Gated(label)
        }
        return if (UiDriver.tap(svc, node)) TapOutcome.Done else TapOutcome.Refused
    }

    private fun setting(name: String?, state: String?): Result {
        val n = name?.lowercase()?.replace(' ', '_') ?: return fallback("no setting")
        val st = state?.lowercase()
        val on = when {
            st == null -> true
            st in setOf("off", "false", "disable", "band", "down", "low", "min") -> false
            else -> true
        }
        val key = when {
            "wifi" in n || "wi-fi" in n -> "wifi"
            "bluetooth" in n -> "bluetooth"
            "flash" in n || "torch" in n -> "flashlight"
            "dnd" in n || "disturb" in n || "silent" in n -> "dnd"
            "airplane" in n || "flight" in n || "aeroplane" in n -> "airplane"
            "bright" in n -> return tool("toggle_setting", mapOf("setting" to if (on) "brightness_max" else "brightness_min", "on" to true))
            "volume" in n -> return media(if (on) "volume_up" else "volume_down", null, null)
            else -> return fallback("setting $n not supported")
        }
        return tool("toggle_setting", mapOf("setting" to key, "on" to on))
    }

    private fun media(cmd: String?, query: String?, app: String?): Result {
        val c = cmd?.replace(' ', '_') ?: return fallback("no media command")
        val am = ctx.getSystemService(AudioManager::class.java) ?: return Result(Status.failed, FastResult.Reply("I couldn't reach the audio controls."))
        fun vol(dir: Int) { am.adjustStreamVolume(AudioManager.STREAM_MUSIC, dir, AudioManager.FLAG_SHOW_UI) }
        fun key(code: Int) {
            am.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, code)); am.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, code))
        }
        when {
            "volume_up" in c || c == "louder" || "increase" in c -> vol(AudioManager.ADJUST_RAISE)
            "volume_down" in c || c == "quieter" || "decrease" in c -> vol(AudioManager.ADJUST_LOWER)
            "unmute" in c -> vol(AudioManager.ADJUST_UNMUTE)
            "mute" in c -> vol(AudioManager.ADJUST_MUTE)
            (c == "play" || c == "search") && query != null ->
                return tool("search_media", mapOf("query" to query, "type" to "any", "app" to app))
            "pause" in c && "play" in c -> key(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE)
            "pause" in c -> key(KeyEvent.KEYCODE_MEDIA_PAUSE)
            c == "play" || "resume" in c -> key(KeyEvent.KEYCODE_MEDIA_PLAY)
            "next" in c || "skip" in c -> key(KeyEvent.KEYCODE_MEDIA_NEXT)
            "prev" in c || "back" in c -> key(KeyEvent.KEYCODE_MEDIA_PREVIOUS)
            "stop" in c -> key(KeyEvent.KEYCODE_MEDIA_STOP)
            else -> return fallback("media command $c not supported")
        }
        return Result(Status.ok, FastResult.Reply(null), "media $c")
    }

    /** "Close" = leave the app (go Home); Android gives an assistant no way to kill another app. Always confirmed. */
    private fun close(): Result {
        val svc = AgentAccessibilityService.instance ?: return Result(Status.failed, FastResult.Reply("Turn on screen control for Friday first."), "a11y off")
        ConfirmPrompt.ask(ConfirmPrompt.Kind.OTHER, "Close the current app") {
            if (svc.performGlobalAction(AccessibilityService.GLOBAL_ACTION_HOME)) "Closed." else "That didn't work."
        }
        return Result(Status.needs_confirm, FastResult.Reply("Close this app?"), "close_app")
    }
}
