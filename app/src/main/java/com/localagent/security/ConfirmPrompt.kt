package com.localagent.security

import com.localagent.intent.Action
import com.localagent.log.FridayLog
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

/**
 * Pending yes/no prompt (voice or on-screen buttons). Risk comes from [ConfirmationGate.classify]; every destructive action (delete, uninstall, cancel, send, call) waits here for an explicit yes, spoken or tapped.
 * One request at a time; a new one replaces the old. Requests expire after [TTL_MS].
 */
object ConfirmPrompt {
    /** CLOUD (0.6.1): consent to send one question to the cloud; a plain yes, never a voice match or a tap. */
    enum class Kind { DELETE, UNINSTALL, CANCEL, SEND, CALL, OTHER, CLOUD }

    /** Kinds whose spoken "yes" needs the voice match when a voiceprint is enrolled. */
    fun needsVoiceMatch(kind: Kind): Boolean = kind != Kind.CLOUD

    class Request(val id: Long, val kind: Kind, val summary: String, val createdAt: Long, internal val onYes: suspend () -> String?)

    private const val TTL_MS = 60_000L
    private var nextId = 1L
    private val _pending = MutableStateFlow<Request?>(null)
    /** For the UI: show Yes / No while this is non-null. */
    val pending: StateFlow<Request?> = _pending
    /** Speaks a reply produced by a UI approval (set by the service to the voice loop). */
    @Volatile var announcer: ((String) -> Unit)? = null
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private val DESTRUCTIVE = Regex("(?i)\\b(delete|remove|erase|clear all|wipe|uninstall|cancel|unsubscribe|send|post|publish|pay|transfer|forward|reset|factory|format|block|report)\\b" +
        "|हटाओ|डिलीट|मिटा|भेज|कैंसल|रद्द")

    /** Kind for a free-text label or verb ("Delete", "Send message"), or null when it is not destructive. */
    fun classifyLabel(label: String?): Kind? {
        val l = label?.trim().orEmpty()
        if (l.isEmpty() || (ConfirmationGate.classifyText(l) == ConfirmationGate.Level.NONE && !DESTRUCTIVE.containsMatchIn(l))) return null
        val low = l.lowercase()
        return when {
            "uninstall" in low -> Kind.UNINSTALL
            "cancel" in low || "unsubscribe" in low || "कैंसल" in l || "रद्द" in l -> Kind.CANCEL
            "send" in low || "post" in low || "publish" in low || "forward" in low || "भेज" in l -> Kind.SEND
            "delete" in low || "remove" in low || "erase" in low || "wipe" in low || "clear" in low || "हटा" in l || "डिलीट" in l || "मिटा" in l -> Kind.DELETE
            else -> Kind.OTHER
        }
    }

    fun classify(a: Action, transcript: String = ""): Kind? = when {
        ConfirmationGate.classify(a, transcript) == ConfirmationGate.Level.NONE -> null
        a is Action.SendMessage -> Kind.SEND
        a is Action.Call -> Kind.CALL
        else -> classifyLabel(transcript) ?: Kind.OTHER
    }

    /** Park [onYes] until the user answers. Returns the request so the caller can phrase the question. */
    fun ask(kind: Kind, summary: String, onYes: suspend () -> String?): Request {
        val r = synchronized(this) { Request(nextId++, kind, summary, System.currentTimeMillis(), onYes) }
        _pending.value = r
        FridayLog.i("GATE", "waiting for yes: $kind \"$summary\"")
        return r
    }

    /** The open request, or null (expired requests are dropped here). */
    fun current(): Request? {
        val r = _pending.value ?: return null
        if (System.currentTimeMillis() - r.createdAt > TTL_MS) { _pending.compareAndSet(r, null); FridayLog.i("GATE", "request expired"); return null }
        return r
    }

    /** Run the approved action. */
    suspend fun approve(via: String): String? {
        val r = current() ?: return null
        if (!_pending.compareAndSet(r, null)) return null
        FridayLog.i("GATE", "approved by $via: ${r.kind}")
        return r.onYes()
    }

    fun cancel(via: String) {
        _pending.value?.let { FridayLog.i("GATE", "declined by $via: ${it.kind}") }
        _pending.value = null
    }

    /** Yes / No buttons on screen. The result is spoken through [announcer]. */
    fun answerFromUi(yes: Boolean) {
        if (!yes) { cancel("ui"); announcer?.invoke("Okay, cancelled."); return }
        scope.launch {
            val reply = runCatching { approve("ui") }.getOrElse { FridayLog.e("GATE", "approved action failed", it); "That didn't work." }
            reply?.let { announcer?.invoke(it) }
        }
    }
}
