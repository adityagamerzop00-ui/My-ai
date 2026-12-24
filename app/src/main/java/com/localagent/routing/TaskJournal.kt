package com.localagent.routing

import android.content.Context
import com.localagent.log.FridayLog

/**
 * Persists the not-yet-done tail of a touch sequence (0.6.0) so an interrupted sequence —
 * missing label, refused tap, app hiccup, process death — can be resumed from exactly the
 * failed step with "continue / aage badhao" instead of starting over. Only the remaining
 * steps are stored; a journal older than 24h is discarded rather than resurrected.
 */
class TaskJournal(ctx: Context) {
    private val prefs = ctx.applicationContext.getSharedPreferences("friday_task_journal", Context.MODE_PRIVATE)

    data class Pending(val steps: List<UiStep>, val done: Int, val total: Int, val savedAt: Long)

    fun save(remaining: List<UiStep>, done: Int, total: Int) {
        if (remaining.isEmpty()) { clear(); return }
        prefs.edit()
            .putString("steps", UiStepCodec.encode(remaining))
            .putInt("done", done).putInt("total", total)
            .putLong("at", System.currentTimeMillis())
            .apply()
    }

    fun load(): Pending? {
        val steps = UiStepCodec.decode(prefs.getString("steps", null))
        if (steps.isEmpty()) return null
        val at = prefs.getLong("at", 0L)
        if (at == 0L || System.currentTimeMillis() - at > MAX_AGE_MS) {
            FridayLog.i("PARSE", "task journal stale (${(System.currentTimeMillis() - at) / 3600_000}h old) — discarded")
            clear(); return null
        }
        return Pending(steps, prefs.getInt("done", 0), prefs.getInt("total", steps.size), at)
    }

    fun hasPending(): Boolean = load() != null

    fun clear() { prefs.edit().clear().apply() }

    private companion object { const val MAX_AGE_MS = 24L * 3600 * 1000 }
}
