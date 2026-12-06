package com.sanctum.tower.autoclick.overlay

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.PointF
import android.graphics.RectF
import android.graphics.drawable.BitmapDrawable
import android.util.AttributeSet
import android.view.MotionEvent
import androidx.appcompat.widget.AppCompatImageView
import androidx.core.graphics.withClip

/**
 * Faithful port of Smart-AutoClicker's ZoomedImageView.
 * Displays a 10x pixel-grid magnifier around the picked screen coordinate and lets the user
 * tap any magnified pixel inside the card to snap the coordinate accurately.
 */
class ZoomedImageView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : AppCompatImageView(context, attrs, defStyleAttr) {

    private val zoomMatrix = Matrix()
    private val inverseMatrix = Matrix()
    private val touchPoint = FloatArray(2)

    private var zoomCenterX = 0f
    private var zoomCenterY = 0f
    private var currentBitmap: Bitmap? = null

    var onPixelSelected: ((Float, Float) -> Unit)? = null

    private val whitePaint = Paint().apply {
        color = Color.WHITE
        style = Paint.Style.STROKE
        strokeWidth = 4f
    }

    private val blackPaint = Paint().apply {
        color = Color.BLACK
        style = Paint.Style.STROKE
        strokeWidth = 6f
    }

    private val gridWhitePaint = Paint().apply {
        color = Color.WHITE
        style = Paint.Style.STROKE
        strokeWidth = 2.5f
    }

    private val gridBlackPaint = Paint().apply {
        color = Color.BLACK
        style = Paint.Style.STROKE
        strokeWidth = 1f
    }

    private val selectorRect = RectF()
    private val gridClipRect = RectF()
    private var gridLines: FloatArray? = null

    init {
        scaleType = ScaleType.MATRIX
    }

    fun setZoomPosition(x: Float, y: Float) {
        zoomCenterX = x
        zoomCenterY = y
        updateMatrix()
        invalidate()
    }

    fun setZoomPosition(position: PointF) {
        setZoomPosition(position.x, position.y)
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        updateMatrix()
        updateGridLines()
        updateSelectorRect()
    }

    override fun setImageBitmap(bitmap: Bitmap?) {
        if (currentBitmap == bitmap) return
        currentBitmap = bitmap
        super.setImageBitmap(bitmap)
        updateMatrix()
        updateGridLines()
        updateSelectorRect()
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        val bitmap = currentBitmap
        if (!isEnabled || bitmap == null) return super.onTouchEvent(event)
        if (event.actionMasked != MotionEvent.ACTION_UP) return true

        imageMatrix.invert(inverseMatrix)
        touchPoint[0] = event.x - paddingLeft
        touchPoint[1] = event.y - paddingTop
        inverseMatrix.mapPoints(touchPoint)

        val pickedX = touchPoint[0].coerceIn(0f, (bitmap.width - 1).coerceAtLeast(0).toFloat()).toInt().toFloat()
        val pickedY = touchPoint[1].coerceIn(0f, (bitmap.height - 1).coerceAtLeast(0).toFloat()).toInt().toFloat()
        onPixelSelected?.invoke(pickedX, pickedY)
        return true
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (currentBitmap == null || width <= 0 || height <= 0) return

        gridLines?.let { lines ->
            canvas.withClip(gridClipRect) {
                drawLines(lines, gridWhitePaint)
                drawLines(lines, gridBlackPaint)
            }
        }

        if (!selectorRect.isEmpty) {
            canvas.drawRect(selectorRect, blackPaint)
            canvas.drawRect(selectorRect, whitePaint)
        }
    }

    private fun updateSelectorRect() {
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return
        val scale = w * ZOOM_FACTOR
        val centerX = w / 2f
        val centerY = h / 2f
        val half = scale / 2f
        val offset = blackPaint.strokeWidth / 2f
        selectorRect.set(
            centerX - half - offset,
            centerY - half - offset,
            centerX + half + offset,
            centerY + half + offset
        )
    }

    private fun updateGridLines() {
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        val scale = w * ZOOM_FACTOR
        if (scale <= 1f) return
        val centerX = w / 2f
        val centerY = h / 2f
        val lines = mutableListOf<Float>()

        var x = centerX - 0.5f * scale
        while (x > -scale) {
            lines.add(x); lines.add(0f); lines.add(x); lines.add(h)
            x -= scale
        }
        x = centerX + 0.5f * scale
        while (x < w + scale) {
            lines.add(x); lines.add(0f); lines.add(x); lines.add(h)
            x += scale
        }

        var y = centerY - 0.5f * scale
        while (y > -scale) {
            lines.add(0f); lines.add(y); lines.add(w); lines.add(y)
            y -= scale
        }
        y = centerY + 0.5f * scale
        while (y < h + scale) {
            lines.add(0f); lines.add(y); lines.add(w); lines.add(y)
            y += scale
        }
        gridLines = lines.toFloatArray()
    }

    private fun updateMatrix() {
        val d = drawable ?: return
        val viewWidth = width.toFloat()
        val viewHeight = height.toFloat()
        if (viewWidth == 0f || viewHeight == 0f) return

        (d as? BitmapDrawable)?.isFilterBitmap = false
        val scale = viewWidth * ZOOM_FACTOR
        zoomMatrix.reset()
        zoomMatrix.postScale(scale, scale)

        val targetX = (viewWidth / 2f) - paddingLeft
        val targetY = (viewHeight / 2f) - paddingTop
        val dx = targetX - ((zoomCenterX + 0.5f) * scale)
        val dy = targetY - ((zoomCenterY + 0.5f) * scale)
        zoomMatrix.postTranslate(dx, dy)

        val dxOnCanvas = dx + paddingLeft
        val dyOnCanvas = dy + paddingTop
        gridClipRect.set(
            dxOnCanvas,
            dyOnCanvas,
            dxOnCanvas + d.intrinsicWidth * scale,
            dyOnCanvas + d.intrinsicHeight * scale
        )
        imageMatrix = zoomMatrix
    }

    private companion object {
        const val ZOOM_FACTOR = 0.1f
    }
}
