package com.localagent.workflow

import android.os.FileObserver
import android.os.Handler
import android.os.HandlerThread
import com.localagent.log.FridayLog
import java.io.File

/**
 * Hot reload: watches manifest folders and calls [onChange] with the folder name ~300 ms after the last write,
 * so editing a skill, provider or workflow file takes effect without restarting Friday.
 */
class ManifestWatcher(private val dirs: List<File>, private val onChange: (String) -> Unit) {
    private val thread = HandlerThread("friday-manifests").apply { start() }
    private val handler = Handler(thread.looper)
    private val observers = ArrayList<FileObserver>()          // strong refs: FileObservers stop when collected

    fun start() {
        if (observers.isNotEmpty()) return
        for (d in dirs) {
            d.mkdirs()
            val mask = FileObserver.CLOSE_WRITE or FileObserver.MOVED_TO or FileObserver.DELETE or FileObserver.CREATE
            @Suppress("DEPRECATION")
            val o = object : FileObserver(d.absolutePath, mask) {
                override fun onEvent(event: Int, path: String?) {
                    if (path == null || !path.endsWith(".json")) return
                    handler.removeCallbacksAndMessages(d.name)
                    handler.postAtTime({
                        FridayLog.i("FLOW", "manifest change in ${d.name}/$path, reloading")
                        runCatching { onChange(d.name) }.onFailure { FridayLog.e("FLOW", "reload failed", it) }
                    }, d.name, android.os.SystemClock.uptimeMillis() + 300)
                }
            }
            o.startWatching(); observers += o
        }
        FridayLog.i("FLOW", "watching ${dirs.joinToString { it.name }}")
    }

    fun stop() { observers.forEach { it.stopWatching() }; observers.clear(); thread.quitSafely() }
}
