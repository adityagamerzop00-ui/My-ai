package com.localagent.memory

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import androidx.core.app.NotificationCompat
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.localagent.R
import com.localagent.app.FridayCore
import com.localagent.log.FridayLog
import java.util.concurrent.TimeUnit

/** Background consolidation: dedupe (cosine > 0.92), prune stale episodes, refresh knowledge. */
class ConsolidationWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {
    override suspend fun doWork(): Result = runCatching {
        FridayLog.init(applicationContext)
        val core = FridayCore.get(applicationContext)
        if (!core.features.current.memory) return Result.success()
        core.memory.consolidate()
        core.syncKnowledge()
        Result.success()
    }.getOrElse { FridayLog.e("MEM", "consolidation failed", it); Result.retry() }
}

/** Hourly: if the user usually does something at this hour, suggest it in a quiet notification. */
class HabitSuggestionWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {
    override suspend fun doWork(): Result = runCatching {
        val core = FridayCore.get(applicationContext)
        if (!core.features.current.habitSuggestions) return Result.success()
        val s = core.habits.suggest().firstOrNull() ?: return Result.success()
        val nm = applicationContext.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel("habits", "Suggestions", NotificationManager.IMPORTANCE_LOW))
        nm.notify(2, NotificationCompat.Builder(applicationContext, "habits")
            .setSmallIcon(R.drawable.ic_stat_friday).setContentTitle("Friday")
            .setContentText("You usually do this around now: ${s.label}. Say \"Friday, ${s.label.lowercase()}\".")
            .setAutoCancel(true).build())
        FridayLog.i("MEM", "habit suggestion: ${s.label} (${s.count}x at this hour)")
        Result.success()
    }.getOrElse { Result.success() }
}

object MemoryScheduler {
    fun apply(ctx: Context, memoryOn: Boolean, suggestionsOn: Boolean) {
        val wm = WorkManager.getInstance(ctx)
        if (memoryOn) wm.enqueueUniquePeriodicWork("friday-consolidate", ExistingPeriodicWorkPolicy.KEEP,
            PeriodicWorkRequestBuilder<ConsolidationWorker>(6, TimeUnit.HOURS)
                .setConstraints(Constraints.Builder().setRequiresBatteryNotLow(true).build()).build())
        else wm.cancelUniqueWork("friday-consolidate")
        if (suggestionsOn) wm.enqueueUniquePeriodicWork("friday-habits", ExistingPeriodicWorkPolicy.KEEP,
            PeriodicWorkRequestBuilder<HabitSuggestionWorker>(1, TimeUnit.HOURS).build())
        else wm.cancelUniqueWork("friday-habits")
    }
}
