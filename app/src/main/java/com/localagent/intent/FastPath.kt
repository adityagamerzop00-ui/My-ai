package com.localagent.intent

import com.localagent.voice.SpeechLanguage

/** Stage 1 of routing (see com.localagent.routing.FastPathRouter): runs before the LLM. */
interface FastPath {
    suspend fun route(text: String, lang: SpeechLanguage): FastResult?
}

sealed interface FastResult {
    /** A tool call to validate and execute like an LLM result. */
    data class Tool(val tool: String, val args: Map<String, Any?>, val why: String) : FastResult
    /** Fully handled (skill run, memory, teach mode...); [text] is spoken, null = silent. */
    data class Reply(val text: String?) : FastResult
}
