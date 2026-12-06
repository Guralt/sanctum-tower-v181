package com.sanctum.tower.ui.home

import android.content.pm.ApplicationInfo
import android.util.TypedValue
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.sanctum.tower.R
import com.sanctum.tower.app.AppInfo
import com.sanctum.tower.app.AppManager
import com.sanctum.tower.app.HailData
import com.sanctum.tower.utils.AppIconCache
import com.sanctum.tower.utils.HPackages.myUserId
import com.sanctum.tower.views.HomeGlassCardLayout
import com.google.android.material.color.MaterialColors

class PagerAdapter(
    private val selectedList: List<AppInfo>,
    private val flags: MutableMap<String, Int> = mutableMapOf()
) : ListAdapter<AppInfo, PagerAdapter.ViewHolder>(HomeDiff(selectedList, flags)) {
    companion object {
        private const val FROZEN_CONTENT_ALPHA = 0.52f
    }

    lateinit var onItemClickListener: OnItemClickListener
    lateinit var onItemLongClickListener: OnItemLongClickListener

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder = ViewHolder(
        LayoutInflater.from(parent.context).inflate(R.layout.item_home, parent, false)
    )

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        val info = currentList[position]
        val appInfo = info.applicationInfo
        val state = when {
            appInfo == null -> AppInfo.State.NOT_FOUND
            AppManager.isAppFrozen(appInfo) -> AppInfo.State.FROZEN
            else -> AppInfo.State.UNFROZEN
        }
        val label = appInfo?.let { AppIconCache.getLabel(it, holder.itemView.context.packageManager) } ?: info.packageName
        flags[info.packageName] = (1 shl state.ordinal) or (info in selectedList).shl(3) or info.whitelisted.shl(4)

        val isSelected = info in selectedList
        holder.itemView.setOnClickListener { onItemClickListener.onItemClick(info) }
        holder.itemView.setOnLongClickListener { onItemLongClickListener.onItemLongClick(info) }

        applyCardVisualState(
            cardView = holder.itemView,
            iconView = holder.itemView.findViewById(R.id.app_icon),
            nameView = holder.itemView.findViewById(R.id.app_name),
            appInfo = appInfo,
            label = label,
            state = state,
            isSelected = isSelected,
            isWhitelisted = info.whitelisted
        )
    }

    private fun applyCardVisualState(
        cardView: View,
        iconView: ImageView,
        nameView: TextView,
        appInfo: ApplicationInfo?,
        label: CharSequence,
        state: AppInfo.State,
        isSelected: Boolean,
        isWhitelisted: Boolean
    ) {
        val isFrozen = state == AppInfo.State.FROZEN
        val contentAlpha = if (isFrozen) FROZEN_CONTENT_ALPHA else 1f

        // Keep root View.alpha at 1f so RecyclerView DefaultItemAnimator change-animation completion
        // (`newView.setAlpha(1)`) cannot strip frozen dimming after unfreeze -> re-freeze.
        cardView.alpha = 1f
        cardView.setBackgroundResource(if (isSelected) R.drawable.bg_glass_card_selected else R.drawable.bg_home_card)
        (cardView as? HomeGlassCardLayout)?.setFrozenVisual(isFrozen)

        iconView.alpha = contentAlpha
        appInfo?.let {
            AppIconCache.loadIconBitmapAsync(
                cardView.context.applicationContext,
                it,
                myUserId,
                iconView,
                HailData.grayscaleIcon && isFrozen
            )
        } ?: run {
            iconView.setImageDrawable(cardView.context.packageManager.defaultActivityIcon)
            iconView.colorFilter = null
        }

        nameView.alpha = contentAlpha
        nameView.text = buildString {
            if (!HailData.grayscaleIcon && isFrozen) append("\u2744\uFE0F")
            if (isWhitelisted) append("\uD83D\uDD12")
            append(label)
        }
        nameView.isEnabled = !HailData.grayscaleIcon || !isFrozen
        nameView.setTextAppearance(R.style.TextAppearance_SanctumTower_BodyMedium)
        when {
            isSelected -> nameView.setTextColor(
                MaterialColors.getColor(nameView, androidx.appcompat.R.attr.colorPrimary)
            )

            state == AppInfo.State.NOT_FOUND -> nameView.setTextColor(
                MaterialColors.getColor(nameView, androidx.appcompat.R.attr.colorError)
            )

            else -> nameView.setTextColor(
                MaterialColors.getColor(nameView, com.google.android.material.R.attr.colorOnSurface)
            )
        }
        nameView.setTextSize(TypedValue.COMPLEX_UNIT_SP, HailData.homeFontSize)
    }

    fun onDestroy() {
        // Per-ImageView icon jobs self-cancel on rebind / view detachment.
    }

    private class HomeDiff(
        private val selectedList: List<AppInfo>, private val flags: Map<String, Int>
    ) : DiffUtil.ItemCallback<AppInfo>() {
        override fun areItemsTheSame(oldItem: AppInfo, newItem: AppInfo): Boolean = oldItem == newItem

        override fun areContentsTheSame(oldItem: AppInfo, newItem: AppInfo): Boolean =
            flags[oldItem.packageName] == newItem.getFlag(selectedList)
    }

    class ViewHolder(view: View) : RecyclerView.ViewHolder(view)

    interface OnItemClickListener {
        fun onItemClick(info: AppInfo)
    }

    interface OnItemLongClickListener {
        fun onItemLongClick(info: AppInfo): Boolean
    }
}

private fun AppInfo.getFlag(selectedList: List<AppInfo>) =
    (1 shl state.ordinal) or (this in selectedList).shl(3) or whitelisted.shl(4)

private fun Boolean.shl(bitCount: Int) = if (this) 1 shl bitCount else 0