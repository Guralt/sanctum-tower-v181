package com.sanctum.tower.shield

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import java.util.concurrent.TimeUnit

class ShieldUpdateWorker(
    appContext: Context,
    workerParams: WorkerParameters
) : CoroutineWorker(appContext, workerParams) {

    override suspend fun doWork(): Result {
        val outcome = BlocklistManager.get(applicationContext).downloadAllLists()
        return if (outcome.isSuccess) Result.success() else Result.retry()
    }

    companion object {
        private const val UNIQUE_WORK_NAME = "mirage_shield_blocklist_sync"

        fun syncSchedule(context: Context) {
            val appCtx = context.applicationContext
            val vault = ShieldVault.get(appCtx)
            val workManager = runCatching { WorkManager.getInstance(appCtx) }.getOrNull() ?: return

            if (!vault.getMode().isEnabled) {
                workManager.cancelUniqueWork(UNIQUE_WORK_NAME)
                if (vault.getScheduledIntervalDays() != -1) {
                    vault.setScheduledIntervalDays(-1)
                }
                return
            }

            val intervalDays = vault.getUpdateIntervalDays().coerceIn(1, 7)
            val prevScheduled = vault.getScheduledIntervalDays()
            val policy = if (prevScheduled == intervalDays) {
                ExistingPeriodicWorkPolicy.KEEP
            } else {
                ExistingPeriodicWorkPolicy.UPDATE
            }

            val constraints = Constraints.Builder()
                .setRequiredNetworkType(NetworkType.CONNECTED)
                .build()

            val request = PeriodicWorkRequestBuilder<ShieldUpdateWorker>(intervalDays.toLong(), TimeUnit.DAYS)
                .setConstraints(constraints)
                .build()

            workManager.enqueueUniquePeriodicWork(
                UNIQUE_WORK_NAME,
                policy,
                request
            )
            vault.setScheduledIntervalDays(intervalDays)
        }
    }
}
