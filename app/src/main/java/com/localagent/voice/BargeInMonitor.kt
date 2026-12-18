package com.localagent.voice

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.NoiseSuppressor
import com.localagent.log.FridayLog
import kotlin.math.log10
import kotlin.math.sqrt

/**
 * Barge-in while Friday speaks: a light energy VAD on our own AudioRecord (the speech recognizer is paused
 * then), with the platform echo canceller and noise suppressor attached when the phone has them.
 * The first [CALIBRATE_MS] set the floor (that includes Friday's own voice leaking into the mic); after that,
 * [SUSTAIN_MS] of audio louder than floor + [MARGIN_DB] fires [onSpeech] once.
 */
class BargeInMonitor(private val onSpeech: () -> Unit) {
    @Volatile private var running = false
    private var thread: Thread? = null

    @SuppressLint("MissingPermission")
    fun start() {
        if (running) return
        running = true
        thread = Thread({ loop() }, "friday-bargein").apply { isDaemon = true; start() }
    }

    fun stop() { running = false; thread?.interrupt(); thread = null }

    @SuppressLint("MissingPermission")
    private fun loop() {
        val sr = 16_000
        val frame = sr / 50                                   // 20 ms
        val min = AudioRecord.getMinBufferSize(sr, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val rec = runCatching {
            AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, sr, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, maxOf(min, frame * 2 * 10))
        }.getOrElse { FridayLog.w("MIC", "barge-in: AudioRecord failed (${it.message})"); return }
        var aec: AcousticEchoCanceler? = null
        var ns: NoiseSuppressor? = null
        try {
            if (rec.state != AudioRecord.STATE_INITIALIZED) { FridayLog.w("MIC", "barge-in: mic busy"); return }
            if (AcousticEchoCanceler.isAvailable()) aec = runCatching { AcousticEchoCanceler.create(rec.audioSessionId)?.apply { enabled = true } }.getOrNull()
            if (NoiseSuppressor.isAvailable()) ns = runCatching { NoiseSuppressor.create(rec.audioSessionId)?.apply { enabled = true } }.getOrNull()
            FridayLog.i("MIC", "barge-in monitor on (AEC=${aec != null}, NS=${ns != null})")
            rec.startRecording()
            val buf = ShortArray(frame)
            val det = EnergyGate()
            while (running) {
                val n = rec.read(buf, 0, frame)
                if (n <= 0) break
                var sum = 0.0
                for (i in 0 until n) { val v = buf[i] / 32768.0; sum += v * v }
                val db = (10 * log10(sum / n + 1e-10)).toFloat()
                if (det.feed(db)) {
                    FridayLog.i("MIC", "barge-in: speech over TTS (level ${"%.1f".format(db)} dB, floor ${"%.1f".format(det.floorDb)} dB)")
                    running = false
                    onSpeech()
                    break
                }
            }
        } catch (t: Throwable) {
            FridayLog.w("MIC", "barge-in monitor stopped: ${t.javaClass.simpleName}")
        } finally {
            runCatching { rec.stop() }; rec.release()
            aec?.release(); ns?.release()
        }
    }

    /** Pure detector, frame by frame (20 ms dBFS levels). */
    class EnergyGate(private val calibrateFrames: Int = CALIBRATE_MS / 20, private val sustainFrames: Int = SUSTAIN_MS / 20,
                     private val marginDb: Float = MARGIN_DB) {
        var floorDb = -90f; private set
        private var seen = 0
        private var calSum = 0.0
        private var calMax = -120f
        private var loud = 0
        private var quiet = 0

        fun feed(db: Float): Boolean {
            seen++
            if (seen <= calibrateFrames) {
                calSum += db; calMax = maxOf(calMax, db)
                // Floor between the mean and the peak of the calibration window: Friday's own voice is loud and bursty.
                floorDb = ((calSum / seen).toFloat() + calMax) / 2f
                return false
            }
            if (db > floorDb + marginDb) { loud++; quiet = 0 } else if (++quiet > 3) loud = 0   // allow short dips between syllables
            if (loud == 0 && db < floorDb) floorDb = floorDb * 0.98f + db * 0.02f                   // drift down slowly in silence
            return loud >= sustainFrames
        }
    }

    companion object {
        const val CALIBRATE_MS = 400
        const val SUSTAIN_MS = 360
        const val MARGIN_DB = 9f
    }
}

@Suppress("unused") private fun rms(x: ShortArray) = sqrt(x.sumOf { (it * it).toDouble() } / x.size)
