package com.localagent.accessibility

import com.localagent.exec.AgentAccessibilityService
import com.localagent.exec.AgentDispatchers
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

/** Observes the view tree: re-hashes the screen structure at most every [throttleMs] after content changes. */
object TreeWatcher {
    private val scope = CoroutineScope(SupervisorJob() + AgentDispatchers.verify)
    private val _hash = MutableStateFlow("")
    /** Structural hash of the current screen ("" until the service is on). */
    val hash: StateFlow<String> = _hash
    private var pending: Job? = null
    private const val throttleMs = 400L

    fun onContentChanged(svc: AgentAccessibilityService) {
        if (pending?.isActive == true) return
        pending = scope.launch {
            delay(throttleMs)
            runCatching { UiDriver.structuralHash(svc) }.getOrNull()?.let { _hash.value = it }
        }
    }
}
