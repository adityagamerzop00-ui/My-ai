package com.localagent.providers

import org.json.JSONArray
import org.json.JSONObject

/** {{vault:name}}, {{model}}, {{prompt}} and other {{var}} placeholders. Missing secrets fail loudly (never sent blank). */
object Templates {
    private val VAR = Regex("\\{\\{\\s*([a-zA-Z_][\\w:.-]*)\\s*\\}\\}")

    class MissingSecret(val name: String) : Exception("secret \"$name\" is not in the vault")

    fun resolve(template: String, vars: Map<String, String>, secret: (String) -> String?, jsonEscape: Boolean = false): String =
        VAR.replace(template) { m ->
            val key = m.groupValues[1]
            val v = if (key.startsWith("vault:")) secret(key.removePrefix("vault:")) ?: throw MissingSecret(key.removePrefix("vault:"))
                    else vars[key] ?: ""
            if (jsonEscape) JSONObject.quote(v).let { it.substring(1, it.length - 1) } else v
        }

    /** Secret names a template refers to (for "is this provider configured?"). */
    fun secretsIn(template: String): List<String> =
        VAR.findAll(template).map { it.groupValues[1] }.filter { it.startsWith("vault:") }.map { it.removePrefix("vault:") }.toList()
}

/**
 * Minimal JSONPath: "$.a.b[0].c", "a.b[0]", "choices[0].message.content", "data[*].text" (first match for [*]).
 * Returns the value as a string (objects/arrays as JSON), or null when the path doesn't exist.
 */
object JsonPath {
    private val TOKEN = Regex("([^.\\[\\]]+)|\\[(\\d+|\\*)\\]")

    fun read(root: Any?, path: String): String? {
        var cur: Any? = root
        val p = path.trim().removePrefix("$").removePrefix(".")
        for (m in TOKEN.findAll(p)) {
            val key = m.groupValues[1]; val idx = m.groupValues[2]
            cur = when {
                key.isNotEmpty() -> (cur as? JSONObject)?.opt(key)
                idx == "*" -> (cur as? JSONArray)?.takeIf { it.length() > 0 }?.opt(0)
                else -> (cur as? JSONArray)?.let { a -> idx.toInt().takeIf { it < a.length() }?.let { a.opt(it) } }
            } ?: return null
            if (cur == JSONObject.NULL) return null
        }
        return when (cur) { null -> null; is String -> cur; else -> cur.toString() }
    }

    fun read(json: String, path: String): String? {
        val t = json.trim()
        val root: Any = runCatching { if (t.startsWith("[")) JSONArray(t) else JSONObject(t) }.getOrElse { return null }
        return read(root, path)
    }
}
