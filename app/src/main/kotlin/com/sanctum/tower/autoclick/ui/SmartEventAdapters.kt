package com.sanctum.tower.autoclick.ui

import android.graphics.BitmapFactory
import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.core.view.isVisible
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.sanctum.tower.R
import com.sanctum.tower.autoclick.model.DetectionAreaMode
import com.sanctum.tower.autoclick.model.SmartAction
import com.sanctum.tower.autoclick.model.SmartCondition
import com.sanctum.tower.autoclick.model.SmartEvent
import com.sanctum.tower.autoclick.model.SystemActionType
import com.sanctum.tower.databinding.ItemAutoclickStepBinding
import java.io.File

class SmartConditionsAdapter(
    private val onPickOrCapture: (SmartCondition) -> Unit,
    private val onEdit: (SmartCondition) -> Unit,
    private val onDelete: (SmartCondition) -> Unit
) : ListAdapter<SmartCondition, SmartConditionsAdapter.Holder>(DIFF) {

    companion object {
        val DIFF = object : DiffUtil.ItemCallback<SmartCondition>() {
            override fun areItemsTheSame(oldItem: SmartCondition, newItem: SmartCondition): Boolean =
                oldItem.id == newItem.id

            override fun areContentsTheSame(oldItem: SmartCondition, newItem: SmartCondition): Boolean =
                oldItem == newItem
        }
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
        val binding = ItemAutoclickStepBinding.inflate(
            LayoutInflater.from(parent.context),
            parent,
            false
        )
        return Holder(binding)
    }

    override fun onBindViewHolder(holder: Holder, position: Int) {
        holder.bind(getItem(position))
    }

    inner class Holder(private val binding: ItemAutoclickStepBinding) :
        RecyclerView.ViewHolder(binding.root) {

        fun bind(item: SmartCondition) {
            val ctx = binding.root.context
            when (item) {
                is SmartCondition.ImageCondition -> {
                    binding.ivStepIcon.setImageResource(R.drawable.ic_outline_crop_free)
                    binding.tvStepTitle.text = item.name.ifBlank {
                        ctx.getString(R.string.autoclick_cond_image)
                    }
                    val areaStr = ctx.getString(
                        when (item.detectionAreaMode) {
                            DetectionAreaMode.WHOLE_SCREEN -> R.string.autoclick_area_whole
                            DetectionAreaMode.IN_AREA -> R.string.autoclick_area_in_area
                            DetectionAreaMode.EXACT -> R.string.autoclick_area_exact
                        }
                    )
                    val tplStatus = if (item.templatePath.isNotBlank() && File(item.templatePath).isFile) {
                        ctx.getString(R.string.autoclick_template_captured, item.width, item.height)
                    } else {
                        ctx.getString(R.string.autoclick_template_missing)
                    }
                    binding.tvStepSubtitle.text = ctx.getString(
                        R.string.autoclick_cond_image_summary,
                        tplStatus,
                        item.thresholdPercent,
                        areaStr
                    )
                    val thumb = if (item.templatePath.isNotBlank() && File(item.templatePath).isFile) {
                        runCatching { BitmapFactory.decodeFile(item.templatePath) }.getOrNull()
                    } else null
                    if (thumb != null) {
                        binding.ivStepThumb.isVisible = true
                        binding.ivStepThumb.setImageBitmap(thumb)
                    } else {
                        binding.ivStepThumb.isVisible = false
                        binding.ivStepThumb.setImageDrawable(null)
                    }
                    binding.btnStepPick.isVisible = true
                }

                is SmartCondition.TimerCondition -> {
                    binding.ivStepThumb.isVisible = false
                    binding.ivStepIcon.setImageResource(R.drawable.ic_outline_pause)
                    binding.tvStepTitle.text = item.name.ifBlank {
                        ctx.getString(R.string.autoclick_cond_timer)
                    }
                    binding.tvStepSubtitle.text = ctx.getString(
                        R.string.autoclick_cond_timer_summary,
                        item.durationMs
                    )
                    binding.btnStepPick.isVisible = false
                }

                is SmartCondition.CounterCondition -> {
                    binding.ivStepThumb.isVisible = false
                    binding.ivStepIcon.setImageResource(R.drawable.ic_outline_shield)
                    binding.tvStepTitle.text = item.name.ifBlank {
                        ctx.getString(R.string.autoclick_cond_counter)
                    }
                    binding.tvStepSubtitle.text = ctx.getString(
                        R.string.autoclick_cond_counter_summary,
                        item.counterName,
                        item.comparison.symbol(),
                        item.value
                    )
                    binding.btnStepPick.isVisible = false
                }

                is SmartCondition.BroadcastCondition -> {
                    binding.ivStepThumb.isVisible = false
                    binding.ivStepIcon.setImageResource(R.drawable.ic_outline_bolt)
                    binding.tvStepTitle.text = item.name.ifBlank {
                        ctx.getString(R.string.autoclick_cond_broadcast)
                    }
                    binding.tvStepSubtitle.text = ctx.getString(
                        R.string.autoclick_cond_broadcast_summary,
                        item.action.ifBlank { "—" }
                    )
                    binding.btnStepPick.isVisible = false
                }
            }

            binding.root.setOnClickListener { onEdit(item) }
            binding.btnStepPick.setOnClickListener { onPickOrCapture(item) }
            binding.btnStepEdit.setOnClickListener { onEdit(item) }
            binding.btnStepDelete.setOnClickListener { onDelete(item) }
        }
    }
}

class SmartActionsAdapter(
    private val allEventsProvider: () -> List<SmartEvent>,
    private val onPick: (SmartAction) -> Unit,
    private val onEdit: (SmartAction) -> Unit,
    private val onDelete: (SmartAction) -> Unit
) : ListAdapter<SmartAction, SmartActionsAdapter.Holder>(DIFF) {

    companion object {
        val DIFF = object : DiffUtil.ItemCallback<SmartAction>() {
            override fun areItemsTheSame(oldItem: SmartAction, newItem: SmartAction): Boolean =
                oldItem.id == newItem.id

            override fun areContentsTheSame(oldItem: SmartAction, newItem: SmartAction): Boolean =
                oldItem == newItem
        }
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
        val binding = ItemAutoclickStepBinding.inflate(
            LayoutInflater.from(parent.context),
            parent,
            false
        )
        return Holder(binding)
    }

    override fun onBindViewHolder(holder: Holder, position: Int) {
        holder.bind(getItem(position))
    }

    inner class Holder(private val binding: ItemAutoclickStepBinding) :
        RecyclerView.ViewHolder(binding.root) {

        fun bind(item: SmartAction) {
            val ctx = binding.root.context
            binding.ivStepThumb.isVisible = false
            when (item) {
                is SmartAction.ClickAction -> {
                    binding.ivStepIcon.setImageResource(R.drawable.ic_outline_touch_app)
                    binding.tvStepTitle.text = if (item.clickOnDetected) {
                        ctx.getString(R.string.autoclick_step_click_detected_title)
                    } else {
                        ctx.getString(R.string.autoclick_step_click_title, item.x, item.y)
                    }
                    binding.tvStepSubtitle.text = ctx.getString(
                        R.string.autoclick_step_click_meta,
                        item.pressDurationMs
                    )
                    binding.btnStepPick.isVisible = !item.clickOnDetected
                }

                is SmartAction.SwipeAction -> {
                    binding.ivStepIcon.setImageResource(R.drawable.ic_outline_crop_free)
                    binding.tvStepTitle.text = ctx.getString(
                        R.string.autoclick_step_swipe_title,
                        item.fromX,
                        item.fromY,
                        item.toX,
                        item.toY
                    )
                    binding.tvStepSubtitle.text = if (item.waypoints.isNotEmpty()) {
                        ctx.getString(
                            R.string.autoclick_step_swipe_meta_waypoints,
                            item.swipeDurationMs,
                            item.waypoints.size + 2
                        )
                    } else {
                        ctx.getString(
                            R.string.autoclick_step_swipe_meta,
                            item.swipeDurationMs
                        )
                    }
                    binding.btnStepPick.isVisible = true
                }

                is SmartAction.PauseAction -> {
                    binding.ivStepIcon.setImageResource(R.drawable.ic_outline_pause)
                    binding.tvStepTitle.text = ctx.getString(
                        R.string.autoclick_step_pause_title,
                        item.pauseDurationMs
                    )
                    binding.tvStepSubtitle.text = ctx.getString(R.string.autoclick_act_pause)
                    binding.btnStepPick.isVisible = false
                }

                is SmartAction.CounterOperationAction -> {
                    binding.ivStepIcon.setImageResource(R.drawable.ic_outline_shield)
                    val valRef = item.valueCounterName?.trim().orEmpty()
                    binding.tvStepTitle.text = if (valRef.isNotEmpty()) {
                        ctx.getString(
                            R.string.autoclick_step_counter_ref_title,
                            item.counterName,
                            item.operation.symbol(),
                            valRef
                        )
                    } else {
                        ctx.getString(
                            R.string.autoclick_step_counter_title,
                            item.counterName,
                            item.operation.symbol(),
                            item.value
                        )
                    }
                    binding.tvStepSubtitle.text = ctx.getString(R.string.autoclick_act_counter)
                    binding.btnStepPick.isVisible = false
                }

                is SmartAction.ToggleEventAction -> {
                    binding.ivStepIcon.setImageResource(R.drawable.ic_outline_play_arrow)
                    val eff = item.effectiveChanges()
                    if (item.stopScenario) {
                        binding.tvStepTitle.setText(R.string.autoclick_step_stop_scenario)
                    } else if (eff.isEmpty()) {
                        binding.tvStepTitle.setText(R.string.autoclick_step_toggle_none_title)
                    } else if (eff.size == 1) {
                        val ch = eff.first()
                        val effectiveType = if (item.toggleAll) item.toggleAllType else ch.toggleType
                        val targetName = allEventsProvider()
                            .firstOrNull { it.id == ch.targetEventId }
                            ?.name
                            ?: ch.targetEventId.ifBlank { "—" }
                        binding.tvStepTitle.text = ctx.getString(
                            R.string.autoclick_step_toggle_title,
                            "${effectiveType.symbol()} $targetName"
                        )
                    } else {
                        binding.tvStepTitle.text = ctx.getString(
                            R.string.autoclick_step_toggle_multi_title,
                            eff.size
                        )
                    }
                    binding.tvStepSubtitle.text = ctx.getString(R.string.autoclick_act_toggle_event)
                    binding.btnStepPick.isVisible = false
                }

                is SmartAction.IntentAction -> {
                    binding.ivStepIcon.setImageResource(R.drawable.ic_outline_bolt)
                    val label = item.name.takeIf { it.isNotBlank() && it != "Intent" }
                        ?: item.action.ifBlank {
                            if (item.packageName.isNotBlank() && item.className.isNotBlank()) {
                                "${item.packageName}/${item.className}"
                            } else {
                                item.packageName.ifBlank { "—" }
                            }
                        }
                    binding.tvStepTitle.text = ctx.getString(R.string.autoclick_step_intent_title, label)
                    binding.tvStepSubtitle.text = ctx.getString(
                        if (item.isBroadcast) {
                            R.string.autoclick_step_intent_subtitle_broadcast
                        } else {
                            R.string.autoclick_step_intent_subtitle_activity
                        },
                        item.extras.size
                    )
                    binding.btnStepPick.isVisible = false
                }

                is SmartAction.WriteTextAction -> {
                    binding.ivStepIcon.setImageResource(R.drawable.ic_outline_edit)
                    binding.tvStepTitle.text = ctx.getString(
                        R.string.autoclick_step_write_text_title,
                        item.text.ifBlank { "—" }
                    )
                    binding.tvStepSubtitle.text = if (item.validateInput) {
                        "${ctx.getString(R.string.autoclick_act_write_text)} • ${ctx.getString(R.string.autoclick_write_text_validate_title)}"
                    } else {
                        ctx.getString(R.string.autoclick_act_write_text)
                    }
                    binding.btnStepPick.isVisible = false
                }

                is SmartAction.SystemAction -> {
                    binding.ivStepIcon.setImageResource(R.drawable.ic_outline_settings)
                    val typeLabel = ctx.getString(
                        when (item.type) {
                            SystemActionType.BACK -> R.string.autoclick_system_type_back
                            SystemActionType.HOME -> R.string.autoclick_system_type_home
                            SystemActionType.RECENT_APPS -> R.string.autoclick_system_type_recents
                        }
                    )
                    binding.tvStepTitle.text = ctx.getString(R.string.autoclick_step_system_title, typeLabel)
                    binding.tvStepSubtitle.text = ctx.getString(R.string.autoclick_act_system)
                    binding.btnStepPick.isVisible = false
                }

                is SmartAction.NotificationAction -> {
                    binding.ivStepIcon.setImageResource(R.drawable.ic_outline_bolt)
                    binding.tvStepTitle.text = ctx.getString(
                        R.string.autoclick_step_notification_title,
                        item.message.ifBlank { item.name.ifBlank { "—" } }
                    )
                    binding.tvStepSubtitle.text = ctx.getString(R.string.autoclick_act_notification)
                    binding.btnStepPick.isVisible = false
                }
            }

            binding.root.setOnClickListener { onEdit(item) }
            binding.btnStepPick.setOnClickListener { onPick(item) }
            binding.btnStepEdit.setOnClickListener { onEdit(item) }
            binding.btnStepDelete.setOnClickListener { onDelete(item) }
        }
    }
}
