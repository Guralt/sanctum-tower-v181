package com.sanctum.tower.autoclick.overlay

import android.annotation.SuppressLint
import android.content.Context
import android.content.res.Configuration
import android.graphics.PixelFormat
import android.os.Handler
import android.text.InputType
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.WindowInsets
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.LinearLayout
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.vectordrawable.graphics.drawable.AnimatedVectorDrawableCompat
import com.google.android.material.button.MaterialButton
import com.google.android.material.materialswitch.MaterialSwitch
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import com.google.android.material.textview.MaterialTextView
import com.sanctum.tower.R
import com.sanctum.tower.autoclick.AutoClickLog
import com.sanctum.tower.autoclick.model.AutoClickRuntimeStatus
import com.sanctum.tower.autoclick.model.AutoClickScenario
import com.sanctum.tower.autoclick.model.EngineRunState
import com.sanctum.tower.autoclick.model.RegularAction
import com.sanctum.tower.autoclick.model.newId
import com.sanctum.tower.autoclick.permissions.AutoClickPermissions
import com.sanctum.tower.autoclick.storage.AutoClickRepository
import com.sanctum.tower.utils.HTarget
import com.sanctum.tower.utils.HUI

/**
 * Simple Mode (ScenarioMode.REGULAR) floating overlay controller:
 * - Main Toolbar: 5 vertical Sanctum-glass buttons matching Klick'r DumbMainMenu
 *   (Play/Pause morph, Stop, Show Actions, Settings, Move). While RUNNING, hides items 2..4.
 * - Actions Submenu: 5 vertical buttons matching Klick'r DumbScenarioBriefMenu
 *   (Back, Record, Add +, Hide Overlay, Move) + all-markers full-screen canvas & brief pager.
 * - Unified Ordered Actions Panel (drag-to-reorder) + inline Action Detail view
 *   (Name, Duration, Repeat + EdgeGlow Infinity, Repeat Delay, Position Pickers, Save).
 * - Centered static Scenario Settings card.
 */
class SimpleOverlayController(
    private val appContext: Context,
    private val themedContext: Context,
    private val windowManager: WindowManager,
    private val mainHandler: Handler,
    private val overlayWindowTypeProvider: () -> Int,
    private val onPlayPauseClick: () -> Unit,
    private val onStopClick: () -> Unit,
    private val onScenarioUpdated: (AutoClickScenario.RegularScenario) -> Unit,
    private val onTryAction: (RegularAction, Boolean, () -> Unit) -> Unit,
    private val onRequestPickPoint: (
        initX: Int?,
        initY: Int?,
        onPicked: (Int, Int) -> Unit,
        onCancelled: () -> Unit
    ) -> Unit,
    private val onRequestPickSwipe: (
        step: RegularAction.Swipe?,
        onPicked: (SwipeGesturePickerView.SwipePickResult) -> Unit,
        onCancelled: () -> Unit
    ) -> Unit
) {

    private val prefs by lazy { appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE) }

    private var scenario: AutoClickScenario.RegularScenario? = null
    private var lastStatus: AutoClickRuntimeStatus = AutoClickRuntimeStatus()

    private var mainMenuView: View? = null
    private var mainMenuParams: WindowManager.LayoutParams? = null
    private var lastIsPlaying: Boolean? = null

    private var actionsMenuView: View? = null
    private var actionsMenuParams: WindowManager.LayoutParams? = null

    private var briefScreenView: View? = null
    private var briefScreenParams: WindowManager.LayoutParams? = null
    private var briefPreviewView: DumbStepBriefView? = null

    private var modalDialogView: View? = null

    private var actionsPanelAdapter: DumbActionsListAdapter? = null
    private var actionsPanelTitleTv: MaterialTextView? = null
    private var actionsPanelEmptyTv: MaterialTextView? = null
    private var actionsPanelRv: RecyclerView? = null

    private var inActionsSubmenu = false
    private var isRecordingMode = false
    private var isBriefHidden = false
    private var selectedStepIndex = 0
    private var temporarilyHidden = false
    private var detailPreviewOverride: Pair<Int, RegularAction>? = null
    private var actionsPanelOpenedFromSettings = false

    fun show(sc: AutoClickScenario.RegularScenario, status: AutoClickRuntimeStatus): Boolean {
        scenario = sc
        lastStatus = status
        temporarilyHidden = false
        clampSelectedIndex()

        if (inActionsSubmenu) {
            if (actionsMenuView == null && !attachActionsSubmenu()) {
                return false
            }
            actionsMenuView?.visibility = View.VISIBLE
            briefScreenView?.visibility = if (isBriefHidden) View.GONE else View.VISIBLE
            renderBriefState()
            return true
        }

        if (mainMenuView == null) {
            if (!attachMainMenu()) {
                return false
            }
        } else {
            mainMenuView?.visibility = View.VISIBLE
            mainMenuParams?.let { lp ->
                clampMenuParamsToScreen(lp, mainMenuView!!)
                runCatching { windowManager.updateViewLayout(mainMenuView!!, lp) }
            }
        }
        updateStatus(status, sc)
        return true
    }

    fun updateScenario(sc: AutoClickScenario.RegularScenario) {
        scenario = sc
        clampSelectedIndex()
        refreshStepUi("update_scenario")
    }

    fun updateStatus(status: AutoClickRuntimeStatus, latestScenario: AutoClickScenario.RegularScenario? = null) {
        lastStatus = status
        if (latestScenario != null) {
            scenario = latestScenario
            clampSelectedIndex()
        }
        if (status.state == EngineRunState.RUNNING && inActionsSubmenu) {
            exitActionsSubmenuToMain()
        }
        updateMainToolbarState()
    }

    fun setTemporarilyVisible(visible: Boolean) {
        temporarilyHidden = !visible
        if (inActionsSubmenu) {
            actionsMenuView?.visibility = if (visible) View.VISIBLE else View.INVISIBLE
            briefScreenView?.visibility = if (visible && !isBriefHidden) View.VISIBLE else View.GONE
        } else {
            mainMenuView?.visibility = if (visible) View.VISIBLE else View.INVISIBLE
        }
    }

    fun hideAll() {
        dismissModalDialog()
        removeActionsWindows()
        removeMainWindow()
        inActionsSubmenu = false
        isRecordingMode = false
        isBriefHidden = false
        temporarilyHidden = false
        detailPreviewOverride = null
        actionsPanelOpenedFromSettings = false
        lastIsPlaying = null
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun attachMainMenu(): Boolean {
        val attachCheck = AutoClickPermissions.checkOverlayAttachable(appContext)
        AutoClickLog.d(
            "SimpleMainMenu precheck canDraw=${attachCheck.canDrawOverlays} " +
                "appOps=${attachCheck.appOpsMode} vivoFloat=${attachCheck.vivoFloatState} " +
                "attachable=${attachCheck.attachable}"
        )
        if (!attachCheck.attachable) {
            AutoClickLog.e("SimpleMainMenu attach aborted: overlay gate blocked")
            return false
        }

        val view = try {
            LayoutInflater.from(themedContext).inflate(R.layout.overlay_autoclick_controls, null)
        } catch (t: Throwable) {
            AutoClickLog.e("SimpleMainMenu inflate FAILED: ${t::class.java.simpleName}: ${t.message}", t)
            return false
        }

        val lp = createToolbarLayoutParams(loadToolbarPosition())

        val btnPlay = view.findViewById<ImageButton>(R.id.btn_dumb_play)
        val btnStop = view.findViewById<ImageButton>(R.id.btn_dumb_stop)
        val btnShowActions = view.findViewById<ImageButton>(R.id.btn_dumb_show_actions)
        val btnSettings = view.findViewById<ImageButton>(R.id.btn_dumb_settings)
        val btnMove = view.findViewById<ImageButton>(R.id.btn_dumb_move)

        btnPlay.setOnClickListener {
            val sc = scenario ?: return@setOnClickListener
            if (sc.steps.isEmpty()) return@setOnClickListener
            onPlayPauseClick()
        }
        btnStop.setOnClickListener { onStopClick() }
        btnShowActions.setOnClickListener {
            if (lastStatus.state == EngineRunState.RUNNING) return@setOnClickListener
            openActionsSubmenu()
        }
        btnSettings.setOnClickListener {
            if (lastStatus.state == EngineRunState.RUNNING) return@setOnClickListener
            showScenarioSettingsDialog()
        }
        bindMoveTouchListener(btnMove, view, lp)

        return try {
            windowManager.addView(view, lp)
            mainMenuView = view
            mainMenuParams = lp
            lastIsPlaying = null
            AutoClickLog.d("SimpleMainMenu addView OK x=${lp.x} y=${lp.y}")
            true
        } catch (t: Throwable) {
            AutoClickLog.e("SimpleMainMenu addView FAILED: ${t::class.java.simpleName}: ${t.message}", t)
            false
        }
    }

    private fun removeMainWindow() {
        mainMenuView?.let { v ->
            runCatching { windowManager.removeView(v) }
        }
        mainMenuView = null
        mainMenuParams = null
        lastIsPlaying = null
    }

    private fun updateMainToolbarState() {
        val view = mainMenuView ?: return
        val sc = scenario ?: return
        val isPlaying = lastStatus.state == EngineRunState.RUNNING
        val canPlay = sc.steps.isNotEmpty()

        val btnPlay = view.findViewById<ImageButton>(R.id.btn_dumb_play)
        val btnStop = view.findViewById<ImageButton>(R.id.btn_dumb_stop)
        val btnShowActions = view.findViewById<ImageButton>(R.id.btn_dumb_show_actions)
        val btnSettings = view.findViewById<ImageButton>(R.id.btn_dumb_settings)

        btnPlay.isEnabled = canPlay
        btnPlay.alpha = if (canPlay) 1f else 0.38f
        btnPlay.contentDescription = appContext.getString(
            if (isPlaying) R.string.autoclick_menu_pause else R.string.autoclick_menu_play
        )

        val previousPlaying = lastIsPlaying
        if (previousPlaying == null) {
            btnPlay.setImageResource(
                if (isPlaying) R.drawable.ic_autoclick_pause else R.drawable.ic_autoclick_play_arrow
            )
            lastIsPlaying = isPlaying
        } else if (previousPlaying != isPlaying) {
            lastIsPlaying = isPlaying
            val animRes = if (isPlaying) {
                R.drawable.anim_autoclick_play_pause
            } else {
                R.drawable.anim_autoclick_pause_play
            }
            val fallbackRes = if (isPlaying) {
                R.drawable.ic_autoclick_pause
            } else {
                R.drawable.ic_autoclick_play_arrow
            }
            val animated = runCatching {
                AnimatedVectorDrawableCompat.create(themedContext, animRes)
            }.getOrNull()
            if (animated != null) {
                btnPlay.setImageDrawable(animated)
                animated.start()
            } else {
                btnPlay.setImageResource(fallbackRes)
            }
        }

        // 1:1 Klick'r DumbMainMenu behavior: while playing, hide Stop, Show Actions, and Settings.
        val secondaryVisibility = if (isPlaying) View.GONE else View.VISIBLE
        btnStop.visibility = secondaryVisibility
        btnShowActions.visibility = secondaryVisibility
        btnSettings.visibility = secondaryVisibility
    }

    private fun openActionsSubmenu(): Boolean {
        AutoClickLog.d("SimpleOverlay opening Actions Submenu")
        dismissModalDialog()
        mainMenuParams?.let { saveToolbarPosition(it.x, it.y) }
        inActionsSubmenu = true
        isRecordingMode = false
        isBriefHidden = false
        detailPreviewOverride = null
        actionsPanelOpenedFromSettings = false
        removeMainWindow()
        if (!attachActionsSubmenu()) {
            inActionsSubmenu = false
            attachMainMenu()
            updateMainToolbarState()
            return false
        }
        return true
    }

    private fun exitActionsSubmenuToMain() {
        AutoClickLog.d("SimpleOverlay returning to Main Toolbar")
        dismissModalDialog()
        briefPreviewView?.setRecordingMode(false)
        actionsMenuParams?.let { saveToolbarPosition(it.x, it.y) }
        inActionsSubmenu = false
        isRecordingMode = false
        isBriefHidden = false
        detailPreviewOverride = null
        actionsPanelOpenedFromSettings = false
        removeActionsWindows()
        attachMainMenu()
        updateMainToolbarState()
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun attachActionsSubmenu(): Boolean {
        val inflater = LayoutInflater.from(themedContext)
        val screenView = try {
            inflater.inflate(R.layout.overlay_autoclick_dumb_brief, null)
        } catch (t: Throwable) {
            AutoClickLog.e("SimpleActions brief inflate FAILED: ${t.message}", t)
            return false
        }
        val menuView = try {
            inflater.inflate(R.layout.overlay_autoclick_dumb_actions_menu, null)
        } catch (t: Throwable) {
            AutoClickLog.e("SimpleActions menu inflate FAILED: ${t.message}", t)
            return false
        }

        val screenLp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            overlayWindowTypeProvider(),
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

        val menuLp = createToolbarLayoutParams(loadToolbarPosition())

        val previewHost = screenView.findViewById<FrameLayout>(R.id.dumb_brief_preview_host)
        val preview = DumbStepBriefView(themedContext).apply {
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        }
        previewHost.addView(preview)
        applyRecordBannerCutoutInset(screenView)

        val addedScreen = runCatching { windowManager.addView(screenView, screenLp) }
            .onFailure { t ->
                AutoClickLog.e("SimpleActions brief addView FAILED: ${t.message}", t)
            }
            .isSuccess
        if (!addedScreen) return false

        val addedMenu = runCatching { windowManager.addView(menuView, menuLp) }
            .onFailure { t ->
                AutoClickLog.e("SimpleActions menu addView FAILED: ${t.message}", t)
            }
            .isSuccess
        if (!addedMenu) {
            runCatching { windowManager.removeView(screenView) }
            return false
        }

        briefScreenView = screenView
        briefScreenParams = screenLp
        briefPreviewView = preview
        actionsMenuView = menuView
        actionsMenuParams = menuLp

        wireActionsSubmenuButtons(menuView, menuLp)
        wireBriefPagerButtons(screenView)
        renderBriefState()
        return true
    }

    private fun removeActionsWindows() {
        briefPreviewView?.setRecordingMode(false)
        actionsMenuView?.let { v -> runCatching { windowManager.removeView(v) } }
        actionsMenuView = null
        actionsMenuParams = null

        briefScreenView?.let { v -> runCatching { windowManager.removeView(v) } }
        briefScreenView = null
        briefScreenParams = null
        briefPreviewView = null
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun wireActionsSubmenuButtons(
        menuView: View,
        menuLp: WindowManager.LayoutParams
    ) {
        val btnBack = menuView.findViewById<ImageButton>(R.id.btn_actions_back)
        val btnRecord = menuView.findViewById<ImageButton>(R.id.btn_actions_record)
        val btnAdd = menuView.findViewById<ImageButton>(R.id.btn_actions_add)
        val btnHide = menuView.findViewById<ImageButton>(R.id.btn_actions_hide)
        val btnMove = menuView.findViewById<ImageButton>(R.id.btn_actions_move)

        btnBack.setOnClickListener {
            if (isRecordingMode) {
                toggleRecordingMode(false)
            } else {
                exitActionsSubmenuToMain()
            }
        }

        btnRecord.setOnClickListener {
            dismissModalDialog()
            toggleRecordingMode(!isRecordingMode)
        }

        btnAdd.setOnClickListener {
            if (isRecordingMode) toggleRecordingMode(false)
            showActionTypeChoiceDialog(returnToPanel = false)
        }

        btnHide.setOnClickListener {
            if (isRecordingMode) toggleRecordingMode(false)
            setBriefOverlayHidden(!isBriefHidden)
            AutoClickLog.d("SimpleOverlay brief visibility toggled isHidden=$isBriefHidden")
        }

        bindMoveTouchListener(btnMove, menuView, menuLp)
    }

    private fun wireBriefPagerButtons(screenView: View) {
        screenView.findViewById<ImageButton>(R.id.btn_brief_prev).setOnClickListener {
            val steps = scenario?.steps ?: return@setOnClickListener
            if (steps.isEmpty()) return@setOnClickListener
            selectedStepIndex = if (selectedStepIndex > 0) selectedStepIndex - 1 else steps.lastIndex
            renderBriefState()
        }

        screenView.findViewById<ImageButton>(R.id.btn_brief_next).setOnClickListener {
            val steps = scenario?.steps ?: return@setOnClickListener
            if (steps.isEmpty()) return@setOnClickListener
            selectedStepIndex = if (selectedStepIndex < steps.lastIndex) selectedStepIndex + 1 else 0
            renderBriefState()
        }

        screenView.findViewById<View>(R.id.layout_brief_header).setOnClickListener {
            showActionsPanel(openStepIndex = null, openedFromSettings = false)
        }

        screenView.findViewById<ImageButton>(R.id.btn_brief_list).setOnClickListener {
            showActionsPanel(openStepIndex = null, openedFromSettings = false)
        }

        screenView.findViewById<ImageButton>(R.id.btn_brief_move_prev).setOnClickListener {
            swapStep(selectedStepIndex, selectedStepIndex - 1)
        }

        screenView.findViewById<ImageButton>(R.id.btn_brief_move_next).setOnClickListener {
            swapStep(selectedStepIndex, selectedStepIndex + 1)
        }

        screenView.findViewById<ImageButton>(R.id.btn_brief_try).setOnClickListener {
            val sc = scenario ?: return@setOnClickListener
            val step = sc.steps.getOrNull(selectedStepIndex) ?: return@setOnClickListener
            setTemporarilyVisible(false)
            mainHandler.postDelayed({
                onTryAction(step, sc.randomize) {
                    mainHandler.postDelayed({
                        if (inActionsSubmenu) setTemporarilyVisible(true)
                    }, 180L)
                }
            }, 90L)
        }

        screenView.findViewById<ImageButton>(R.id.btn_brief_edit).setOnClickListener {
            if (scenario?.steps?.getOrNull(selectedStepIndex) == null) return@setOnClickListener
            showActionsPanel(openStepIndex = selectedStepIndex, openedFromSettings = false)
        }

        screenView.findViewById<ImageButton>(R.id.btn_brief_delete).setOnClickListener {
            val sc = scenario ?: return@setOnClickListener
            val step = sc.steps.getOrNull(selectedStepIndex) ?: return@setOnClickListener
            val nextSteps = sc.steps.filterNot { it.id == step.id }
            val updated = sc.copy(steps = nextSteps)
            commitScenarioChange(
                updated,
                nextIndex = selectedStepIndex.coerceAtMost((nextSteps.size - 1).coerceAtLeast(0))
            )
        }
    }

    private fun toggleRecordingMode(enable: Boolean) {
        isRecordingMode = enable
        if (enable && isBriefHidden) {
            setBriefOverlayHidden(false)
        }
        briefPreviewView?.setRecordingMode(enable) { recorded ->
            mainHandler.post {
                // Always clear preview recording flag so canvas never remains stuck in recording mode.
                briefPreviewView?.setRecordingMode(false)
                isRecordingMode = false
                if (!inActionsSubmenu) {
                    AutoClickLog.w("SimpleOverlay record callback ignored: exited Actions Submenu")
                    return@post
                }
                if (recorded == null) {
                    AutoClickLog.w("SimpleOverlay record returned null (cancelled)")
                    HUI.showToast(R.string.autoclick_dumb_record_cancelled)
                    renderBriefState()
                    return@post
                }

                val created = when (recorded) {
                    is GestureRecorder.RecordedTouchAction.Click -> {
                        HUI.showToast(
                            appContext.getString(R.string.autoclick_dumb_recorded_click, recorded.x, recorded.y)
                        )
                        RegularAction.Click(
                            x = recorded.x,
                            y = recorded.y,
                            pressDurationMs = recorded.pressDurationMs
                        )
                    }
                    is GestureRecorder.RecordedTouchAction.Swipe -> {
                        HUI.showToast(
                            appContext.getString(R.string.autoclick_dumb_recorded_swipe, recorded.swipeDurationMs)
                        )
                        RegularAction.Swipe(
                            fromX = recorded.fromX,
                            fromY = recorded.fromY,
                            toX = recorded.toX,
                            toY = recorded.toY,
                            swipeDurationMs = recorded.swipeDurationMs,
                            waypoints = recorded.waypoints
                        )
                    }
                }
                insertOrAppendAction(created)
            }
        }
        renderBriefState()
    }

    private fun setBriefOverlayHidden(hidden: Boolean) {
        isBriefHidden = hidden
        val screenView = briefScreenView
        val screenLp = briefScreenParams
        if (screenView != null && screenLp != null) {
            if (hidden) {
                screenLp.flags = screenLp.flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                screenView.visibility = View.GONE
            } else {
                screenLp.flags = screenLp.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE.inv()
                screenView.visibility = if (temporarilyHidden) View.GONE else View.VISIBLE
            }
            runCatching { windowManager.updateViewLayout(screenView, screenLp) }
        }
        renderBriefState()
    }

    private fun renderBriefState() {
        val screenView = briefScreenView ?: return
        val menuView = actionsMenuView
        val sc = scenario ?: return
        clampSelectedIndex()

        val recordBanner = screenView.findViewById<View>(R.id.layout_dumb_record_banner)
        val pagerCard = screenView.findViewById<View>(R.id.card_dumb_brief_pager)
        val tvTitle = screenView.findViewById<MaterialTextView>(R.id.tv_brief_title)
        val tvSub = screenView.findViewById<MaterialTextView>(R.id.tv_brief_subtitle)
        val tvEmpty = screenView.findViewById<MaterialTextView>(R.id.tv_brief_empty)
        val actionsRow = screenView.findViewById<View>(R.id.layout_brief_step_actions)
        val btnPrev = screenView.findViewById<ImageButton>(R.id.btn_brief_prev)
        val btnNext = screenView.findViewById<ImageButton>(R.id.btn_brief_next)
        val btnMovePrev = screenView.findViewById<ImageButton>(R.id.btn_brief_move_prev)
        val btnMoveNext = screenView.findViewById<ImageButton>(R.id.btn_brief_move_next)

        menuView?.let { mv ->
            val btnRec = mv.findViewById<ImageButton>(R.id.btn_actions_record)
            val btnHide = mv.findViewById<ImageButton>(R.id.btn_actions_hide)
            btnRec.setBackgroundResource(
                if (isRecordingMode) R.drawable.bg_glass_tile else android.R.color.transparent
            )
            btnHide.setImageResource(
                if (isBriefHidden) R.drawable.ic_outline_visibility_off else R.drawable.ic_outline_visibility
            )
            btnHide.setColorFilter(
                themedContext.getColor(
                    if (isBriefHidden) R.color.color_sanctum_halo else R.color.md_theme_onSurface
                )
            )
        }

        if (isRecordingMode) {
            recordBanner.visibility = View.VISIBLE
            pagerCard.visibility = View.GONE
            return
        }

        recordBanner.visibility = View.GONE
        pagerCard.visibility = View.VISIBLE

        val steps = sc.steps
        if (steps.isEmpty()) {
            tvTitle.text = appContext.getString(R.string.autoclick_dumb_step_counter, 0, 0)
            tvSub.text = sc.name
            tvEmpty.visibility = View.VISIBLE
            actionsRow.visibility = View.GONE
            btnPrev.isEnabled = false
            btnPrev.alpha = 0.35f
            btnNext.isEnabled = false
            btnNext.alpha = 0.35f
            briefPreviewView?.setActionsPreview(emptyList(), 0)
            return
        }

        val idx = selectedStepIndex.coerceIn(0, steps.lastIndex)
        val override = detailPreviewOverride
        val previewSteps = if (override != null && override.first == idx) {
            steps.mapIndexed { i, s -> if (i == idx) override.second else s }
        } else {
            steps
        }
        val step = previewSteps[idx]
        val counter = appContext.getString(R.string.autoclick_dumb_step_counter, idx + 1, steps.size)
        tvEmpty.visibility = View.GONE
        actionsRow.visibility = View.VISIBLE

        val navMulti = steps.size > 1
        btnPrev.isEnabled = navMulti
        btnPrev.alpha = if (navMulti) 1f else 0.35f
        btnNext.isEnabled = navMulti
        btnNext.alpha = if (navMulti) 1f else 0.35f
        btnMovePrev.isEnabled = idx > 0
        btnMovePrev.alpha = if (idx > 0) 1f else 0.35f
        btnMoveNext.isEnabled = idx < steps.lastIndex
        btnMoveNext.alpha = if (idx < steps.lastIndex) 1f else 0.35f

        val (stepTitle, stepSub) = describeStep(step)
        tvTitle.text = "$counter • $stepTitle"
        tvSub.text = stepSub
        briefPreviewView?.setActionsPreview(previewSteps, idx)
    }

    private fun defaultNameFor(step: RegularAction): String = when (step) {
        is RegularAction.Click -> "Click"
        is RegularAction.Swipe -> "Swipe"
        is RegularAction.Pause -> "Pause"
    }

    private fun describeStep(step: RegularAction): Pair<String, String> {
        val displayName = step.name.ifBlank { defaultNameFor(step) }
        val repeatSuffix = when {
            step.isInfinite -> " (${appContext.getString(R.string.autoclick_dumb_action_repeat_badge_inf)})"
            step.repeatCount > 1 -> " (×${step.repeatCount})"
            else -> ""
        }
        val title = "$displayName$repeatSuffix"
        val sub = when (step) {
            is RegularAction.Click -> {
                appContext.getString(R.string.autoclick_dumb_action_summary_click, step.x, step.y, step.pressDurationMs)
            }
            is RegularAction.Swipe -> {
                appContext.getString(
                    R.string.autoclick_dumb_action_summary_swipe,
                    step.fromX,
                    step.fromY,
                    step.toX,
                    step.toY,
                    step.swipeDurationMs
                )
            }
            is RegularAction.Pause -> {
                appContext.getString(R.string.autoclick_dumb_action_summary_pause, step.pauseDurationMs)
            }
        }
        return title to sub
    }

    private fun swapStep(fromIndex: Int, toIndex: Int) {
        val sc = scenario ?: return
        if (fromIndex !in sc.steps.indices || toIndex !in sc.steps.indices) return
        val mutable = sc.steps.toMutableList()
        val item = mutable.removeAt(fromIndex)
        mutable.add(toIndex, item)
        commitScenarioChange(sc.copy(steps = mutable), nextIndex = toIndex)
    }

    private fun insertOrAppendAction(action: RegularAction): Int {
        val sc = scenario ?: return -1
        if (isBriefHidden) {
            setBriefOverlayHidden(false)
        }
        val mutable = sc.steps.toMutableList()
        val insertPos = if (mutable.isEmpty()) 0 else (selectedStepIndex + 1).coerceAtMost(mutable.size)
        mutable.add(insertPos, action)
        AutoClickLog.d(
            "SimpleOverlay insertOrAppendAction type=${action::class.java.simpleName} " +
                "name=\"${action.name}\" pos=$insertPos newTotal=${mutable.size}"
        )
        commitScenarioChange(sc.copy(steps = mutable), nextIndex = insertPos)
        return insertPos
    }

    private fun replaceStep(updatedStep: RegularAction) {
        val sc = scenario ?: return
        val nextSteps = sc.steps.map { if (it.id == updatedStep.id) updatedStep else it }
        val idx = nextSteps.indexOfFirst { it.id == updatedStep.id }.takeIf { it >= 0 } ?: selectedStepIndex
        AutoClickLog.d(
            "SimpleOverlay replaceStep idx=$idx id=${updatedStep.id} " +
                "name=\"${updatedStep.name}\" repeat=${updatedStep.repeatCount} inf=${updatedStep.isInfinite}"
        )
        commitScenarioChange(sc.copy(steps = nextSteps), nextIndex = idx)
    }

    private fun commitScenarioChange(updated: AutoClickScenario.RegularScenario, nextIndex: Int = selectedStepIndex) {
        scenario = updated
        selectedStepIndex = nextIndex
        clampSelectedIndex()
        onScenarioUpdated(updated)
        refreshStepUi("commit")
    }

    private fun refreshStepUi(reason: String) {
        updateMainToolbarState()
        AutoClickLog.d(
            "SimpleOverlay refreshStepUi reason=$reason steps=${scenario?.steps?.size ?: 0} " +
                "selected=$selectedStepIndex inActionsSubmenu=$inActionsSubmenu " +
                "panelOpen=${actionsPanelAdapter != null} " +
                "previewAttached=${briefPreviewView?.isAttachedToWindow} " +
                "briefHidden=$isBriefHidden tempHidden=$temporarilyHidden"
        )
        if (inActionsSubmenu) {
            briefScreenView?.visibility = if (!isBriefHidden && !temporarilyHidden) View.VISIBLE else View.GONE
            renderBriefState()
            briefPreviewView?.invalidate()
        }
        refreshListUi()
    }

    private fun refreshListUi() {
        val adapter = actionsPanelAdapter ?: return
        val steps = scenario?.steps.orEmpty()
        actionsPanelTitleTv?.text = appContext.getString(R.string.autoclick_dumb_actions_panel_title, steps.size)
        adapter.submitList(steps)
        actionsPanelEmptyTv?.visibility = if (steps.isEmpty()) View.VISIBLE else View.GONE
        actionsPanelRv?.visibility = if (steps.isEmpty()) View.GONE else View.VISIBLE
    }

    private fun clampSelectedIndex() {
        val size = scenario?.steps?.size ?: 0
        selectedStepIndex = if (size == 0) 0 else selectedStepIndex.coerceIn(0, size - 1)
    }

    private fun showActionsPanel(
        openStepIndex: Int? = null,
        draftOverride: RegularAction? = null,
        openedFromSettings: Boolean = actionsPanelOpenedFromSettings
    ) {
        actionsPanelOpenedFromSettings = openedFromSettings
        val view = attachModalOverlay(R.layout.dialog_autoclick_dumb_actions_panel, focusable = true)
            ?: return

        val backdrop = view.findViewById<View>(R.id.dialog_actions_panel_backdrop)
        val card = view.findViewById<View>(R.id.dialog_actions_panel_card)
        val btnBack = view.findViewById<ImageButton>(R.id.btn_panel_back)
        val tvPanelTitle = view.findViewById<MaterialTextView>(R.id.tv_panel_title)
        val btnAdd = view.findViewById<ImageButton>(R.id.btn_panel_add)
        val btnClose = view.findViewById<ImageButton>(R.id.btn_panel_close)

        val containerList = view.findViewById<View>(R.id.container_actions_list)
        val tvEmpty = view.findViewById<MaterialTextView>(R.id.tv_actions_empty)
        val rvActions = view.findViewById<RecyclerView>(R.id.rv_dumb_actions)
        val containerDetail = view.findViewById<View>(R.id.container_action_detail)

        val etDetailName = view.findViewById<TextInputEditText>(R.id.et_detail_name)
        val tilDetailDuration = view.findViewById<TextInputLayout>(R.id.til_detail_duration)
        val etDetailDuration = view.findViewById<TextInputEditText>(R.id.et_detail_duration)
        val tilDetailRepeat = view.findViewById<TextInputLayout>(R.id.til_detail_repeat)
        val etDetailRepeat = view.findViewById<TextInputEditText>(R.id.et_detail_repeat)
        val btnDetailInfinite = view.findViewById<EdgeGlowToggleButton>(R.id.btn_detail_infinite)
        val tvDetailWarning = view.findViewById<MaterialTextView>(R.id.tv_detail_infinite_warning)
        val etDetailRepeatDelay = view.findViewById<TextInputEditText>(R.id.et_detail_repeat_delay)

        val layoutPosClick = view.findViewById<View>(R.id.layout_detail_pos_click)
        val etClickX = view.findViewById<TextInputEditText>(R.id.et_detail_click_x)
        val etClickY = view.findViewById<TextInputEditText>(R.id.et_detail_click_y)
        val btnPickClick = view.findViewById<MaterialButton>(R.id.btn_detail_pick_click)

        val layoutPosSwipe = view.findViewById<View>(R.id.layout_detail_pos_swipe)
        val etFromX = view.findViewById<TextInputEditText>(R.id.et_detail_from_x)
        val etFromY = view.findViewById<TextInputEditText>(R.id.et_detail_from_y)
        val etToX = view.findViewById<TextInputEditText>(R.id.et_detail_to_x)
        val etToY = view.findViewById<TextInputEditText>(R.id.et_detail_to_y)
        val btnPickSwipe = view.findViewById<MaterialButton>(R.id.btn_detail_pick_swipe)

        val btnDetailSave = view.findViewById<MaterialButton>(R.id.btn_detail_save)

        var activeDetailIndex: Int? = null
        actionsPanelTitleTv = tvPanelTitle
        actionsPanelEmptyTv = tvEmpty
        actionsPanelRv = rvActions

        fun closeActionsPanelRespectingOrigin(reason: String) {
            val returnToSettings = actionsPanelOpenedFromSettings
            actionsPanelOpenedFromSettings = false
            detailPreviewOverride = null
            dismissModalDialog()
            refreshStepUi(reason)
            if (returnToSettings) {
                showScenarioSettingsDialog()
            }
        }

        fun enterListMode() {
            activeDetailIndex = null
            detailPreviewOverride = null
            containerDetail.visibility = View.GONE
            containerList.visibility = View.VISIBLE
            btnBack.visibility = View.GONE
            btnAdd.visibility = View.VISIBLE
            refreshListUi()
            renderBriefState()
            briefPreviewView?.invalidate()
        }

        fun enterDetailMode(stepIndex: Int, overrideStep: RegularAction? = null) {
            val sc = scenario ?: return
            val baseStep = sc.steps.getOrNull(stepIndex) ?: run {
                enterListMode()
                return
            }
            val step = overrideStep ?: baseStep
            detailPreviewOverride = if (overrideStep != null) stepIndex to overrideStep else null
            activeDetailIndex = stepIndex
            selectedStepIndex = stepIndex
            renderBriefState()
            briefPreviewView?.invalidate()

            containerList.visibility = View.GONE
            containerDetail.visibility = View.VISIBLE
            btnBack.visibility = View.VISIBLE
            btnAdd.visibility = View.GONE

            val typeTitle = when (step) {
                is RegularAction.Click -> appContext.getString(R.string.autoclick_dumb_action_click_title)
                is RegularAction.Swipe -> appContext.getString(R.string.autoclick_dumb_action_swipe_title)
                is RegularAction.Pause -> appContext.getString(R.string.autoclick_dumb_action_wait_title)
            }
            tvPanelTitle.text = appContext.getString(
                R.string.autoclick_dumb_action_detail_title,
                stepIndex + 1,
                typeTitle
            )

            etDetailName.setText(step.name.ifBlank { defaultNameFor(step) })
            etDetailRepeatDelay.setText(step.repeatDelayMs.coerceAtLeast(0L).toString())

            var infiniteChecked = step.isInfinite
            var savedNumericRepeat = step.repeatCount.coerceAtLeast(1)

            fun syncInfiniteUi(isInf: Boolean) {
                if (isInf) {
                    val typed = etDetailRepeat.text?.toString()?.toIntOrNull()
                    if (typed != null && typed >= 1) {
                        savedNumericRepeat = typed
                    }
                    etDetailRepeat.isEnabled = false
                    etDetailRepeat.setText("")
                    tilDetailRepeat.hint = appContext.getString(R.string.autoclick_dumb_action_infinite_hint)
                } else {
                    etDetailRepeat.isEnabled = true
                    tilDetailRepeat.hint = appContext.getString(R.string.autoclick_dumb_action_repeat_hint)
                    if (etDetailRepeat.text.isNullOrBlank()) {
                        etDetailRepeat.setText(savedNumericRepeat.coerceAtLeast(1).toString())
                    }
                }
                val totalSteps = scenario?.steps?.size ?: 0
                val blocksFollowing = isInf && stepIndex < totalSteps - 1
                tvDetailWarning.visibility = if (blocksFollowing) View.VISIBLE else View.GONE
            }

            btnDetailInfinite.setChecked(infiniteChecked, animate = false)
            if (!infiniteChecked) {
                etDetailRepeat.setText(savedNumericRepeat.toString())
            }
            syncInfiniteUi(infiniteChecked)

            btnDetailInfinite.setOnClickListener {
                infiniteChecked = !infiniteChecked
                btnDetailInfinite.setChecked(infiniteChecked, animate = true)
                syncInfiniteUi(infiniteChecked)
            }

            when (step) {
                is RegularAction.Click -> {
                    tilDetailDuration.hint = appContext.getString(R.string.autoclick_dumb_click_press_hint)
                    etDetailDuration.setText(step.pressDurationMs.toString())
                    layoutPosClick.visibility = View.VISIBLE
                    layoutPosSwipe.visibility = View.GONE
                    etClickX.setText(step.x.toString())
                    etClickY.setText(step.y.toString())
                }
                is RegularAction.Swipe -> {
                    tilDetailDuration.hint = appContext.getString(R.string.autoclick_dumb_swipe_duration_hint)
                    etDetailDuration.setText(step.swipeDurationMs.toString())
                    layoutPosClick.visibility = View.GONE
                    layoutPosSwipe.visibility = View.VISIBLE
                    etFromX.setText(step.fromX.toString())
                    etFromY.setText(step.fromY.toString())
                    etToX.setText(step.toX.toString())
                    etToY.setText(step.toY.toString())
                }
                is RegularAction.Pause -> {
                    tilDetailDuration.hint = appContext.getString(R.string.autoclick_dumb_wait_duration_hint)
                    etDetailDuration.setText(step.pauseDurationMs.toString())
                    layoutPosClick.visibility = View.GONE
                    layoutPosSwipe.visibility = View.GONE
                }
            }

            fun buildDraftAction(): RegularAction {
                val nextName = etDetailName.text?.toString()?.trim().orEmpty().ifEmpty { defaultNameFor(step) }
                val nextRepeat = if (infiniteChecked) {
                    savedNumericRepeat.coerceAtLeast(1)
                } else {
                    etDetailRepeat.text?.toString()?.toIntOrNull()?.coerceIn(1, 999_999)
                        ?: savedNumericRepeat.coerceAtLeast(1)
                }
                val nextDelay = etDetailRepeatDelay.text?.toString()?.toLongOrNull()?.coerceIn(0L, 3_600_000L)
                    ?: step.repeatDelayMs.coerceAtLeast(0L)

                return when (step) {
                    is RegularAction.Click -> {
                        val dur = etDetailDuration.text?.toString()?.toLongOrNull()?.coerceIn(1L, 59_999L)
                            ?: step.pressDurationMs
                        val nx = etClickX.text?.toString()?.toIntOrNull()?.coerceAtLeast(0) ?: step.x
                        val ny = etClickY.text?.toString()?.toIntOrNull()?.coerceAtLeast(0) ?: step.y
                        step.copy(
                            name = nextName,
                            x = nx,
                            y = ny,
                            pressDurationMs = dur,
                            repeatCount = nextRepeat,
                            isInfinite = infiniteChecked,
                            repeatDelayMs = nextDelay
                        )
                    }
                    is RegularAction.Swipe -> {
                        val dur = etDetailDuration.text?.toString()?.toLongOrNull()?.coerceIn(1L, 59_999L)
                            ?: step.swipeDurationMs
                        val fx = etFromX.text?.toString()?.toIntOrNull()?.coerceAtLeast(0) ?: step.fromX
                        val fy = etFromY.text?.toString()?.toIntOrNull()?.coerceAtLeast(0) ?: step.fromY
                        val tx = etToX.text?.toString()?.toIntOrNull()?.coerceAtLeast(0) ?: step.toX
                        val ty = etToY.text?.toString()?.toIntOrNull()?.coerceAtLeast(0) ?: step.toY
                        step.copy(
                            name = nextName,
                            fromX = fx,
                            fromY = fy,
                            toX = tx,
                            toY = ty,
                            swipeDurationMs = dur,
                            repeatCount = nextRepeat,
                            isInfinite = infiniteChecked,
                            repeatDelayMs = nextDelay
                        )
                    }
                    is RegularAction.Pause -> {
                        val dur = etDetailDuration.text?.toString()?.toLongOrNull()?.coerceIn(1L, 3_600_000L)
                            ?: step.pauseDurationMs
                        step.copy(
                            name = nextName,
                            pauseDurationMs = dur,
                            repeatCount = nextRepeat,
                            isInfinite = infiniteChecked,
                            repeatDelayMs = nextDelay
                        )
                    }
                }
            }

            btnPickClick.setOnClickListener {
                val draft = buildDraftAction() as? RegularAction.Click ?: return@setOnClickListener
                dismissModalDialog()
                setTemporarilyVisible(false)
                onRequestPickPoint(
                    draft.x,
                    draft.y,
                    { px, py ->
                        mainHandler.post {
                            setTemporarilyVisible(true)
                            if (inActionsSubmenu) {
                                showActionsPanel(openStepIndex = stepIndex, draftOverride = draft.copy(x = px, y = py))
                            }
                        }
                    },
                    {
                        mainHandler.post {
                            setTemporarilyVisible(true)
                            if (inActionsSubmenu) {
                                showActionsPanel(openStepIndex = stepIndex, draftOverride = draft)
                            }
                        }
                    }
                )
            }

            btnPickSwipe.setOnClickListener {
                val draft = buildDraftAction() as? RegularAction.Swipe ?: return@setOnClickListener
                dismissModalDialog()
                setTemporarilyVisible(false)
                onRequestPickSwipe(
                    draft,
                    { res ->
                        mainHandler.post {
                            setTemporarilyVisible(true)
                            val updatedDraft = draft.copy(
                                fromX = res.fromX,
                                fromY = res.fromY,
                                toX = res.toX,
                                toY = res.toY,
                                swipeDurationMs = res.swipeDurationMs,
                                waypoints = res.waypoints
                            )
                            if (inActionsSubmenu) {
                                showActionsPanel(openStepIndex = stepIndex, draftOverride = updatedDraft)
                            }
                        }
                    },
                    {
                        mainHandler.post {
                            setTemporarilyVisible(true)
                            if (inActionsSubmenu) {
                                showActionsPanel(openStepIndex = stepIndex, draftOverride = draft)
                            }
                        }
                    }
                )
            }

            btnDetailSave.setOnClickListener {
                val updated = buildDraftAction()
                detailPreviewOverride = null
                replaceStep(updated)
                enterListMode()
            }
        }

        val adapter = DumbActionsListAdapter(
            context = appContext,
            onItemClick = { pos, _ -> enterDetailMode(pos) },
            onDeleteClick = { pos, action ->
                val sc = scenario ?: return@DumbActionsListAdapter
                val nextSteps = sc.steps.filterNot { it.id == action.id }
                val nextIdx = pos.coerceAtMost((nextSteps.size - 1).coerceAtLeast(0))
                commitScenarioChange(sc.copy(steps = nextSteps), nextIndex = nextIdx)
            },
            onOrderCommitted = { reordered ->
                val sc = scenario ?: return@DumbActionsListAdapter
                val selectedId = sc.steps.getOrNull(selectedStepIndex)?.id
                val nextIdx = if (selectedId != null) {
                    reordered.indexOfFirst { it.id == selectedId }.takeIf { it >= 0 } ?: 0
                } else {
                    0
                }
                AutoClickLog.d("SimpleOverlay reordered actions count=${reordered.size} nextSelected=$nextIdx")
                commitScenarioChange(sc.copy(steps = reordered), nextIndex = nextIdx)
            }
        )
        actionsPanelAdapter = adapter
        rvActions.layoutManager = LinearLayoutManager(themedContext)
        rvActions.adapter = adapter
        adapter.attachToRecyclerView(rvActions)

        backdrop.setOnClickListener {
            val reason = if (activeDetailIndex != null) "detail_backdrop_revert" else "panel_backdrop_close"
            closeActionsPanelRespectingOrigin(reason)
        }
        card.setOnClickListener { /* consume */ }
        btnClose.setOnClickListener {
            val reason = if (activeDetailIndex != null) "detail_close_revert" else "panel_close"
            closeActionsPanelRespectingOrigin(reason)
        }
        btnBack.setOnClickListener {
            if (activeDetailIndex != null) {
                enterListMode()
            } else {
                closeActionsPanelRespectingOrigin("panel_back_close")
            }
        }
        btnAdd.setOnClickListener {
            dismissModalDialog()
            showActionTypeChoiceDialog(returnToPanel = true)
        }

        view.setOnKeyListener { _, keyCode, event ->
            if (keyCode == KeyEvent.KEYCODE_BACK && event.action == KeyEvent.ACTION_UP) {
                if (activeDetailIndex != null) {
                    enterListMode()
                } else {
                    closeActionsPanelRespectingOrigin("panel_system_back_close")
                }
                true
            } else {
                false
            }
        }

        if (openStepIndex != null && openStepIndex in (scenario?.steps?.indices ?: IntRange.EMPTY)) {
            refreshListUi()
            enterDetailMode(openStepIndex, draftOverride)
        } else {
            enterListMode()
        }
    }

    private fun showActionTypeChoiceDialog(returnToPanel: Boolean) {
        val view = attachModalOverlay(R.layout.dialog_autoclick_dumb_action_type, focusable = true)
            ?: return

        val reopenPanelIfRequested = {
            if (returnToPanel && inActionsSubmenu) {
                showActionsPanel(openStepIndex = null)
            }
        }

        view.findViewById<View>(R.id.dialog_dumb_type_backdrop).setOnClickListener {
            dismissModalDialog()
            reopenPanelIfRequested()
        }
        view.findViewById<View>(R.id.dialog_dumb_type_card).setOnClickListener { /* consume */ }
        view.findViewById<ImageButton>(R.id.btn_type_close).setOnClickListener {
            dismissModalDialog()
            reopenPanelIfRequested()
        }

        view.findViewById<View>(R.id.row_action_copy).setOnClickListener {
            dismissModalDialog()
            showCopyActionPickerDialog(returnToPanel)
        }
        view.findViewById<View>(R.id.row_action_click).setOnClickListener {
            dismissModalDialog()
            setTemporarilyVisible(false)
            onRequestPickPoint(
                null,
                null,
                { px, py ->
                    mainHandler.post {
                        setTemporarilyVisible(true)
                        val addedIdx = insertOrAppendAction(RegularAction.Click(x = px, y = py))
                        refreshStepUi("picker_click_picked")
                        if (inActionsSubmenu && addedIdx >= 0) {
                            showActionsPanel(openStepIndex = addedIdx)
                        } else {
                            reopenPanelIfRequested()
                        }
                    }
                },
                {
                    mainHandler.post {
                        setTemporarilyVisible(true)
                        refreshStepUi("picker_click_cancelled")
                        reopenPanelIfRequested()
                    }
                }
            )
        }
        view.findViewById<View>(R.id.row_action_swipe).setOnClickListener {
            dismissModalDialog()
            setTemporarilyVisible(false)
            onRequestPickSwipe(
                null,
                { res ->
                    mainHandler.post {
                        setTemporarilyVisible(true)
                        val addedIdx = insertOrAppendAction(
                            RegularAction.Swipe(
                                fromX = res.fromX,
                                fromY = res.fromY,
                                toX = res.toX,
                                toY = res.toY,
                                swipeDurationMs = res.swipeDurationMs,
                                waypoints = res.waypoints
                            )
                        )
                        refreshStepUi("picker_swipe_picked")
                        if (inActionsSubmenu && addedIdx >= 0) {
                            showActionsPanel(openStepIndex = addedIdx)
                        } else {
                            reopenPanelIfRequested()
                        }
                    }
                },
                {
                    mainHandler.post {
                        setTemporarilyVisible(true)
                        refreshStepUi("picker_swipe_cancelled")
                        reopenPanelIfRequested()
                    }
                }
            )
        }
        view.findViewById<View>(R.id.row_action_wait).setOnClickListener {
            dismissModalDialog()
            showWaitDurationDialog(returnToPanel)
        }
    }

    private fun showWaitDurationDialog(returnToPanel: Boolean) {
        val view = attachModalOverlay(R.layout.dialog_autoclick_dumb_value, focusable = true) ?: return
        val titleTv = view.findViewById<MaterialTextView>(R.id.tv_dumb_value_title)
        val content = view.findViewById<LinearLayout>(R.id.layout_dumb_value_content)
        val btnOk = view.findViewById<MaterialButton>(R.id.btn_dumb_value_ok)
        val btnCancel = view.findViewById<MaterialButton>(R.id.btn_dumb_value_cancel)

        titleTv.setText(R.string.autoclick_dumb_wait_duration_title)
        val etWait = addNumericInput(
            content,
            appContext.getString(R.string.autoclick_dumb_wait_duration_hint),
            "1000"
        )

        val closeAction = View.OnClickListener {
            dismissModalDialog()
            if (returnToPanel && inActionsSubmenu) showActionsPanel(openStepIndex = null)
        }
        view.findViewById<View>(R.id.dialog_dumb_value_backdrop).setOnClickListener(closeAction)
        view.findViewById<View>(R.id.dialog_dumb_value_card).setOnClickListener { }
        view.findViewById<ImageButton>(R.id.btn_dumb_value_close).setOnClickListener(closeAction)
        btnCancel.setOnClickListener(closeAction)
        btnOk.setOnClickListener {
            val ms = etWait.text?.toString()?.toLongOrNull()?.coerceIn(1L, 3_600_000L) ?: 1000L
            dismissModalDialog()
            insertOrAppendAction(RegularAction.Pause(pauseDurationMs = ms))
            if (returnToPanel && inActionsSubmenu) showActionsPanel(openStepIndex = null)
        }
    }

    private fun showCopyActionPickerDialog(returnToPanel: Boolean) {
        val view = attachModalOverlay(R.layout.dialog_autoclick_dumb_value, focusable = true) ?: return
        val titleTv = view.findViewById<MaterialTextView>(R.id.tv_dumb_value_title)
        val content = view.findViewById<LinearLayout>(R.id.layout_dumb_value_content)
        val btnOk = view.findViewById<MaterialButton>(R.id.btn_dumb_value_ok)
        val btnCancel = view.findViewById<MaterialButton>(R.id.btn_dumb_value_cancel)

        titleTv.setText(R.string.autoclick_dumb_copy_picker_title)
        btnOk.visibility = View.GONE

        val closeAction = View.OnClickListener {
            dismissModalDialog()
            if (returnToPanel && inActionsSubmenu) showActionsPanel(openStepIndex = null)
        }
        view.findViewById<View>(R.id.dialog_dumb_value_backdrop).setOnClickListener(closeAction)
        view.findViewById<View>(R.id.dialog_dumb_value_card).setOnClickListener { }
        view.findViewById<ImageButton>(R.id.btn_dumb_value_close).setOnClickListener(closeAction)
        btnCancel.setOnClickListener(closeAction)

        val scenarios = AutoClickRepository.getAll(appContext)
            .filterIsInstance<AutoClickScenario.RegularScenario>()
        val candidates = scenarios.flatMap { sc ->
            sc.steps.mapIndexed { idx, step -> Triple(sc.name, idx + 1, step) }
        }

        if (candidates.isEmpty()) {
            val emptyTv = MaterialTextView(themedContext).apply {
                setText(R.string.autoclick_dumb_copy_empty)
                setTextColor(themedContext.getColor(R.color.md_theme_onSurfaceVariant))
                textSize = 13f
            }
            content.addView(emptyTv)
            return
        }

        val padPx = (10f * themedContext.resources.displayMetrics.density).toInt()
        val marginPx = (6f * themedContext.resources.displayMetrics.density).toInt()

        candidates.forEach { (scenarioName, stepNumber, step) ->
            val (stepTitle, stepSub) = describeStep(step)
            val row = LinearLayout(themedContext).apply {
                orientation = LinearLayout.VERTICAL
                setBackgroundResource(R.drawable.bg_glass_tile)
                setPadding(padPx, padPx, padPx, padPx)
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = marginPx }
                isClickable = true
                isFocusable = true
            }
            val tvTop = MaterialTextView(themedContext).apply {
                setTextAppearance(R.style.TextAppearance_SanctumTower_TitleSmall)
                text = "$scenarioName #$stepNumber • $stepTitle"
                setTextColor(themedContext.getColor(R.color.md_theme_onSurface))
                textSize = 13f
                maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.END
            }
            val tvBottom = MaterialTextView(themedContext).apply {
                text = stepSub
                setTextColor(themedContext.getColor(R.color.md_theme_onSurfaceVariant))
                textSize = 11f
            }
            row.addView(tvTop)
            row.addView(tvBottom)
            row.setOnClickListener {
                dismissModalDialog()
                val clone = when (step) {
                    is RegularAction.Click -> step.copy(id = newId())
                    is RegularAction.Swipe -> step.copy(id = newId())
                    is RegularAction.Pause -> step.copy(id = newId())
                }
                val addedIdx = insertOrAppendAction(clone)
                refreshStepUi("copy_action_picked")
                if (inActionsSubmenu && addedIdx >= 0) {
                    showActionsPanel(openStepIndex = addedIdx)
                } else if (returnToPanel && inActionsSubmenu) {
                    showActionsPanel(openStepIndex = null)
                }
            }
            content.addView(row)
        }
    }

    private fun showScenarioSettingsDialog() {
        val sc = scenario ?: return
        val view = attachModalOverlay(R.layout.dialog_autoclick_dumb_settings, focusable = true) ?: return

        val backdrop = view.findViewById<View>(R.id.dialog_dumb_settings_backdrop)
        val card = view.findViewById<View>(R.id.dialog_dumb_settings_card)
        val etName = view.findViewById<TextInputEditText>(R.id.et_dumb_name)
        val tilRepeat = view.findViewById<TextInputLayout>(R.id.til_dumb_repeat)
        val etRepeat = view.findViewById<TextInputEditText>(R.id.et_dumb_repeat)
        val btnRepeatUnlimited = view.findViewById<EdgeGlowToggleButton>(R.id.btn_dumb_repeat_unlimited)
        val tilMaxDur = view.findViewById<TextInputLayout>(R.id.til_dumb_max_duration)
        val etMaxDur = view.findViewById<TextInputEditText>(R.id.et_dumb_max_duration)
        val btnMaxDurUnlimited = view.findViewById<EdgeGlowToggleButton>(R.id.btn_dumb_max_duration_unlimited)
        val swRandomize = view.findViewById<MaterialSwitch>(R.id.switch_dumb_randomize)
        val btnOpenActions = view.findViewById<MaterialButton>(R.id.btn_dumb_open_actions)
        val btnSave = view.findViewById<MaterialButton>(R.id.btn_dumb_settings_save)
        val btnCancel = view.findViewById<MaterialButton>(R.id.btn_dumb_settings_cancel)
        val btnClose = view.findViewById<ImageButton>(R.id.btn_dumb_settings_close)

        var repeatUnlimitedChecked = sc.repeatUnlimited
        var savedNumericRepeat = sc.repeatCount.coerceAtLeast(1)
        var maxDurUnlimitedChecked = sc.maxDurationUnlimited
        var savedNumericMaxDur = sc.maxDurationMinutes.coerceAtLeast(1)

        fun syncRepeatInfiniteUi(isUnlimited: Boolean) {
            if (isUnlimited) {
                val typed = etRepeat.text?.toString()?.toIntOrNull()
                if (typed != null && typed >= 1) {
                    savedNumericRepeat = typed
                }
                etRepeat.isEnabled = false
                etRepeat.setText("")
                tilRepeat.hint = appContext.getString(R.string.autoclick_dumb_action_infinite_hint)
            } else {
                etRepeat.isEnabled = true
                tilRepeat.hint = appContext.getString(R.string.autoclick_field_repeat_count)
                if (etRepeat.text.isNullOrBlank()) {
                    etRepeat.setText(savedNumericRepeat.coerceAtLeast(1).toString())
                }
            }
        }

        fun syncMaxDurInfiniteUi(isUnlimited: Boolean) {
            if (isUnlimited) {
                val typed = etMaxDur.text?.toString()?.toIntOrNull()
                if (typed != null && typed >= 1) {
                    savedNumericMaxDur = typed
                }
                etMaxDur.isEnabled = false
                etMaxDur.setText("")
                tilMaxDur.hint = appContext.getString(R.string.autoclick_dumb_action_infinite_hint)
            } else {
                etMaxDur.isEnabled = true
                tilMaxDur.hint = appContext.getString(R.string.autoclick_field_max_duration_min)
                if (etMaxDur.text.isNullOrBlank()) {
                    etMaxDur.setText(savedNumericMaxDur.coerceAtLeast(1).toString())
                }
            }
        }

        etName.setText(sc.name)
        btnRepeatUnlimited.setChecked(repeatUnlimitedChecked, animate = false)
        if (!repeatUnlimitedChecked) {
            etRepeat.setText(savedNumericRepeat.toString())
        }
        syncRepeatInfiniteUi(repeatUnlimitedChecked)

        btnMaxDurUnlimited.setChecked(maxDurUnlimitedChecked, animate = false)
        if (!maxDurUnlimitedChecked) {
            etMaxDur.setText(savedNumericMaxDur.toString())
        }
        syncMaxDurInfiniteUi(maxDurUnlimitedChecked)

        btnRepeatUnlimited.setOnClickListener {
            repeatUnlimitedChecked = !repeatUnlimitedChecked
            btnRepeatUnlimited.setChecked(repeatUnlimitedChecked, animate = true)
            syncRepeatInfiniteUi(repeatUnlimitedChecked)
        }
        btnMaxDurUnlimited.setOnClickListener {
            maxDurUnlimitedChecked = !maxDurUnlimitedChecked
            btnMaxDurUnlimited.setChecked(maxDurUnlimitedChecked, animate = true)
            syncMaxDurInfiniteUi(maxDurUnlimitedChecked)
        }

        swRandomize.isChecked = sc.randomize
        btnOpenActions.text = appContext.getString(R.string.autoclick_dumb_open_actions, sc.steps.size)

        fun collectUpdated(): AutoClickScenario.RegularScenario {
            val nextName = etName.text?.toString()?.trim().orEmpty().ifEmpty { sc.name }
            val nextRepeat = if (repeatUnlimitedChecked) {
                savedNumericRepeat.coerceAtLeast(1)
            } else {
                etRepeat.text?.toString()?.toIntOrNull()?.coerceAtLeast(1)
                    ?: savedNumericRepeat.coerceAtLeast(1)
            }
            val nextMaxDur = if (maxDurUnlimitedChecked) {
                savedNumericMaxDur.coerceAtLeast(1)
            } else {
                etMaxDur.text?.toString()?.toIntOrNull()?.coerceAtLeast(1)
                    ?: savedNumericMaxDur.coerceAtLeast(1)
            }
            return sc.copy(
                name = nextName,
                repeatCount = nextRepeat,
                repeatUnlimited = repeatUnlimitedChecked,
                maxDurationMinutes = nextMaxDur,
                maxDurationUnlimited = maxDurUnlimitedChecked,
                randomize = swRandomize.isChecked
            )
        }

        val closeAction = View.OnClickListener { dismissModalDialog() }
        backdrop.setOnClickListener(closeAction)
        card.setOnClickListener { /* consume */ }
        btnClose.setOnClickListener(closeAction)
        btnCancel.setOnClickListener(closeAction)

        btnSave.setOnClickListener {
            val updated = collectUpdated()
            dismissModalDialog()
            commitScenarioChange(updated)
            HUI.showToast(R.string.autoclick_dumb_settings_saved)
        }

        btnOpenActions.setOnClickListener {
            val updated = collectUpdated()
            dismissModalDialog()
            commitScenarioChange(updated)
            val submenuReady = inActionsSubmenu || openActionsSubmenu()
            if (submenuReady) {
                showActionsPanel(openStepIndex = null, openedFromSettings = true)
            }
        }
    }

    private fun attachModalOverlay(layoutRes: Int, focusable: Boolean): View? {
        dismissModalDialog()
        val view = try {
            LayoutInflater.from(themedContext).inflate(layoutRes, null)
        } catch (t: Throwable) {
            AutoClickLog.e("Modal overlay inflate FAILED res=$layoutRes: ${t.message}", t)
            return null
        }

        var flags = WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
            WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS
        if (!focusable) {
            flags = flags or WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
        }

        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            overlayWindowTypeProvider(),
            flags,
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

        if (focusable) {
            view.isFocusableInTouchMode = true
            view.requestFocus()
            view.setOnKeyListener { _, keyCode, event ->
                if (keyCode == KeyEvent.KEYCODE_BACK && event.action == KeyEvent.ACTION_UP) {
                    dismissModalDialog()
                    true
                } else {
                    false
                }
            }
        }

        return try {
            windowManager.addView(view, lp)
            modalDialogView = view
            view
        } catch (t: Throwable) {
            AutoClickLog.e("Modal overlay addView FAILED res=$layoutRes: ${t.message}", t)
            null
        }
    }

    private fun dismissModalDialog() {
        modalDialogView?.let { v ->
            runCatching { windowManager.removeView(v) }
        }
        modalDialogView = null
        actionsPanelAdapter = null
        actionsPanelTitleTv = null
        actionsPanelEmptyTv = null
        actionsPanelRv = null
    }

    private fun addNumericInput(
        container: LinearLayout,
        label: String,
        initial: String
    ): TextInputEditText {
        val marginBottom = (8f * themedContext.resources.displayMetrics.density).toInt()
        val til = TextInputLayout(themedContext).apply {
            hint = label
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = marginBottom }
        }
        val et = TextInputEditText(themedContext).apply {
            inputType = InputType.TYPE_CLASS_NUMBER
            setText(initial)
            setSelection(initial.length)
            isSingleLine = true
        }
        til.addView(et)
        container.addView(til)
        return et
    }

    private fun applyRecordBannerCutoutInset(screenView: View) {
        val banner = screenView.findViewById<View>(R.id.layout_dumb_record_banner)
        val baseMargin = (14f * appContext.resources.displayMetrics.density).toInt()
        screenView.setOnApplyWindowInsetsListener { _, insets ->
            val topInset = if (HTarget.R) {
                insets.getInsets(WindowInsets.Type.statusBars() or WindowInsets.Type.displayCutout()).top
            } else {
                @Suppress("DEPRECATION")
                insets.systemWindowInsetTop
            }
            val lp = banner.layoutParams as FrameLayout.LayoutParams
            lp.topMargin = topInset + baseMargin
            banner.layoutParams = lp
            insets
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun bindMoveTouchListener(
        moveHandle: View,
        toolbarRoot: View,
        lp: WindowManager.LayoutParams
    ) {
        var initX = 0
        var initY = 0
        var downRawX = 0f
        var downRawY = 0f

        moveHandle.setOnTouchListener { v, ev ->
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    v.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                    initX = lp.x
                    initY = lp.y
                    downRawX = ev.rawX
                    downRawY = ev.rawY
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dm = appContext.resources.displayMetrics
                    val w = toolbarRoot.width.coerceAtLeast(1)
                    val h = toolbarRoot.height.coerceAtLeast(1)
                    val maxX = (dm.widthPixels - w).coerceAtLeast(0)
                    val maxY = (dm.heightPixels - h).coerceAtLeast(0)
                    lp.x = (initX + (ev.rawX - downRawX).toInt()).coerceIn(0, maxX)
                    lp.y = (initY + (ev.rawY - downRawY).toInt()).coerceIn(0, maxY)
                    runCatching { windowManager.updateViewLayout(toolbarRoot, lp) }
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    saveToolbarPosition(lp.x, lp.y)
                    true
                }
                else -> false
            }
        }
    }

    private fun createToolbarLayoutParams(pos: Pair<Int, Int>): WindowManager.LayoutParams =
        WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            overlayWindowTypeProvider(),
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = pos.first
            y = pos.second
            if (HTarget.P) {
                layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }

    private fun clampMenuParamsToScreen(lp: WindowManager.LayoutParams, view: View) {
        val dm = appContext.resources.displayMetrics
        val density = dm.density
        val estW = view.width.takeIf { it > 0 } ?: (58f * density).toInt()
        val estH = view.height.takeIf { it > 0 } ?: (260f * density).toInt()
        lp.x = lp.x.coerceIn(0, (dm.widthPixels - estW).coerceAtLeast(0))
        lp.y = lp.y.coerceIn(0, (dm.heightPixels - estH).coerceAtLeast(0))
    }

    private fun isLandscape(): Boolean =
        appContext.resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE

    private fun loadToolbarPosition(): Pair<Int, Int> {
        val dm = appContext.resources.displayMetrics
        val density = dm.density
        val suffix = if (isLandscape()) "land" else "port"
        val defaultX = (16f * density).toInt()
        val defaultY = (120f * density).toInt()
        val maxX = (dm.widthPixels - (58f * density).toInt()).coerceAtLeast(0)
        val maxY = (dm.heightPixels - (260f * density).toInt()).coerceAtLeast(0)
        val x = prefs.getInt("dumb_menu_${suffix}_x", defaultX).coerceIn(0, maxX)
        val y = prefs.getInt("dumb_menu_${suffix}_y", defaultY).coerceIn(0, maxY)
        return x to y
    }

    private fun saveToolbarPosition(x: Int, y: Int) {
        val suffix = if (isLandscape()) "land" else "port"
        prefs.edit()
            .putInt("dumb_menu_${suffix}_x", x)
            .putInt("dumb_menu_${suffix}_y", y)
            .apply()
    }

    private companion object {
        const val PREFS_NAME = "autoclick_prefs"
    }
}
