package com.sanctum.tower.autoclick.overlay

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
import android.view.animation.DecelerateInterpolator
import com.sanctum.tower.R
import com.sanctum.tower.autoclick.AutoClickLog
import com.sanctum.tower.autoclick.model.RegularAction
import kotlin.math.roundToInt

/**
 * Full-screen canvas for Simple-mode Actions Submenu:
 * - All-markers preview mode: renders EVERY RegularAction marker in the scenario simultaneously
 *   (#1, #2, #3...) with full highlight & animated Swipe traveler on the selected step.
 * - Record mode: displays corner brackets and captures taps (Click) or swipes (Swipe) via GestureRecorder.
 */
class DumbStepBriefView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    private val density = context.resources.displayMetrics.density
    private val outerRadius = 26f * density
    private val ringThickness = 5f * density
    private val glowRadius = outerRadius * 1.7f
    private val markerRadius = 14f * density
    private val bracketThickness = 8f * density
    private val bracketLength = 54f * density

    private val haloColor = context.getColor(R.color.color_sanctum_halo)
    private val endHaloColor = context.getColor(R.color.md_theme_secondary)
    private val recordBracketColor = context.getColor(R.color.md_theme_error)
    private val nightSurface = context.getColor(R.color.color_glass_panel_elevated)

    private val screenLoc = IntArray(2)
    private var previewSteps: List<RegularAction> = emptyList()
    private var selectedStepIndex: Int = 0
    private var isRecording = false
    private var liveTrail: List<PointF> = emptyList()
    private var onRecordedCallback: ((GestureRecorder.RecordedTouchAction?) -> Unit)? = null

    private val path = Path()
    private val pathMeasure = PathMeasure()
    private var travelerProgress = 0f
    private val mainHandler = Handler(Looper.getMainLooper())
    private var travelerAnimator: ValueAnimator? = null
    private var clickPulseProgress = 0f
    private var clickPulseAnimator: ValueAnimator? = null

    private val gestureRecorder = GestureRecorder(
        displayDensity = density,
        onLiveTrailUpdated = { pts ->
            liveTrail = pts
            invalidate()
        },
        onRecordedTouchAction = { action ->
            onRecordedCallback?.invoke(action)
        }
    )

    private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = haloColor
        style = Paint.Style.STROKE
        strokeWidth = ringThickness
    }

    private val ringBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(180, 3, 29, 48)
        style = Paint.Style.STROKE
        strokeWidth = ringThickness + 2f * density
    }

    private val innerDotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        style = Paint.Style.FILL
    }

    private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }

    private val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = haloColor
        style = Paint.Style.STROKE
        strokeWidth = 3f * density
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        pathEffect = DashPathEffect(floatArrayOf(12f * density, 8f * density), 0f)
    }

    private val markerFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }

    private val markerStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        style = Paint.Style.STROKE
        strokeWidth = 2f * density
    }

    private val markerTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textAlign = Paint.Align.CENTER
        textSize = 11f * density
        isFakeBoldText = true
    }

    private val badgeBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = nightSurface
        style = Paint.Style.FILL
    }

    private val badgeBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = haloColor
        style = Paint.Style.STROKE
        strokeWidth = 1.5f * density
    }

    private val pulseRingPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = haloColor
        style = Paint.Style.STROKE
        strokeWidth = 2.5f * density
    }

    private val trailPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = haloColor
        style = Paint.Style.STROKE
        strokeWidth = 4f * density
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }

    private val bracketPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = recordBracketColor
        style = Paint.Style.STROKE
        strokeWidth = bracketThickness
        strokeCap = Paint.Cap.SQUARE
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        syncAnimatorsWithState()
    }

    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        syncAnimatorsWithState()
    }

    override fun onDetachedFromWindow() {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            mainHandler.post {
                stopTraveler()
                stopClickPulse()
            }
        } else {
            stopTraveler()
            stopClickPulse()
        }
        gestureRecorder.clear()
        super.onDetachedFromWindow()
    }

    fun setActionsPreview(steps: List<RegularAction>, selectedIdx: Int) {
        previewSteps = steps
        selectedStepIndex = if (steps.isEmpty()) 0 else selectedIdx.coerceIn(0, steps.lastIndex)
        AutoClickLog.d(
            "DumbStepBriefView setActionsPreview count=${steps.size} " +
                "selected=$selectedStepIndex isRecording=$isRecording visibility=$visibility"
        )
        syncAnimatorsWithState()
        invalidate()
    }

    fun setRecordingMode(
        enabled: Boolean,
        onRecorded: ((GestureRecorder.RecordedTouchAction?) -> Unit)? = null
    ) {
        AutoClickLog.d("DumbStepBriefView setRecordingMode enabled=$enabled wasRecording=$isRecording")
        isRecording = enabled
        onRecordedCallback = if (enabled) onRecorded else null
        gestureRecorder.clear()
        liveTrail = emptyList()
        syncAnimatorsWithState()
        invalidate()
    }

    private fun syncAnimatorsWithState() {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            mainHandler.post { syncAnimatorsWithState() }
            return
        }
        val visible = isAttachedToWindow && isShown
        val selected = previewSteps.getOrNull(selectedStepIndex)
        if (!visible || isRecording || selected == null) {
            stopTraveler()
            stopClickPulse()
            return
        }
        when (selected) {
            is RegularAction.Swipe -> {
                stopClickPulse()
                startTraveler(selected.swipeDurationMs)
            }
            is RegularAction.Click -> {
                stopTraveler()
                startClickPulse()
            }
            is RegularAction.Pause -> {
                stopTraveler()
                stopClickPulse()
            }
        }
    }

    private fun startTraveler(durationMs: Long) {
        stopTraveler()
        travelerAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = durationMs.coerceIn(280L, 2500L)
            repeatCount = ValueAnimator.INFINITE
            interpolator = AccelerateDecelerateInterpolator()
            addUpdateListener { anim ->
                travelerProgress = anim.animatedValue as Float
                invalidate()
            }
            start()
        }
    }

    private fun stopTraveler() {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            mainHandler.post { stopTraveler() }
            return
        }
        travelerAnimator?.cancel()
        travelerAnimator = null
        travelerProgress = 0f
    }

    private fun startClickPulse() {
        if (clickPulseAnimator?.isRunning == true) return
        stopClickPulse()
        clickPulseAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 1300L
            repeatCount = ValueAnimator.INFINITE
            interpolator = DecelerateInterpolator()
            addUpdateListener { anim ->
                clickPulseProgress = anim.animatedValue as Float
                invalidate()
            }
            start()
        }
    }

    private fun stopClickPulse() {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            mainHandler.post { stopClickPulse() }
            return
        }
        clickPulseAnimator?.cancel()
        clickPulseAnimator = null
        clickPulseProgress = 0f
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (!isRecording) return false
        getLocationOnScreen(screenLoc)
        return gestureRecorder.processEvent(event, screenLoc[0], screenLoc[1])
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (isRecording) {
            drawCornerBrackets(canvas)
            drawLiveTrail(canvas)
            return
        }
        if (previewSteps.isEmpty()) return

        getLocationOnScreen(screenLoc)
        val ox = screenLoc[0].toFloat()
        val oy = screenLoc[1].toFloat()

        // Draw non-selected markers first so the active marker stays crisp on top.
        previewSteps.forEachIndexed { idx, step ->
            if (idx != selectedStepIndex) {
                drawActionMarker(canvas, step, idx, isSelected = false, ox = ox, oy = oy)
            }
        }
        previewSteps.getOrNull(selectedStepIndex)?.let { selected ->
            drawActionMarker(canvas, selected, selectedStepIndex, isSelected = true, ox = ox, oy = oy)
        }
    }

    private fun drawActionMarker(
        canvas: Canvas,
        act: RegularAction,
        idx: Int,
        isSelected: Boolean,
        ox: Float,
        oy: Float
    ) {
        val alphaInt = if (isSelected) 255 else 185
        val label = if (act.isInfinite) "#${idx + 1} ∞" else "#${idx + 1}"

        when (act) {
            is RegularAction.Click -> {
                val lx = act.x - ox
                val ly = act.y - oy
                val r = if (isSelected) outerRadius else outerRadius * 0.86f
                if (isSelected) {
                    glowPaint.shader = RadialGradient(
                        lx,
                        ly,
                        glowRadius,
                        Color.argb(95, 92, 200, 255),
                        Color.TRANSPARENT,
                        Shader.TileMode.CLAMP
                    )
                    canvas.drawCircle(lx, ly, glowRadius, glowPaint)
                    val pulseAlpha = (200f * (1f - clickPulseProgress.coerceIn(0f, 1f))).roundToInt().coerceIn(0, 255)
                    if (pulseAlpha > 0) {
                        val pulseR = outerRadius + (glowRadius - outerRadius) * clickPulseProgress.coerceIn(0f, 1f)
                        pulseRingPaint.alpha = pulseAlpha
                        canvas.drawCircle(lx, ly, pulseR, pulseRingPaint)
                    }
                }
                ringBorderPaint.alpha = alphaInt
                ringPaint.alpha = alphaInt
                innerDotPaint.alpha = alphaInt
                canvas.drawCircle(lx, ly, r, ringBorderPaint)
                canvas.drawCircle(lx, ly, r, ringPaint)
                canvas.drawCircle(lx, ly, (if (isSelected) 4f else 3.2f) * density, innerDotPaint)
                drawFloatingLabel(canvas, lx, ly - r - 14f * density, label, isSelected)
            }

            is RegularAction.Swipe -> {
                val pts = buildList {
                    add(PointF(act.fromX - ox, act.fromY - oy))
                    act.waypoints.forEach { add(PointF(it.x - ox, it.y - oy)) }
                    add(PointF(act.toX - ox, act.toY - oy))
                }
                path.reset()
                pts.forEachIndexed { i, pt ->
                    if (i == 0) path.moveTo(pt.x, pt.y) else path.lineTo(pt.x, pt.y)
                }
                linePaint.alpha = alphaInt
                canvas.drawPath(path, linePaint)

                if (isSelected) {
                    pathMeasure.setPath(path, false)
                    val totalLen = pathMeasure.length
                    if (totalLen > 1f) {
                        val pos = FloatArray(2)
                        pathMeasure.getPosTan(totalLen * travelerProgress, pos, null)
                        glowPaint.shader = RadialGradient(
                            pos[0],
                            pos[1],
                            18f * density,
                            Color.argb(140, 92, 200, 255),
                            Color.TRANSPARENT,
                            Shader.TileMode.CLAMP
                        )
                        canvas.drawCircle(pos[0], pos[1], 18f * density, glowPaint)
                        innerDotPaint.alpha = 255
                        canvas.drawCircle(pos[0], pos[1], 5f * density, innerDotPaint)
                    }
                }

                for (i in 1 until pts.lastIndex) {
                    markerFillPaint.color = haloColor
                    markerFillPaint.alpha = alphaInt
                    markerStrokePaint.alpha = alphaInt
                    canvas.drawCircle(pts[i].x, pts[i].y, 7f * density, markerFillPaint)
                    canvas.drawCircle(pts[i].x, pts[i].y, 7f * density, markerStrokePaint)
                }
                drawLabeledMarker(canvas, pts.first().x, pts.first().y, haloColor, "S", alphaInt)
                drawLabeledMarker(
                    canvas,
                    pts.last().x,
                    pts.last().y,
                    endHaloColor,
                    "E",
                    (alphaInt * 0.8f).roundToInt()
                )
                drawFloatingLabel(
                    canvas,
                    (pts.first().x + pts.last().x) / 2f,
                    minOf(pts.first().y, pts.last().y) - markerRadius - 14f * density,
                    label,
                    isSelected
                )
            }

            is RegularAction.Pause -> {
                if (isSelected) {
                    val cx = width / 2f
                    val cy = height * 0.42f
                    drawFloatingLabel(
                        canvas,
                        cx,
                        cy,
                        "$label • ${act.name} (${act.pauseDurationMs} ms)",
                        isSelected = true
                    )
                }
            }
        }
    }

    private fun drawLabeledMarker(
        canvas: Canvas,
        cx: Float,
        cy: Float,
        color: Int,
        text: String,
        alphaInt: Int
    ) {
        markerFillPaint.color = color
        markerFillPaint.alpha = alphaInt
        markerStrokePaint.alpha = alphaInt
        markerTextPaint.alpha = alphaInt
        canvas.drawCircle(cx, cy, markerRadius, markerFillPaint)
        canvas.drawCircle(cx, cy, markerRadius, markerStrokePaint)
        val textY = cy - (markerTextPaint.descent() + markerTextPaint.ascent()) / 2f
        canvas.drawText(text, cx, textY, markerTextPaint)
    }

    private fun drawFloatingLabel(
        canvas: Canvas,
        cx: Float,
        baselineCenterY: Float,
        text: String,
        isSelected: Boolean
    ) {
        if (text.isBlank()) return
        val w = markerTextPaint.measureText(text) + 20f * density
        val h = 24f * density
        val safeX = cx.coerceIn(
            w / 2f + 8f * density,
            (width - w / 2f - 8f * density).coerceAtLeast(w / 2f + 8f * density)
        )
        val safeY = baselineCenterY.coerceIn(
            h / 2f + 8f * density,
            (height - h / 2f - 8f * density).coerceAtLeast(h / 2f + 8f * density)
        )
        val l = safeX - w / 2f
        val t = safeY - h / 2f
        val r = safeX + w / 2f
        val b = safeY + h / 2f
        badgeBgPaint.alpha = if (isSelected) 245 else 200
        badgeBorderPaint.alpha = if (isSelected) 255 else 155
        markerTextPaint.alpha = if (isSelected) 255 else 210
        canvas.drawRoundRect(l, t, r, b, 12f * density, 12f * density, badgeBgPaint)
        canvas.drawRoundRect(l, t, r, b, 12f * density, 12f * density, badgeBorderPaint)
        val textY = safeY - (markerTextPaint.descent() + markerTextPaint.ascent()) / 2f
        canvas.drawText(text, safeX, textY, markerTextPaint)
    }

    private fun drawCornerBrackets(canvas: Canvas) {
        val pad = bracketThickness / 2f + 4f * density
        val w = width.toFloat()
        val h = height.toFloat()
        val len = bracketLength
        canvas.drawLine(pad, pad, pad + len, pad, bracketPaint)
        canvas.drawLine(pad, pad, pad, pad + len, bracketPaint)
        canvas.drawLine(w - pad - len, pad, w - pad, pad, bracketPaint)
        canvas.drawLine(w - pad, pad, w - pad, pad + len, bracketPaint)
        canvas.drawLine(pad, h - pad - len, pad, h - pad, bracketPaint)
        canvas.drawLine(pad, h - pad, pad + len, h - pad, bracketPaint)
        canvas.drawLine(w - pad - len, h - pad, w - pad, h - pad, bracketPaint)
        canvas.drawLine(w - pad, h - pad - len, w - pad, h - pad, bracketPaint)
    }

    private fun drawLiveTrail(canvas: Canvas) {
        if (liveTrail.isEmpty()) return
        if (liveTrail.size == 1) {
            canvas.drawCircle(liveTrail[0].x, liveTrail[0].y, 12f * density, trailPaint)
            return
        }
        path.reset()
        liveTrail.forEachIndexed { idx, pt ->
            if (idx == 0) path.moveTo(pt.x, pt.y) else path.lineTo(pt.x, pt.y)
        }
        canvas.drawPath(path, trailPaint)
    }
}
