package com.sanctum.tower.ui.debloat

import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.core.view.isVisible
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.sanctum.tower.R
import com.sanctum.tower.databinding.ItemDebloatAppBinding
import com.sanctum.tower.databinding.ItemDetailPermissionWarningBinding
import com.sanctum.tower.debloat.DebloatObject
import com.sanctum.tower.utils.AppIconCache
import com.sanctum.tower.utils.HPackages
import com.sanctum.tower.utils.HUI
import kotlinx.coroutines.Job
import java.util.Locale

sealed class DebloatRow {
    data class Warning(
        val title: String,
        val message: String
    ) : DebloatRow()

    data class EntryRow(
        val entry: DebloatObject,
        val canFreezeAction: Boolean
    ) : DebloatRow()
}

class DebloatAdapter(
    private val onAppClick: (DebloatObject) -> Unit,
    private val onFreezeClick: (DebloatObject) -> Unit
) : ListAdapter<DebloatRow, RecyclerView.ViewHolder>(DIFF) {

    companion object {
        private const val TYPE_WARNING = 0
        private const val TYPE_ENTRY = 1

        val DIFF = object : DiffUtil.ItemCallback<DebloatRow>() {
            override fun areItemsTheSame(oldItem: DebloatRow, newItem: DebloatRow): Boolean = when {
                oldItem is DebloatRow.Warning && newItem is DebloatRow.Warning ->
                    oldItem.title == newItem.title

                oldItem is DebloatRow.EntryRow && newItem is DebloatRow.EntryRow ->
                    oldItem.entry.packageName == newItem.entry.packageName

                else -> false
            }

            override fun areContentsTheSame(oldItem: DebloatRow, newItem: DebloatRow): Boolean =
                oldItem == newItem
        }
    }

    override fun getItemViewType(position: Int): Int = when (getItem(position)) {
        is DebloatRow.Warning -> TYPE_WARNING
        is DebloatRow.EntryRow -> TYPE_ENTRY
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
        val inflater = LayoutInflater.from(parent.context)
        return when (viewType) {
            TYPE_WARNING -> WarningHolder(
                ItemDetailPermissionWarningBinding.inflate(inflater, parent, false)
            )

            else -> EntryHolder(
                ItemDebloatAppBinding.inflate(inflater, parent, false)
            )
        }
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
        when (val row = getItem(position)) {
            is DebloatRow.Warning -> (holder as WarningHolder).bind(row)
            is DebloatRow.EntryRow -> (holder as EntryHolder).bind(row)
        }
    }

    private class WarningHolder(private val binding: ItemDetailPermissionWarningBinding) :
        RecyclerView.ViewHolder(binding.root) {
        fun bind(row: DebloatRow.Warning) {
            binding.warningTitle.text = row.title
            binding.warningMessage.text = row.message
        }
    }

    inner class EntryHolder(private val binding: ItemDebloatAppBinding) :
        RecyclerView.ViewHolder(binding.root) {

        fun bind(row: DebloatRow.EntryRow) {
            val ctx = binding.root.context
            val entry = row.entry

            val appInfo = HPackages.getApplicationInfoOrNull(entry.packageName)
            if (appInfo != null) {
                AppIconCache.loadIconBitmapAsync(ctx, appInfo, HPackages.myUserId, binding.debloatAppIcon)
            } else {
                (binding.debloatAppIcon.getTag(R.id.app_icon) as? Job)?.cancel()
                binding.debloatAppIcon.colorFilter = null
                binding.debloatAppIcon.setImageResource(R.drawable.ic_baseline_android)
            }

            binding.debloatAppName.text = entry.displayLabel
            binding.debloatAppPackage.text = entry.packageName

            binding.debloatBadgeRemoval.apply {
                when (entry.getRemoval()) {
                    DebloatObject.REMOVAL_SAFE -> {
                        text = ctx.getString(R.string.debloat_badge_safe)
                        setTextColor(ctx.getColor(R.color.color_debloat_safe))
                    }

                    DebloatObject.REMOVAL_REPLACE -> {
                        text = ctx.getString(R.string.debloat_badge_replace)
                        setTextColor(ctx.getColor(R.color.color_debloat_safe))
                    }

                    DebloatObject.REMOVAL_CAUTION -> {
                        text = ctx.getString(R.string.debloat_badge_caution)
                        setTextColor(ctx.getColor(R.color.color_debloat_caution))
                    }

                    else -> {
                        text = ctx.getString(R.string.debloat_badge_unsafe)
                        setTextColor(ctx.getColor(R.color.color_debloat_dangerous))
                    }
                }
            }

            binding.debloatBadgeType.text = when (entry.type.lowercase(Locale.ROOT)) {
                "aosp" -> "AOSP"
                "oem" -> "OEM"
                "google" -> "Google"
                "carrier" -> "Carrier"
                else -> entry.type.replaceFirstChar {
                    if (it.isLowerCase()) it.titlecase(Locale.ROOT) else it.toString()
                }
            }

            binding.debloatBadgeScope.text = ctx.getString(
                if (entry.isSystemApp) R.string.debloat_system_tag else R.string.debloat_user_tag
            )

            binding.debloatBadgeState.apply {
                if (entry.isFrozen) {
                    text = ctx.getString(R.string.debloat_installed_frozen)
                    setTextColor(ctx.getColor(R.color.color_sanctum_halo))
                } else {
                    text = ctx.getString(R.string.debloat_installed_active)
                    setTextColor(ctx.getColor(R.color.md_theme_onSurfaceVariant))
                }
            }

            binding.debloatDescription.apply {
                val desc = entry.description?.trim()
                isVisible = !desc.isNullOrEmpty()
                text = desc.orEmpty()
            }

            binding.debloatWarning.apply {
                val warn = entry.warning?.trim()
                isVisible = !warn.isNullOrEmpty()
                if (!warn.isNullOrEmpty()) {
                    text = ctx.getString(R.string.debloat_warning_prefix, warn)
                    setTextColor(
                        ctx.getColor(
                            if (entry.isUnsafeTier) R.color.color_debloat_dangerous else R.color.color_debloat_caution
                        )
                    )
                }
            }

            val suggestions = entry.getSuggestions()
            if (suggestions.isNotEmpty()) {
                val names = suggestions.joinToString(", ") { it.label }
                val reasons = suggestions.mapNotNull { it.reason?.trim()?.takeIf(String::isNotEmpty) }
                    .distinct()
                    .joinToString("\n")
                binding.debloatSuggestionBox.isVisible = true
                binding.debloatSuggestionTitle.text = ctx.getString(R.string.debloat_suggestion_header, names)
                binding.debloatSuggestionReason.isVisible = reasons.isNotEmpty()
                binding.debloatSuggestionReason.text = reasons
            } else {
                binding.debloatSuggestionBox.isVisible = false
            }

            binding.btnDebloatFreeze.apply {
                if (entry.isFrozen) {
                    text = ctx.getString(R.string.debloat_frozen)
                    isEnabled = false
                    alpha = 0.45f
                    setOnClickListener(null)
                } else {
                    text = ctx.getString(R.string.action_freeze)
                    isEnabled = row.canFreezeAction
                    alpha = if (row.canFreezeAction) 1f else 0.45f
                    setOnClickListener {
                        if (row.canFreezeAction) {
                            onFreezeClick(entry)
                        }
                    }
                }
            }

            binding.root.setOnClickListener {
                onAppClick(entry)
            }
            binding.root.setOnLongClickListener {
                HUI.copyText(entry.packageName)
                HUI.showToast(R.string.msg_text_copied, entry.packageName)
                true
            }
        }
    }
}
