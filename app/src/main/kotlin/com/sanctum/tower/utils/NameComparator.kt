package com.sanctum.tower.utils

import android.content.pm.ApplicationInfo
import com.sanctum.tower.HailApp.Companion.app
import com.sanctum.tower.app.AppInfo
import java.text.Collator

object NameComparator : Comparator<Any> {
    private val c = Collator.getInstance()
    override fun compare(a: Any, b: Any): Int = when {
        a is ApplicationInfo && b is ApplicationInfo -> c.compare(
            AppIconCache.getLabel(a, app.packageManager),
            AppIconCache.getLabel(b, app.packageManager)
        )
        a is AppInfo && b is AppInfo -> when {
            a.pinned && !b.pinned -> -1
            b.pinned && !a.pinned -> 1
            else -> c.compare(a.name, b.name)
        }
        else -> 0
    }
}