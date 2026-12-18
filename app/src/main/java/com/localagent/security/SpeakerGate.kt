package com.localagent.security

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import com.localagent.log.FridayLog
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Stores the voiceprint in the vault and scores confirmation audio against it. */
class SpeakerGate(ctx: Context) {
    private val vault = SecretVault.get(ctx)
    private val settings = SecuritySettings.get(ctx)
    private val recent = ArrayDeque<FloatArray>()            // embeddings of recent attempts, for replay detection

    fun enrolled(): Boolean = load() != null
    fun required(): Boolean = settings.voiceMatchRequired && enrolled()

    fun save(vp: SpeakerVerifier.Voiceprint) {
        val bb = ByteBuffer.allocate(8 + vp.centroid.size * 4).order(ByteOrder.LITTLE_ENDIAN)
        bb.putFloat(vp.threshold); bb.putInt(vp.samples); vp.centroid.forEach { bb.putFloat(it) }
        vault.putBytes(KEY, bb.array())
        FridayLog.i("SEC", "voiceprint enrolled (${vp.samples} takes, threshold ${"%.3f".format(vp.threshold)})")
    }

    fun delete() { vault.remove(KEY); FridayLog.i("SEC", "voiceprint deleted") }

    fun load(): SpeakerVerifier.Voiceprint? {
        val b = vault.getBytes(KEY) ?: return null
        val bb = ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN)
        val thr = bb.float; val n = bb.int
        return SpeakerVerifier.Voiceprint(FloatArray(bb.remaining() / 4) { bb.float }, thr, n)
    }

    fun verify(pcm: FloatArray): SpeakerVerifier.Score {
        val vp = load() ?: return SpeakerVerifier.Score(0f, false, false, "no voiceprint", 0)
        val s = SpeakerVerifier.score(vp, pcm, recent.toList())
        SpeakerVerifier.embed(pcm)?.let { recent.addLast(it); while (recent.size > 8) recent.removeFirst() }
        FridayLog.i("SEC", "voice check sim=${"%.3f".format(s.similarity)} thr=${"%.3f".format(vp.threshold)} ok=${s.accepted} replay=${s.replaySuspected} (${s.reason}) in ${s.ms} ms")
        return s
    }

    private companion object { const val KEY = "voiceprint.v1" }
}

/** Short blocking mic capture for enrollment (the voice loop must be paused while this runs). */
object VoiceCapture {
    @SuppressLint("MissingPermission")
    fun record(ms: Int, sampleRate: Int = SpeakerVerifier.SR): FloatArray {
        val min = AudioRecord.getMinBufferSize(sampleRate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val r = AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, sampleRate, AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT, maxOf(min, sampleRate))
        val total = sampleRate * ms / 1000
        val buf = ShortArray(total)
        try {
            r.startRecording()
            var n = 0
            while (n < total) { val k = r.read(buf, n, minOf(1600, total - n)); if (k <= 0) break; n += k }
        } finally { runCatching { r.stop() }; r.release() }
        return FloatArray(total) { buf[it] / 32768f }
    }
}
