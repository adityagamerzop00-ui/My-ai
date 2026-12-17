package com.localagent.voice

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.NoiseSuppressor

/** 16 kHz mono mic capture in 512-sample frames (32 ms), the frame size Silero VAD v5 expects. */
class AudioIn(private val onFrame: (FloatArray) -> Unit) {
    companion object { const val SR = 16_000; const val FRAME = 512 }
    private var rec: AudioRecord? = null
    @Volatile private var running = false
    private var thread: Thread? = null

    @SuppressLint("MissingPermission")   // RECORD_AUDIO is checked by VoiceService before start()
    fun start() {
        if (running) return
        val min = AudioRecord.getMinBufferSize(SR, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        // VOICE_COMMUNICATION enables the platform echo path, which barge-in needs (mic must not hear our own TTS).
        val r = AudioRecord(MediaRecorder.AudioSource.VOICE_COMMUNICATION, SR,
            AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, maxOf(min, FRAME * 8))
        if (AcousticEchoCanceler.isAvailable()) AcousticEchoCanceler.create(r.audioSessionId)?.enabled = true
        if (NoiseSuppressor.isAvailable()) NoiseSuppressor.create(r.audioSessionId)?.enabled = true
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
