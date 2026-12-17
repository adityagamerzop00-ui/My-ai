package com.localagent.app

import com.localagent.voice.VoiceLoop
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** What the assistant is doing right now, shared from the service to the screens (same process). */
object VoiceStatus {
    enum class Mode { OFF, STARTING, IDLE, LISTENING, THINKING, SPEAKING, ERROR }

    val mode = MutableStateFlow(Mode.OFF)
    val partial = MutableStateFlow("")
    val message = MutableStateFlow("")                 // status line, e.g. errors or "simple commands only"
    val meter = MutableStateFlow(VoiceLoop.Meter(-90f, -60f, 0.5f, false))
    /** The running loop, so Settings can ask it to re-measure the room. */
    @Volatile var loop: VoiceLoop? = null

    val modeFlow: StateFlow<Mode> get() = mode

    fun from(state: VoiceLoop.State) = when (state) {
        VoiceLoop.State.IDLE -> Mode.IDLE
        VoiceLoop.State.LISTENING -> Mode.LISTENING
        VoiceLoop.State.THINKING -> Mode.THINKING
        VoiceLoop.State.SPEAKING -> Mode.SPEAKING
    }

    fun reset() { mode.value = Mode.OFF; partial.value = ""; message.value = ""; loop = null }
}
