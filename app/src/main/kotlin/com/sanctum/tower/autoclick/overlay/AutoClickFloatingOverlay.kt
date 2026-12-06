package com.sanctum.tower.autoclick.overlay

import android.annotation.SuppressLint
import android.content.Context
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.graphics.Rect
import android.os.Handler
import android.os.Looper
import android.view.ContextThemeWrapper
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.WindowInsets
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ImageButton
import com.google.android.material.textview.MaterialTextView
import com.sanctum.tower.R
import com.sanctum.tower.autoclick.AutoClickLog
import com.sanctum.tower.autoclick.detection.ImageConditionTryResult
import com.sanctum.tower.autoclick.model.AutoClickRuntimeStatus
import com.sanctum.tower.autoclick.model.AutoClickScenario
import com.sanctum.tower.autoclick.model.GestureMotionPoint
import com.sanctum.tower.autoclick.model.RegularAction
import com.sanctum.tower.autoclick.model.ScenarioMode
import com.sanctum.tower.autoclick.model.SmartCondition
import com.sanctum.tower.autoclick.permissions.AutoClickPermissions
import com.sanctum.tower.autoclick.service.TemplateCropResult
import com.sanctum.tower.utils.HTarget
import kotlin.math.roundToInt

class AutoClickFloatingOverlay(
    private val context: Context,
    private val onPlayPauseClick: () -> Unit,
    private val onStopClick: () -> Unit,
    private val onRegularScenarioUpdated: (AutoClickScenario.RegularScenario) -> Unit = {},
    private val onTryRegularAction: (RegularAction, Boolean, () -> Unit) -> Unit = { _, _, done -> done() },
    private val onSmartScenarioUpdated: (AutoClickScenario.SmartScenario) -> Unit = {},
    private val onRequestCaptureTemplate: (
        onCaptured: (TemplateCropResult) -> Unit,
        onCancelled: () -> Unit
    ) -> Unit = { _, onCancel -> onCancel() },
    private val onTryImageCondition: (
        cond: SmartCondition.ImageCondition,
        detectionQualityPx: Int,
        onResult: (ImageConditionTryResult) -> Unit
    ) -> Unit = { cond, _, onResult ->
        onResult(
            ImageConditionTryResult(
                matched = false,
                bestConfidencePercent = 0,
                thresholdPercent = cond.thresholdPercent
            )
        )
    }
) {

    private val windowManager = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val themedContext by lazy { ContextThemeWrapper(context, R.style.Theme_SanctumTower) }
    private val mainHandler = Handler(Looper.getMainLooper())
    private val prefs by lazy { context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE) }

    // Neural-mode bubble + hologram Sequence panel controller
    private val neuralController by lazy {
        NeuralOverlayController(
            appContext = context.applicationContext,
            themedContext = themedContext,
            windowManager = windowManager,
            mainHandler = mainHandler,
            overlayWindowTypeProvider = { overlayWindowType() },
            onPlayPauseClick = onPlayPauseClick,
            onStopAndExitClick = onStopClick,
            onScenarioUpdated = { updated ->
                activeScenario = updated
                onSmartScenarioUpdated(updated)
            },
            onRequestCaptureTemplate = onRequestCaptureTemplate,
            onTryImageCondition = onTryImageCondition,
            onShowMatchHighlight = { rect, badgeLabel, onDismissed ->
                showMatchHighlight(
                    matchedRect = rect,
                    badgeText = badgeLabel,
                    onDismissed = onDismissed
                )
            },
            onRequestPickArea = { initRect, onPicked, onCancelled ->
                showAreaPicker(
                    initialRect = initRect,
                    onPicked = onPicked,
                    onCancelled = onCancelled
                )
            },
            onRequestPickPoint = { initX, initY, onPicked, onCancelled ->
                showPointPicker(
                    initialX = initX,
                    initialY = initY,
                    zoomBitmap = null,
                    onPicked = onPicked,
                    onCancelled = onCancelled
                )
            },
            onRequestPickSwipe = { act, onPicked, onCancelled ->
                showSwipePicker(
                    initialFromX = act?.fromX,
                    initialFromY = act?.fromY,
                    initialToX = act?.toX,
                    initialToY = act?.toY,
                    initialDurationMs = act?.swipeDurationMs ?: 350L,
                    initialWaypoints = act?.waypoints.orEmpty(),
                    onPicked = onPicked,
                    onCancelled = onCancelled
                )
            }
        )
    }

    // Simple-mode 5-button Klick'r toolbar controller
    private val simpleController by lazy {
        SimpleOverlayController(
            appContext = context.applicationContext,
            themedContext = themedContext,
            windowManager = windowManager,
            mainHandler = mainHandler,
            overlayWindowTypeProvider = { overlayWindowType() },
            onPlayPauseClick = onPlayPauseClick,
            onStopClick = onStopClick,
            onScenarioUpdated = { updated ->
                activeScenario = updated
                onRegularScenarioUpdated(updated)
            },
            onTryAction = onTryRegularAction,
            onRequestPickPoint = { initX, initY, onPicked, onCancelled ->
                showPointPicker(
                    initialX = initX,
                    initialY = initY,
                    zoomBitmap = null,
                    onPicked = onPicked,
                    onCancelled = onCancelled
                )
            },
            onRequestPickSwipe = { step, onPicked, onCancelled ->
                showSwipePicker(
                    initialFromX = step?.fromX,
                    initialFromY = step?.fromY,
                    initialToX = step?.toX,
                    initialToY = step?.toY,
                    initialDurationMs = step?.swipeDurationMs ?: 350L,
                    initialWaypoints = step?.waypoints.orEmpty(),
                    onPicked = onPicked,
                    onCancelled = onCancelled
                )
            }
        )
    }

    private var activeScenario: AutoClickScenario? = null

    // Two-window OverlayMenu architecture (Smart-AutoClicker pattern) for pickers:
    // Window 1 (added first): full-screen canvas/instructions/zoom/fine-tune HUD
    // Window 2 (added second): draggable floating control pill
    private var screenOverlayView: View? = null
    private var screenOverlayParams: WindowManager.LayoutParams? = null
    private var menuOverlayView: View? = null
    private var menuOverlayParams: WindowManager.LayoutParams? = null

    private var ownedSnapshotBitmap: Bitmap? = null
    private var hideInstructionRunnable: Runnable? = null

    private var highlightView: MatchHighlightOverlayView? = null
    private var highlightDismissRunnable: Runnable? = null

    private fun overlayWindowType(): Int = if (HTarget.O) {
        WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
    } else {
        @Suppress("DEPRECATION")
        WindowManager.LayoutParams.TYPE_PHONE
    }

    fun showControls(scenario: AutoClickScenario, status: AutoClickRuntimeStatus): Boolean {
        val previousMode = activeScenario?.mode
        activeScenario = scenario
        if (previousMode != null && previousMode != scenario.mode) {
            neuralController.hideAll()
            simpleController.hideAll()
        }

        val attachCheck = AutoClickPermissions.checkOverlayAttachable(context)
        AutoClickLog.d(
            "showControls precheck mode=${scenario.mode} id=${scenario.id} " +
                "canDrawOverlays=${attachCheck.canDrawOverlays} appOps=${attachCheck.appOpsMode} " +
                "vivoFloat=${attachCheck.vivoFloatState} attachable=${attachCheck.attachable}"
        )
        if (!attachCheck.attachable) {
            AutoClickLog.e("showControls aborted: overlay permission / OEM gate denied")
            return false
        }

        return when (scenario) {
            is AutoClickScenario.RegularScenario -> {
                neuralController.hideAll()
                simpleController.show(scenario, status)
            }
            is AutoClickScenario.SmartScenario -> {
                simpleController.hideAll()
                neuralController.show(scenario, status)
            }
        }
    }

    fun updateScenario(scenario: AutoClickScenario) {
        activeScenario = scenario
        when (scenario) {
            is AutoClickScenario.RegularScenario -> simpleController.updateScenario(scenario)
            is AutoClickScenario.SmartScenario -> neuralController.updateScenario(scenario)
        }
    }

    fun updateStatus(status: AutoClickRuntimeStatus) {
        if (activeScenario?.mode == ScenarioMode.REGULAR ||
            status.scenarioMode == ScenarioMode.REGULAR
        ) {
            simpleController.updateStatus(status, null)
            return
        }
        neuralController.updateStatus(status, activeScenario as? AutoClickScenario.SmartScenario)
    }

    fun hideControls() {
        hideMatchHighlight()
        neuralController.hideAll()
        simpleController.hideAll()
        activeScenario = null
    }

    @SuppressLint("ClickableViewAccessibility")
    fun showMatchHighlight(
        matchedRect: Rect,
        badgeText: String,
        autoDismissMs: Long = 2_400L,
        onDismissed: () -> Unit = {}
    ) {
        hideMatchHighlight()
        if (!AutoClickPermissions.checkOverlayAttachable(context).attachable) {
            onDismissed()
            return
        }
        val view = MatchHighlightOverlayView(themedContext, matchedRect, badgeText)
        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            overlayWindowType(),
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            if (HTarget.P) {
                layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }

        var finished = false
        val finish: () -> Unit = {
            if (!finished) {
                finished = true
                hideMatchHighlight()
                onDismissed()
            }
        }

        view.setOnTouchListener { _, ev ->
            if (ev.actionMasked == MotionEvent.ACTION_UP || ev.actionMasked == MotionEvent.ACTION_DOWN) {
                finish()
            }
            true
        }

        val added = runCatching { windowManager.addView(view, lp) }
            .onFailure { t ->
                AutoClickLog.e("showMatchHighlight addView FAILED: ${t.message}", t)
            }
            .isSuccess
        if (!added) {
            onDismissed()
            return
        }
        highlightView = view
        val runnable = Runnable { finish() }
        highlightDismissRunnable = runnable
        mainHandler.postDelayed(runnable, autoDismissMs.coerceAtLeast(800L))
    }

    fun hideMatchHighlight() {
        highlightDismissRunnable?.let { mainHandler.removeCallbacks(it) }
        highlightDismissRunnable = null
        highlightView?.let { v -> runCatching { windowManager.removeView(v) } }
        highlightView = null
    }

    fun setControlsTemporarilyVisible(visible: Boolean) {
        if (activeScenario?.mode == ScenarioMode.REGULAR) {
            simpleController.setTemporarilyVisible(visible)
        } else {
            neuralController.setTemporarilyVisible(visible)
        }
    }

    fun showPointPicker(
        initialX: Int?,
        initialY: Int?,
        zoomBitmap: Bitmap? = null,
        onPicked: (Int, Int) -> Unit,
        onCancelled: () -> Unit
    ) {
        val screenView = createPickerWindows() ?: run {
            zoomBitmap?.recycle()
            onCancelled()
            return
        }
        ownedSnapshotBitmap = zoomBitmap

        val menuView = menuOverlayView ?: return
        val canvasHost = screenView.findViewById<FrameLayout>(R.id.picker_canvas_host)
        val btnConfirm = menuView.findViewById<ImageButton>(R.id.btn_picker_confirm)
        val btnFineTune = menuView.findViewById<ImageButton>(R.id.btn_picker_fine_tune)
        val btnHide = menuView.findViewById<ImageButton>(R.id.btn_picker_hide)
        val btnCancel = menuView.findViewById<ImageButton>(R.id.btn_picker_cancel)

        val cardZoomTop = screenView.findViewById<View>(R.id.card_zoom_top)
        val cardZoomBottom = screenView.findViewById<View>(R.id.card_zoom_bottom)
        val zoomTop = screenView.findViewById<ZoomedImageView>(R.id.zoomed_view_top)
        val zoomBottom = screenView.findViewById<ZoomedImageView>(R.id.zoomed_view_bottom)
        val zoomCoordsTop = screenView.findViewById<MaterialTextView>(R.id.tv_zoom_coords_top)
        val zoomCoordsBottom = screenView.findViewById<MaterialTextView>(R.id.tv_zoom_coords_bottom)

        if (zoomBitmap != null) {
            zoomTop.setImageBitmap(zoomBitmap)
            zoomBottom.setImageBitmap(zoomBitmap)
        }

        val picker = ClickPickerView(themedContext).apply {
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        }
        canvasHost.addView(picker)

        var fineTuneEnabled = false
        var nudgeStepPx = 1
        val fineTuneHelper = setupFineTuneBar(
            screenView = screenView,
            onStepToggle = { nextStep -> nudgeStepPx = nextStep },
            onNudge = { dx, dy -> picker.nudgeBy(dx * nudgeStepPx, dy * nudgeStepPx) }
        )

        btnFineTune.visibility = View.VISIBLE
        btnFineTune.setOnClickListener {
            fineTuneEnabled = !fineTuneEnabled
            updateFineTuneButtonTint(btnFineTune, fineTuneEnabled)
            val pt = picker.getScreenPosition()
            fineTuneHelper.setVisible(fineTuneEnabled)
            if (fineTuneEnabled) {
                fineTuneHelper.update(
                    label = pt?.let { "${it.first}, ${it.second}" }
                        ?: context.getString(R.string.autoclick_picker_coords_empty),
                    pointerScreenY = pt?.second,
                    screenHeight = screenView.height.coerceAtLeast(1)
                )
            }
        }

        val syncZoomFromPixel: (Float, Float) -> Unit = { bx, by ->
            val sx = bx.roundToInt().coerceAtLeast(0)
            val sy = by.roundToInt().coerceAtLeast(0)
            picker.setScreenPosition(sx, sy)
        }
        zoomTop.onPixelSelected = syncZoomFromPixel
        zoomBottom.onPixelSelected = syncZoomFromPixel

        picker.onPositionChanged = { sx, sy, _ ->
            val hasPos = sx != null && sy != null
            setConfirmEnabled(btnConfirm, hasPos)
            val coordText = if (sx != null && sy != null) {
                "$sx, $sy"
            } else {
                context.getString(R.string.autoclick_picker_coords_empty)
            }

            if (fineTuneEnabled) {
                fineTuneHelper.update(
                    label = coordText,
                    pointerScreenY = sy,
                    screenHeight = screenView.height.coerceAtLeast(1)
                )
            }

            if (zoomBitmap != null && sx != null && sy != null) {
                val screenH = screenView.height.coerceAtLeast(1)
                val showAtTop = sy > (screenH / 2)
                cardZoomTop.visibility = if (showAtTop) View.VISIBLE else View.GONE
                cardZoomBottom.visibility = if (showAtTop) View.GONE else View.VISIBLE
                zoomCoordsTop.text = coordText
                zoomCoordsBottom.text = coordText
                zoomTop.setZoomPosition(sx.toFloat(), sy.toFloat())
                zoomBottom.setZoomPosition(sx.toFloat(), sy.toFloat())
            } else {
                cardZoomTop.visibility = View.GONE
                cardZoomBottom.visibility = View.GONE
            }
        }

        val hasInitial = initialX != null && initialY != null && initialX >= 0 && initialY >= 0
        setConfirmEnabled(btnConfirm, hasInitial)
        if (hasInitial) {
            picker.post { picker.setScreenPosition(initialX, initialY) }
        }

        showAutoHidingInstruction(
            screenView,
            if (zoomBitmap != null) {
                R.string.autoclick_overlay_pick_point_zoom_hint
            } else {
                R.string.autoclick_overlay_pick_point_hint
            }
        )

        setupHideOverlayToggle(btnHide, screenView)
        btnConfirm.setOnClickListener {
            val pt = picker.getScreenPosition() ?: return@setOnClickListener
            AutoClickLog.d("showPointPicker confirmed x=${pt.first} y=${pt.second}")
            hidePicker()
            onPicked(pt.first, pt.second)
        }
        btnCancel.setOnClickListener {
            hidePicker()
            onCancelled()
        }
    }

    fun showSwipePicker(
        initialFromX: Int?,
        initialFromY: Int?,
        initialToX: Int?,
        initialToY: Int?,
        initialDurationMs: Long = 350L,
        initialWaypoints: List<GestureMotionPoint> = emptyList(),
        onPicked: (SwipeGesturePickerView.SwipePickResult) -> Unit,
        onCancelled: () -> Unit
    ) {
        val screenView = createPickerWindows() ?: run {
            onCancelled()
            return
        }
        val menuView = menuOverlayView ?: return
        val canvasHost = screenView.findViewById<FrameLayout>(R.id.picker_canvas_host)
        val btnConfirm = menuView.findViewById<ImageButton>(R.id.btn_picker_confirm)
        val btnRecord = menuView.findViewById<ImageButton>(R.id.btn_picker_record)
        val btnFineTune = menuView.findViewById<ImageButton>(R.id.btn_picker_fine_tune)
        val btnHide = menuView.findViewById<ImageButton>(R.id.btn_picker_hide)
        val btnCancel = menuView.findViewById<ImageButton>(R.id.btn_picker_cancel)

        val picker = SwipeGesturePickerView(themedContext).apply {
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        }
        canvasHost.addView(picker)

        var fineTuneEnabled = false
        var nudgeStepPx = 1
        val fineTuneHelper = setupFineTuneBar(
            screenView = screenView,
            onStepToggle = { nextStep -> nudgeStepPx = nextStep },
            onNudge = { dx, dy -> picker.nudgeActivePoint(dx * nudgeStepPx, dy * nudgeStepPx) }
        )

        btnRecord.visibility = View.VISIBLE
        btnFineTune.visibility = View.VISIBLE
        setConfirmEnabled(btnConfirm, true)

        btnFineTune.setOnClickListener {
            if (picker.isRecordingMode) return@setOnClickListener
            fineTuneEnabled = !fineTuneEnabled
            updateFineTuneButtonTint(btnFineTune, fineTuneEnabled)
            fineTuneHelper.setVisible(fineTuneEnabled)
            if (fineTuneEnabled) {
                val res = picker.getSwipeResult()
                fineTuneHelper.update(
                    label = "S: ${res.fromX}, ${res.fromY}",
                    pointerScreenY = res.fromY,
                    screenHeight = screenView.height.coerceAtLeast(1)
                )
            }
        }

        btnRecord.setOnClickListener {
            val nextRecord = !picker.isRecordingMode
            picker.setRecordingMode(nextRecord)
        }

        picker.onRecordingStateChanged = { recording ->
            setConfirmEnabled(btnConfirm, !recording)
            btnFineTune.isEnabled = !recording
            btnFineTune.alpha = if (recording) 0.38f else 1f
            btnRecord.alpha = if (recording) 1f else 0.9f
            if (recording) {
                fineTuneHelper.setVisible(false)
                showAutoHidingInstruction(screenView, R.string.autoclick_overlay_record_swipe_hint)
            } else {
                if (fineTuneEnabled) fineTuneHelper.setVisible(true)
                showAutoHidingInstruction(screenView, R.string.autoclick_overlay_pick_swipe_hint)
            }
        }

        picker.onGestureChanged = { label, _, sy ->
            if (fineTuneEnabled && !picker.isRecordingMode) {
                fineTuneHelper.update(
                    label = label,
                    pointerScreenY = sy,
                    screenHeight = screenView.height.coerceAtLeast(1)
                )
            }
        }

        picker.setInitialSwipe(
            fromX = initialFromX,
            fromY = initialFromY,
            toX = initialToX,
            toY = initialToY,
            durationMs = initialDurationMs,
            waypoints = initialWaypoints
        )

        showAutoHidingInstruction(screenView, R.string.autoclick_overlay_pick_swipe_hint)
        setupHideOverlayToggle(btnHide, screenView)

        btnConfirm.setOnClickListener {
            if (picker.isRecordingMode) return@setOnClickListener
            val result = picker.getSwipeResult()
            AutoClickLog.d(
                "showSwipePicker confirmed (${result.fromX},${result.fromY})->(${result.toX},${result.toY}) dur=${result.swipeDurationMs}"
            )
            hidePicker()
            onPicked(result)
        }
        btnCancel.setOnClickListener {
            if (picker.isRecordingMode) {
                picker.setRecordingMode(false)
            } else {
                hidePicker()
                onCancelled()
            }
        }
    }

    fun showAreaPicker(
        initialRect: IntArray? = null,
        onPicked: (Int, Int, Int, Int) -> Unit,
        onCancelled: () -> Unit
    ) {
        val screenView = createPickerWindows() ?: run {
            onCancelled()
            return
        }
        val menuView = menuOverlayView ?: return
        val canvasHost = screenView.findViewById<FrameLayout>(R.id.picker_canvas_host)
        val btnConfirm = menuView.findViewById<ImageButton>(R.id.btn_picker_confirm)
        val btnFineTune = menuView.findViewById<ImageButton>(R.id.btn_picker_fine_tune)
        val btnHide = menuView.findViewById<ImageButton>(R.id.btn_picker_hide)
        val btnCancel = menuView.findViewById<ImageButton>(R.id.btn_picker_cancel)

        val picker = AreaCapturePickerView(themedContext).apply {
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
            mode = AreaCapturePickerView.Mode.PICK_AREA
        }
        canvasHost.addView(picker)

        var fineTuneEnabled = false
        var nudgeStepPx = 1
        val fineTuneHelper = setupFineTuneBar(
            screenView = screenView,
            onStepToggle = { nextStep -> nudgeStepPx = nextStep },
            onNudge = { dx, dy -> picker.nudgeBox(dx * nudgeStepPx, dy * nudgeStepPx) }
        )

        btnFineTune.visibility = View.VISIBLE
        btnFineTune.setOnClickListener {
            fineTuneEnabled = !fineTuneEnabled
            updateFineTuneButtonTint(btnFineTune, fineTuneEnabled)
            fineTuneHelper.setVisible(fineTuneEnabled)
            if (fineTuneEnabled) {
                val r = picker.getScreenArea()
                fineTuneHelper.update(
                    label = "${r.width()}x${r.height()}",
                    pointerScreenY = r.centerY(),
                    screenHeight = screenView.height.coerceAtLeast(1)
                )
            }
        }

        picker.onSelectionChanged = { l, t, r, b ->
            if (fineTuneEnabled) {
                fineTuneHelper.update(
                    label = "${r - l}x${b - t}",
                    pointerScreenY = (t + b) / 2,
                    screenHeight = screenView.height.coerceAtLeast(1)
                )
            }
        }

        if (initialRect != null && initialRect.size == 4 && initialRect[2] > initialRect[0]) {
            picker.setInitialScreenArea(initialRect[0], initialRect[1], initialRect[2], initialRect[3])
        }

        setConfirmEnabled(btnConfirm, true)
        showAutoHidingInstruction(screenView, R.string.autoclick_overlay_pick_area_hint)
        setupHideOverlayToggle(btnHide, screenView)

        btnConfirm.setOnClickListener {
            val rect = picker.getScreenArea()
            hidePicker()
            onPicked(rect.left, rect.top, rect.right, rect.bottom)
        }
        btnCancel.setOnClickListener {
            hidePicker()
            onCancelled()
        }
    }

    /**
     * Two-phase CaptureMenu flow matching Smart-AutoClicker:
     * 1) SELECTION phase: screen overlay hidden so user navigates target app; floating menu shows Capture + Cancel + Move.
     * 2) ADJUST phase: freezes screenshot inside AreaCapturePickerView (CAPTURE_ADJUST), user pans/zooms & resizes box, then Confirms crop.
     */
    fun showCapturePicker(
        onRequestCapture: (onCapturedBitmap: (Bitmap?) -> Unit) -> Unit,
        onTemplateCropped: (bitmap: Bitmap, cropRect: Rect) -> Unit,
        onCancelled: () -> Unit
    ) {
        val screenView = createPickerWindows() ?: run {
            onCancelled()
            return
        }
        val menuView = menuOverlayView ?: return
        val canvasHost = screenView.findViewById<FrameLayout>(R.id.picker_canvas_host)
        val btnConfirm = menuView.findViewById<ImageButton>(R.id.btn_picker_confirm)
        val btnFineTune = menuView.findViewById<ImageButton>(R.id.btn_picker_fine_tune)
        val btnHide = menuView.findViewById<ImageButton>(R.id.btn_picker_hide)
        val btnCancel = menuView.findViewById<ImageButton>(R.id.btn_picker_cancel)

        val picker = AreaCapturePickerView(themedContext).apply {
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
            mode = AreaCapturePickerView.Mode.CAPTURE_ADJUST
        }
        canvasHost.addView(picker)

        var inAdjustPhase = false
        var fineTuneEnabled = false
        var nudgeStepPx = 1
        val fineTuneHelper = setupFineTuneBar(
            screenView = screenView,
            onStepToggle = { nextStep -> nudgeStepPx = nextStep },
            onNudge = { dx, dy -> picker.nudgeBox(dx * nudgeStepPx, dy * nudgeStepPx) }
        )

        fun enterSelectionPhase() {
            inAdjustPhase = false
            ownedSnapshotBitmap?.let { bmp ->
                if (!bmp.isRecycled) bmp.recycle()
            }
            ownedSnapshotBitmap = null
            picker.setCaptureBitmap(null)
            screenView.visibility = View.GONE
            btnHide.visibility = View.GONE
            btnFineTune.visibility = View.GONE
            fineTuneHelper.setVisible(false)
            btnConfirm.setImageResource(R.drawable.ic_outline_crop_free)
            setConfirmEnabled(btnConfirm, true)
        }

        fun enterAdjustPhase(bitmap: Bitmap) {
            inAdjustPhase = true
            ownedSnapshotBitmap = bitmap
            picker.setCaptureBitmap(bitmap)
            screenView.visibility = View.VISIBLE
            btnHide.visibility = View.VISIBLE
            btnFineTune.visibility = View.VISIBLE
            fineTuneEnabled = false
            updateFineTuneButtonTint(btnFineTune, false)
            fineTuneHelper.setVisible(false)
            btnConfirm.setImageResource(R.drawable.ic_outline_check)
            setConfirmEnabled(btnConfirm, true)
            showAutoHidingInstruction(screenView, R.string.autoclick_overlay_capture_adjust_hint)
        }

        btnFineTune.setOnClickListener {
            if (!inAdjustPhase) return@setOnClickListener
            fineTuneEnabled = !fineTuneEnabled
            updateFineTuneButtonTint(btnFineTune, fineTuneEnabled)
            fineTuneHelper.setVisible(fineTuneEnabled)
            if (fineTuneEnabled) {
                val r = picker.getCroppedBitmapRect() ?: picker.getScreenArea()
                fineTuneHelper.update(
                    label = "${r.width()}x${r.height()}",
                    pointerScreenY = screenView.height / 2,
                    screenHeight = screenView.height.coerceAtLeast(1)
                )
            }
        }

        picker.onSelectionChanged = { l, t, r, b ->
            if (inAdjustPhase && fineTuneEnabled) {
                fineTuneHelper.update(
                    label = "${r - l}x${b - t}",
                    pointerScreenY = screenView.height / 2,
                    screenHeight = screenView.height.coerceAtLeast(1)
                )
            }
        }

        setupHideOverlayToggle(btnHide, screenView)
        enterSelectionPhase()

        btnConfirm.setOnClickListener {
            if (!inAdjustPhase) {
                setConfirmEnabled(btnConfirm, false)
                menuView.visibility = View.INVISIBLE
                screenView.visibility = View.GONE
                onRequestCapture { captured ->
                    mainHandler.post {
                        if (menuOverlayView == null) {
                            captured?.recycle()
                            return@post
                        }
                        menuView.visibility = View.VISIBLE
                        if (captured != null) {
                            enterAdjustPhase(captured)
                        } else {
                            enterSelectionPhase()
                        }
                    }
                }
            } else {
                val bmp = ownedSnapshotBitmap ?: return@setOnClickListener
                val cropRect = picker.getCroppedBitmapRect() ?: return@setOnClickListener
                // Ownership of bmp transfers to caller for IO crop & recycle
                ownedSnapshotBitmap = null
                hidePicker()
                onTemplateCropped(bmp, cropRect)
            }
        }

        btnCancel.setOnClickListener {
            if (inAdjustPhase) {
                enterSelectionPhase()
            } else {
                hidePicker()
                onCancelled()
            }
        }
    }

    fun hidePicker() {
        hideInstructionRunnable?.let { mainHandler.removeCallbacks(it) }
        hideInstructionRunnable = null

        menuOverlayView?.let { v -> runCatching { windowManager.removeView(v) } }
        menuOverlayView = null
        menuOverlayParams = null

        screenOverlayView?.let { v -> runCatching { windowManager.removeView(v) } }
        screenOverlayView = null
        screenOverlayParams = null

        ownedSnapshotBitmap?.let { bmp ->
            if (!bmp.isRecycled) bmp.recycle()
        }
        ownedSnapshotBitmap = null

        AutoClickLog.d("hidePicker activeMode=${activeScenario?.mode} restoringControls=true")
        setControlsTemporarilyVisible(true)
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun createPickerWindows(): View? {
        hidePicker()
        val attachCheck = AutoClickPermissions.checkOverlayAttachable(context)
        if (!attachCheck.attachable) {
            AutoClickLog.e(
                "createPickerWindows aborted: canDraw=${attachCheck.canDrawOverlays} " +
                    "appOps=${attachCheck.appOpsMode} vivoFloat=${attachCheck.vivoFloatState}"
            )
            return null
        }

        setControlsTemporarilyVisible(false)

        val inflater = LayoutInflater.from(themedContext)
        val screenView = try {
            inflater.inflate(R.layout.overlay_autoclick_picker, null)
        } catch (t: Throwable) {
            AutoClickLog.e("createPickerWindows inflate screen FAILED: ${t.message}", t)
            setControlsTemporarilyVisible(true)
            return null
        }
        val screenLp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            overlayWindowType(),
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            if (HTarget.P) {
                layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }

        val menuView = try {
            inflater.inflate(R.layout.overlay_autoclick_picker_menu, null)
        } catch (t: Throwable) {
            AutoClickLog.e("createPickerWindows inflate menu FAILED: ${t.message}", t)
            setControlsTemporarilyVisible(true)
            return null
        }
        val dm = context.resources.displayMetrics
        val (savedX, savedY) = loadMenuPosition(dm.widthPixels, dm.heightPixels)
        val menuLp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            overlayWindowType(),
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = savedX
            y = savedY
            if (HTarget.P) {
                layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }

        val btnMove = menuView.findViewById<ImageButton>(R.id.btn_picker_move)
        var startMenuX = 0
        var startMenuY = 0
        var downRawX = 0f
        var downRawY = 0f

        btnMove.setOnTouchListener { v, ev ->
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    v.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                    startMenuX = menuLp.x
                    startMenuY = menuLp.y
                    downRawX = ev.rawX
                    downRawY = ev.rawY
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val curDm = context.resources.displayMetrics
                    val maxX = (curDm.widthPixels - menuView.width).coerceAtLeast(0)
                    val maxY = (curDm.heightPixels - menuView.height).coerceAtLeast(0)
                    menuLp.x = (startMenuX + (ev.rawX - downRawX).toInt()).coerceIn(0, maxX)
                    menuLp.y = (startMenuY + (ev.rawY - downRawY).toInt()).coerceIn(0, maxY)
                    runCatching { windowManager.updateViewLayout(menuView, menuLp) }
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    saveMenuPosition(menuLp.x, menuLp.y)
                    true
                }
                else -> false
            }
        }

        val addedScreen = runCatching { windowManager.addView(screenView, screenLp) }
            .onFailure { t ->
                AutoClickLog.e("createPickerWindows addView screen FAILED: ${t::class.java.simpleName}: ${t.message}", t)
            }
            .isSuccess
        if (!addedScreen) {
            setControlsTemporarilyVisible(true)
            return null
        }

        val addedMenu = runCatching { windowManager.addView(menuView, menuLp) }
            .onFailure { t ->
                AutoClickLog.e("createPickerWindows addView menu FAILED: ${t::class.java.simpleName}: ${t.message}", t)
            }
            .isSuccess
        if (!addedMenu) {
            runCatching { windowManager.removeView(screenView) }
            setControlsTemporarilyVisible(true)
            return null
        }

        screenOverlayView = screenView
        screenOverlayParams = screenLp
        menuOverlayView = menuView
        menuOverlayParams = menuLp

        applyInstructionTopCutoutInset(screenView)
        return screenView
    }

    private fun applyInstructionTopCutoutInset(screenView: View) {
        val instr = screenView.findViewById<View>(R.id.layout_picker_instructions)
        val density = context.resources.displayMetrics.density
        val baseMargin = (14f * density).toInt()
        screenView.setOnApplyWindowInsetsListener { _, insets ->
            val topInset = if (HTarget.R) {
                insets.getInsets(WindowInsets.Type.statusBars() or WindowInsets.Type.displayCutout()).top
            } else {
                @Suppress("DEPRECATION")
                insets.systemWindowInsetTop
            }
            val lp = instr.layoutParams as FrameLayout.LayoutParams
            lp.topMargin = topInset + baseMargin
            instr.layoutParams = lp
            insets
        }
    }

    private fun showAutoHidingInstruction(screenView: View, textRes: Int) {
        hideInstructionRunnable?.let { mainHandler.removeCallbacks(it) }
        val banner = screenView.findViewById<View>(R.id.layout_picker_instructions)
        val tv = screenView.findViewById<MaterialTextView>(R.id.tv_picker_instructions)
        tv.setText(textRes)
        banner.animate().cancel()
        banner.alpha = 1f
        banner.visibility = View.VISIBLE

        val runnable = Runnable {
            banner.animate()
                .alpha(0f)
                .setDuration(250L)
                .withEndAction { banner.visibility = View.GONE }
                .start()
        }
        hideInstructionRunnable = runnable
        mainHandler.postDelayed(runnable, INSTRUCTION_AUTO_HIDE_DELAY_MS)
    }

    private fun setupHideOverlayToggle(btnHide: ImageButton, screenView: View) {
        var overlayHidden = false
        btnHide.setImageResource(R.drawable.ic_outline_visibility)
        btnHide.setOnClickListener {
            overlayHidden = !overlayHidden
            screenView.visibility = if (overlayHidden) View.GONE else View.VISIBLE
            btnHide.setImageResource(
                if (overlayHidden) R.drawable.ic_outline_visibility_off
                else R.drawable.ic_outline_visibility
            )
        }
    }

    private fun setConfirmEnabled(btnConfirm: ImageButton, enabled: Boolean) {
        btnConfirm.isEnabled = enabled
        btnConfirm.alpha = if (enabled) 1f else 0.38f
    }

    private fun updateFineTuneButtonTint(btnFineTune: ImageButton, active: Boolean) {
        val tintColor = context.getColor(
            if (active) R.color.color_sanctum_halo else R.color.md_theme_onSurface
        )
        btnFineTune.setColorFilter(tintColor)
    }

    private class FineTuneBarHelper(
        private val bar: View,
        private val tvCoords: MaterialTextView,
        private val density: Float
    ) {
        fun setVisible(visible: Boolean) {
            bar.visibility = if (visible) View.VISIBLE else View.GONE
        }

        fun update(label: String, pointerScreenY: Int?, screenHeight: Int) {
            tvCoords.text = label
            val lp = bar.layoutParams as FrameLayout.LayoutParams
            val pointerInUpperHalf = pointerScreenY != null && pointerScreenY <= (screenHeight / 2)
            val desiredGravity = if (pointerInUpperHalf) {
                Gravity.BOTTOM or Gravity.START
            } else {
                Gravity.TOP or Gravity.START
            }
            if (lp.gravity != desiredGravity) {
                lp.gravity = desiredGravity
                if (pointerInUpperHalf) {
                    lp.topMargin = 0
                    lp.bottomMargin = (40f * density).toInt()
                } else {
                    lp.topMargin = (48f * density).toInt()
                    lp.bottomMargin = 0
                }
                bar.layoutParams = lp
            }
        }
    }

    private fun setupFineTuneBar(
        screenView: View,
        onStepToggle: (Int) -> Unit,
        onNudge: (dx: Int, dy: Int) -> Unit
    ): FineTuneBarHelper {
        val bar = screenView.findViewById<View>(R.id.layout_fine_tune)
        val tvCoords = screenView.findViewById<MaterialTextView>(R.id.tv_fine_tune_coords)
        val btnStep = screenView.findViewById<MaterialTextView>(R.id.btn_nudge_step)
        val btnLeft = screenView.findViewById<ImageButton>(R.id.btn_nudge_left)
        val btnUp = screenView.findViewById<ImageButton>(R.id.btn_nudge_up)
        val btnDown = screenView.findViewById<ImageButton>(R.id.btn_nudge_down)
        val btnRight = screenView.findViewById<ImageButton>(R.id.btn_nudge_right)

        var step = 1
        btnStep.setText(R.string.autoclick_picker_step_1px)
        btnStep.setOnClickListener {
            step = if (step == 1) 5 else 1
            btnStep.setText(
                if (step == 1) R.string.autoclick_picker_step_1px
                else R.string.autoclick_picker_step_5px
            )
            onStepToggle(step)
        }

        btnLeft.setOnClickListener { onNudge(-1, 0) }
        btnUp.setOnClickListener { onNudge(0, -1) }
        btnDown.setOnClickListener { onNudge(0, 1) }
        btnRight.setOnClickListener { onNudge(1, 0) }

        return FineTuneBarHelper(bar, tvCoords, context.resources.displayMetrics.density)
    }

    private fun isLandscapeOrientation(): Boolean =
        context.resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE


    private fun loadMenuPosition(screenWidth: Int, screenHeight: Int): Pair<Int, Int> {
        val suffix = if (isLandscapeOrientation()) "land" else "port"
        val density = context.resources.displayMetrics.density
        val estMenuW = (240f * density).toInt()
        val estMenuH = (52f * density).toInt()
        val defaultX = ((screenWidth - estMenuW) / 2).coerceAtLeast(0)
        val defaultY = ((screenHeight * 0.78f).toInt()).coerceIn(0, (screenHeight - estMenuH).coerceAtLeast(0))

        val x = prefs.getInt("picker_menu_${suffix}_x", defaultX)
            .coerceIn(0, (screenWidth - estMenuW).coerceAtLeast(0))
        val y = prefs.getInt("picker_menu_${suffix}_y", defaultY)
            .coerceIn(0, (screenHeight - estMenuH).coerceAtLeast(0))
        return x to y
    }

    private fun saveMenuPosition(x: Int, y: Int) {
        val suffix = if (isLandscapeOrientation()) "land" else "port"
        prefs.edit()
            .putInt("picker_menu_${suffix}_x", x)
            .putInt("picker_menu_${suffix}_y", y)
            .apply()
    }

    private companion object {
        const val PREFS_NAME = "autoclick_prefs"
        const val INSTRUCTION_AUTO_HIDE_DELAY_MS = 3_000L
    }
}
