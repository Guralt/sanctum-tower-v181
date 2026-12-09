package com.sanctum.tower.autoclick.permissions

import android.Manifest
import android.app.AppOpsManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Process
import android.provider.Settings
import android.view.accessibility.AccessibilityManager
import androidx.core.content.ContextCompat
import com.sanctum.tower.autoclick.AutoClickLog
import com.sanctum.tower.autoclick.detection.AutoClickProjectionHolder
import com.sanctum.tower.autoclick.service.AutoClickAccessibilityService
import com.sanctum.tower.utils.HTarget
import java.util.Locale

data class OverlayAttachCheck(
    val canDrawOverlays: Boolean,
    val appOpsMode: String,
    val appOpsAllowed: Boolean,
    val vivoFloatState: String,
    val attachable: Boolean
)

data class AutoClickPermissionState(
    val gestureApiSupported: Boolean,
    val accessibilityGranted: Boolean,
    val overlayGranted: Boolean,
    val overlayAttachCheck: OverlayAttachCheck,
    val notificationsGranted: Boolean,
    val projectionGranted: Boolean
) {
    val allRequiredGranted: Boolean
        get() = gestureApiSupported && accessibilityGranted && overlayAttachCheck.attachable

    val missingRequiredCount: Int
        get() = listOf(!accessibilityGranted, !overlayAttachCheck.attachable).count { it }
}

object AutoClickPermissions {

    fun check(context: Context): AutoClickPermissionState {
        val a11y = isAccessibilityEnabled(context)
        val attachCheck = checkOverlayAttachable(context)
        val notif = if (HTarget.T) {
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
        } else {
            true
        }
        val proj = AutoClickProjectionHolder.hasGrant()
        AutoClickLog.d(
            "perm check apiOk=${HTarget.N} a11y=$a11y " +
                "canDrawOverlays=${attachCheck.canDrawOverlays} " +
                "appOps=${attachCheck.appOpsMode} vivoFloat=${attachCheck.vivoFloatState} " +
                "attachable=${attachCheck.attachable} notif=$notif proj=$proj"
        )
        return AutoClickPermissionState(
            gestureApiSupported = HTarget.N,
            accessibilityGranted = a11y,
            overlayGranted = attachCheck.attachable,
            overlayAttachCheck = attachCheck,
            notificationsGranted = notif,
            projectionGranted = proj
        )
    }

    fun isOverlayGranted(context: Context): Boolean = checkOverlayAttachable(context).attachable

    fun checkOverlayAttachable(context: Context): OverlayAttachCheck {
        val canDraw = runCatching { Settings.canDrawOverlays(context) }.getOrDefault(false)
        val rawOpMode = queryOverlayAppOpMode(context)
        val appOpsModeName = when (rawOpMode) {
            AppOpsManager.MODE_ALLOWED -> "MODE_ALLOWED"
            AppOpsManager.MODE_IGNORED -> "MODE_IGNORED"
            AppOpsManager.MODE_ERRORED -> "MODE_ERRORED"
            AppOpsManager.MODE_DEFAULT -> "MODE_DEFAULT"
            else -> "MODE_$rawOpMode"
        }
        val appOpsAllowed = when (rawOpMode) {
            AppOpsManager.MODE_ALLOWED -> true
            AppOpsManager.MODE_DEFAULT -> canDraw
            AppOpsManager.MODE_IGNORED, AppOpsManager.MODE_ERRORED -> false
            else -> canDraw
        }
        val vivoFloatState = queryVivoFloatWindowState(context)
        val attachable = canDraw && appOpsAllowed && vivoFloatState != "denied"
        return OverlayAttachCheck(
            canDrawOverlays = canDraw,
            appOpsMode = appOpsModeName,
            appOpsAllowed = appOpsAllowed,
            vivoFloatState = vivoFloatState,
            attachable = attachable
        )
    }

    private fun queryOverlayAppOpMode(context: Context): Int {
        return runCatching {
            val appOps = context.getSystemService(Context.APP_OPS_SERVICE) as? AppOpsManager
                ?: return AppOpsManager.MODE_DEFAULT
            if (HTarget.Q) {
                appOps.unsafeCheckOpNoThrow(
                    AppOpsManager.OPSTR_SYSTEM_ALERT_WINDOW,
                    Process.myUid(),
                    context.packageName
                )
            } else {
                @Suppress("DEPRECATION")
                appOps.checkOpNoThrow(
                    AppOpsManager.OPSTR_SYSTEM_ALERT_WINDOW,
                    Process.myUid(),
                    context.packageName
                )
            }
        }.getOrDefault(AppOpsManager.MODE_DEFAULT)
    }

    private fun queryVivoFloatWindowState(context: Context): String {
        val brand = "${Build.MANUFACTURER} ${Build.BRAND}".lowercase(Locale.US)
        if (!brand.contains("vivo") && !brand.contains("iqoo")) return "na"
        return runCatching {
            val uri = Uri.parse(
                "content://com.vivo.permissionmanager.provider.permission/float_window_apps"
            )
            context.contentResolver.query(
                uri,
                arrayOf("currentmode"),
                "pkgname=?",
                arrayOf(context.packageName),
                null
            )?.use { cursor ->
                if (cursor.moveToFirst()) {
                    // Vivo permission manager: 0 = allowed, 1 = denied
                    val mode = cursor.getInt(0)
                    if (mode == 0) "allowed" else "denied"
                } else {
                    "na"
                }
            } ?: "na"
        }.getOrDefault("na")
    }

    fun isOemFloatingWindowDevice(): Boolean {
        val brand = "${Build.MANUFACTURER} ${Build.BRAND}".lowercase(Locale.US)
        return brand.contains("vivo") ||
            brand.contains("iqoo") ||
            brand.contains("oppo") ||
            brand.contains("realme") ||
            brand.contains("oneplus")
    }

    fun isAccessibilityEnabled(context: Context): Boolean {
        if (AutoClickAccessibilityService.isRunning()) return true
        return isAccessibilityEnabledInSettings(context)
    }

    fun isAccessibilityEnabledInSettings(context: Context): Boolean {
        val expected = ComponentName(context, AutoClickAccessibilityService::class.java)
        val enabled = Settings.Secure.getString(
            context.contentResolver,
            Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
        ).orEmpty()
        if (enabled.isNotBlank()) {
            val colonSplitter = enabled.split(':')
            val flat = expected.flattenToString()
            val shortFlat = expected.flattenToShortString()
            if (colonSplitter.any { it.equals(flat, ignoreCase = true) || it.equals(shortFlat, ignoreCase = true) }) {
                return true
            }
        }
        val am = context.getSystemService(Context.ACCESSIBILITY_SERVICE) as? AccessibilityManager
        val list = am?.getEnabledAccessibilityServiceList(
            android.accessibilityservice.AccessibilityServiceInfo.FEEDBACK_ALL_MASK
        ).orEmpty()
        return list.any { info ->
            info.resolveInfo?.serviceInfo?.let {
                it.packageName == context.packageName &&
                    it.name == AutoClickAccessibilityService::class.java.name
            } == true
        }
    }

    fun openAccessibilitySettings(context: Context) {
        val intent = Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        runCatching { context.startActivity(intent) }
            .onFailure { AutoClickLog.w("openAccessibilitySettings failed", it) }
    }

    fun openOverlaySettings(context: Context) {
        val intent = Intent(
            Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
            Uri.parse("package:${context.packageName}")
        ).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        runCatching { context.startActivity(intent) }
            .onFailure { AutoClickLog.w("openOverlaySettings failed", it) }
    }

    fun openOemFloatingWindowSettings(context: Context): Boolean {
        val pkg = context.packageName
        val brand = "${Build.MANUFACTURER} ${Build.BRAND}".lowercase(Locale.US)
        val pm = context.packageManager

        val candidates = buildList {
            if (brand.contains("vivo") || brand.contains("iqoo")) {
                add(
                    Intent().setClassName(
                        "com.vivo.permissionmanager",
                        "com.vivo.permissionmanager.activity.SoftPermissionDetailActivity"
                    ).putExtra("packagename", pkg)
                )
                add(
                    Intent().setClassName(
                        "com.vivo.permissionmanager",
                        "com.vivo.permissionmanager.activity.PurviewTabActivity"
                    ).putExtra("packagename", pkg)
                )
                add(
                    Intent("com.iqoo.secure.action.BG_STARTUP_MANAGER")
                        .setPackage("com.iqoo.secure")
                        .putExtra("packagename", pkg)
                )
                add(
                    Intent().setClassName(
                        "com.iqoo.secure",
                        "com.iqoo.secure.ui.phoneoptimize.AddWhiteListActivity"
                    )
                )
            }
            if (brand.contains("oppo") || brand.contains("realme") || brand.contains("oneplus")) {
                add(
                    Intent().setClassName(
                        "com.coloros.safecenter",
                        "com.coloros.safecenter.sysfloatwindow.FloatWindowListActivity"
                    ).putExtra("packageName", pkg)
                )
                add(
                    Intent().setClassName(
                        "com.coloros.safecenter",
                        "com.coloros.safecenter.permission.floatwindow.FloatWindowListActivity"
                    ).putExtra("packageName", pkg)
                )
                add(
                    Intent().setClassName(
                        "com.oppo.safe",
                        "com.oppo.safe.permission.floatwindow.FloatWindowListActivity"
                    ).putExtra("packageName", pkg)
                )
                add(
                    Intent().setClassName(
                        "com.oplus.safecenter",
                        "com.oplus.safecenter.sysfloatwindow.FloatWindowListActivity"
                    ).putExtra("packageName", pkg)
                )
            }
            add(
                Intent(
                    Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    Uri.parse("package:$pkg")
                )
            )
            add(
                Intent(
                    Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    Uri.parse("package:$pkg")
                )
            )
        }

        for (candidate in candidates) {
            candidate.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            val resolved = runCatching {
                pm.resolveActivity(candidate, PackageManager.MATCH_DEFAULT_ONLY)
            }.getOrNull()
            if (resolved != null) {
                val started = runCatching { context.startActivity(candidate) }.isSuccess
                if (started) {
                    AutoClickLog.d(
                        "openOemFloatingWindowSettings launched ${candidate.component ?: candidate.action}"
                    )
                    return true
                }
            }
        }
        AutoClickLog.w("openOemFloatingWindowSettings: no settings activity resolved")
        return false
    }

    fun openNotificationSettings(context: Context) {
        val intent = if (HTarget.O) {
            Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).apply {
                putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
            }
        } else {
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                data = Uri.parse("package:${context.packageName}")
            }
        }.apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        runCatching { context.startActivity(intent) }
            .onFailure { AutoClickLog.w("openNotificationSettings failed", it) }
    }
}
