package com.localagent.routing

import java.time.Instant
import java.util.Locale

/**
 * 0.5.2: one ROUTER line per voice command saying which model handled it. Pure Kotlin (no Android) so it is unit-tested.
 *
 * ROUTER ts=<UTC ISO-8601> cmd="<text, max 60>" complexity=<0.00> model=<...> action=<...> route=<...>
 *        status=<...> outcome=<...> conf=<0.00> latency_ms=<n> parse_ms=<n> exec_ms=<n> reason=<...>
 *
 * FridayLog writes the area "ROUTER" in front of [RouterLine.format] and runs its PII redaction over the whole line.
 */
object RouterLog {
    const val TAG = "ROUTER"
    const val MAX_CMD = 60

    object Model {
        const val FAST_PATH = "fast-path"
        const val QWEN_05B = "Qwen 0.5B"
        const val QWEN_15B = "Qwen 1.5B"
        const val RULES = "rules"
    }

    enum class Status { ok, failed, needs_confirm, fallback }

    /** Collapses whitespace, swaps double quotes for single ones and caps the command at [MAX_CMD] characters. */
    fun cmd(text: String): String {
        val t = text.replace(Regex("\\s+"), " ").trim().replace('"', '\'')
        return if (t.length <= MAX_CMD) t else t.take(MAX_CMD - 1) + "…"
    }

    /** A token without spaces, or "-" when empty. */
    fun token(s: String?): String = s?.trim()?.replace(Regex("\\s+"), "_")?.takeIf { it.isNotEmpty() } ?: "-"
}

data class RouterLine(
    val cmd: String,
    val model: String,
    val action: String,
    val route: String,
    val status: RouterLog.Status,
    val conf: Double,
    val parseMs: Long,
    val execMs: Long,
    val reason: String?,
    val complexity: Double = TaskComplexity.score(cmd),
    val latencyMs: Long = parseMs + execMs,
    val outcome: String = status.name,
    val timestamp: String = Instant.now().toString()
) {
    fun format(): String = buildString {
        append("ts=").append(RouterLog.token(timestamp))
        append(" cmd=\"").append(RouterLog.cmd(cmd)).append('"')
        append(" complexity=").append(String.format(Locale.US, "%.2f", if (complexity.isNaN()) 0.0 else complexity.coerceIn(0.0, 1.0)))
        append(" model=").append(model)
        append(" action=").append(RouterLog.token(action))
        append(" route=").append(RouterLog.token(route))
        append(" status=").append(status.name)
        append(" outcome=").append(RouterLog.token(outcome))
        append(" conf=").append(String.format(Locale.US, "%.2f", if (conf.isNaN()) 0.0 else conf.coerceIn(0.0, 1.0)))
        append(" latency_ms=").append(latencyMs.coerceAtLeast(0))
        append(" parse_ms=").append(parseMs.coerceAtLeast(0))
        append(" exec_ms=").append(execMs.coerceAtLeast(0))
        append(" reason=").append(RouterLog.token(reason))
    }

    /** The line as it reads in the Logs screen, area included. */
    fun full(): String = "${RouterLog.TAG} ${format()}"
}

/**
 * Mutable per-command record filled in along the path (ControlPlane, SmartRouter) and emitted once at the end.
 * Status only escalates: ok/fallback -> needs_confirm -> failed.
 */
class RouterTrace(val cmd: String) {
    val startedAtMs: Long = System.currentTimeMillis()
    val complexity: Double = TaskComplexity.score(cmd)
    var outcome: String = "pending"
    var model: String = RouterLog.Model.RULES
    var action: String = "chat"
    var route: String = "-"
    var conf: Double = 0.0
    var parseMs: Long = 0
    var execMs: Long = 0
    var parsedRoute: String? = null
    private var status = RouterLog.Status.ok
    private val reasons = mutableListOf<String>()
    var emitted = false
        private set

    /** The smart router did not handle it; [why] is low_conf, unknown, timeout, parser_not_loaded, toggle_off… */
    fun fallback(why: String) { if (status == RouterLog.Status.ok) status = RouterLog.Status.fallback; reason(why) }
    fun reason(why: String) { val w = RouterLog.token(why); if (w != "-" && w !in reasons) reasons += w }
    fun needsConfirm() { if (status != RouterLog.Status.failed) status = RouterLog.Status.needs_confirm }
    fun failed(why: String? = null) { status = RouterLog.Status.failed; why?.let { reason(it) } }
    fun status(s: RouterLog.Status) = when (s) {
        RouterLog.Status.failed -> failed()
        RouterLog.Status.needs_confirm -> needsConfirm()
        RouterLog.Status.fallback -> if (status == RouterLog.Status.ok) status = RouterLog.Status.fallback else Unit
        RouterLog.Status.ok -> Unit
    }

    fun line() = RouterLine(
        cmd, model, action, route, status, conf, parseMs, execMs,
        reasons.joinToString(",").ifEmpty { null }, complexity,
        System.currentTimeMillis() - startedAtMs, if (outcome == "pending") status.name else outcome
    )

    /** Returns the formatted body the first time only, so a command can never log twice. */
    fun take(): String? { if (emitted) return null; emitted = true; return line().format() }
}
