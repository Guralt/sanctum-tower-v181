package com.sanctum.tower.autoclick.engine

import android.accessibilityservice.GestureDescription
import android.graphics.Path
import android.graphics.Point
import android.os.Build
import androidx.annotation.RequiresApi
import com.sanctum.tower.autoclick.engine.ktx.continueWith
import com.sanctum.tower.autoclick.model.GestureMotionPoint
import kotlin.math.max
import kotlin.random.Random

/**
 * Faithful port of Smart-AutoClicker's gesture builder:
 * - Randomizes coordinates (±5 px) and durations (±5 ms) once per resolved gesture.
 * - Uses StrokeDescription.continueWith on API 26+ for multi-segment/wait gestures.
 * - Falls back cleanly on API 24-25.
 */
@RequiresApi(Build.VERSION_CODES.N)
object AndroidGestureBuilder {

    const val MINIMUM_STROKE_DURATION_MS = 1L
    const val MAXIMUM_STROKE_DURATION_MS = 59_999L
    const val RANDOMIZATION_POSITION_MAX_OFFSET_PX = 5
    const val RANDOMIZATION_DURATION_MAX_OFFSET_MS = 5L

    sealed class Motion {
        data class Move(val to: Point, val durationMs: Long) : Motion()
        data class Wait(val durationMs: Long) : Motion()
    }

    data class BuiltSlice(
        val description: GestureDescription,
        val expectedDurationMs: Long
    )

    data class BuiltGesture(
        val slices: List<BuiltSlice>
    )

    fun maxSystemGestureDurationMs(): Long =
        GestureDescription.getMaxGestureDuration().coerceAtLeast(MAXIMUM_STROKE_DURATION_MS) - 1L

    fun buildClick(
        x: Int,
        y: Int,
        pressDurationMs: Long,
        randomize: Boolean
    ): BuiltGesture? {
        val px = randomizeCoord(x, randomize)
        val py = randomizeCoord(y, randomize)
        val duration = randomizeDuration(pressDurationMs, randomize, minMs = MINIMUM_STROKE_DURATION_MS)
            .coerceIn(MINIMUM_STROKE_DURATION_MS, maxSystemGestureDurationMs())

        val path = Path().apply {
            moveTo(px.toFloat(), py.toFloat())
        }
        val stroke = GestureDescription.StrokeDescription(path, 0L, duration)
        val desc = runCatching { GestureDescription.Builder().addStroke(stroke).build() }.getOrNull()
            ?: return null
        return BuiltGesture(listOf(BuiltSlice(desc, duration)))
    }

    fun buildSwipe(
        fromX: Int,
        fromY: Int,
        toX: Int,
        toY: Int,
        swipeDurationMs: Long,
        waypoints: List<GestureMotionPoint>,
        randomize: Boolean
    ): BuiltGesture? {
        val maxAllowed = maxSystemGestureDurationMs()
        val startPt = Point(randomizeCoord(fromX, randomize), randomizeCoord(fromY, randomize))
        val endPt = Point(randomizeCoord(toX, randomize), randomizeCoord(toY, randomize))

        if (waypoints.isEmpty()) {
            val dur = randomizeDuration(swipeDurationMs, randomize, minMs = MINIMUM_STROKE_DURATION_MS)
                .coerceIn(MINIMUM_STROKE_DURATION_MS, maxAllowed)
            val path = Path().apply {
                moveTo(startPt.x.toFloat(), startPt.y.toFloat())
                lineTo(endPt.x.toFloat(), endPt.y.toFloat())
            }
            val stroke = GestureDescription.StrokeDescription(path, 0L, dur)
            val desc = runCatching { GestureDescription.Builder().addStroke(stroke).build() }.getOrNull()
                ?: return null
            return BuiltGesture(listOf(BuiltSlice(desc, dur)))
        }

        // Multi-segment / recorded swipe path
        val motions = buildMotionsFromWaypoints(
            startPt = startPt,
            endPt = endPt,
            totalSwipeDurationMs = swipeDurationMs.coerceIn(MINIMUM_STROKE_DURATION_MS, maxAllowed),
            waypoints = waypoints,
            randomize = randomize
        )

        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            buildMultiSliceOreoPlus(startPt, motions)
        } else {
            buildCompat24SingleStroke(startPt, motions, maxAllowed)
        }
    }

    fun randomizeDuration(baseMs: Long, randomize: Boolean, minMs: Long = MINIMUM_STROKE_DURATION_MS): Long {
        if (!randomize) return baseMs.coerceAtLeast(minMs)
        val offset = Random.nextLong(
            -RANDOMIZATION_DURATION_MAX_OFFSET_MS,
            RANDOMIZATION_DURATION_MAX_OFFSET_MS + 1L
        )
        return max(minMs, baseMs + offset)
    }

    private fun randomizeCoord(value: Int, randomize: Boolean): Int {
        if (!randomize) return value.coerceAtLeast(0)
        val offset = Random.nextInt(
            -RANDOMIZATION_POSITION_MAX_OFFSET_PX,
            RANDOMIZATION_POSITION_MAX_OFFSET_PX + 1
        )
        return (value + offset).coerceAtLeast(0)
    }

    private fun buildMotionsFromWaypoints(
        startPt: Point,
        endPt: Point,
        totalSwipeDurationMs: Long,
        waypoints: List<GestureMotionPoint>,
        randomize: Boolean
    ): List<Motion> {
        val result = ArrayList<Motion>(waypoints.size * 2 + 1)
        val hasExplicitDurations = waypoints.all { it.segmentDurationMs > 0L }
        val totalSegments = waypoints.size + 1
        val fallbackSegmentMs = (totalSwipeDurationMs / totalSegments).coerceAtLeast(MINIMUM_STROKE_DURATION_MS)
        var consumedMs = 0L

        for (wp in waypoints) {
            val pt = Point(randomizeCoord(wp.x, randomize), randomizeCoord(wp.y, randomize))
            val rawDur = if (hasExplicitDurations) wp.segmentDurationMs else fallbackSegmentMs
            val dur = randomizeDuration(rawDur, randomize, MINIMUM_STROKE_DURATION_MS)
            result.add(Motion.Move(pt, dur))
            consumedMs += dur
            if (wp.waitMs >= 1L) {
                val wait = randomizeDuration(wp.waitMs, randomize, MINIMUM_STROKE_DURATION_MS)
                result.add(Motion.Wait(wait))
                consumedMs += wait
            }
        }

        val finalSegRaw = (totalSwipeDurationMs - consumedMs).coerceAtLeast(fallbackSegmentMs)
        val finalDur = randomizeDuration(finalSegRaw, randomize, MINIMUM_STROKE_DURATION_MS)
        result.add(Motion.Move(endPt, finalDur))
        return result
    }

    @RequiresApi(Build.VERSION_CODES.O)
    private fun buildMultiSliceOreoPlus(startPt: Point, motions: List<Motion>): BuiltGesture? {
        if (motions.isEmpty()) return null
        val slices = ArrayList<BuiltSlice>(motions.size)
        var currentPos = startPt
        var continuedStroke: GestureDescription.StrokeDescription? = null

        motions.forEachIndexed { index, motion ->
            val willContinue = index < motions.lastIndex
            val path = Path()
            val durationMs: Long
            when (motion) {
                is Motion.Move -> {
                    path.moveTo(currentPos.x.toFloat(), currentPos.y.toFloat())
                    path.lineTo(motion.to.x.toFloat(), motion.to.y.toFloat())
                    durationMs = motion.durationMs.coerceIn(MINIMUM_STROKE_DURATION_MS, MAXIMUM_STROKE_DURATION_MS)
                    currentPos = motion.to
                }
                is Motion.Wait -> {
                    path.moveTo(currentPos.x.toFloat(), currentPos.y.toFloat())
                    durationMs = motion.durationMs.coerceIn(MINIMUM_STROKE_DURATION_MS, MAXIMUM_STROKE_DURATION_MS)
                }
            }

            val stroke = continuedStroke?.continueWith(path, 0L, durationMs, willContinue)
                ?: GestureDescription.StrokeDescription(path, 0L, durationMs, willContinue)

            val desc = runCatching { GestureDescription.Builder().addStroke(stroke).build() }.getOrNull()
                ?: return null
            slices.add(BuiltSlice(desc, durationMs))
            continuedStroke = if (willContinue) stroke else null
        }

        return BuiltGesture(slices)
    }

    private fun buildCompat24SingleStroke(
        startPt: Point,
        motions: List<Motion>,
        maxAllowed: Long
    ): BuiltGesture? {
        val path = Path().apply {
            moveTo(startPt.x.toFloat(), startPt.y.toFloat())
        }
        var totalDuration = 0L
        for (motion in motions) {
            when (motion) {
                is Motion.Move -> {
                    path.lineTo(motion.to.x.toFloat(), motion.to.y.toFloat())
                    totalDuration += motion.durationMs
                }
                is Motion.Wait -> {
                    totalDuration += motion.durationMs
                }
            }
        }
        val clampedDuration = totalDuration.coerceIn(MINIMUM_STROKE_DURATION_MS, maxAllowed)
        val stroke = GestureDescription.StrokeDescription(path, 0L, clampedDuration)
        val desc = runCatching { GestureDescription.Builder().addStroke(stroke).build() }.getOrNull()
            ?: return null
        return BuiltGesture(listOf(BuiltSlice(desc, clampedDuration)))
    }
}
