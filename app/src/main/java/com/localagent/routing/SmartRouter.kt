package com.localagent.routing

import android.accessibilityservice.AccessibilityService
import android.content.Context
import android.media.AudioManager
import android.os.SystemClock
import android.view.KeyEvent
import com.localagent.accessibility.UiDriver
import com.localagent.exec.AgentAccessibilityService
import com.localagent.intent.FastResult
import com.localagent.intent.LlamaEngine
import com.localagent.intent.LlmEngine
import com.localagent.log.FridayLog
import com.localagent.security.ConfirmPrompt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull

/**
 * 0.5.1 two-stage router. Stage A: Qwen2.5-0.5B-Instruct turns the command into one JSON intent (GBNF-constrained).
 * Stage B: [IntentDispatcher] (deterministic Kotlin) runs it with the existing local functions.
 * 0.6.0: the parser call waits for the shared CPU lock without spending its timeout (8 s on the first call after a
 * load, 4 s after), and a missing parser triggers a background (re)load instead of silently staying on the 1.5B.
 * Returns null to fall through to the rules and the 1.5B conversational model (unknown, low confidence,
 * cloud questions, blocked by the negation guard, parser not loaded).
 * 0.6.1 ("head"): [route] returns an [Outcome] carrying the parsed intent (with its `say`) even when it falls
 * through, so ControlPlane can speak the head's line at once and hand the rest to the 1.5B in the background.
 * `chat` (small talk) is answered by the head itself.
 */
class SmartRouter(
    private val parser: () -> LlmEngine?,
    private val dispatcher: IntentDispatcher,
    private val enabled: () -> Boolean,
    /** 0.6.0: first call after a (re)load gets longer (cold caches); later calls the normal budget. */
    private val firstTimeoutMs: Long = 10_000,
    private val timeoutMs: Long = 6_000,
    /** Called (without waiting) when a command arrives and the parser isn't loaded, so it can be loaded for the next one. */
    private val onMissing: () -> Unit = {},
    /** Why the parser isn't loaded, for the ROUTER line (parser_not_downloaded, parser_low_memory…). */
    private val missingReason: () -> String = { "parser_not_loaded" }
) {
    @Volatile private var warmEngine: LlmEngine? = null

    /**
     * [intent] is what the 0.5B parsed (null when it didn't run or gave nothing); [result] is non-null when the head
     * handled the command itself (a direct action or chat); [status] is the dispatcher's status for that result.
     */
    data class Outcome(val intent: ParsedIntent?, val result: FastResult?, val status: IntentDispatcher.Status? = null) {
        companion object { val NONE = Outcome(null, null) }
    }

    /** Fills [trace] (which model, action, timings, why it fell back); ControlPlane emits the single ROUTER line. */
    suspend fun route(text: String, trace: RouterTrace? = null): Outcome {
        if (!enabled()) { trace?.fallback("toggle_off"); return Outcome.NONE }
        val llm = parser()?.takeIf { it.isLoaded } ?: run {
            runCatching { onMissing() }
            trace?.fallback(missingReason()); return Outcome.NONE
        }
        val first = warmEngine !== llm
        val budget = if (first) firstTimeoutMs else timeoutMs
        val t0 = SystemClock.elapsedRealtime()
        var waited = 0L
        var errored = false
        val raw = try {
            if (llm is LlamaEngine) llm.completeWithin(budget, IntentParser.prompt(text), IntentParser.GRAMMAR, IntentParser.MAX_TOKENS) { waited = it }
            else withTimeoutOrNull(budget) { llm.complete(IntentParser.prompt(text), IntentParser.GRAMMAR, IntentParser.MAX_TOKENS) }
        } catch (e: CancellationException) { throw e } catch (t: Throwable) {
            FridayLog.w("PARSE", "parser error: ${t.message}"); errored = true; null
        }
        val tParse = SystemClock.elapsedRealtime() - t0 - waited
        trace?.parseMs = tParse
        if (waited > 200) FridayLog.i("PARSE", "waited $waited ms for the CPU (other model busy)")
        if (raw == null) {
            FridayLog.w("PARSE", "parser gave nothing in $tParse ms (budget $budget ms${if (first) ", first call" else ""}) -> fallback")
            trace?.fallback(if (errored) "parser_error" else "timeout"); return Outcome.NONE
        }
        warmEngine = llm
        val intent = IntentParser.parse(raw)
        trace?.apply { conf = intent.confidence; parsedRoute = intent.route }
        FridayLog.i("PARSE", "parsed in $tParse ms: ${intent.action} ${intent.params} route=${intent.route} neg=${intent.negated} conf=${intent.confidence} say=${intent.say.length} chars")
        if (NegationGuard.blocks(text, intent)) {
            FridayLog.w("PARSE", "negation guard blocked ${intent.action} -> fallback"); trace?.fallback("negation_blocked")
            return Outcome(intent.copy(action = IntentParser.UNKNOWN, params = emptyMap()), null)
        }
        if (intent.isUnknown) {
            FridayLog.i("PARSE", "unknown / low confidence -> 1.5B")
            trace?.fallback(if (intent.action == IntentParser.UNKNOWN) "unknown" else "low_conf"); return Outcome(intent, null)
        }
        if (intent.route == "cloud_gemini" || intent.action == "query_gemini") {
            FridayLog.i("PARSE", "web question -> 1.5B first (cloud only if it doesn't know)"); trace?.fallback("web_question"); return Outcome(intent, null)
        }
        if (intent.action == IntentParser.CHAT) {
            FridayLog.i("PARSE", "small talk, answered by the head")
            trace?.apply { model = RouterLog.Model.QWEN_05B; action = "chat"; route = "local" }
            return Outcome(intent, FastResult.Reply(null), IntentDispatcher.Status.ok)
        }
        val t1 = SystemClock.elapsedRealtime()
        val r = dispatcher.dispatch(intent, text)
        val tExec = SystemClock.elapsedRealtime() - t1
        FridayLog.i("PARSE", "dispatch ${r.status} in $tExec ms${r.note?.let { " ($it)" } ?: ""}")
        if (r.status == IntentDispatcher.Status.fallback || r.result == null) {
            trace?.fallback(if (r.note == TAP_NOT_ASKED) TAP_NOT_ASKED else "unsupported"); return Outcome(intent, null)
        }
        trace?.apply {
            model = RouterLog.Model.QWEN_05B
            action = intent.action
            route = intent.route
            execMs += tExec
            status(RouterLog.Status.valueOf(r.status.name))
            if (r.status == IntentDispatcher.Status.failed) r.note?.let { reason(it) }
        }
        return Outcome(intent, r.result, r.status)
    }

    companion object { const val TAP_NOT_ASKED = "tap_not_asked" }
}

/** Stage B: maps action + params onto the existing local functions. */
class IntentDispatcher(private val ctx: Context) {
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
            "ui_action" -> ui(s("command", "action")?.lowercase(), s("text", "target", "label"), text)
            "close_app" -> close()
            else -> fallback("unhandled ${i.action}")
        }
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

    private suspend fun ui(cmd: String?, target: String?, text: String): Result {
        val svc = AgentAccessibilityService.instance ?: return Result(Status.failed, FastResult.Reply("Turn on screen control for Friday first."), "a11y off")
        val c = cmd?.replace(' ', '_') ?: return fallback("no ui command")
        fun global(a: Int) = Result(if (svc.performGlobalAction(a)) Status.ok else Status.failed, FastResult.Reply(null), "global $c")
        // 0.6.1: a tap only when the user's own words ask for one (TouchGuard); otherwise it goes to the 1.5B.
        return when (TouchGuard.resolve(c, target, text)) {
            TouchGuard.UiOp.BACK -> global(AccessibilityService.GLOBAL_ACTION_BACK)
            TouchGuard.UiOp.HOME -> global(AccessibilityService.GLOBAL_ACTION_HOME)
            TouchGuard.UiOp.RECENTS -> global(AccessibilityService.GLOBAL_ACTION_RECENTS)
            TouchGuard.UiOp.NOTIFICATIONS -> global(AccessibilityService.GLOBAL_ACTION_NOTIFICATIONS)
            TouchGuard.UiOp.SCROLL_DOWN -> Result(if (UiDriver.swipe(svc, up = true)) Status.ok else Status.failed, FastResult.Reply(null), c)
            TouchGuard.UiOp.SCROLL_UP -> Result(if (UiDriver.swipe(svc, up = false)) Status.ok else Status.failed, FastResult.Reply(null), c)
            TouchGuard.UiOp.TAP -> tap(svc, target!!)
            TouchGuard.UiOp.NONE -> if ("tap" in c || "click" in c || "press" in c || "touch" in c) fallback(SmartRouter.TAP_NOT_ASKED)
                else fallback("ui command $c not supported")
        }
    }

    private suspend fun tap(svc: AgentAccessibilityService, label: String): Result {
        val node = svc.rootInActiveWindow?.findAccessibilityNodeInfosByText(label)?.firstOrNull { it.isVisibleToUser }
            ?: return Result(Status.failed, FastResult.Reply("I can't see $label on the screen."), "no node")
        val kind = ConfirmPrompt.classifyLabel(label)
        if (kind != null) {
            val r = ConfirmPrompt.ask(kind, "Tap \"$label\"") { if (UiDriver.tap(svc, node)) "Done." else "That didn't work." }
            return Result(Status.needs_confirm, FastResult.Reply("Should I tap ${r.summary.removePrefix("Tap ")}?"), "destructive tap")
        }
        return Result(if (UiDriver.tap(svc, node)) Status.ok else Status.failed, FastResult.Reply(null), "tap")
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
