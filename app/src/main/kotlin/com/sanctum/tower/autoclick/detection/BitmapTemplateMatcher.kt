package com.sanctum.tower.autoclick.detection

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Rect
import com.sanctum.tower.autoclick.model.DetectionAreaMode
import com.sanctum.tower.autoclick.model.SmartCondition
import java.io.File
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

data class TemplateMatchResult(
    val matched: Boolean,
    val confidence: Double,
    val centerX: Int,
    val centerY: Int,
    val matchedRect: Rect? = null
)

data class ImageConditionTryResult(
    val matched: Boolean,
    val bestConfidencePercent: Int,
    val thresholdPercent: Int,
    val matchedRect: Rect? = null,
    val suggestedThresholdPercent: Int? = null,
    val shouldBeDetected: Boolean = true,
    val errorMessage: String? = null
)

/**
 * Pure Android Bitmap template matcher using coarse-to-fine Zero-Mean Normalized Cross-Correlation
 * (ZNCC) and RGB pixel difference validation. Avoids external native OpenCV dependencies while
 * supporting WHOLE_SCREEN, IN_AREA, and EXACT detection modes accurately.
 */
object BitmapTemplateMatcher {

    fun canDecodeTemplate(path: String): Boolean {
        if (path.isBlank()) return false
        val file = File(path)
        if (!file.isFile) return false
        val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, opts)
        return opts.outWidth > 0 && opts.outHeight > 0
    }

    fun suggestLowerThreshold(bestPercent: Int, currentThresholdPercent: Int): Int? {
        if (bestPercent >= currentThresholdPercent) return null
        val minSuggestable = (currentThresholdPercent - 15).coerceAtLeast(50)
        if (bestPercent < minSuggestable) return null
        return (bestPercent - 2).coerceIn(50, (currentThresholdPercent - 1).coerceAtLeast(50))
    }

    fun loadTemplateBitmap(path: String): Bitmap? {
        if (path.isBlank()) return null
        val file = File(path)
        if (!file.isFile) return null
        return BitmapFactory.decodeFile(file.absolutePath)
    }

    fun match(
        screenBitmap: Bitmap,
        condition: SmartCondition.ImageCondition,
        templateBitmap: Bitmap,
        maxDetectWidthPx: Int
    ): TemplateMatchResult {
        val screenW = screenBitmap.width
        val screenH = screenBitmap.height
        val tplW = templateBitmap.width
        val tplH = templateBitmap.height

        if (screenW <= 0 || screenH <= 0 || tplW <= 0 || tplH <= 0) {
            return TemplateMatchResult(false, 0.0, screenW / 2, screenH / 2)
        }
        if (tplW > screenW || tplH > screenH) {
            return TemplateMatchResult(false, 0.0, screenW / 2, screenH / 2)
        }

        val screenMax = max(screenW, screenH)
        val scale = if (maxDetectWidthPx > 0 && screenMax > maxDetectWidthPx) {
            maxDetectWidthPx.toFloat() / screenMax.toFloat()
        } else {
            1f
        }

        val workScreen: Bitmap
        val workTpl: Bitmap
        val recycleWork: Boolean
        if (scale < 0.98f) {
            val sw = max(8, (screenW * scale).roundToInt())
            val sh = max(8, (screenH * scale).roundToInt())
            val tw = max(4, (tplW * scale).roundToInt())
            val th = max(4, (tplH * scale).roundToInt())
            workScreen = Bitmap.createScaledBitmap(screenBitmap, sw, sh, true)
            workTpl = Bitmap.createScaledBitmap(templateBitmap, tw, th, true)
            recycleWork = true
        } else {
            workScreen = screenBitmap
            workTpl = templateBitmap
            recycleWork = false
        }

        return try {
            matchScaled(
                workScreen = workScreen,
                workTpl = workTpl,
                scale = scale,
                origScreenW = screenW,
                origScreenH = screenH,
                origTplW = tplW,
                origTplH = tplH,
                condition = condition
            )
        } finally {
            if (recycleWork) {
                workScreen.recycle()
                workTpl.recycle()
            }
        }
    }

    private fun matchScaled(
        workScreen: Bitmap,
        workTpl: Bitmap,
        scale: Float,
        origScreenW: Int,
        origScreenH: Int,
        origTplW: Int,
        origTplH: Int,
        condition: SmartCondition.ImageCondition
    ): TemplateMatchResult {
        val sw = workScreen.width
        val sh = workScreen.height
        val tw = workTpl.width
        val th = workTpl.height
        if (tw > sw || th > sh || tw < 2 || th < 2) {
            return TemplateMatchResult(false, 0.0, origScreenW / 2, origScreenH / 2)
        }

        val searchRect = resolveSearchRect(
            mode = condition.detectionAreaMode,
            areaLeft = (condition.areaLeft * scale).roundToInt(),
            areaTop = (condition.areaTop * scale).roundToInt(),
            areaRight = (condition.areaRight * scale).roundToInt(),
            areaBottom = (condition.areaBottom * scale).roundToInt(),
            sw = sw,
            sh = sh,
            tw = tw,
            th = th
        ) ?: return TemplateMatchResult(false, 0.0, origScreenW / 2, origScreenH / 2)

        val screenPixels = IntArray(sw * sh)
        workScreen.getPixels(screenPixels, 0, sw, 0, 0, sw, sh)
        val tplPixels = IntArray(tw * th)
        workTpl.getPixels(tplPixels, 0, tw, 0, 0, tw, th)

        val screenLuma = IntArray(sw * sh) { i -> rgbToLuma(screenPixels[i]) }
        val tplLuma = IntArray(tw * th) { i -> rgbToLuma(tplPixels[i]) }

        val minThreshold = condition.thresholdPercent.coerceIn(50, 99) / 100.0

        val maxX = min(sw - tw, searchRect.right - tw)
        val maxY = min(sh - th, searchRect.bottom - th)
        val minX = max(0, searchRect.left)
        val minY = max(0, searchRect.top)
        if (minX > maxX || minY > maxY) {
            return TemplateMatchResult(false, 0.0, origScreenW / 2, origScreenH / 2)
        }

        val coarseStep = max(2, min(tw, th) / 6).coerceAtMost(8)
        val tplSampleStep = max(1, min(tw, th) / 16).coerceAtMost(3)
        val tplStats = computeTemplateStats(tplLuma, tw, th, tplSampleStep)

        var bestCoarseX = minX
        var bestCoarseY = minY
        var bestCoarseScore = -1.0

        var y = minY
        while (y <= maxY) {
            var x = minX
            while (x <= maxX) {
                val score = evaluateScore(
                    screenPixels = screenPixels,
                    screenLuma = screenLuma,
                    sw = sw,
                    tplPixels = tplPixels,
                    tplLuma = tplLuma,
                    tw = tw,
                    th = th,
                    offsetX = x,
                    offsetY = y,
                    sampleStep = tplSampleStep,
                    tplStats = tplStats
                )
                if (score > bestCoarseScore) {
                    bestCoarseScore = score
                    bestCoarseX = x
                    bestCoarseY = y
                }
                x += coarseStep
            }
            y += coarseStep
        }

        val refineMinX = max(minX, bestCoarseX - coarseStep)
        val refineMaxX = min(maxX, bestCoarseX + coarseStep)
        val refineMinY = max(minY, bestCoarseY - coarseStep)
        val refineMaxY = min(maxY, bestCoarseY + coarseStep)

        val fineSampleStep = max(1, tplSampleStep - 1)
        val fineStats = computeTemplateStats(tplLuma, tw, th, fineSampleStep)

        var bestX = bestCoarseX
        var bestY = bestCoarseY
        var bestScore = -1.0

        for (ry in refineMinY..refineMaxY) {
            for (rx in refineMinX..refineMaxX) {
                val score = evaluateScore(
                    screenPixels = screenPixels,
                    screenLuma = screenLuma,
                    sw = sw,
                    tplPixels = tplPixels,
                    tplLuma = tplLuma,
                    tw = tw,
                    th = th,
                    offsetX = rx,
                    offsetY = ry,
                    sampleStep = fineSampleStep,
                    tplStats = fineStats
                )
                if (score > bestScore) {
                    bestScore = score
                    bestX = rx
                    bestY = ry
                }
            }
        }

        val rectLeft = (bestX.toFloat() / scale).roundToInt()
            .coerceIn(0, (origScreenW - 1).coerceAtLeast(0))
        val rectTop = (bestY.toFloat() / scale).roundToInt()
            .coerceIn(0, (origScreenH - 1).coerceAtLeast(0))
        val rectRight = (rectLeft + origTplW).coerceIn(rectLeft + 1, origScreenW)
        val rectBottom = (rectTop + origTplH).coerceIn(rectTop + 1, origScreenH)
        val matchedRect = Rect(rectLeft, rectTop, rectRight, rectBottom)

        val centerX = (((bestX.toFloat() / scale) + (origTplW / 2f)).roundToInt())
            .coerceIn(0, origScreenW - 1)
        val centerY = (((bestY.toFloat() / scale) + (origTplH / 2f)).roundToInt())
            .coerceIn(0, origScreenH - 1)

        val matched = bestScore >= minThreshold
        return TemplateMatchResult(
            matched = matched,
            confidence = bestScore.coerceIn(0.0, 1.0),
            centerX = centerX,
            centerY = centerY,
            matchedRect = matchedRect
        )
    }

    private fun resolveSearchRect(
        mode: DetectionAreaMode,
        areaLeft: Int,
        areaTop: Int,
        areaRight: Int,
        areaBottom: Int,
        sw: Int,
        sh: Int,
        tw: Int,
        th: Int
    ): Rect? = when (mode) {
        DetectionAreaMode.WHOLE_SCREEN -> Rect(0, 0, sw, sh)
        DetectionAreaMode.IN_AREA -> {
            if (areaRight <= areaLeft || areaBottom <= areaTop) {
                Rect(0, 0, sw, sh)
            } else {
                val l = areaLeft.coerceIn(0, sw - tw)
                val t = areaTop.coerceIn(0, sh - th)
                val r = max(l + tw, areaRight.coerceAtMost(sw))
                val b = max(t + th, areaBottom.coerceAtMost(sh))
                Rect(l, t, r, b)
            }
        }
        DetectionAreaMode.EXACT -> {
            if (areaRight <= areaLeft || areaBottom <= areaTop) {
                Rect(0, 0, sw, sh)
            } else {
                val margin = 8
                val l = (areaLeft - margin).coerceIn(0, sw - tw)
                val t = (areaTop - margin).coerceIn(0, sh - th)
                val r = (areaLeft + tw + margin).coerceAtMost(sw)
                val b = (areaTop + th + margin).coerceAtMost(sh)
                Rect(l, t, max(l + tw, r), max(t + th, b))
            }
        }
    }

    private data class LumaStats(
        val mean: Double,
        val stdSumSq: Double,
        val count: Int
    )

    private fun computeTemplateStats(
        tplLuma: IntArray,
        tw: Int,
        th: Int,
        step: Int
    ): LumaStats {
        var sum = 0L
        var count = 0
        var y = 0
        while (y < th) {
            val row = y * tw
            var x = 0
            while (x < tw) {
                sum += tplLuma[row + x]
                count++
                x += step
            }
            y += step
        }
        if (count == 0) return LumaStats(0.0, 0.0, 0)
        val mean = sum.toDouble() / count
        var sumSq = 0.0
        y = 0
        while (y < th) {
            val row = y * tw
            var x = 0
            while (x < tw) {
                val d = tplLuma[row + x] - mean
                sumSq += d * d
                x += step
            }
            y += step
        }
        return LumaStats(mean, sumSq, count)
    }

    private fun evaluateScore(
        screenPixels: IntArray,
        screenLuma: IntArray,
        sw: Int,
        tplPixels: IntArray,
        tplLuma: IntArray,
        tw: Int,
        th: Int,
        offsetX: Int,
        offsetY: Int,
        sampleStep: Int,
        tplStats: LumaStats
    ): Double {
        if (tplStats.count == 0) return 0.0

        var sumScreen = 0L
        var madRgb = 0L
        var ty = 0
        while (ty < th) {
            val sRow = (offsetY + ty) * sw + offsetX
            val tRow = ty * tw
            var tx = 0
            while (tx < tw) {
                val sp = screenPixels[sRow + tx]
                val tp = tplPixels[tRow + tx]
                sumScreen += screenLuma[sRow + tx]
                madRgb += abs(((sp shr 16) and 0xFF) - ((tp shr 16) and 0xFF)) +
                    abs(((sp shr 8) and 0xFF) - ((tp shr 8) and 0xFF)) +
                    abs((sp and 0xFF) - (tp and 0xFF))
                tx += sampleStep
            }
            ty += sampleStep
        }

        val pixelScore = 1.0 - (madRgb.toDouble() / (tplStats.count * 3.0 * 255.0))
        if (tplStats.stdSumSq < 1e-3) {
            // Solid-color template fallback: pure RGB similarity
            return pixelScore
        }

        val meanScreen = sumScreen.toDouble() / tplStats.count
        var cross = 0.0
        var sumSqScreen = 0.0
        ty = 0
        while (ty < th) {
            val sRow = (offsetY + ty) * sw + offsetX
            val tRow = ty * tw
            var tx = 0
            while (tx < tw) {
                val ds = screenLuma[sRow + tx] - meanScreen
                val dt = tplLuma[tRow + tx] - tplStats.mean
                cross += ds * dt
                sumSqScreen += ds * ds
                tx += sampleStep
            }
            ty += sampleStep
        }

        val denom = sqrt(sumSqScreen * tplStats.stdSumSq)
        val ncc = if (denom > 1e-6) (cross / denom).coerceIn(0.0, 1.0) else 0.0
        return (ncc * 0.65) + (pixelScore * 0.35)
    }

    private fun rgbToLuma(argb: Int): Int {
        val r = (argb shr 16) and 0xFF
        val g = (argb shr 8) and 0xFF
        val b = argb and 0xFF
        return (r * 77 + g * 150 + b * 29) shr 8
    }
}
