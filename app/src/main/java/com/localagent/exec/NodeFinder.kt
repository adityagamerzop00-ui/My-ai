package com.localagent.exec

import android.view.accessibility.AccessibilityNodeInfo
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull

/** Locates nodes by viewId (most stable), then contentDesc, then visible text. Runs on AgentDispatchers.ui. */
object NodeFinder {
    fun find(root: AccessibilityNodeInfo?, p: Map<String, Any?>): AccessibilityNodeInfo? {
        root ?: return null
        (p["viewId"] as? String)?.let { id -> root.findAccessibilityNodeInfosByViewId(id).firstOrNull { it.isVisibleToUser }?.let { return it } }
        (p["contentDesc"] as? String)?.let { d -> walk(root) { it.contentDescription?.toString()?.equals(d, true) == true }?.let { return it } }
        (p["text"] as? String)?.let { t ->
            root.findAccessibilityNodeInfosByText(t).firstOrNull { it.isVisibleToUser && it.text?.toString()?.equals(t, true) == true }?.let { return it }
            root.findAccessibilityNodeInfosByText(t).firstOrNull { it.isVisibleToUser }?.let { return it }
        }
        return null
    }

    /** Wait for the node to appear, re-checking on each accessibility tick (no busy loop). */
    suspend fun await(svc: AgentAccessibilityService, p: Map<String, Any?>, timeoutMs: Long): AccessibilityNodeInfo? =
        find(svc.root(), p) ?: withTimeoutOrNull(timeoutMs) {
            var hit: AccessibilityNodeInfo? = null
            while (hit == null) { AgentAccessibilityService.ticks.first(); delay(50); hit = find(svc.root(), p) }
            hit
        }

    fun clickableAncestor(n: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        var c: AccessibilityNodeInfo? = n
        while (c != null && !c.isClickable) c = c.parent
        return c
    }

    fun firstScrollable(root: AccessibilityNodeInfo?): AccessibilityNodeInfo? = root?.let { walk(it) { n -> n.isScrollable && n.isVisibleToUser } }

    private fun walk(root: AccessibilityNodeInfo, pred: (AccessibilityNodeInfo) -> Boolean): AccessibilityNodeInfo? {
        val stack = ArrayDeque<AccessibilityNodeInfo>().apply { add(root) }
        var seen = 0
        while (stack.isNotEmpty() && seen++ < 600) {
            val n = stack.removeLast(); if (pred(n)) return n
            for (i in 0 until n.childCount) n.getChild(i)?.let(stack::add)
        }
        return null
    }
}
