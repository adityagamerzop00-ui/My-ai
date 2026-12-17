package com.localagent.exec

import com.localagent.data.entity.BlockerType

/**
 * Classifies whatever is in the way when verification fails. The signature (package + the dialog's key text)
 * is the key Module A uses to remember which remedy worked last time.
 */
data class Blocker(val type: BlockerType, val signature: String, val dismissTarget: String? = null)

object BlockerDetector {
    private val PERMISSION_PKGS = setOf("com.google.android.permissioncontroller", "com.android.permissioncontroller", "com.android.packageinstaller")
    private val AD_CLOSERS = listOf("skip ad", "skip ads", "close ad", "close", "dismiss", "no thanks", "×", "✕")
    private val SOFT_PROMPTS = listOf("not now", "later", "maybe later", "skip", "remind me later", "no, thanks", "cancel")
    private val CRASH = listOf("keeps stopping", "isn't responding", "has stopped")

    fun detect(s: Screen?, expectedPkg: String?): Blocker {
        if (s == null) return Blocker(BlockerType.UNKNOWN, "no-screen")
        val texts = s.nodes.flatMap { listOf(it.text, it.desc) }.filter { it.isNotBlank() }.map { it.lowercase() }
        val sig = s.packageName + "|" + texts.take(3).joinToString("|") { it.take(30) }

        if (s.packageName in PERMISSION_PKGS) return Blocker(BlockerType.PERMISSION, sig)
        texts.firstOrNull { t -> CRASH.any { t.contains(it) } }?.let { return Blocker(BlockerType.DIALOG, sig, dismissTarget = "close app") }
        s.nodes.firstOrNull { n -> n.clickable && AD_CLOSERS.any { (n.text.ifBlank { n.desc }).lowercase() == it } }
            ?.let { return Blocker(BlockerType.AD, sig, dismissTarget = it.text.ifBlank { it.desc }) }
        s.nodes.firstOrNull { n -> SOFT_PROMPTS.any { (n.text.ifBlank { n.desc }).lowercase() == it } }
            ?.let { return Blocker(BlockerType.DIALOG, sig, dismissTarget = it.text.ifBlank { it.desc }) }
        if (expectedPkg != null && s.packageName == expectedPkg) return Blocker(BlockerType.LAYOUT_CHANGE, sig)
        return Blocker(BlockerType.TIMEOUT, sig)
    }
}
