package com.sanctum.tower.receiver

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.sanctum.tower.HailApp.Companion.app
import com.sanctum.tower.app.DirtyDataUpdater
import com.sanctum.tower.app.HailData
import com.sanctum.tower.ui.apps.AppsViewModel
import com.sanctum.tower.utils.HPackages

class PackageRemovedReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            Intent.ACTION_PACKAGE_REMOVED,
            Intent.ACTION_PACKAGE_FULLY_REMOVED,
            Intent.ACTION_PACKAGE_ADDED,
            Intent.ACTION_PACKAGE_CHANGED -> {
                AppsViewModel.invalidateCache()
                DirtyDataUpdater.update(context.applicationContext)
                val packageName = intent.data?.schemeSpecificPart
                val replacing = intent.getBooleanExtra(Intent.EXTRA_REPLACING, false)
                if (!replacing && !packageName.isNullOrEmpty() &&
                    (intent.action == Intent.ACTION_PACKAGE_REMOVED ||
                        intent.action == Intent.ACTION_PACKAGE_FULLY_REMOVED) &&
                    HPackages.isPackageTrulyGone(packageName)
                ) {
                    runCatching {
                        HailData.removeCheckedApp(packageName)
                        app.setAutoFreezeService()
                    }
                }
            }
        }
    }
}
