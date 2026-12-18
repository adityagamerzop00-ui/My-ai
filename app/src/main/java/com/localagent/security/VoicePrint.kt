package com.localagent.security

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.sqrt

/**
 * Lightweight on-device voiceprint: MFCCs (25 ms frames, 10 ms hop, 26 mel bands, c1..c12) over the voiced
 * frames, summarised as per-coefficient mean and standard deviation (a 24-dim embedding), compared by cosine.
 * This is a convenience check, not a security boundary: it has no liveness detection and a recording or a
 * similar voice can pass it.
 */
object VoicePrint {
    const val SAMPLE_RATE = 16_000
    private const val FRAME = 400          // 25 ms
    private const val HOP = 160            // 10 ms
    private const val NFFT = 512
    private const val MELS = 26
    private const val CEPS = 12            // c1..c12 (c0 = loudness, dropped)
    const val DIM = CEPS * 2

    private val window = DoubleArray(FRAME) { 0.54 - 0.46 * cos(2 * PI * it / (FRAME - 1)) }
    private val melBank: Array<DoubleArray> by lazy { melFilters() }

    /** Embedding for 16 kHz mono PCM in [-1, 1], or null when there is too little voiced audio (< ~0.5 s). */
    fun embed(pcm: FloatArray): FloatArray? {
        if (pcm.size < FRAME) return null
        val frames = ArrayList<DoubleArray>()
        val energies = ArrayList<Double>()
        var prev = 0.0
        val emph = DoubleArray(pcm.size) { i -> val x = pcm[i].toDouble(); val y = x - 0.97 * prev; prev = x; y }
        var start = 0
        while (start + FRAME <= emph.size) {
            val re = DoubleArray(NFFT); val im = DoubleArray(NFFT)
            var e = 0.0
            for (i in 0 until FRAME) { val v = emph[start + i] * window[i]; re[i] = v; e += v * v }
            fft(re, im)
            val power = DoubleArray(NFFT / 2 + 1) { k -> (re[k] * re[k] + im[k] * im[k]) / NFFT }
            frames += mfcc(power); energies += e
            start += HOP
        }
        // Keep voiced frames: within 30 dB of the loudest frame.
        val maxE = energies.maxOrNull() ?: return null
        if (maxE <= 1e-10) return null
        val cut = maxE * 1e-3
        val voiced = frames.indices.filter { energies[it] >= cut }.map { frames[it] }
        if (voiced.size < 50) return null
        val mean = DoubleArray(CEPS); val sq = DoubleArray(CEPS)
        for (f in voiced) for (i in 0 until CEPS) { mean[i] += f[i]; sq[i] += f[i] * f[i] }
        val n = voiced.size.toDouble()
        val out = FloatArray(DIM)
        for (i in 0 until CEPS) {
            val m = mean[i] / n
            out[i] = m.toFloat()
            out[CEPS + i] = sqrt(max(0.0, sq[i] / n - m * m)).toFloat()
        }
        return out
    }

    fun cosine(a: FloatArray, b: FloatArray): Float {
        require(a.size == b.size)
        var dot = 0.0; var na = 0.0; var nb = 0.0
        for (i in a.indices) { dot += a[i] * b[i]; na += a[i] * a[i]; nb += b[i] * b[i] }
        if (na == 0.0 || nb == 0.0) return 0f
        return (dot / (sqrt(na) * sqrt(nb))).toFloat()
    }

    /** Average several enrollment embeddings. */
    fun average(list: List<FloatArray>): FloatArray {
        require(list.isNotEmpty())
        val out = FloatArray(list[0].size)
        for (e in list) for (i in out.indices) out[i] += e[i] / list.size
        return out
    }

    fun encode(v: FloatArray): String = v.joinToString(",")
    fun decode(s: String): FloatArray? = runCatching { s.split(',').map { it.toFloat() }.toFloatArray() }.getOrNull()?.takeIf { it.size == DIM }

    private fun mfcc(power: DoubleArray): DoubleArray {
        val logMel = DoubleArray(MELS) { m ->
            var s = 0.0
            val f = melBank[m]
            for (k in f.indices) s += f[k] * power[k]
            ln(max(s, 1e-10))
        }
        // DCT-II, coefficients 1..CEPS.
        return DoubleArray(CEPS) { c ->
            val k = c + 1
            var s = 0.0
            for (m in 0 until MELS) s += logMel[m] * cos(PI * k * (m + 0.5) / MELS)
            s
        }
    }

    private fun hzToMel(h: Double) = 2595.0 * log10(1 + h / 700.0)
    private fun melToHz(m: Double) = 700.0 * (Math.pow(10.0, m / 2595.0) - 1)

    private fun melFilters(): Array<DoubleArray> {
        val bins = NFFT / 2 + 1
        val lo = hzToMel(20.0); val hi = hzToMel(7600.0)
        val pts = DoubleArray(MELS + 2) { melToHz(lo + (hi - lo) * it / (MELS + 1)) }
        val idx = pts.map { (it / SAMPLE_RATE * NFFT).toInt().coerceIn(0, bins - 1) }
        return Array(MELS) { m ->
            val f = DoubleArray(bins)
            val l = idx[m]; val c = idx[m + 1]; val r = idx[m + 2]
            for (k in l until c) if (c > l) f[k] = (k - l).toDouble() / (c - l)
            for (k in c until r) if (r > c) f[k] = (r - k).toDouble() / (r - c)
            if (c in 0 until bins && f[c] == 0.0) f[c] = 1.0
            f
        }
    }

    /** In-place iterative radix-2 FFT; size must be a power of two. */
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
            val ang = -2 * PI / len
            val wr = cos(ang); val wi = kotlin.math.sin(ang)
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
