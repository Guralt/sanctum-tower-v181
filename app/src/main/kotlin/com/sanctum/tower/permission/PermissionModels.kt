package com.sanctum.tower.permission

import android.app.AppOpsManager
import android.content.Context
import android.os.Build
import com.sanctum.tower.R
import java.text.DateFormat
import java.util.Date

enum class AppOpMode(
    val modeInt: Int,
    val cliName: String,
    val rawLabel: String,
    val labelRes: Int
) {
    ALLOWED(AppOpsManager.MODE_ALLOWED, "allow", "allow", R.string.appop_mode_allowed),
    IGNORED(AppOpsManager.MODE_IGNORED, "ignore", "ignore", R.string.appop_mode_ignored),
    ERRORED(AppOpsManager.MODE_ERRORED, "deny", "deny", R.string.appop_mode_errored),
    DEFAULT(AppOpsManager.MODE_DEFAULT, "default", "default", R.string.appop_mode_default);

    fun getLabel(context: Context): String = context.getString(labelRes)

    companion object {
        fun fromModeInt(mode: Int): AppOpMode = when (mode) {
            AppOpsManager.MODE_ALLOWED -> ALLOWED
            AppOpsManager.MODE_IGNORED -> IGNORED
            AppOpsManager.MODE_ERRORED -> ERRORED
            AppOpsManager.MODE_DEFAULT -> DEFAULT
            4 -> ALLOWED // MODE_FOREGROUND (API 29+)
            else -> DEFAULT
        }

        fun fromCliName(raw: String): AppOpMode? = when (raw.lowercase()) {
            "allow", "allowed", "foreground" -> ALLOWED
            "ignore", "ignored" -> IGNORED
            "deny", "errored" -> ERRORED
            "default" -> DEFAULT
            else -> null
        }
    }
}

data class AppOpDefinition(
    val opCode: Int,
    val opName: String,
    val cliName: String,
    val description: String,
    val minSdk: Int = Build.VERSION_CODES.M,
    val isDangerous: Boolean = false
)

data class AppOpSnapshot(
    val opCode: Int? = null,
    val opName: String? = null,
    val cliName: String? = null,
    val mode: AppOpMode,
    val durationMs: Long = -1L,
    val acceptTimeMs: Long = 0L,
    val isRunning: Boolean = false
)

data class AppOpEntry(
    val opCode: Int,
    val opName: String,
    val cliName: String,
    val description: String,
    val mode: AppOpMode,
    val durationMs: Long = -1L,
    val acceptTimeMs: Long = 0L,
    val isRunning: Boolean = false,
    val isDangerous: Boolean = false,
    val permissionName: String? = null,
    val definingPackage: String? = null,
    val permissionGroup: String? = null,
    val protectionLevelString: String? = null,
    val switchOpCode: Int? = null,
    val switchOpCliName: String? = null
)

enum class PrivilegeBackend {
    SHIZUKU,
    ROOT,
    DEVICE_OWNER,
    PRIVILEGED_APP,
    READ_ONLY
}

data class PrivilegeStatus(
    val backend: PrivilegeBackend,
    val canTogglePermissions: Boolean,
    val canToggleAppOps: Boolean
)

object AppOpTimeFormatter {

    fun formatDuration(context: Context, durationMs: Long, isRunning: Boolean): String? {
        if (durationMs <= 0L && !isRunning) return null
        if (durationMs < 60_000L) {
            return context.getString(R.string.appop_duration_less_than_min)
        }
        val totalMinutes = durationMs / 60_000L
        val days = totalMinutes / (24 * 60)
        val hours = (totalMinutes % (24 * 60)) / 60
        val mins = totalMinutes % 60
        val parts = mutableListOf<String>()
        if (days > 0) parts += "$days ${if (days == 1L) "day" else "days"}"
        if (hours > 0) parts += "$hours ${if (hours == 1L) "hr" else "hrs"}"
        if (mins > 0) parts += "$mins ${if (mins == 1L) "min" else "mins"}"
        return if (parts.isEmpty()) context.getString(R.string.appop_duration_less_than_min)
        else parts.joinToString(" ")
    }

    fun formatAcceptTime(
        context: Context,
        acceptTimeMs: Long,
        nowMs: Long = System.currentTimeMillis()
    ): String? {
        if (acceptTimeMs <= 0L) return null
        val diffMs = (nowMs - acceptTimeMs).coerceAtLeast(0L)
        if (diffMs < 60_000L) {
            return context.getString(R.string.appop_time_less_than_min_ago)
        }
        val minutes = diffMs / 60_000L
        if (minutes < 60L) {
            return "$minutes ${if (minutes == 1L) "min" else "mins"} ago"
        }
        val hours = minutes / 60L
        if (hours < 24L) {
            return "$hours ${if (hours == 1L) "hr" else "hrs"} ago"
        }
        val days = hours / 24L
        if (days < 30L) {
            return "$days ${if (days == 1L) "day" else "days"} ago"
        }
        return DateFormat.getDateInstance(DateFormat.MEDIUM).format(Date(acceptTimeMs))
    }
}
