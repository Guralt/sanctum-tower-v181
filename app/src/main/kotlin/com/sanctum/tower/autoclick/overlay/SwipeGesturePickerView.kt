package com.sanctum.tower.autoclick.overlay

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PathMeasure
import android.graphics.PointF
import android.graphics.RadialGradient
import android.graphics.Shader
import android.os.Handler
import android.os.Looper
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import android.view.animation.AccelerateDecelerateInterpolator
import com.sanctum.tower.R
import com.sanctum.tower.autoclick.model.GestureMotionPoint
import kotlin.math.hypot
import kotlin.math.roundToInt

/**
 * Faithful port of Smart-AutoClicker's GestureEditorOverlayMenu + GestureBriefRenderer + GestureRecordView.
 * - Edit mode: displays Start (S), optional intermediate waypoints, End (E), connecting path,
 *   and animated traveler dot across the gesture duration; supports dragging any point with 48dp slop
 *   or nudging the active point via fine-tune controls.
 * - Record mode: displays 10dp-thick 60dp corner brackets and delegates to GestureRecorder to capture
 *   multi-segment paths and real swipe duration.
 */
class SwipeGesturePickerView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    data class SwipePickResult(
        val fromX: Int,
        val fromY: Int,
        val toX: Int,
        val toY: Int,
        val swipeDurationMs: Long,
        val waypoints: List<GestureMotionPoint>
    )

    private val density = context.resources.displayMetrics.density
    private val outerRadius = 28f * density
    private val innerRadius = 3f * density
    private val ringThickness = 6f * density
    private val glowRadius = outerRadius * 1.75f
    private val markerRadius = 15f * density
    private val touchSlopPx = 48f * density
    private val bracketThickness = 10f * density
    private val bracketLength = 60f * density

    private val haloColor = context.getColor(R.color.color_sanctum_halo)
    private val endHaloColor = context.getColor(R.color.md_theme_secondary)
    private val nightSurface = context.getColor(R.color.color_glass_panel_elevated)

    private val screenLoc = IntArray(2)
    private val points = mutableListOf<PointF>()
    private var waypointMeta = mutableListOf<GestureMotionPoint>()
    private var swipeDurationMs: Long = 350L
    private var pendingScreenInit: List<PointF>? = null

    private var activePointIndex: Int = 0
    private var draggingPointIndex: Int = -1
    private var dragOffsetX = 0f
    private var dragOffsetY = 0f

    var isRecordingMode: Boolean = false
        private set

    private var liveRecordTrail: List<PointF> = emptyList()
    private val path = Path()
    private val pathMeasure = PathMeasure()
    private var travelerProgress: Float = 0f
    private val mainHandler = Handler(Looper.getMainLooper())
    private var travelerAnimator: ValueAnimator? = null

    var onGestureChanged: ((label: String, screenX: Int, screenY: Int) -> Unit)? = null
    var onRecordingStateChanged: ((isRecording: Boolean) -> Unit)? = null

    private val gestureRecorder = GestureRecorder(
        displayDensity = density,
        onLiveTrailUpdated = { trail ->
            liveRecordTrail = trail
            invalidate()
        },
        onRecordedGesture = { recorded ->
            if (recorded != null) {
                applyRecordedResult(recorded)
            }
            setRecordingMode(false)
        }
    )

    private val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = haloColor
        style = Paint.Style.STROKE
        strokeWidth = 3f * density
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        pathEffect = DashPathEffect(floatArrayOf(12f * density, 8f * density), 0f)
    }

    private val recordTrailPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = haloColor
        style = Paint.Style.STROKE
        strokeWidth = 4f * density
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }

    private val bracketPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = haloColor
        style = Paint.Style.STROKE
        strokeWidth = bracketThickness
        strokeCap = Paint.Cap.SQUARE
    }

    private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }

    private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = ringThickness
    }

    private val markerFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = nightSurface
        style = Paint.Style.FILL
    }

    private val pinPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        style = Paint.Style.FILL
    }

    private val travelerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        style = Paint.Style.FILL
    }

    private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textSize = 11.5f * density
        textAlign = Paint.Align.CENTER
        isFakeBoldText = true
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        startTravelerAnimation()
    }

    override fun onDetachedFromWindow() {
        stopTravelerAnimation()
        gestureRecorder.clear()
        super.onDetachedFromWindow()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (w <= 0 || h <= 0) return

        val pending = pendingScreenInit
        if (pending != null && pending.size >= 2) {
            getLocationOnScreen(screenLoc)
            points.clear()
            pending.forEach { sp ->
                points.add(
                    PointF(
                        (sp.x - screenLoc[0]).coerceIn(0f, w.toFloat()),
                        (sp.y - screenLoc[1]).coerceIn(0f, h.toFloat())
                    )
                )
            }
            pendingScreenInit = null
            activePointIndex = activePointIndex.coerceIn(0, points.lastIndex)
            notifyActivePointChanged()
        } else if (points.isEmpty()) {
            points.add(PointF(w * 0.5f, h * 0.66f))
            points.add(PointF(w * 0.5f, h * 0.34f))
            activePointIndex = 0
            notifyActivePointChanged()
        }
        startTravelerAnimation()
    }

    fun setInitialSwipe(
        fromX: Int?,
        fromY: Int?,
        toX: Int?,
        toY: Int?,
        durationMs: Long,
        waypoints: List<GestureMotionPoint>
    ) {
        swipeDurationMs = durationMs.coerceIn(1L, 59_999L)
        waypointMeta = waypoints.toMutableList()
        if (fromX == null || fromY == null || toX == null || toY == null) {
            invalidate()
            return
        }
        val screenPts = ArrayList<PointF>(waypoints.size + 2).apply {
            add(PointF(fromX.toFloat(), fromY.toFloat()))
            waypoints.forEach { add(PointF(it.x.toFloat(), it.y.toFloat())) }
            add(PointF(toX.toFloat(), toY.toFloat()))
        }
        if (width > 0 && height > 0) {
            getLocationOnScreen(screenLoc)
            points.clear()
            screenPts.forEach { sp ->
                points.add(
                    PointF(
                        (sp.x - screenLoc[0]).coerceIn(0f, width.toFloat()),
                        (sp.y - screenLoc[1]).coerceIn(0f, height.toFloat())
                    )
                )
            }
            activePointIndex = 0
            notifyActivePointChanged()
            startTravelerAnimation()
            invalidate()
        } else {
            pendingScreenInit = screenPts
        }
    }

    fun setRecordingMode(enabled: Boolean) {
        if (isRecordingMode == enabled) return
        isRecordingMode = enabled
        if (enabled) {
            stopTravelerAnimation()
            liveRecordTrail = emptyList()
        } else {
            gestureRecorder.clear()
            startTravelerAnimation()
        }
        onRecordingStateChanged?.invoke(enabled)
        invalidate()
    }

    fun nudgeActivePoint(dx: Int, dy: Int) {
        if (points.isEmpty() || isRecordingMode) return
        val idx = activePointIndex.coerceIn(0, points.lastIndex)
        val p = points[idx]
        p.x = (p.x + dx).coerceIn(0f, width.toFloat().coerceAtLeast(1f))
        p.y = (p.y + dy).coerceIn(0f, height.toFloat().coerceAtLeast(1f))
        syncWaypointMetaPoint(idx, p)
        notifyActivePointChanged()
        invalidate()
    }

    fun getSwipeResult(): SwipePickResult {
        getLocationOnScreen(screenLoc)
        if (points.size < 2) {
            return SwipePickResult(540, 1400, 540, 500, swipeDurationMs, emptyList())
        }
        val first = points.first()
        val last = points.last()
        val fromX = (first.x + screenLoc[0]).roundToInt().coerceAtLeast(0)
        val fromY = (first.y + screenLoc[1]).roundToInt().coerceAtLeast(0)
        val toX = (last.x + screenLoc[0]).roundToInt().coerceAtLeast(0)
        val toY = (last.y + screenLoc[1]).roundToInt().coerceAtLeast(0)

        val outWaypoints = ArrayList<GestureMotionPoint>((points.size - 2).coerceAtLeast(0))
        for (i in 1 until points.lastIndex) {
            val pt = points[i]
            val sx = (pt.x + screenLoc[0]).roundToInt().coerceAtLeast(0)
            val sy = (pt.y + screenLoc[1]).roundToInt().coerceAtLeast(0)
            val existingMeta = waypointMeta.getOrNull(i - 1)
            outWaypoints.add(
                GestureMotionPoint(
                    x = sx,
                    y = sy,
                    waitMs = existingMeta?.waitMs ?: 0L,
                    segmentDurationMs = existingMeta?.segmentDurationMs ?: 0L
                )
            )
        }

        return SwipePickResult(
            fromX = fromX,
            fromY = fromY,
            toX = toX,
            toY = toY,
            swipeDurationMs = swipeDurationMs,
            waypoints = outWaypoints
        )
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (isRecordingMode) {
            getLocationOnScreen(screenLoc)
            return gestureRecorder.processEvent(event, screenLoc[0], screenLoc[1])
        }

        if (points.size < 2) return super.onTouchEvent(event)
        val w = width.toFloat().coerceAtLeast(1f)
        val h = height.toFloat().coerceAtLeast(1f)

        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                val hitIdx = findNearestPointIndex(event.x, event.y)
                if (hitIdx >= 0) {
                    draggingPointIndex = hitIdx
                    activePointIndex = hitIdx
                    dragOffsetX = points[hitIdx].x - event.x
                    dragOffsetY = points[hitIdx].y - event.y
                    stopTravelerAnimation()
                    notifyActivePointChanged()
                    invalidate()
                    return true
                }
                return false
            }
            MotionEvent.ACTION_MOVE -> {
                if (draggingPointIndex in points.indices) {
                    val p = points[draggingPointIndex]
                    p.x = (event.x + dragOffsetX).coerceIn(0f, w)
                    p.y = (event.y + dragOffsetY).coerceIn(0f, h)
                    syncWaypointMetaPoint(draggingPointIndex, p)
                    notifyActivePointChanged()
                    invalidate()
                    return true
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (draggingPointIndex >= 0) {
                    draggingPointIndex = -1
                    startTravelerAnimation()
                    invalidate()
                    return true
                }
            }
        }
        return super.onTouchEvent(event)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (isRecordingMode) {
            drawRecordBrackets(canvas)
            drawLiveRecordTrail(canvas)
            return
        }

        if (points.size < 2) return

        path.reset()
        path.moveTo(points[0].x, points[0].y)
        for (i in 1 until points.size) {
            path.lineTo(points[i].x, points[i].y)
        }
        canvas.drawPath(path, linePaint)

        // Draw animated traveler dot when not dragging
        if (draggingPointIndex < 0) {
            pathMeasure.setPath(path, false)
            val totalLen = pathMeasure.length
            if (totalLen > 1f) {
                val pos = FloatArray(2)
                pathMeasure.getPosTan(totalLen * travelerProgress, pos, null)
                glowPaint.shader = RadialGradient(
                    pos[0], pos[1], markerRadius * 1.4f,
                    Color.argb(130, 92, 200, 255), Color.TRANSPARENT, Shader.TileMode.CLAMP
                )
                canvas.drawCircle(pos[0], pos[1], markerRadius * 1.4f, glowPaint)
                canvas.drawCircle(pos[0], pos[1], 5f * density, travelerPaint)
            }
        }

        // Draw waypoints + Start (S) + End (E)
        for (i in points.indices) {
            val pt = points[i]
            val isStart = (i == 0)
            val isEnd = (i == points.lastIndex)
            val isActive = (i == activePointIndex)
            val accent = if (isEnd) endHaloColor else haloColor

            if (isStart || isEnd || isActive) {
                glowPaint.shader = RadialGradient(
                    pt.x,
                    pt.y,
                    glowRadius,
                    Color.argb(if (isActive) 85 else 50, Color.red(accent), Color.green(accent), Color.blue(accent)),
                    Color.TRANSPARENT,
                    Shader.TileMode.CLAMP
                )
                canvas.drawCircle(pt.x, pt.y, glowRadius, glowPaint)
            }

            if (isStart || isEnd) {
                ringPaint.color = accent
                ringPaint.alpha = when {
                    isStart -> if (isActive) 255 else 220
                    else -> if (isActive) 225 else 180
                }
                canvas.drawCircle(pt.x, pt.y, outerRadius, ringPaint)
                canvas.drawCircle(pt.x, pt.y, markerRadius, markerFillPaint)
                if (isEnd) {
                    ringPaint.color = Color.WHITE
                    ringPaint.alpha = 200
                    ringPaint.strokeWidth = 1.5f * density
                    canvas.drawCircle(pt.x, pt.y, markerRadius, ringPaint)
                    ringPaint.strokeWidth = ringThickness
                }
                val label = if (isStart) "S" else "E"
                val textY = pt.y - (labelPaint.descent() + labelPaint.ascent()) / 2f
                canvas.drawText(label, pt.x, textY, labelPaint)
            } else {
                val wpRadius = if (isActive) 13f * density else 10f * density
                canvas.drawCircle(pt.x, pt.y, wpRadius, markerFillPaint)
                ringPaint.color = haloColor
                ringPaint.alpha = 255
                ringPaint.strokeWidth = 2.5f * density
                canvas.drawCircle(pt.x, pt.y, wpRadius, ringPaint)
                ringPaint.strokeWidth = ringThickness
                canvas.drawCircle(pt.x, pt.y, innerRadius, pinPaint)
            }
        }
    }

    private fun drawRecordBrackets(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        val half = bracketThickness / 2f
        val len = bracketLength
        // Top-Left
        canvas.drawLine(half, half, half + len, half, bracketPaint)
        canvas.drawLine(half, half, half, half + len, bracketPaint)
        // Top-Right
        canvas.drawLine(w - half - len, half, w - half, half, bracketPaint)
        canvas.drawLine(w - half, half, w - half, half + len, bracketPaint)
        // Bottom-Left
        canvas.drawLine(half, h - half, half + len, h - half, bracketPaint)
        canvas.drawLine(half, h - half - len, half, h - half, bracketPaint)
        // Bottom-Right
        canvas.drawLine(w - half - len, h - half, w - half, h - half, bracketPaint)
        canvas.drawLine(w - half, h - half - len, w - half, h - half, bracketPaint)
    }

    private fun drawLiveRecordTrail(canvas: Canvas) {
        if (liveRecordTrail.size < 2) return
        path.reset()
        path.moveTo(liveRecordTrail[0].x, liveRecordTrail[0].y)
        for (i in 1 until liveRecordTrail.size) {
            path.lineTo(liveRecordTrail[i].x, liveRecordTrail[i].y)
        }
        canvas.drawPath(path, recordTrailPaint)
    }

    private fun applyRecordedResult(res: GestureRecorder.RecordedSwipeResult) {
        getLocationOnScreen(screenLoc)
        swipeDurationMs = res.swipeDurationMs
        waypointMeta = res.waypoints.toMutableList()

        val w = width.toFloat().coerceAtLeast(1f)
        val h = height.toFloat().coerceAtLeast(1f)
        points.clear()
        points.add(
            PointF(
                (res.fromX - screenLoc[0]).toFloat().coerceIn(0f, w),
                (res.fromY - screenLoc[1]).toFloat().coerceIn(0f, h)
            )
        )
        res.waypoints.forEach { wp ->
            points.add(
                PointF(
                    (wp.x - screenLoc[0]).toFloat().coerceIn(0f, w),
                    (wp.y - screenLoc[1]).toFloat().coerceIn(0f, h)
                )
            )
        }
        points.add(
            PointF(
                (res.toX - screenLoc[0]).toFloat().coerceIn(0f, w),
                (res.toY - screenLoc[1]).toFloat().coerceIn(0f, h)
            )
        )
        activePointIndex = 0
        notifyActivePointChanged()
        invalidate()
    }

    private fun syncWaypointMetaPoint(index: Int, pt: PointF) {
        if (index in 1 until points.lastIndex) {
            val metaIdx = index - 1
            val existing = waypointMeta.getOrNull(metaIdx) ?: return
            getLocationOnScreen(screenLoc)
            waypointMeta[metaIdx] = existing.copy(
                x = (pt.x + screenLoc[0]).roundToInt().coerceAtLeast(0),
                y = (pt.y + screenLoc[1]).roundToInt().coerceAtLeast(0)
            )
        }
    }

    private fun findNearestPointIndex(x: Float, y: Float): Int {
        var bestIdx = -1
        var bestDist = touchSlopPx
        for (i in points.indices) {
            val d = hypot(x - points[i].x, y - points[i].y)
            if (d <= bestDist) {
                bestDist = d
                bestIdx = i
            }
        }
        return bestIdx
    }

    private fun notifyActivePointChanged() {
        if (points.isEmpty()) return
        val idx = activePointIndex.coerceIn(0, points.lastIndex)
        getLocationOnScreen(screenLoc)
        val pt = points[idx]
        val sx = (pt.x + screenLoc[0]).roundToInt().coerceAtLeast(0)
        val sy = (pt.y + screenLoc[1]).roundToInt().coerceAtLeast(0)
        val label = when {
            idx == 0 -> "S: $sx, $sy"
            idx == points.lastIndex -> "E: $sx, $sy"
            else -> "P$idx: $sx, $sy"
        }
        onGestureChanged?.invoke(label, sx, sy)
    }

    private fun startTravelerAnimation() {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            mainHandler.post { startTravelerAnimation() }
            return
        }
        stopTravelerAnimation()
        if (points.size < 2 || isRecordingMode) return
        travelerAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = swipeDurationMs.coerceIn(200L, 4000L)
            interpolator = AccelerateDecelerateInterpolator()
            addUpdateListener { anim ->
                travelerProgress = anim.animatedValue as Float
                invalidate()
            }
            addListener(object : AnimatorListenerAdapter() {
                private var cancelled = false
                override fun onAnimationCancel(animation: Animator) {
                    cancelled = true
                }
                override fun onAnimationEnd(animation: Animator) {
                    if (!cancelled && isAttachedToWindow && !isRecordingMode && draggingPointIndex < 0) {
                        postDelayed({
                            if (isAttachedToWindow && !isRecordingMode && draggingPointIndex < 0) {
                                startTravelerAnimation()
                            }
                        }, 1000L)
                    }
                }
            })
            start()
        }
    }

    private fun stopTravelerAnimation() {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            mainHandler.post { stopTravelerAnimation() }
            return
        }
        travelerAnimator?.cancel()
        travelerAnimator = null
    }
}
