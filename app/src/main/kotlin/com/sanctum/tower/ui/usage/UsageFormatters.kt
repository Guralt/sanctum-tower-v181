package com.sanctum.tower.ui.usage

import android.content.Context
import android.content.Intent
import android.provider.Settings
import android.text.format.DateUtils
import androidx.fragment.app.FragmentActivity
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.sanctum.tower.R
import com.sanctum.tower.utils.HUI
import java.util.concurrent.TimeUnit

object UsageFormatters {

    fun formatDuration(ms: Long): String {
        if (ms <= 0L) return "0s"
        val totalSeconds = ms / 1000L
        if (totalSeconds <= 0L) return "<1s"
        val hours = TimeUnit.SECONDS.toHours(totalSeconds)
        val minutes = TimeUnit.SECONDS.toMinutes(totalSeconds) % 60L
        val seconds = totalSeconds % 60L
        return when {
            hours > 0L && minutes > 0L -> "${hours}h ${minutes}m"
            hours > 0L -> "${hours}h"
            minutes > 0L && seconds > 0L && hours == 0L && minutes < 5L -> "${minutes}m ${seconds}s"
            minutes > 0L -> "${minutes}m"
            else -> "${seconds}s"
        }
    }

    fun formatLastUsed(context: Context, lastUsedMs: Long): String {
        if (lastUsedMs <= 0L) return context.getString(R.string.usage_never_used)
        val now = System.currentTimeMillis()
        if (lastUsedMs > now) {
            return DateUtils.formatDateTime(
                context,
                lastUsedMs,
                DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_TIME or DateUtils.FORMAT_ABBREV_MONTH
            )
        }
        return DateUtils.getRelativeTimeSpanString(
            lastUsedMs,
            now,
            DateUtils.MINUTE_IN_MILLIS,
            DateUtils.FORMAT_ABBREV_RELATIVE
        ).toString()
    }

    fun showUsageAccessDialog(activity: FragmentActivity) {
        if (activity.isFinishing || activity.isDestroyed) return
        MaterialAlertDialogBuilder(activity)
            .setTitle(R.string.usage_access_dialog_title)
            .setMessage(R.string.usage_access_dialog_message)
            .setPositiveButton(R.string.usage_access_open_settings) { _, _ ->
                openUsageAccessSettings(activity)
            }
            .setNegativeButton(R.string.usage_access_dismiss, null)
            .show()
    }

    fun openUsageAccessSettings(activity: FragmentActivity) {
        val intent = Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        runCatching {
            activity.startActivity(intent)
        }.onFailure {
            HUI.showToast(R.string.usage_settings_unavailable)
        }
    }
}
