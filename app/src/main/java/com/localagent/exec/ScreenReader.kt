package com.localagent.exec

import android.graphics.Rect
import android.view.accessibility.AccessibilityNodeInfo
import com.localagent.data.entity.ScreenObservation
import kotlinx.coroutines.withContext
import java.security.MessageDigest

/** A pruned, thread-safe copy of the screen. Nodes are copied into plain data so no live AccessibilityNodeInfo escapes. */
data class UiNode(val text: String, val desc: String, val viewId: String, val cls: String,
                  val clickable: Boolean, val editable: Boolean, val bounds: Rect)
data class Screen(val packageName: String, val nodes: List<UiNode>) {
    val hash: String by lazy {
        val md = MessageDigest.getInstance("SHA-1")
        md.update(packageName.toByteArray())
        nodes.forEach { md.update("${it.cls}|${it.viewId}|${it.text.take(40)}|${it.desc.take(40)}".toByteArray()) }
        md.digest().joinToString("") { "%02x".format(it) }.take(16)
    }
    fun has(text: String) = nodes.any { it.text.contains(text, true) || it.desc.contains(text, true) }
    /** Compact form for Module A (never raw pixels): one line per meaningful node, capped at 4 KB. */
    fun summary(): String = nodes.filter { it.text.isNotBlank() || it.desc.isNotBlank() || it.viewId.isNotBlank() }
        .joinToString("\n") { "${it.cls.substringAfterLast('.')}|${it.viewId.substringAfter('/')}|${it.text.take(60)}|${it.desc.take(40)}${if (it.clickable) "|c" else ""}" }
        .take(4096)
}

class ScreenReader(private val maxNodes: Int = 400) {

    suspend fun read(): Screen? = withContext(AgentDispatchers.verify) {
        val svc = AgentAccessibilityService.instance ?: return@withContext null
        val root = svc.root() ?: return@withContext null
        val out = ArrayList<UiNode>(128)
        val stack = ArrayDeque<AccessibilityNodeInfo>().apply { add(root) }
        while (stack.isNotEmpty() && out.size < maxNodes) {
            val n = stack.removeLast()
            if (n.isVisibleToUser) {
                val r = Rect(); n.getBoundsInScreen(r)
                out += UiNode(n.text?.toString().orEmpty(), n.contentDescription?.toString().orEmpty(),
                    n.viewIdResourceName.orEmpty(), n.className?.toString().orEmpty(), n.isClickable, n.isEditable, r)
            }
            for (i in n.childCount - 1 downTo 0) n.getChild(i)?.let(stack::add)
        }
        Screen(root.packageName?.toString().orEmpty(), out)
    }

    fun toObservation(s: Screen, taskId: String?, step: Int?, matched: Boolean?) = ScreenObservation(
        taskId = taskId, stepIndex = step, packageName = s.packageName, activity = null,
        uiTreeHash = s.hash, uiSummary = s.summary(), matchedExpected = matched)
}
