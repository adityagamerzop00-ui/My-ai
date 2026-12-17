package com.localagent.exec

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.asCoroutineDispatcher
import java.util.concurrent.Executors

/**
 * Threading model. Nothing in Module D touches the main thread except the accessibility callbacks Android
 * delivers there, which only push into a channel and return.
 *
 *  ui     : one dedicated thread. All AccessibilityNodeInfo reads and actions are serialised here, so two
 *           steps can never drive the screen at once, and slow IPC tree walks never stall the UI.
 *  device : one dedicated thread for intents, torch, settings panels (binder calls that can block for ms).
 *  verify : the screen reader and blocker detection (tree walks, hashing).
 */
object AgentDispatchers {
    val ui: CoroutineDispatcher = Executors.newSingleThreadExecutor { Thread(it, "agent-ui").apply { isDaemon = true } }.asCoroutineDispatcher()
    val device: CoroutineDispatcher = Executors.newSingleThreadExecutor { Thread(it, "agent-device").apply { isDaemon = true } }.asCoroutineDispatcher()
    val verify: CoroutineDispatcher = Executors.newFixedThreadPool(2) { Thread(it, "agent-verify").apply { isDaemon = true } }.asCoroutineDispatcher()
}
