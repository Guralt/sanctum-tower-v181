package com.sanctum.tower.app

import android.content.pm.ApplicationInfo
import com.sanctum.tower.HailApp.Companion.app
import com.sanctum.tower.utils.AppIconCache
import com.sanctum.tower.utils.HPackages

class AppInfo(
    val packageName: String,
    var pinned: Boolean = false,
    var whitelisted: Boolean = false,
    val tagIdList: MutableList<Int> = mutableListOf(0)
) {
    enum class State { NOT_FOUND, UNFROZEN, FROZEN }

    val applicationInfo: ApplicationInfo? get() = HPackages.getApplicationInfoOrNull(packageName)
    val name: CharSequence
        get() = applicationInfo?.let { AppIconCache.getLabel(it, app.packageManager) } ?: packageName
    val state: State
        get() {
            val info = applicationInfo ?: return State.NOT_FOUND
            return if (AppManager.isAppFrozen(info)) State.FROZEN else State.UNFROZEN
        }

    override fun equals(other: Any?): Boolean = other is AppInfo && other.packageName == packageName
    override fun hashCode(): Int = packageName.hashCode()
}