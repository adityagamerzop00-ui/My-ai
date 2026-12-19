package com.localagent.accessibility

import java.security.MessageDigest

/** Plain copy of an accessibility node (no live AccessibilityNodeInfo), so it can be hashed, matched and tested. */
data class Bounds(val left: Int, val top: Int, val right: Int, val bottom: Int) {
    val centerX get() = (left + right) / 2
    val centerY get() = (top + bottom) / 2
    val empty get() = right <= left || bottom <= top
}

data class NodeSnap(
    val cls: String,
    val viewId: String = "",
    val text: String = "",
    val desc: String = "",
    val clickable: Boolean = false,
    val editable: Boolean = false,
    val scrollable: Boolean = false,
    val bounds: Bounds = Bounds(0, 0, 0, 0),
    val children: List<NodeSnap> = emptyList()
) {
    fun flatten(): List<NodeSnap> = listOf(this) + children.flatMap { it.flatten() }
}

/**
 * Structural hash: the shape of the screen (class names, view ids, nesting, child counts), ignoring text and
 * positions, so "same screen, different content" hashes the same and a layout change does not.
 */
object StructuralHash {
    fun of(root: NodeSnap): String {
        val md = MessageDigest.getInstance("SHA-1")
        fun walk(n: NodeSnap, depth: Int) {
            md.update("$depth|${n.cls.substringAfterLast('.')}|${n.viewId.substringAfter(":id/")}|${n.children.size};".toByteArray())
            n.children.forEach { walk(it, depth + 1) }
        }
        walk(root, 0)
        return md.digest().joinToString("") { "%02x".format(it) }.take(16)
    }
}

/** How to find a node again. Any field may be null; matching is scored, so a drifted selector can still hit. */
data class Selector(val viewId: String? = null, val text: String? = null, val desc: String? = null, val cls: String? = null) {
    fun isEmpty() = viewId.isNullOrBlank() && text.isNullOrBlank() && desc.isNullOrBlank()

    companion object {
        fun fromPayload(p: Map<String, Any?>) = Selector(p["viewId"] as? String, p["text"] as? String, p["contentDesc"] as? String, p["cls"] as? String)
    }
}

object SelectorMatcher {
    /** 0..1: exact id is strongest, then exact text/desc, then fuzzy text/desc (drift: renamed button, changed id). */
    fun score(sel: Selector, n: NodeSnap): Float {
        var s = 0f
        sel.viewId?.takeIf { it.isNotBlank() }?.let { id ->
            if (n.viewId == id) s += 0.6f
            else if (n.viewId.isNotBlank() && n.viewId.substringAfter(":id/") == id.substringAfter(":id/")) s += 0.5f
        }
        sel.text?.takeIf { it.isNotBlank() }?.let { t -> s += textScore(t, n.text) * 0.5f }
        sel.desc?.takeIf { it.isNotBlank() }?.let { d -> s += maxOf(textScore(d, n.desc), textScore(d, n.text) * 0.8f) * 0.4f }
        // Text-only selectors also look at the description and vice versa (apps move labels between the two).
        if (sel.desc.isNullOrBlank()) sel.text?.takeIf { it.isNotBlank() }?.let { t -> s += textScore(t, n.desc) * 0.3f }
        sel.cls?.takeIf { it.isNotBlank() }?.let { c -> if (n.cls.endsWith(c)) s += 0.05f }
        if (n.clickable || n.editable) s += 0.02f
        return s.coerceAtMost(1f)
    }

    fun best(sel: Selector, nodes: List<NodeSnap>, min: Float = 0.35f): NodeSnap? =
        nodes.map { it to score(sel, it) }.filter { it.second >= min }.maxByOrNull { it.second }?.first

    fun textScore(want: String, have: String): Float {
        if (have.isBlank()) return 0f
        val a = want.lowercase().trim(); val b = have.lowercase().trim()
        if (a == b) return 1f
        if (b.startsWith(a) || a.startsWith(b)) return 0.85f
        if (b.contains(a)) return 0.7f
        val r = ratio(a, b)
        return if (r >= 0.75f) r * 0.8f else 0f
    }

    private fun ratio(a: String, b: String): Float {
        if (a.isEmpty() && b.isEmpty()) return 1f
        val dp = IntArray(b.length + 1) { it }
        for (i in 1..a.length) {
            var prev = dp[0]; dp[0] = i
            for (j in 1..b.length) { val t = dp[j]; dp[j] = minOf(dp[j] + 1, dp[j - 1] + 1, prev + if (a[i - 1] == b[j - 1]) 0 else 1); prev = t }
        }
        return 1f - dp[b.length].toFloat() / maxOf(a.length, b.length)
    }
}

/** Buttons that only close things. Never includes Allow/OK-to-purchase/Delete style labels. */
object DialogLabels {
    val DISMISS = listOf("not now", "no thanks", "no, thanks", "skip", "close", "later", "maybe later", "dismiss", "got it", "×", "✕", "x",
        "अभी नहीं", "बाद में", "छोड़ें", "बंद करें")
}
