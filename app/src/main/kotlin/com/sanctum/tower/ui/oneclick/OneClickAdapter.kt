package com.sanctum.tower.ui.oneclick

import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.core.view.isVisible
import androidx.core.widget.doAfterTextChanged
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.sanctum.tower.R
import com.sanctum.tower.databinding.ItemOneClickHeaderBinding
import com.sanctum.tower.databinding.ItemOneClickMacroBinding
import com.sanctum.tower.databinding.ItemOneClickWhitelistBinding
import com.sanctum.tower.databinding.ItemOneClickWhitelistHeaderBinding
import com.sanctum.tower.databinding.ItemOneClickWhitelistShowAllBinding
import com.sanctum.tower.dimmer.DimmerOverlayMode
import com.sanctum.tower.dimmer.DimmerStyle
import com.sanctum.tower.oneclick.OneClickMacroType
import com.sanctum.tower.utils.AppIconCache
import com.sanctum.tower.utils.HPackages

sealed class OneClickRow {
    data class Header(
        val workingModeLabel: String,
        val whitelistCount: Int,
        val includeSystemApps: Boolean,
        val isBusy: Boolean
    ) : OneClickRow()

    data class MacroCard(
        val type: OneClickMacroType,
        val title: String,
        val description: String,
        val iconRes: Int,
        val eligibleCount: Int,
        val supported: Boolean,
        val disabledReason: String?,
        val isBusy: Boolean
    ) : OneClickRow()

    data class AutoClickCard(
        val scenarioCount: Int,
        val regularCount: Int,
        val smartCount: Int,
        val runningScenarioName: String?,
        val isBusy: Boolean
    ) : OneClickRow() {
        val isRunning: Boolean get() = !runningScenarioName.isNullOrBlank()
    }

    data class DimmerControlCard(
        val isActive: Boolean,
        val intensityPercent: Int,
        val style: DimmerStyle,
        val activeMode: DimmerOverlayMode,
        val isBusy: Boolean
    ) : OneClickRow()

    data class WhitelistHeader(
        val whitelistCount: Int,
        val isEmpty: Boolean,
        val query: String = ""
    ) : OneClickRow()

    data class WhitelistApp(
        val entry: OneClickAppEntry,
        val isBusy: Boolean
    ) : OneClickRow()

    data class WhitelistShowAll(
        val hiddenCount: Int,
        val expanded: Boolean,
        val isBusy: Boolean
    ) : OneClickRow()
}

class OneClickAdapter(
    private val onIncludeSystemToggle: (Boolean) -> Unit,
    private val onMacroRunClick: (OneClickMacroType) -> Unit,
    private val onAutoClickRunClick: () -> Unit,
    private val onAutoClickOpen: () -> Unit,
    private val onDimmerRunClick: () -> Unit,
    private val onDimmerOpen: () -> Unit,
    private val onQueryChanged: (String) -> Unit,
    private val onWhitelistToggle: (OneClickAppEntry) -> Unit,
    private val onShowAllWhitelistToggle: () -> Unit
) : ListAdapter<OneClickRow, RecyclerView.ViewHolder>(DIFF) {

    companion object {
        private const val TYPE_HEADER = 0
        private const val TYPE_MACRO = 1
        private const val TYPE_WHITELIST_HEADER = 2
        private const val TYPE_WHITELIST_APP = 3
        private const val TYPE_AUTOCLICK = 4
        private const val TYPE_DIMMER = 5
        private const val TYPE_WHITELIST_SHOW_ALL = 6
        private const val PAYLOAD_WHITELIST_HEADER = "PAYLOAD_WHITELIST_HEADER"

        val DIFF = object : DiffUtil.ItemCallback<OneClickRow>() {
            override fun areItemsTheSame(oldItem: OneClickRow, newItem: OneClickRow): Boolean = when {
                oldItem is OneClickRow.Header && newItem is OneClickRow.Header -> true
                oldItem is OneClickRow.MacroCard && newItem is OneClickRow.MacroCard ->
                    oldItem.type == newItem.type
                oldItem is OneClickRow.AutoClickCard && newItem is OneClickRow.AutoClickCard -> true
                oldItem is OneClickRow.DimmerControlCard && newItem is OneClickRow.DimmerControlCard -> true
                oldItem is OneClickRow.WhitelistHeader && newItem is OneClickRow.WhitelistHeader -> true
                oldItem is OneClickRow.WhitelistApp && newItem is OneClickRow.WhitelistApp ->
                    oldItem.entry.packageName == newItem.entry.packageName
                oldItem is OneClickRow.WhitelistShowAll && newItem is OneClickRow.WhitelistShowAll -> true
                else -> false
            }

            override fun areContentsTheSame(oldItem: OneClickRow, newItem: OneClickRow): Boolean = when {
                oldItem is OneClickRow.WhitelistHeader && newItem is OneClickRow.WhitelistHeader ->
                    oldItem.whitelistCount == newItem.whitelistCount && oldItem.isEmpty == newItem.isEmpty
                else -> oldItem == newItem
            }

            override fun getChangePayload(oldItem: OneClickRow, newItem: OneClickRow): Any? {
                if (oldItem is OneClickRow.WhitelistHeader && newItem is OneClickRow.WhitelistHeader) {
                    return PAYLOAD_WHITELIST_HEADER
                }
                return super.getChangePayload(oldItem, newItem)
            }
        }
    }

    override fun getItemViewType(position: Int): Int = when (getItem(position)) {
        is OneClickRow.Header -> TYPE_HEADER
        is OneClickRow.MacroCard -> TYPE_MACRO
        is OneClickRow.AutoClickCard -> TYPE_AUTOCLICK
        is OneClickRow.DimmerControlCard -> TYPE_DIMMER
        is OneClickRow.WhitelistHeader -> TYPE_WHITELIST_HEADER
        is OneClickRow.WhitelistApp -> TYPE_WHITELIST_APP
        is OneClickRow.WhitelistShowAll -> TYPE_WHITELIST_SHOW_ALL
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
        val inflater = LayoutInflater.from(parent.context)
        return when (viewType) {
            TYPE_HEADER -> HeaderHolder(ItemOneClickHeaderBinding.inflate(inflater, parent, false))
            TYPE_MACRO -> MacroHolder(ItemOneClickMacroBinding.inflate(inflater, parent, false))
            TYPE_AUTOCLICK -> AutoClickHolder(ItemOneClickMacroBinding.inflate(inflater, parent, false))
            TYPE_DIMMER -> DimmerHolder(ItemOneClickMacroBinding.inflate(inflater, parent, false))
            TYPE_WHITELIST_HEADER ->
                WhitelistHeaderHolder(ItemOneClickWhitelistHeaderBinding.inflate(inflater, parent, false))
            TYPE_WHITELIST_SHOW_ALL ->
                WhitelistShowAllHolder(ItemOneClickWhitelistShowAllBinding.inflate(inflater, parent, false))
            else -> WhitelistAppHolder(ItemOneClickWhitelistBinding.inflate(inflater, parent, false))
        }
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
        when (val row = getItem(position)) {
            is OneClickRow.Header -> (holder as HeaderHolder).bind(row)
            is OneClickRow.MacroCard -> (holder as MacroHolder).bind(row)
            is OneClickRow.AutoClickCard -> (holder as AutoClickHolder).bind(row)
            is OneClickRow.DimmerControlCard -> (holder as DimmerHolder).bind(row)
            is OneClickRow.WhitelistHeader -> (holder as WhitelistHeaderHolder).bind(row)
            is OneClickRow.WhitelistApp -> (holder as WhitelistAppHolder).bind(row)
            is OneClickRow.WhitelistShowAll -> (holder as WhitelistShowAllHolder).bind(row)
        }
    }

    override fun onBindViewHolder(
        holder: RecyclerView.ViewHolder,
        position: Int,
        payloads: MutableList<Any>
    ) {
        if (holder is WhitelistHeaderHolder && payloads.contains(PAYLOAD_WHITELIST_HEADER)) {
            val row = getItem(position) as? OneClickRow.WhitelistHeader ?: return
            holder.updateCountAndEmpty(row)
            return
        }
        super.onBindViewHolder(holder, position, payloads)
    }

    inner class HeaderHolder(private val binding: ItemOneClickHeaderBinding) :
        RecyclerView.ViewHolder(binding.root) {

        fun bind(row: OneClickRow.Header) {
            val ctx = binding.root.context
            binding.oneclickHeaderSummary.text = ctx.getString(
                R.string.oneclick_header_summary,
                row.workingModeLabel,
                row.whitelistCount
            )
            binding.oneclickSwitchIncludeSystem.apply {
                setOnCheckedChangeListener(null)
                isChecked = row.includeSystemApps
                isEnabled = !row.isBusy
                setOnCheckedChangeListener { _, checked ->
                    onIncludeSystemToggle(checked)
                }
            }
            binding.oneclickSystemToggleRow.isEnabled = !row.isBusy
            binding.oneclickSystemToggleRow.setOnClickListener {
                if (!row.isBusy) {
                    binding.oneclickSwitchIncludeSystem.toggle()
                }
            }
        }
    }

    inner class MacroHolder(private val binding: ItemOneClickMacroBinding) :
        RecyclerView.ViewHolder(binding.root) {

        fun bind(row: OneClickRow.MacroCard) {
            val ctx = binding.root.context
            binding.macroIcon.setImageResource(row.iconRes)
            binding.macroTitle.text = row.title
            binding.macroDescription.text = row.description
            binding.macroCountBadge.text = ctx.getString(R.string.oneclick_eligible_count, row.eligibleCount)

            val showDisabledReason = !row.supported && !row.disabledReason.isNullOrBlank()
            binding.macroDisabledReason.isVisible = showDisabledReason
            binding.macroDisabledReason.text = row.disabledReason.orEmpty()

            val canRun = row.supported && !row.isBusy
            binding.btnMacroRun.apply {
                setText(R.string.oneclick_run)
                isEnabled = canRun
                alpha = if (canRun) 1f else 0.45f
                setOnClickListener {
                    onMacroRunClick(row.type)
                }
            }
        }
    }

    inner class AutoClickHolder(private val binding: ItemOneClickMacroBinding) :
        RecyclerView.ViewHolder(binding.root) {

        fun bind(row: OneClickRow.AutoClickCard) {
            val ctx = binding.root.context
            binding.macroIcon.setImageResource(R.drawable.ic_outline_touch_app)
            binding.macroTitle.setText(R.string.oneclick_autoclick_title)
            binding.macroDescription.setText(R.string.oneclick_autoclick_desc)
            binding.macroCountBadge.text = if (!row.runningScenarioName.isNullOrBlank()) {
                ctx.getString(R.string.oneclick_autoclick_badge_running, row.runningScenarioName)
            } else {
                ctx.getString(
                    R.string.oneclick_autoclick_badge_idle,
                    row.scenarioCount,
                    row.regularCount,
                    row.smartCount
                )
            }
            binding.macroDisabledReason.isVisible = false

            val canInteract = !row.isBusy
            binding.btnMacroRun.apply {
                setText(if (row.isRunning) R.string.oneclick_stop else R.string.oneclick_run)
                isEnabled = canInteract
                alpha = if (canInteract) 1f else 0.45f
                setOnClickListener {
                    if (canInteract) onAutoClickRunClick()
                }
            }
            binding.root.setOnClickListener {
                if (canInteract) onAutoClickOpen()
            }
        }
    }

    inner class DimmerHolder(private val binding: ItemOneClickMacroBinding) :
        RecyclerView.ViewHolder(binding.root) {

        fun bind(row: OneClickRow.DimmerControlCard) {
            val ctx = binding.root.context
            binding.macroIcon.setImageResource(R.drawable.ic_outline_visibility)
            binding.macroTitle.setText(R.string.dimmer_title)
            binding.macroDescription.setText(R.string.oneclick_dimmer_desc)
            binding.macroCountBadge.text = if (row.isActive) {
                val modeLabel = ctx.getString(
                    if (row.activeMode == DimmerOverlayMode.ACCESSIBILITY_SYSTEM) {
                        R.string.dimmer_mode_system_short
                    } else {
                        R.string.dimmer_mode_standard_short
                    }
                )
                ctx.getString(R.string.oneclick_dimmer_badge_active, row.intensityPercent, modeLabel)
            } else {
                val styleLabel = ctx.getString(
                    if (row.style == DimmerStyle.EDGE_VIGNETTE) {
                        R.string.dimmer_style_vignette
                    } else {
                        R.string.dimmer_style_full
                    }
                )
                ctx.getString(R.string.oneclick_dimmer_badge_idle, styleLabel, row.intensityPercent)
            }
            binding.macroDisabledReason.isVisible = false

            val canInteract = !row.isBusy
            binding.btnMacroRun.apply {
                setText(if (row.isActive) R.string.oneclick_stop else R.string.oneclick_run)
                isEnabled = canInteract
                alpha = if (canInteract) 1f else 0.45f
                setOnClickListener {
                    if (canInteract) onDimmerRunClick()
                }
            }
            binding.root.setOnClickListener {
                if (canInteract) onDimmerOpen()
            }
        }
    }

    inner class WhitelistHeaderHolder(private val binding: ItemOneClickWhitelistHeaderBinding) :
        RecyclerView.ViewHolder(binding.root) {

        private var listenerAttached = false

        fun bind(row: OneClickRow.WhitelistHeader) {
            updateCountAndEmpty(row)
            if (!listenerAttached) {
                listenerAttached = true
                if (binding.oneclickWhitelistSearchInput.text?.toString().orEmpty() != row.query) {
                    binding.oneclickWhitelistSearchInput.setText(row.query)
                    binding.oneclickWhitelistSearchInput.setSelection(row.query.length)
                }
                binding.oneclickWhitelistSearchClear.isVisible = row.query.isNotEmpty()
                binding.oneclickWhitelistSearchClear.setOnClickListener {
                    binding.oneclickWhitelistSearchInput.setText("")
                }
                binding.oneclickWhitelistSearchInput.doAfterTextChanged { editable ->
                    val next = editable?.toString().orEmpty()
                    binding.oneclickWhitelistSearchClear.isVisible = next.isNotEmpty()
                    onQueryChanged(next)
                }
            }
        }

        fun updateCountAndEmpty(row: OneClickRow.WhitelistHeader) {
            val ctx = binding.root.context
            binding.oneclickWhitelistTitle.text = ctx.getString(
                R.string.oneclick_whitelist_section_title,
                row.whitelistCount
            )
            binding.oneclickWhitelistEmpty.isVisible = row.isEmpty
        }
    }

    inner class WhitelistAppHolder(private val binding: ItemOneClickWhitelistBinding) :
        RecyclerView.ViewHolder(binding.root) {

        fun bind(row: OneClickRow.WhitelistApp) {
            val ctx = binding.root.context
            val entry = row.entry
            AppIconCache.loadIconBitmapAsync(ctx, entry.applicationInfo, HPackages.myUserId, binding.whitelistAppIcon)
            binding.whitelistAppName.text = entry.label
            binding.whitelistAppPackage.text = entry.packageName
            binding.whitelistBadgeScope.text = ctx.getString(
                if (entry.isSystemApp) R.string.debloat_system_tag else R.string.debloat_user_tag
            )
            binding.whitelistBadgeProtected.isVisible = entry.isProtected
            binding.whitelistBadgeFrozen.isVisible = entry.isFrozen

            binding.whitelistSwitch.apply {
                setOnCheckedChangeListener(null)
                isChecked = entry.isWhitelisted
                isClickable = false
                isFocusable = false
                isEnabled = !row.isBusy
            }
            binding.root.isEnabled = !row.isBusy
            binding.root.alpha = if (row.isBusy) 0.6f else 1f
            binding.root.setOnClickListener {
                if (!row.isBusy) {
                    onWhitelistToggle(entry)
                }
            }
        }
    }

    inner class WhitelistShowAllHolder(private val binding: ItemOneClickWhitelistShowAllBinding) :
        RecyclerView.ViewHolder(binding.root) {

        fun bind(row: OneClickRow.WhitelistShowAll) {
            val ctx = binding.root.context
            binding.oneclickWhitelistShowAllText.text = if (row.expanded) {
                ctx.getString(R.string.oneclick_whitelist_show_fewer)
            } else {
                ctx.getString(R.string.oneclick_whitelist_show_all, row.hiddenCount)
            }
            binding.root.isEnabled = !row.isBusy
            binding.root.alpha = if (row.isBusy) 0.6f else 1f
            binding.root.setOnClickListener {
                if (!row.isBusy) {
                    onShowAllWhitelistToggle()
                }
            }
        }
    }
}
