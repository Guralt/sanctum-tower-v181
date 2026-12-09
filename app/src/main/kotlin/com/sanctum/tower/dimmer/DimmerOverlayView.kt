package com.sanctum.tower.dimmer

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.Shader
import android.view.View
import kotlin.math.roundToInt

class DimmerOverlayView(context: Context) : View(context) {

    private var config: DimmerConfig = DimmerConfig()
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val shaderMatrix = Matrix()

    init {
        isClickable = false
        isFocusable = false
        isFocusableInTouchMode = false
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
    }

    fun updateConfig(newConfig: DimmerConfig) {
        if (config == newConfig) return
        config = newConfig
        rebuildPaint()
        invalidate()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        rebuildPaint()
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return
        canvas.drawRect(0f, 0f, w, h, paint)
    }

    private fun rebuildPaint() {
        val alphaInt = ((config.intensityPercent.coerceIn(
            DimmerPreferences.MIN_INTENSITY,
            DimmerPreferences.MAX_INTENSITY
        ) / 100f) * 255f).roundToInt().coerceIn(0, 255)

        if (config.style == DimmerStyle.FULL_DIM || width <= 0 || height <= 0) {
            paint.shader = null
            paint.color = Color.argb(alphaInt, 0, 0, 0)
            return
        }

        val w = width.toFloat()
        val h = height.toFloat()
        val centerAlpha = (alphaInt * 0.12f).roundToInt()
        val innerAlpha = (alphaInt * 0.24f).roundToInt()
        val outerAlpha = (alphaInt * 0.68f).roundToInt()

        val colors = intArrayOf(
            Color.argb(centerAlpha, 0, 0, 0),
            Color.argb(innerAlpha, 0, 0, 0),
            Color.argb(outerAlpha, 0, 0, 0),
            Color.argb(alphaInt, 0, 0, 0)
        )
        val stops = floatArrayOf(0.0f, 0.44f, 0.78f, 1.0f)

        val gradient = RadialGradient(
            0f,
            0f,
            1f,
            colors,
            stops,
            Shader.TileMode.CLAMP
        )
        shaderMatrix.reset()
        shaderMatrix.setScale(w * 0.56f, h * 0.56f)
        shaderMatrix.postTranslate(w * 0.5f, h * 0.5f)
        gradient.setLocalMatrix(shaderMatrix)

        paint.color = Color.BLACK
        paint.shader = gradient
    }
}
