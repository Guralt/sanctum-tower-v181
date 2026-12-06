package com.sanctum.tower.views

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.drawable.Drawable
import android.util.AttributeSet
import android.widget.LinearLayout
import androidx.core.content.ContextCompat
import androidx.core.graphics.ColorUtils
import com.sanctum.tower.R
import kotlin.math.roundToInt

class HomeGlassCardLayout @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : LinearLayout(context, attrs, defStyleAttr) {

    companion object {
        private const val FROZEN_ALPHA = 0.52f
        private val FROZEN_BG_ALPHA = (255 * FROZEN_ALPHA).roundToInt()
    }

    private val density = resources.displayMetrics.density
    private val cornerInset = 6.5f * density
    private val edgeInset = 4.5f * density
    private val dotRadius = 1.25f * density
    private val cornerLineLength = 6.5f * density
    private val edgeLineLength = 18f * density

    private val normalOrnamentColor: Int = ContextCompat.getColor(context, R.color.color_home_corner_bracket)
    private val frozenOrnamentColor: Int = ColorUtils.setAlphaComponent(
        normalOrnamentColor,
        (Color.alpha(normalOrnamentColor) * FROZEN_ALPHA).roundToInt()
    )

    private var isFrozenVisual: Boolean = false
    private var ornamentBitmap: Bitmap? = null
    private var cachedBitmapWidth: Int = 0
    private var cachedBitmapHeight: Int = 0
    private var cachedBitmapFrozen: Boolean = false

    private val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.15f * density
        strokeCap = Paint.Cap.ROUND
    }

    private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }

    init {
        setWillNotDraw(false)
    }

    @Suppress("OVERRIDE_DEPRECATION")
    override fun setBackgroundDrawable(background: Drawable?) {
        if (isFrozenVisual && background != null) {
            background.mutate().alpha = FROZEN_BG_ALPHA
        }
        super.setBackgroundDrawable(background)
    }

    fun setFrozenVisual(frozen: Boolean) {
        if (isFrozenVisual == frozen) return
        isFrozenVisual = frozen
        background?.mutate()?.alpha = if (frozen) FROZEN_BG_ALPHA else 255
        if (width > 0 && height > 0) {
            regenerateOrnamentBitmap(width, height)
        }
        invalidate()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (w > 0 && h > 0) {
            regenerateOrnamentBitmap(w, h)
        } else {
            ornamentBitmap = null
            cachedBitmapWidth = 0
            cachedBitmapHeight = 0
        }
    }

    private fun regenerateOrnamentBitmap(w: Int, h: Int) {
        if (w == cachedBitmapWidth && h == cachedBitmapHeight && isFrozenVisual == cachedBitmapFrozen && ornamentBitmap != null) {
            return
        }
        val wf = w.toFloat()
        val hf = h.toFloat()
        if (w <= 0 || h <= 0 || wf <= cornerInset * 3f || hf <= cornerInset * 3f) {
            ornamentBitmap = null
            cachedBitmapWidth = 0
            cachedBitmapHeight = 0
            return
        }

        val ornamentColor = if (isFrozenVisual) frozenOrnamentColor else normalOrnamentColor
        linePaint.color = ornamentColor
        dotPaint.color = ornamentColor

        val bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val bitmapCanvas = Canvas(bitmap)

        val left = cornerInset
        val top = cornerInset
        val right = wf - cornerInset
        val bottom = hf - cornerInset

        val shortLen = cornerLineLength.coerceAtMost((right - left) * 0.18f)
        val dotGap = 4.2f * density
        val lineGap = 5.2f * density

        // Top-left corner: 2 small dots + thin short line
        bitmapCanvas.drawCircle(left + 1.2f * density, top + 0.6f * density, dotRadius, dotPaint)
        bitmapCanvas.drawCircle(left, top + dotGap, dotRadius, dotPaint)
        bitmapCanvas.drawLine(left + lineGap, top, left + lineGap + shortLen, top, linePaint)

        // Top-right corner: 2 small dots + thin short line
        bitmapCanvas.drawCircle(right - 1.2f * density, top + 0.6f * density, dotRadius, dotPaint)
        bitmapCanvas.drawCircle(right, top + dotGap, dotRadius, dotPaint)
        bitmapCanvas.drawLine(right - lineGap, top, right - lineGap - shortLen, top, linePaint)

        // Bottom-left corner: 2 small dots + thin short line
        bitmapCanvas.drawCircle(left + 1.2f * density, bottom - 0.6f * density, dotRadius, dotPaint)
        bitmapCanvas.drawCircle(left, bottom - dotGap, dotRadius, dotPaint)
        bitmapCanvas.drawLine(left + lineGap, bottom, left + lineGap + shortLen, bottom, linePaint)

        // Bottom-right corner: 2 small dots + thin short line
        bitmapCanvas.drawCircle(right - 1.2f * density, bottom - 0.6f * density, dotRadius, dotPaint)
        bitmapCanvas.drawCircle(right, bottom - dotGap, dotRadius, dotPaint)
        bitmapCanvas.drawLine(right - lineGap, bottom, right - lineGap - shortLen, bottom, linePaint)

        // Left & right edge medium lines centered vertically
        val midY = hf * 0.5f
        val halfEdge = edgeLineLength.coerceAtMost((bottom - top) * 0.28f) * 0.5f
        if (halfEdge > 0f) {
            bitmapCanvas.drawLine(edgeInset, midY - halfEdge, edgeInset, midY + halfEdge, linePaint)
            bitmapCanvas.drawLine(wf - edgeInset, midY - halfEdge, wf - edgeInset, midY + halfEdge, linePaint)
        }

        ornamentBitmap = bitmap
        cachedBitmapWidth = w
        cachedBitmapHeight = h
        cachedBitmapFrozen = isFrozenVisual
    }

    override fun dispatchDraw(canvas: Canvas) {
        super.dispatchDraw(canvas)
        ornamentBitmap?.let { bitmap ->
            canvas.drawBitmap(bitmap, 0f, 0f, null)
        }
    }
}
