package com.localagent.app

import com.localagent.voice.VoiceEngine
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** What the assistant is doing right now, shared from the service to the screens (same process). */
object VoiceStatus {
    enum class Mode { OFF, STARTING, IDLE, LISTENING, THINKING, SPEAKING, ERROR }

    val mode = MutableStateFlow(Mode.OFF)
    val partial = MutableStateFlow("")
    val message = MutableStateFlow("")                 // status line, e.g. errors or "simple commands only"
    val meter = MutableStateFlow(VoiceEngine.Meter(-90f, -60f, 0.5f, false))
    /** The running loop, so Settings can ask it to re-measure the room. */
    @Volatile var loop: VoiceEngine? = null
    /** The service's TTS, so Settings can run "Test voice" through the same route replies use. */
    @Volatile var tts: com.localagent.voice.PiperTts? = null

    val modeFlow: StateFlow<Mode> get() = mode

    fun from(state: VoiceEngine.State) = when (state) {
        VoiceEngine.State.IDLE -> Mode.IDLE
        VoiceEngine.State.LISTENING -> Mode.LISTENING
        VoiceEngine.State.THINKING -> Mode.THINKING
        VoiceEngine.State.SPEAKING -> Mode.SPEAKING
    }

    fun reset() { mode.value = Mode.OFF; partial.value = ""; message.value = ""; loop = null; tts = null }
}
