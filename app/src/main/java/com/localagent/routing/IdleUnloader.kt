package com.localagent.routing

import com.localagent.intent.LlmEngine

/**
 * 0.6.1: frees the Qwen 1.5B after [idleMs] (5 min) without use, so the phone gets ~1 GB back; the 0.5B head stays.
 * The next 1.5B job loads it again (a few seconds). Pure decision logic; AgentService runs the timer.
 */
class IdleUnloader(val idleMs: Long = DEFAULT_IDLE_MS, private val clock: () -> Long = System::currentTimeMillis) {
    @Volatile var lastUseAt: Long = clock()
        private set
    @Volatile var inUse = 0
        private set

    fun touch() { lastUseAt = clock() }

    /** True when the model is loaded, nothing is using it and it has been idle for [idleMs]. */
    fun shouldUnload(loaded: Boolean, busy: Boolean, now: Long = clock()): Boolean =
        loaded && !busy && inUse == 0 && now - lastUseAt >= idleMs

    /** Wraps an engine so every call counts as use (start and end), and an in-flight call is never unloaded. */
    fun track(inner: LlmEngine): LlmEngine = object : LlmEngine {
        override val isLoaded get() = inner.isLoaded
        override suspend fun load() { touch(); inner.load() }
        override suspend fun complete(prompt: String, grammar: String, maxTokens: Int): String {
            synchronized(this@IdleUnloader) { inUse++ }
            touch()
            try { return inner.complete(prompt, grammar, maxTokens) } finally {
                synchronized(this@IdleUnloader) { inUse-- }
                touch()
            }
        }
        override fun unload() = inner.unload()
    }

    companion object { const val DEFAULT_IDLE_MS = 5 * 60_000L }
}
