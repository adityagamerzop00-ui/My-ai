package com.localagent.data.kb

import android.content.Context
import com.localagent.log.FridayLog
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * JSON manifests: bundled defaults in assets/manifests/<name>.json, user/app files in files/manifests/<name>.json
 * and files/<name>/ *.json (one object or an array per file). Entries are merged by "id"; app files win.
 * Kinds used: skills, knowledge, providers, workflows.
 */
class ManifestStore(private val ctx: Context) {
    val root: File get() = File(ctx.filesDir, "manifests").apply { mkdirs() }
    fun dir(kind: String): File = File(ctx.filesDir, kind).apply { mkdirs() }

    fun load(kind: String): List<JSONObject> {
        val merged = LinkedHashMap<String, JSONObject>()
        fun addAll(objs: List<JSONObject>, origin: String) = objs.forEachIndexed { i, o ->
            val id = o.optString("id").ifEmpty { "$origin#$i" }
            o.put("_origin", origin)
            merged[id] = o
        }
        runCatching { ctx.assets.open("manifests/$kind.json").bufferedReader().use { it.readText() } }
            .onSuccess { addAll(parse(it, "asset:$kind"), "asset") }
        File(root, "$kind.json").takeIf { it.isFile }?.let { f -> addAll(parse(f.readText(), f.name), "file") }
        dir(kind).listFiles { f -> f.isFile && f.name.endsWith(".json") }?.sortedBy { it.name }?.forEach { f ->
            addAll(parse(runCatching { f.readText() }.getOrDefault(""), f.name), "file")
        }
        return merged.values.toList()
    }

    /** Text of every app-side manifest file for [kind] (for backup): relative path -> content. */
    fun appFiles(kind: String): Map<String, File> = buildMap {
        File(root, "$kind.json").takeIf { it.isFile }?.let { put("manifests/$kind.json", it) }
        dir(kind).listFiles { f -> f.isFile && f.name.endsWith(".json") }?.forEach { put("$kind/${it.name}", it) }
    }

    fun write(relPath: String, content: String) {
        require(!relPath.contains("..")) { "bad path" }
        val f = File(ctx.filesDir, relPath)
        f.parentFile?.mkdirs()
        val tmp = File(f.parentFile, f.name + ".tmp")
        tmp.writeText(content); tmp.renameTo(f)
    }

    companion object {
        fun parse(text: String, origin: String): List<JSONObject> {
            val t = text.trim()
            if (t.isEmpty()) return emptyList()
            return runCatching {
                when {
                    t.startsWith("[") -> JSONArray(t).let { a -> (0 until a.length()).mapNotNull { a.optJSONObject(it) } }
                    else -> {
                        val o = JSONObject(t)
                        // {"items":[...]} or a single object
                        o.optJSONArray("items")?.let { a -> (0 until a.length()).mapNotNull { a.optJSONObject(it) } } ?: listOf(o)
                    }
                }
            }.getOrElse { FridayLog.w("DATA", "manifest $origin is not valid JSON: ${it.message}"); emptyList() }
        }
    }
}
