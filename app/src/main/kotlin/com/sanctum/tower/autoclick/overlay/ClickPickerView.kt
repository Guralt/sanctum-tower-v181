package com.sanctum.tower.autoclick.overlay

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PointF
import android.graphics.RadialGradient
import android.graphics.Shader
import android.os.Handler
import android.os.Looper
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import android.view.animation.AccelerateDecelerateInterpolator
import com.sanctum.tower.R
import kotlin.math.roundToInt

/**
 * Faithful port of Smart-AutoClicker's PositionSelectorMenu + ClickBriefRenderer interaction:
 * - Tapping anywhere immediately places the selector ring; dragging moves it 1:1.
 * - Renders outer halo ring (28dp radius, 6dp stroke), pulsing press feedback, radial gradient glow,
 *   and crisp inner pinpoint (3dp radius) without darkening the underlying screen.
 */
class ClickPickerView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    private val density = context.resources.displayMetrics.density
    private val outerRadiusDefault = 28f * density
    private val innerRadius = 3f * density
    private val ringThickness = 6f * density
    private val glowRadius = outerRadiusDefault * 1.75f
    private val haloColor = context.getColor(R.color.color_sanctum_halo)

    private var position: PointF? = null
    private var animatedOuterRadius = outerRadiusDefault
    private var isDragging = false

    private val screenLoc = IntArray(2)

    var onPositionChanged: ((screenX: Int?, screenY: Int?, isDragging: Boolean) -> Unit)? = null

    private val outerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = haloColor
        style = Paint.Style.STROKE
        strokeWidth = ringThickness
    }

    private val outerBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(180, 3, 29, 48)
        style = Paint.Style.STROKE
        strokeWidth = ringThickness + 2f * density
    }

    private val innerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        style = Paint.Style.FILL
    }

    private val innerBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = haloColor
        style = Paint.Style.STROKE
        strokeWidth = 1.5f * density
    }

    private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private var pulseAnimator: ValueAnimator? = null
    private var pulseForward = true

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        startPulse()
    }

    override fun onDetachedFromWindow() {
        stopPulse()
        super.onDetachedFromWindow()
    }

    fun setScreenPosition(screenX: Int?, screenY: Int?) {
        if (screenX == null || screenY == null || screenX < 0 || screenY < 0) {
            position = null
            invalidate()
            notifyChanged(isDragging = false)
            return
        }
        getLocationOnScreen(screenLoc)
        val lx = (screenX - screenLoc[0]).toFloat().coerceIn(0f, width.toFloat().coerceAtLeast(1f))
        val ly = (screenY - screenLoc[1]).toFloat().coerceIn(0f, height.toFloat().coerceAtLeast(1f))
        position = PointF(lx, ly)
        invalidate()
        notifyChanged(isDragging = false)
    }

    fun nudgeBy(dx: Int, dy: Int) {
        val w = width.toFloat().coerceAtLeast(1f)
        val h = height.toFloat().coerceAtLeast(1f)
        val current = position ?: PointF(w / 2f, h / 2f)
        position = PointF(
            (current.x + dx).coerceIn(0f, w),
            (current.y + dy).coerceIn(0f, h)
        )
        invalidate()
        notifyChanged(isDragging = false)
    }

    fun getScreenPosition(): Pair<Int, Int>? {
        val pos = position ?: return null
        getLocationOnScreen(screenLoc)
        return (pos.x + screenLoc[0]).roundToInt().coerceAtLeast(0) to
            (pos.y + screenLoc[1]).roundToInt().coerceAtLeast(0)
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        val w = width.toFloat().coerceAtLeast(1f)
        val h = height.toFloat().coerceAtLeast(1f)
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                isDragging = true
                stopPulse()
                animatedOuterRadius = outerRadiusDefault
                position = PointF(event.x.coerceIn(0f, w), event.y.coerceIn(0f, h))
                invalidate()
                notifyChanged(isDragging = true)
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                position = PointF(event.x.coerceIn(0f, w), event.y.coerceIn(0f, h))
                invalidate()
                notifyChanged(isDragging = true)
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                isDragging = false
                position = PointF(event.x.coerceIn(0f, w), event.y.coerceIn(0f, h))
                invalidate()
                notifyChanged(isDragging = false)
                startPulse()
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val pos = position ?: return

        glowPaint.shader = RadialGradient(
            pos.x,
            pos.y,
            glowRadius,
            Color.argb(68, Color.red(haloColor), Color.green(haloColor), Color.blue(haloColor)),
            Color.TRANSPARENT,
            Shader.TileMode.CLAMP
        )
        canvas.drawCircle(pos.x, pos.y, glowRadius, glowPaint)

        // Subtle crosshair ticks outside ring for exact targeting
        val tickInner = animatedOuterRadius + 5f * density
        val tickOuter = animatedOuterRadius + 13f * density
        canvas.drawLine(pos.x - tickOuter, pos.y, pos.x - tickInner, pos.y, outerBorderPaint.apply { strokeWidth = 2f * density })
        canvas.drawLine(pos.x + tickInner, pos.y, pos.x + tickOuter, pos.y, outerBorderPaint)
        canvas.drawLine(pos.x, pos.y - tickOuter, pos.x, pos.y - tickInner, outerBorderPaint)
        canvas.drawLine(pos.x, pos.y + tickInner, pos.x, pos.y + tickOuter, outerBorderPaint)

        outerBorderPaint.strokeWidth = ringThickness + 2f * density
        canvas.drawCircle(pos.x, pos.y, animatedOuterRadius, outerBorderPaint)
        canvas.drawCircle(pos.x, pos.y, animatedOuterRadius, outerPaint)

        canvas.drawCircle(pos.x, pos.y, innerRadius, innerPaint)
        canvas.drawCircle(pos.x, pos.y, innerRadius, innerBorderPaint)
    }

    private fun notifyChanged(isDragging: Boolean) {
        val screen = getScreenPosition()
        onPositionChanged?.invoke(screen?.first, screen?.second, isDragging)
    }

    private fun startPulse() {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            mainHandler.post { startPulse() }
            return
        }
        stopPulse()
        pulseForward = true
        scheduleNextPulse(delayMs = 200L)
    }

    private fun scheduleNextPulse(delayMs: Long) {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            mainHandler.post { scheduleNextPulse(delayMs) }
            return
        }
        val from = if (pulseForward) outerRadiusDefault else outerRadiusDefault * 0.75f
        val to = if (pulseForward) outerRadiusDefault * 0.75f else outerRadiusDefault
        pulseAnimator = ValueAnimator.ofFloat(from, to).apply {
            duration = 250L
            startDelay = delayMs
            interpolator = AccelerateDecelerateInterpolator()
            addUpdateListener { anim ->
                animatedOuterRadius = anim.animatedValue as Float
                if (position != null) invalidate()
            }
            addListener(object : AnimatorListenerAdapter() {
                private var cancelled = false
                override fun onAnimationCancel(animation: Animator) {
                    cancelled = true
                }
                override fun onAnimationEnd(animation: Animator) {
                    if (!cancelled && isAttachedToWindow && !isDragging) {
                        val nextDelay = if (pulseForward) 120L else 500L
                        pulseForward = !pulseForward
                        scheduleNextPulse(nextDelay)
                    }
                }
            })
            start()
        }
    }

    private fun stopPulse() {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            mainHandler.post { stopPulse() }
            return
        }
        pulseAnimator?.cancel()
        pulseAnimator = null
    }
}
