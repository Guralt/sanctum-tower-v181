package com.sanctum.tower.autoclick.overlay

import android.animation.ArgbEvaluator
import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PathMeasure
import android.graphics.RectF
import android.os.Handler
import android.os.Looper
import android.util.AttributeSet
import android.view.animation.AccelerateInterpolator
import android.view.animation.DecelerateInterpolator
import androidx.appcompat.widget.AppCompatImageButton
import com.sanctum.tower.R

/**
 * Unlimited toggle button in the Sanctum Tower glass theme (zero blur).
 * Base outline is crisp white (#EEF5FF). Turning ON flows Sanctum halo blue (#5CC8FF)
 * clockwise from the top-left corner until the entire outline is blue; turning OFF
 * drains the blue segment counter-clockwise back to the top-left corner until white again.
 */
class EdgeGlowToggleButton @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : AppCompatImageButton(context, attrs, defStyleAttr) {

    private val density = context.resources.displayMetrics.density
    private val cornerRadius = 12f * density
    private val strokeWidthPx = 1.75f * density

    private val baseBgColor = context.getColor(R.color.md_theme_surfaceContainer)
    private val haloColor = context.getColor(R.color.color_sanctum_halo)
    private val whiteOutlineColor = context.getColor(R.color.md_theme_onSurface)

    private val argbEvaluator = ArgbEvaluator()
    private var isCheckedState = false
    private var liquidProgress = 0f
    private val mainHandler = Handler(Looper.getMainLooper())
    private var animator: ValueAnimator? = null

    private val outerRect = RectF()
    private val arcRect = RectF()
    private val perimeterPath = Path()
    private val liquidSegmentPath = Path()
    private val pathMeasure = PathMeasure()
    private var lastMeasuredWidth = -1f
    private var lastMeasuredHeight = -1f

    private val basePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = baseBgColor
        style = Paint.Style.FILL
    }

    private val whiteOutlinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = whiteOutlineColor
        style = Paint.Style.STROKE
        strokeWidth = strokeWidthPx
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }

    private val liquidOutlinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = haloColor
        style = Paint.Style.STROKE
        strokeWidth = strokeWidthPx
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }

    init {
        setBackgroundColor(Color.TRANSPARENT)
        scaleType = ScaleType.CENTER_INSIDE
        setColorFilter(whiteOutlineColor)
    }

    private fun applyIconTint(progress: Float) {
        val color = argbEvaluator.evaluate(
            progress.coerceIn(0f, 1f),
            whiteOutlineColor,
            haloColor
        ) as Int
        setColorFilter(color)
    }

    fun isChecked(): Boolean = isCheckedState

    fun setChecked(checked: Boolean, animate: Boolean = true) {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            mainHandler.post { setChecked(checked, animate) }
            return
        }
        isCheckedState = checked
        animator?.cancel()
        val target = if (checked) 1f else 0f
        if (!animate || width == 0) {
            liquidProgress = target
            applyIconTint(target)
            invalidate()
            return
        }
        animator = ValueAnimator.ofFloat(liquidProgress, target).apply {
            duration = if (checked) 280L else 240L
            interpolator = if (checked) DecelerateInterpolator(1.6f) else AccelerateInterpolator(1.5f)
            addUpdateListener { anim ->
                liquidProgress = anim.animatedValue as Float
                applyIconTint(liquidProgress)
                invalidate()
            }
            start()
        }
    }

    override fun onDetachedFromWindow() {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            mainHandler.post {
                animator?.cancel()
                animator = null
            }
        } else {
            animator?.cancel()
            animator = null
        }
        super.onDetachedFromWindow()
    }

    private fun ensurePerimeterPath(w: Float, h: Float) {
        if (w == lastMeasuredWidth && h == lastMeasuredHeight) return
        lastMeasuredWidth = w
        lastMeasuredHeight = h

        val halfStroke = strokeWidthPx / 2f
        val left = halfStroke
        val top = halfStroke
        val right = (w - halfStroke).coerceAtLeast(left + 1f)
        val bottom = (h - halfStroke).coerceAtLeast(top + 1f)
        outerRect.set(left, top, right, bottom)

        val r = cornerRadius.coerceAtMost(minOf(outerRect.width(), outerRect.height()) / 2f)
        val diam = r * 2f

        // Build clockwise closed rounded-rect path starting deterministically at the top-left corner.
        perimeterPath.reset()
        arcRect.set(left, top, left + diam, top + diam)
        perimeterPath.arcTo(arcRect, 180f, 90f, true)
        perimeterPath.lineTo(right - r, top)
        arcRect.set(right - diam, top, right, top + diam)
        perimeterPath.arcTo(arcRect, 270f, 90f, false)
        perimeterPath.lineTo(right, bottom - r)
        arcRect.set(right - diam, bottom - diam, right, bottom)
        perimeterPath.arcTo(arcRect, 0f, 90f, false)
        perimeterPath.lineTo(left + r, bottom)
        arcRect.set(left, bottom - diam, left + diam, bottom)
        perimeterPath.arcTo(arcRect, 90f, 90f, false)
        perimeterPath.close()

        pathMeasure.setPath(perimeterPath, true)
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) {
            super.onDraw(canvas)
            return
        }

        ensurePerimeterPath(w, h)
        canvas.drawRoundRect(outerRect, cornerRadius, cornerRadius, basePaint)
        canvas.drawPath(perimeterPath, whiteOutlinePaint)

        val progress = liquidProgress.coerceIn(0f, 1f)
        if (progress > 0.001f) {
            if (progress >= 0.999f) {
                canvas.drawPath(perimeterPath, liquidOutlinePaint)
            } else {
                val totalLen = pathMeasure.length
                if (totalLen > 0f) {
                    liquidSegmentPath.reset()
                    pathMeasure.getSegment(0f, totalLen * progress, liquidSegmentPath, true)
                    canvas.drawPath(liquidSegmentPath, liquidOutlinePaint)
                }
            }
        }

        super.onDraw(canvas)
    }
}
