package com.localagent.voice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream

/**
 * Fixture: the 500 pieces and scores of the sherpa-onnx KWS gigaspeech 3.3M bpe.model.
 * Expected segmentations were produced by sentencepiece itself on that model.
 */
class SentencePieceBpeTest {
    private val bpe = SentencePieceBpe.fromTsv(
        javaClass.classLoader!!.getResourceAsStream("kws_bpe_pieces.tsv")!!.bufferedReader().lineSequence())

    private fun enc(s: String) = bpe.encode(s).joinToString(" ")

    @Test fun presetsMatchSentencepiece() {
        assertEquals("▁F RI DAY", enc("friday"))
        assertEquals("▁JA R VI S", enc("Jarvis"))
        assertEquals("▁TO M M Y", enc("TOMMY"))
    }

    @Test fun otherWordsMatchSentencepiece() {
        val expected = mapOf(
            "HEY FRIDAY" to "▁HE Y ▁F RI DAY", "ALEXA" to "▁A LE X A", "COMPUTER" to "▁COMP U TER",
            "OK GOOGLE" to "▁O K ▁GO O G LE", "HELLO WORLD" to "▁HE LL O ▁WORLD", "CHRISTMAS" to "▁ CH R IST MA S",
            "SATURDAY" to "▁SA T UR DAY", "TOMORROW" to "▁TO M OR ROW", "ASSISTANT" to "▁AS S IST ANT", "BUDDY" to "▁BU D D Y")
        for ((w, e) in expected) assertEquals(w, e, enc(w))
    }

    @Test fun greedyRegressionDayIsOnePiece() {
        assertFalse(enc("FRIDAY").endsWith("D A Y"))
    }

    @Test fun unknownCharacterBecomesUnkButRestSegments() {
        val t = bpe.encode("FRI\u00C9DAY")
        assertTrue("<unk>" in t)
        assertFalse(bpe.knows(t))
        assertEquals("DAY", t.last())
        assertTrue(bpe.knows(bpe.encode("friday")))
    }

    @Test fun keywordLineFormat() {
        assertEquals("▁F RI DAY @FRIDAY", bpe.keywordLine("friday"))
        assertEquals("▁HE Y ▁JA R VI S @HEY_JARVIS :2.0 #0.25", bpe.keywordLine("hey jarvis", 2.0f, 0.25f))
    }

    @Test fun parsesModelProto() {
        // ModelProto { 1: SentencePiece { 1: piece, 2: score(float) } ... } plus an unrelated field 2.
        fun varint(o: ByteArrayOutputStream, v: Int) { var x = v; while (x >= 0x80) { o.write((x and 0x7f) or 0x80); x = x ushr 7 }; o.write(x) }
        fun piece(p: String, s: Float): ByteArray {
            val o = ByteArrayOutputStream(); val b = p.toByteArray()
            o.write(0x0a); varint(o, b.size); o.write(b)
            o.write(0x15); val bits = java.lang.Float.floatToIntBits(s); for (i in 0 until 4) o.write((bits ushr (8 * i)) and 0xff)
            o.write(0x18); varint(o, 1)   // field 3 (type), varint: skipped
            return o.toByteArray()
        }
        val model = ByteArrayOutputStream()
        for ((p, s) in listOf("<unk>" to 0f, "▁F" to -5f, "RI" to -6f, "DAY" to -7f, "D" to -4f, "A" to -4f, "Y" to -4f)) {
            val b = piece(p, s); model.write(0x0a); varint(model, b.size); model.write(b)
        }
        model.write(0x12); varint(model, 3); model.write(byteArrayOf(1, 2, 3))
        val m = SentencePieceBpe.fromModel(model.toByteArray().inputStream())
        assertEquals(6, m.size)
        assertEquals(listOf("▁F", "RI", "DAY"), m.encode("friday"))
    }
}
