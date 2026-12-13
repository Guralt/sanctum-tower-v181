package com.sanctum.tower.views

import android.annotation.SuppressLint
import android.content.Context
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.ViewConfiguration
import android.widget.FrameLayout
import kotlin.math.abs

/**
 * Container for the persistent horizontal FruLink stage sliding in from the left screen edge.
 * Tracks leftward exit drags (`dx < 0`) in screen coordinates (`rawX`) so the panel glides
 * shut seamlessly alongside MainActivity's horizontal offset without competing with vertical lists.
 */
class FruLinkScrollStageLayout @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : FrameLayout(context, attrs, defStyleAttr) {

    interface OnHorizontalStageExitListener {
        fun onPullStart()
        fun onPullProgress(dragLeftPx: Float)
        fun onPullRelease(dragLeftPx: Float, velocityX: Float)
        fun onPullCancel()
    }

    var onStageExitListener: OnHorizontalStageExitListener? = null

    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop
    private var downRawX = 0f
    private var downRawY = 0f
    private var interceptingExit = false
    private var velocityTracker: VelocityTracker? = null

    private fun trackRawMovement(event: MotionEvent) {
        val tracker = velocityTracker ?: return
        val copy = MotionEvent.obtain(event)
        copy.setLocation(event.rawX, event.rawY)
        tracker.addMovement(copy)
        copy.recycle()
    }

    private fun recycleVelocityTracker() {
        velocityTracker?.recycle()
        velocityTracker = null
    }

    override fun onDetachedFromWindow() {
        recycleVelocityTracker()
        super.onDetachedFromWindow()
    }

    override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
        val listener = onStageExitListener ?: return super.onInterceptTouchEvent(ev)
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downRawX = ev.rawX
                downRawY = ev.rawY
                interceptingExit = false
                recycleVelocityTracker()
                velocityTracker = VelocityTracker.obtain()
                trackRawMovement(ev)
            }

            MotionEvent.ACTION_MOVE -> {
                trackRawMovement(ev)
                val dx = ev.rawX - downRawX
                val dy = ev.rawY - downRawY
                if (dx < -touchSlop && abs(dx) > abs(dy) * 1.35f) {
                    interceptingExit = true
                    parent?.requestDisallowInterceptTouchEvent(true)
                    listener.onPullStart()
                    listener.onPullProgress((-dx).coerceAtLeast(0f))
                    return true
                }
            }

            MotionEvent.ACTION_UP,
            MotionEvent.ACTION_CANCEL -> {
                interceptingExit = false
                recycleVelocityTracker()
            }
        }
        return super.onInterceptTouchEvent(ev)
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (interceptingExit) {
            val listener = onStageExitListener
            trackRawMovement(event)
            when (event.actionMasked) {
                MotionEvent.ACTION_MOVE -> {
                    val dragLeftPx = (downRawX - event.rawX).coerceAtLeast(0f)
                    listener?.onPullProgress(dragLeftPx)
                    return true
                }

                MotionEvent.ACTION_UP -> {
                    val dragLeftPx = (downRawX - event.rawX).coerceAtLeast(0f)
                    velocityTracker?.computeCurrentVelocity(1000)
                    val velX = velocityTracker?.xVelocity ?: 0f
                    recycleVelocityTracker()
                    interceptingExit = false
                    parent?.requestDisallowInterceptTouchEvent(false)
                    listener?.onPullRelease(dragLeftPx, velX)
                    return true
                }

                MotionEvent.ACTION_CANCEL -> {
                    recycleVelocityTracker()
                    interceptingExit = false
                    parent?.requestDisallowInterceptTouchEvent(false)
                    listener?.onPullCancel()
                    return true
                }
            }
        }
        return super.onTouchEvent(event)
    }
}
