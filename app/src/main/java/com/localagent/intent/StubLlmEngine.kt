package com.localagent.intent

/**
 * Placeholder until the llama.cpp engine is added. Always returns a grammar-valid "reply" call,
 * so everything the RuleRouter handles (open, call, timers, alarms, toggles) already works end to end.
 */
class StubLlmEngine : LlmEngine {
    override val isLoaded = true
    override suspend fun load() {}
    override suspend fun complete(prompt: String, grammar: String, maxTokens: Int): String =
        """{"pick":0,"tool":"reply","args":{"text":"I can only do simple commands until the language model is added."}}"""
    override fun unload() {}
}
