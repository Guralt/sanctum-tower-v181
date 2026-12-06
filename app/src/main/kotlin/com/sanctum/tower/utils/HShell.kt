package com.sanctum.tower.utils

import android.content.pm.PackageManager
import android.os.Build
import androidx.annotation.RequiresApi

object HShell {
    private fun getCurrentUserId(): Int = execSU("am get-current-user").second?.trim()?.toIntOrNull() ?: 0

    private val userArg: String
        get() = "--user ${getCurrentUserId()}"

    fun execute(command: String, root: Boolean): Pair<Int, String?> = runCatching {
        ProcessBuilder(if (root) "su" else "sh").redirectErrorStream(true).start().run {
            outputStream.use { it.write(command.toByteArray()) }
            waitFor() to inputStream.bufferedReader().use { it.readText() }.also { destroy() }
        }
    }.getOrElse { 1 to it.stackTraceToString() }

    private fun execSU(command: String) = execute(command, true)

    val checkSU get() = execSU("whoami").first == 0

    val lockScreen get() = execSU("input keyevent KEYCODE_POWER").first == 0

    fun forceStopApp(packageName: String): Boolean {
        if (!isValidIdentifier(packageName)) return false
        return execSU("am force-stop $userArg $packageName").first == 0
    }

    fun setAppDisabled(packageName: String, disabled: Boolean): Boolean =
        execSU("pm ${if (disabled) "disable" else "enable"} $userArg $packageName").first == 0

    fun setAppHidden(packageName: String, hidden: Boolean): Boolean =
        execSU("pm ${if (hidden) "hide" else "unhide"} $userArg $packageName").first == 0

    fun setAppSuspended(packageName: String, suspended: Boolean): Boolean =
        execSU("pm ${if (suspended) "suspend" else "unsuspend"} $userArg $packageName").first == 0

    fun uninstallApp(packageName: String) = execSU(
        "pm ${if (HPackages.canUninstallNormally(packageName)) "uninstall" else "uninstall $userArg"} $packageName"
    ).first == 0

    fun reinstallApp(packageName: String) = execSU("pm install-existing $userArg $packageName").first == 0

    fun clearAppCache(packageName: String): Boolean {
        if (!isValidIdentifier(packageName)) return false
        val uid = getCurrentUserId()
        val cmd = "rm -rf '/data/user/$uid/$packageName/cache/'* '/data/user/$uid/$packageName/code_cache/'* '/data/user_de/$uid/$packageName/cache/'* '/data/user_de/$uid/$packageName/code_cache/'* '/storage/emulated/$uid/Android/data/$packageName/cache/'* 2>/dev/null; true"
        return execSU(cmd).first == 0
    }

    private val VALID_IDENTIFIER = Regex("^[a-zA-Z0-9._:]+$")
    private val VALID_COMPONENT_CLASS = Regex("^[a-zA-Z0-9._$]+$")
    private val VALID_IFW_PATH = Regex("^/data/system/ifw/[a-zA-Z0-9._-]+\\.xml$")
    private const val IFW_EOF = "__SANCTUM_IFW_EOF__"

    private fun isValidIdentifier(value: String): Boolean =
        value.isNotEmpty() && VALID_IDENTIFIER.matches(value)

    private fun isValidComponentClass(value: String): Boolean =
        value.isNotEmpty() && VALID_COMPONENT_CLASS.matches(value)

    private fun isValidIfwPath(path: String): Boolean =
        VALID_IFW_PATH.matches(path) && !path.contains("..")

    fun setAppOpMode(packageName: String, opCliName: String, modeCliName: String): Boolean {
        if (!isValidIdentifier(packageName) || !isValidIdentifier(opCliName) || !isValidIdentifier(modeCliName)) {
            return false
        }
        return execSU("appops set $userArg $packageName $opCliName $modeCliName").first == 0
    }

    fun getAppOpsOutput(packageName: String): String? {
        if (!isValidIdentifier(packageName)) return null
        val result = execSU("appops get $userArg $packageName")
        return if (result.first == 0) result.second else null
    }

    @RequiresApi(Build.VERSION_CODES.P)
    fun setAppRestricted(packageName: String, restricted: Boolean) = setAppOpMode(
        packageName,
        "RUN_ANY_IN_BACKGROUND",
        if (restricted) "ignore" else "allow"
    )

    fun grantPermission(packageName: String, permission: String): Boolean {
        if (!isValidIdentifier(packageName) || !isValidIdentifier(permission)) return false
        return execSU("pm grant $userArg $packageName $permission").first == 0
    }

    fun revokePermission(packageName: String, permission: String): Boolean {
        if (!isValidIdentifier(packageName) || !isValidIdentifier(permission)) return false
        return execSU("pm revoke $userArg $packageName $permission").first == 0
    }

    fun setRuntimePermission(packageName: String, permission: String, granted: Boolean): Boolean =
        if (granted) grantPermission(packageName, permission) else revokePermission(packageName, permission)

    fun setComponentEnabledSetting(packageName: String, className: String, newState: Int): Boolean {
        if (!isValidIdentifier(packageName) || !isValidComponentClass(className)) return false
        val verb = when (newState) {
            PackageManager.COMPONENT_ENABLED_STATE_DISABLED -> "disable"
            PackageManager.COMPONENT_ENABLED_STATE_DISABLED_USER -> "disable-user"
            PackageManager.COMPONENT_ENABLED_STATE_ENABLED -> "enable"
            else -> "default-state"
        }
        return execSU("pm $verb $userArg '$packageName/$className'").first == 0
    }

    fun readIfwFile(path: String): String? {
        if (!isValidIfwPath(path)) return null
        val result = execSU("if [ -f '$path' ]; then cat '$path'; fi")
        return if (result.first == 0) result.second?.takeIf { it.isNotBlank() } else null
    }

    fun writeIfwFile(path: String, xmlContent: String): Boolean {
        if (!isValidIfwPath(path) || xmlContent.contains(IFW_EOF)) return false
        val tmpPath = "$path.tmp"
        val cmd = buildString {
            append("mkdir -p /data/system/ifw && chmod 0755 /data/system/ifw && ")
            append("cat <<'$IFW_EOF' > '$tmpPath'\n")
            append(xmlContent)
            if (!xmlContent.endsWith('\n')) append('\n')
            append("$IFW_EOF\n")
            append("chmod 0644 '$tmpPath' && ")
            append("chown root:root '$tmpPath' 2>/dev/null; ")
            append("mv -f '$tmpPath' '$path' && ")
            append("(restorecon '$path' 2>/dev/null || chcon u:object_r:system_data_file:s0 '$path' 2>/dev/null || true)")
        }
        return execSU(cmd).first == 0
    }

    fun deleteIfwFile(path: String): Boolean {
        if (!isValidIfwPath(path)) return false
        return execSU("rm -f '$path'").first == 0
    }

    fun listIfwFiles(): List<String> {
        val result = execSU("ls -1 /data/system/ifw 2>/dev/null")
        if (result.first != 0 || result.second.isNullOrBlank()) return emptyList()
        return result.second!!
            .lineSequence()
            .map { it.trim() }
            .filter { it.endsWith(".xml") }
            .toList()
    }

    fun executePs(): String? {
        val result = execSU("ps -A -o PID,PPID,UID,RSS,S,NAME 2>/dev/null || ps -ef 2>/dev/null || ps 2>/dev/null")
        return if (result.first == 0) result.second?.takeIf { it.isNotBlank() } else null
    }
}