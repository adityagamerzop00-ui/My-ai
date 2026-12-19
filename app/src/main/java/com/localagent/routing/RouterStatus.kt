package com.localagent.routing

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * 0.6.0: what the Qwen 0.5B router is doing, shared from the service to Settings and the home screen (same process).
 * [describe] is pure so it is unit-tested.
 */
object RouterStatus {
    enum class State { NOT_RUNNING, OFF, NOT_DOWNLOADED, CPU_UNSUPPORTED, CHECKING, LOADING, LOADED, LOW_MEMORY, FAILED }

    data class Info(val state: State, val detail: String = "", val atMs: Long = 0L)

    private val _info = MutableStateFlow(Info(State.NOT_RUNNING))
    val info: StateFlow<Info> get() = _info

    /** Set by the service; asks it to try loading the router now (after a download, or when the toggle is turned on). */
    @Volatile var requestReload: (() -> Unit)? = null

    fun set(state: State, detail: String = "") { _info.value = Info(state, detail, System.currentTimeMillis()) }
    fun reset() { requestReload = null; _info.value = Info(State.NOT_RUNNING) }

    /** Short line for the UI, e.g. "Loaded (812 ms)" or "Not enough memory: 600 MB free, need 620 MB". */
    fun describe(i: Info): String {
        val d = i.detail.trim()
        fun with(base: String) = if (d.isEmpty()) base else "$base: $d"
        return when (i.state) {
            State.NOT_RUNNING -> "Not running (wake Friday to load it)"
            State.OFF -> "Off in Settings"
            State.NOT_DOWNLOADED -> "Not downloaded (Setup › Get router)"
            State.CPU_UNSUPPORTED -> "Not supported on this CPU"
            State.CHECKING -> "Checking the model file…"
            State.LOADING -> "Loading…"
            State.LOADED -> if (d.isEmpty()) "Loaded" else "Loaded ($d)"
            State.LOW_MEMORY -> with("Not enough memory")
            State.FAILED -> with("Failed")
        }
    }

    /** The ROUTER log reason when a command arrives and the router can't run. */
    fun fallbackReason(i: Info): String = when (i.state) {
        State.NOT_DOWNLOADED -> "parser_not_downloaded"
        State.LOW_MEMORY -> "parser_low_memory"
        State.FAILED -> "parser_failed"
        State.LOADING, State.CHECKING -> "parser_loading"
        State.CPU_UNSUPPORTED -> "parser_cpu_unsupported"
        State.OFF -> "toggle_off"
        else -> "parser_not_loaded"
    }

    /** Free RAM needed before loading a model of [modelBytes]: the weights plus a small margin (KV cache, buffers). */
    fun neededMb(modelBytes: Long, marginMb: Long = 150): Long = modelBytes / (1L shl 20) + marginMb
}
