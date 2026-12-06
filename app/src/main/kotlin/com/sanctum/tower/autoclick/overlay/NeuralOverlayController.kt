package com.sanctum.tower.autoclick.overlay

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.BitmapFactory
import android.graphics.PixelFormat
import android.graphics.Rect
import android.os.Handler
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.util.DisplayMetrics
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import android.view.animation.AccelerateInterpolator
import android.view.animation.DecelerateInterpolator
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import com.google.android.material.button.MaterialButton
import com.google.android.material.checkbox.MaterialCheckBox
import com.google.android.material.materialswitch.MaterialSwitch
import com.google.android.material.slider.Slider
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import com.google.android.material.textview.MaterialTextView
import com.sanctum.tower.R
import com.sanctum.tower.autoclick.AutoClickLog
import com.sanctum.tower.autoclick.detection.ImageConditionTryResult
import com.sanctum.tower.autoclick.model.AutoClickRuntimeStatus
import com.sanctum.tower.autoclick.model.AutoClickScenario
import com.sanctum.tower.autoclick.model.ConditionOperator
import com.sanctum.tower.autoclick.model.CounterComparison
import com.sanctum.tower.autoclick.model.CounterOpType
import com.sanctum.tower.autoclick.model.DetectionAreaMode
import com.sanctum.tower.autoclick.model.EngineRunState
import com.sanctum.tower.autoclick.model.EventToggleChange
import com.sanctum.tower.autoclick.model.EventToggleType
import com.sanctum.tower.autoclick.model.SmartAction
import com.sanctum.tower.autoclick.model.SmartCondition
import com.sanctum.tower.autoclick.model.SmartEvent
import com.sanctum.tower.autoclick.model.SmartNotificationImportance
import com.sanctum.tower.autoclick.model.SmartNotificationMessageType
import com.sanctum.tower.autoclick.model.SmartScenarioCounters
import com.sanctum.tower.autoclick.model.SystemActionType
import com.sanctum.tower.autoclick.model.deepCopyWithNewId
import com.sanctum.tower.autoclick.model.newId
import com.sanctum.tower.autoclick.permissions.AutoClickPermissions
import com.sanctum.tower.autoclick.service.TemplateCropResult
import com.sanctum.tower.autoclick.storage.AutoClickRepository
import com.sanctum.tower.utils.HTarget
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Neural Mode (ScenarioMode.SMART) floating overlay controller:
 * - Single hollow broken-halo NeuralBubbleView:
 *   • Bubble-only opacity from SmartScenario.overlayOpacityPercent
 *   • Draggable anywhere; invisible bottom 15% height x center 35% width auto-off zone
 *   • Single tap starts/pauses Sequence (silent no-op if no events/settings configured)
 *   • Continuous ring rotation while EngineRunState.RUNNING
 *   • Long-press emerges centered Night glass Hologram Sequence panel from bubble coords
 * - Hologram Sequence panel ("Sequence"):
 *   • Events section (+ Add Event, delete, inline Event Detail + Action editors + screen pickers)
 *   • Triggers section (+ Add Trigger, delete, inline Trigger editors + capture & area pickers)
 *   • Preferences (Anti detection, Keep screen on via FLAG_KEEP_SCREEN_ON)
 *   • Device-adaptive Detection Resolution (stepper arrows + continuous slider bounded by real DisplayMetrics)
 */
class NeuralOverlayController(
    private val appContext: Context,
    private val themedContext: Context,
    private val windowManager: WindowManager,
    private val mainHandler: Handler,
    private val overlayWindowTypeProvider: () -> Int,
    private val onPlayPauseClick: () -> Unit,
    private val onStopAndExitClick: () -> Unit,
    private val onScenarioUpdated: (AutoClickScenario.SmartScenario) -> Unit,
    private val onRequestCaptureTemplate: (
        onCaptured: (TemplateCropResult) -> Unit,
        onCancelled: () -> Unit
    ) -> Unit,
    private val onTryImageCondition: (
        cond: SmartCondition.ImageCondition,
        detectionQualityPx: Int,
        onResult: (ImageConditionTryResult) -> Unit
    ) -> Unit,
    private val onShowMatchHighlight: (
        matchedRect: Rect,
        badgeText: String,
        onDismissed: () -> Unit
    ) -> Unit,
    private val onRequestPickArea: (
        initialRect: IntArray?,
        onPicked: (Int, Int, Int, Int) -> Unit,
        onCancelled: () -> Unit
    ) -> Unit,
    private val onRequestPickPoint: (
        initX: Int?,
        initY: Int?,
        onPicked: (Int, Int) -> Unit,
        onCancelled: () -> Unit
    ) -> Unit,
    private val onRequestPickSwipe: (
        act: SmartAction.SwipeAction?,
        onPicked: (SwipeGesturePickerView.SwipePickResult) -> Unit,
        onCancelled: () -> Unit
    ) -> Unit
) {

    private sealed class PanelPage {
        data object Overview : PanelPage()
        data class EventDetail(val eventId: String) : PanelPage()
        data object PickEventForTrigger : PanelPage()
        data class PickTriggerType(val eventId: String, val returnToEventDetail: Boolean) : PanelPage()
        data class TriggerDetail(
            val eventId: String,
            val conditionId: String,
            val returnToEventDetail: Boolean
        ) : PanelPage()
        data class PickActionType(val eventId: String) : PanelPage()
        data class CopyActionPicker(val eventId: String) : PanelPage()
        data class ActionDetail(val eventId: String, val actionId: String) : PanelPage()
        data object Counters : PanelPage()
    }

    private val prefs by lazy { appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE) }
    private val density by lazy { appContext.resources.displayMetrics.density }
    private val touchSlopPx by lazy { ViewConfiguration.get(appContext).scaledTouchSlop.toFloat() }
    private val longPressTimeoutMs by lazy { ViewConfiguration.getLongPressTimeout().toLong().coerceAtLeast(350L) }

    private var scenario: AutoClickScenario.SmartScenario? = null
    private var lastStatus: AutoClickRuntimeStatus = AutoClickRuntimeStatus()

    private var bubbleView: NeuralBubbleView? = null
    private var bubbleParams: WindowManager.LayoutParams? = null
    private var temporarilyHidden = false

    private var panelView: View? = null
    private var isClosingPanel = false
    private var currentPage: PanelPage = PanelPage.Overview
    private var pendingEventFieldFlusher: (() -> Unit)? = null
    private var pendingOverviewFieldFlusher: (() -> Unit)? = null
    private var lastTryConditionId: String? = null
    private var lastTryResult: ImageConditionTryResult? = null

    fun show(sc: AutoClickScenario.SmartScenario, status: AutoClickRuntimeStatus): Boolean {
        scenario = sc
        lastStatus = status
        temporarilyHidden = false

        val bubble = bubbleView
        val lp = bubbleParams
        if (bubble == null || lp == null) {
            if (!attachBubbleWindow(sc)) return false
        } else {
            applyBubbleAppearance(bubble, lp, sc)
            clampBubbleParamsToScreen(lp, bubble)
            bubble.visibility = View.VISIBLE
            runCatching { windowManager.updateViewLayout(bubble, lp) }
        }
        updateStatus(status, sc)
        return true
    }

    fun updateScenario(sc: AutoClickScenario.SmartScenario) {
        scenario = sc
        val bubble = bubbleView
        val lp = bubbleParams
        if (bubble != null && lp != null) {
            applyBubbleAppearance(bubble, lp, sc)
            runCatching { windowManager.updateViewLayout(bubble, lp) }
        }
        if (panelView != null && !isClosingPanel && currentPage is PanelPage.Overview) {
            renderOverviewSection()
        }
    }

    fun updateStatus(status: AutoClickRuntimeStatus, latestScenario: AutoClickScenario.SmartScenario? = null) {
        lastStatus = status
        if (latestScenario != null) {
            scenario = latestScenario
        }
        val running = status.state == EngineRunState.RUNNING
        bubbleView?.setRunning(running)
        val root = panelView
        if (root != null && !isClosingPanel && currentPage is PanelPage.Overview) {
            renderLiveStatusSection(root)
        }
    }

    fun setTemporarilyVisible(visible: Boolean) {
        temporarilyHidden = !visible
        bubbleView?.visibility = if (visible) View.VISIBLE else View.INVISIBLE
    }

    fun hideAll() {
        closeHologramPanelImmediate()
        removeBubbleWindow()
        temporarilyHidden = false
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun attachBubbleWindow(sc: AutoClickScenario.SmartScenario): Boolean {
        val attachCheck = AutoClickPermissions.checkOverlayAttachable(appContext)
        AutoClickLog.d(
            "NeuralBubble precheck canDraw=${attachCheck.canDrawOverlays} " +
                "appOps=${attachCheck.appOpsMode} vivoFloat=${attachCheck.vivoFloatState} " +
                "attachable=${attachCheck.attachable}"
        )
        if (!attachCheck.attachable) {
            AutoClickLog.e("NeuralBubble attach aborted: overlay gate blocked")
            return false
        }

        val view = NeuralBubbleView(themedContext)
        val sizePx = (56f * density).toInt()
        val (screenW, screenH) = getScreenWidthHeight()
        val (savedX, savedY) = loadBubblePosition(screenW, screenH, sizePx)

        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            overlayWindowTypeProvider(),
            buildBubbleFlags(sc.keepScreenOn),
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

        applyBubbleAppearance(view, lp, sc)
        bindBubbleTouchListener(view, lp)

        return try {
            windowManager.addView(view, lp)
            bubbleView = view
            bubbleParams = lp
            AutoClickLog.d("NeuralBubble addView OK x=${lp.x} y=${lp.y} opacity=${sc.overlayOpacityPercent}")
            true
        } catch (t: Throwable) {
            AutoClickLog.e("NeuralBubble addView FAILED: ${t::class.java.simpleName}: ${t.message}", t)
            false
        }
    }

    private fun removeBubbleWindow() {
        bubbleView?.let { v ->
            v.setRunning(false)
            runCatching { windowManager.removeView(v) }
        }
        bubbleView = null
        bubbleParams = null
    }

    private fun buildBubbleFlags(keepScreenOn: Boolean): Int {
        var flags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
            WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS
        if (keepScreenOn) {
            flags = flags or WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
        }
        return flags
    }

    private fun applyBubbleAppearance(
        view: NeuralBubbleView,
        lp: WindowManager.LayoutParams,
        sc: AutoClickScenario.SmartScenario
    ) {
        view.alpha = (sc.overlayOpacityPercent.coerceIn(15, 100) / 100f)
        lp.flags = buildBubbleFlags(sc.keepScreenOn)
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun bindBubbleTouchListener(view: NeuralBubbleView, lp: WindowManager.LayoutParams) {
        var initX = 0
        var initY = 0
        var downRawX = 0f
        var downRawY = 0f
        var isDragging = false
        var longPressTriggered = false
        var wasInAutoOff = false

        val longPressRunnable = Runnable {
            if (!isDragging) {
                longPressTriggered = true
                view.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                openHologramPanel(PanelPage.Overview)
            }
        }

        view.setOnTouchListener { _, ev ->
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    initX = lp.x
                    initY = lp.y
                    downRawX = ev.rawX
                    downRawY = ev.rawY
                    isDragging = false
                    longPressTriggered = false
                    wasInAutoOff = false
                    mainHandler.removeCallbacks(longPressRunnable)
                    mainHandler.postDelayed(longPressRunnable, longPressTimeoutMs)
                    true
                }

                MotionEvent.ACTION_MOVE -> {
                    val dx = ev.rawX - downRawX
                    val dy = ev.rawY - downRawY
                    if (!isDragging && (abs(dx) > touchSlopPx || abs(dy) > touchSlopPx)) {
                        isDragging = true
                        mainHandler.removeCallbacks(longPressRunnable)
                    }
                    if (isDragging) {
                        val (screenW, screenH) = getScreenWidthHeight()
                        val bw = view.width.takeIf { it > 0 } ?: (56f * density).toInt()
                        val bh = view.height.takeIf { it > 0 } ?: (56f * density).toInt()
                        val maxX = (screenW - bw).coerceAtLeast(0)
                        val maxY = (screenH - bh).coerceAtLeast(0)
                        lp.x = (initX + dx.toInt()).coerceIn(0, maxX)
                        lp.y = (initY + dy.toInt()).coerceIn(0, maxY)
                        runCatching { windowManager.updateViewLayout(view, lp) }

                        val centerX = lp.x + bw * 0.5f
                        val centerY = lp.y + bh * 0.5f
                        val inZone = isInsideAutoOffZone(centerX, centerY, screenW, screenH)
                        view.setInAutoOffZone(inZone)
                        view.scaleX = if (inZone) 0.90f else 1f
                        view.scaleY = if (inZone) 0.90f else 1f
                        if (inZone && !wasInAutoOff) {
                            view.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                        }
                        wasInAutoOff = inZone
                    }
                    true
                }

                MotionEvent.ACTION_UP -> {
                    mainHandler.removeCallbacks(longPressRunnable)
                    if (longPressTriggered) {
                        return@setOnTouchListener true
                    }
                    if (isDragging) {
                        val (screenW, screenH) = getScreenWidthHeight()
                        val bw = view.width.takeIf { it > 0 } ?: (56f * density).toInt()
                        val bh = view.height.takeIf { it > 0 } ?: (56f * density).toInt()
                        val centerX = lp.x + bw * 0.5f
                        val centerY = lp.y + bh * 0.5f
                        val inZone = isInsideAutoOffZone(centerX, centerY, screenW, screenH)
                        view.setInAutoOffZone(false)
                        view.scaleX = 1f
                        view.scaleY = 1f
                        if (inZone) {
                            AutoClickLog.d("NeuralBubble dropped in bottom-center auto-off zone")
                            onStopAndExitClick()
                        } else {
                            saveBubblePosition(lp.x, lp.y)
                        }
                    } else {
                        handleBubbleSingleTap()
                    }
                    true
                }

                MotionEvent.ACTION_CANCEL -> {
                    mainHandler.removeCallbacks(longPressRunnable)
                    view.setInAutoOffZone(false)
                    view.scaleX = 1f
                    view.scaleY = 1f
                    true
                }

                else -> false
            }
        }
    }

    private fun handleBubbleSingleTap() {
        if (scenario == null) return
        onPlayPauseClick()
    }

    private fun isInsideAutoOffZone(
        centerX: Float,
        centerY: Float,
        screenW: Int,
        screenH: Int
    ): Boolean {
        if (screenW <= 0 || screenH <= 0) return false
        val leftBound = screenW * 0.325f
        val rightBound = screenW * 0.675f
        val topBound = screenH * 0.85f
        return centerX in leftBound..rightBound && centerY >= topBound
    }

    // ---------------------------------------------------------------------------------------------
    // Hologram Sequence Panel Lifecycle & Animations
    // ---------------------------------------------------------------------------------------------

    private fun openHologramPanel(initialPage: PanelPage, skipOpenAnim: Boolean = false) {
        if (scenario == null) return
        closeHologramPanelImmediate()
        isClosingPanel = false
        currentPage = initialPage

        val root = try {
            LayoutInflater.from(themedContext).inflate(R.layout.dialog_autoclick_neural_panel, null)
        } catch (t: Throwable) {
            AutoClickLog.e("Hologram panel inflate FAILED: ${t.message}", t)
            return
        }

        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            overlayWindowTypeProvider(),
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            @Suppress("DEPRECATION")
            softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
            if (HTarget.P) {
                layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }

        root.isFocusableInTouchMode = true
        root.requestFocus()
        root.setOnKeyListener { _, keyCode, event ->
            if (keyCode == KeyEvent.KEYCODE_BACK && event.action == KeyEvent.ACTION_UP) {
                handlePanelBackNavigation()
                true
            } else {
                false
            }
        }

        val backdrop = root.findViewById<View>(R.id.dialog_neural_backdrop)
        val card = root.findViewById<View>(R.id.dialog_neural_card)
        val btnBack = root.findViewById<ImageButton>(R.id.btn_neural_back)
        val btnClose = root.findViewById<ImageButton>(R.id.btn_neural_close)

        backdrop.setOnClickListener { closeHologramPanel(animated = true) }
        card.setOnClickListener { /* consume backdrop taps */ }
        btnClose.setOnClickListener { closeHologramPanel(animated = true) }
        btnBack.setOnClickListener { handlePanelBackNavigation() }

        val attached = runCatching {
            windowManager.addView(root, lp)
            panelView = root
        }.onFailure { t ->
            AutoClickLog.e("Hologram panel addView FAILED: ${t.message}", t)
        }.isSuccess
        if (!attached) return

        renderCurrentPanelPage()

        if (!skipOpenAnim) {
            backdrop.alpha = 0f
            card.alpha = 0f
            card.post {
                if (panelView !== root || isClosingPanel) return@post
                val (deltaX, deltaY) = computeBubbleToCenterDelta(root)
                card.translationX = deltaX
                card.translationY = deltaY
                card.scaleX = 0.18f
                card.scaleY = 0.18f
                backdrop.animate()
                    .alpha(1f)
                    .setDuration(220L)
                    .start()
                card.animate()
                    .translationX(0f)
                    .translationY(0f)
                    .scaleX(1f)
                    .scaleY(1f)
                    .alpha(1f)
                    .setDuration(260L)
                    .setInterpolator(DecelerateInterpolator())
                    .start()
            }
        }
    }

    private fun closeHologramPanel(animated: Boolean) {
        val root = panelView ?: return
        if (isClosingPanel) return
        flushPendingEdits()
        if (!animated) {
            closeHologramPanelImmediate()
            return
        }
        isClosingPanel = true
        val backdrop = root.findViewById<View>(R.id.dialog_neural_backdrop)
        val card = root.findViewById<View>(R.id.dialog_neural_card)
        val (deltaX, deltaY) = computeBubbleToCenterDelta(root)

        backdrop.animate().cancel()
        card.animate().cancel()
        backdrop.animate()
            .alpha(0f)
            .setDuration(190L)
            .start()
        card.animate()
            .translationX(deltaX)
            .translationY(deltaY)
            .scaleX(0.18f)
            .scaleY(0.18f)
            .alpha(0f)
            .setDuration(200L)
            .setInterpolator(AccelerateInterpolator())
            .setListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    closeHologramPanelImmediate()
                }

                override fun onAnimationCancel(animation: Animator) {
                    closeHologramPanelImmediate()
                }
            })
            .start()
    }

    private fun closeHologramPanelImmediate() {
        pendingEventFieldFlusher = null
        pendingOverviewFieldFlusher = null
        panelView?.let { v ->
            v.findViewById<View>(R.id.dialog_neural_backdrop)?.animate()?.cancel()
            v.findViewById<View>(R.id.dialog_neural_card)?.animate()?.cancel()
            runCatching { windowManager.removeView(v) }
        }
        panelView = null
        isClosingPanel = false
    }

    private fun computeBubbleToCenterDelta(panelRoot: View): Pair<Float, Float> {
        val bp = bubbleParams
        val bv = bubbleView
        val (sw, sh) = getScreenWidthHeight()
        val rw = panelRoot.width.takeIf { it > 0 } ?: sw
        val rh = panelRoot.height.takeIf { it > 0 } ?: sh
        if (bp == null || bv == null) return 0f to 0f
        val bw = bv.width.takeIf { it > 0 } ?: (56f * density).toInt()
        val bh = bv.height.takeIf { it > 0 } ?: (56f * density).toInt()
        val bubbleCenterX = bp.x + bw * 0.5f
        val bubbleCenterY = bp.y + bh * 0.5f
        return (bubbleCenterX - rw * 0.5f) to (bubbleCenterY - rh * 0.5f)
    }

    private fun handlePanelBackNavigation() {
        flushPendingEdits()
        val sc = scenario
        when (val page = currentPage) {
            is PanelPage.Overview -> closeHologramPanel(animated = true)
            is PanelPage.EventDetail -> navigateTo(PanelPage.Overview)
            is PanelPage.PickEventForTrigger -> navigateTo(PanelPage.Overview)
            is PanelPage.PickTriggerType -> {
                val target = if (page.returnToEventDetail && sc?.events?.any { it.id == page.eventId } == true) {
                    PanelPage.EventDetail(page.eventId)
                } else {
                    PanelPage.Overview
                }
                navigateTo(target)
            }
            is PanelPage.TriggerDetail -> {
                val target = if (page.returnToEventDetail && sc?.events?.any { it.id == page.eventId } == true) {
                    PanelPage.EventDetail(page.eventId)
                } else {
                    PanelPage.Overview
                }
                navigateTo(target)
            }
            is PanelPage.PickActionType -> navigateTo(PanelPage.EventDetail(page.eventId))
            is PanelPage.CopyActionPicker -> navigateTo(PanelPage.PickActionType(page.eventId))
            is PanelPage.ActionDetail -> navigateTo(PanelPage.EventDetail(page.eventId))
            is PanelPage.Counters -> navigateTo(PanelPage.Overview)
        }
    }

    private fun navigateTo(page: PanelPage) {
        if (currentPage is PanelPage.Overview) {
            pendingOverviewFieldFlusher?.invoke()
            pendingOverviewFieldFlusher = null
        }
        currentPage = page
        renderCurrentPanelPage()
    }

    private fun flushPendingEdits() {
        pendingEventFieldFlusher?.invoke()
        pendingEventFieldFlusher = null
        pendingOverviewFieldFlusher?.invoke()
        pendingOverviewFieldFlusher = null
    }

    private fun renderCurrentPanelPage() {
        val root = panelView ?: return
        val btnBack = root.findViewById<ImageButton>(R.id.btn_neural_back)
        val titleTv = root.findViewById<MaterialTextView>(R.id.tv_neural_title)
        val overviewLayout = root.findViewById<View>(R.id.layout_neural_overview)
        val detailLayout = root.findViewById<LinearLayout>(R.id.layout_neural_detail)
        val scrollBody = root.findViewById<ScrollView>(R.id.scroll_neural_body)

        pendingEventFieldFlusher = null
        pendingOverviewFieldFlusher = null
        scrollBody.post { scrollBody.scrollTo(0, 0) }

        when (val page = currentPage) {
            is PanelPage.Overview -> {
                btnBack.visibility = View.GONE
                titleTv.setText(R.string.autoclick_neural_panel_title)
                overviewLayout.visibility = View.VISIBLE
                detailLayout.visibility = View.GONE
                detailLayout.removeAllViews()
                renderOverviewSection()
            }
            is PanelPage.EventDetail -> {
                btnBack.visibility = View.VISIBLE
                overviewLayout.visibility = View.GONE
                detailLayout.visibility = View.VISIBLE
                renderEventDetail(detailLayout, titleTv, page.eventId)
            }
            is PanelPage.PickEventForTrigger -> {
                btnBack.visibility = View.VISIBLE
                titleTv.setText(R.string.autoclick_neural_pick_event_for_trigger)
                overviewLayout.visibility = View.GONE
                detailLayout.visibility = View.VISIBLE
                renderPickEventForTrigger(detailLayout)
            }
            is PanelPage.PickTriggerType -> {
                btnBack.visibility = View.VISIBLE
                titleTv.setText(R.string.autoclick_add_trigger)
                overviewLayout.visibility = View.GONE
                detailLayout.visibility = View.VISIBLE
                renderPickTriggerType(detailLayout, page.eventId, page.returnToEventDetail)
            }
            is PanelPage.TriggerDetail -> {
                btnBack.visibility = View.VISIBLE
                overviewLayout.visibility = View.GONE
                detailLayout.visibility = View.VISIBLE
                renderTriggerDetail(detailLayout, titleTv, page.eventId, page.conditionId, page.returnToEventDetail)
            }
            is PanelPage.PickActionType -> {
                btnBack.visibility = View.VISIBLE
                titleTv.setText(R.string.autoclick_add_action)
                overviewLayout.visibility = View.GONE
                detailLayout.visibility = View.VISIBLE
                renderPickActionType(detailLayout, page.eventId)
            }
            is PanelPage.CopyActionPicker -> {
                btnBack.visibility = View.VISIBLE
                titleTv.setText(R.string.autoclick_smart_copy_picker_title)
                overviewLayout.visibility = View.GONE
                detailLayout.visibility = View.VISIBLE
                renderCopyActionPicker(detailLayout, page.eventId)
            }
            is PanelPage.ActionDetail -> {
                btnBack.visibility = View.VISIBLE
                overviewLayout.visibility = View.GONE
                detailLayout.visibility = View.VISIBLE
                renderActionDetail(detailLayout, titleTv, page.eventId, page.actionId)
            }
            is PanelPage.Counters -> {
                btnBack.visibility = View.VISIBLE
                titleTv.setText(R.string.title_autoclick_counters)
                overviewLayout.visibility = View.GONE
                detailLayout.visibility = View.VISIBLE
                renderCountersPage(detailLayout)
            }
        }
    }

    // ---------------------------------------------------------------------------------------------
    // Overview: Events, Triggers, Preferences, Detection Resolution
    // ---------------------------------------------------------------------------------------------

    private fun renderOverviewSection() {
        val root = panelView ?: return
        val sc = scenario ?: return

        renderLiveStatusSection(root)

        val tvEventsHeader = root.findViewById<MaterialTextView>(R.id.tv_neural_events_header)
        val btnAddEvent = root.findViewById<MaterialButton>(R.id.btn_neural_add_event)
        val tvEventsEmpty = root.findViewById<MaterialTextView>(R.id.tv_neural_events_empty)
        val eventsContainer = root.findViewById<LinearLayout>(R.id.container_neural_events)

        val tvTriggersHeader = root.findViewById<MaterialTextView>(R.id.tv_neural_triggers_header)
        val btnAddTrigger = root.findViewById<MaterialButton>(R.id.btn_neural_add_trigger)
        val tvTriggersEmpty = root.findViewById<MaterialTextView>(R.id.tv_neural_triggers_empty)
        val triggersContainer = root.findViewById<LinearLayout>(R.id.container_neural_triggers)

        val swAntiDetection = root.findViewById<MaterialSwitch>(R.id.switch_neural_anti_detection)
        val swKeepScreenOn = root.findViewById<MaterialSwitch>(R.id.switch_neural_keep_screen_on)
        val swMaxDurUnlimited = root.findViewById<MaterialSwitch>(R.id.switch_neural_max_duration_unlimited)
        val tilMaxDur = root.findViewById<TextInputLayout>(R.id.til_neural_max_duration)
        val etMaxDur = root.findViewById<TextInputEditText>(R.id.et_neural_max_duration)

        // 1. Events section
        tvEventsHeader.text = appContext.getString(R.string.autoclick_neural_events_section, sc.events.size)
        eventsContainer.removeAllViews()
        tvEventsEmpty.visibility = if (sc.events.isEmpty()) View.VISIBLE else View.GONE

        sc.events.forEach { ev ->
            val opStr = if (ev.conditionOperator == ConditionOperator.AND) "AND" else "OR"
            val subtitle = appContext.getString(
                R.string.autoclick_event_meta,
                ev.priority,
                opStr,
                ev.conditions.size,
                ev.actions.size
            )
            val row = buildOverviewRow(
                iconRes = R.drawable.ic_outline_bolt,
                thumbPath = null,
                title = ev.name.ifBlank { appContext.getString(R.string.autoclick_event_default_name, 1) },
                subtitle = subtitle,
                onClick = { navigateTo(PanelPage.EventDetail(ev.id)) },
                onDelete = {
                    val latest = scenario ?: return@buildOverviewRow
                    commitScenario(latest.copy(events = latest.events.filterNot { it.id == ev.id }))
                    renderOverviewSection()
                }
            )
            eventsContainer.addView(row)
        }

        btnAddEvent.setOnClickListener {
            val latest = scenario ?: return@setOnClickListener
            val nextIdx = latest.events.size + 1
            val newEv = SmartEvent(
                name = appContext.getString(R.string.autoclick_event_default_name, nextIdx),
                priority = nextIdx - 1
            )
            commitScenario(latest.copy(events = latest.events + newEv))
            navigateTo(PanelPage.EventDetail(newEv.id))
        }

        // 2. Triggers section (flattened view of SmartEvent.conditions across events)
        val triggerPairs = sc.events.flatMap { ev -> ev.conditions.map { cond -> ev to cond } }
        tvTriggersHeader.text = appContext.getString(R.string.autoclick_neural_triggers_section, triggerPairs.size)
        triggersContainer.removeAllViews()
        tvTriggersEmpty.visibility = if (triggerPairs.isEmpty()) View.VISIBLE else View.GONE

        triggerPairs.forEach { (parentEvent, cond) ->
            val thumb = (cond as? SmartCondition.ImageCondition)?.templatePath
            val subtitle = appContext.getString(
                R.string.autoclick_neural_trigger_parent_meta,
                parentEvent.name,
                describeConditionSummary(cond)
            )
            val row = buildOverviewRow(
                iconRes = iconForCondition(cond),
                thumbPath = thumb,
                title = cond.name.ifBlank { defaultConditionTitle(cond) },
                subtitle = subtitle,
                onClick = {
                    navigateTo(
                        PanelPage.TriggerDetail(
                            eventId = parentEvent.id,
                            conditionId = cond.id,
                            returnToEventDetail = false
                        )
                    )
                },
                onDelete = {
                    deleteCondition(parentEvent.id, cond.id)
                    renderOverviewSection()
                }
            )
            triggersContainer.addView(row)
        }

        btnAddTrigger.setOnClickListener {
            val latest = scenario ?: return@setOnClickListener
            when {
                latest.events.isEmpty() -> {
                    val newEv = createDefaultEvent(latest)
                    commitScenario(latest.copy(events = listOf(newEv)))
                    navigateTo(PanelPage.PickTriggerType(eventId = newEv.id, returnToEventDetail = false))
                }
                latest.events.size == 1 -> {
                    navigateTo(
                        PanelPage.PickTriggerType(
                            eventId = latest.events.first().id,
                            returnToEventDetail = false
                        )
                    )
                }
                else -> navigateTo(PanelPage.PickEventForTrigger)
            }
        }

        // 3. Preferences switches
        swAntiDetection.setOnCheckedChangeListener(null)
        swAntiDetection.isChecked = sc.randomize
        swAntiDetection.setOnCheckedChangeListener { _, checked ->
            val latest = scenario ?: return@setOnCheckedChangeListener
            if (latest.randomize != checked) {
                commitScenario(latest.copy(randomize = checked))
            }
        }

        swKeepScreenOn.setOnCheckedChangeListener(null)
        swKeepScreenOn.isChecked = sc.keepScreenOn
        swKeepScreenOn.setOnCheckedChangeListener { _, checked ->
            val latest = scenario ?: return@setOnCheckedChangeListener
            if (latest.keepScreenOn != checked) {
                commitScenario(latest.copy(keepScreenOn = checked))
            }
        }

        fun syncMaxDurUi(unlimited: Boolean) {
            etMaxDur.isEnabled = !unlimited
            tilMaxDur.alpha = if (unlimited) 0.45f else 1f
        }

        swMaxDurUnlimited.setOnCheckedChangeListener(null)
        swMaxDurUnlimited.isChecked = sc.maxDurationUnlimited
        syncMaxDurUi(sc.maxDurationUnlimited)
        if (!etMaxDur.hasFocus()) {
            etMaxDur.setText(sc.maxDurationMinutes.coerceIn(1, 1440).toString())
        }

        val flushOverviewFields: () -> Unit = {
            val latest = scenario
            if (latest != null) {
                val unlimited = swMaxDurUnlimited.isChecked
                val mins = etMaxDur.text?.toString()?.toIntOrNull()?.coerceIn(1, 1440)
                    ?: latest.maxDurationMinutes
                if (latest.maxDurationUnlimited != unlimited || latest.maxDurationMinutes != mins) {
                    commitScenario(
                        latest.copy(
                            maxDurationUnlimited = unlimited,
                            maxDurationMinutes = mins
                        )
                    )
                }
            }
        }
        pendingOverviewFieldFlusher = flushOverviewFields

        swMaxDurUnlimited.setOnCheckedChangeListener { _, checked ->
            syncMaxDurUi(checked)
            flushOverviewFields()
        }

        val btnCounters = root.findViewById<MaterialButton>(R.id.btn_neural_counters)
        btnCounters.text = appContext.getString(
            R.string.autoclick_counters_btn,
            SmartScenarioCounters.extractCounters(sc).size
        )
        btnCounters.setOnClickListener {
            flushOverviewFields()
            navigateTo(PanelPage.Counters)
        }

        // 4. Detection Resolution (Device DisplayMetrics adaptive)
        bindDetectionResolutionControls(root, sc)
    }

    private fun renderLiveStatusSection(root: View) {
        val tvWarning = root.findViewById<MaterialTextView>(R.id.tv_neural_warning_banner)
        val tvStateCycles = root.findViewById<MaterialTextView>(R.id.tv_neural_status_state_cycles)
        val tvLastMatch = root.findViewById<MaterialTextView>(R.id.tv_neural_status_last_match)
        val tvLastImage = root.findViewById<MaterialTextView>(R.id.tv_neural_status_last_image)

        val warningText = lastStatus.runtimeWarning.trim()
        if (warningText.isNotEmpty()) {
            tvWarning.text = warningText
            tvWarning.visibility = View.VISIBLE
        } else {
            tvWarning.visibility = View.GONE
        }

        val stateLabel = when (lastStatus.state) {
            EngineRunState.IDLE -> "IDLE"
            EngineRunState.READY -> "READY"
            EngineRunState.RUNNING -> "RUNNING"
            EngineRunState.PAUSED -> "PAUSED"
        }
        tvStateCycles.text = appContext.getString(
            R.string.autoclick_neural_status_state_cycles,
            stateLabel,
            lastStatus.cycleCount
        )

        tvLastMatch.text = if (lastStatus.lastMatchLabel.isNotBlank() && lastStatus.lastMatchTimeMs > 0L) {
            val formattedTime = SimpleDateFormat("HH:mm:ss", Locale.getDefault())
                .format(Date(lastStatus.lastMatchTimeMs))
            appContext.getString(
                R.string.autoclick_neural_status_last_match,
                lastStatus.lastMatchLabel,
                formattedTime
            )
        } else {
            appContext.getString(R.string.autoclick_neural_status_last_match_none)
        }

        val conf = lastStatus.lastImageConfidencePercent
        tvLastImage.text = if (conf != null) {
            val condName = lastStatus.lastImageConditionName.ifBlank {
                appContext.getString(R.string.autoclick_cond_image)
            }
            appContext.getString(R.string.autoclick_neural_status_last_image, conf, condName)
        } else {
            appContext.getString(R.string.autoclick_neural_status_last_image_none)
        }
    }

    private fun bindDetectionResolutionControls(
        root: View,
        sc: AutoClickScenario.SmartScenario
    ) {
        val tvResValue = root.findViewById<MaterialTextView>(R.id.tv_neural_resolution_value)
        val btnMinus = root.findViewById<ImageButton>(R.id.btn_neural_res_minus)
        val slider = root.findViewById<Slider>(R.id.slider_neural_resolution)
        val btnPlus = root.findViewById<ImageButton>(R.id.btn_neural_res_plus)

        val (longSide, shortSide) = getRealScreenLongShort()
        val maxRes = longSide.coerceAtLeast(240)
        val minRes = min(400, maxRes)
        val initialQ = sc.detectionQualityPx.coerceIn(minRes, maxRes)
        val stepPx = ((maxRes - minRes) / 20).coerceIn(10, 80)

        fun updateReadout(q: Int) {
            val scaledShort = (shortSide.toFloat() * q / longSide).roundToInt().coerceAtLeast(1)
            tvResValue.text = appContext.getString(R.string.autoclick_neural_resolution_format, q, scaledShort)
            btnMinus.isEnabled = q > minRes
            btnMinus.alpha = if (q > minRes) 1f else 0.35f
            btnPlus.isEnabled = q < maxRes
            btnPlus.alpha = if (q < maxRes) 1f else 0.35f
        }

        slider.clearOnChangeListeners()
        slider.clearOnSliderTouchListeners()
        slider.stepSize = 0f
        if (maxRes > minRes) {
            slider.isEnabled = true
            slider.valueFrom = minRes.toFloat()
            slider.valueTo = maxRes.toFloat()
            slider.value = initialQ.toFloat()
        } else {
            slider.valueFrom = 0f
            slider.valueTo = 1f
            slider.value = 1f
            slider.isEnabled = false
        }
        updateReadout(initialQ)

        slider.addOnChangeListener { _, value, fromUser ->
            if (!fromUser) return@addOnChangeListener
            val q = value.roundToInt().coerceIn(minRes, maxRes)
            updateReadout(q)
        }
        slider.addOnSliderTouchListener(object : Slider.OnSliderTouchListener {
            override fun onStartTrackingTouch(s: Slider) = Unit
            override fun onStopTrackingTouch(s: Slider) {
                val q = s.value.roundToInt().coerceIn(minRes, maxRes)
                updateReadout(q)
                val latest = scenario ?: return
                if (latest.detectionQualityPx != q) {
                    commitScenario(latest.copy(detectionQualityPx = q))
                }
            }
        })

        btnMinus.setOnClickListener {
            val currentQ = scenario?.detectionQualityPx?.coerceIn(minRes, maxRes) ?: initialQ
            val nextQ = (currentQ - stepPx).coerceIn(minRes, maxRes)
            if (maxRes > minRes) slider.value = nextQ.toFloat()
            updateReadout(nextQ)
            val latest = scenario ?: return@setOnClickListener
            commitScenario(latest.copy(detectionQualityPx = nextQ))
        }

        btnPlus.setOnClickListener {
            val currentQ = scenario?.detectionQualityPx?.coerceIn(minRes, maxRes) ?: initialQ
            val nextQ = (currentQ + stepPx).coerceIn(minRes, maxRes)
            if (maxRes > minRes) slider.value = nextQ.toFloat()
            updateReadout(nextQ)
            val latest = scenario ?: return@setOnClickListener
            commitScenario(latest.copy(detectionQualityPx = nextQ))
        }
    }

    // ---------------------------------------------------------------------------------------------
    // Event Detail
    // ---------------------------------------------------------------------------------------------

    private fun renderEventDetail(
        container: LinearLayout,
        titleTv: MaterialTextView,
        eventId: String
    ) {
        container.removeAllViews()
        val sc = scenario ?: return
        val ev = sc.events.firstOrNull { it.id == eventId } ?: run {
            navigateTo(PanelPage.Overview)
            return
        }
        titleTv.text = ev.name

        val etName = addTextInput(
            container,
            appContext.getString(R.string.autoclick_event_name_label),
            ev.name,
            numeric = false
        )
        val etPriority = addTextInput(
            container,
            appContext.getString(R.string.autoclick_event_priority_label),
            ev.priority.toString(),
            numeric = true,
            signed = true
        )
        val etRetriggerDelay = addTextInput(
            container,
            appContext.getString(R.string.autoclick_event_retrigger_delay_label),
            ev.retriggerDelayMs.toString(),
            numeric = true
        )

        val swEnabled = MaterialSwitch(themedContext).apply {
            text = appContext.getString(R.string.autoclick_event_enabled_start)
            isChecked = ev.enabledOnStart
            setTextColor(themedContext.getColor(R.color.md_theme_onSurface))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(8) }
        }
        container.addView(swEnabled)

        val tvOpLabel = MaterialTextView(themedContext).apply {
            setTextAppearance(R.style.TextAppearance_SanctumTower_LabelMedium)
            text = appContext.getString(R.string.autoclick_event_operator_label)
            setTextColor(themedContext.getColor(R.color.md_theme_onSurfaceVariant))
            textSize = 12f
        }
        container.addView(tvOpLabel)

        val opRow = LinearLayout(themedContext).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(4); bottomMargin = dp(12) }
        }
        var activeOp = ev.conditionOperator
        val btnAnd = createOutlinedSmallButton(appContext.getString(R.string.autoclick_operator_and))
        val btnOr = createOutlinedSmallButton(appContext.getString(R.string.autoclick_operator_or))
        fun syncOpButtons() {
            val halo = themedContext.getColor(R.color.color_sanctum_halo)
            val muted = themedContext.getColor(R.color.md_theme_onSurfaceVariant)
            val borderActive = ColorStateList.valueOf(themedContext.getColor(R.color.color_glass_border_strong))
            val borderMuted = ColorStateList.valueOf(themedContext.getColor(R.color.color_glass_border))
            btnAnd.setTextColor(if (activeOp == ConditionOperator.AND) halo else muted)
            btnAnd.strokeColor = if (activeOp == ConditionOperator.AND) borderActive else borderMuted
            btnOr.setTextColor(if (activeOp == ConditionOperator.OR) halo else muted)
            btnOr.strokeColor = if (activeOp == ConditionOperator.OR) borderActive else borderMuted
        }
        syncOpButtons()
        opRow.addView(btnAnd, LinearLayout.LayoutParams(0, dp(34), 1f).apply { marginEnd = dp(6) })
        opRow.addView(btnOr, LinearLayout.LayoutParams(0, dp(34), 1f).apply { marginStart = dp(6) })
        container.addView(opRow)

        fun collectEventFields(): SmartEvent? {
            val latest = scenario?.events?.firstOrNull { it.id == eventId } ?: return null
            val nextName = etName.text?.toString()?.trim().orEmpty().ifEmpty { latest.name }
            val nextPriority = etPriority.text?.toString()?.toIntOrNull() ?: latest.priority
            val nextRetriggerDelay = etRetriggerDelay.text?.toString()?.toLongOrNull()
                ?.coerceIn(0L, 60_000L) ?: latest.retriggerDelayMs
            return latest.copy(
                name = nextName,
                priority = nextPriority,
                retriggerDelayMs = nextRetriggerDelay,
                enabledOnStart = swEnabled.isChecked,
                conditionOperator = activeOp
            )
        }

        val flushNow: () -> Unit = {
            collectEventFields()?.let { updatedEv ->
                updateSingleEvent(updatedEv)
                titleTv.text = updatedEv.name
            }
        }
        pendingEventFieldFlusher = flushNow

        btnAnd.setOnClickListener {
            activeOp = ConditionOperator.AND
            syncOpButtons()
            flushNow()
        }
        btnOr.setOnClickListener {
            activeOp = ConditionOperator.OR
            syncOpButtons()
            flushNow()
        }
        swEnabled.setOnCheckedChangeListener { _, _ -> flushNow() }

        // Event Triggers sub-section
        container.addView(
            buildSectionHeaderWithAdd(
                title = appContext.getString(R.string.autoclick_conditions_title, ev.conditions.size),
                addLabel = appContext.getString(R.string.autoclick_add_trigger),
                onAdd = {
                    flushNow()
                    navigateTo(PanelPage.PickTriggerType(eventId = ev.id, returnToEventDetail = true))
                }
            )
        )
        if (ev.conditions.isEmpty()) {
            val warningHint = MaterialTextView(themedContext).apply {
                text = appContext.getString(R.string.autoclick_event_no_condition_hint)
                setBackgroundResource(R.drawable.bg_glass_warning_card)
                setTextColor(themedContext.getColor(R.color.md_theme_error))
                textSize = 12f
                setPadding(dp(12), dp(10), dp(12), dp(10))
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = dp(6) }
            }
            container.addView(warningHint)
        } else {
            ev.conditions.forEach { cond ->
                container.addView(
                    buildOverviewRow(
                        iconRes = iconForCondition(cond),
                        thumbPath = (cond as? SmartCondition.ImageCondition)?.templatePath,
                        title = cond.name.ifBlank { defaultConditionTitle(cond) },
                        subtitle = describeConditionSummary(cond),
                        onClick = {
                            flushNow()
                            navigateTo(
                                PanelPage.TriggerDetail(
                                    eventId = ev.id,
                                    conditionId = cond.id,
                                    returnToEventDetail = true
                                )
                            )
                        },
                        onDelete = {
                            flushNow()
                            deleteCondition(ev.id, cond.id)
                            renderEventDetail(container, titleTv, eventId)
                        }
                    )
                )
            }
        }

        // Event Actions sub-section
        container.addView(
            buildSectionHeaderWithAdd(
                title = appContext.getString(R.string.autoclick_actions_title, ev.actions.size),
                addLabel = appContext.getString(R.string.autoclick_add_action),
                onAdd = {
                    flushNow()
                    navigateTo(PanelPage.PickActionType(eventId = ev.id))
                }
            ).apply {
                (layoutParams as? LinearLayout.LayoutParams)?.topMargin = dp(12)
            }
        )
        if (ev.actions.isEmpty()) {
            container.addView(buildEmptyHint(appContext.getString(R.string.autoclick_dumb_actions_list_empty)))
        } else {
            ev.actions.forEach { act ->
                container.addView(
                    buildOverviewRow(
                        iconRes = iconForAction(act),
                        thumbPath = null,
                        title = describeActionTitle(act, sc.events),
                        subtitle = describeActionSubtitle(act),
                        onClick = {
                            flushNow()
                            navigateTo(PanelPage.ActionDetail(eventId = ev.id, actionId = act.id))
                        },
                        onDelete = {
                            flushNow()
                            deleteAction(ev.id, act.id)
                            renderEventDetail(container, titleTv, eventId)
                        }
                    )
                )
            }
        }
    }

    // ---------------------------------------------------------------------------------------------
    // Add Trigger Target Event / Trigger Type / Action Type Pickers
    // ---------------------------------------------------------------------------------------------

    private fun renderPickEventForTrigger(container: LinearLayout) {
        container.removeAllViews()
        val sc = scenario ?: return
        sc.events.forEach { ev ->
            val subtitle = appContext.getString(
                R.string.autoclick_event_meta,
                ev.priority,
                if (ev.conditionOperator == ConditionOperator.AND) "AND" else "OR",
                ev.conditions.size,
                ev.actions.size
            )
            container.addView(
                buildChoiceRow(
                    iconRes = R.drawable.ic_outline_bolt,
                    title = ev.name,
                    subtitle = subtitle
                ) {
                    navigateTo(PanelPage.PickTriggerType(eventId = ev.id, returnToEventDetail = false))
                }
            )
        }
        container.addView(
            buildChoiceRow(
                iconRes = R.drawable.ic_outline_add,
                title = appContext.getString(R.string.autoclick_neural_new_event_option),
                subtitle = null
            ) {
                val latest = scenario ?: return@buildChoiceRow
                val newEv = createDefaultEvent(latest)
                commitScenario(latest.copy(events = latest.events + newEv))
                navigateTo(PanelPage.PickTriggerType(eventId = newEv.id, returnToEventDetail = false))
            }
        )
    }

    private fun renderPickTriggerType(
        container: LinearLayout,
        eventId: String,
        returnToEventDetail: Boolean
    ) {
        container.removeAllViews()
        val options = listOf(
            Triple(
                R.drawable.ic_outline_crop_free,
                appContext.getString(R.string.autoclick_cond_image)
            ) {
                val cond = SmartCondition.ImageCondition(name = appContext.getString(R.string.autoclick_cond_image))
                appendCondition(eventId, cond)
                launchCaptureForCondition(eventId, cond, returnToEventDetail)
            },
            Triple(
                R.drawable.ic_outline_timer,
                appContext.getString(R.string.autoclick_cond_timer)
            ) {
                val cond = SmartCondition.TimerCondition(name = appContext.getString(R.string.autoclick_cond_timer))
                appendCondition(eventId, cond)
                navigateTo(PanelPage.TriggerDetail(eventId, cond.id, returnToEventDetail))
            },
            Triple(
                R.drawable.ic_outline_shield,
                appContext.getString(R.string.autoclick_cond_counter)
            ) {
                val cond = SmartCondition.CounterCondition(name = appContext.getString(R.string.autoclick_cond_counter))
                appendCondition(eventId, cond)
                navigateTo(PanelPage.TriggerDetail(eventId, cond.id, returnToEventDetail))
            },
            Triple(
                R.drawable.ic_outline_bolt,
                appContext.getString(R.string.autoclick_cond_broadcast)
            ) {
                val cond = SmartCondition.BroadcastCondition(name = appContext.getString(R.string.autoclick_cond_broadcast))
                appendCondition(eventId, cond)
                navigateTo(PanelPage.TriggerDetail(eventId, cond.id, returnToEventDetail))
            }
        )
        options.forEach { (icon, title, action) ->
            container.addView(buildChoiceRow(iconRes = icon, title = title, subtitle = null, onClick = action))
        }
    }

    private fun renderPickActionType(container: LinearLayout, eventId: String) {
        container.removeAllViews()
        data class ActionOption(
            val iconRes: Int,
            val title: String,
            val subtitle: String?,
            val onClick: () -> Unit
        )

        val options = listOf(
            ActionOption(
                R.drawable.ic_outline_content_copy,
                appContext.getString(R.string.autoclick_dumb_action_copy_title),
                appContext.getString(R.string.autoclick_dumb_action_copy_neural_desc)
            ) {
                navigateTo(PanelPage.CopyActionPicker(eventId))
            },
            ActionOption(
                R.drawable.ic_outline_touch_app,
                appContext.getString(R.string.autoclick_act_click),
                null
            ) {
                val act = SmartAction.ClickAction(name = appContext.getString(R.string.autoclick_act_click))
                appendAction(eventId, act)
                navigateTo(PanelPage.ActionDetail(eventId, act.id))
            },
            ActionOption(
                R.drawable.ic_outline_crop_free,
                appContext.getString(R.string.autoclick_act_swipe),
                null
            ) {
                val act = SmartAction.SwipeAction(name = appContext.getString(R.string.autoclick_act_swipe))
                appendAction(eventId, act)
                launchSwipePickerForAction(eventId, act)
            },
            ActionOption(
                R.drawable.ic_outline_pause,
                appContext.getString(R.string.autoclick_act_pause),
                null
            ) {
                val act = SmartAction.PauseAction(name = appContext.getString(R.string.autoclick_act_pause))
                appendAction(eventId, act)
                navigateTo(PanelPage.ActionDetail(eventId, act.id))
            },
            ActionOption(
                R.drawable.ic_outline_shield,
                appContext.getString(R.string.autoclick_act_counter),
                null
            ) {
                val act = SmartAction.CounterOperationAction(name = appContext.getString(R.string.autoclick_act_counter))
                appendAction(eventId, act)
                navigateTo(PanelPage.ActionDetail(eventId, act.id))
            },
            ActionOption(
                R.drawable.ic_outline_play_arrow,
                appContext.getString(R.string.autoclick_act_toggle_event),
                null
            ) {
                val act = SmartAction.ToggleEventAction(
                    name = appContext.getString(R.string.autoclick_act_toggle_event),
                    changes = emptyList()
                )
                appendAction(eventId, act)
                navigateTo(PanelPage.ActionDetail(eventId, act.id))
            },
            ActionOption(
                R.drawable.ic_outline_bolt,
                appContext.getString(R.string.autoclick_act_intent),
                null
            ) {
                val act = SmartAction.IntentAction(
                    name = appContext.getString(R.string.autoclick_act_intent),
                    isBroadcast = false
                )
                appendAction(eventId, act)
                navigateTo(PanelPage.ActionDetail(eventId, act.id))
            },
            ActionOption(
                R.drawable.ic_outline_edit,
                appContext.getString(R.string.autoclick_act_write_text),
                appContext.getString(R.string.autoclick_act_write_text_desc)
            ) {
                val act = SmartAction.WriteTextAction(name = appContext.getString(R.string.autoclick_act_write_text))
                appendAction(eventId, act)
                navigateTo(PanelPage.ActionDetail(eventId, act.id))
            },
            ActionOption(
                R.drawable.ic_outline_settings,
                appContext.getString(R.string.autoclick_act_system),
                appContext.getString(R.string.autoclick_act_system_desc)
            ) {
                val act = SmartAction.SystemAction(name = appContext.getString(R.string.autoclick_act_system))
                appendAction(eventId, act)
                navigateTo(PanelPage.ActionDetail(eventId, act.id))
            },
            ActionOption(
                R.drawable.ic_outline_bolt,
                appContext.getString(R.string.autoclick_act_notification),
                appContext.getString(R.string.autoclick_act_notification_desc)
            ) {
                val act = SmartAction.NotificationAction(name = appContext.getString(R.string.autoclick_act_notification))
                appendAction(eventId, act)
                navigateTo(PanelPage.ActionDetail(eventId, act.id))
            }
        )
        options.forEach { opt ->
            container.addView(
                buildChoiceRow(
                    iconRes = opt.iconRes,
                    title = opt.title,
                    subtitle = opt.subtitle,
                    onClick = opt.onClick
                )
            )
        }
    }

    private fun renderCopyActionPicker(container: LinearLayout, eventId: String) {
        container.removeAllViews()
        val liveScenario = scenario
        val repoSmarts = AutoClickRepository.getAll(appContext)
            .filterIsInstance<AutoClickScenario.SmartScenario>()
            .filter { liveScenario == null || it.id != liveScenario.id }
        val allSmarts = listOfNotNull(liveScenario) + repoSmarts

        data class CopyCandidate(
            val scenarioName: String,
            val eventName: String,
            val eventsInScenario: List<SmartEvent>,
            val action: SmartAction
        )

        val candidates = buildList {
            allSmarts.forEach { scItem ->
                scItem.events.forEach { evItem ->
                    evItem.actions.forEach { act ->
                        add(CopyCandidate(scItem.name, evItem.name, scItem.events, act))
                    }
                }
            }
        }

        if (candidates.isEmpty()) {
            container.addView(buildEmptyHint(appContext.getString(R.string.autoclick_dumb_copy_empty)))
            return
        }

        candidates.forEach { c ->
            container.addView(
                buildChoiceRow(
                    iconRes = iconForAction(c.action),
                    title = describeActionTitle(c.action, c.eventsInScenario),
                    subtitle = appContext.getString(
                        R.string.autoclick_smart_copy_item_title,
                        c.scenarioName,
                        c.eventName
                    )
                ) {
                    val copied = c.action.deepCopyWithNewId()
                    appendAction(eventId, copied)
                    navigateTo(PanelPage.ActionDetail(eventId, copied.id))
                }
            )
        }
    }

    private fun renderCountersPage(container: LinearLayout) {
        container.removeAllViews()
        val sc = scenario ?: return
        val counters = SmartScenarioCounters.extractCounters(sc)
        if (counters.isEmpty()) {
            val card = LinearLayout(themedContext).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                setBackgroundResource(R.drawable.bg_glass_tile)
                setPadding(dp(16), dp(18), dp(16), dp(18))
            }
            card.addView(
                ImageView(themedContext).apply {
                    setImageResource(R.drawable.ic_outline_format_list_numbered)
                    setColorFilter(themedContext.getColor(R.color.color_sanctum_halo))
                    layoutParams = LinearLayout.LayoutParams(dp(30), dp(30)).apply { bottomMargin = dp(8) }
                }
            )
            card.addView(
                MaterialTextView(themedContext).apply {
                    setTextAppearance(R.style.TextAppearance_SanctumTower_TitleSmall)
                    text = appContext.getString(R.string.autoclick_counters_empty_title)
                    setTextColor(themedContext.getColor(R.color.md_theme_onSurface))
                    textSize = 14f
                    setTypeface(typeface, android.graphics.Typeface.BOLD)
                    gravity = Gravity.CENTER
                }
            )
            card.addView(
                MaterialTextView(themedContext).apply {
                    text = appContext.getString(R.string.autoclick_counters_empty_desc)
                    setTextColor(themedContext.getColor(R.color.md_theme_onSurfaceVariant))
                    textSize = 12f
                    gravity = Gravity.CENTER
                    setPadding(0, dp(4), 0, 0)
                }
            )
            container.addView(card)
            return
        }

        counters.forEach { counterRef ->
            val eventNames = counterRef.usages.map { it.eventName }.distinct().joinToString(", ")
            val firstSite = counterRef.usages.firstOrNull()
            val subtitle = buildString {
                append(
                    appContext.getString(
                        R.string.autoclick_counters_usage_meta,
                        counterRef.usages.size,
                        eventNames
                    )
                )
                if (firstSite != null) {
                    append(" • ")
                    append(firstSite.summary)
                }
            }
            container.addView(
                buildChoiceRow(
                    iconRes = R.drawable.ic_outline_format_list_numbered,
                    title = counterRef.counterName,
                    subtitle = subtitle
                ) {
                    val site = firstSite ?: return@buildChoiceRow
                    when {
                        !site.conditionId.isNullOrBlank() -> navigateTo(
                            PanelPage.TriggerDetail(
                                eventId = site.eventId,
                                conditionId = site.conditionId,
                                returnToEventDetail = true
                            )
                        )
                        !site.actionId.isNullOrBlank() -> navigateTo(
                            PanelPage.ActionDetail(
                                eventId = site.eventId,
                                actionId = site.actionId
                            )
                        )
                        else -> navigateTo(PanelPage.EventDetail(site.eventId))
                    }
                }
            )
        }
    }

    // ---------------------------------------------------------------------------------------------
    // Trigger Detail (Image, Timer, Counter, Broadcast)
    // ---------------------------------------------------------------------------------------------

    private fun renderTriggerDetail(
        container: LinearLayout,
        titleTv: MaterialTextView,
        eventId: String,
        conditionId: String,
        returnToEventDetail: Boolean
    ) {
        container.removeAllViews()
        val cond = scenario?.events?.firstOrNull { it.id == eventId }
            ?.conditions?.firstOrNull { it.id == conditionId } ?: run {
            navigateTo(if (returnToEventDetail) PanelPage.EventDetail(eventId) else PanelPage.Overview)
            return
        }

        val goBackTarget = {
            if (returnToEventDetail) {
                navigateTo(PanelPage.EventDetail(eventId))
            } else {
                navigateTo(PanelPage.Overview)
            }
        }

        when (cond) {
            is SmartCondition.ImageCondition -> {
                titleTv.setText(R.string.autoclick_cond_image)
                val etName = addTextInput(
                    container,
                    appContext.getString(R.string.autoclick_field_name),
                    cond.name,
                    numeric = false
                )

                val thumbBmp = if (cond.templatePath.isNotBlank() && File(cond.templatePath).isFile) {
                    runCatching { BitmapFactory.decodeFile(cond.templatePath) }.getOrNull()
                } else null
                if (thumbBmp != null) {
                    val previewCard = LinearLayout(themedContext).apply {
                        orientation = LinearLayout.HORIZONTAL
                        gravity = Gravity.CENTER_VERTICAL
                        setBackgroundResource(R.drawable.bg_glass_tile)
                        setPadding(dp(10), dp(8), dp(10), dp(8))
                        layoutParams = LinearLayout.LayoutParams(
                            LinearLayout.LayoutParams.MATCH_PARENT,
                            LinearLayout.LayoutParams.WRAP_CONTENT
                        ).apply { bottomMargin = dp(10) }
                    }
                    val ivThumb = ImageView(themedContext).apply {
                        setImageBitmap(thumbBmp)
                        scaleType = ImageView.ScaleType.FIT_CENTER
                        layoutParams = LinearLayout.LayoutParams(dp(48), dp(48)).apply { marginEnd = dp(10) }
                    }
                    val tvTpl = MaterialTextView(themedContext).apply {
                        text = appContext.getString(R.string.autoclick_template_captured, cond.width, cond.height)
                        setTextColor(themedContext.getColor(R.color.md_theme_onSurface))
                        textSize = 13f
                    }
                    previewCard.addView(ivThumb)
                    previewCard.addView(tvTpl)
                    container.addView(previewCard)
                } else {
                    container.addView(buildEmptyHint(appContext.getString(R.string.autoclick_template_missing)))
                }

                val tvThresh = MaterialTextView(themedContext).apply {
                    setTextAppearance(R.style.TextAppearance_SanctumTower_LabelMedium)
                    text = appContext.getString(R.string.autoclick_threshold_label, cond.thresholdPercent)
                    setTextColor(themedContext.getColor(R.color.md_theme_onSurface))
                    textSize = 13f
                }
                container.addView(tvThresh)

                val threshSlider = Slider(themedContext).apply {
                    valueFrom = 50f
                    valueTo = 99f
                    stepSize = 1f
                    value = cond.thresholdPercent.coerceIn(50, 99).toFloat()
                    thumbTintList = ColorStateList.valueOf(themedContext.getColor(R.color.color_sanctum_halo))
                    trackActiveTintList = ColorStateList.valueOf(themedContext.getColor(R.color.color_sanctum_halo))
                    trackInactiveTintList = ColorStateList.valueOf(themedContext.getColor(R.color.md_theme_outlineVariant))
                    addOnChangeListener { _, v, _ ->
                        tvThresh.text = appContext.getString(R.string.autoclick_threshold_label, v.toInt())
                    }
                }
                container.addView(threshSlider)

                val tvMode = MaterialTextView(themedContext).apply {
                    setTextAppearance(R.style.TextAppearance_SanctumTower_LabelMedium)
                    text = appContext.getString(R.string.autoclick_detection_mode_label)
                    setTextColor(themedContext.getColor(R.color.md_theme_onSurfaceVariant))
                    textSize = 12f
                    setPadding(0, dp(4), 0, dp(2))
                }
                container.addView(tvMode)

                val rgMode = RadioGroup(themedContext).apply { orientation = RadioGroup.VERTICAL }
                val rbWhole = createThemedRadio(appContext.getString(R.string.autoclick_area_whole))
                val rbInArea = createThemedRadio(appContext.getString(R.string.autoclick_area_in_area))
                val rbExact = createThemedRadio(appContext.getString(R.string.autoclick_area_exact))
                rgMode.addView(rbWhole)
                rgMode.addView(rbInArea)
                rgMode.addView(rbExact)
                when (cond.detectionAreaMode) {
                    DetectionAreaMode.WHOLE_SCREEN -> rbWhole.isChecked = true
                    DetectionAreaMode.IN_AREA -> rbInArea.isChecked = true
                    DetectionAreaMode.EXACT -> rbExact.isChecked = true
                }
                container.addView(rgMode)

                val swVisible = MaterialSwitch(themedContext).apply {
                    text = appContext.getString(R.string.autoclick_must_be_detected)
                    isChecked = cond.shouldBeDetected
                    setTextColor(themedContext.getColor(R.color.md_theme_onSurface))
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    ).apply { topMargin = dp(4); bottomMargin = dp(8) }
                }
                container.addView(swVisible)

                fun buildUpdatedImageCond(): SmartCondition.ImageCondition {
                    val latest = scenario?.events?.firstOrNull { it.id == eventId }
                        ?.conditions?.filterIsInstance<SmartCondition.ImageCondition>()
                        ?.firstOrNull { it.id == conditionId } ?: cond
                    val areaMode = when (rgMode.checkedRadioButtonId) {
                        rbInArea.id -> DetectionAreaMode.IN_AREA
                        rbExact.id -> DetectionAreaMode.EXACT
                        else -> DetectionAreaMode.WHOLE_SCREEN
                    }
                    return latest.copy(
                        name = etName.text?.toString()?.trim().orEmpty().ifEmpty { cond.name },
                        thresholdPercent = threshSlider.value.toInt(),
                        detectionAreaMode = areaMode,
                        shouldBeDetected = swVisible.isChecked
                    )
                }

                val tryRes = if (lastTryConditionId == cond.id) lastTryResult else null
                if (tryRes != null) {
                    val resultCard = LinearLayout(themedContext).apply {
                        orientation = LinearLayout.VERTICAL
                        setBackgroundResource(R.drawable.bg_glass_tile)
                        setPadding(dp(10), dp(8), dp(10), dp(8))
                        layoutParams = LinearLayout.LayoutParams(
                            LinearLayout.LayoutParams.MATCH_PARENT,
                            LinearLayout.LayoutParams.WRAP_CONTENT
                        ).apply { bottomMargin = dp(6) }
                    }
                    val tvResult = MaterialTextView(themedContext).apply {
                        val err = tryRes.errorMessage
                        text = when {
                            err != null -> err
                            tryRes.matched -> appContext.getString(
                                R.string.autoclick_try_matched,
                                tryRes.bestConfidencePercent,
                                tryRes.thresholdPercent
                            )
                            else -> appContext.getString(
                                R.string.autoclick_try_not_found,
                                tryRes.bestConfidencePercent,
                                tryRes.thresholdPercent
                            )
                        }
                        setTextColor(
                            themedContext.getColor(
                                when {
                                    tryRes.errorMessage != null -> R.color.md_theme_error
                                    tryRes.matched -> R.color.color_debloat_safe
                                    else -> R.color.md_theme_error
                                }
                            )
                        )
                        textSize = 13f
                    }
                    resultCard.addView(tvResult)

                    val suggested = tryRes.suggestedThresholdPercent
                    if (suggested != null) {
                        val tvSuggest = MaterialTextView(themedContext).apply {
                            text = appContext.getString(
                                R.string.autoclick_try_suggest_threshold,
                                tryRes.bestConfidencePercent,
                                suggested
                            )
                            setTextColor(themedContext.getColor(R.color.color_tracker_badge_text))
                            textSize = 12f
                            setPadding(0, dp(3), 0, 0)
                        }
                        resultCard.addView(tvSuggest)
                    }
                    if (!tryRes.shouldBeDetected && tryRes.errorMessage == null) {
                        val tvInverted = MaterialTextView(themedContext).apply {
                            text = appContext.getString(R.string.autoclick_try_inverted_note)
                            setTextColor(themedContext.getColor(R.color.md_theme_onSurfaceVariant))
                            textSize = 11f
                            setPadding(0, dp(3), 0, 0)
                        }
                        resultCard.addView(tvInverted)
                    }
                    container.addView(resultCard)
                }

                val btnTryCondition = createOutlinedActionButton(appContext.getString(R.string.autoclick_try_condition))
                val btnCapture = createOutlinedActionButton(appContext.getString(R.string.autoclick_capture_template))
                val btnPickArea = createOutlinedActionButton(appContext.getString(R.string.autoclick_neural_select_area))
                val btnSave = createPrimaryHaloButton(appContext.getString(R.string.autoclick_save))

                btnTryCondition.setOnClickListener {
                    val updated = buildUpdatedImageCond()
                    replaceCondition(eventId, updated)
                    val qualityPx = scenario?.detectionQualityPx ?: 1200
                    closeHologramPanelImmediate()
                    setTemporarilyVisible(false)
                    mainHandler.postDelayed({
                        onTryImageCondition(updated, qualityPx) { res ->
                            mainHandler.post {
                                setTemporarilyVisible(true)
                                lastTryConditionId = updated.id
                                lastTryResult = res
                                val rect = res.matchedRect
                                if (res.matched && rect != null) {
                                    val condLabel = updated.name.ifBlank {
                                        appContext.getString(R.string.autoclick_cond_image)
                                    }
                                    val badge = appContext.getString(
                                        R.string.autoclick_try_highlight_badge,
                                        condLabel,
                                        res.bestConfidencePercent
                                    )
                                    onShowMatchHighlight(rect, badge) {
                                        openHologramPanel(
                                            PanelPage.TriggerDetail(eventId, updated.id, returnToEventDetail),
                                            skipOpenAnim = true
                                        )
                                    }
                                } else {
                                    openHologramPanel(
                                        PanelPage.TriggerDetail(eventId, updated.id, returnToEventDetail),
                                        skipOpenAnim = true
                                    )
                                }
                            }
                        }
                    }, 140L)
                }
                btnCapture.setOnClickListener {
                    val updated = buildUpdatedImageCond()
                    replaceCondition(eventId, updated)
                    launchCaptureForCondition(eventId, updated, returnToEventDetail)
                }
                btnPickArea.setOnClickListener {
                    val updated = buildUpdatedImageCond()
                    replaceCondition(eventId, updated)
                    launchAreaPickerForCondition(eventId, updated, returnToEventDetail)
                }
                btnSave.setOnClickListener {
                    replaceCondition(eventId, buildUpdatedImageCond())
                    goBackTarget()
                }

                container.addView(btnTryCondition)
                container.addView(btnCapture)
                container.addView(btnPickArea)
                container.addView(btnSave)
            }

            is SmartCondition.TimerCondition -> {
                titleTv.setText(R.string.autoclick_cond_timer)
                val etName = addTextInput(
                    container,
                    appContext.getString(R.string.autoclick_field_name),
                    cond.name,
                    numeric = false
                )
                val etDur = addTextInput(
                    container,
                    appContext.getString(R.string.autoclick_neural_timer_duration_hint),
                    cond.durationMs.toString(),
                    numeric = true
                )
                val swRestart = MaterialSwitch(themedContext).apply {
                    text = appContext.getString(R.string.autoclick_neural_timer_restart)
                    isChecked = cond.restartWhenMatched
                    setTextColor(themedContext.getColor(R.color.md_theme_onSurface))
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    ).apply { bottomMargin = dp(8) }
                }
                container.addView(swRestart)

                val btnSave = createPrimaryHaloButton(appContext.getString(R.string.autoclick_save))
                btnSave.setOnClickListener {
                    replaceCondition(
                        eventId,
                        cond.copy(
                            name = etName.text?.toString()?.trim().orEmpty().ifEmpty { cond.name },
                            durationMs = etDur.text?.toString()?.toLongOrNull()?.coerceAtLeast(100L)
                                ?: cond.durationMs,
                            restartWhenMatched = swRestart.isChecked
                        )
                    )
                    goBackTarget()
                }
                container.addView(btnSave)
            }

            is SmartCondition.CounterCondition -> {
                titleTv.setText(R.string.autoclick_cond_counter)
                val (tilCounter, etCounter) = addTextInputWithLayout(
                    container,
                    appContext.getString(R.string.autoclick_counter_name_hint),
                    cond.counterName,
                    numeric = false
                )
                attachInlineCounterPicker(container, appContext.getString(R.string.autoclick_counter_pick_btn)) { picked ->
                    tilCounter.error = null
                    etCounter.setText(picked)
                    etCounter.setSelection(picked.length)
                }
                val rgCmp = RadioGroup(themedContext).apply { orientation = RadioGroup.VERTICAL }
                val radios = CounterComparison.entries.map { cmp ->
                    createThemedRadio("${cmp.symbol()} (${cmp.name})").apply {
                        tag = cmp
                        isChecked = cmp == cond.comparison
                    }.also { rgCmp.addView(it) }
                }
                container.addView(rgCmp)
                val etVal = addTextInput(
                    container,
                    appContext.getString(R.string.autoclick_counter_value_hint),
                    cond.value.toString(),
                    numeric = true,
                    signed = true
                )
                val btnSave = createPrimaryHaloButton(appContext.getString(R.string.autoclick_save))
                btnSave.setOnClickListener {
                    val counterName = etCounter.text?.toString()?.trim().orEmpty()
                    if (counterName.isEmpty()) {
                        tilCounter.error = appContext.getString(R.string.autoclick_field_required)
                        return@setOnClickListener
                    }
                    tilCounter.error = null
                    val pickedCmp = radios.firstOrNull { it.id == rgCmp.checkedRadioButtonId }
                        ?.tag as? CounterComparison ?: cond.comparison
                    replaceCondition(
                        eventId,
                        cond.copy(
                            counterName = counterName,
                            comparison = pickedCmp,
                            value = etVal.text?.toString()?.toIntOrNull() ?: cond.value
                        )
                    )
                    goBackTarget()
                }
                container.addView(btnSave)
            }

            is SmartCondition.BroadcastCondition -> {
                titleTv.setText(R.string.autoclick_cond_broadcast)
                val etName = addTextInput(
                    container,
                    appContext.getString(R.string.autoclick_field_name),
                    cond.name,
                    numeric = false
                )
                val etAction = addTextInput(
                    container,
                    appContext.getString(R.string.autoclick_broadcast_action_hint),
                    cond.action,
                    numeric = false
                )
                val btnSave = createPrimaryHaloButton(appContext.getString(R.string.autoclick_save))
                btnSave.setOnClickListener {
                    replaceCondition(
                        eventId,
                        cond.copy(
                            name = etName.text?.toString()?.trim().orEmpty().ifEmpty { cond.name },
                            action = etAction.text?.toString()?.trim().orEmpty()
                        )
                    )
                    goBackTarget()
                }
                container.addView(btnSave)
            }
        }
    }

    // ---------------------------------------------------------------------------------------------
    // Action Detail (Click, Swipe, Pause, Counter Op, Flow Control, Intent)
    // ---------------------------------------------------------------------------------------------

    private fun renderActionDetail(
        container: LinearLayout,
        titleTv: MaterialTextView,
        eventId: String,
        actionId: String
    ) {
        container.removeAllViews()
        val sc = scenario ?: return
        val act = sc.events.firstOrNull { it.id == eventId }
            ?.actions?.firstOrNull { it.id == actionId } ?: run {
            navigateTo(PanelPage.EventDetail(eventId))
            return
        }

        when (act) {
            is SmartAction.ClickAction -> {
                titleTv.setText(R.string.autoclick_act_click)
                val swDetected = MaterialSwitch(themedContext).apply {
                    text = appContext.getString(R.string.autoclick_click_on_detected)
                    isChecked = act.clickOnDetected
                    setTextColor(themedContext.getColor(R.color.md_theme_onSurface))
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    ).apply { bottomMargin = dp(8) }
                }
                container.addView(swDetected)

                val etX = addTextInput(
                    container,
                    appContext.getString(R.string.autoclick_dumb_coord_x),
                    act.x.toString(),
                    numeric = true
                )
                val etY = addTextInput(
                    container,
                    appContext.getString(R.string.autoclick_dumb_coord_y),
                    act.y.toString(),
                    numeric = true
                )
                val etDur = addTextInput(
                    container,
                    appContext.getString(R.string.autoclick_dumb_click_press_hint),
                    act.pressDurationMs.toString(),
                    numeric = true
                )

                fun syncCoordFields(detected: Boolean) {
                    etX.isEnabled = !detected
                    etY.isEnabled = !detected
                }
                syncCoordFields(act.clickOnDetected)
                swDetected.setOnCheckedChangeListener { _, checked -> syncCoordFields(checked) }

                fun collectClick(): SmartAction.ClickAction = act.copy(
                    clickOnDetected = swDetected.isChecked,
                    x = etX.text?.toString()?.toIntOrNull()?.coerceAtLeast(0) ?: act.x,
                    y = etY.text?.toString()?.toIntOrNull()?.coerceAtLeast(0) ?: act.y,
                    pressDurationMs = etDur.text?.toString()?.toLongOrNull()?.coerceIn(1L, 59_999L)
                        ?: act.pressDurationMs
                )

                val btnPick = createOutlinedActionButton(appContext.getString(R.string.autoclick_pick_on_screen))
                btnPick.setOnClickListener {
                    val updated = collectClick()
                    replaceAction(eventId, updated)
                    launchPointPickerForAction(eventId, updated)
                }
                val btnSave = createPrimaryHaloButton(appContext.getString(R.string.autoclick_save))
                btnSave.setOnClickListener {
                    replaceAction(eventId, collectClick())
                    navigateTo(PanelPage.EventDetail(eventId))
                }
                container.addView(btnPick)
                container.addView(btnSave)
            }

            is SmartAction.SwipeAction -> {
                titleTv.setText(R.string.autoclick_act_swipe)
                val etFx = addTextInput(
                    container,
                    appContext.getString(R.string.autoclick_dumb_from_x),
                    act.fromX.toString(),
                    numeric = true
                )
                val etFy = addTextInput(
                    container,
                    appContext.getString(R.string.autoclick_dumb_from_y),
                    act.fromY.toString(),
                    numeric = true
                )
                val etTx = addTextInput(
                    container,
                    appContext.getString(R.string.autoclick_dumb_to_x),
                    act.toX.toString(),
                    numeric = true
                )
                val etTy = addTextInput(
                    container,
                    appContext.getString(R.string.autoclick_dumb_to_y),
                    act.toY.toString(),
                    numeric = true
                )
                val etDur = addTextInput(
                    container,
                    appContext.getString(R.string.autoclick_dumb_swipe_duration_hint),
                    act.swipeDurationMs.toString(),
                    numeric = true
                )

                fun collectSwipe(): SmartAction.SwipeAction = act.copy(
                    fromX = etFx.text?.toString()?.toIntOrNull()?.coerceAtLeast(0) ?: act.fromX,
                    fromY = etFy.text?.toString()?.toIntOrNull()?.coerceAtLeast(0) ?: act.fromY,
                    toX = etTx.text?.toString()?.toIntOrNull()?.coerceAtLeast(0) ?: act.toX,
                    toY = etTy.text?.toString()?.toIntOrNull()?.coerceAtLeast(0) ?: act.toY,
                    swipeDurationMs = etDur.text?.toString()?.toLongOrNull()?.coerceIn(1L, 59_999L)
                        ?: act.swipeDurationMs
                )

                val btnPick = createOutlinedActionButton(appContext.getString(R.string.autoclick_pick_on_screen))
                btnPick.setOnClickListener {
                    val updated = collectSwipe()
                    replaceAction(eventId, updated)
                    launchSwipePickerForAction(eventId, updated)
                }
                val btnSave = createPrimaryHaloButton(appContext.getString(R.string.autoclick_save))
                btnSave.setOnClickListener {
                    replaceAction(eventId, collectSwipe())
                    navigateTo(PanelPage.EventDetail(eventId))
                }
                container.addView(btnPick)
                container.addView(btnSave)
            }

            is SmartAction.PauseAction -> {
                titleTv.setText(R.string.autoclick_act_pause)
                val etDur = addTextInput(
                    container,
                    appContext.getString(R.string.autoclick_dumb_wait_duration_hint),
                    act.pauseDurationMs.toString(),
                    numeric = true
                )
                val btnSave = createPrimaryHaloButton(appContext.getString(R.string.autoclick_save))
                btnSave.setOnClickListener {
                    replaceAction(
                        eventId,
                        act.copy(
                            pauseDurationMs = etDur.text?.toString()?.toLongOrNull()?.coerceIn(1L, 3_600_000L)
                                ?: act.pauseDurationMs
                        )
                    )
                    navigateTo(PanelPage.EventDetail(eventId))
                }
                container.addView(btnSave)
            }

            is SmartAction.CounterOperationAction -> {
                titleTv.setText(R.string.autoclick_act_counter)
                val (tilCounterName, etCounterName) = addTextInputWithLayout(
                    container,
                    appContext.getString(R.string.autoclick_counter_name_hint),
                    act.counterName,
                    numeric = false
                )
                attachInlineCounterPicker(
                    container,
                    appContext.getString(R.string.autoclick_counter_pick_btn)
                ) { picked ->
                    tilCounterName.error = null
                    etCounterName.setText(picked)
                    etCounterName.setSelection(picked.length)
                }

                val rgOp = RadioGroup(themedContext).apply { orientation = RadioGroup.HORIZONTAL }
                val opRadios = CounterOpType.entries.map { op ->
                    createThemedRadio(op.name).apply {
                        tag = op
                        isChecked = op == act.operation
                    }.also { rgOp.addView(it) }
                }
                container.addView(rgOp)

                var useCounterRef = !act.valueCounterName.isNullOrBlank()
                val modeRow = LinearLayout(themedContext).apply {
                    orientation = LinearLayout.HORIZONTAL
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    ).apply { topMargin = dp(6); bottomMargin = dp(8) }
                }
                val btnModeNum = createOutlinedSmallButton(appContext.getString(R.string.autoclick_counter_val_literal))
                val btnModeRef = createOutlinedSmallButton(appContext.getString(R.string.autoclick_counter_val_ref))
                modeRow.addView(btnModeNum, LinearLayout.LayoutParams(0, dp(34), 1f).apply { marginEnd = dp(6) })
                modeRow.addView(btnModeRef, LinearLayout.LayoutParams(0, dp(34), 1f))
                container.addView(modeRow)

                val (tilValLiteral, etValLiteral) = addTextInputWithLayout(
                    container,
                    appContext.getString(R.string.autoclick_counter_value_hint),
                    act.value.toString(),
                    numeric = true,
                    signed = true
                )
                val (tilValRef, etValRef) = addTextInputWithLayout(
                    container,
                    appContext.getString(R.string.autoclick_counter_val_ref_hint),
                    act.valueCounterName.orEmpty(),
                    numeric = false
                )
                val refPickerGroup = LinearLayout(themedContext).apply { orientation = LinearLayout.VERTICAL }
                attachInlineCounterPicker(
                    refPickerGroup,
                    appContext.getString(R.string.autoclick_counter_pick_btn)
                ) { picked ->
                    tilValRef.error = null
                    etValRef.setText(picked)
                    etValRef.setSelection(picked.length)
                }
                container.addView(refPickerGroup)

                fun syncOperandMode() {
                    styleSegmentedButton(btnModeNum, !useCounterRef)
                    styleSegmentedButton(btnModeRef, useCounterRef)
                    tilValLiteral.visibility = if (!useCounterRef) View.VISIBLE else View.GONE
                    tilValRef.visibility = if (useCounterRef) View.VISIBLE else View.GONE
                    refPickerGroup.visibility = if (useCounterRef) View.VISIBLE else View.GONE
                    if (!useCounterRef) tilValRef.error = null
                }
                syncOperandMode()
                btnModeNum.setOnClickListener {
                    useCounterRef = false
                    syncOperandMode()
                }
                btnModeRef.setOnClickListener {
                    useCounterRef = true
                    syncOperandMode()
                }

                val btnSave = createPrimaryHaloButton(appContext.getString(R.string.autoclick_save))
                btnSave.setOnClickListener {
                    val counterName = etCounterName.text?.toString()?.trim().orEmpty()
                    if (counterName.isEmpty()) {
                        tilCounterName.error = appContext.getString(R.string.autoclick_field_required)
                        return@setOnClickListener
                    }
                    tilCounterName.error = null

                    val refName = if (useCounterRef) {
                        val r = etValRef.text?.toString()?.trim().orEmpty()
                        if (r.isEmpty()) {
                            tilValRef.error = appContext.getString(R.string.autoclick_field_required)
                            return@setOnClickListener
                        }
                        tilValRef.error = null
                        r
                    } else null

                    val pickedOp = opRadios.firstOrNull { it.id == rgOp.checkedRadioButtonId }
                        ?.tag as? CounterOpType ?: act.operation
                    replaceAction(
                        eventId,
                        act.copy(
                            counterName = counterName,
                            operation = pickedOp,
                            value = etValLiteral.text?.toString()?.toIntOrNull() ?: act.value,
                            valueCounterName = refName
                        )
                    )
                    navigateTo(PanelPage.EventDetail(eventId))
                }
                container.addView(btnSave)
            }

            is SmartAction.ToggleEventAction -> {
                titleTv.setText(R.string.autoclick_act_toggle_event)
                val swStop = MaterialSwitch(themedContext).apply {
                    text = appContext.getString(R.string.autoclick_step_stop_scenario)
                    isChecked = act.stopScenario
                    setTextColor(themedContext.getColor(R.color.md_theme_onSurface))
                }
                container.addView(swStop)

                val selectedMap = LinkedHashMap<String, EventToggleType>().apply {
                    act.effectiveChanges().forEach { put(it.targetEventId, it.toggleType) }
                }
                var changeAll = act.toggleAll
                var changeAllType = act.toggleAllType

                val swChangeAll = MaterialSwitch(themedContext).apply {
                    text = appContext.getString(R.string.autoclick_toggle_change_all)
                    isChecked = changeAll
                    setTextColor(themedContext.getColor(R.color.md_theme_onSurface))
                }
                container.addView(swChangeAll)

                val allTypesRow = LinearLayout(themedContext).apply {
                    orientation = LinearLayout.HORIZONTAL
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    ).apply { bottomMargin = dp(8) }
                }
                val btnAllEnable = createOutlinedSmallButton(appContext.getString(R.string.autoclick_toggle_enable_btn))
                val btnAllToggle = createOutlinedSmallButton(appContext.getString(R.string.autoclick_toggle_toggle_btn))
                val btnAllDisable = createOutlinedSmallButton(appContext.getString(R.string.autoclick_toggle_disable_btn))
                allTypesRow.addView(btnAllEnable, LinearLayout.LayoutParams(0, dp(34), 1f).apply { marginEnd = dp(4) })
                allTypesRow.addView(btnAllToggle, LinearLayout.LayoutParams(0, dp(34), 1f).apply { marginEnd = dp(4) })
                allTypesRow.addView(btnAllDisable, LinearLayout.LayoutParams(0, dp(34), 1f))
                container.addView(allTypesRow)

                val tvEmpty = MaterialTextView(themedContext).apply {
                    text = appContext.getString(R.string.autoclick_toggle_empty)
                    setBackgroundResource(R.drawable.bg_glass_warning_card)
                    setTextColor(themedContext.getColor(R.color.md_theme_error))
                    textSize = 12f
                    setPadding(dp(10), dp(8), dp(10), dp(8))
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    ).apply { bottomMargin = dp(8) }
                }
                container.addView(tvEmpty)

                val tvHeader = MaterialTextView(themedContext).apply {
                    setTextAppearance(R.style.TextAppearance_SanctumTower_TitleSmall)
                    setTextColor(themedContext.getColor(R.color.md_theme_onSurfaceVariant))
                    textSize = 12f
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    ).apply { bottomMargin = dp(4) }
                }
                container.addView(tvHeader)

                val eventsContainer = LinearLayout(themedContext).apply { orientation = LinearLayout.VERTICAL }
                container.addView(eventsContainer)

                fun rebuildToggleUi() {
                    swChangeAll.isEnabled = !swStop.isChecked
                    allTypesRow.visibility = if (!swStop.isChecked && changeAll) View.VISIBLE else View.GONE
                    styleSegmentedButton(btnAllEnable, changeAllType == EventToggleType.ENABLE)
                    styleSegmentedButton(btnAllToggle, changeAllType == EventToggleType.TOGGLE)
                    styleSegmentedButton(btnAllDisable, changeAllType == EventToggleType.DISABLE)
                    tvEmpty.visibility = if (!swStop.isChecked && selectedMap.isEmpty()) View.VISIBLE else View.GONE
                    tvHeader.text = appContext.getString(R.string.autoclick_toggle_events_label, selectedMap.size)
                    eventsContainer.visibility = if (swStop.isChecked) View.GONE else View.VISIBLE

                    eventsContainer.removeAllViews()
                    sc.events.forEach { evItem ->
                        val isSelected = selectedMap.containsKey(evItem.id)
                        val rowType = if (changeAll) changeAllType else (selectedMap[evItem.id] ?: EventToggleType.TOGGLE)
                        val row = LinearLayout(themedContext).apply {
                            orientation = LinearLayout.HORIZONTAL
                            gravity = Gravity.CENTER_VERTICAL
                            setBackgroundResource(R.drawable.bg_glass_tile)
                            setPadding(dp(8), dp(6), dp(8), dp(6))
                            layoutParams = LinearLayout.LayoutParams(
                                LinearLayout.LayoutParams.MATCH_PARENT,
                                LinearLayout.LayoutParams.WRAP_CONTENT
                            ).apply { bottomMargin = dp(4) }
                        }
                        val cb = MaterialCheckBox(themedContext).apply {
                            text = evItem.name
                            setTextColor(themedContext.getColor(R.color.md_theme_onSurface))
                            isChecked = isSelected
                            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                            setOnCheckedChangeListener { _, checked ->
                                if (checked) {
                                    selectedMap[evItem.id] = if (changeAll) changeAllType else EventToggleType.TOGGLE
                                } else {
                                    selectedMap.remove(evItem.id)
                                }
                                rebuildToggleUi()
                            }
                        }
                        row.addView(cb)

                        val btnType = createOutlinedSmallButton(rowType.symbol()).apply {
                            setTextColor(themedContext.getColor(R.color.color_sanctum_halo))
                            strokeColor = ColorStateList.valueOf(themedContext.getColor(R.color.color_glass_border))
                            isEnabled = isSelected && !changeAll
                            alpha = if (isSelected) 1f else 0.35f
                            setOnClickListener {
                                val next = when (selectedMap[evItem.id] ?: EventToggleType.TOGGLE) {
                                    EventToggleType.ENABLE -> EventToggleType.TOGGLE
                                    EventToggleType.TOGGLE -> EventToggleType.DISABLE
                                    EventToggleType.DISABLE -> EventToggleType.ENABLE
                                }
                                selectedMap[evItem.id] = next
                                rebuildToggleUi()
                            }
                        }
                        row.addView(btnType, LinearLayout.LayoutParams(dp(44), dp(32)))
                        eventsContainer.addView(row)
                    }
                }

                btnAllEnable.setOnClickListener { changeAllType = EventToggleType.ENABLE; rebuildToggleUi() }
                btnAllToggle.setOnClickListener { changeAllType = EventToggleType.TOGGLE; rebuildToggleUi() }
                btnAllDisable.setOnClickListener { changeAllType = EventToggleType.DISABLE; rebuildToggleUi() }
                swChangeAll.setOnCheckedChangeListener { _, checked ->
                    changeAll = checked
                    rebuildToggleUi()
                }
                swStop.setOnCheckedChangeListener { _, _ -> rebuildToggleUi() }
                rebuildToggleUi()

                val btnSave = createPrimaryHaloButton(appContext.getString(R.string.autoclick_save))
                btnSave.setOnClickListener {
                    val newChanges = selectedMap.entries.map { (id, type) ->
                        EventToggleChange(
                            targetEventId = id,
                            toggleType = if (changeAll) changeAllType else type
                        )
                    }
                    replaceAction(
                        eventId,
                        act.copy(
                            targetEventId = newChanges.firstOrNull()?.targetEventId.orEmpty(),
                            toggleType = newChanges.firstOrNull()?.toggleType ?: changeAllType,
                            stopScenario = swStop.isChecked,
                            toggleAll = changeAll,
                            toggleAllType = changeAllType,
                            changes = newChanges
                        )
                    )
                    navigateTo(PanelPage.EventDetail(eventId))
                }
                container.addView(btnSave)
            }

            is SmartAction.IntentAction -> {
                titleTv.setText(R.string.autoclick_act_intent)
                val etName = addTextInput(
                    container,
                    appContext.getString(R.string.autoclick_field_name),
                    act.name,
                    numeric = false
                )

                val simplePane = LinearLayout(themedContext).apply { orientation = LinearLayout.VERTICAL }
                val advancedPane = LinearLayout(themedContext).apply {
                    orientation = LinearLayout.VERTICAL
                    visibility = View.GONE
                }
                container.addView(simplePane)
                container.addView(advancedPane)

                // Simple Pane
                var isBroadcastMode = act.isBroadcast
                simplePane.addView(
                    MaterialTextView(themedContext).apply {
                        setTextAppearance(R.style.TextAppearance_SanctumTower_LabelMedium)
                        text = appContext.getString(R.string.autoclick_intent_type_label)
                        setTextColor(themedContext.getColor(R.color.md_theme_onSurfaceVariant))
                        textSize = 12f
                    }
                )
                val typeRow = LinearLayout(themedContext).apply {
                    orientation = LinearLayout.HORIZONTAL
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    ).apply { topMargin = dp(4); bottomMargin = dp(8) }
                }
                val btnTypeActivity = createOutlinedSmallButton(appContext.getString(R.string.autoclick_intent_type_activity))
                val btnTypeBroadcast = createOutlinedSmallButton(appContext.getString(R.string.autoclick_intent_type_broadcast))
                typeRow.addView(btnTypeActivity, LinearLayout.LayoutParams(0, dp(34), 1f).apply { marginEnd = dp(6) })
                typeRow.addView(btnTypeBroadcast, LinearLayout.LayoutParams(0, dp(34), 1f))
                simplePane.addView(typeRow)

                val (tilAction, etAction) = addTextInputWithLayout(
                    simplePane,
                    appContext.getString(R.string.autoclick_intent_action_required_hint),
                    act.action,
                    numeric = false
                )
                val initialComp = if (act.packageName.isNotBlank() && act.className.isNotBlank()) {
                    "${act.packageName}/${act.className}"
                } else {
                    act.packageName
                }
                val (tilComp, etComp) = addTextInputWithLayout(
                    simplePane,
                    appContext.getString(R.string.autoclick_intent_component_hint),
                    initialComp,
                    numeric = false
                )

                val btnPickApp = createOutlinedActionButton(appContext.getString(R.string.autoclick_intent_component_pick))
                val appPickerCard = LinearLayout(themedContext).apply {
                    orientation = LinearLayout.VERTICAL
                    setBackgroundResource(R.drawable.bg_glass_tile)
                    setPadding(dp(8), dp(8), dp(8), dp(8))
                    visibility = View.GONE
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    ).apply { topMargin = dp(6); bottomMargin = dp(6) }
                }
                simplePane.addView(btnPickApp)
                simplePane.addView(appPickerCard)

                var appPickerOpen = false
                fun rebuildAppPicker() {
                    appPickerCard.removeAllViews()
                    if (!appPickerOpen) {
                        appPickerCard.visibility = View.GONE
                        return
                    }
                    appPickerCard.visibility = View.VISIBLE
                    val pm = appContext.packageManager
                    val resolved = runCatching {
                        pm.queryIntentActivities(
                            Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER),
                            PackageManager.MATCH_ALL
                        )
                    }.getOrDefault(emptyList())
                        .sortedBy { it.loadLabel(pm).toString().lowercase() }

                    val etAppFilter = addTextInput(
                        appPickerCard,
                        appContext.getString(R.string.autoclick_intent_component_picker_title),
                        "",
                        numeric = false
                    )
                    val appListContainer = LinearLayout(themedContext).apply { orientation = LinearLayout.VERTICAL }
                    appPickerCard.addView(appListContainer)

                    fun populateApps(q: String) {
                        appListContainer.removeAllViews()
                        val query = q.trim().lowercase()
                        val matches = resolved.filter {
                            if (query.isEmpty()) true
                            else {
                                it.loadLabel(pm).toString().lowercase().contains(query) ||
                                    it.activityInfo.packageName.lowercase().contains(query)
                            }
                        }.take(30)
                        matches.forEach { info ->
                            val label = info.loadLabel(pm).toString()
                            val pkg = info.activityInfo.packageName
                            val cls = info.activityInfo.name
                            appListContainer.addView(
                                buildChoiceRow(
                                    iconRes = R.drawable.ic_outline_bolt,
                                    title = label,
                                    subtitle = "$pkg/$cls"
                                ) {
                                    tilComp.error = null
                                    etComp.setText("$pkg/$cls")
                                    if (etAction.text.isNullOrBlank()) {
                                        tilAction.error = null
                                        etAction.setText(Intent.ACTION_MAIN)
                                    }
                                    appPickerOpen = false
                                    rebuildAppPicker()
                                }
                            )
                        }
                    }
                    populateApps("")
                    etAppFilter.addTextChangedListener(object : TextWatcher {
                        override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
                        override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
                        override fun afterTextChanged(s: Editable?) { populateApps(s?.toString().orEmpty()) }
                    })
                }

                fun syncIntentTypeUi() {
                    styleSegmentedButton(btnTypeActivity, !isBroadcastMode)
                    styleSegmentedButton(btnTypeBroadcast, isBroadcastMode)
                    btnPickApp.visibility = if (!isBroadcastMode) View.VISIBLE else View.GONE
                    if (isBroadcastMode) {
                        tilComp.error = null
                        appPickerOpen = false
                        rebuildAppPicker()
                    }
                }
                syncIntentTypeUi()
                btnTypeActivity.setOnClickListener { isBroadcastMode = false; syncIntentTypeUi() }
                btnTypeBroadcast.setOnClickListener { isBroadcastMode = true; syncIntentTypeUi() }
                btnPickApp.setOnClickListener {
                    appPickerOpen = !appPickerOpen
                    rebuildAppPicker()
                }

                // Advanced Pane
                val (_, etFlags) = addTextInputWithLayout(
                    advancedPane,
                    appContext.getString(R.string.autoclick_intent_flags_hint),
                    act.flags.toString(),
                    numeric = true
                )
                val btnPickFlags = createOutlinedActionButton(appContext.getString(R.string.autoclick_intent_flags_pick))
                val flagsPickerCard = LinearLayout(themedContext).apply {
                    orientation = LinearLayout.VERTICAL
                    setBackgroundResource(R.drawable.bg_glass_tile)
                    setPadding(dp(8), dp(6), dp(8), dp(6))
                    visibility = View.GONE
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    ).apply { topMargin = dp(6); bottomMargin = dp(6) }
                }
                advancedPane.addView(btnPickFlags)
                advancedPane.addView(flagsPickerCard)

                var flagsOpen = false
                val flagEntries = listOf(
                    "FLAG_ACTIVITY_NEW_TASK" to Intent.FLAG_ACTIVITY_NEW_TASK,
                    "FLAG_ACTIVITY_CLEAR_TOP" to Intent.FLAG_ACTIVITY_CLEAR_TOP,
                    "FLAG_ACTIVITY_SINGLE_TOP" to Intent.FLAG_ACTIVITY_SINGLE_TOP,
                    "FLAG_ACTIVITY_CLEAR_TASK" to Intent.FLAG_ACTIVITY_CLEAR_TASK,
                    "FLAG_ACTIVITY_NO_HISTORY" to Intent.FLAG_ACTIVITY_NO_HISTORY,
                    "FLAG_ACTIVITY_NO_ANIMATION" to Intent.FLAG_ACTIVITY_NO_ANIMATION,
                    "FLAG_ACTIVITY_REORDER_TO_FRONT" to Intent.FLAG_ACTIVITY_REORDER_TO_FRONT,
                    "FLAG_RECEIVER_FOREGROUND" to Intent.FLAG_RECEIVER_FOREGROUND,
                    "FLAG_INCLUDE_STOPPED_PACKAGES" to Intent.FLAG_INCLUDE_STOPPED_PACKAGES
                )
                fun rebuildFlagsPicker() {
                    flagsPickerCard.removeAllViews()
                    if (!flagsOpen) {
                        flagsPickerCard.visibility = View.GONE
                        return
                    }
                    flagsPickerCard.visibility = View.VISIBLE
                    var mask = etFlags.text?.toString()?.toIntOrNull() ?: 0
                    flagEntries.forEach { (label, bit) ->
                        val cb = MaterialCheckBox(themedContext).apply {
                            text = label
                            setTextColor(themedContext.getColor(R.color.md_theme_onSurface))
                            isChecked = (mask and bit) == bit
                            setOnCheckedChangeListener { _, checked ->
                                mask = if (checked) (mask or bit) else (mask and bit.inv())
                                etFlags.setText(mask.toString())
                            }
                        }
                        flagsPickerCard.addView(cb)
                    }
                }
                btnPickFlags.setOnClickListener {
                    flagsOpen = !flagsOpen
                    rebuildFlagsPicker()
                }

                val extrasMap = LinkedHashMap<String, String>(act.extras)
                val tvExtrasHeader = MaterialTextView(themedContext).apply {
                    setTextAppearance(R.style.TextAppearance_SanctumTower_TitleSmall)
                    setTextColor(themedContext.getColor(R.color.md_theme_onSurface))
                    textSize = 13f
                    setPadding(0, dp(8), 0, dp(4))
                }
                advancedPane.addView(tvExtrasHeader)
                val extrasListContainer = LinearLayout(themedContext).apply { orientation = LinearLayout.VERTICAL }
                advancedPane.addView(extrasListContainer)

                fun renderExtrasList() {
                    tvExtrasHeader.text = appContext.getString(R.string.autoclick_intent_extras_label, extrasMap.size)
                    extrasListContainer.removeAllViews()
                    if (extrasMap.isEmpty()) {
                        extrasListContainer.addView(
                            buildEmptyHint(appContext.getString(R.string.autoclick_intent_extras_empty))
                        )
                    } else {
                        extrasMap.entries.toList().forEach { (k, v) ->
                            val row = LinearLayout(themedContext).apply {
                                orientation = LinearLayout.HORIZONTAL
                                gravity = Gravity.CENTER_VERTICAL
                                setBackgroundResource(R.drawable.bg_glass_tile)
                                setPadding(dp(10), dp(6), dp(6), dp(6))
                                layoutParams = LinearLayout.LayoutParams(
                                    LinearLayout.LayoutParams.MATCH_PARENT,
                                    LinearLayout.LayoutParams.WRAP_CONTENT
                                ).apply { bottomMargin = dp(4) }
                            }
                            row.addView(
                                MaterialTextView(themedContext).apply {
                                    text = "$k = $v"
                                    setTextColor(themedContext.getColor(R.color.md_theme_onSurface))
                                    textSize = 12f
                                    layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                                }
                            )
                            val delBtn = ImageButton(themedContext).apply {
                                setImageResource(R.drawable.ic_outline_delete)
                                setColorFilter(themedContext.getColor(R.color.md_theme_error))
                                background = null
                                layoutParams = LinearLayout.LayoutParams(dp(28), dp(28))
                                setOnClickListener {
                                    extrasMap.remove(k)
                                    renderExtrasList()
                                }
                            }
                            row.addView(delBtn)
                            extrasListContainer.addView(row)
                        }
                    }
                }
                renderExtrasList()

                val btnAddExtra = createOutlinedActionButton(appContext.getString(R.string.autoclick_intent_extras_add))
                val addExtraCard = LinearLayout(themedContext).apply {
                    orientation = LinearLayout.VERTICAL
                    setBackgroundResource(R.drawable.bg_glass_tile)
                    setPadding(dp(8), dp(8), dp(8), dp(8))
                    visibility = View.GONE
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    ).apply { topMargin = dp(6) }
                }
                val (tilNewExtraKey, etNewExtraKey) = addTextInputWithLayout(
                    addExtraCard,
                    appContext.getString(R.string.autoclick_intent_extra_key_hint),
                    "",
                    numeric = false
                )
                val (_, etNewExtraVal) = addTextInputWithLayout(
                    addExtraCard,
                    appContext.getString(R.string.autoclick_intent_extra_val_hint),
                    "",
                    numeric = false
                )
                val btnConfirmExtra = createOutlinedSmallButton(appContext.getString(R.string.autoclick_intent_extras_add))
                btnConfirmExtra.setTextColor(themedContext.getColor(R.color.color_sanctum_halo))
                btnConfirmExtra.strokeColor = ColorStateList.valueOf(themedContext.getColor(R.color.color_glass_border_strong))
                btnConfirmExtra.setOnClickListener {
                    val key = etNewExtraKey.text?.toString()?.trim().orEmpty()
                    if (key.isEmpty()) {
                        tilNewExtraKey.error = appContext.getString(R.string.autoclick_field_required)
                        return@setOnClickListener
                    }
                    tilNewExtraKey.error = null
                    extrasMap[key] = etNewExtraVal.text?.toString().orEmpty()
                    etNewExtraKey.setText("")
                    etNewExtraVal.setText("")
                    addExtraCard.visibility = View.GONE
                    renderExtrasList()
                }
                addExtraCard.addView(btnConfirmExtra, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(34)))
                advancedPane.addView(btnAddExtra)
                advancedPane.addView(addExtraCard)
                btnAddExtra.setOnClickListener {
                    addExtraCard.visibility = if (addExtraCard.visibility == View.VISIBLE) View.GONE else View.VISIBLE
                }

                // Simple / Advanced tabs at bottom
                val tabsRow = LinearLayout(themedContext).apply {
                    orientation = LinearLayout.HORIZONTAL
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    ).apply { topMargin = dp(10) }
                }
                val btnTabSimple = createOutlinedSmallButton(appContext.getString(R.string.autoclick_intent_tab_simple))
                val btnTabAdvanced = createOutlinedSmallButton(appContext.getString(R.string.autoclick_intent_tab_advanced))
                tabsRow.addView(btnTabSimple, LinearLayout.LayoutParams(0, dp(34), 1f).apply { marginEnd = dp(6) })
                tabsRow.addView(btnTabAdvanced, LinearLayout.LayoutParams(0, dp(34), 1f))
                container.addView(tabsRow)

                var showingAdvanced = false
                fun syncTab() {
                    simplePane.visibility = if (!showingAdvanced) View.VISIBLE else View.GONE
                    advancedPane.visibility = if (showingAdvanced) View.VISIBLE else View.GONE
                    styleSegmentedButton(btnTabSimple, !showingAdvanced)
                    styleSegmentedButton(btnTabAdvanced, showingAdvanced)
                }
                syncTab()
                btnTabSimple.setOnClickListener { showingAdvanced = false; syncTab() }
                btnTabAdvanced.setOnClickListener { showingAdvanced = true; syncTab() }

                val btnSave = createPrimaryHaloButton(appContext.getString(R.string.autoclick_save))
                btnSave.setOnClickListener {
                    val actionStr = etAction.text?.toString()?.trim().orEmpty()
                    if (actionStr.isEmpty()) {
                        tilAction.error = appContext.getString(R.string.autoclick_field_required)
                        showingAdvanced = false
                        syncTab()
                        return@setOnClickListener
                    }
                    tilAction.error = null

                    val compRaw = etComp.text?.toString()?.trim().orEmpty()
                    val parts = compRaw.split('/', limit = 2)
                    val pkg = parts.getOrNull(0)?.trim().orEmpty()
                    val cls = parts.getOrNull(1)?.trim().orEmpty()
                    if (!isBroadcastMode && (pkg.isEmpty() || cls.isEmpty())) {
                        tilComp.error = appContext.getString(R.string.autoclick_field_required)
                        showingAdvanced = false
                        syncTab()
                        return@setOnClickListener
                    }
                    tilComp.error = null

                    replaceAction(
                        eventId,
                        act.copy(
                            name = etName.text?.toString()?.trim().orEmpty().ifEmpty { act.name },
                            action = actionStr,
                            packageName = pkg,
                            className = cls,
                            isBroadcast = isBroadcastMode,
                            flags = etFlags.text?.toString()?.toIntOrNull() ?: 0,
                            extras = LinkedHashMap(extrasMap)
                        )
                    )
                    navigateTo(PanelPage.EventDetail(eventId))
                }
                container.addView(btnSave)
            }

            is SmartAction.WriteTextAction -> {
                titleTv.setText(R.string.autoclick_act_write_text)
                val etName = addTextInput(
                    container,
                    appContext.getString(R.string.autoclick_field_name),
                    act.name,
                    numeric = false
                )
                val (_, etText) = addTextInputWithLayout(
                    container,
                    appContext.getString(R.string.autoclick_write_text_field_hint),
                    act.text,
                    numeric = false,
                    singleLine = false
                )
                attachInlineCounterPicker(
                    container,
                    appContext.getString(R.string.autoclick_write_text_pick_counter)
                ) { picked ->
                    val placeholder = "{$picked}"
                    val cur = etText.selectionStart.takeIf { it >= 0 } ?: (etText.text?.length ?: 0)
                    etText.text?.insert(cur, placeholder)
                }

                val swValidate = MaterialSwitch(themedContext).apply {
                    text = appContext.getString(R.string.autoclick_write_text_validate_title)
                    isChecked = act.validateInput
                    setTextColor(themedContext.getColor(R.color.md_theme_onSurface))
                }
                container.addView(swValidate)

                container.addView(
                    MaterialTextView(themedContext).apply {
                        text = appContext.getString(R.string.autoclick_write_text_validate_sub)
                        setTextColor(themedContext.getColor(R.color.md_theme_onSurfaceVariant))
                        textSize = 11f
                        setPadding(0, 0, 0, dp(8))
                    }
                )

                container.addView(
                    MaterialTextView(themedContext).apply {
                        text = appContext.getString(R.string.autoclick_write_text_guidance)
                        setBackgroundResource(R.drawable.bg_glass_tile)
                        setTextColor(themedContext.getColor(R.color.md_theme_onSurfaceVariant))
                        textSize = 12f
                        setPadding(dp(10), dp(8), dp(10), dp(8))
                    }
                )

                val btnSave = createPrimaryHaloButton(appContext.getString(R.string.autoclick_save))
                btnSave.setOnClickListener {
                    replaceAction(
                        eventId,
                        act.copy(
                            name = etName.text?.toString()?.trim().orEmpty().ifEmpty { act.name },
                            text = etText.text?.toString().orEmpty(),
                            validateInput = swValidate.isChecked
                        )
                    )
                    navigateTo(PanelPage.EventDetail(eventId))
                }
                container.addView(btnSave)
            }

            is SmartAction.SystemAction -> {
                titleTv.setText(R.string.autoclick_act_system)
                val etName = addTextInput(
                    container,
                    appContext.getString(R.string.autoclick_field_name),
                    act.name,
                    numeric = false
                )
                container.addView(
                    MaterialTextView(themedContext).apply {
                        setTextAppearance(R.style.TextAppearance_SanctumTower_LabelMedium)
                        text = appContext.getString(R.string.autoclick_system_type_label)
                        setTextColor(themedContext.getColor(R.color.md_theme_onSurfaceVariant))
                        textSize = 12f
                    }
                )
                val rgSys = RadioGroup(themedContext).apply { orientation = RadioGroup.VERTICAL }
                val sysOptions = listOf(
                    SystemActionType.BACK to R.string.autoclick_system_type_back,
                    SystemActionType.HOME to R.string.autoclick_system_type_home,
                    SystemActionType.RECENT_APPS to R.string.autoclick_system_type_recents
                )
                val radios = sysOptions.map { (type, labelRes) ->
                    createThemedRadio(appContext.getString(labelRes)).apply {
                        tag = type
                        isChecked = type == act.type
                    }.also { rgSys.addView(it) }
                }
                container.addView(rgSys)

                val btnSave = createPrimaryHaloButton(appContext.getString(R.string.autoclick_save))
                btnSave.setOnClickListener {
                    val picked = radios.firstOrNull { it.id == rgSys.checkedRadioButtonId }
                        ?.tag as? SystemActionType ?: act.type
                    replaceAction(
                        eventId,
                        act.copy(
                            name = etName.text?.toString()?.trim().orEmpty().ifEmpty { act.name },
                            type = picked
                        )
                    )
                    navigateTo(PanelPage.EventDetail(eventId))
                }
                container.addView(btnSave)
            }

            is SmartAction.NotificationAction -> {
                titleTv.setText(R.string.autoclick_act_notification)
                val etName = addTextInput(
                    container,
                    appContext.getString(R.string.autoclick_field_name),
                    act.name,
                    numeric = false
                )
                container.addView(
                    MaterialTextView(themedContext).apply {
                        setTextAppearance(R.style.TextAppearance_SanctumTower_LabelMedium)
                        text = "${appContext.getString(R.string.autoclick_notif_type_label)}: ${appContext.getString(R.string.autoclick_notif_type_text)}"
                        setTextColor(themedContext.getColor(R.color.md_theme_onSurfaceVariant))
                        textSize = 12f
                        setPadding(0, 0, 0, dp(6))
                    }
                )
                val (_, etMsg) = addTextInputWithLayout(
                    container,
                    appContext.getString(R.string.autoclick_notif_content_hint),
                    act.message,
                    numeric = false,
                    singleLine = false
                )
                attachInlineCounterPicker(
                    container,
                    appContext.getString(R.string.autoclick_write_text_pick_counter)
                ) { picked ->
                    val placeholder = "{$picked}"
                    val cur = etMsg.selectionStart.takeIf { it >= 0 } ?: (etMsg.text?.length ?: 0)
                    etMsg.text?.insert(cur, placeholder)
                }

                container.addView(
                    MaterialTextView(themedContext).apply {
                        setTextAppearance(R.style.TextAppearance_SanctumTower_LabelMedium)
                        text = appContext.getString(R.string.autoclick_notif_importance_label)
                        setTextColor(themedContext.getColor(R.color.md_theme_onSurfaceVariant))
                        textSize = 12f
                        setPadding(0, dp(4), 0, dp(2))
                    }
                )
                val rgImp = RadioGroup(themedContext).apply { orientation = RadioGroup.VERTICAL }
                val impOptions = listOf(
                    SmartNotificationImportance.LOW to R.string.autoclick_notif_imp_low,
                    SmartNotificationImportance.DEFAULT to R.string.autoclick_notif_imp_normal,
                    SmartNotificationImportance.HIGH to R.string.autoclick_notif_imp_high
                )
                val impRadios = impOptions.map { (imp, labelRes) ->
                    createThemedRadio(appContext.getString(labelRes)).apply {
                        tag = imp
                        isChecked = imp == act.importance
                    }.also { rgImp.addView(it) }
                }
                container.addView(rgImp)

                val btnOpenSettings = createOutlinedActionButton(appContext.getString(R.string.autoclick_notif_open_settings))
                btnOpenSettings.setOnClickListener {
                    closeHologramPanel(animated = true)
                    AutoClickPermissions.openNotificationSettings(appContext)
                }
                container.addView(btnOpenSettings)

                container.addView(
                    MaterialTextView(themedContext).apply {
                        text = appContext.getString(R.string.autoclick_notif_os_note)
                        setBackgroundResource(R.drawable.bg_glass_tile)
                        setTextColor(themedContext.getColor(R.color.md_theme_onSurfaceVariant))
                        textSize = 11f
                        setPadding(dp(10), dp(8), dp(10), dp(8))
                        layoutParams = LinearLayout.LayoutParams(
                            LinearLayout.LayoutParams.MATCH_PARENT,
                            LinearLayout.LayoutParams.WRAP_CONTENT
                        ).apply { topMargin = dp(6) }
                    }
                )

                val btnSave = createPrimaryHaloButton(appContext.getString(R.string.autoclick_save))
                btnSave.setOnClickListener {
                    val pickedImp = impRadios.firstOrNull { it.id == rgImp.checkedRadioButtonId }
                        ?.tag as? SmartNotificationImportance ?: act.importance
                    replaceAction(
                        eventId,
                        act.copy(
                            name = etName.text?.toString()?.trim().orEmpty().ifEmpty { act.name },
                            messageType = SmartNotificationMessageType.TEXT,
                            message = etMsg.text?.toString().orEmpty(),
                            importance = pickedImp
                        )
                    )
                    navigateTo(PanelPage.EventDetail(eventId))
                }
                container.addView(btnSave)
            }
        }
    }

    // ---------------------------------------------------------------------------------------------
    // Screen Picker & Template Capture Roundtrips
    // ---------------------------------------------------------------------------------------------

    private fun launchCaptureForCondition(
        eventId: String,
        cond: SmartCondition.ImageCondition,
        returnToEventDetail: Boolean
    ) {
        closeHologramPanelImmediate()
        onRequestCaptureTemplate(
            { crop ->
                mainHandler.post {
                    val latestCond = scenario?.events?.firstOrNull { it.id == eventId }
                        ?.conditions?.filterIsInstance<SmartCondition.ImageCondition>()
                        ?.firstOrNull { it.id == cond.id } ?: cond
                    val keepCustomArea = latestCond.detectionAreaMode == DetectionAreaMode.IN_AREA &&
                        latestCond.areaRight > latestCond.areaLeft
                    val updated = latestCond.copy(
                        templatePath = crop.templatePath,
                        width = crop.width,
                        height = crop.height,
                        areaLeft = if (keepCustomArea) latestCond.areaLeft else crop.left,
                        areaTop = if (keepCustomArea) latestCond.areaTop else crop.top,
                        areaRight = if (keepCustomArea) latestCond.areaRight else crop.right,
                        areaBottom = if (keepCustomArea) latestCond.areaBottom else crop.bottom
                    )
                    replaceCondition(eventId, updated)
                    openHologramPanel(
                        PanelPage.TriggerDetail(eventId, updated.id, returnToEventDetail),
                        skipOpenAnim = true
                    )
                }
            },
            {
                mainHandler.post {
                    openHologramPanel(
                        PanelPage.TriggerDetail(eventId, cond.id, returnToEventDetail),
                        skipOpenAnim = true
                    )
                }
            }
        )
    }

    private fun launchAreaPickerForCondition(
        eventId: String,
        cond: SmartCondition.ImageCondition,
        returnToEventDetail: Boolean
    ) {
        closeHologramPanelImmediate()
        val initRect = if (cond.areaRight > cond.areaLeft && cond.areaBottom > cond.areaTop) {
            intArrayOf(cond.areaLeft, cond.areaTop, cond.areaRight, cond.areaBottom)
        } else null
        onRequestPickArea(
            initRect,
            { l, t, r, b ->
                mainHandler.post {
                    val latestCond = scenario?.events?.firstOrNull { it.id == eventId }
                        ?.conditions?.filterIsInstance<SmartCondition.ImageCondition>()
                        ?.firstOrNull { it.id == cond.id } ?: cond
                    val updated = latestCond.copy(
                        detectionAreaMode = DetectionAreaMode.IN_AREA,
                        areaLeft = l,
                        areaTop = t,
                        areaRight = r,
                        areaBottom = b
                    )
                    replaceCondition(eventId, updated)
                    openHologramPanel(
                        PanelPage.TriggerDetail(eventId, updated.id, returnToEventDetail),
                        skipOpenAnim = true
                    )
                }
            },
            {
                mainHandler.post {
                    openHologramPanel(
                        PanelPage.TriggerDetail(eventId, cond.id, returnToEventDetail),
                        skipOpenAnim = true
                    )
                }
            }
        )
    }

    private fun launchPointPickerForAction(eventId: String, act: SmartAction.ClickAction) {
        closeHologramPanelImmediate()
        val ix = if (act.clickOnDetected) null else act.x
        val iy = if (act.clickOnDetected) null else act.y
        onRequestPickPoint(
            ix,
            iy,
            { px, py ->
                mainHandler.post {
                    val latestAct = scenario?.events?.firstOrNull { it.id == eventId }
                        ?.actions?.filterIsInstance<SmartAction.ClickAction>()
                        ?.firstOrNull { it.id == act.id } ?: act
                    val updated = latestAct.copy(clickOnDetected = false, x = px, y = py)
                    replaceAction(eventId, updated)
                    openHologramPanel(PanelPage.ActionDetail(eventId, updated.id), skipOpenAnim = true)
                }
            },
            {
                mainHandler.post {
                    openHologramPanel(PanelPage.ActionDetail(eventId, act.id), skipOpenAnim = true)
                }
            }
        )
    }

    private fun launchSwipePickerForAction(eventId: String, act: SmartAction.SwipeAction) {
        closeHologramPanelImmediate()
        onRequestPickSwipe(
            act,
            { res ->
                mainHandler.post {
                    val latestAct = scenario?.events?.firstOrNull { it.id == eventId }
                        ?.actions?.filterIsInstance<SmartAction.SwipeAction>()
                        ?.firstOrNull { it.id == act.id } ?: act
                    val updated = latestAct.copy(
                        fromX = res.fromX,
                        fromY = res.fromY,
                        toX = res.toX,
                        toY = res.toY,
                        swipeDurationMs = res.swipeDurationMs,
                        waypoints = res.waypoints
                    )
                    replaceAction(eventId, updated)
                    openHologramPanel(PanelPage.ActionDetail(eventId, updated.id), skipOpenAnim = true)
                }
            },
            {
                mainHandler.post {
                    openHologramPanel(PanelPage.ActionDetail(eventId, act.id), skipOpenAnim = true)
                }
            }
        )
    }

    // ---------------------------------------------------------------------------------------------
    // Data Mutations (Silent-Apply)
    // ---------------------------------------------------------------------------------------------

    private fun commitScenario(updated: AutoClickScenario.SmartScenario) {
        val withTimestamp = updated.copy(updatedAtMs = System.currentTimeMillis())
        scenario = withTimestamp
        val bubble = bubbleView
        val lp = bubbleParams
        if (bubble != null && lp != null) {
            applyBubbleAppearance(bubble, lp, withTimestamp)
            runCatching { windowManager.updateViewLayout(bubble, lp) }
        }
        onScenarioUpdated(withTimestamp)
    }

    private fun createDefaultEvent(sc: AutoClickScenario.SmartScenario): SmartEvent {
        val nextIdx = sc.events.size + 1
        return SmartEvent(
            id = newId(),
            name = appContext.getString(R.string.autoclick_event_default_name, nextIdx),
            priority = nextIdx - 1
        )
    }

    private fun updateSingleEvent(updatedEv: SmartEvent) {
        val sc = scenario ?: return
        commitScenario(sc.copy(events = sc.events.map { if (it.id == updatedEv.id) updatedEv else it }))
    }

    private fun appendCondition(eventId: String, cond: SmartCondition) {
        val sc = scenario ?: return
        val updatedEvents = sc.events.map { ev ->
            if (ev.id == eventId) ev.copy(conditions = ev.conditions + cond) else ev
        }
        commitScenario(sc.copy(events = updatedEvents))
    }

    private fun replaceCondition(eventId: String, updatedCond: SmartCondition) {
        val sc = scenario ?: return
        val updatedEvents = sc.events.map { ev ->
            if (ev.id == eventId) {
                ev.copy(conditions = ev.conditions.map { if (it.id == updatedCond.id) updatedCond else it })
            } else {
                ev
            }
        }
        commitScenario(sc.copy(events = updatedEvents))
    }

    private fun deleteCondition(eventId: String, conditionId: String) {
        val sc = scenario ?: return
        val updatedEvents = sc.events.map { ev ->
            if (ev.id == eventId) {
                ev.copy(conditions = ev.conditions.filterNot { it.id == conditionId })
            } else {
                ev
            }
        }
        commitScenario(sc.copy(events = updatedEvents))
    }

    private fun appendAction(eventId: String, act: SmartAction) {
        val sc = scenario ?: return
        val updatedEvents = sc.events.map { ev ->
            if (ev.id == eventId) ev.copy(actions = ev.actions + act) else ev
        }
        commitScenario(sc.copy(events = updatedEvents))
    }

    private fun replaceAction(eventId: String, updatedAct: SmartAction) {
        val sc = scenario ?: return
        val updatedEvents = sc.events.map { ev ->
            if (ev.id == eventId) {
                ev.copy(actions = ev.actions.map { if (it.id == updatedAct.id) updatedAct else it })
            } else {
                ev
            }
        }
        commitScenario(sc.copy(events = updatedEvents))
    }

    private fun deleteAction(eventId: String, actionId: String) {
        val sc = scenario ?: return
        val updatedEvents = sc.events.map { ev ->
            if (ev.id == eventId) {
                ev.copy(actions = ev.actions.filterNot { it.id == actionId })
            } else {
                ev
            }
        }
        commitScenario(sc.copy(events = updatedEvents))
    }

    // ---------------------------------------------------------------------------------------------
    // UI Builders & Formatting Helpers
    // ---------------------------------------------------------------------------------------------

    private fun buildOverviewRow(
        iconRes: Int,
        thumbPath: String?,
        title: String,
        subtitle: String,
        onClick: () -> Unit,
        onDelete: () -> Unit
    ): View {
        val row = LinearLayout(themedContext).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundResource(R.drawable.bg_glass_tile)
            setPadding(dp(10), dp(8), dp(8), dp(8))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(6) }
            isClickable = true
            isFocusable = true
        }

        val thumb = if (!thumbPath.isNullOrBlank() && File(thumbPath).isFile) {
            runCatching { BitmapFactory.decodeFile(thumbPath) }.getOrNull()
        } else null

        if (thumb != null) {
            val ivThumb = ImageView(themedContext).apply {
                setImageBitmap(thumb)
                scaleType = ImageView.ScaleType.CENTER_CROP
                setBackgroundResource(R.drawable.bg_glass_tile)
                setPadding(dp(2), dp(2), dp(2), dp(2))
                layoutParams = LinearLayout.LayoutParams(dp(32), dp(32)).apply { marginEnd = dp(10) }
            }
            row.addView(ivThumb)
        } else {
            val ivIcon = ImageView(themedContext).apply {
                setImageResource(iconRes)
                setColorFilter(themedContext.getColor(R.color.color_sanctum_halo))
                layoutParams = LinearLayout.LayoutParams(dp(20), dp(20)).apply { marginEnd = dp(10) }
            }
            row.addView(ivIcon)
        }

        val textCol = LinearLayout(themedContext).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        val tvTitle = MaterialTextView(themedContext).apply {
            setTextAppearance(R.style.TextAppearance_SanctumTower_TitleSmall)
            text = title
            setTextColor(themedContext.getColor(R.color.md_theme_onSurface))
            textSize = 13f
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
        }
        val tvSub = MaterialTextView(themedContext).apply {
            text = subtitle
            setTextColor(themedContext.getColor(R.color.md_theme_onSurfaceVariant))
            textSize = 11f
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
        }
        textCol.addView(tvTitle)
        textCol.addView(tvSub)
        row.addView(textCol)

        val btnDelete = ImageButton(themedContext).apply {
            setImageResource(R.drawable.ic_outline_delete)
            setColorFilter(themedContext.getColor(R.color.md_theme_error))
            background = null
            contentDescription = appContext.getString(R.string.autoclick_action_delete)
            setPadding(dp(6), dp(6), dp(6), dp(6))
            layoutParams = LinearLayout.LayoutParams(dp(30), dp(30))
            setOnClickListener { onDelete() }
        }
        row.addView(btnDelete)
        row.setOnClickListener { onClick() }
        return row
    }

    private fun buildChoiceRow(
        iconRes: Int,
        title: String,
        subtitle: String?,
        onClick: () -> Unit
    ): View {
        val row = LinearLayout(themedContext).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundResource(R.drawable.bg_glass_tile)
            setPadding(dp(12), dp(10), dp(12), dp(10))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(6) }
            isClickable = true
            isFocusable = true
        }
        val ivIcon = ImageView(themedContext).apply {
            setImageResource(iconRes)
            setColorFilter(themedContext.getColor(R.color.color_sanctum_halo))
            layoutParams = LinearLayout.LayoutParams(dp(20), dp(20)).apply { marginEnd = dp(10) }
        }
        row.addView(ivIcon)

        val col = LinearLayout(themedContext).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        col.addView(
            MaterialTextView(themedContext).apply {
                setTextAppearance(R.style.TextAppearance_SanctumTower_TitleSmall)
                text = title
                setTextColor(themedContext.getColor(R.color.md_theme_onSurface))
                textSize = 14f
            }
        )
        if (!subtitle.isNullOrBlank()) {
            col.addView(
                MaterialTextView(themedContext).apply {
                    text = subtitle
                    setTextColor(themedContext.getColor(R.color.md_theme_onSurfaceVariant))
                    textSize = 11f
                }
            )
        }
        row.addView(col)
        row.setOnClickListener { onClick() }
        return row
    }

    private fun buildSectionHeaderWithAdd(
        title: String,
        addLabel: String,
        onAdd: () -> Unit
    ): View {
        val header = LinearLayout(themedContext).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(6) }
        }
        val tv = MaterialTextView(themedContext).apply {
            setTextAppearance(R.style.TextAppearance_SanctumTower_TitleSmall)
            text = title
            setTextColor(themedContext.getColor(R.color.md_theme_onSurface))
            textSize = 14f
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        val btn = createOutlinedSmallButton(addLabel).apply {
            setTextColor(themedContext.getColor(R.color.color_sanctum_halo))
            strokeColor = ColorStateList.valueOf(themedContext.getColor(R.color.color_glass_border_strong))
            setOnClickListener { onAdd() }
        }
        header.addView(tv)
        header.addView(btn, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, dp(32)))
        return header
    }

    private fun buildEmptyHint(msg: String): View = MaterialTextView(themedContext).apply {
        text = msg
        gravity = Gravity.CENTER
        setBackgroundResource(R.drawable.bg_glass_tile)
        setTextColor(themedContext.getColor(R.color.md_theme_onSurfaceVariant))
        textSize = 12f
        setPadding(dp(12), dp(10), dp(12), dp(10))
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = dp(6) }
    }

    private fun addTextInput(
        container: LinearLayout,
        label: String,
        initial: String,
        numeric: Boolean,
        signed: Boolean = false
    ): TextInputEditText = addTextInputWithLayout(container, label, initial, numeric, signed, singleLine = true).second

    private fun addTextInputWithLayout(
        container: LinearLayout,
        label: String,
        initial: String,
        numeric: Boolean,
        signed: Boolean = false,
        singleLine: Boolean = true
    ): Pair<TextInputLayout, TextInputEditText> {
        val til = TextInputLayout(themedContext).apply {
            hint = label
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(8) }
        }
        val et = TextInputEditText(themedContext).apply {
            setText(initial)
            setSelection(initial.length)
            isSingleLine = singleLine
            if (!singleLine) minLines = 2
            inputType = when {
                numeric && signed -> InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_SIGNED
                numeric -> InputType.TYPE_CLASS_NUMBER
                else -> InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            }
        }
        til.addView(et)
        container.addView(til)
        return til to et
    }

    private fun styleSegmentedButton(btn: MaterialButton, active: Boolean) {
        val halo = themedContext.getColor(R.color.color_sanctum_halo)
        val muted = themedContext.getColor(R.color.md_theme_onSurfaceVariant)
        val borderActive = ColorStateList.valueOf(themedContext.getColor(R.color.color_glass_border_strong))
        val borderMuted = ColorStateList.valueOf(themedContext.getColor(R.color.color_glass_border))
        btn.setTextColor(if (active) halo else muted)
        btn.strokeColor = if (active) borderActive else borderMuted
    }

    private fun attachInlineCounterPicker(
        container: LinearLayout,
        buttonLabel: String,
        onPicked: (String) -> Unit
    ) {
        val btn = createOutlinedActionButton(buttonLabel).apply {
            (layoutParams as? LinearLayout.LayoutParams)?.apply {
                topMargin = 0
                bottomMargin = dp(6)
            }
        }
        val pickerCard = LinearLayout(themedContext).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundResource(R.drawable.bg_glass_tile)
            setPadding(dp(8), dp(8), dp(8), dp(8))
            visibility = View.GONE
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(8) }
        }
        container.addView(btn)
        container.addView(pickerCard)

        var open = false
        fun rebuild() {
            pickerCard.removeAllViews()
            if (!open) {
                pickerCard.visibility = View.GONE
                return
            }
            pickerCard.visibility = View.VISIBLE
            val allCounters = SmartScenarioCounters.extractCounterNames(scenario)
            if (allCounters.isEmpty()) {
                pickerCard.addView(buildEmptyHint(appContext.getString(R.string.autoclick_counter_picker_empty)))
                return
            }
            val etSearch = addTextInput(
                pickerCard,
                appContext.getString(R.string.autoclick_counter_picker_search),
                "",
                numeric = false
            )
            val rowsHolder = LinearLayout(themedContext).apply { orientation = LinearLayout.VERTICAL }
            pickerCard.addView(rowsHolder)

            fun populate(query: String) {
                rowsHolder.removeAllViews()
                val q = query.trim().lowercase()
                allCounters.filter { q.isEmpty() || it.lowercase().contains(q) }.forEach { name ->
                    rowsHolder.addView(
                        buildChoiceRow(
                            iconRes = R.drawable.ic_outline_format_list_numbered,
                            title = name,
                            subtitle = null
                        ) {
                            open = false
                            rebuild()
                            onPicked(name)
                        }
                    )
                }
            }
            populate("")
            etSearch.addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
                override fun afterTextChanged(s: Editable?) { populate(s?.toString().orEmpty()) }
            })
        }
        btn.setOnClickListener {
            open = !open
            rebuild()
        }
    }

    private fun createThemedRadio(label: String): RadioButton = RadioButton(themedContext).apply {
        id = View.generateViewId()
        text = label
        setTextColor(themedContext.getColor(R.color.md_theme_onSurface))
    }

    private fun createOutlinedSmallButton(label: String): MaterialButton =
        MaterialButton(themedContext, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
            text = label
            textSize = 12f
            minWidth = 0
            minimumWidth = 0
            insetTop = 0
            insetBottom = 0
            setPadding(dp(8), 0, dp(8), 0)
        }

    private fun createOutlinedActionButton(label: String): MaterialButton =
        MaterialButton(themedContext, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
            text = label
            insetTop = 0
            insetBottom = 0
            setTextColor(themedContext.getColor(R.color.md_theme_onSurface))
            strokeColor = ColorStateList.valueOf(themedContext.getColor(R.color.color_glass_border))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                dp(38)
            ).apply { topMargin = dp(6) }
        }

    private fun createPrimaryHaloButton(label: String): MaterialButton =
        MaterialButton(themedContext, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
            text = label
            insetTop = 0
            insetBottom = 0
            setTextColor(themedContext.getColor(R.color.color_sanctum_halo))
            strokeColor = ColorStateList.valueOf(themedContext.getColor(R.color.color_glass_border_strong))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                dp(38)
            ).apply { topMargin = dp(10) }
        }

    private fun iconForCondition(cond: SmartCondition): Int = when (cond) {
        is SmartCondition.ImageCondition -> R.drawable.ic_outline_crop_free
        is SmartCondition.TimerCondition -> R.drawable.ic_outline_timer
        is SmartCondition.CounterCondition -> R.drawable.ic_outline_shield
        is SmartCondition.BroadcastCondition -> R.drawable.ic_outline_bolt
    }

    private fun defaultConditionTitle(cond: SmartCondition): String = appContext.getString(
        when (cond) {
            is SmartCondition.ImageCondition -> R.string.autoclick_cond_image
            is SmartCondition.TimerCondition -> R.string.autoclick_cond_timer
            is SmartCondition.CounterCondition -> R.string.autoclick_cond_counter
            is SmartCondition.BroadcastCondition -> R.string.autoclick_cond_broadcast
        }
    )

    private fun describeConditionSummary(cond: SmartCondition): String = when (cond) {
        is SmartCondition.ImageCondition -> {
            val tpl = if (cond.templatePath.isNotBlank() && File(cond.templatePath).isFile) {
                appContext.getString(R.string.autoclick_template_captured, cond.width, cond.height)
            } else {
                appContext.getString(R.string.autoclick_template_missing)
            }
            val areaStr = appContext.getString(
                when (cond.detectionAreaMode) {
                    DetectionAreaMode.WHOLE_SCREEN -> R.string.autoclick_area_whole
                    DetectionAreaMode.IN_AREA -> R.string.autoclick_area_in_area
                    DetectionAreaMode.EXACT -> R.string.autoclick_area_exact
                }
            )
            appContext.getString(R.string.autoclick_cond_image_summary, tpl, cond.thresholdPercent, areaStr)
        }
        is SmartCondition.TimerCondition -> appContext.getString(R.string.autoclick_cond_timer_summary, cond.durationMs)
        is SmartCondition.CounterCondition -> appContext.getString(
            R.string.autoclick_cond_counter_summary,
            cond.counterName,
            cond.comparison.symbol(),
            cond.value
        )
        is SmartCondition.BroadcastCondition -> appContext.getString(
            R.string.autoclick_cond_broadcast_summary,
            cond.action.ifBlank { "—" }
        )
    }

    private fun iconForAction(act: SmartAction): Int = when (act) {
        is SmartAction.ClickAction -> R.drawable.ic_outline_touch_app
        is SmartAction.SwipeAction -> R.drawable.ic_outline_crop_free
        is SmartAction.PauseAction -> R.drawable.ic_outline_pause
        is SmartAction.CounterOperationAction -> R.drawable.ic_outline_shield
        is SmartAction.ToggleEventAction -> R.drawable.ic_outline_play_arrow
        is SmartAction.IntentAction -> R.drawable.ic_outline_bolt
        is SmartAction.WriteTextAction -> R.drawable.ic_outline_edit
        is SmartAction.SystemAction -> R.drawable.ic_outline_settings
        is SmartAction.NotificationAction -> R.drawable.ic_outline_bolt
    }

    private fun describeActionTitle(act: SmartAction, allEvents: List<SmartEvent>): String = when (act) {
        is SmartAction.ClickAction -> if (act.clickOnDetected) {
            appContext.getString(R.string.autoclick_step_click_detected_title)
        } else {
            appContext.getString(R.string.autoclick_step_click_title, act.x, act.y)
        }
        is SmartAction.SwipeAction -> appContext.getString(
            R.string.autoclick_step_swipe_title,
            act.fromX,
            act.fromY,
            act.toX,
            act.toY
        )
        is SmartAction.PauseAction -> appContext.getString(R.string.autoclick_step_pause_title, act.pauseDurationMs)
        is SmartAction.CounterOperationAction -> {
            val valRef = act.valueCounterName?.trim().orEmpty()
            if (valRef.isNotEmpty()) {
                appContext.getString(
                    R.string.autoclick_step_counter_ref_title,
                    act.counterName,
                    act.operation.symbol(),
                    valRef
                )
            } else {
                appContext.getString(
                    R.string.autoclick_step_counter_title,
                    act.counterName,
                    act.operation.symbol(),
                    act.value
                )
            }
        }
        is SmartAction.ToggleEventAction -> {
            val eff = act.effectiveChanges()
            if (act.stopScenario) {
                appContext.getString(R.string.autoclick_step_stop_scenario)
            } else if (eff.isEmpty()) {
                appContext.getString(R.string.autoclick_step_toggle_none_title)
            } else if (eff.size == 1) {
                val ch = eff.first()
                val effectiveType = if (act.toggleAll) act.toggleAllType else ch.toggleType
                val targetName = allEvents.firstOrNull { it.id == ch.targetEventId }?.name
                    ?: ch.targetEventId.ifBlank { "—" }
                appContext.getString(R.string.autoclick_step_toggle_title, "${effectiveType.symbol()} $targetName")
            } else {
                appContext.getString(R.string.autoclick_step_toggle_multi_title, eff.size)
            }
        }
        is SmartAction.IntentAction -> {
            val label = act.name.takeIf { it.isNotBlank() && it != "Intent" }
                ?: act.action.ifBlank {
                    if (act.packageName.isNotBlank() && act.className.isNotBlank()) {
                        "${act.packageName}/${act.className}"
                    } else {
                        act.packageName.ifBlank { "—" }
                    }
                }
            appContext.getString(R.string.autoclick_step_intent_title, label)
        }
        is SmartAction.WriteTextAction -> appContext.getString(
            R.string.autoclick_step_write_text_title,
            act.text.ifBlank { "—" }
        )
        is SmartAction.SystemAction -> {
            val typeLabel = appContext.getString(
                when (act.type) {
                    SystemActionType.BACK -> R.string.autoclick_system_type_back
                    SystemActionType.HOME -> R.string.autoclick_system_type_home
                    SystemActionType.RECENT_APPS -> R.string.autoclick_system_type_recents
                }
            )
            appContext.getString(R.string.autoclick_step_system_title, typeLabel)
        }
        is SmartAction.NotificationAction -> appContext.getString(
            R.string.autoclick_step_notification_title,
            act.message.ifBlank { act.name.ifBlank { "—" } }
        )
    }

    private fun describeActionSubtitle(act: SmartAction): String = when (act) {
        is SmartAction.ClickAction -> appContext.getString(R.string.autoclick_step_click_meta, act.pressDurationMs)
        is SmartAction.SwipeAction -> if (act.waypoints.isNotEmpty()) {
            appContext.getString(R.string.autoclick_step_swipe_meta_waypoints, act.swipeDurationMs, act.waypoints.size + 2)
        } else {
            appContext.getString(R.string.autoclick_step_swipe_meta, act.swipeDurationMs)
        }
        is SmartAction.PauseAction -> appContext.getString(R.string.autoclick_act_pause)
        is SmartAction.CounterOperationAction -> appContext.getString(R.string.autoclick_act_counter)
        is SmartAction.ToggleEventAction -> appContext.getString(R.string.autoclick_act_toggle_event)
        is SmartAction.IntentAction -> appContext.getString(
            if (act.isBroadcast) {
                R.string.autoclick_step_intent_subtitle_broadcast
            } else {
                R.string.autoclick_step_intent_subtitle_activity
            },
            act.extras.size
        )
        is SmartAction.WriteTextAction -> if (act.validateInput) {
            "${appContext.getString(R.string.autoclick_act_write_text)} • ${appContext.getString(R.string.autoclick_write_text_validate_title)}"
        } else {
            appContext.getString(R.string.autoclick_act_write_text)
        }
        is SmartAction.SystemAction -> appContext.getString(R.string.autoclick_act_system)
        is SmartAction.NotificationAction -> appContext.getString(R.string.autoclick_act_notification)
    }

    // ---------------------------------------------------------------------------------------------
    // Display Metrics & Position Persistence
    // ---------------------------------------------------------------------------------------------

    private fun getScreenWidthHeight(): Pair<Int, Int> {
        return if (HTarget.R) {
            val b = windowManager.maximumWindowMetrics.bounds
            b.width().coerceAtLeast(1) to b.height().coerceAtLeast(1)
        } else {
            val dm = DisplayMetrics()
            @Suppress("DEPRECATION")
            windowManager.defaultDisplay.getRealMetrics(dm)
            dm.widthPixels.coerceAtLeast(1) to dm.heightPixels.coerceAtLeast(1)
        }
    }

    private fun getRealScreenLongShort(): Pair<Int, Int> {
        val (w, h) = getScreenWidthHeight()
        return max(w, h) to min(w, h)
    }

    private fun clampBubbleParamsToScreen(lp: WindowManager.LayoutParams, view: View) {
        val (w, h) = getScreenWidthHeight()
        val bw = view.width.takeIf { it > 0 } ?: (56f * density).toInt()
        val bh = view.height.takeIf { it > 0 } ?: (56f * density).toInt()
        lp.x = lp.x.coerceIn(0, (w - bw).coerceAtLeast(0))
        lp.y = lp.y.coerceIn(0, (h - bh).coerceAtLeast(0))
    }

    private fun isLandscape(): Boolean =
        appContext.resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE

    private fun loadBubblePosition(screenW: Int, screenH: Int, sizePx: Int): Pair<Int, Int> {
        val suffix = if (isLandscape()) "land" else "port"
        val defaultX = (24f * density).toInt()
        val defaultY = (140f * density).toInt()
        val x = prefs.getInt("neural_bubble_${suffix}_x", defaultX)
            .coerceIn(0, (screenW - sizePx).coerceAtLeast(0))
        val y = prefs.getInt("neural_bubble_${suffix}_y", defaultY)
            .coerceIn(0, (screenH - sizePx).coerceAtLeast(0))
        return x to y
    }

    private fun saveBubblePosition(x: Int, y: Int) {
        val suffix = if (isLandscape()) "land" else "port"
        prefs.edit()
            .putInt("neural_bubble_${suffix}_x", x)
            .putInt("neural_bubble_${suffix}_y", y)
            .apply()
    }

    private fun dp(value: Int): Int = (value * density).roundToInt()

    private companion object {
        const val PREFS_NAME = "autoclick_prefs"
    }
}
