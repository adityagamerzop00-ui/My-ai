package com.localagent.exec

import com.localagent.intent.Expectation
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull

/** Waits until the screen matches a step's Expectation, re-reading only when the screen changes. */
class Verifier(private val reader: ScreenReader) {
    data class Result(val ok: Boolean, val screen: Screen?)

    suspend fun await(exp: Expectation?): Result {
        if (exp == null) return Result(true, null)                // fire-and-forget step (e.g. alarm with skip_ui)
        var last: Screen? = null
        val matched = withTimeoutOrNull(exp.timeoutMs) {
            while (true) {
                val s = reader.read().also { last = it }
                if (s != null && matches(s, exp)) break
                AgentAccessibilityService.ticks.first()             // suspend until something changes
            }
        } != null
        return Result(matched, last ?: reader.read())
    }

    fun matches(s: Screen, e: Expectation): Boolean =
        (e.packageName == null || s.packageName == e.packageName) && (e.textVisible == null || s.has(e.textVisible))
}
