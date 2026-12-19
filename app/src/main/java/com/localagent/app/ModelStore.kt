package com.localagent.app

import android.content.Context
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.RandomAccessFile
import java.util.concurrent.TimeUnit

/** The on-device language model: where it lives and how it's downloaded (resumable). */
object ModelStore {
    data class Model(val fileName: String, val url: String, val bytes: Long, val label: String, val sha256: String? = null)

    val QWEN_1_5B = Model(
        "qwen2.5-1.5b-instruct-q4_k_m.gguf",
        "https://huggingface.co/Qwen/Qwen2.5-1.5B-Instruct-GGUF/resolve/main/qwen2.5-1.5b-instruct-q4_k_m.gguf",
        1_117_320_736L, "Qwen2.5 1.5B (1.1 GB)")

    /** Stage-1 intent parser for the smart router (0.5.1). SHA-256 from Hugging Face's LFS metadata. */
    val QWEN_0_5B = Model(
        "qwen2.5-0.5b-instruct-q4_k_m.gguf",
        "https://huggingface.co/Qwen/Qwen2.5-0.5B-Instruct-GGUF/resolve/main/qwen2.5-0.5b-instruct-q4_k_m.gguf",
        491_400_032L, "Qwen2.5 0.5B router (0.5 GB)",
        sha256 = "74a4da8c9fdbcd15bd1f6d01d621410d31c6fc00986f5eb687824e7b93d7a9db")

    /**
     * Code-side model check: only instruct GGUFs, and the known SHA-256 when we have one (hashed once, then a
     * marker keyed on size + mtime is trusted). Returns null when OK, else the reason.
     */
    fun rejectReason(ctx: Context, m: Model): String? {
        val f = file(ctx, m)
        if (!com.localagent.routing.ModelGuard.isInstruct(f.name)) return "${f.name} is not an Instruct model, refusing to load"
        val want = m.sha256 ?: return null
        val marker = File(f.path + ".sha256ok")
        val stamp = "${f.length()}:${f.lastModified()}:$want"
        if (marker.exists() && runCatching { marker.readText() }.getOrNull() == stamp) return null
        val md = java.security.MessageDigest.getInstance("SHA-256")
        f.inputStream().use { input -> val buf = ByteArray(1 shl 16); while (true) { val n = input.read(buf); if (n < 0) break; md.update(buf, 0, n) } }
        val got = md.digest().joinToString("") { "%02x".format(it) }
        if (got != want) return "${f.name} SHA-256 mismatch ($got), refusing to load"
        runCatching { marker.writeText(stamp) }
        return null
    }

    fun file(ctx: Context, m: Model = QWEN_1_5B) = File(ctx.filesDir, "models/${m.fileName}")
    fun isReady(ctx: Context, m: Model = QWEN_1_5B) = file(ctx, m).let { it.exists() && it.length() == m.bytes }

    /** Blocking; call off the main thread. Resumes a partial download. [progress] gets 0..100. */
    fun download(ctx: Context, m: Model = QWEN_1_5B, progress: (Int) -> Unit) {
        val dest = file(ctx, m); dest.parentFile?.mkdirs()
        val part = File(dest.path + ".part")
        val have = if (part.exists()) part.length() else 0L
        val client = OkHttpClient.Builder().readTimeout(60, TimeUnit.SECONDS).build()
        val req = Request.Builder().url(m.url).apply { if (have > 0) header("Range", "bytes=$have-") }.build()
        client.newCall(req).execute().use { r ->
            check(r.isSuccessful) { "Download failed: HTTP ${r.code}" }
            val resumed = r.code == 206
            RandomAccessFile(part, "rw").use { out ->
                if (resumed) out.seek(have) else out.setLength(0)
                var done = if (resumed) have else 0L
                val buf = ByteArray(1 shl 16)
                val input = r.body!!.byteStream()
                var lastPct = -1
                while (true) {
                    val n = input.read(buf); if (n < 0) break
                    out.write(buf, 0, n); done += n
                    val pct = (done * 100 / m.bytes).toInt()
                    if (pct != lastPct) { lastPct = pct; progress(pct) }
                }
            }
        }
        check(part.length() == m.bytes) { "Download incomplete, tap again to resume" }
        check(part.renameTo(dest)) { "Couldn't save the model" }
    }
}
