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
 * Container for the persistent Sanctum Tower daemon stage.
 * Tracks downward scroll-exit drags in screen coordinates (`rawY`) from either the top
 * header card or the top of the daemon scroll list so Home and the bottom navigator descend
 * seamlessly into place with zero coordinate-feedback jitter.
 */
class DaemonScrollStageLayout @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : FrameLayout(context, attrs, defStyleAttr) {

    interface OnStageExitPullListener {
        fun onPullStart()
        fun onPullProgress(dragDownPx: Float)
        fun onPullRelease(dragDownPx: Float, velocityY: Float)
        fun onPullCancel()
    }

    var onStageExitPullListener: OnStageExitPullListener? = null
    var canScrollListUp: (() -> Boolean)? = null
    var headerHitBottomPx: Int = (110f * resources.displayMetrics.density).toInt()

    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop
    private var downRawX = 0f
    private var downRawY = 0f
    private var inHeaderDown = false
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
        val listener = onStageExitPullListener ?: return super.onInterceptTouchEvent(ev)
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downRawX = ev.rawX
                downRawY = ev.rawY
                inHeaderDown = ev.y <= headerHitBottomPx
                interceptingExit = false
                recycleVelocityTracker()
                velocityTracker = VelocityTracker.obtain()
                trackRawMovement(ev)
            }

            MotionEvent.ACTION_MOVE -> {
                trackRawMovement(ev)
                val dy = ev.rawY - downRawY
                val dx = ev.rawX - downRawX
                if (dy > touchSlop && abs(dy) > abs(dx) * 1.15f) {
                    val atListTop = canScrollListUp?.invoke() != true
                    if (inHeaderDown || atListTop) {
                        interceptingExit = true
                        parent?.requestDisallowInterceptTouchEvent(true)
                        listener.onPullStart()
                        listener.onPullProgress(dy.coerceAtLeast(0f))
                        return true
                    }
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
            val listener = onStageExitPullListener
            trackRawMovement(event)
            when (event.actionMasked) {
                MotionEvent.ACTION_MOVE -> {
                    val dragDownPx = (event.rawY - downRawY).coerceAtLeast(0f)
                    listener?.onPullProgress(dragDownPx)
                    return true
                }

                MotionEvent.ACTION_UP -> {
                    val dragDownPx = (event.rawY - downRawY).coerceAtLeast(0f)
                    velocityTracker?.computeCurrentVelocity(1000)
                    val velY = velocityTracker?.yVelocity ?: 0f
                    recycleVelocityTracker()
                    interceptingExit = false
                    parent?.requestDisallowInterceptTouchEvent(false)
                    listener?.onPullRelease(dragDownPx, velY)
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
