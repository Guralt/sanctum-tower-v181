package com.sanctum.tower.ui.apps

import android.content.pm.ApplicationInfo
import android.view.LayoutInflater
import android.view.ViewGroup
import android.widget.CompoundButton
import androidx.core.view.isVisible
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.color.MaterialColors
import com.sanctum.tower.R
import com.sanctum.tower.apk.ApkBackup
import com.sanctum.tower.app.AppManager
import com.sanctum.tower.app.HailData
import com.sanctum.tower.databinding.ItemAppsBinding
import com.sanctum.tower.utils.AppIconCache
import com.sanctum.tower.utils.HPackages

class AppsAdapter : ListAdapter<ApplicationInfo, AppsAdapter.ViewHolder>(DIFF) {

    companion object {
        private const val PAYLOAD_SELECTION = "payload_selection"

        val DIFF = object : DiffUtil.ItemCallback<ApplicationInfo>() {
            override fun areItemsTheSame(
                oldItem: ApplicationInfo, newItem: ApplicationInfo
            ): Boolean = oldItem.packageName == newItem.packageName

            override fun areContentsTheSame(oldItem: ApplicationInfo, newItem: ApplicationInfo): Boolean =
                oldItem.flags == newItem.flags &&
                    oldItem.enabled == newItem.enabled &&
                    (oldItem.splitSourceDirs?.size ?: 0) == (newItem.splitSourceDirs?.size ?: 0)
        }
    }

    lateinit var onItemClickListener: OnItemClickListener
    lateinit var onItemCheckedChangeListener: OnItemCheckedChangeListener
    var onInfoClickListener: ((ApplicationInfo) -> Unit)? = null
    var onRowLongClickListener: ((ApplicationInfo) -> Unit)? = null
    var onSelectionToggleListener: ((ApplicationInfo) -> Unit)? = null

    private var selectionMode: Boolean = false
    private var selectedPackages: Set<String> = emptySet()

    fun updateSelection(inSelectionMode: Boolean, selected: Set<String>) {
        if (selectionMode == inSelectionMode && selectedPackages == selected) return
        selectionMode = inSelectionMode
        selectedPackages = selected
        if (itemCount > 0) {
            notifyItemRangeChanged(0, itemCount, PAYLOAD_SELECTION)
        }
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder = ViewHolder(
        ItemAppsBinding.inflate(LayoutInflater.from(parent.context), parent, false)
    )

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        val info = currentList[position]
        holder.bindInfo(info)
    }

    override fun onBindViewHolder(holder: ViewHolder, position: Int, payloads: MutableList<Any>) {
        if (payloads.isNotEmpty() && payloads.all { it == PAYLOAD_SELECTION }) {
            holder.bindSelectionState()
        } else {
            super.onBindViewHolder(holder, position, payloads)
        }
    }

    fun onDestroy() {
        // Per-ImageView icon jobs self-cancel on rebind / view detachment.
    }

    inner class ViewHolder(private val binding: ItemAppsBinding) : RecyclerView.ViewHolder(binding.root) {
        lateinit var info: ApplicationInfo
        val hasInfo get() = ::info.isInitialized
        private val pkg get() = info.packageName

        /**
         * Flag that view data is being updated to avoid triggering the event.
         * */
        private var updating = false

        init {
            binding.root.apply {
                setOnClickListener {
                    if (selectionMode) {
                        if (::info.isInitialized) onSelectionToggleListener?.invoke(info)
                    } else {
                        onItemClickListener.onItemClick(binding.appStar)
                    }
                }
                setOnLongClickListener {
                    if (::info.isInitialized) {
                        onRowLongClickListener?.invoke(info)
                        true
                    } else {
                        false
                    }
                }
                isLongClickable = true
            }
            binding.appStar.setOnCheckedChangeListener { button, isChecked ->
                if (!updating && !selectionMode) {
                    onItemCheckedChangeListener.onItemCheckedChange(button, isChecked, pkg)
                }
            }
            binding.btnInfo.setOnClickListener {
                if (!updating && !selectionMode && ::info.isInitialized) {
                    onInfoClickListener?.invoke(info)
                }
            }
        }

        fun bindInfo(info: ApplicationInfo) {
            updating = true
            this.info = info
            val frozen = AppManager.isAppFrozen(info)
            val uninstalled = HPackages.isAppUninstalled(info)
            val splitCount = ApkBackup.getSplitCount(info)

            binding.appIcon.apply {
                AppIconCache.loadIconBitmapAsync(
                    context.applicationContext, info, HPackages.myUserId, this, HailData.grayscaleIcon && frozen
                )
            }
            binding.appName.apply {
                val name = AppIconCache.getLabel(info, context.packageManager)
                text = if (!HailData.grayscaleIcon && frozen) "❄️$name" else name
                isEnabled = !HailData.grayscaleIcon || !frozen
                if (uninstalled) setTextColor(
                    MaterialColors.getColor(
                        this, androidx.appcompat.R.attr.colorError
                    )
                )
                else setTextAppearance(R.style.TextAppearance_SanctumTower_BodyMedium)
            }
            binding.badgeSplit.apply {
                isVisible = splitCount > 0
                if (splitCount > 0) {
                    text = context.getString(R.string.badge_split)
                }
            }
            binding.appDesc.apply {
                text = pkg
                isEnabled = !HailData.grayscaleIcon || !frozen
            }
            binding.appStar.isChecked = HailData.isChecked(pkg)
            updating = false
            bindSelectionState()
        }

        fun bindSelectionState() {
            val selected = selectionMode && ::info.isInitialized && pkg in selectedPackages
            binding.root.setBackgroundResource(
                if (selected) R.drawable.bg_glass_card_selected else R.drawable.bg_glass_card
            )
            binding.btnInfo.isVisible = !selectionMode
            binding.appStar.isVisible = !selectionMode
            binding.batchCheck.isVisible = selectionMode
            if (selectionMode) {
                binding.batchCheck.setImageResource(
                    if (selected) R.drawable.ic_batch_checked else R.drawable.ic_batch_unchecked
                )
            }
        }
    }

    interface OnItemClickListener {
        fun onItemClick(buttonView: CompoundButton)
    }

    interface OnItemCheckedChangeListener {
        fun onItemCheckedChange(buttonView: CompoundButton, isChecked: Boolean, packageName: String)
    }
}