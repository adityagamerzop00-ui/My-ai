package com.localagent.voice

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.AutomaticGainControl
import android.media.audiofx.NoiseSuppressor

/** 16 kHz mono 16-bit PCM mic capture with platform AEC/NS/AGC, in 512-sample frames (32 ms), the frame size Silero VAD expects. */
class AudioIn(private val onFrame: (FloatArray) -> Unit) {
    companion object { const val SR = 16_000; const val FRAME = 512 }
    private var rec: AudioRecord? = null
    @Volatile private var running = false
    private var thread: Thread? = null
    /** Which platform effects (echo cancel, noise suppression, gain control) this phone applied; for the log. */
    var effects = ""; private set

    @SuppressLint("MissingPermission")   // RECORD_AUDIO is checked by VoiceService before start()
    fun start() {
        if (running) return
        val min = AudioRecord.getMinBufferSize(SR, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        // VOICE_COMMUNICATION enables the platform echo path, which barge-in needs (mic must not hear our own TTS).
        val r = AudioRecord(MediaRecorder.AudioSource.VOICE_COMMUNICATION, SR,
            AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, maxOf(min, FRAME * 8))
        if (AcousticEchoCanceler.isAvailable()) AcousticEchoCanceler.create(r.audioSessionId)?.enabled = true
        if (NoiseSuppressor.isAvailable()) NoiseSuppressor.create(r.audioSessionId)?.enabled = true
        if (AutomaticGainControl.isAvailable()) AutomaticGainControl.create(r.audioSessionId)?.enabled = true
        effects = "aec=${AcousticEchoCanceler.isAvailable()} ns=${NoiseSuppressor.isAvailable()} agc=${AutomaticGainControl.isAvailable()}"
        rec = r; running = true; r.startRecording()
        thread = Thread({
            val pcm = ShortArray(FRAME)
            while (running) {
                var n = 0
                while (n < FRAME && running) { val k = r.read(pcm, n, FRAME - n); if (k <= 0) break; n += k }
                if (n == FRAME) onFrame(FloatArray(FRAME) { pcm[it] / 32768f })
            }
        }, "audio-in").apply { priority = Thread.MAX_PRIORITY; start() }
    }

    fun stop() { running = false; thread?.join(200); rec?.run { stop(); release() }; rec = null }
}
