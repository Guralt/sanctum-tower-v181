package com.sanctum.tower.work

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.sanctum.tower.app.HailData
import com.sanctum.tower.rules.RulesController
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import rikka.shizuku.Shizuku

class BootRulesWorker(
    context: Context,
    params: WorkerParameters
) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        if (!HailData.autoReapplyRules) {
            return@withContext Result.success()
        }
        if (HailData.workingMode.startsWith(HailData.SHIZUKU)) {
            repeat(3) {
                if (runCatching { Shizuku.pingBinder() }.getOrDefault(false)) return@repeat
                delay(1000L)
            }
        }
        runCatching {
            RulesController.reapplyAllRules(applicationContext)
        }
        Result.success()
    }
}
