package com.localagent.sync

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.localagent.app.FridayCore
import com.localagent.log.FridayLog
import java.util.concurrent.TimeUnit

/** Daily encrypted backup (local, plus Drive when an account is connected). */
class SyncWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {
    override suspend fun doWork(): Result = runCatching {
        FridayLog.init(applicationContext)
        val core = FridayCore.get(applicationContext)
        if (!core.features.current.autoBackup) return Result.success()
        FridayLog.i("SYNC", "scheduled backup: ${core.backupNow()}")
        Result.success()
    }.getOrElse { FridayLog.e("SYNC", "scheduled backup failed", it); Result.retry() }

    companion object {
        fun schedule(ctx: Context, on: Boolean) {
            val wm = WorkManager.getInstance(ctx)
            if (!on) { wm.cancelUniqueWork("friday-backup"); return }
            wm.enqueueUniquePeriodicWork("friday-backup", ExistingPeriodicWorkPolicy.KEEP,
                PeriodicWorkRequestBuilder<SyncWorker>(24, TimeUnit.HOURS)
                    .setConstraints(Constraints.Builder().setRequiresBatteryNotLow(true).setRequiresStorageNotLow(true).build()).build())
        }
    }
}
