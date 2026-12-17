package com.localagent.intent

/**
 * Builds a llama.cpp GBNF grammar from the tool registry. With it, the model can only emit
 * {"pick":N,"tool":"<name>","args":{...}} with that tool's exact keys and types, so parsing never fails.
 * Keys appear in fixed order; optional params may be omitted (only from the tail) to keep the grammar simple.
 */
object GrammarBuilder {
    fun build(tools: List<ToolSpec> = Tools.ALL, maxPick: Int = 3): String = buildString {
        appendLine("root ::= \"{\" ws \"\\\"pick\\\":\" ws pick \",\" ws call ws \"}\"")
        appendLine("pick ::= " + (0 until maxPick).joinToString(" | ") { "\"$it\"" })
        appendLine("call ::= " + tools.joinToString(" | ") { rule(it.name) })
        tools.forEach { t ->
            append(rule(t.name)).append(" ::= \"\\\"tool\\\":\" ws \"\\\"${t.name}\\\"\" \",\" ws \"\\\"args\\\":\" ws \"{\" ws ")
            val req = t.params.filter { it.required }; val opt = t.params.filter { !it.required }
            append(req.mapIndexed { i, p -> (if (i > 0) "\",\" ws " else "") + kv(p) }.joinToString(" "))
            // each optional param: ( "," kv )?  (or without the comma when there are no required params)
            opt.forEach { p -> append(" (" + (if (req.isEmpty()) "" else "\",\" ws ") + kv(p) + ")?") }
            appendLine(" ws \"}\"")
        }
        appendLine("""str ::= "\"" ( [^"\\\x00-\x1f] | "\\" ["\\/bfnrt] ){1,200} "\"" """.trim())
        appendLine("int ::= \"-\"? [0-9]{1,6}")
        appendLine("bool ::= \"true\" | \"false\"")
        appendLine("ws ::= [ ]?")
    }

    private fun rule(tool: String) = "t-" + tool.replace('_', '-')

    private fun kv(p: Param): String {
        val v = when (val t = p.type) {
            ParamType.Str -> "str"
            is ParamType.IntRange -> "int"                       // range checked by the validator
            ParamType.Bool -> "bool"
            is ParamType.Enum -> "(" + t.values.joinToString(" | ") { "\"\\\"$it\\\"\"" } + ")"
        }
        return "\"\\\"${p.name}\\\":\" ws $v"
    }
}
