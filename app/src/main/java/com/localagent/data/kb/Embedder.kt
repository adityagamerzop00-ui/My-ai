package com.localagent.data.kb

import kotlin.math.sqrt

/** Text -> fixed-size, L2-normalised vector. */
interface Embedder {
    val id: String
    val dim: Int
    fun embed(text: String): FloatArray
}

/**
 * Model-free fallback: hashed bag of words + word bigrams + character trigrams into [dim] buckets with signed
 * hashing (FNV-1a), log-scaled and L2-normalised. Catches word overlap and spelling variants, not synonyms.
 * TODO(MiniLM): add an ONNX all-MiniLM-L6-v2 embedder (384-dim, sherpa/onnxruntime) behind this interface;
 * VectorEntity.model records which embedder wrote each row so a switch can re-embed.
 */
class HashingEmbedder(override val dim: Int = 384) : Embedder {
    override val id = "hash-bow-$dim-v1"

    override fun embed(text: String): FloatArray {
        val v = FloatArray(dim)
        val words = tokens(text)
        for (w in words) add(v, "w:$w", 1.0f)
        for (i in 0 until words.size - 1) add(v, "b:${words[i]} ${words[i + 1]}", 0.7f)
        for (w in words) {
            val p = "#$w#"
            if (p.length >= 4) for (i in 0..p.length - 3) add(v, "c:${p.substring(i, i + 3)}", 0.3f)
        }
        for (i in v.indices) v[i] = if (v[i] >= 0) kotlin.math.ln(1f + v[i]) else -kotlin.math.ln(1f - v[i])
        return VectorMath.normalize(v)
    }

    private fun add(v: FloatArray, feature: String, w: Float) {
        val h = fnv1a(feature)
        val idx = ((h ushr 1) % dim.toUInt()).toInt()
        v[idx] += if ((h and 1u) == 0u) w else -w
    }

    companion object {
        private val STOP = setOf("the", "a", "an", "to", "of", "and", "is", "are", "my", "me", "i", "please", "for", "on", "in", "it", "that", "this")
        fun tokens(s: String): List<String> = s.lowercase().split(Regex("[^\\p{L}\\p{M}\\p{N}]+")).filter { it.isNotEmpty() && it !in STOP }

        fun fnv1a(s: String): UInt {
            var h = 2166136261u
            for (b in s.encodeToByteArray()) { h = h xor (b.toUInt() and 0xffu); h *= 16777619u }
            return h
        }
    }
}

object VectorMath {
    fun normalize(v: FloatArray): FloatArray {
        var n = 0.0
        for (x in v) n += x * x
        if (n == 0.0) return v
        val inv = (1.0 / sqrt(n)).toFloat()
        for (i in v.indices) v[i] *= inv
        return v
    }

    fun cosine(a: FloatArray, b: FloatArray): Float {
        var dot = 0.0; var na = 0.0; var nb = 0.0
        for (i in a.indices) { dot += a[i] * b[i]; na += a[i] * a[i]; nb += b[i] * b[i] }
        return if (na == 0.0 || nb == 0.0) 0f else (dot / (sqrt(na) * sqrt(nb))).toFloat()
    }

    /** Symmetric INT8 quantisation: returns (bytes, scale) with value ≈ byte * scale. */
    fun quantize(v: FloatArray): Pair<ByteArray, Float> {
        var max = 0f
        for (x in v) max = maxOf(max, kotlin.math.abs(x))
        if (max == 0f) return ByteArray(v.size) to 1f
        val scale = max / 127f
        return ByteArray(v.size) { i -> Math.round(v[i] / scale).coerceIn(-127, 127).toByte() } to scale
    }

    fun dequantize(b: ByteArray, scale: Float) = FloatArray(b.size) { b[it] * scale }

    /** Cosine between a float query and an INT8 vector (scale cancels out). */
    fun cosineInt8(q: FloatArray, b: ByteArray): Float {
        var dot = 0.0; var nq = 0.0; var nb = 0.0
        for (i in q.indices) { val y = b[i].toDouble(); dot += q[i] * y; nq += q[i] * q[i]; nb += y * y }
        return if (nq == 0.0 || nb == 0.0) 0f else (dot / (sqrt(nq) * sqrt(nb))).toFloat()
    }
}
