package com.localagent.exec

import android.accessibilityservice.AccessibilityService
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import com.localagent.accessibility.TreeWatcher
import com.localagent.skills.TeachMode
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * The bridge to the screen. Android calls onAccessibilityEvent on the main thread, so this does the minimum:
 * record the foreground package and emit a tick. All real work happens on AgentDispatchers.ui / verify.
 */
class AgentAccessibilityService : AccessibilityService() {

    override fun onServiceConnected() { instance = this; _connected.value = true }

    override fun onAccessibilityEvent(e: AccessibilityEvent) {
        val pkg = e.packageName?.toString()
        when (e.eventType) {
            AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED -> pkg?.let { _foreground.value = it; TeachMode.recordAppSwitch(it, packageName) }
            AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED -> TreeWatcher.onContentChanged(this)
            AccessibilityEvent.TYPE_VIEW_CLICKED -> if (TeachMode.active.value && pkg != packageName) runCatching {
                val src = e.source
                TeachMode.recordClick(src?.viewIdResourceName, e.text?.joinToString(" ")?.ifBlank { null } ?: src?.text?.toString(),
                    e.contentDescription?.toString() ?: src?.contentDescription?.toString())
            }
            AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED -> if (TeachMode.active.value && pkg != packageName) runCatching {
                val src = e.source
                TeachMode.recordText(src?.viewIdResourceName, src?.hintText?.toString(), e.text?.joinToString("").orEmpty())
            }
        }
        _ticks.tryEmit(e.eventType)                          // non-blocking, drops oldest under load
    }

    override fun onInterrupt() {}
    override fun onDestroy() { instance = null; _connected.value = false; super.onDestroy() }

    /** Call only from AgentDispatchers.ui or verify. */
    fun root(): AccessibilityNodeInfo? = rootInActiveWindow

    companion object {
        @Volatile var instance: AgentAccessibilityService? = null; private set
        private val _connected = MutableStateFlow(false); val connected: StateFlow<Boolean> = _connected
        private val _foreground = MutableStateFlow(""); val foreground: StateFlow<String> = _foreground
        private val _ticks = MutableSharedFlow<Int>(extraBufferCapacity = 64, onBufferOverflow = BufferOverflow.DROP_OLDEST)
        /** Fires on any window/content change; the verifier waits on this instead of busy-polling. */
        val ticks: SharedFlow<Int> = _ticks
    }
}
