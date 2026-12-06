package com.sanctum.tower.autoclick.ui

import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.sanctum.tower.R
import com.sanctum.tower.autoclick.model.SmartEvent
import com.sanctum.tower.databinding.ItemAutoclickEventBinding

class SmartEventsAdapter(
    private val onEditEvent: (SmartEvent) -> Unit,
    private val onDeleteEvent: (SmartEvent) -> Unit
) : ListAdapter<SmartEvent, SmartEventsAdapter.Holder>(DIFF) {

    companion object {
        val DIFF = object : DiffUtil.ItemCallback<SmartEvent>() {
            override fun areItemsTheSame(oldItem: SmartEvent, newItem: SmartEvent): Boolean =
                oldItem.id == newItem.id

            override fun areContentsTheSame(oldItem: SmartEvent, newItem: SmartEvent): Boolean =
                oldItem == newItem
        }
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
        val binding = ItemAutoclickEventBinding.inflate(
            LayoutInflater.from(parent.context),
            parent,
            false
        )
        return Holder(binding)
    }

    override fun onBindViewHolder(holder: Holder, position: Int) {
        holder.bind(getItem(position))
    }

    inner class Holder(private val binding: ItemAutoclickEventBinding) :
        RecyclerView.ViewHolder(binding.root) {

        fun bind(item: SmartEvent) {
            val ctx = binding.root.context
            binding.tvEventName.text = item.name
            binding.tvEventMeta.text = ctx.getString(
                R.string.autoclick_event_meta,
                item.priority,
                item.conditionOperator.name,
                item.conditions.size,
                item.actions.size
            )
            binding.tvEventEnabledBadge.setText(
                if (item.enabledOnStart) R.string.label_enabled else R.string.label_disabled
            )
            binding.tvEventEnabledBadge.setTextColor(
                ctx.getColor(
                    if (item.enabledOnStart) R.color.color_sanctum_halo else R.color.md_theme_onSurfaceVariant
                )
            )
            binding.root.setOnClickListener { onEditEvent(item) }
            binding.btnEventEdit.setOnClickListener { onEditEvent(item) }
            binding.btnEventDelete.setOnClickListener { onDeleteEvent(item) }
        }
    }
}
