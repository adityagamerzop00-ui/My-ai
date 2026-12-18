package com.localagent.voice

import java.io.InputStream

/**
 * SentencePiece segmentation for the sherpa-onnx keyword spotter, so any custom wake word can be turned into the
 * token sequence the KWS model expects on the device, without the Python tooling.
 *
 * Segmentation is Viterbi over the model's piece scores: each word (prefixed with "▁") is split into the sequence
 * of vocabulary pieces whose summed log-score is highest. Pairwise greedy merging cannot reach pieces such as
 * "DAY" when no intermediate pair ("DA"/"AY") is in the vocabulary, which gave "▁F RI D A Y" for "FRIDAY";
 * Viterbi gives "▁F RI DAY", the same as sentencepiece itself on the gigaspeech 3.3M KWS model.
 * Characters no piece covers become "<unk>".
 */
class SentencePieceBpe(pieces: List<Pair<String, Float>>) {
    private val score = HashMap<String, Float>(pieces.size * 2).apply {
        pieces.forEach { (p, s) -> if (p.isNotEmpty() && !(p.startsWith("<") && p.endsWith(">"))) put(p, s) }
    }
    private val maxLen = score.keys.maxOfOrNull { it.length } ?: 1

    val size: Int get() = score.size

    fun encode(text: String): List<String> =
        text.trim().uppercase().split(Regex("\\s+")).filter { it.isNotEmpty() }.flatMap { encodeWord("\u2581$it") }

    /** Best-scoring segmentation of one word (already prefixed with "▁"). */
    fun encodeWord(w: String): List<String> {
        val n = w.length
        val best = DoubleArray(n + 1) { Double.NEGATIVE_INFINITY }
        val from = IntArray(n + 1) { -1 }
        best[0] = 0.0
        for (i in 1..n) {
            for (j in maxOf(0, i - maxLen) until i) {
                if (best[j] == Double.NEGATIVE_INFINITY) continue
                val s = score[w.substring(j, i)] ?: continue
                val cand = best[j] + s
                if (cand > best[i]) { best[i] = cand; from[i] = j }
            }
            // No piece ends here: allow a single unknown character with a heavy penalty so the rest still segments.
            if (from[i] < 0 && best[i - 1] != Double.NEGATIVE_INFINITY) { best[i] = best[i - 1] + UNK_PENALTY; from[i] = i - 1 }
        }
        val out = ArrayList<String>()
        var i = n
        while (i > 0) { val j = from[i]; val p = w.substring(j, i); out += if (p in score) p else "<unk>"; i = j }
        return out.asReversed()
    }

    fun knows(tokens: List<String>) = tokens.none { it == "<unk>" }

    /**
     * One line of a sherpa-onnx keywords file: tokens, then "@LABEL", an optional ":boost" and "#threshold".
     * e.g. "▁F RI DAY @FRIDAY :2.0 #0.25".
     */
    fun keywordLine(phrase: String, boost: Float? = null, threshold: Float? = null): String {
        val tokens = encode(phrase)
        val label = phrase.trim().uppercase().replace(Regex("\\s+"), "_")
        return buildString {
            append(tokens.joinToString(" ")).append(" @").append(label)
            if (boost != null) append(" :").append(boost)
            if (threshold != null) append(" #").append(threshold)
        }
    }

    companion object {
        private const val UNK_PENALTY = -100.0

        /** Parses sentencepiece's bpe.model (a ModelProto): field 1 = repeated SentencePiece {1: piece, 2: score}. */
        fun fromModel(input: InputStream): SentencePieceBpe {
            val bytes = input.readBytes()
            val out = ArrayList<Pair<String, Float>>()
            var i = 0
            fun varint(): Long { var r = 0L; var sh = 0; while (true) { val b = bytes[i++].toInt() and 0xff; r = r or ((b and 0x7f).toLong() shl sh); if (b < 0x80) return r; sh += 7 } }
            while (i < bytes.size) {
                val key = varint(); val field = (key shr 3).toInt(); val wire = (key and 7).toInt()
                when (wire) {
                    0 -> varint()
                    1 -> i += 8
                    5 -> i += 4
                    2 -> {
                        val len = varint().toInt(); val end = i + len
                        if (field == 1) {
                            var piece = ""; var sc = 0f
                            while (i < end) {
                                val k = varint(); val f = (k shr 3).toInt(); val w = (k and 7).toInt()
                                when {
                                    f == 1 && w == 2 -> { val l = varint().toInt(); piece = String(bytes, i, l, Charsets.UTF_8); i += l }
                                    f == 2 && w == 5 -> { sc = java.lang.Float.intBitsToFloat((bytes[i].toInt() and 0xff) or ((bytes[i + 1].toInt() and 0xff) shl 8) or
                                            ((bytes[i + 2].toInt() and 0xff) shl 16) or ((bytes[i + 3].toInt() and 0xff) shl 24)); i += 4 }
                                    w == 0 -> varint()
                                    w == 2 -> { val l = varint().toInt(); i += l }
                                    w == 5 -> i += 4
                                    w == 1 -> i += 8
                                    else -> error("bad wire type $w")
                                }
                            }
                            out += piece to sc
                        }
                        i = end
                    }
                    else -> error("bad wire type $wire")
                }
            }
            return SentencePieceBpe(out)
        }

        /** Tab-separated piece/score lines (test fixture format). */
        fun fromTsv(lines: Sequence<String>) = SentencePieceBpe(lines.filter { it.isNotBlank() }.map { it.split('\t') }.map { it[0] to it[1].toFloat() }.toList())
    }
}
