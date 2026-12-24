package com.localagent.app

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.localagent.R
import com.localagent.exec.ScheduleStore
import com.localagent.log.FridayLog

/** Intent extra carrying a command for AgentService to run through the normal pipeline. */
const val EXTRA_RUN_COMMAND = "extra_run_command"

/** Small high-visibility alerts (scheduled-task results, watchdog) on their own channel. */
object AlertNotify {
    private const val CHANNEL = "friday_alerts"

    private fun ensure(ctx: Context) {
        ctx.getSystemService(NotificationManager::class.java)
            ?.createNotificationChannel(NotificationChannel(CHANNEL, "Friday alerts", NotificationManager.IMPORTANCE_DEFAULT))
    }

    fun post(ctx: Context, id: Int, title: String, text: String, tap: PendingIntent? = null) {
        ensure(ctx)
        val b = NotificationCompat.Builder(ctx, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_friday)
            .setContentTitle(title).setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setAutoCancel(true)
        if (tap != null) b.setContentIntent(tap)
        runCatching { NotificationManagerCompat.from(ctx).notify(id, b.build()) }
            .onFailure { FridayLog.w("APP", "alert notify failed: ${it.message}") }
    }

    fun cancel(ctx: Context, id: Int) = NotificationManagerCompat.from(ctx).cancel(id)
}

/**
 * Fires a scheduled voice command (0.6.0): removes its store entry and starts AgentService with
 * the command extra, so the run goes through the normal pipeline (and speaks its reply). If
 * Android 12+ refuses the background foreground-service start, a tap-to-run alert is posted
 * instead — tapping is a foreground context, so the start then succeeds.
 */
class ScheduledTaskWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {
    override suspend fun doWork(): Result {
        FridayLog.init(applicationContext)
        val id = inputData.getString("id") ?: return Result.failure()
        val entry = ScheduleStore.remove(applicationContext, id) ?: run {
            FridayLog.i("SCHED", "scheduled entry ${id.take(8)} already gone (cancelled?) — nothing to run")
            return Result.success()
        }
        FridayLog.i("SCHED", "firing scheduled command \"${entry.command}\"")
        val intent = Intent(applicationContext, AgentService::class.java)
            .putExtra(EXTRA_RUN_COMMAND, entry.command)
            .putExtra("scheduled_label", entry.label)
        return runCatching {
            ContextCompat.startForegroundService(applicationContext, intent)
            Result.success()
        }.getOrElse { e ->
            FridayLog.w("SCHED", "service start refused (${e.message}) — posting tap-to-run alert")
            val pi = PendingIntent.getService(applicationContext, entry.id.hashCode(), intent,
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            AlertNotify.post(applicationContext, 9100 + (entry.id.hashCode() and 0xFF),
                "Scheduled task ready", "Tap to run: ${entry.command}", pi)
            Result.success()
        }
    }
}
