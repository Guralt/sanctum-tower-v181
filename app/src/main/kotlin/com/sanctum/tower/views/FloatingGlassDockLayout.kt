package com.sanctum.tower.views

import android.content.Context
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Shader
import android.os.Build
import android.util.AttributeSet
import android.view.View
import android.view.ViewOutlineProvider
import android.widget.FrameLayout
import androidx.core.content.ContextCompat
import com.sanctum.tower.R
import com.sanctum.tower.utils.HTarget

internal object DockShapePath {
    fun dipPx(density: Float, height: Float): Float =
        (8f * density).coerceAtMost(height * 0.16f)

    fun build(w: Float, h: Float, density: Float, inset: Float, outPath: Path) {
        outPath.reset()
        if (w <= inset * 2f || h <= inset * 2f) return

        val l = inset
        val t = inset
        val r = w - inset
        val b = h - inset

        val dip = dipPx(density, b - t)
        val centerBottom = b - dip
        val endShoulderX = (28f * density).coerceAtMost((r - l) * 0.14f)
        val bottomCurveX = (48f * density).coerceAtMost((r - l) * 0.22f)
        val tipCornerR = (10f * density).coerceAtMost(dip + 4f * density)

        outPath.moveTo(l + endShoulderX, t)
        outPath.lineTo(r - endShoulderX, t)

        // Right end curves gently downward instead of ending in a straight vertical edge
        outPath.cubicTo(
            r - endShoulderX * 0.30f, t,
            r - 2f * density, t + (b - t) * 0.32f,
            r, b - tipCornerR
        )
        outPath.quadTo(r, b, r - tipCornerR, b)

        // Bottom edge dips at both ends
        outPath.cubicTo(
            r - bottomCurveX * 0.50f, b,
            r - bottomCurveX * 0.72f, centerBottom,
            r - bottomCurveX, centerBottom
        )
        outPath.lineTo(l + bottomCurveX, centerBottom)
        outPath.cubicTo(
            l + bottomCurveX * 0.72f, centerBottom,
            l + bottomCurveX * 0.50f, b,
            l + tipCornerR, b
        )

        // Left end curves gently upward back to top edge
        outPath.quadTo(l, b, l, b - tipCornerR)
        outPath.cubicTo(
            l + 2f * density, t + (b - t) * 0.32f,
            l + endShoulderX * 0.30f, t,
            l + endShoulderX, t
        )
        outPath.close()
    }
}

class FloatingGlassDockLayout @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : FrameLayout(context, attrs, defStyleAttr) {

    private val density = resources.displayMetrics.density
    private val clipPath = Path()
    private val borderPath = Path()
    private val highlightPath = Path()

    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.1f * density
    }
    private val highlightPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.0f * density
        strokeCap = Paint.Cap.ROUND
    }

    interface OnCenterPullListener {
        fun onPullStart()
        fun onPullProgress(dragUpPx: Float)
        fun onPullRelease(dragUpPx: Float, velocityY: Float)
        fun onPullCancel()
    }

    var onCenterPullListener: OnCenterPullListener? = null
    var onCenterPullUp: (() -> Unit)? = null

    private val touchSlop = android.view.ViewConfiguration.get(context).scaledTouchSlop
    private val pullThresholdPx = 52f * density
    private var downRawX = 0f
    private var downRawY = 0f
    private var trackingCenterPull = false
    private var interceptingPull = false
    private var velocityTracker: android.view.VelocityTracker? = null

    init {
        setWillNotDraw(false)
        clipChildren = true
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            outlineProvider = object : ViewOutlineProvider() {
                override fun getOutline(view: View, outline: Outline) {
                    if (view.width > 0 && view.height > 0 && !clipPath.isEmpty) {
                        outline.setPath(clipPath)
                    }
                }
            }
            clipToOutline = true
        }
    }

    private fun trackRawMovement(event: android.view.MotionEvent) {
        val tracker = velocityTracker ?: return
        val copy = android.view.MotionEvent.obtain(event)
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

    override fun onInterceptTouchEvent(ev: android.view.MotionEvent): Boolean {
        if ((onCenterPullListener == null && onCenterPullUp == null) || width <= 0) {
            return super.onInterceptTouchEvent(ev)
        }
        when (ev.actionMasked) {
            android.view.MotionEvent.ACTION_DOWN -> {
                downRawX = ev.rawX
                downRawY = ev.rawY
                interceptingPull = false
                // Center horizontal band (22%..78% of dock width) or top grip zone
                val inCenterBand = ev.x >= width * 0.22f && ev.x <= width * 0.78f
                val inTopZone = ev.y <= 22f * density
                trackingCenterPull = inCenterBand || inTopZone
                if (trackingCenterPull) {
                    recycleVelocityTracker()
                    velocityTracker = android.view.VelocityTracker.obtain()
                    trackRawMovement(ev)
                }
            }

            android.view.MotionEvent.ACTION_MOVE -> {
                if (trackingCenterPull) {
                    trackRawMovement(ev)
                    val dy = ev.rawY - downRawY
                    val dx = ev.rawX - downRawX
                    if (dy < -touchSlop && kotlin.math.abs(dy) > kotlin.math.abs(dx) * 1.15f) {
                        interceptingPull = true
                        parent?.requestDisallowInterceptTouchEvent(true)
                        onCenterPullListener?.onPullStart()
                        onCenterPullListener?.onPullProgress((-dy).coerceAtLeast(0f))
                        return true
                    }
                }
            }

            android.view.MotionEvent.ACTION_UP,
            android.view.MotionEvent.ACTION_CANCEL -> {
                trackingCenterPull = false
                interceptingPull = false
                recycleVelocityTracker()
            }
        }
        return super.onInterceptTouchEvent(ev)
    }

    @android.annotation.SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: android.view.MotionEvent): Boolean {
        if (interceptingPull) {
            trackRawMovement(event)
            when (event.actionMasked) {
                android.view.MotionEvent.ACTION_MOVE -> {
                    val dragUpPx = (downRawY - event.rawY).coerceAtLeast(0f)
                    val listener = onCenterPullListener
                    if (listener != null) {
                        listener.onPullProgress(dragUpPx)
                    } else {
                        val damped = -(dragUpPx * 0.42f).coerceAtMost(pullThresholdPx)
                        translationY = damped
                    }
                    return true
                }

                android.view.MotionEvent.ACTION_UP -> {
                    val dragUpPx = (downRawY - event.rawY).coerceAtLeast(0f)
                    velocityTracker?.computeCurrentVelocity(1000)
                    val velY = velocityTracker?.yVelocity ?: 0f
                    recycleVelocityTracker()
                    trackingCenterPull = false
                    interceptingPull = false
                    parent?.requestDisallowInterceptTouchEvent(false)

                    val listener = onCenterPullListener
                    if (listener != null) {
                        listener.onPullRelease(dragUpPx, velY)
                    } else {
                        val triggered = dragUpPx >= pullThresholdPx
                        animate().translationY(0f).setDuration(180L).start()
                        if (triggered) {
                            onCenterPullUp?.invoke()
                        }
                    }
                    return true
                }

                android.view.MotionEvent.ACTION_CANCEL -> {
                    recycleVelocityTracker()
                    trackingCenterPull = false
                    interceptingPull = false
                    parent?.requestDisallowInterceptTouchEvent(false)

                    val listener = onCenterPullListener
                    if (listener != null) {
                        listener.onPullCancel()
                    } else {
                        animate().translationY(0f).setDuration(180L).start()
                    }
                    return true
                }
            }
        }
        return super.onTouchEvent(event)
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (w <= 0 || h <= 0) return
        val wf = w.toFloat()
        val hf = h.toFloat()
        DockShapePath.build(wf, hf, density, inset = 0f, outPath = clipPath)
        DockShapePath.build(wf, hf, density, inset = 0.55f * density, outPath = borderPath)

        highlightPath.reset()
        val shoulder = (32f * density).coerceAtMost(wf * 0.18f)
        val topY = 1.25f * density
        highlightPath.moveTo(shoulder, topY)
        highlightPath.lineTo(wf - shoulder, topY)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            invalidateOutline()
        }
        updateFillShader(hf)
    }

    private fun updateFillShader(h: Float) {
        if (HTarget.S) {
            fillPaint.shader = null
            fillPaint.color = ContextCompat.getColor(context, R.color.color_glass_dock_blur_fill)
        } else {
            val topColor = ContextCompat.getColor(context, R.color.color_glass_dock_fallback_top)
            val bottomColor = ContextCompat.getColor(context, R.color.color_glass_dock_fallback_bottom)
            fillPaint.shader = LinearGradient(
                0f, 0f, 0f, h,
                topColor, bottomColor,
                Shader.TileMode.CLAMP
            )
        }
    }

    override fun dispatchDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f || clipPath.isEmpty) {
            super.dispatchDraw(canvas)
            return
        }

        borderPaint.color = ContextCompat.getColor(context, R.color.color_glass_dock_border)
        highlightPaint.color = ContextCompat.getColor(context, R.color.color_glass_dock_highlight)
        if (HTarget.S || fillPaint.shader == null) {
            updateFillShader(h)
        }

        val saveCount = canvas.save()
        canvas.clipPath(clipPath)

        val time = drawingTime
        var backdropDrawn = false
        for (i in 0 until childCount) {
            val child = getChildAt(i)
            if (child is BottomDockBackdropView) {
                if (child.visibility == VISIBLE) {
                    drawChild(canvas, child, time)
                }
                backdropDrawn = true
                // Overlay translucent tint / frosted fallback directly above blurred backdrop
                canvas.drawPath(clipPath, fillPaint)
            } else {
                if (!backdropDrawn && i == 0) {
                    canvas.drawPath(clipPath, fillPaint)
                    backdropDrawn = true
                }
                drawChild(canvas, child, time)
            }
        }
        if (!backdropDrawn) {
            canvas.drawPath(clipPath, fillPaint)
        }

        canvas.drawPath(highlightPath, highlightPaint)
        canvas.restoreToCount(saveCount)

        canvas.drawPath(borderPath, borderPaint)
    }
}
