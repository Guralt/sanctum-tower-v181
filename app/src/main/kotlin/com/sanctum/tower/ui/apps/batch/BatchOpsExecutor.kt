package com.sanctum.tower.ui.apps.batch

import android.content.Context
import android.content.pm.ApplicationInfo
import com.sanctum.tower.BuildConfig
import com.sanctum.tower.app.AppInfo
import com.sanctum.tower.app.AppManager
import com.sanctum.tower.app.DirtyDataUpdater
import com.sanctum.tower.app.HailData
import com.sanctum.tower.ui.apps.AppsViewModel
import com.sanctum.tower.utils.AppIconCache
import com.sanctum.tower.utils.HPackages
import com.sanctum.tower.utils.HShizuku
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

object BatchOpsExecutor {
    private val batchMutex = Mutex()

    suspend fun execute(
        context: Context,
        action: BatchActionType,
        targets: List<ApplicationInfo>,
        onProgress: suspend (BatchProgress) -> Unit
    ): BatchResult = batchMutex.withLock {
        val appContext = context.applicationContext
        if (action == BatchActionType.FREEZE || action == BatchActionType.UNFREEZE) {
            if (HailData.workingMode == HailData.MODE_DEFAULT) {
                return@withLock BatchResult(
                    action = action,
                    total = 0,
                    succeeded = 0,
                    failed = 0,
                    requiresWorkingMode = true
                )
            }
            if (HailData.workingMode.startsWith(HailData.SHIZUKU) && !HShizuku.isReady) {
                return@withLock BatchResult(
                    action = action,
                    total = 0,
                    succeeded = 0,
                    failed = 0,
                    shizukuUnavailableReason = HShizuku.getUnavailableReason(appContext)
                )
            }
            if (HailData.workingMode == HailData.MODE_SHIZUKU_HIDE &&
                !runCatching { HShizuku.isRoot }.getOrDefault(false)
            ) {
                return@withLock BatchResult(
                    action = action,
                    total = 0,
                    succeeded = 0,
                    failed = 0,
                    shizukuRootRequired = true
                )
            }
        }

        if ((action == BatchActionType.UNINSTALL || action == BatchActionType.REINSTALL) &&
            HailData.workingMode.startsWith(HailData.SHIZUKU) &&
            !HShizuku.isReady
        ) {
            return@withLock BatchResult(
                action = action,
                total = 0,
                succeeded = 0,
                failed = 0,
                shizukuUnavailableReason = HShizuku.getUnavailableReason(appContext)
            )
        }

        val skippedSelf = targets.any { it.packageName == BuildConfig.APPLICATION_ID }
        val nonSelfTargets = targets.filter { it.packageName != BuildConfig.APPLICATION_ID }
        val pm = appContext.packageManager

        withContext(Dispatchers.IO) {
            val effectiveTargets = when (action) {
                BatchActionType.FREEZE -> nonSelfTargets.filter { !AppManager.isAppFrozen(it) }
                BatchActionType.UNFREEZE -> nonSelfTargets.filter { AppManager.isAppFrozen(it) }
                BatchActionType.UNINSTALL -> nonSelfTargets.filter { !HPackages.isAppUninstalled(it) }
                BatchActionType.REINSTALL -> nonSelfTargets.filter { HPackages.isAppUninstalled(it) }
            }
            val total = effectiveTargets.size
            if (total == 0) {
                return@withContext BatchResult(
                    action = action,
                    total = 0,
                    succeeded = 0,
                    failed = 0,
                    skippedSelf = skippedSelf
                )
            }

            var succeeded = 0
            var failed = 0
            try {
                effectiveTargets.forEachIndexed { index, info ->
                    val label = AppIconCache.getLabel(info, pm)
                    onProgress(BatchProgress(action, index + 1, total, label))

                    val ok = when (action) {
                        BatchActionType.FREEZE -> {
                            AppManager.setListFrozen(true, AppInfo(info.packageName)) != null
                        }

                        BatchActionType.UNFREEZE -> {
                            AppManager.setListFrozen(false, AppInfo(info.packageName)) != null
                        }

                        BatchActionType.UNINSTALL -> {
                            AppManager.uninstallApp(info.packageName)
                        }

                        BatchActionType.REINSTALL -> {
                            AppManager.reinstallApp(info.packageName)
                        }
                    }
                    if (ok) succeeded++ else failed++
                }
            } finally {
                HailData.pruneGoneCheckedApps()
                DirtyDataUpdater.update(appContext)
                AppsViewModel.invalidateCache()
            }

            BatchResult(
                action = action,
                total = total,
                succeeded = succeeded,
                failed = failed,
                skippedSelf = skippedSelf
            )
        }
    }
}
