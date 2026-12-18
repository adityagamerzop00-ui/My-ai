package com.localagent.security

import kotlin.math.*

/**
 * Lightweight on-device speaker verification. NOT a neural speaker model: the voiceprint is the mean and
 * standard deviation of 19 MFCCs (c1..c19) and their deltas over voiced frames (76 numbers), compared by
 * cosine similarity against the enrolled centroid. It separates most different speakers, but a determined
 * mimic or a close relative can pass; treat it as a second factor, never as the only one.
 *
 * Runs in ~10-30 ms for 3 s of audio on a mid-range phone (pure Kotlin FFT).
 */
object SpeakerVerifier {
    const val SR = 16_000
    private const val FRAME = 400          // 25 ms
    private const val HOP = 160            // 10 ms
    private const val NFFT = 512
    private const val MELS = 40
    private const val CEPS = 19

    data class Voiceprint(val centroid: FloatArray, val threshold: Float, val samples: Int)
    data class Score(val similarity: Float, val accepted: Boolean, val replaySuspected: Boolean, val reason: String, val ms: Long)

    // ---------- features ----------

    private val window = FloatArray(FRAME) { (0.54 - 0.46 * cos(2 * PI * it / (FRAME - 1))).toFloat() }
    private val melBank: Array<FloatArray> by lazy { melFilterbank() }
    private val dct: Array<FloatArray> by lazy { Array(CEPS) { k -> FloatArray(MELS) { m -> cos(PI * (k + 1) * (m + 0.5) / MELS).toFloat() } } }

    private fun hzToMel(h: Double) = 2595 * log10(1 + h / 700)
    private fun melToHz(m: Double) = 700 * (10.0.pow(m / 2595) - 1)

    private fun melFilterbank(): Array<FloatArray> {
        val lo = hzToMel(60.0); val hi = hzToMel(7600.0)
        val pts = DoubleArray(MELS + 2) { melToHz(lo + (hi - lo) * it / (MELS + 1)) }
        val bins = pts.map { floor((NFFT + 1) * it / SR).toInt() }
        return Array(MELS) { m ->
            FloatArray(NFFT / 2 + 1) { k ->
                val l = bins[m]; val c = bins[m + 1]; val r = bins[m + 2]
                when { k in l until c && c > l -> (k - l).toFloat() / (c - l); k in c..r && r > c -> (r - k).toFloat() / (r - c); else -> 0f }
            }
        }
    }

    /** Log-mel energies per frame, plus per-frame log energy. */
    fun logMel(pcm: FloatArray): Pair<List<FloatArray>, FloatArray> {
        val n = if (pcm.size < FRAME) 0 else 1 + (pcm.size - FRAME) / HOP
        val re = DoubleArray(NFFT); val im = DoubleArray(NFFT)
        val frames = ArrayList<FloatArray>(n); val energy = FloatArray(n)
        for (f in 0 until n) {
            java.util.Arrays.fill(re, 0.0); java.util.Arrays.fill(im, 0.0)
            var e = 0.0
            for (i in 0 until FRAME) {
                // pre-emphasis 0.97
                val x = pcm[f * HOP + i] - 0.97f * (if (f * HOP + i > 0) pcm[f * HOP + i - 1] else 0f)
                re[i] = (x * window[i]).toDouble(); e += x * x
            }
            energy[f] = (10 * log10(e / FRAME + 1e-10)).toFloat()
            fft(re, im)
            val power = FloatArray(NFFT / 2 + 1) { k -> ((re[k] * re[k] + im[k] * im[k]) / NFFT).toFloat() }
            frames += FloatArray(MELS) { m -> var s = 0f; val w = melBank[m]; for (k in w.indices) s += w[k] * power[k]; ln(s + 1e-10f) }
        }
        return frames to energy
    }

    /** Embedding: mean+std of MFCC c1..c19 and their deltas over voiced frames, L2-normalised. */
    fun embed(pcm: FloatArray): FloatArray? {
        val (mels, energy) = logMel(pcm)
        if (mels.size < 30) return null
        // Voiced frames: within 30 dB of the loudest 5% of frames.
        val sorted = energy.sorted(); val loud = sorted[(sorted.size * 0.95).toInt().coerceAtMost(sorted.size - 1)]
        val voiced = mels.indices.filter { energy[it] > loud - 30f && energy[it] > -60f }
        if (voiced.size < 20) return null
        val mfcc = voiced.map { i -> FloatArray(CEPS) { k -> var s = 0f; for (m in 0 until MELS) s += dct[k][m] * mels[i][m]; s } }
        val delta = mfcc.indices.map { t -> FloatArray(CEPS) { k -> (mfcc[min(t + 1, mfcc.size - 1)][k] - mfcc[max(t - 1, 0)][k]) / 2f } }
        fun stats(rows: List<FloatArray>): Pair<FloatArray, FloatArray> {
            val mean = FloatArray(CEPS); rows.forEach { r -> for (k in 0 until CEPS) mean[k] += r[k] / rows.size }
            val sd = FloatArray(CEPS); rows.forEach { r -> for (k in 0 until CEPS) sd[k] += (r[k] - mean[k]).pow(2) / rows.size }
            return mean to FloatArray(CEPS) { sqrt(sd[it]) }
        }
        val (m1, s1) = stats(mfcc); val (m2, s2) = stats(delta)
        return normalize(m1 + s1 + m2 + s2)
    }

    // ---------- enrollment and scoring ----------

    /** 3-5 enrollment utterances -> centroid and a per-user threshold from their own spread. */
    fun enroll(embeddings: List<FloatArray>): Voiceprint {
        require(embeddings.size >= 3) { "need at least 3 utterances" }
        val dim = embeddings[0].size
        val centroid = normalize(FloatArray(dim) { d -> embeddings.sumOf { it[d].toDouble() }.toFloat() / embeddings.size })
        val selfSims = embeddings.map { cosine(it, centroid) }
        // Accept anything as close as the user's own worst enrollment take, minus a small margin.
        val thr = (selfSims.min() - 0.04f).coerceIn(MIN_THRESHOLD, MAX_THRESHOLD)
        return Voiceprint(centroid, thr, embeddings.size)
    }

    fun score(vp: Voiceprint, pcm: FloatArray, recent: List<FloatArray> = emptyList(), clock: () -> Long = System::currentTimeMillis): Score {
        val t0 = clock()
        val e = embed(pcm) ?: return Score(0f, false, false, "too little speech", clock() - t0)
        val sim = cosine(e, vp.centroid)
        val replay = ReplayCheck.suspect(pcm, e, recent)
        val ok = sim >= vp.threshold && replay == null
        return Score(sim, ok, replay != null, replay ?: if (ok) "match" else "voice doesn't match", clock() - t0)
    }

    const val MIN_THRESHOLD = 0.80f
    const val MAX_THRESHOLD = 0.97f

    fun cosine(a: FloatArray, b: FloatArray): Float {
        var d = 0.0; var na = 0.0; var nb = 0.0
        for (i in a.indices) { d += a[i] * b[i]; na += a[i] * a[i]; nb += b[i] * b[i] }
        return if (na == 0.0 || nb == 0.0) 0f else (d / sqrt(na * nb)).toFloat()
    }

    fun normalize(v: FloatArray): FloatArray { val n = sqrt(v.sumOf { (it * it).toDouble() }).toFloat(); return if (n == 0f) v else FloatArray(v.size) { v[it] / n } }

    /** In-place iterative radix-2 FFT. */
    fun fft(re: DoubleArray, im: DoubleArray) {
        val n = re.size
        var j = 0
        for (i in 1 until n) {
            var bit = n shr 1
            while (j and bit != 0) { j = j xor bit; bit = bit shr 1 }
            j = j xor bit
            if (i < j) { var t = re[i]; re[i] = re[j]; re[j] = t; t = im[i]; im[i] = im[j]; im[j] = t }
        }
        var len = 2
        while (len <= n) {
            val ang = -2 * PI / len; val wr = cos(ang); val wi = sin(ang)
            var i = 0
            while (i < n) {
                var cr = 1.0; var ci = 0.0
                for (k in 0 until len / 2) {
                    val ur = re[i + k]; val ui = im[i + k]
                    val vr = re[i + k + len / 2] * cr - im[i + k + len / 2] * ci
                    val vi = re[i + k + len / 2] * ci + im[i + k + len / 2] * cr
                    re[i + k] = ur + vr; im[i + k] = ui + vi
                    re[i + k + len / 2] = ur - vr; im[i + k + len / 2] = ui - vi
                    val nr = cr * wr - ci * wi; ci = cr * wi + ci * wr; cr = nr
                }
                i += len
            }
            len = len shl 1
        }
    }
}

/**
 * Simple anti-replay heuristics (not a trained anti-spoofing model):
 *  1. The exact same recording played again: near-identical embedding to a recent attempt (cosine > 0.995).
 *  2. Loudspeaker playback: flat dynamics (voiced-frame energy range under 12 dB) together with very little
 *     spectral variation between frames; phone speakers also squash the low band.
 * The random challenge phrase (see [ConfirmationGate.Challenge]) is the main liveness defence.
 */
object ReplayCheck {
    fun suspect(pcm: FloatArray, embedding: FloatArray, recent: List<FloatArray>): String? {
        if (recent.any { SpeakerVerifier.cosine(it, embedding) > 0.995f }) return "same recording as an earlier attempt"
        val (mels, energy) = SpeakerVerifier.logMel(pcm)
        if (mels.size < 30) return null
        val sorted = energy.sorted()
        val range = sorted[(sorted.size * 0.95).toInt().coerceAtMost(sorted.size - 1)] - sorted[(sorted.size * 0.10).toInt()]
        var flux = 0f
        for (t in 1 until mels.size) { var s = 0f; for (m in mels[t].indices) s += abs(mels[t][m] - mels[t - 1][m]); flux += s / mels[t].size }
        flux /= (mels.size - 1)
        return if (range < 12f && flux < 0.35f) "sounds like a recording (flat dynamics)" else null
    }
}
