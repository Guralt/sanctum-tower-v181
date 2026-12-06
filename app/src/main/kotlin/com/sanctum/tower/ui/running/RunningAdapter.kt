package com.sanctum.tower.ui.running

import android.app.ActivityManager
import android.content.Context
import android.text.format.Formatter
import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.core.content.ContextCompat
import androidx.core.view.isVisible
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.sanctum.tower.R
import com.sanctum.tower.app.HailData
import com.sanctum.tower.databinding.ItemDetailPermissionWarningBinding
import com.sanctum.tower.databinding.ItemRunningAppBinding
import com.sanctum.tower.databinding.ItemRunningProcessLineBinding
import com.sanctum.tower.running.AppProcessItem
import com.sanctum.tower.running.ProcessItem
import com.sanctum.tower.utils.AppIconCache
import com.sanctum.tower.utils.HPackages
import kotlinx.coroutines.Job

sealed class RunningRow {
    data class Warning(
        val title: String,
        val message: String,
        val badge: String
    ) : RunningRow()

    data class AppRow(
        val group: AppProcessItem,
        val canAction: Boolean
    ) : RunningRow()
}

class RunningAdapter(
    private val onAppClick: (AppProcessItem) -> Unit,
    private val onAppLongClick: (AppProcessItem) -> Unit,
    private val onActionsClick: (AppProcessItem) -> Unit
) : ListAdapter<RunningRow, RecyclerView.ViewHolder>(DIFF) {

    companion object {
        private const val TYPE_WARNING = 0
        private const val TYPE_APP = 1

        val DIFF = object : DiffUtil.ItemCallback<RunningRow>() {
            override fun areItemsTheSame(oldItem: RunningRow, newItem: RunningRow): Boolean = when {
                oldItem is RunningRow.Warning && newItem is RunningRow.Warning -> true
                oldItem is RunningRow.AppRow && newItem is RunningRow.AppRow ->
                    oldItem.group.groupKey == newItem.group.groupKey
                else -> false
            }

            override fun areContentsTheSame(oldItem: RunningRow, newItem: RunningRow): Boolean =
                oldItem == newItem
        }
    }

    override fun getItemViewType(position: Int): Int = when (getItem(position)) {
        is RunningRow.Warning -> TYPE_WARNING
        is RunningRow.AppRow -> TYPE_APP
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
        val inflater = LayoutInflater.from(parent.context)
        return when (viewType) {
            TYPE_WARNING -> WarningViewHolder(
                ItemDetailPermissionWarningBinding.inflate(inflater, parent, false)
            )
            else -> AppViewHolder(
                ItemRunningAppBinding.inflate(inflater, parent, false)
            )
        }
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
        when (val row = getItem(position)) {
            is RunningRow.Warning -> (holder as WarningViewHolder).bind(row)
            is RunningRow.AppRow -> (holder as AppViewHolder).bind(row)
        }
    }

    class WarningViewHolder(
        private val binding: ItemDetailPermissionWarningBinding
    ) : RecyclerView.ViewHolder(binding.root) {
        fun bind(row: RunningRow.Warning) {
            binding.warningTitle.text = row.title
            binding.warningMessage.text = row.message
            binding.warningBadge.text = row.badge
        }
    }

    inner class AppViewHolder(
        private val binding: ItemRunningAppBinding
    ) : RecyclerView.ViewHolder(binding.root) {

        private val linePool = mutableListOf<ItemRunningProcessLineBinding>()

        fun bind(row: RunningRow.AppRow) {
            val ctx = binding.root.context
            val group = row.group
            val pkg = group.packageName

            val appInfo = pkg?.let { HPackages.getApplicationInfoOrNull(it) }
            if (appInfo != null) {
                AppIconCache.loadIconBitmapAsync(
                    ctx,
                    appInfo,
                    HPackages.myUserId,
                    binding.runningAppIcon,
                    setColorFilter = group.isFrozen && HailData.grayscaleIcon
                )
            } else {
                (binding.runningAppIcon.getTag(R.id.app_icon) as? Job)?.cancel()
                binding.runningAppIcon.colorFilter = null
                binding.runningAppIcon.setImageResource(
                    if (group.isInstalled) R.drawable.ic_baseline_android else R.drawable.ic_baseline_terminal
                )
            }

            binding.runningAppName.text = group.appLabel

            val totalMemKb = group.totalEffectiveMemoryKb
            binding.runningAppMemory.text = formatMemKb(ctx, totalMemKb)

            binding.runningAppSubtitle.text = if (pkg != null) {
                ctx.getString(R.string.running_app_subtitle_pkg, pkg, group.uid, group.processes.size)
            } else {
                ctx.getString(
                    R.string.running_app_subtitle_native,
                    group.uid,
                    group.processes.size,
                    group.totalThreads
                )
            }

            binding.runningBadgeType.text = when {
                !group.isInstalled -> ctx.getString(R.string.running_non_app_badge)
                group.isSystemApp -> ctx.getString(R.string.status_system)
                else -> ctx.getString(R.string.status_user)
            }
            binding.runningBadgeType.setTextColor(
                ContextCompat.getColor(
                    ctx,
                    if (group.isInstalled && !group.isSystemApp) {
                        R.color.md_theme_secondary
                    } else {
                        R.color.md_theme_onSurfaceVariant
                    }
                )
            )

            val stateLabel = resolveGroupStateLabel(ctx, group)
            binding.runningBadgeState.isVisible = stateLabel != null
            binding.runningBadgeState.text = stateLabel

            binding.runningBadgeFrozen.isVisible = group.isFrozen

            binding.btnRunningActions.isVisible = row.canAction
            binding.btnRunningActions.setOnClickListener {
                onActionsClick(group)
            }

            binding.root.setOnClickListener {
                onAppClick(group)
            }
            binding.root.setOnLongClickListener {
                if (row.canAction) {
                    onAppLongClick(group)
                    true
                } else {
                    false
                }
            }

            bindProcessLines(ctx, group.processes)
        }

        private fun bindProcessLines(ctx: Context, processes: List<ProcessItem>) {
            val container = binding.runningProcessList
            val inflater = LayoutInflater.from(ctx)
            while (linePool.size < processes.size) {
                val lineBinding = ItemRunningProcessLineBinding.inflate(inflater, container, false)
                linePool.add(lineBinding)
                container.addView(lineBinding.root)
            }
            for (i in linePool.indices) {
                val lineBinding = linePool[i]
                if (i < processes.size) {
                    val proc = processes[i]
                    lineBinding.root.isVisible = true
                    lineBinding.procLineName.text = proc.name
                    val stateText = proc.state.ifEmpty {
                        formatImportanceLabel(ctx, proc.importance).orEmpty()
                    }
                    lineBinding.procLineState.isVisible = stateText.isNotEmpty()
                    lineBinding.procLineState.text = stateText

                    val memText = formatMemKb(ctx, proc.effectiveMemoryKb)
                    lineBinding.procLineMeta.text = ctx.getString(
                        R.string.running_proc_line_meta,
                        proc.pid,
                        proc.threadCount,
                        memText
                    )
                } else {
                    lineBinding.root.isVisible = false
                }
            }
        }
    }

    private fun formatMemKb(ctx: Context, kb: Long): String = if (kb > 0L) {
        Formatter.formatShortFileSize(ctx, kb * 1024L)
    } else {
        ctx.getString(R.string.running_mem_unknown)
    }

    private fun resolveGroupStateLabel(ctx: Context, group: AppProcessItem): String? =
        formatImportanceLabel(ctx, group.bestImportance)
            ?: group.primaryState.takeIf { it.isNotEmpty() }

    private fun formatImportanceLabel(ctx: Context, importance: Int): String? {
        if (importance <= 0) return null
        return when {
            importance <= ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND ->
                ctx.getString(R.string.running_state_foreground)
            importance <= ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND_SERVICE ->
                ctx.getString(R.string.running_state_fg_service)
            importance <= ActivityManager.RunningAppProcessInfo.IMPORTANCE_VISIBLE ->
                ctx.getString(R.string.running_state_visible)
            importance <= ActivityManager.RunningAppProcessInfo.IMPORTANCE_SERVICE ->
                ctx.getString(R.string.running_state_service)
            importance >= ActivityManager.RunningAppProcessInfo.IMPORTANCE_BACKGROUND ->
                ctx.getString(R.string.running_state_cached)
            else -> ctx.getString(R.string.running_state_bg)
        }
    }
}
