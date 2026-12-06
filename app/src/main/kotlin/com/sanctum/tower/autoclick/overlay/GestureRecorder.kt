package com.sanctum.tower.autoclick.overlay

import android.accessibilityservice.GestureDescription
import android.graphics.PointF
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.MotionEvent
import com.sanctum.tower.autoclick.AutoClickLog
import com.sanctum.tower.autoclick.engine.AndroidGestureBuilder
import com.sanctum.tower.autoclick.model.GestureMotionPoint
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Faithful port of Smart-AutoClicker's GestureRecorder & GestureFingerState.
 * Filters jitter (STILL_THRESHOLD_DP = 10dp), detects direction changes (cosAngle < 0.9848 / ~10°
 * after MOVE_ANGLE_LOCK_DISTANCE_THRESHOLD_DP = 16dp), and captures pauses >= 200ms as Wait motions.
 */
class GestureRecorder(
    private val displayDensity: Float,
    private val onLiveTrailUpdated: (points: List<PointF>) -> Unit = {},
    private val onRecordedTouchAction: ((RecordedTouchAction?) -> Unit)? = null,
    private val onRecordedGesture: (RecordedSwipeResult?) -> Unit = {}
) {

    sealed class RecordedTouchAction {
        data class Click(
            val x: Int,
            val y: Int,
            val pressDurationMs: Long
        ) : RecordedTouchAction()

        data class Swipe(
            val fromX: Int,
            val fromY: Int,
            val toX: Int,
            val toY: Int,
            val swipeDurationMs: Long,
            val waypoints: List<GestureMotionPoint>
        ) : RecordedTouchAction()
    }

    data class RecordedSwipeResult(
        val fromX: Int,
        val fromY: Int,
        val toX: Int,
        val toY: Int,
        val swipeDurationMs: Long,
        val waypoints: List<GestureMotionPoint>
    )

    private sealed class Motion {
        data class Press(val position: PointF) : Motion()
        data class Move(val to: PointF, val durationMs: Long) : Motion()
        data class Wait(val durationMs: Long) : Motion()
        data object Release : Motion()
    }

    private class FingerState(
        val initialPosition: PointF,
        private val initialEventTime: Long,
        displayDensity: Float
    ) {
        private val isWaitSupported = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
        private val stillThresholdPx = STILL_THRESHOLD_DP * displayDensity
        private val moveAngleLockDistancePx = MOVE_ANGLE_LOCK_DISTANCE_THRESHOLD_DP * displayDensity

        val motions = mutableListOf<Motion>(Motion.Press(initialPosition))
        var maxDisplacementPx: Float = 0f
            private set

        private var latestEventTimeMs: Long = initialEventTime
        private var currentSegmentDirection: PointF? = null
        private var moveStartPosition: PointF = initialPosition
        private var moveDistanceFromStart: Float = 0f
        private var stillStartPosition: PointF = initialPosition
        private var stillStartEventTimeMs: Long = initialEventTime
        private var lastEventTimeMs: Long = initialEventTime

        fun addMoveOrWait(newPosition: PointF, eventTime: Long) {
            val pressDx = newPosition.x - initialPosition.x
            val pressDy = newPosition.y - initialPosition.y
            val distFromInitial = sqrt(pressDx * pressDx + pressDy * pressDy)
            if (distFromInitial > maxDisplacementPx) {
                maxDisplacementPx = distFromInitial
            }

            val previousEventTimeMs = latestEventTimeMs
            latestEventTimeMs = eventTime
            val last = motions.lastOrNull()

            val dtStill = eventTime - stillStartEventTimeMs
            val dxStill = newPosition.x - stillStartPosition.x
            val dyStill = newPosition.y - stillStartPosition.y
            val distanceFromStill = sqrt(dxStill * dxStill + dyStill * dyStill)

            if (distanceFromStill <= stillThresholdPx) {
                recordWaitIfLongEnough(durationMs = dtStill)
                return
            }

            if (last is Motion.Wait) lastEventTimeMs = previousEventTimeMs
            stillStartPosition = newPosition
            stillStartEventTimeMs = eventTime

            val dtLast = (eventTime - lastEventTimeMs).coerceAtLeast(0L)
            lastEventTimeMs = eventTime

            val dxRef = newPosition.x - moveStartPosition.x
            val dyRef = newPosition.y - moveStartPosition.y
            val distanceFromRef = sqrt(dxRef * dxRef + dyRef * dyRef)
            if (distanceFromRef <= 0.001f) return
            val directionFromRef = PointF(dxRef / distanceFromRef, dyRef / distanceFromRef)

            val segmentDirection = currentSegmentDirection
            val previousDistanceFromMoveStart = moveDistanceFromStart
            moveDistanceFromStart = distanceFromRef

            if (last !is Motion.Move) {
                motions.add(Motion.Move(to = newPosition, durationMs = dtLast))
                currentSegmentDirection =
                    if (distanceFromRef > moveAngleLockDistancePx) directionFromRef else null
                return
            }

            if (segmentDirection == null) {
                motions[motions.lastIndex] = Motion.Move(
                    to = newPosition,
                    durationMs = last.durationMs + dtLast
                )
                if (distanceFromRef > moveAngleLockDistancePx) {
                    currentSegmentDirection = directionFromRef
                }
                return
            }

            val cosAngle = directionFromRef.x * segmentDirection.x + directionFromRef.y * segmentDirection.y
            val distance = distanceFromRef - previousDistanceFromMoveStart
            if (cosAngle >= DIRECTION_SIMILARITY_THRESHOLD && distance > -stillThresholdPx) {
                motions[motions.lastIndex] = Motion.Move(
                    to = newPosition,
                    durationMs = last.durationMs + dtLast
                )
            } else {
                motions.add(Motion.Move(to = newPosition, durationMs = dtLast))
                moveStartPosition = newPosition
                currentSegmentDirection = null
            }
        }

        fun addRelease(eventTime: Long) {
            latestEventTimeMs = eventTime
            recordWaitIfLongEnough(durationMs = eventTime - stillStartEventTimeMs)
            motions.add(Motion.Release)
        }

        private fun recordWaitIfLongEnough(durationMs: Long) {
            if (motions.lastOrNull() is Motion.Wait) {
                motions[motions.lastIndex] = Motion.Wait(durationMs)
                return
            }
            if (!isWaitSupported || durationMs < MIN_WAIT_DURATION_MS) return
            motions.add(Motion.Wait(durationMs))
            moveStartPosition = stillStartPosition
            currentSegmentDirection = null
        }
    }

    private var activePointerId: Int = MotionEvent.INVALID_POINTER_ID
    private var activeFinger: FingerState? = null
    private var firstFingerEventTime: Long = 0L
    private var ignoreTrailingUp: Boolean = false
    private val liveTrail = mutableListOf<PointF>()
    private val handler = Handler(Looper.getMainLooper())
    private val timeoutRunnable = Runnable { finishOnMaxDuration() }
    private val minSwipeDistancePx = MIN_SWIPE_DISTANCE_DP * displayDensity

    private val maxDurationMs: Long = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
        (GestureDescription.getMaxGestureDuration() - 1L)
            .coerceAtMost(AndroidGestureBuilder.MAXIMUM_STROKE_DURATION_MS)
    } else {
        AndroidGestureBuilder.MAXIMUM_STROKE_DURATION_MS
    }

    fun processEvent(event: MotionEvent, offsetX: Int = 0, offsetY: Int = 0): Boolean {
        if (activeFinger != null && event.eventTime - firstFingerEventTime > maxDurationMs) {
            AutoClickLog.w("GestureRecorder maxDurationMs exceeded -> finishing finger")
            finishOnMaxDuration()
            return true
        }

        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                ignoreTrailingUp = false
                val p = PointF(event.x + offsetX, event.y + offsetY)
                activePointerId = event.getPointerId(0)
                firstFingerEventTime = event.eventTime
                activeFinger = FingerState(p, event.eventTime, displayDensity)
                liveTrail.clear()
                liveTrail.add(PointF(event.x, event.y))
                onLiveTrailUpdated(liveTrail.toList())
                handler.postDelayed(timeoutRunnable, maxDurationMs)
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                if (ignoreTrailingUp) return false
                var finger = activeFinger
                if (finger == null) {
                    // Fallback recovery if ACTION_DOWN was missed or intercepted at edge
                    val p = PointF(event.x + offsetX, event.y + offsetY)
                    activePointerId = event.getPointerId(0)
                    firstFingerEventTime = event.eventTime
                    finger = FingerState(p, event.eventTime, displayDensity)
                    activeFinger = finger
                    liveTrail.clear()
                    liveTrail.add(PointF(event.x, event.y))
                    handler.postDelayed(timeoutRunnable, maxDurationMs)
                    AutoClickLog.w("GestureRecorder recovered missing ACTION_DOWN on ACTION_MOVE")
                }
                val idx = event.findPointerIndex(activePointerId)
                if (idx >= 0) {
                    val x = event.getX(idx)
                    val y = event.getY(idx)
                    finger.addMoveOrWait(PointF(x + offsetX, y + offsetY), event.eventTime)
                    liveTrail.add(PointF(x, y))
                    onLiveTrailUpdated(liveTrail.toList())
                }
                return true
            }
            MotionEvent.ACTION_POINTER_UP -> {
                val idx = event.actionIndex
                if (event.getPointerId(idx) == activePointerId) {
                    ignoreTrailingUp = true
                    finishFinger(event.eventTime, reason = "pointer_up")
                }
                return true
            }
            MotionEvent.ACTION_UP -> {
                if (ignoreTrailingUp) {
                    ignoreTrailingUp = false
                    return true
                }
                finishFinger(event.eventTime, reason = "up")
                return true
            }
            MotionEvent.ACTION_CANCEL -> {
                ignoreTrailingUp = false
                AutoClickLog.w("GestureRecorder ACTION_CANCEL")
                clear()
                onRecordedTouchAction?.invoke(null)
                onRecordedGesture(null)
                return true
            }
            else -> return false
        }
    }

    fun clear() {
        handler.removeCallbacks(timeoutRunnable)
        activeFinger = null
        activePointerId = MotionEvent.INVALID_POINTER_ID
        firstFingerEventTime = 0L
        liveTrail.clear()
        onLiveTrailUpdated(emptyList())
    }

    private fun finishOnMaxDuration() {
        val releaseTime = firstFingerEventTime + maxDurationMs
        ignoreTrailingUp = true
        finishFinger(releaseTime, reason = "max_duration")
    }

    private fun finishFinger(eventTime: Long, reason: String) {
        handler.removeCallbacks(timeoutRunnable)
        val finger = activeFinger ?: run {
            AutoClickLog.w("GestureRecorder finishFinger($reason): activeFinger is null")
            clear()
            onRecordedTouchAction?.invoke(null)
            onRecordedGesture(null)
            return
        }
        val pressDuration = (eventTime - firstFingerEventTime).coerceIn(
            AndroidGestureBuilder.MINIMUM_STROKE_DURATION_MS,
            5_000L
        )
        finger.addRelease(eventTime)
        val hasEnoughSwipeTravel = finger.maxDisplacementPx >= minSwipeDistancePx
        val swipeResult = if (hasEnoughSwipeTravel) buildResult(finger.motions) else null
        val touchAction = if (swipeResult != null) {
            RecordedTouchAction.Swipe(
                fromX = swipeResult.fromX,
                fromY = swipeResult.fromY,
                toX = swipeResult.toX,
                toY = swipeResult.toY,
                swipeDurationMs = swipeResult.swipeDurationMs,
                waypoints = swipeResult.waypoints
            )
        } else {
            val press = finger.motions.firstOrNull() as? Motion.Press
                ?: Motion.Press(finger.initialPosition)
            RecordedTouchAction.Click(
                x = press.position.x.roundToInt().coerceAtLeast(0),
                y = press.position.y.roundToInt().coerceAtLeast(0),
                pressDurationMs = pressDuration.coerceAtLeast(30L)
            )
        }
        AutoClickLog.d(
            "GestureRecorder finishFinger($reason) maxDispPx=${finger.maxDisplacementPx.roundToInt()} " +
                "minSwipePx=${minSwipeDistancePx.roundToInt()} result=${touchAction::class.java.simpleName}"
        )
        clear()
        onRecordedTouchAction?.invoke(touchAction)
        onRecordedGesture(swipeResult)
    }

    private fun buildResult(motions: List<Motion>): RecordedSwipeResult? {
        val press = motions.firstOrNull() as? Motion.Press ?: return null
        val moves = motions.filterIsInstance<Motion.Move>()
        if (moves.isEmpty()) return null

        val fromX = press.position.x.roundToInt().coerceAtLeast(0)
        val fromY = press.position.y.roundToInt().coerceAtLeast(0)
        val lastMove = moves.last()
        val toX = lastMove.to.x.roundToInt().coerceAtLeast(0)
        val toY = lastMove.to.y.roundToInt().coerceAtLeast(0)

        var totalDurationMs = 0L
        val waypoints = mutableListOf<GestureMotionPoint>()

        // Walk moves and any trailing wait attached to each intermediate move
        var i = 1
        while (i < motions.size) {
            when (val m = motions[i]) {
                is Motion.Move -> {
                    val segDur = m.durationMs.coerceAtLeast(AndroidGestureBuilder.MINIMUM_STROKE_DURATION_MS)
                    totalDurationMs += segDur
                    val isLastMove = (m === lastMove)
                    if (!isLastMove) {
                        var waitAfterMs = 0L
                        val next = motions.getOrNull(i + 1)
                        if (next is Motion.Wait) {
                            waitAfterMs = next.durationMs.coerceAtLeast(0L)
                            totalDurationMs += waitAfterMs
                            i++
                        }
                        waypoints.add(
                            GestureMotionPoint(
                                x = m.to.x.roundToInt().coerceAtLeast(0),
                                y = m.to.y.roundToInt().coerceAtLeast(0),
                                waitMs = waitAfterMs,
                                segmentDurationMs = segDur
                            )
                        )
                    }
                }
                is Motion.Wait -> {
                    totalDurationMs += m.durationMs.coerceAtLeast(0L)
                }
                else -> Unit
            }
            i++
        }

        val clampedTotal = totalDurationMs.coerceIn(
            AndroidGestureBuilder.MINIMUM_STROKE_DURATION_MS,
            AndroidGestureBuilder.MAXIMUM_STROKE_DURATION_MS
        )

        return RecordedSwipeResult(
            fromX = fromX,
            fromY = fromY,
            toX = toX,
            toY = toY,
            swipeDurationMs = clampedTotal,
            waypoints = waypoints
        )
    }

    private companion object {
        const val STILL_THRESHOLD_DP = 10f
        const val MOVE_ANGLE_LOCK_DISTANCE_THRESHOLD_DP = 16f
        const val MIN_SWIPE_DISTANCE_DP = 24f
        const val MIN_WAIT_DURATION_MS = 200L
        const val DIRECTION_SIMILARITY_THRESHOLD = 0.9848f
    }
}
