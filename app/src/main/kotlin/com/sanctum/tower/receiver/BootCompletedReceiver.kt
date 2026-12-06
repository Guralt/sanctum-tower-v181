package com.sanctum.tower.receiver

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import com.sanctum.tower.app.HailData
import com.sanctum.tower.work.BootRulesWorker

class BootCompletedReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        if (intent?.action != Intent.ACTION_BOOT_COMPLETED) return
        if (!HailData.autoReapplyRules) return
        WorkManager.getInstance(context.applicationContext).enqueueUniqueWork(
            WORK_NAME,
            ExistingWorkPolicy.REPLACE,
            OneTimeWorkRequestBuilder<BootRulesWorker>().build()
        )
    }

    companion object {
        private const val WORK_NAME = "sanctum_boot_reapply_rules"
    }
}
