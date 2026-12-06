package com.sanctum.tower.autoclick.overlay

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.os.Handler
import android.os.Looper
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.view.animation.DecelerateInterpolator
import com.sanctum.tower.R
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Faithful port of Smart-AutoClicker's AreaSelectorView & ImageSelectorView:
 * - PICK_AREA mode: transparent interior inside selection, dark scrim ONLY outside via EVEN_ODD Path,
 *   rounded #5CC8FF frame with 4 edge handles, center move, animated hint pulse, and fine-tune nudge.
 * - CAPTURE_ADJUST mode: freezes the captured screen Bitmap, supports pinch-zoom (0.8x..3.0x) and
 *   pan outside the selector handles, and accurately inverse-maps the selection rect back to exact
 *   bitmap pixels for template cropping.
 */
class AreaCapturePickerView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    enum class Mode {
        PICK_AREA,
        CAPTURE_ADJUST
    }

    private enum class DragHandle {
        NONE,
        MOVE,
        LEFT,
        TOP,
        RIGHT,
        BOTTOM
    }

    private val density = context.resources.displayMetrics.density
    private val handleTouchSlop = 24f * density
    private val minBoxSize = 24f * density
    private val cornerRadius = 8f * density
    private val haloColor = context.getColor(R.color.color_sanctum_halo)

    var mode: Mode = Mode.PICK_AREA
        set(value) {
            field = value
            invalidate()
        }

    private var captureBitmap: Bitmap? = null
    private val captureMatrix = Matrix()
    private val inverseCaptureMatrix = Matrix()
    private val bitmapPaint = Paint(Paint.FILTER_BITMAP_FLAG)

    private var currentScale = 1f
    private var minScale = 0.8f
    private var maxScale = 3.0f
    private var panLastX = 0f
    private var panLastY = 0f
    private var isPanningCapture = false

    private val screenLoc = IntArray(2)
    private val selectionRect = RectF()
    private var pendingScreenInit: RectF? = null

    private var dragHandle = DragHandle.NONE
    private var lastTouchX = 0f
    private var lastTouchY = 0f

    private val mainHandler = Handler(Looper.getMainLooper())
    private var hintOffsetPx = 0f
    private var hintAnimator: ValueAnimator? = null

    private val scrimPath = Path().apply { fillType = Path.FillType.EVEN_ODD }
    private val scrimPaint = Paint().apply {
        color = 0x88080E1A.toInt()
        style = Paint.Style.FILL
    }
    private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = haloColor
        style = Paint.Style.STROKE
        strokeWidth = 2.5f * density
    }
    private val handlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        style = Paint.Style.FILL
    }
    private val handleStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = haloColor
        style = Paint.Style.STROKE
        strokeWidth = 1.5f * density
    }
    private val hintPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = haloColor
        style = Paint.Style.STROKE
        strokeWidth = 2f * density
        alpha = 180
    }

    var onSelectionChanged: ((left: Int, top: Int, right: Int, bottom: Int) -> Unit)? = null

    private val scaleDetector = ScaleGestureDetector(
        context,
        object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScale(detector: ScaleGestureDetector): Boolean {
                if (mode != Mode.CAPTURE_ADJUST || captureBitmap == null) return false
                val targetScale = (currentScale * detector.scaleFactor).coerceIn(minScale, maxScale)
                val factor = targetScale / currentScale
                currentScale = targetScale
                captureMatrix.postScale(factor, factor, detector.focusX, detector.focusY)
                invalidate()
                return true
            }
        }
    )

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        playHintPulse()
    }

    override fun onDetachedFromWindow() {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            mainHandler.post {
                hintAnimator?.cancel()
                hintAnimator = null
            }
        } else {
            hintAnimator?.cancel()
            hintAnimator = null
        }
        super.onDetachedFromWindow()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (w <= 0 || h <= 0) return

        if (captureBitmap != null) {
            resetCaptureTransform()
        }

        val pending = pendingScreenInit
        if (pending != null && mode == Mode.PICK_AREA) {
            getLocationOnScreen(screenLoc)
            selectionRect.set(
                (pending.left - screenLoc[0]).coerceIn(0f, w.toFloat() - minBoxSize),
                (pending.top - screenLoc[1]).coerceIn(0f, h.toFloat() - minBoxSize),
                (pending.right - screenLoc[0]).coerceIn(minBoxSize, w.toFloat()),
                (pending.bottom - screenLoc[1]).coerceIn(minBoxSize, h.toFloat())
            )
            pendingScreenInit = null
            notifySelectionChanged()
        } else if (selectionRect.isEmpty) {
            resetSelectionToCenter()
        }
    }

    fun setInitialScreenArea(left: Int, top: Int, right: Int, bottom: Int) {
        if (right <= left || bottom <= top) return
        val rect = RectF(left.toFloat(), top.toFloat(), right.toFloat(), bottom.toFloat())
        if (width > 0 && height > 0) {
            getLocationOnScreen(screenLoc)
            selectionRect.set(
                (rect.left - screenLoc[0]).coerceIn(0f, width.toFloat() - minBoxSize),
                (rect.top - screenLoc[1]).coerceIn(0f, height.toFloat() - minBoxSize),
                (rect.right - screenLoc[0]).coerceIn(minBoxSize, width.toFloat()),
                (rect.bottom - screenLoc[1]).coerceIn(minBoxSize, height.toFloat())
            )
            notifySelectionChanged()
            invalidate()
        } else {
            pendingScreenInit = rect
        }
    }

    fun setCaptureBitmap(bitmap: Bitmap?) {
        captureBitmap = bitmap
        mode = if (bitmap != null) Mode.CAPTURE_ADJUST else Mode.PICK_AREA
        if (width > 0 && height > 0) {
            resetCaptureTransform()
            resetSelectionToCenter()
        }
        playHintPulse()
        invalidate()
    }

    fun nudgeBox(dx: Int, dy: Int) {
        if (selectionRect.isEmpty) return
        val w = width.toFloat().coerceAtLeast(1f)
        val h = height.toFloat().coerceAtLeast(1f)
        val boxW = selectionRect.width()
        val boxH = selectionRect.height()
        val newLeft = (selectionRect.left + dx).coerceIn(0f, (w - boxW).coerceAtLeast(0f))
        val newTop = (selectionRect.top + dy).coerceIn(0f, (h - boxH).coerceAtLeast(0f))
        selectionRect.set(newLeft, newTop, newLeft + boxW, newTop + boxH)
        notifySelectionChanged()
        invalidate()
    }

    fun getScreenArea(): Rect {
        getLocationOnScreen(screenLoc)
        val l = (selectionRect.left + screenLoc[0]).roundToInt().coerceAtLeast(0)
        val t = (selectionRect.top + screenLoc[1]).roundToInt().coerceAtLeast(0)
        val r = (selectionRect.right + screenLoc[0]).roundToInt().coerceAtLeast(l + 1)
        val b = (selectionRect.bottom + screenLoc[1]).roundToInt().coerceAtLeast(t + 1)
        return Rect(l, t, r, b)
    }

    fun getCroppedBitmapRect(): Rect? {
        val bmp = captureBitmap ?: return getScreenArea()
        if (!captureMatrix.invert(inverseCaptureMatrix)) return null
        val mapped = RectF()
        inverseCaptureMatrix.mapRect(mapped, selectionRect)
        val safeL = mapped.left.roundToInt().coerceIn(0, (bmp.width - 2).coerceAtLeast(0))
        val safeT = mapped.top.roundToInt().coerceIn(0, (bmp.height - 2).coerceAtLeast(0))
        val safeR = mapped.right.roundToInt().coerceIn(safeL + 2, bmp.width)
        val safeB = mapped.bottom.roundToInt().coerceIn(safeT + 2, bmp.height)
        return Rect(safeL, safeT, safeR, safeB)
    }

    private fun resetSelectionToCenter() {
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return
        val boxW = (min(w, h) * 0.42f).coerceAtLeast(minBoxSize * 2f)
        val boxH = (min(w, h) * 0.34f).coerceAtLeast(minBoxSize * 2f)
        selectionRect.set(
            (w - boxW) / 2f,
            (h - boxH) / 2f,
            (w + boxW) / 2f,
            (h + boxH) / 2f
        )
        notifySelectionChanged()
    }

    private fun resetCaptureTransform() {
        val bmp = captureBitmap ?: return
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f || bmp.width <= 0 || bmp.height <= 0) return

        val fitScale = min(w / bmp.width.toFloat(), h / bmp.height.toFloat())
        currentScale = fitScale
        minScale = fitScale * 0.8f
        maxScale = (fitScale * 4f).coerceAtLeast(3.0f)

        val dx = (w - bmp.width * fitScale) / 2f
        val dy = (h - bmp.height * fitScale) / 2f
        captureMatrix.reset()
        captureMatrix.postScale(fitScale, fitScale)
        captureMatrix.postTranslate(dx, dy)
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (mode == Mode.CAPTURE_ADJUST && captureBitmap != null) {
            scaleDetector.onTouchEvent(event)
            if (event.pointerCount > 1 || scaleDetector.isInProgress) {
                dragHandle = DragHandle.NONE
                isPanningCapture = false
                return true
            }
        }

        val w = width.toFloat().coerceAtLeast(1f)
        val h = height.toFloat().coerceAtLeast(1f)

        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                dragHandle = hitTestHandle(event.x, event.y)
                lastTouchX = event.x
                lastTouchY = event.y
                if (dragHandle == DragHandle.NONE && mode == Mode.CAPTURE_ADJUST && captureBitmap != null) {
                    isPanningCapture = true
                    panLastX = event.x
                    panLastY = event.y
                } else {
                    isPanningCapture = false
                }
                return dragHandle != DragHandle.NONE || isPanningCapture
            }
            MotionEvent.ACTION_MOVE -> {
                if (isPanningCapture) {
                    val pdx = event.x - panLastX
                    val pdy = event.y - panLastY
                    captureMatrix.postTranslate(pdx, pdy)
                    panLastX = event.x
                    panLastY = event.y
                    notifySelectionChanged()
                    invalidate()
                    return true
                }

                if (dragHandle != DragHandle.NONE) {
                    val dx = event.x - lastTouchX
                    val dy = event.y - lastTouchY
                    lastTouchX = event.x
                    lastTouchY = event.y

                    when (dragHandle) {
                        DragHandle.MOVE -> {
                            val clampedDx = dx.coerceIn(-selectionRect.left, w - selectionRect.right)
                            val clampedDy = dy.coerceIn(-selectionRect.top, h - selectionRect.bottom)
                            selectionRect.offset(clampedDx, clampedDy)
                        }
                        DragHandle.LEFT -> {
                            selectionRect.left = (selectionRect.left + dx)
                                .coerceIn(0f, selectionRect.right - minBoxSize)
                        }
                        DragHandle.TOP -> {
                            selectionRect.top = (selectionRect.top + dy)
                                .coerceIn(0f, selectionRect.bottom - minBoxSize)
                        }
                        DragHandle.RIGHT -> {
                            selectionRect.right = (selectionRect.right + dx)
                                .coerceIn(selectionRect.left + minBoxSize, w)
                        }
                        DragHandle.BOTTOM -> {
                            selectionRect.bottom = (selectionRect.bottom + dy)
                                .coerceIn(selectionRect.top + minBoxSize, h)
                        }
                        DragHandle.NONE -> Unit
                    }
                    notifySelectionChanged()
                    invalidate()
                    return true
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                dragHandle = DragHandle.NONE
                isPanningCapture = false
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()

        if (mode == Mode.CAPTURE_ADJUST) {
            canvas.drawColor(0xFF0A1120.toInt())
            captureBitmap?.let { bmp ->
                if (!bmp.isRecycled) {
                    canvas.drawBitmap(bmp, captureMatrix, bitmapPaint)
                }
            }
        }

        if (selectionRect.isEmpty) return

        scrimPath.reset()
        scrimPath.addRect(0f, 0f, w, h, Path.Direction.CW)
        scrimPath.addRoundRect(selectionRect, cornerRadius, cornerRadius, Path.Direction.CCW)
        canvas.drawPath(scrimPath, scrimPaint)

        canvas.drawRoundRect(selectionRect, cornerRadius, cornerRadius, borderPaint)

        // Draw 4 edge handles (Smart-AutoClicker style)
        val handleLen = (26f * density).coerceAtMost(selectionRect.width() * 0.45f)
        val handleThickness = 6f * density
        val handleVLen = (26f * density).coerceAtMost(selectionRect.height() * 0.45f)

        val cx = selectionRect.centerX()
        val cy = selectionRect.centerY()
        drawPillHandle(canvas, cx - handleLen / 2f, selectionRect.top - handleThickness / 2f, cx + handleLen / 2f, selectionRect.top + handleThickness / 2f)
        drawPillHandle(canvas, cx - handleLen / 2f, selectionRect.bottom - handleThickness / 2f, cx + handleLen / 2f, selectionRect.bottom + handleThickness / 2f)
        drawPillHandle(canvas, selectionRect.left - handleThickness / 2f, cy - handleVLen / 2f, selectionRect.left + handleThickness / 2f, cy + handleVLen / 2f)
        drawPillHandle(canvas, selectionRect.right - handleThickness / 2f, cy - handleVLen / 2f, selectionRect.right + handleThickness / 2f, cy + handleVLen / 2f)

        // Subtle animated corner hint ticks
        if (hintOffsetPx > 0.5f) {
            val arm = 10f * density
            val o = hintOffsetPx
            canvas.drawLine(selectionRect.left - o, selectionRect.top - o, selectionRect.left - o + arm, selectionRect.top - o, hintPaint)
            canvas.drawLine(selectionRect.left - o, selectionRect.top - o, selectionRect.left - o, selectionRect.top - o + arm, hintPaint)
            canvas.drawLine(selectionRect.right + o, selectionRect.bottom + o, selectionRect.right + o - arm, selectionRect.bottom + o, hintPaint)
            canvas.drawLine(selectionRect.right + o, selectionRect.bottom + o, selectionRect.right + o, selectionRect.bottom + o - arm, hintPaint)
        }
    }

    private fun drawPillHandle(canvas: Canvas, l: Float, t: Float, r: Float, b: Float) {
        val rad = 3f * density
        canvas.drawRoundRect(l, t, r, b, rad, rad, handlePaint)
        canvas.drawRoundRect(l, t, r, b, rad, rad, handleStrokePaint)
    }

    private fun hitTestHandle(x: Float, y: Float): DragHandle {
        val l = selectionRect.left
        val t = selectionRect.top
        val r = selectionRect.right
        val b = selectionRect.bottom
        val slop = handleTouchSlop

        val inVertBand = y in (t - slop)..(b + slop)
        val inHorizBand = x in (l - slop)..(r + slop)

        if (inVertBand && abs(x - l) <= slop) return DragHandle.LEFT
        if (inVertBand && abs(x - r) <= slop) return DragHandle.RIGHT
        if (inHorizBand && abs(y - t) <= slop) return DragHandle.TOP
        if (inHorizBand && abs(y - b) <= slop) return DragHandle.BOTTOM
        if (selectionRect.contains(x, y)) return DragHandle.MOVE
        return DragHandle.NONE
    }

    private fun notifySelectionChanged() {
        if (mode == Mode.CAPTURE_ADJUST) {
            val rect = getCroppedBitmapRect() ?: return
            onSelectionChanged?.invoke(rect.left, rect.top, rect.right, rect.bottom)
        } else {
            val rect = getScreenArea()
            onSelectionChanged?.invoke(rect.left, rect.top, rect.right, rect.bottom)
        }
    }

    private fun playHintPulse() {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            mainHandler.post { playHintPulse() }
            return
        }
        hintAnimator?.cancel()
        hintAnimator = ValueAnimator.ofFloat(10f * density, 2f * density, 10f * density, 0f).apply {
            duration = 900L
            interpolator = DecelerateInterpolator()
            addUpdateListener { anim ->
                hintOffsetPx = anim.animatedValue as Float
                invalidate()
            }
            start()
        }
    }
}
