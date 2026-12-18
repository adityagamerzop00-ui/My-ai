package com.localagent.security

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import com.localagent.log.FridayLog

/**
 * Enrollment and checking for [VoicePrint]. The voiceprint is kept in the encrypted [SecretVault].
 * Captures with its own AudioRecord, so it must only run while the speech recognizer is not listening.
 */
class SpeakerVerifier(private val ctx: Context) {
    private val vault get() = SecretVault.get(ctx)

    val enrolled: Boolean get() = vault.get(KEY)?.let { VoicePrint.decode(it) } != null

    /** Record [ms] of audio from the mic (blocking; call off the main thread). */
    @SuppressLint("MissingPermission")
    fun record(ms: Int): FloatArray {
        val sr = VoicePrint.SAMPLE_RATE
        val min = AudioRecord.getMinBufferSize(sr, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val rec = AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, sr, AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT, maxOf(min, sr / 5 * 2))
        val total = sr * ms / 1000
        val out = FloatArray(total)
        try {
            if (rec.state != AudioRecord.STATE_INITIALIZED) { FridayLog.e("SEC", "voiceprint: mic not available"); return FloatArray(0) }
            rec.startRecording()
            val buf = ShortArray(sr / 50)
            var n = 0
            while (n < total) {
                val r = rec.read(buf, 0, minOf(buf.size, total - n))
                if (r <= 0) break
                for (i in 0 until r) out[n + i] = buf[i] / 32768f
                n += r
            }
        } finally { runCatching { rec.stop() }; rec.release() }
        return out
    }

    /** Save the average of the given samples' embeddings. Returns how many samples were usable. */
    fun enroll(samples: List<FloatArray>): Int {
        val embs = samples.mapNotNull { VoicePrint.embed(it) }
        if (embs.isEmpty()) return 0
        vault.put(KEY, VoicePrint.encode(VoicePrint.average(embs)))
        FridayLog.i("SEC", "voiceprint enrolled from ${embs.size} sample(s)")
        return embs.size
    }

    fun clear() = vault.remove(KEY)

    /** Cosine score of [pcm] against the enrolled print, or null if not enrolled / not enough speech. */
    fun score(pcm: FloatArray): Float? {
        val ref = vault.get(KEY)?.let { VoicePrint.decode(it) } ?: return null
        val e = VoicePrint.embed(pcm) ?: return null
        return VoicePrint.cosine(ref, e)
    }

    fun verify(pcm: FloatArray, threshold: Float): Boolean {
        val s = score(pcm)
        FridayLog.i("SEC", "voiceprint score=${s?.let { "%.3f".format(it) } ?: "n/a"} threshold=${"%.2f".format(threshold)}")
        return s != null && s >= threshold
    }

    companion object { private const val KEY = "_voiceprint_v1" }
}
