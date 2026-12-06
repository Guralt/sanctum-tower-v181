package com.sanctum.tower.utils

import android.app.ActivityManager
import android.app.AppOpsManager
import android.content.ComponentName
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.os.Build
import androidx.annotation.RequiresApi
import androidx.core.content.getSystemService
import com.sanctum.tower.HailApp.Companion.app
import org.lsposed.hiddenapibypass.HiddenApiBypass
import java.lang.reflect.Field

object HPackages {
    val myUserId get() = android.os.Process.myUserHandle().hashCode()

    private val privateFlagsField: Field? by lazy {
        runCatching {
            ApplicationInfo::class.java.getField("privateFlags").apply { isAccessible = true }
        }.getOrNull()
    }

    fun packageUri(packageName: String) = "package:$packageName"

    @RequiresApi(Build.VERSION_CODES.N)
    fun packageUid(packageName: String) = if (HTarget.T) app.packageManager.getPackageUid(
        packageName, PackageManager.PackageInfoFlags.of(PackageManager.MATCH_UNINSTALLED_PACKAGES.toLong())
    ) else app.packageManager.getPackageUid(packageName, PackageManager.MATCH_UNINSTALLED_PACKAGES)

    fun getInstalledApplications(flags: Int = if (HTarget.N) PackageManager.MATCH_UNINSTALLED_PACKAGES else 8192): List<ApplicationInfo> =
        if (HTarget.T) app.packageManager.getInstalledApplications(
            PackageManager.ApplicationInfoFlags.of(flags.toLong())
        )
        else app.packageManager.getInstalledApplications(flags)

    fun getInstalledPackages(flags: Int = if (HTarget.N) PackageManager.MATCH_UNINSTALLED_PACKAGES else 8192): List<PackageInfo> =
        runCatching {
            if (HTarget.T) app.packageManager.getInstalledPackages(
                PackageManager.PackageInfoFlags.of(flags.toLong())
            )
            else @Suppress("DEPRECATION") app.packageManager.getInstalledPackages(flags)
        }.getOrDefault(emptyList())

    fun getUnhiddenPackageInfoOrNull(
        packageName: String, flags: Int = if (HTarget.N) PackageManager.MATCH_UNINSTALLED_PACKAGES else 8192
    ) = runCatching {
        if (HTarget.T) app.packageManager.getPackageInfo(
            packageName, PackageManager.PackageInfoFlags.of(flags.toLong())
        )
        else app.packageManager.getPackageInfo(packageName, flags)
    }.getOrNull()

    fun getApplicationInfoOrNull(
        packageName: String, flags: Int = if (HTarget.N) PackageManager.MATCH_UNINSTALLED_PACKAGES else 8192
    ) = runCatching {
        if (HTarget.T) app.packageManager.getApplicationInfo(
            packageName, PackageManager.ApplicationInfoFlags.of(flags.toLong())
        )
        else app.packageManager.getApplicationInfo(packageName, flags)
    }.getOrNull()

    fun getPlainApplicationInfoOrNull(packageName: String): ApplicationInfo? = runCatching {
        if (HTarget.T) app.packageManager.getApplicationInfo(
            packageName, PackageManager.ApplicationInfoFlags.of(0L)
        )
        else app.packageManager.getApplicationInfo(packageName, 0)
    }.getOrNull()

    fun isPackageTrulyGone(info: ApplicationInfo): Boolean {
        if (getPlainApplicationInfoOrNull(info.packageName) != null) return false
        if (isAppHidden(info)) return false
        val isSystem = (info.flags and ApplicationInfo.FLAG_SYSTEM) != 0
        return !isSystem
    }

    fun isPackageTrulyGone(packageName: String): Boolean {
        if (getPlainApplicationInfoOrNull(packageName) != null) return false
        val info = getApplicationInfoOrNull(packageName) ?: return true
        if (isAppHidden(info)) return false
        val isSystem = (info.flags and ApplicationInfo.FLAG_SYSTEM) != 0
        return !isSystem
    }

    fun getInstalledApplicationsPruned(): List<ApplicationInfo> =
        getInstalledApplications().filterNot(::isPackageTrulyGone)

    fun isAppDisabled(info: ApplicationInfo): Boolean = !info.enabled

    fun isAppDisabled(packageName: String): Boolean =
        getApplicationInfoOrNull(packageName)?.let(::isAppDisabled) ?: false

    fun isAppHidden(info: ApplicationInfo): Boolean = runCatching {
        ((privateFlagsField?.get(info) as? Int) ?: 0) and 1 == 1
    }.getOrDefault(false)

    fun isAppHidden(packageName: String): Boolean =
        getApplicationInfoOrNull(packageName)?.let(::isAppHidden) ?: false

    fun isAppStopped(info: ApplicationInfo): Boolean =
        info.flags and ApplicationInfo.FLAG_STOPPED == ApplicationInfo.FLAG_STOPPED

    fun isAppStopped(packageName: String): Boolean =
        getApplicationInfoOrNull(packageName)?.let(::isAppStopped) ?: false

    fun isAppSuspended(info: ApplicationInfo): Boolean =
        HTarget.N && info.flags and ApplicationInfo.FLAG_SUSPENDED == ApplicationInfo.FLAG_SUSPENDED

    fun isAppSuspended(packageName: String): Boolean =
        getApplicationInfoOrNull(packageName)?.let(::isAppSuspended) ?: false

    fun isAppUninstalled(info: ApplicationInfo): Boolean =
        info.flags and ApplicationInfo.FLAG_INSTALLED != ApplicationInfo.FLAG_INSTALLED

    fun isAppUninstalled(packageName: String): Boolean =
        getApplicationInfoOrNull(packageName)?.let(::isAppUninstalled) ?: true

    fun isPrivilegedApp(packageName: String): Boolean = getApplicationInfoOrNull(packageName)?.let {
        runCatching {
            ((privateFlagsField?.get(it) as? Int) ?: 0) and 8 == 8
        }.getOrDefault(false)
    } ?: false

    fun canUninstallNormally(packageName: String): Boolean =
        getApplicationInfoOrNull(packageName)?.sourceDir?.startsWith("/data") ?: false

    fun forceStopApp(packageName: String): Boolean = runCatching {
        val am = app.getSystemService<ActivityManager>() ?: return false
        if (HTarget.P) HiddenApiBypass.invoke(am::class.java, am, "forceStopPackage", packageName)
        else am::class.java.getMethod("forceStopPackage", String::class.java).invoke(am, packageName)
        true
    }.getOrElse {
        HLog.e(it)
        false
    }

    fun setAppDisabled(packageName: String, disabled: Boolean): Boolean {
        getApplicationInfoOrNull(packageName) ?: return false
        if (disabled) forceStopApp(packageName)
        runCatching {
            val newState = when {
                !disabled -> PackageManager.COMPONENT_ENABLED_STATE_ENABLED
                else -> PackageManager.COMPONENT_ENABLED_STATE_DISABLED
            }
            app.packageManager.setApplicationEnabledSetting(packageName, newState, 0)
        }.onFailure {
            HLog.e(it)
        }
        return isAppDisabled(packageName) == disabled
    }

    fun setAppOpMode(packageName: String, opName: String, mode: Int): Boolean = runCatching {
        val appOps = app.getSystemService<AppOpsManager>() ?: return false
        val uid = getApplicationInfoOrNull(packageName)?.uid ?: return false
        if (HTarget.P) {
            HiddenApiBypass.invoke(
                appOps::class.java,
                appOps,
                "setMode",
                opName,
                uid,
                packageName,
                mode
            )
        } else {
            appOps::class.java.getMethod(
                "setMode",
                String::class.java,
                Int::class.javaPrimitiveType,
                String::class.java,
                Int::class.javaPrimitiveType
            ).invoke(appOps, opName, uid, packageName, mode)
        }
        true
    }.getOrElse {
        HLog.e(it)
        false
    }

    @RequiresApi(Build.VERSION_CODES.P)
    fun setAppRestricted(packageName: String, restricted: Boolean): Boolean =
        setAppOpMode(
            packageName,
            "android:run_any_in_background",
            if (restricted) AppOpsManager.MODE_IGNORED else AppOpsManager.MODE_ALLOWED
        )

    fun getComponentEnabledSetting(packageName: String, className: String): Int = runCatching {
        app.packageManager.getComponentEnabledSetting(ComponentName(packageName, className))
    }.getOrDefault(PackageManager.COMPONENT_ENABLED_STATE_DEFAULT)

    fun setComponentEnabledSetting(packageName: String, className: String, newState: Int): Boolean = runCatching {
        app.packageManager.setComponentEnabledSetting(
            ComponentName(packageName, className),
            newState,
            PackageManager.DONT_KILL_APP
        )
        true
    }.getOrElse {
        HLog.e(it)
        false
    }
}