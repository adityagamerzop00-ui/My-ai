package com.localagent.intent

import java.io.File
import java.util.concurrent.Executors
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull

internal object LlamaNative {
    @Volatile private var loaded = false
    fun ensureLoaded() { if (!loaded) synchronized(this) { if (!loaded) { System.loadLibrary("localagent_llm"); loaded = true } } }
    external fun load(path: String, nCtx: Int, nThreads: Int): Long
    external fun complete(handle: Long, prompt: String, grammar: String, maxTokens: Int): String
    external fun cancel(handle: Long)
    external fun free(handle: Long)
}

/**
 * llama.cpp engine (GGUF, CPU). Greedy decoding constrained by the GBNF grammar from [GrammarBuilder].
 * The KV cache keeps the static system prompt between turns, so after [warmUp] only the new
 * user lines are prefilled. Barge-in cancels generation between tokens.
 * 0.6.0: all engines share one CPU lock ([cpu]), so the 0.5B router and the 1.5B never decode at the same time
 * (two contexts on the same big cores made both slow enough to time out).
 */
class LlamaEngine(private val model: File, private val nCtx: Int = 2048, private val threads: Int = defaultThreads()) : LlmEngine {
    private val worker = Executors.newSingleThreadExecutor { r -> Thread(r, "llm").apply { priority = Thread.MAX_PRIORITY } }
    @Volatile private var handle = 0L
    override val isLoaded get() = handle != 0L

    override suspend fun load() {
        if (isLoaded) return
        handle = onWorker { LlamaNative.ensureLoaded(); LlamaNative.load(model.absolutePath, nCtx, threads) }
        check(handle != 0L) { "Couldn't load ${model.name}" }
    }

    override suspend fun complete(prompt: String, grammar: String, maxTokens: Int): String =
        cpu.withLock { load(); generate(prompt, grammar, maxTokens) }

    /**
     * Like [complete], but [timeoutMs] starts only once this engine has the CPU, so time spent waiting for the
     * other model doesn't count. Returns null on timeout. [waitedMs] gets how long it waited for the CPU.
     */
    suspend fun completeWithin(timeoutMs: Long, prompt: String, grammar: String, maxTokens: Int, waitedMs: (Long) -> Unit = {}): String? {
        val t0 = System.currentTimeMillis()
        return cpu.withLock {
            waitedMs(System.currentTimeMillis() - t0)
            load()
            withTimeoutOrNull(timeoutMs) { generate(prompt, grammar, maxTokens) }
        }
    }

    private suspend fun generate(prompt: String, grammar: String, maxTokens: Int): String {
        val h = handle
        return onWorker(onCancel = { LlamaNative.cancel(h) }) { LlamaNative.complete(h, prompt, grammar, maxTokens) }
    }

    /** Prefill the static prompt so the first real command answers fast. */
    suspend fun warmUp(prompt: String) { complete(prompt, "", 0) }

    override fun unload() {
        val h = handle; handle = 0L
        if (h != 0L) { LlamaNative.cancel(h); worker.execute { LlamaNative.free(h) } }
    }

    private suspend fun <T> onWorker(onCancel: () -> Unit = {}, block: () -> T): T =
        suspendCancellableCoroutine { cont ->
            worker.execute {
                try { val r = block(); if (cont.isActive) cont.resume(r) }
                catch (t: Throwable) { if (cont.isActive) cont.resumeWithException(t) }
            }
            cont.invokeOnCancellation { onCancel() }
        }

    companion object {
        /** One model computes at a time (fair, FIFO). */
        val cpu = Mutex()

        /** Use the big cores only: 4 threads on 8-core phones, 2 on 4-core. */
        fun defaultThreads() = (Runtime.getRuntime().availableProcessors() / 2).coerceIn(2, 4)

        /** The native library is built for armv8.2-a+dotprod; older cores (Cortex-A53 only) would crash. */
        fun cpuSupported(): Boolean = runCatching {
            val info = File("/proc/cpuinfo").readText()
            "asimddp" in info
        }.getOrDefault(false)
    }
}
