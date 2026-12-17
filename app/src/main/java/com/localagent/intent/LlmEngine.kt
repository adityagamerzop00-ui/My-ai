package com.localagent.intent

/**
 * The on-device model behind the control plane. Implement with llama.cpp (JNI, GGUF Q4_K_M):
 * it is the runtime with GBNF grammar support, which this module relies on.
 * Suggested models: Qwen2.5-1.5B-Instruct Q4_K_M (~1.0 GB, 4 GB phones) or Qwen2.5-3B Q4_K_M (~1.9 GB, 6 GB phones).
 */
interface LlmEngine {
    val isLoaded: Boolean
    suspend fun load()
    /** Greedy decode constrained by [grammar]. Must honour coroutine cancellation (barge-in). */
    suspend fun complete(prompt: String, grammar: String, maxTokens: Int = 96): String
    /** Free weights when idle so the OS doesn't kill the service on 4 GB devices. */
    fun unload()
}
