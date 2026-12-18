package com.localagent.log

import android.content.Context
import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Callable
import java.util.concurrent.Executors

/**
 * End-to-end log for one voice turn: MIC -> STT -> WAKE -> ROUTE (rules / LLM) -> EXEC -> TTS.
 * Every line goes to logcat (tag `Friday`), to a size-capped rolling file at filesDir/logs/friday.log
 * (rotated to friday.log.1), and to [lines] for the in-app Logs screen.
 */
object FridayLog {
    const val TAG = "Friday"
    private const val MAX_BYTES = 512 * 1024L
    private const val MAX_LINES = 500

    private val _lines = MutableStateFlow<List<String>>(emptyList())
    /** The most recent lines, oldest first. */
    val lines: StateFlow<List<String>> = _lines

    @Volatile private var file: File? = null
    private val writer = Executors.newSingleThreadExecutor { r -> Thread(r, "friday-log").apply { isDaemon = true } }
    private val fmt = ThreadLocal.withInitial { SimpleDateFormat("HH:mm:ss.SSS", Locale.US) }
    private val lock = Any()

    fun init(context: Context) {
        if (file != null) return
        val dir = File(context.filesDir, "logs").apply { mkdirs() }
        file = File(dir, "friday.log")
        i("APP", "log started (${file?.absolutePath})")
    }

    /**
     * PII redaction applied to every line before it reaches logcat, the file or the screen: phone numbers, emails,
     * Aadhaar/PAN/IFSC, card numbers, UPI IDs, IPs and long digit runs, plus known personal terms (contact names)
     * set by the service through [personalTerms]. Set [redact] = false only for local debugging.
     */
    @Volatile var redact = true
    @Volatile var personalTerms: () -> Map<String, com.localagent.research.PiiScrubber.Kind> = { emptyMap() }
    private val scrubber = com.localagent.research.PiiScrubber { personalTerms() }
    fun redactLine(s: String): String = if (!redact) s else runCatching { scrubber.scrub(s).text }.getOrDefault(s)

    fun i(area: String, msg: String) = write("I", area, msg, null)
    fun w(area: String, msg: String) = write("W", area, msg, null)
    fun e(area: String, msg: String, t: Throwable? = null) = write("E", area, msg, t)

    private fun write(level: String, area: String, msg: String, t: Throwable?) {
        val body = redactLine("%-5s %s".format(area, msg) + (t?.let { " | ${it.javaClass.simpleName}: ${it.message}" } ?: "")) +
            // Stack frames are class/method/line only (no data), so they are kept unredacted for debugging.
            (t?.stackTrace?.take(6)?.joinToString("") { "\n    at $it" } ?: "")
        runCatching {
            when (level) {
                "E" -> Log.e(TAG, body)                       // no raw stack trace: its message could carry PII
                "W" -> Log.w(TAG, body)
                else -> Log.i(TAG, body)
            }
        }
        val line = "${fmt.get()!!.format(Date())} $level $body"
        synchronized(lock) {
            val next = _lines.value + line
            _lines.value = if (next.size > MAX_LINES) next.takeLast(MAX_LINES) else next
        }
        val f = file ?: return
        runCatching {
            writer.execute {
                runCatching {
                    if (f.length() > MAX_BYTES) {
                        val old = File(f.parentFile, "friday.log.1")
                        old.delete(); f.renameTo(old)
                    }
                    f.appendText(line + "\n")
                }
            }
        }
    }

    /** The whole log on disk (previous rotation first), or the in-memory lines before [init]. */
    fun dump(): String {
        val f = file ?: return _lines.value.joinToString("\n")
        return runCatching {
            writer.submit(Callable<String> {
                val old = File(f.parentFile, "friday.log.1")
                (if (old.exists()) old.readText() else "") + (if (f.exists()) f.readText() else "")
            }).get()
        }.getOrElse { _lines.value.joinToString("\n") }
    }

    fun clear() {
        synchronized(lock) { _lines.value = emptyList() }
        val f = file ?: return
        runCatching { writer.submit(Callable { f.delete(); File(f.parentFile, "friday.log.1").delete() }).get() }
        i("APP", "log cleared")
    }
}
