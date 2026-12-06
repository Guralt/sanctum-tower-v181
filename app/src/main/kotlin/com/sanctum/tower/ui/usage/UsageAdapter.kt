package com.sanctum.tower.ui.usage

import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.sanctum.tower.R
import com.sanctum.tower.app.HailData
import com.sanctum.tower.databinding.ItemUsageAppBinding
import com.sanctum.tower.usage.PackageUsageInfo
import com.sanctum.tower.utils.AppIconCache
import com.sanctum.tower.utils.HPackages
import kotlinx.coroutines.Job

data class UsageRow(
    val info: PackageUsageInfo,
    val isFrozen: Boolean,
    val maxForegroundMs: Long
)

class UsageAdapter(
    private val onAppClick: (PackageUsageInfo) -> Unit
) : ListAdapter<UsageRow, UsageAdapter.ViewHolder>(DIFF) {

    companion object {
        val DIFF = object : DiffUtil.ItemCallback<UsageRow>() {
            override fun areItemsTheSame(oldItem: UsageRow, newItem: UsageRow): Boolean =
                oldItem.info.packageName == newItem.info.packageName

            override fun areContentsTheSame(oldItem: UsageRow, newItem: UsageRow): Boolean =
                oldItem == newItem
        }
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder =
        ViewHolder(ItemUsageAppBinding.inflate(LayoutInflater.from(parent.context), parent, false))

    override fun onBindViewHolder(holder: ViewHolder, position: Int) =
        holder.bind(getItem(position))

    inner class ViewHolder(
        private val binding: ItemUsageAppBinding
    ) : RecyclerView.ViewHolder(binding.root) {

        fun bind(row: UsageRow) {
            val ctx = binding.root.context
            val info = row.info

            val appInfo = HPackages.getApplicationInfoOrNull(info.packageName)
            if (appInfo != null) {
                AppIconCache.loadIconBitmapAsync(
                    ctx,
                    appInfo,
                    HPackages.myUserId,
                    binding.usageAppIcon,
                    setColorFilter = row.isFrozen && HailData.grayscaleIcon
                )
            } else {
                (binding.usageAppIcon.getTag(R.id.app_icon) as? Job)?.cancel()
                binding.usageAppIcon.colorFilter = null
                binding.usageAppIcon.setImageResource(R.drawable.ic_baseline_android)
            }

            binding.usageAppName.text = info.appLabel
            binding.usageAppPackage.text = info.packageName
            binding.usageAppFgTime.text = UsageFormatters.formatDuration(info.foregroundTimeMs)

            val pct = if (row.maxForegroundMs > 0L && info.foregroundTimeMs > 0L) {
                ((info.foregroundTimeMs * 100L) / row.maxForegroundMs).toInt().coerceIn(2, 100)
            } else {
                0
            }
            binding.usageItemBar.setProgressCompat(pct, false)

            val lastUsedStr = UsageFormatters.formatLastUsed(ctx, info.lastUsedTimeMs)
            binding.usageAppMeta.text = ctx.getString(R.string.usage_row_meta, info.launchCount, lastUsedStr)

            binding.root.setOnClickListener {
                onAppClick(info)
            }
        }
    }
}
