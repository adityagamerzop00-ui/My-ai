package com.localagent.data.kb

import androidx.sqlite.db.SimpleSQLiteQuery

/**
 * A small typed query DSL over the knowledge base, compiled to parameterised SQL (never string-concatenated values):
 *
 *     val q = KbQuery.memories { matching("coffee order"); kind(MemoryKind.SEMANTIC); newerThan(hlc); limit(5) }
 *     memoryDao.raw(q.toSql())
 */
class KbQuery private constructor(val table: Table, val filters: List<Filter>, val order: Order, val limit: Int) {
    enum class Table(val sql: String, val fts: String) { MEMORIES("memories", "memories_fts"), KNOWLEDGE("knowledge", "knowledge_fts") }
    enum class Order { NEWEST, OLDEST, IMPORTANCE }

    sealed interface Filter {
        data class Match(val text: String) : Filter
        data class Kind(val kind: MemoryKind) : Filter
        data class NewerThan(val hlc: String) : Filter
        data class Source(val source: String) : Filter
        data class Tag(val tag: String) : Filter
        object IncludeDeleted : Filter
    }

    class Builder internal constructor(private val table: Table) {
        private val filters = ArrayList<Filter>()
        private var order = Order.NEWEST
        private var limit = 20
        fun matching(text: String) = apply { if (text.isNotBlank()) filters += Filter.Match(text) }
        fun kind(k: MemoryKind) = apply { require(table == Table.MEMORIES) { "kind() is for memories" }; filters += Filter.Kind(k) }
        fun newerThan(hlc: String) = apply { filters += Filter.NewerThan(hlc) }
        fun source(s: String) = apply { filters += Filter.Source(s) }
        fun tag(t: String) = apply { require(table == Table.KNOWLEDGE) { "tag() is for knowledge" }; filters += Filter.Tag(t) }
        fun includeDeleted() = apply { filters += Filter.IncludeDeleted }
        fun orderBy(o: Order) = apply { require(o != Order.IMPORTANCE || table == Table.MEMORIES); order = o }
        fun limit(n: Int) = apply { limit = n.coerceIn(1, 500) }
        fun build() = KbQuery(table, filters.toList(), order, limit)
    }

    /** SQL text and bind arguments. */
    fun compile(): Pair<String, Array<Any>> {
        val t = table.sql
        val where = ArrayList<String>()
        val args = ArrayList<Any>()
        var join = ""
        for (f in filters) when (f) {
            is Filter.Match -> {
                join = " JOIN ${table.fts} ON $t.id = ${table.fts}.rowid"
                where += "${table.fts} MATCH ?"; args += ftsQuery(f.text)
            }
            is Filter.Kind -> { where += "$t.kind = ?"; args += f.kind.name }
            is Filter.NewerThan -> { where += "$t.updatedHlc > ?"; args += f.hlc }
            is Filter.Source -> { where += "$t.source = ?"; args += f.source }
            is Filter.Tag -> { where += "$t.tags LIKE ?"; args += "%${f.tag.replace("%", "")}%" }
            Filter.IncludeDeleted -> {}
        }
        if (filters.none { it is Filter.IncludeDeleted }) where += "$t.deleted = 0"
        val orderSql = when (order) {
            Order.NEWEST -> "$t.updatedHlc DESC"
            Order.OLDEST -> "$t.updatedHlc ASC"
            Order.IMPORTANCE -> "$t.importance DESC, $t.updatedHlc DESC"
        }
        val sql = "SELECT $t.* FROM $t$join" + (if (where.isEmpty()) "" else " WHERE " + where.joinToString(" AND ")) +
            " ORDER BY $orderSql LIMIT $limit"
        return sql to args.toTypedArray()
    }

    fun toSql() = compile().let { (sql, args) -> SimpleSQLiteQuery(sql, args) }

    companion object {
        fun memories(block: Builder.() -> Unit) = Builder(Table.MEMORIES).apply(block).build()
        fun knowledge(block: Builder.() -> Unit) = Builder(Table.KNOWLEDGE).apply(block).build()

        /** Free text -> safe FTS4 query: words only, each as a prefix term, ANDed. */
        fun ftsQuery(text: String): String = HashingEmbedder.tokens(text).take(8).joinToString(" ") { "$it*" }.ifEmpty { "\"\"" }
    }
}
