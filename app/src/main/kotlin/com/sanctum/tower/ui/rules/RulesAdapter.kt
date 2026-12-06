package com.sanctum.tower.ui.rules

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.core.view.isVisible
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.color.MaterialColors
import com.sanctum.tower.R
import com.sanctum.tower.databinding.ItemDetailRuleEntryBinding
import com.sanctum.tower.databinding.ItemGlobalRuleBinding
import com.sanctum.tower.rules.ComponentRule
import com.sanctum.tower.rules.GlobalPackageRuleSummary
import com.sanctum.tower.ui.details.ComponentRuleEntry
import com.sanctum.tower.utils.AppIconCache
import com.sanctum.tower.utils.HPackages
import com.sanctum.tower.utils.HUI
import kotlinx.coroutines.Job

sealed class GlobalRuleRow {
    data class PackageHeader(
        val summary: GlobalPackageRuleSummary,
        val canReset: Boolean
    ) : GlobalRuleRow()

    data class RuleEntryRow(
        val entry: ComponentRuleEntry,
        val isInstalled: Boolean,
        val canModifyType: Boolean,
        val canEdit: Boolean,
        val canDelete: Boolean,
        val unavailableReason: String?
    ) : GlobalRuleRow()
}

class RulesAdapter(
    private val onAppClick: (summary: GlobalPackageRuleSummary) -> Unit,
    private val onResetClick: (summary: GlobalPackageRuleSummary) -> Unit,
    private val onRuleSwitchToggle: (entry: ComponentRuleEntry) -> Unit,
    private val onRuleRowClick: (entry: ComponentRuleEntry) -> Unit,
    private val onRuleDeleteClick: (entry: ComponentRuleEntry) -> Unit
) : ListAdapter<GlobalRuleRow, RecyclerView.ViewHolder>(DIFF) {

    companion object {
        private const val TYPE_PACKAGE_HEADER = 0
        private const val TYPE_RULE_ENTRY = 1

        val DIFF = object : DiffUtil.ItemCallback<GlobalRuleRow>() {
            override fun areItemsTheSame(oldItem: GlobalRuleRow, newItem: GlobalRuleRow): Boolean = when {
                oldItem is GlobalRuleRow.PackageHeader && newItem is GlobalRuleRow.PackageHeader ->
                    oldItem.summary.packageName == newItem.summary.packageName

                oldItem is GlobalRuleRow.RuleEntryRow && newItem is GlobalRuleRow.RuleEntryRow ->
                    oldItem.entry.packageName == newItem.entry.packageName &&
                        oldItem.entry.componentName == newItem.entry.componentName &&
                        oldItem.entry.type == newItem.entry.type

                else -> false
            }

            override fun areContentsTheSame(oldItem: GlobalRuleRow, newItem: GlobalRuleRow): Boolean =
                oldItem == newItem
        }
    }

    override fun getItemViewType(position: Int): Int = when (getItem(position)) {
        is GlobalRuleRow.PackageHeader -> TYPE_PACKAGE_HEADER
        is GlobalRuleRow.RuleEntryRow -> TYPE_RULE_ENTRY
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
        val inflater = LayoutInflater.from(parent.context)
        return when (viewType) {
            TYPE_PACKAGE_HEADER -> PackageHeaderHolder(
                ItemGlobalRuleBinding.inflate(inflater, parent, false)
            )

            else -> RuleEntryHolder(
                ItemDetailRuleEntryBinding.inflate(inflater, parent, false)
            )
        }
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
        when (val row = getItem(position)) {
            is GlobalRuleRow.PackageHeader -> (holder as PackageHeaderHolder).bind(row)
            is GlobalRuleRow.RuleEntryRow -> (holder as RuleEntryHolder).bind(row)
        }
    }

    inner class PackageHeaderHolder(private val binding: ItemGlobalRuleBinding) :
        RecyclerView.ViewHolder(binding.root) {

        fun bind(row: GlobalRuleRow.PackageHeader) {
            val ctx = binding.root.context
            val summary = row.summary

            val appInfo = HPackages.getApplicationInfoOrNull(summary.packageName)
            if (appInfo != null) {
                AppIconCache.loadIconBitmapAsync(ctx, appInfo, HPackages.myUserId, binding.globalRuleIcon)
            } else {
                (binding.globalRuleIcon.getTag(R.id.app_icon) as? Job)?.cancel()
                binding.globalRuleIcon.colorFilter = null
                binding.globalRuleIcon.setImageResource(R.drawable.ic_baseline_android)
            }

            binding.globalRuleName.text = if (summary.isInstalled) {
                summary.appLabel
            } else {
                "${summary.appLabel} (${ctx.getString(R.string.rule_not_installed_badge)})"
            }
            binding.globalRulePkg.text = summary.packageName

            binding.globalRuleCounts.text = when {
                summary.pmEnabledCount > 0 && summary.ifwCount == 0 && summary.pmDisabledCount == 0 ->
                    ctx.getString(R.string.rule_global_counts_enabled, summary.totalRules, summary.pmEnabledCount)

                summary.pmEnabledCount > 0 -> {
                    val base = ctx.getString(
                        R.string.rule_global_counts_format,
                        summary.ifwCount,
                        summary.pmDisabledCount
                    )
                    "$base • +${summary.pmEnabledCount}"
                }

                else ->
                    ctx.getString(R.string.rule_global_counts_format, summary.ifwCount, summary.pmDisabledCount)
            }

            binding.btnGlobalRuleReset.isEnabled = row.canReset
            binding.btnGlobalRuleReset.alpha = if (row.canReset) 1f else 0.45f
            binding.btnGlobalRuleReset.setOnClickListener {
                if (row.canReset) {
                    onResetClick(summary)
                }
            }

            binding.root.setOnClickListener {
                onAppClick(summary)
            }
        }
    }

    inner class RuleEntryHolder(private val binding: ItemDetailRuleEntryBinding) :
        RecyclerView.ViewHolder(binding.root) {

        fun bind(row: GlobalRuleRow.RuleEntryRow) {
            val ctx = binding.root.context
            val entry = row.entry
            val lp = binding.root.layoutParams as? ViewGroup.MarginLayoutParams
            val indentPx = (14f * ctx.resources.displayMetrics.density).toInt()
            if (lp != null && lp.marginStart != indentPx) {
                lp.marginStart = indentPx
                binding.root.layoutParams = lp
            }

            binding.ruleSimpleName.text = entry.simpleName
            binding.ruleFullName.text = entry.componentName

            binding.ruleTypeBadge.text = when (entry.type) {
                ComponentRule.Type.ACTIVITY -> ctx.getString(R.string.rule_type_activity)
                ComponentRule.Type.RECEIVER -> ctx.getString(R.string.rule_type_receiver)
                ComponentRule.Type.SERVICE -> ctx.getString(R.string.rule_type_service)
                ComponentRule.Type.PROVIDER -> ctx.getString(R.string.rule_type_provider)
            }

            binding.ruleStatusBadge.apply {
                when {
                    entry.isIfw -> {
                        text = ctx.getString(R.string.rule_badge_ifw_blocked)
                        setTextColor(MaterialColors.getColor(this, androidx.appcompat.R.attr.colorError))
                    }

                    entry.isPmDisabled -> {
                        text = ctx.getString(R.string.rule_badge_pm_disabled)
                        setTextColor(MaterialColors.getColor(this, androidx.appcompat.R.attr.colorError))
                    }

                    entry.isEnabledOverride -> {
                        text = ctx.getString(R.string.rule_badge_forced_enabled)
                        setTextColor(ctx.getColor(R.color.color_sanctum_halo))
                    }

                    else -> {
                        text = ctx.getString(R.string.label_enabled)
                        setTextColor(ctx.getColor(R.color.md_theme_onSurfaceVariant))
                    }
                }
            }

            binding.ruleUnavailableReason.apply {
                isVisible = !row.unavailableReason.isNullOrEmpty()
                text = row.unavailableReason.orEmpty()
            }

            val isUnblocked = !entry.isBlocked
            val switchInteractive = row.canEdit && row.isInstalled
            binding.ruleSwitch.apply {
                setOnCheckedChangeListener(null)
                isChecked = isUnblocked
                isEnabled = switchInteractive
                alpha = if (row.canModifyType && row.isInstalled) 1f else 0.45f
                setOnCheckedChangeListener { _, checked ->
                    if (checked != isUnblocked) {
                        isChecked = isUnblocked
                        if (switchInteractive) {
                            onRuleSwitchToggle(entry)
                        }
                    }
                }
            }

            binding.btnRuleDelete.apply {
                isEnabled = row.canDelete
                alpha = if (row.canDelete) 1f else 0.45f
                setOnClickListener {
                    if (row.canDelete) {
                        onRuleDeleteClick(entry)
                    }
                }
            }

            binding.root.isClickable = switchInteractive
            binding.root.isEnabled = switchInteractive
            binding.root.setOnClickListener(
                if (switchInteractive) {
                    View.OnClickListener { onRuleRowClick(entry) }
                } else {
                    null
                }
            )

            binding.root.setOnLongClickListener {
                HUI.copyText(entry.componentName)
                HUI.showToast(R.string.msg_text_copied, entry.componentName)
                true
            }
        }
    }
}
