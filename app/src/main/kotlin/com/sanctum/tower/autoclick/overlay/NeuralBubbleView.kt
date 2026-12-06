package com.sanctum.tower.autoclick.overlay

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.os.Handler
import android.os.Looper
import android.util.AttributeSet
import android.view.View
import android.view.animation.LinearInterpolator
import com.sanctum.tower.R
import kotlin.math.min

/**
 * Floating Neural Mode bubble:
 * Crisp broken concentric halo arcs in Sanctum halo blue (#5CC8FF / #8CD6FF) with a dark
 * contrast under-rim and a completely hollow transparent center (zero blur).
 * Rotates continuously while its Sequence is running.
 */
class NeuralBubbleView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    private val density = context.resources.displayMetrics.density
    private val defaultSizePx = (56f * density).toInt()

    private val haloPrimaryColor = context.getColor(R.color.color_sanctum_halo)
    private val haloSecondaryColor = context.getColor(R.color.md_theme_secondary)
    private val dangerColor = context.getColor(R.color.color_debloat_dangerous)
    private val dangerSecondaryColor = context.getColor(R.color.md_theme_onErrorContainer)
    private val contrastRimColor = Color.argb(175, 3, 29, 48)

    private val outerStrokeWidth = 2.6f * density
    private val innerStrokeWidth = 1.5f * density
    private val contrastPadding = 1.6f * density

    private val outerRimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = contrastRimColor
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.BUTT
        strokeWidth = outerStrokeWidth + contrastPadding
    }

    private val outerArcPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = haloPrimaryColor
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.BUTT
        strokeWidth = outerStrokeWidth
    }

    private val innerRimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(140, 3, 29, 48)
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.BUTT
        strokeWidth = innerStrokeWidth + contrastPadding * 0.75f
    }

    private val innerArcPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = haloSecondaryColor
        alpha = 220
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.BUTT
        strokeWidth = innerStrokeWidth
    }

    private val outerOval = RectF()
    private val innerOval = RectF()

    private var rotationOffsetDeg = 0f
    private var animBaseOffsetDeg = 0f
    private var isRunning = false
    private var isInAutoOffZone = false
    private val mainHandler = Handler(Looper.getMainLooper())
    private var rotateAnimator: ValueAnimator? = null

    init {
        isClickable = true
        isFocusable = false
        contentDescription = context.getString(R.string.autoclick_neural_bubble_desc)
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = resolveSize(defaultSizePx, widthMeasureSpec)
        val h = resolveSize(defaultSizePx, heightMeasureSpec)
        setMeasuredDimension(w, h)
    }

    fun setRunning(running: Boolean) {
        if (isRunning == running) return
        isRunning = running
        if (running) {
            startRotationIfAttached()
        } else {
            stopRotationKeepingAngle()
        }
    }

    fun setInAutoOffZone(inZone: Boolean) {
        if (isInAutoOffZone == inZone) return
        isInAutoOffZone = inZone
        if (inZone) {
            outerArcPaint.color = dangerColor
            innerArcPaint.color = dangerSecondaryColor
            innerArcPaint.alpha = 235
        } else {
            outerArcPaint.color = haloPrimaryColor
            innerArcPaint.color = haloSecondaryColor
            innerArcPaint.alpha = 220
        }
        invalidate()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (isRunning) {
            startRotationIfAttached()
        }
    }

    override fun onDetachedFromWindow() {
        stopRotationKeepingAngle()
        super.onDetachedFromWindow()
    }

    private fun startRotationIfAttached() {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            mainHandler.post { startRotationIfAttached() }
            return
        }
        if (!isAttachedToWindow || !isRunning) return
        if (rotateAnimator?.isRunning == true) return
        animBaseOffsetDeg = rotationOffsetDeg
        rotateAnimator = ValueAnimator.ofFloat(0f, 360f).apply {
            duration = 2800L
            repeatCount = ValueAnimator.INFINITE
            interpolator = LinearInterpolator()
            addUpdateListener { anim ->
                val delta = anim.animatedValue as Float
                rotationOffsetDeg = (animBaseOffsetDeg + delta) % 360f
                invalidate()
            }
            start()
        }
    }

    private fun stopRotationKeepingAngle() {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            mainHandler.post { stopRotationKeepingAngle() }
            return
        }
        rotateAnimator?.cancel()
        rotateAnimator = null
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        val cx = w * 0.5f
        val cy = h * 0.5f
        val outerR = (min(w, h) * 0.5f - outerRimPaint.strokeWidth * 0.5f - 2f * density).coerceAtLeast(8f)
        val innerR = (outerR * 0.72f).coerceAtLeast(5f)

        outerOval.set(cx - outerR, cy - outerR, cx + outerR, cy + outerR)
        innerOval.set(cx - innerR, cy - innerR, cx + innerR, cy + innerR)

        val outerStart = -90f + rotationOffsetDeg
        drawArcSegment(canvas, outerOval, outerStart, 102f, outerRimPaint, outerArcPaint)
        drawArcSegment(canvas, outerOval, outerStart + 128f, 84f, outerRimPaint, outerArcPaint)
        drawArcSegment(canvas, outerOval, outerStart + 240f, 94f, outerRimPaint, outerArcPaint)

        val innerStart = 35f - (rotationOffsetDeg * 0.65f)
        drawArcSegment(canvas, innerOval, innerStart, 132f, innerRimPaint, innerArcPaint)
        drawArcSegment(canvas, innerOval, innerStart + 180f, 132f, innerRimPaint, innerArcPaint)
    }

    private fun drawArcSegment(
        canvas: Canvas,
        oval: RectF,
        startDeg: Float,
        sweepDeg: Float,
        rimPaint: Paint,
        strokePaint: Paint
    ) {
        canvas.drawArc(oval, startDeg, sweepDeg, false, rimPaint)
        canvas.drawArc(oval, startDeg, sweepDeg, false, strokePaint)
    }
}
