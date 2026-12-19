package com.localagent.voice

/** User-tunable voice settings. Persisted by [com.localagent.settings.SettingsStore]; read live by the voice loop. */
data class VoiceSettings(
    val sensitivity: Int = 50,              // 0 strict .. 100 very sensitive
    val adaptiveNoise: Boolean = true,      // follow the room's noise level
    val silenceTimeoutMs: Int = 600,        // pause that ends a command, 300..1500
    val wakeWordEnabled: Boolean = true,
    val wakeWord: String = "friday",        // primary wake word (shown in the UI)
    val wakeWords: List<String> = listOf("friday"),   // every word that wakes Friday (presets + custom)
    val followUpSec: Int = 8,               // after a reply, listen this long without the wake word (0 = off)
    val ttsSpeed: Float = 1.0f,             // 0.7..1.5
    val palette: String = "celestial",      // celestial | ember | mint
    val haptics: Boolean = true
) {
    companion object {
        const val SILENCE_MIN = 300; const val SILENCE_MAX = 1500
        const val FOLLOW_UP_MAX = 15
        const val SPEED_MIN = 0.7f; const val SPEED_MAX = 1.5f
        val PALETTES = listOf("celestial", "ember", "mint")
    }

    /** The words the voice loop listens for: the list plus the primary word. */
    val activeWakeWords: List<String> get() = (wakeWords + wakeWord).distinct()

    /** Clamp everything into range, so a bad stored value can never break listening. */
    fun sanitized() = copy(
        sensitivity = sensitivity.coerceIn(0, 100),
        silenceTimeoutMs = silenceTimeoutMs.coerceIn(SILENCE_MIN, SILENCE_MAX),
        wakeWord = if (WakeWord.isValid(wakeWord)) WakeWord.normalize(wakeWord) else "friday",
        wakeWords = wakeWords.filter { WakeWord.isValid(it) }.map { WakeWord.normalize(it) }.distinct().take(8)
            .ifEmpty { listOf(if (WakeWord.isValid(wakeWord)) WakeWord.normalize(wakeWord) else "friday") },
        followUpSec = followUpSec.coerceIn(0, FOLLOW_UP_MAX),
        ttsSpeed = ttsSpeed.coerceIn(SPEED_MIN, SPEED_MAX),
        palette = if (palette in PALETTES) palette else "celestial")
}
