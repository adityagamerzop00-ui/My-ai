package com.localagent.settings

import android.content.Context
import android.content.SharedPreferences
import com.localagent.voice.VoiceSettings
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * Persists [VoiceSettings] in SharedPreferences (survives restarts, synchronous reads for the audio thread)
 * and publishes every change as a StateFlow, so the running assistant picks it up without a restart.
 * One instance per process; the activity and the service share it.
 */
class SettingsStore private constructor(ctx: Context) {
    private val prefs: SharedPreferences = ctx.applicationContext.getSharedPreferences("friday_settings", Context.MODE_PRIVATE)
    private val _flow = MutableStateFlow(read())
    val flow: StateFlow<VoiceSettings> = _flow
    /** Current settings; cheap enough to call on every audio frame. */
    val current: VoiceSettings get() = _flow.value

    // Kept as a field: SharedPreferences holds listeners weakly.
    private val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ -> _flow.value = read() }
    init { prefs.registerOnSharedPreferenceChangeListener(listener) }

    fun update(change: (VoiceSettings) -> VoiceSettings) {
        val s = change(current).sanitized()
        prefs.edit()
            .putInt(K_SENS, s.sensitivity)
            .putBoolean(K_ADAPT, s.adaptiveNoise)
            .putInt(K_SILENCE, s.silenceTimeoutMs)
            .putBoolean(K_WAKE_ON, s.wakeWordEnabled)
            .putString(K_WAKE, s.wakeWord)
            .putString(K_WAKE_LIST, s.wakeWords.joinToString("|"))
            .putInt(K_FOLLOW, s.followUpSec)
            .putFloat(K_SPEED, s.ttsSpeed)
            .putString(K_PALETTE, s.palette)
            .putBoolean(K_HAPTICS, s.haptics)
            .apply()
        _flow.value = s
    }

    private fun read(): VoiceSettings {
        val d = VoiceSettings()
        return VoiceSettings(
            sensitivity = prefs.getInt(K_SENS, d.sensitivity),
            adaptiveNoise = prefs.getBoolean(K_ADAPT, d.adaptiveNoise),
            silenceTimeoutMs = prefs.getInt(K_SILENCE, d.silenceTimeoutMs),
            wakeWordEnabled = prefs.getBoolean(K_WAKE_ON, d.wakeWordEnabled),
            wakeWord = prefs.getString(K_WAKE, d.wakeWord) ?: d.wakeWord,
            wakeWords = prefs.getString(K_WAKE_LIST, null)?.split('|')?.filter { it.isNotBlank() }
                ?: listOf(prefs.getString(K_WAKE, d.wakeWord) ?: d.wakeWord),
            followUpSec = prefs.getInt(K_FOLLOW, d.followUpSec),
            ttsSpeed = prefs.getFloat(K_SPEED, d.ttsSpeed),
            palette = prefs.getString(K_PALETTE, d.palette) ?: d.palette,
            haptics = prefs.getBoolean(K_HAPTICS, d.haptics)
        ).sanitized()
    }

    companion object {
        private const val K_SENS = "sensitivity"; private const val K_ADAPT = "adaptive_noise"
        private const val K_SILENCE = "silence_timeout_ms"; private const val K_WAKE_ON = "wake_word_enabled"
        private const val K_WAKE = "wake_word"; private const val K_FOLLOW = "follow_up_sec"
        private const val K_SPEED = "tts_speed"; private const val K_PALETTE = "palette"; private const val K_HAPTICS = "haptics"
        private const val K_WAKE_LIST = "wake_words"

        @Volatile private var instance: SettingsStore? = null
        fun get(ctx: Context): SettingsStore = instance ?: synchronized(this) { instance ?: SettingsStore(ctx).also { instance = it } }
    }
}
