package com.sanctum.tower.autoclick.ui

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.sanctum.tower.R
import com.sanctum.tower.autoclick.AutoClickLog
import com.sanctum.tower.autoclick.model.AutoClickScenario
import com.sanctum.tower.databinding.ItemAutoClickScenarioBinding

class AutoClickListAdapter(
    private val onLaunchOverlay: (AutoClickScenario) -> Unit,
    private val onEdit: (AutoClickScenario) -> Unit,
    private val onMoreMenu: (AutoClickScenario, View) -> Unit
) : ListAdapter<AutoClickScenario, AutoClickListAdapter.Holder>(DIFF) {

    companion object {
        val DIFF = object : DiffUtil.ItemCallback<AutoClickScenario>() {
            override fun areItemsTheSame(
                oldItem: AutoClickScenario,
                newItem: AutoClickScenario
            ): Boolean = oldItem.id == newItem.id

            override fun areContentsTheSame(
                oldItem: AutoClickScenario,
                newItem: AutoClickScenario
            ): Boolean = oldItem == newItem
        }
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
        val binding = ItemAutoClickScenarioBinding.inflate(
            LayoutInflater.from(parent.context),
            parent,
            false
        )
        return Holder(binding)
    }

    override fun onBindViewHolder(holder: Holder, position: Int) {
        holder.bind(getItem(position))
    }

    inner class Holder(private val binding: ItemAutoClickScenarioBinding) :
        RecyclerView.ViewHolder(binding.root) {

        fun bind(item: AutoClickScenario) {
            val ctx = binding.root.context
            binding.tvScenarioName.text = item.name
            when (item) {
                is AutoClickScenario.RegularScenario -> {
                    binding.tvScenarioMode.setText(R.string.autoclick_mode_regular)
                    val repLabel = if (item.repeatUnlimited || item.repeatCount <= 0) {
                        ctx.getString(R.string.autoclick_repeat_infinite)
                    } else {
                        ctx.getString(R.string.autoclick_repeat_count, item.repeatCount.coerceAtLeast(1))
                    }
                    binding.tvScenarioMeta.text = ctx.getString(
                        R.string.autoclick_regular_meta,
                        item.steps.size,
                        item.intervalMs,
                        repLabel
                    )
                }
                is AutoClickScenario.SmartScenario -> {
                    binding.tvScenarioMode.setText(R.string.autoclick_mode_smart)
                    val condCount = item.events.sumOf { it.conditions.size }
                    val actCount = item.events.sumOf { it.actions.size }
                    binding.tvScenarioMeta.text = ctx.getString(
                        R.string.autoclick_smart_meta,
                        item.events.size,
                        condCount,
                        actCount
                    )
                }
            }

            binding.root.setOnClickListener { onEdit(item) }
            binding.btnScenarioEdit.setOnClickListener { onEdit(item) }
            binding.btnScenarioOverlay.setOnClickListener {
                AutoClickLog.d("adapter btn_scenario_overlay tap id=${item.id} mode=${item.mode}")
                onLaunchOverlay(item)
            }
            binding.btnScenarioMore.setOnClickListener { onMoreMenu(item, it) }
        }
    }
}
