package com.sanctum.tower

import android.app.Application
import android.app.UiModeManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.content.ContextCompat
import androidx.core.content.getSystemService
import com.sanctum.tower.app.AppManager
import com.sanctum.tower.app.HailData
import com.sanctum.tower.receiver.PackageRemovedReceiver
import com.sanctum.tower.scanner.TrackerDatabase
import com.sanctum.tower.services.AutoFreezeService
import com.sanctum.tower.shield.BlocklistManager
import com.sanctum.tower.shield.ShieldUpdateWorker
import com.sanctum.tower.utils.CrashLogger
import com.sanctum.tower.utils.HDhizuku
import com.sanctum.tower.utils.HDaemon
import com.sanctum.tower.utils.HTarget
import org.lsposed.hiddenapibypass.HiddenApiBypass

class HailApp : Application() {
    override fun onCreate() {
        super.onCreate()
        app = this
        CrashLogger.install(this)
        TrackerDatabase.preloadAsync(this)
        BlocklistManager.get(this).preloadAsync()
        ShieldUpdateWorker.syncSchedule(this)
        if (HTarget.P) runCatching { HiddenApiBypass.setHiddenApiExemptions("") }
        HDaemon.registerBinderListeners()
        registerPackageRemovedReceiver()
        // DirtyDataUpdater.update(app)
        if (!HTarget.S) runCatching { setAppTheme(HailData.appTheme) }
        if (HailData.workingMode.startsWith(HailData.DHIZUKU)) runCatching { HDhizuku.init() }
        runCatching { com.sanctum.tower.frulink.network.FruLinkManager.ensureStarted(this) }
    }

    private fun registerPackageRemovedReceiver() {
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_PACKAGE_REMOVED)
            addAction(Intent.ACTION_PACKAGE_FULLY_REMOVED)
            addAction(Intent.ACTION_PACKAGE_ADDED)
            addAction(Intent.ACTION_PACKAGE_CHANGED)
            addDataScheme("package")
        }
        ContextCompat.registerReceiver(
            this,
            PackageRemovedReceiver(),
            filter,
            ContextCompat.RECEIVER_EXPORTED
        )
    }

    fun setAutoFreezeService(autoFreezeAfterLock: Boolean = HailData.autoFreezeAfterLock, context: Context = app) {
        val start = autoFreezeAfterLock && HailData.checkedList.any {
            it.packageName != packageName && it.applicationInfo != null && !AppManager.isAppFrozen(it.packageName) && !it.whitelisted
        }
        val intent = Intent(app, AutoFreezeService::class.java)
        if (start) {
            setAutoFreezeServiceEnabled(true)
            ContextCompat.startForegroundService(context, intent)
        } else {
            stopService(intent)
            setAutoFreezeServiceEnabled(false)
        }
    }

    fun setAutoFreezeServiceEnabled(enabled: Boolean) {
        packageManager.setComponentEnabledSetting(
            ComponentName(app, AutoFreezeService::class.java),
            if (enabled) PackageManager.COMPONENT_ENABLED_STATE_ENABLED else PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
            PackageManager.DONT_KILL_APP
        )
    }

    fun setAppTheme(theme: String) {
        if (HTarget.S) getSystemService<UiModeManager>()?.setApplicationNightMode(
            when (theme) {
                HailData.THEME_LIGHT -> UiModeManager.MODE_NIGHT_NO
                HailData.THEME_DARK -> UiModeManager.MODE_NIGHT_YES
                else -> UiModeManager.MODE_NIGHT_AUTO
            }
        )
        else AppCompatDelegate.setDefaultNightMode(
            when (theme) {
                HailData.THEME_LIGHT -> AppCompatDelegate.MODE_NIGHT_NO
                HailData.THEME_DARK -> AppCompatDelegate.MODE_NIGHT_YES
                else -> AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM
            }
        )
    }


    companion object {
        lateinit var app: HailApp private set
    }
}