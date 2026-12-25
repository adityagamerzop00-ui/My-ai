package com.localagent.exec

import android.content.Context
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.workDataOf
import com.localagent.app.ScheduledTaskWorker
import com.localagent.log.FridayLog
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID
import java.util.concurrent.TimeUnit

/**
 * Scheduled voice commands (0.6.0): persisted entries, one one-time WorkManager job each.
 * When a job fires, [ScheduledTaskWorker] removes the entry and starts AgentService with the
 * command, so it runs through the exact same pipeline as a spoken command — locally, on time,
 * even if Friday was idle. Entries survive reboots via SharedPreferences + WorkManager reschedule.
 */
object ScheduleStore {
    data class Entry(val id: String, val atMillis: Long, val command: String, val label: String)

    private fun prefs(ctx: Context) = ctx.applicationContext.getSharedPreferences("friday_schedule", Context.MODE_PRIVATE)

    @Synchronized
    fun all(ctx: Context): List<Entry> {
        val raw = prefs(ctx).getString("entries", null) ?: return emptyList()
        val arr = runCatching { JSONArray(raw) }.getOrNull() ?: return emptyList()
        val out = mutableListOf<Entry>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            out += Entry(o.optString("id"), o.optLong("at"), o.optString("cmd"), o.optString("label"))
        }
        return out
    }

    @Synchronized
    private fun save(ctx: Context, list: List<Entry>) {
        val arr = JSONArray()
        list.forEach { arr.put(JSONObject().put("id", it.id).put("at", it.atMillis).put("cmd", it.command).put("label", it.label)) }
        prefs(ctx).edit().putString("entries", arr.toString()).apply()
    }

    @Synchronized
    fun put(ctx: Context, e: Entry) = save(ctx, all(ctx).filter { it.id != e.id } + e)

    /** Removes and returns the entry (one-shot semantics when the job fires). */
    @Synchronized
    fun remove(ctx: Context, id: String): Entry? {
        val list = all(ctx)
        val hit = list.firstOrNull { it.id == id } ?: return null
        save(ctx, list.filter { it.id != id })
        return hit
    }

    fun enqueue(ctx: Context, e: Entry) {
        val delayMs = (e.atMillis - System.currentTimeMillis()).coerceAtLeast(0)
        val req = OneTimeWorkRequestBuilder<ScheduledTaskWorker>()
            .setInitialDelay(delayMs, TimeUnit.MILLISECONDS)
            .setInputData(workDataOf("id" to e.id))
            .addTag("friday_schedule")
            .build()
        WorkManager.getInstance(ctx.applicationContext)
            .enqueueUniqueWork("sched-" + e.id, ExistingWorkPolicy.REPLACE, req)
    }

    /** Create + persist + enqueue. Returns the stored entry. */
    fun schedule(ctx: Context, atMillis: Long, command: String, label: String): Entry {
        val e = Entry(UUID.randomUUID().toString(), atMillis, command, label)
        put(ctx, e); enqueue(ctx, e)
        FridayLog.i("SCHED", "scheduled \"${e.command}\" for $atMillis (id ${e.id.take(8)})")
        return e
    }

    /** Cancel by id/label/command substring (blank label = all). Returns how many were cancelled. */
    fun cancel(ctx: Context, label: String): Int {
        val hits = if (label.isBlank()) all(ctx)
        else all(ctx).filter { it.label.contains(label, true) || it.command.contains(label, true) || it.id.startsWith(label) }
        hits.forEach {
            remove(ctx, it.id)
            runCatching { WorkManager.getInstance(ctx.applicationContext).cancelUniqueWork("sched-" + it.id) }
        }
        if (hits.isNotEmpty()) FridayLog.i("SCHED", "cancelled ${hits.size} scheduled task(s) matching \"$label\"")
        return hits.size
    }
}
