package com.sanctum.tower.views

import android.annotation.SuppressLint
import android.content.Context
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.ViewConfiguration
import androidx.constraintlayout.widget.ConstraintLayout
import kotlin.math.abs

/**
 * Root stage container that recognizes deliberate left-edge rightward swipes (`rawX`) to open
 * the horizontal FruLink drawer without interfering with Android system edge-back or Home tabs.
 */
class SanctumStageRootLayout @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : ConstraintLayout(context, attrs, defStyleAttr) {

    interface OnLeftEdgePullListener {
        fun canStartEdgePull(): Boolean
        fun onEdgePullStart()
        fun onEdgePullProgress(dragRightPx: Float)
        fun onEdgePullRelease(dragRightPx: Float, velocityX: Float)
        fun onEdgePullCancel()
    }

    var onLeftEdgePullListener: OnLeftEdgePullListener? = null

    private val density = resources.displayMetrics.density
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop
    private val edgeZoneWidthPx = 56f * density

    private var downRawX = 0f
    private var downRawY = 0f
    private var trackingEdgeDown = false
    private var interceptingEdge = false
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
        val listener = onLeftEdgePullListener ?: return super.onInterceptTouchEvent(ev)
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downRawX = ev.rawX
                downRawY = ev.rawY
                interceptingEdge = false
                trackingEdgeDown = ev.rawX <= edgeZoneWidthPx && listener.canStartEdgePull()
                recycleVelocityTracker()
                if (trackingEdgeDown) {
                    velocityTracker = VelocityTracker.obtain()
                    trackRawMovement(ev)
                }
            }

            MotionEvent.ACTION_MOVE -> {
                if (trackingEdgeDown) {
                    trackRawMovement(ev)
                    val dx = ev.rawX - downRawX
                    val dy = ev.rawY - downRawY
                    if (dx > touchSlop && abs(dx) > abs(dy) * 1.35f) {
                        interceptingEdge = true
                        trackingEdgeDown = false
                        parent?.requestDisallowInterceptTouchEvent(true)
                        listener.onEdgePullStart()
                        listener.onEdgePullProgress(dx.coerceAtLeast(0f))
                        return true
                    } else if (abs(dy) > touchSlop * 1.2f) {
                        trackingEdgeDown = false
                        recycleVelocityTracker()
                    }
                }
            }

            MotionEvent.ACTION_UP,
            MotionEvent.ACTION_CANCEL -> {
                trackingEdgeDown = false
                interceptingEdge = false
                recycleVelocityTracker()
            }
        }
        return super.onInterceptTouchEvent(ev)
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (interceptingEdge) {
            val listener = onLeftEdgePullListener
            trackRawMovement(event)
            when (event.actionMasked) {
                MotionEvent.ACTION_MOVE -> {
                    val dragRightPx = (event.rawX - downRawX).coerceAtLeast(0f)
                    listener?.onEdgePullProgress(dragRightPx)
                    return true
                }

                MotionEvent.ACTION_UP -> {
                    val dragRightPx = (event.rawX - downRawX).coerceAtLeast(0f)
                    velocityTracker?.computeCurrentVelocity(1000)
                    val velX = velocityTracker?.xVelocity ?: 0f
                    recycleVelocityTracker()
                    interceptingEdge = false
                    trackingEdgeDown = false
                    parent?.requestDisallowInterceptTouchEvent(false)
                    listener?.onEdgePullRelease(dragRightPx, velX)
                    return true
                }

                MotionEvent.ACTION_CANCEL -> {
                    recycleVelocityTracker()
                    interceptingEdge = false
                    trackingEdgeDown = false
                    parent?.requestDisallowInterceptTouchEvent(false)
                    listener?.onEdgePullCancel()
                    return true
                }
            }
        }
        return super.onTouchEvent(event)
    }
}
