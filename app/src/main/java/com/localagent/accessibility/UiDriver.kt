package com.localagent.accessibility

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Path
import android.graphics.Rect
import android.os.Bundle
import android.view.accessibility.AccessibilityNodeInfo
import com.localagent.exec.AgentAccessibilityService
import com.localagent.log.FridayLog
import com.localagent.security.ConfirmPrompt
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume

/**
 * Selector-based UI driving on top of the accessibility service: snapshot the tree, find a node by selector
 * (with drift recovery), tap / type / scroll, and dismiss common dialogs. Call from AgentDispatchers.ui.
 */
object UiDriver {
    private const val MAX_NODES = 600

    /** Copy the live tree into [NodeSnap]s, paired with the live nodes for acting on them. */
    fun snapshot(root: AccessibilityNodeInfo?): Pair<NodeSnap, List<Pair<NodeSnap, AccessibilityNodeInfo>>>? {
        root ?: return null
        val pairs = ArrayList<Pair<NodeSnap, AccessibilityNodeInfo>>()
        var count = 0
        fun copy(n: AccessibilityNodeInfo): NodeSnap {
            count++
            val kids = ArrayList<NodeSnap>()
            for (i in 0 until n.childCount) { if (count >= MAX_NODES) break; n.getChild(i)?.let { kids += copy(it) } }
            val r = Rect(); n.getBoundsInScreen(r)
            val s = NodeSnap(n.className?.toString().orEmpty(), n.viewIdResourceName.orEmpty(), n.text?.toString().orEmpty(),
                n.contentDescription?.toString().orEmpty(), n.isClickable, n.isEditable, n.isScrollable,
                Bounds(r.left, r.top, r.right, r.bottom), kids)
            if (n.isVisibleToUser) pairs += s to n
            return s
        }
        return copy(root) to pairs
    }

    fun structuralHash(svc: AgentAccessibilityService): String? = snapshot(svc.root())?.first?.let(StructuralHash::of)

    /** Find by selector; when the exact match is gone, re-find by id, then text, then description (fuzzy). */
    fun find(svc: AgentAccessibilityService, sel: Selector): AccessibilityNodeInfo? {
        if (sel.isEmpty()) return null
        val (_, pairs) = snapshot(svc.root()) ?: return null
        val snaps = pairs.map { it.first }
        val hit = SelectorMatcher.best(sel, snaps, min = 0.45f)
            ?: SelectorMatcher.best(sel.copy(viewId = null), snaps, min = 0.35f)?.also { FridayLog.w("A11Y", "selector drift: re-found by text/desc ($sel)") }
            ?: SelectorMatcher.best(Selector(text = sel.desc ?: sel.text), snaps, min = 0.35f)?.also { FridayLog.w("A11Y", "selector drift: re-found by label ($sel)") }
            ?: return null
        return pairs.firstOrNull { it.first === hit }?.second
    }

    /** Tap: ACTION_CLICK on the node or its clickable ancestor, else a gesture at its centre. */
    suspend fun tap(svc: AgentAccessibilityService, node: AccessibilityNodeInfo): Boolean {
        var c: AccessibilityNodeInfo? = node
        while (c != null && !c.isClickable) c = c.parent
        if (c?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true) return true
        val r = Rect(); node.getBoundsInScreen(r)
        if (r.isEmpty) return false
        return gesture(svc, Path().apply { moveTo(r.exactCenterX(), r.exactCenterY()) }, 60)
    }

    /** Physical touch at raw screen coordinates (the vision planner's label-less fallback). */
    suspend fun tapAt(svc: AgentAccessibilityService, x: Float, y: Float): Boolean =
        gesture(svc, Path().apply { moveTo(x, y) }, 60)

    fun type(node: AccessibilityNodeInfo, text: String): Boolean {
        val args = Bundle().apply { putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text) }
        return node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
    }

    /** Scroll via a swipe gesture across the middle of the screen (works where ACTION_SCROLL isn't exposed). */
    suspend fun swipe(svc: AgentAccessibilityService, up: Boolean): Boolean {
        val dm = svc.resources.displayMetrics
        val x = dm.widthPixels / 2f
        val (y0, y1) = if (up) dm.heightPixels * 0.35f to dm.heightPixels * 0.75f else dm.heightPixels * 0.75f to dm.heightPixels * 0.35f
        return gesture(svc, Path().apply { moveTo(x, y0); lineTo(x, y1) }, 300)
    }

    private suspend fun gesture(svc: AccessibilityService, path: Path, ms: Long): Boolean = suspendCancellableCoroutine { cont ->
        val g = GestureDescription.Builder().addStroke(GestureDescription.StrokeDescription(path, 0, ms)).build()
        val ok = svc.dispatchGesture(g, object : AccessibilityService.GestureResultCallback() {
            override fun onCompleted(d: GestureDescription?) { if (cont.isActive) cont.resume(true) }
            override fun onCancelled(d: GestureDescription?) { if (cont.isActive) cont.resume(false) }
        }, null)
        if (!ok && cont.isActive) cont.resume(false)
    }

    /** Close a dialog / sheet / promo with a purely dismissive button. Never taps destructive or consent buttons. */
    suspend fun dismissCommonDialog(svc: AgentAccessibilityService): Boolean {
        val (_, pairs) = snapshot(svc.root()) ?: return false
        for (label in DialogLabels.DISMISS) {
            val hit = pairs.firstOrNull { (s, _) ->
                (s.clickable || s.text.isNotEmpty()) && (s.text.equals(label, true) || s.desc.equals(label, true))
            } ?: continue
            if (ConfirmPrompt.classifyLabel(hit.first.text.ifEmpty { hit.first.desc }) != null) continue
            FridayLog.i("A11Y", "dismissing dialog via \"$label\"")
            return tap(svc, hit.second)
        }
        return false
    }
}
