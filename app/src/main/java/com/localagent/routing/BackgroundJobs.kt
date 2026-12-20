package com.localagent.routing

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * 0.6.1: one background slot for the Qwen 1.5B. The head (0.5B / rules / templates) answers at once and hands
 * anything heavier to [submit]; the answer is spoken through [announcer] when it is ready. A new job replaces a
 * running one (the old one is cancelled), and [cancel] ("ruko", "cancel", "stop") stops it. Pure (no Android).
 */
class BackgroundJobs(
    private val scope: CoroutineScope,
    private val clock: () -> Long = System::currentTimeMillis,
    private val log: (String) -> Unit = {}
) {
    class Running internal constructor(val id: Long, val text: String, val intent: String, val startedAt: Long) {
        @Volatile var cancelled = false
            internal set
        @Volatile internal var job: Job? = null
        val active get() = !cancelled && job?.isActive == true
    }

    @Volatile private var cur: Running? = null
    private var nextId = 1L

    /** Speaks a finished job's answer; the second argument is false once that job was cancelled or replaced. */
    @Volatile var announcer: ((String, () -> Boolean) -> Unit)? = null

    val current: Running? get() = cur?.takeIf { it.active }
    val busy: Boolean get() = current != null

    /** Starts [work] in the background, cancelling a job that is still running ("superseded"). */
    fun submit(text: String, intent: String, work: suspend () -> String?): Running {
        val r: Running
        val prev: Running?
        synchronized(this) { prev = cur; r = Running(nextId++, text, intent, clock()); cur = r }
        prev?.takeIf { it.active }?.let { stop(it, "superseded by #${r.id}") }
        val j = scope.launch(start = CoroutineStart.LAZY) {
            val out = try { work() } catch (c: CancellationException) { throw c } catch (t: Throwable) {
                log("job #${r.id} failed: ${t.javaClass.simpleName}"); null
            }
            val ms = clock() - r.startedAt
            if (r.cancelled) { log("job #${r.id} finished after cancel, dropped ($ms ms)"); return@launch }
            log("job #${r.id} done in $ms ms${if (out.isNullOrBlank()) ", nothing to say" else ""}")
            if (!out.isNullOrBlank()) announcer?.invoke(out) { !r.cancelled }
        }
        r.job = j
        j.invokeOnCompletion { synchronized(this) { if (cur === r) cur = null } }
        log("job #${r.id} queued (intent=$intent)")
        j.start()
        return r
    }

    /** Cancels the running job, if any. Returns true when something was cancelled. */
    fun cancel(why: String): Boolean {
        val r = cur?.takeIf { it.active } ?: return false
        stop(r, why)
        return true
    }

    private fun stop(r: Running, why: String) {
        r.cancelled = true
        r.job?.cancel(CancellationException(why))
        synchronized(this) { if (cur === r) cur = null }
        log("job #${r.id} cancelled ($why) after ${clock() - r.startedAt} ms")
    }
}

/** Words that stop a running background job. Only short, whole utterances, so "stop the music" stays a command. */
object CancelWords {
    private val WORDS = setOf(
        "ruko", "ruk", "ruk jao", "ruk ja", "rukjao", "ruko ruko", "ruko na", "ruk jaao", "thehro", "theher jao",
        "cancel", "cancel it", "cancel karo", "cancel kar do", "cancel that", "stop", "stop it", "stop that", "stop stop",
        "bas", "bas karo", "bas kar", "bas bas", "rehne do", "rahne do", "rehne de", "chhodo", "chodo", "chhod do", "chod do",
        "never mind", "nevermind", "forget it", "leave it", "band karo", "abort",
        "रुको", "रुक", "रुक जाओ", "रुको रुको", "ठहरो", "बस", "बस करो", "कैंसल", "कैंसिल", "रहने दो", "छोड़ो", "छोड़ दो", "स्टॉप")
    private val LEAD = Regex("^(?:(?:friday|hey|ok|okay|please|arre|are|acha|achha)\\s+)+")
    private val TAIL = Regex("(?:\\s+(?:please|friday|na|yaar|ji))+$")

    fun normalize(text: String): String =
        text.lowercase().replace(Regex("[.,!?।]+"), " ").replace(Regex("\\s+"), " ").trim().replace(LEAD, "").replace(TAIL, "").trim()

    fun isCancel(text: String): Boolean = normalize(text) in WORDS
}
