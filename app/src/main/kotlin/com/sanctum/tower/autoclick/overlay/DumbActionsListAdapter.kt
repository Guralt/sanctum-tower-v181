package com.sanctum.tower.autoclick.overlay

import android.annotation.SuppressLint
import android.content.Context
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.ImageButton
import android.widget.ImageView
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.textview.MaterialTextView
import com.sanctum.tower.R
import com.sanctum.tower.autoclick.model.RegularAction
import java.util.Collections

class DumbActionsListAdapter(
    private val context: Context,
    private val onItemClick: (position: Int, action: RegularAction) -> Unit,
    private val onDeleteClick: (position: Int, action: RegularAction) -> Unit,
    private val onOrderCommitted: (List<RegularAction>) -> Unit
) : RecyclerView.Adapter<DumbActionsListAdapter.ActionViewHolder>() {

    private val items = mutableListOf<RegularAction>()
    private var itemTouchHelper: ItemTouchHelper? = null

    fun submitList(steps: List<RegularAction>) {
        items.clear()
        items.addAll(steps)
        notifyDataSetChanged()
    }

    fun attachToRecyclerView(recyclerView: RecyclerView) {
        val callback = object : ItemTouchHelper.SimpleCallback(
            ItemTouchHelper.UP or ItemTouchHelper.DOWN,
            0
        ) {
            private var moved = false

            override fun isLongPressDragEnabled(): Boolean = false

            override fun onMove(
                rv: RecyclerView,
                viewHolder: RecyclerView.ViewHolder,
                target: RecyclerView.ViewHolder
            ): Boolean {
                val from = viewHolder.bindingAdapterPosition
                val to = target.bindingAdapterPosition
                if (from == RecyclerView.NO_POSITION || to == RecyclerView.NO_POSITION || from == to) {
                    return false
                }
                Collections.swap(items, from, to)
                notifyItemMoved(from, to)
                moved = true
                return true
            }

            override fun onSwiped(viewHolder: RecyclerView.ViewHolder, direction: Int) = Unit

            override fun clearView(rv: RecyclerView, viewHolder: RecyclerView.ViewHolder) {
                super.clearView(rv, viewHolder)
                if (moved) {
                    moved = false
                    notifyItemRangeChanged(0, items.size)
                    onOrderCommitted(items.toList())
                }
            }
        }
        val helper = ItemTouchHelper(callback)
        helper.attachToRecyclerView(recyclerView)
        itemTouchHelper = helper
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ActionViewHolder {
        val view = LayoutInflater.from(parent.context)
            .inflate(R.layout.item_autoclick_dumb_action_row, parent, false)
        return ActionViewHolder(view)
    }

    override fun getItemCount(): Int = items.size

    @SuppressLint("ClickableViewAccessibility")
    override fun onBindViewHolder(holder: ActionViewHolder, position: Int) {
        val step = items[position]
        holder.tvOrder.text = (position + 1).toString()
        holder.tvName.text = step.name.ifBlank { defaultNameFor(step) }

        when (step) {
            is RegularAction.Click -> {
                holder.ivType.setImageResource(R.drawable.ic_outline_touch_app)
                holder.tvSummary.text = context.getString(
                    R.string.autoclick_dumb_action_summary_click,
                    step.x,
                    step.y,
                    step.pressDurationMs
                )
            }
            is RegularAction.Swipe -> {
                holder.ivType.setImageResource(R.drawable.ic_outline_crop_free)
                holder.tvSummary.text = context.getString(
                    R.string.autoclick_dumb_action_summary_swipe,
                    step.fromX,
                    step.fromY,
                    step.toX,
                    step.toY,
                    step.swipeDurationMs
                )
            }
            is RegularAction.Pause -> {
                holder.ivType.setImageResource(R.drawable.ic_outline_timer)
                holder.tvSummary.text = context.getString(
                    R.string.autoclick_dumb_action_summary_pause,
                    step.pauseDurationMs
                )
            }
        }

        holder.tvRepeatBadge.text = if (step.isInfinite) {
            context.getString(R.string.autoclick_dumb_action_repeat_badge_inf)
        } else {
            context.getString(R.string.autoclick_dumb_action_repeat_badge_count, step.repeatCount.coerceAtLeast(1))
        }

        val blocksFollowing = step.isInfinite && position < items.lastIndex
        holder.tvWarning.visibility = if (blocksFollowing) View.VISIBLE else View.GONE

        holder.itemView.setOnClickListener {
            val pos = holder.bindingAdapterPosition
            if (pos != RecyclerView.NO_POSITION) {
                onItemClick(pos, items[pos])
            }
        }
        holder.btnDelete.setOnClickListener {
            val pos = holder.bindingAdapterPosition
            if (pos != RecyclerView.NO_POSITION) {
                onDeleteClick(pos, items[pos])
            }
        }
        holder.dragHandle.setOnTouchListener { _, ev ->
            if (ev.actionMasked == MotionEvent.ACTION_DOWN) {
                itemTouchHelper?.startDrag(holder)
                true
            } else {
                false
            }
        }
    }

    private fun defaultNameFor(step: RegularAction): String = when (step) {
        is RegularAction.Click -> "Click"
        is RegularAction.Swipe -> "Swipe"
        is RegularAction.Pause -> "Pause"
    }

    class ActionViewHolder(view: View) : RecyclerView.ViewHolder(view) {
        val tvOrder: MaterialTextView = view.findViewById(R.id.tv_row_order)
        val ivType: ImageView = view.findViewById(R.id.iv_row_type)
        val tvName: MaterialTextView = view.findViewById(R.id.tv_row_name)
        val tvSummary: MaterialTextView = view.findViewById(R.id.tv_row_summary)
        val tvWarning: MaterialTextView = view.findViewById(R.id.tv_row_warning)
        val tvRepeatBadge: MaterialTextView = view.findViewById(R.id.tv_row_repeat_badge)
        val btnDelete: ImageButton = view.findViewById(R.id.btn_row_delete)
        val dragHandle: ImageView = view.findViewById(R.id.btn_row_drag_handle)
    }
}
