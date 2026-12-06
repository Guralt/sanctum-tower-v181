package com.sanctum.tower.autoclick.overlay

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import android.view.View
import androidx.core.content.res.ResourcesCompat
import com.sanctum.tower.R

/**
 * Full-screen transparent overlay view used during "Try condition" to draw the matched
 * bounding rectangle and confidence badge directly over the live screen.
 */
class MatchHighlightOverlayView(
    context: Context,
    private val matchedRect: Rect,
    private val badgeText: String
) : View(context) {

    private val density = context.resources.displayMetrics.density
    private val matchColor = context.getColor(R.color.color_debloat_safe)
    private val haloColor = context.getColor(R.color.color_sanctum_halo)

    private val dimPaint = Paint().apply {
        color = Color.argb(56, 5, 10, 20)
        style = Paint.Style.FILL
    }

    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(46, 27, 142, 90)
        style = Paint.Style.FILL
    }

    private val outerBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(215, 3, 29, 48)
        style = Paint.Style.STROKE
        strokeWidth = 6f * density
    }

    private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = matchColor
        style = Paint.Style.STROKE
        strokeWidth = 3f * density
    }

    private val cornerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = haloColor
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeWidth = 4f * density
    }

    private val badgeBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(232, 13, 30, 51)
        style = Paint.Style.FILL
    }

    private val badgeBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = matchColor
        style = Paint.Style.STROKE
        strokeWidth = 1.5f * density
    }

    private val badgeTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textSize = 13f * density
        typeface = ResourcesCompat.getFont(context, R.font.pixelify_sans)
            ?.let { Typeface.create(it, Typeface.BOLD) }
            ?: Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
    }

    private val drawRectF = RectF()
    private val badgeRectF = RectF()

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        canvas.drawRect(0f, 0f, w, h, dimPaint)

        val l = matchedRect.left.toFloat().coerceIn(0f, w)
        val t = matchedRect.top.toFloat().coerceIn(0f, h)
        val r = matchedRect.right.toFloat().coerceIn(l + 4f, w)
        val b = matchedRect.bottom.toFloat().coerceIn(t + 4f, h)
        drawRectF.set(l, t, r, b)

        val radius = 6f * density
        canvas.drawRoundRect(drawRectF, radius, radius, fillPaint)
        canvas.drawRoundRect(drawRectF, radius, radius, outerBorderPaint)
        canvas.drawRoundRect(drawRectF, radius, radius, borderPaint)

        val arm = (12f * density).coerceAtMost(minOf((r - l) * 0.4f, (b - t) * 0.4f))
        if (arm >= 4f) {
            // Top-left
            canvas.drawLine(l, t, l + arm, t, cornerPaint)
            canvas.drawLine(l, t, l, t + arm, cornerPaint)
            // Top-right
            canvas.drawLine(r - arm, t, r, t, cornerPaint)
            canvas.drawLine(r, t, r, t + arm, cornerPaint)
            // Bottom-left
            canvas.drawLine(l, b - arm, l, b, cornerPaint)
            canvas.drawLine(l, b, l + arm, b, cornerPaint)
            // Bottom-right
            canvas.drawLine(r - arm, b, r, b, cornerPaint)
            canvas.drawLine(r, b - arm, r, b, cornerPaint)
        }

        if (badgeText.isNotBlank()) {
            val padH = 10f * density
            val padV = 6f * density
            val textW = badgeTextPaint.measureText(badgeText)
            val fm = badgeTextPaint.fontMetrics
            val textH = fm.descent - fm.ascent
            val bw = textW + padH * 2f
            val bh = textH + padV * 2f

            val gap = 8f * density
            val bx = l.coerceIn(8f * density, (w - bw - 8f * density).coerceAtLeast(8f * density))
            val aboveY = t - gap - bh
            val belowY = b + gap
            val by = when {
                aboveY >= 24f * density -> aboveY
                belowY + bh <= h - 16f * density -> belowY
                else -> (t + 8f * density).coerceIn(8f * density, (h - bh - 8f * density).coerceAtLeast(8f * density))
            }

            badgeRectF.set(bx, by, bx + bw, by + bh)
            canvas.drawRoundRect(badgeRectF, 10f * density, 10f * density, badgeBgPaint)
            canvas.drawRoundRect(badgeRectF, 10f * density, 10f * density, badgeBorderPaint)
            canvas.drawText(badgeText, bx + padH, by + padV - fm.ascent, badgeTextPaint)
        }
    }
}
