package com.localagent.app

import android.app.ActivityManager
import android.content.Context
import android.os.SystemClock
import com.localagent.intent.LlamaEngine
import com.localagent.log.FridayLog
import com.localagent.routing.IntentParser
import com.localagent.routing.RouterStatus
import com.localagent.routing.RouterStatus.State
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext

/**
 * 0.6.0: owns the Qwen 0.5B router (intent parser) context.
 *
 *  - [load] runs at service start BEFORE the 1.5B warm-up (it is small and every command needs it).
 *  - [maybeRetry] is called when a command arrives and the parser isn't loaded, and after the router download:
 *    it loads in the background (never blocks the command), at most once per [RETRY_MS] after a real failure
 *    (low memory / load error). "Not downloaded" is a cheap file check, so it is re-checked on every command.
 *  - Every outcome goes to [RouterStatus] (Settings and the home screen show it) and the ROUTER log area.
 */
class ParserLoader(private val ctx: Context, private val scope: CoroutineScope, private val enabled: () -> Boolean) {
    @Volatile private var engine: LlamaEngine? = null
    private val busy = Mutex()
    @Volatile private var lastFailureAt = 0L

    fun current(): LlamaEngine? = engine?.takeIf { it.isLoaded }

    /** Background (re)load if needed; returns at once. [force] skips the retry pause (download finished, toggle on). */
    fun maybeRetry(why: String, force: Boolean = false) {
        if (current() != null || busy.isLocked) return
        if (!enabled()) { RouterStatus.set(State.OFF); return }
        val st = RouterStatus.info.value.state
        val paused = (st == State.LOW_MEMORY || st == State.FAILED) &&
            SystemClock.elapsedRealtime() - lastFailureAt < RETRY_MS
        if (paused && !force) return
        if (st == State.NOT_DOWNLOADED && !ModelStore.isReady(ctx, ModelStore.QWEN_0_5B)) return
        scope.launch { load(why) }
    }

    /** Loads the parser if it isn't loaded. Never throws; the reason for any failure is logged and shown. */
    suspend fun load(why: String) {
        if (!busy.tryLock()) return
        try { doLoad(why) } finally { busy.unlock() }
    }

    private suspend fun doLoad(why: String) {
        if (current() != null) return
        val m = ModelStore.QWEN_0_5B
        if (!enabled()) { RouterStatus.set(State.OFF); FridayLog.i("ROUTER", "router off in Settings, using 1.5B path"); return }
        if (!LlamaEngine.cpuSupported()) { RouterStatus.set(State.CPU_UNSUPPORTED); FridayLog.w("ROUTER", "router not loaded: CPU lacks dotprod"); return }
        if (!ModelStore.isReady(ctx, m)) {
            RouterStatus.set(State.NOT_DOWNLOADED)
            FridayLog.i("ROUTER", "router not loaded ($why): model not downloaded, using 1.5B path"); return
        }
        RouterStatus.set(State.CHECKING)
        val reject = withContext(Dispatchers.IO) { runCatching { ModelStore.rejectReason(ctx, m) }.getOrElse { "check failed: ${it.message}" } }
        if (reject != null) { fail(reject); return }

        val am = ctx.getSystemService(ActivityManager::class.java)
        val mi = ActivityManager.MemoryInfo().also { am.getMemoryInfo(it) }
        val needMb = RouterStatus.neededMb(m.bytes)
        val availMb = mi.availMem / (1L shl 20)
        // Only skip when really short: the weights are memory-mapped, so "available" (which counts reclaimable cache)
        // is the right number, and the margin only has to cover the KV cache (ctx 1536, ~20 MB) and compute buffers.
        if (availMb < needMb) {
            lastFailureAt = SystemClock.elapsedRealtime()
            RouterStatus.set(State.LOW_MEMORY, "$availMb MB free, need $needMb MB")
            FridayLog.w("ROUTER", "router not loaded ($why): $availMb MB free, need $needMb MB" +
                (if (mi.lowMemory) " (system low-memory)" else "") + "; will retry in ${RETRY_MS / 60_000} min, using 1.5B path")
            return
        }
        RouterStatus.set(State.LOADING)
        val e = LlamaEngine(ModelStore.file(ctx, m), nCtx = PARSER_CTX)
        val t0 = SystemClock.elapsedRealtime()
        try {
            // Loads the weights and prefills the constant system prompt into the KV cache, so commands only prefill their own words.
            e.warmUp(IntentParser.prompt("hello"))
            check(e.isLoaded) { "llama.cpp could not load ${m.fileName}" }
            engine = e
            val ms = SystemClock.elapsedRealtime() - t0
            RouterStatus.set(State.LOADED, "$ms ms")
            FridayLog.i("ROUTER", "router loaded ($why) model=qwen_0.5b in $ms ms, threads ${LlamaEngine.defaultThreads()}, " +
                "$availMb MB free before")
        } catch (t: Throwable) {
            runCatching { e.unload() }
            if (t is CancellationException) { RouterStatus.set(State.NOT_RUNNING); throw t }
            fail(t.message ?: t.javaClass.simpleName)
        }
    }

    private fun fail(reason: String) {
        lastFailureAt = SystemClock.elapsedRealtime()
        RouterStatus.set(State.FAILED, reason.take(120))
        FridayLog.e("ROUTER", "router load failed: $reason; using 1.5B path, will retry in ${RETRY_MS / 60_000} min")
    }

    fun unload() { engine?.unload(); engine = null }

    companion object {
        const val RETRY_MS = 3 * 60_000L
        /** 0.6.1: 1024 -> 1536 for the longer prompt (say rules + 8 examples) and the `say` in the reply. */
        const val PARSER_CTX = 1536
    }
}
