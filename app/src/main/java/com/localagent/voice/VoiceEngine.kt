package com.localagent.voice

import kotlinx.coroutines.flow.StateFlow

/** A speech front end: hears the user, hands commands to the intent sink, speaks the reply. */
interface VoiceEngine {
    enum class State { IDLE, LISTENING, THINKING, SPEAKING }

    /** Live levels for the UI (orb ripples, settings meter). */
    data class Meter(val levelDb: Float, val noiseDb: Float, val threshold: Float, val calibrated: Boolean)

    val state: StateFlow<State>
    val partial: StateFlow<String>
    val meter: StateFlow<Meter>

    fun start()
    fun stop()
    /** Re-measure the room's noise, where the engine has its own noise model. */
    fun recalibrate()
}
