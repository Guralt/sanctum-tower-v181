package com.sanctum.tower.autoclick.engine.ktx

import android.accessibilityservice.GestureDescription.StrokeDescription
import android.graphics.Path
import android.os.Build
import androidx.annotation.RequiresApi
import com.sanctum.tower.autoclick.engine.AndroidGestureBuilder
import kotlin.math.max
import kotlin.math.min

@RequiresApi(Build.VERSION_CODES.N)
internal fun buildStroke(
    path: Path,
    startTimeMs: Long,
    durationMs: Long,
    willContinue: Boolean,
): StrokeDescription {
    val normalizedStart = startTimeMs.toNormalizedStrokeStartTime()
    val normalizedDuration = durationMs.toNormalizedStrokeDurationMs()
    return if (willContinue && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
        StrokeDescription(path, normalizedStart, normalizedDuration, true)
    } else {
        StrokeDescription(path, normalizedStart, normalizedDuration)
    }
}

@RequiresApi(Build.VERSION_CODES.O)
internal fun StrokeDescription.continueWith(
    path: Path,
    startTimeMs: Long,
    durationMs: Long,
    willContinue: Boolean,
): StrokeDescription =
    continueStroke(
        path,
        startTimeMs.toNormalizedStrokeStartTime(),
        durationMs.toNormalizedStrokeDurationMs(),
        willContinue,
    )

private fun Long.toNormalizedStrokeStartTime(): Long =
    max(0L, this)

@RequiresApi(Build.VERSION_CODES.N)
private fun Long.toNormalizedStrokeDurationMs(): Long =
    max(
        AndroidGestureBuilder.MINIMUM_STROKE_DURATION_MS,
        min(AndroidGestureBuilder.MAXIMUM_STROKE_DURATION_MS, this)
    )
