package com.sanctum.tower.autoclick.service

import android.app.PendingIntent
import android.app.Service
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.service.quicksettings.TileService
import androidx.core.app.NotificationChannelCompat
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.sanctum.tower.R
import com.sanctum.tower.autoclick.AutoClickLog
import com.sanctum.tower.autoclick.detection.AutoClickProjectionHolder
import com.sanctum.tower.autoclick.detection.BitmapTemplateMatcher
import com.sanctum.tower.autoclick.detection.ImageConditionTryResult
import com.sanctum.tower.autoclick.detection.ScreenCaptureManager
import com.sanctum.tower.autoclick.engine.ScenarioEngine
import com.sanctum.tower.autoclick.engine.SmartScenarioValidator
import com.sanctum.tower.autoclick.model.AutoClickRuntimeStatus
import com.sanctum.tower.autoclick.model.AutoClickScenario
import com.sanctum.tower.autoclick.model.EngineRunState
import com.sanctum.tower.autoclick.model.GestureMotionPoint
import com.sanctum.tower.autoclick.model.SmartCondition
import com.sanctum.tower.autoclick.overlay.AutoClickFloatingOverlay
import com.sanctum.tower.autoclick.overlay.SwipeGesturePickerView
import com.sanctum.tower.autoclick.permissions.AutoClickPermissions
import com.sanctum.tower.autoclick.storage.AutoClickRepository
import com.sanctum.tower.ui.main.MainActivity
import com.sanctum.tower.utils.HTarget
import com.sanctum.tower.utils.HUI
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

data class TemplateCropResult(
    val templatePath: String,
    val width: Int,
    val height: Int,
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int
)

data class SwipePickInitial(
    val fromX: Int?,
    val fromY: Int?,
    val toX: Int?,
    val toY: Int?,
    val durationMs: Long = 350L,
    val waypoints: List<GestureMotionPoint> = emptyList()
)

object AutoClickPickCallbacks {
    @Volatile
    var onPointPicked: ((Int, Int) -> Unit)? = null

    @Volatile
    var onSwipePicked: ((SwipeGesturePickerView.SwipePickResult) -> Unit)? = null

    @Volatile
    var pendingSwipeInitial: SwipePickInitial? = null

    @Volatile
    var onAreaPicked: ((Int, Int, Int, Int) -> Unit)? = null

    @Volatile
    var onTemplateCaptured: ((TemplateCropResult) -> Unit)? = null

    @Volatile
    var pendingTryCondition: Pair<SmartCondition.ImageCondition, Int>? = null

    @Volatile
    var onConditionTried: ((ImageConditionTryResult) -> Unit)? = null
}

class AutoClickForegroundService : Service() {

    private val mainHandler = Handler(Looper.getMainLooper())
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private lateinit var captureManager: ScreenCaptureManager
    private lateinit var engine: ScenarioEngine
    private lateinit var overlay: AutoClickFloatingOverlay

    private var currentScenario: AutoClickScenario? = null
    private var hasOverlayControls = false

    override fun onCreate() {
        super.onCreate()
        isServiceActive = true
        AutoClickLog.d("service onCreate")
        captureManager = ScreenCaptureManager(this)
        engine = ScenarioEngine(
            context = this,
            captureManager = captureManager,
            onRequestFinished = {
                mainHandler.post { refreshNotificationAndOverlay() }
            }
        )
        overlay = AutoClickFloatingOverlay(
            context = this,
            onPlayPauseClick = { handlePlayPauseToggle() },
            onStopClick = { stopServiceFully("overlay_stop_button") },
            onRegularScenarioUpdated = { updated ->
                AutoClickLog.d("onRegularScenarioUpdated id=${updated.id} steps=${updated.steps.size}")
                currentScenario = updated
                AutoClickRepository.upsert(updated, this)
                if (engine.statusFlow.value.state == EngineRunState.READY) {
                    engine.prepareReady(updated, captureManager.isStarted, resetMetrics = false)
                }
                refreshNotificationAndOverlay()
            },
            onTryRegularAction = { action, randomize, onFinished ->
                engine.testRegularAction(action, randomize, onFinished)
            },
            onSmartScenarioUpdated = { updated ->
                AutoClickLog.d("onSmartScenarioUpdated id=${updated.id} events=${updated.events.size}")
                currentScenario = updated
                AutoClickRepository.upsert(updated, this)
                if (engine.statusFlow.value.state == EngineRunState.READY) {
                    engine.prepareReady(updated, captureManager.isStarted, resetMetrics = false)
                }
                refreshNotificationAndOverlay()
            },
            onRequestCaptureTemplate = { onCaptured, onCancelled ->
                launchTemplateCapture(onCaptured, onCancelled)
            },
            onTryImageCondition = { cond, qualityPx, onResult ->
                tryImageCondition(cond, qualityPx, onResult)
            }
        )

        ensureNotificationChannel()
        startForegroundSafe(useMediaProjection = false, status = AutoClickRuntimeStatus(state = EngineRunState.READY))

        serviceScope.launch {
            engine.statusFlow.collectLatest { st ->
                _sharedStatusFlow.value = st
                if (hasOverlayControls) {
                    overlay.updateStatus(st)
                }
                refreshNotification(st)
                requestTileUpdate()
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        AutoClickLog.d(
            "onStartCommand action=${intent?.action} scenarioId=${intent?.getStringExtra(EXTRA_SCENARIO_ID)}"
        )
        when (intent?.action) {
            ACTION_OPEN_OVERLAY -> {
                val scenarioId = intent.getStringExtra(EXTRA_SCENARIO_ID)
                val autoStart = intent.getBooleanExtra(EXTRA_AUTO_START, false)
                handleOpenOverlay(scenarioId, autoStart)
            }
            ACTION_PLAY_PAUSE -> handlePlayPauseToggle()
            ACTION_RESUME -> {
                val st = engine.statusFlow.value.state
                if (st == EngineRunState.PAUSED) {
                    engine.resume()
                } else if (st == EngineRunState.READY) {
                    currentScenario?.let { startScenarioWithCaptureIfNeeded(it) }
                }
            }
            ACTION_PAUSE -> {
                if (engine.statusFlow.value.state == EngineRunState.RUNNING) {
                    engine.pause()
                }
            }
            ACTION_STOP -> stopServiceFully()
            ACTION_PICK_POINT -> {
                val ix = intent.getIntExtra(EXTRA_X1, -1).takeIf { it >= 0 }
                val iy = intent.getIntExtra(EXTRA_Y1, -1).takeIf { it >= 0 }
                startForegroundSafe(useMediaProjection = captureManager.isStarted, status = engine.statusFlow.value)
                serviceScope.launch {
                    val snapshot = if (captureManager.isStarted) {
                        withContext(Dispatchers.IO) { captureManager.captureLatestBitmap(250L) }
                    } else null
                    overlay.showPointPicker(
                        initialX = ix,
                        initialY = iy,
                        zoomBitmap = snapshot,
                        onPicked = { px, py ->
                            AutoClickPickCallbacks.onPointPicked?.invoke(px, py)
                            AutoClickPickCallbacks.onPointPicked = null
                            stopIfOnlyPicking()
                        },
                        onCancelled = {
                            AutoClickPickCallbacks.onPointPicked = null
                            stopIfOnlyPicking()
                        }
                    )
                }
            }
            ACTION_PICK_SWIPE -> {
                val initData = AutoClickPickCallbacks.pendingSwipeInitial
                AutoClickPickCallbacks.pendingSwipeInitial = null
                val sx = initData?.fromX ?: intent.getIntExtra(EXTRA_X1, -1).takeIf { it >= 0 }
                val sy = initData?.fromY ?: intent.getIntExtra(EXTRA_Y1, -1).takeIf { it >= 0 }
                val ex = initData?.toX ?: intent.getIntExtra(EXTRA_X2, -1).takeIf { it >= 0 }
                val ey = initData?.toY ?: intent.getIntExtra(EXTRA_Y2, -1).takeIf { it >= 0 }
                val dur = initData?.durationMs ?: 350L
                val wps = initData?.waypoints.orEmpty()
                startForegroundSafe(useMediaProjection = captureManager.isStarted, status = engine.statusFlow.value)
                overlay.showSwipePicker(
                    initialFromX = sx,
                    initialFromY = sy,
                    initialToX = ex,
                    initialToY = ey,
                    initialDurationMs = dur,
                    initialWaypoints = wps,
                    onPicked = { result ->
                        AutoClickPickCallbacks.onSwipePicked?.invoke(result)
                        AutoClickPickCallbacks.onSwipePicked = null
                        stopIfOnlyPicking()
                    },
                    onCancelled = {
                        AutoClickPickCallbacks.onSwipePicked = null
                        stopIfOnlyPicking()
                    }
                )
            }
            ACTION_PICK_AREA -> {
                val l = intent.getIntExtra(EXTRA_X1, 0)
                val t = intent.getIntExtra(EXTRA_Y1, 0)
                val r = intent.getIntExtra(EXTRA_X2, 0)
                val b = intent.getIntExtra(EXTRA_Y2, 0)
                startForegroundSafe(useMediaProjection = captureManager.isStarted, status = engine.statusFlow.value)
                overlay.showAreaPicker(
                    initialRect = if (r > l && b > t) intArrayOf(l, t, r, b) else null,
                    onPicked = { nl, nt, nr, nb ->
                        AutoClickPickCallbacks.onAreaPicked?.invoke(nl, nt, nr, nb)
                        AutoClickPickCallbacks.onAreaPicked = null
                        stopIfOnlyPicking()
                    },
                    onCancelled = {
                        AutoClickPickCallbacks.onAreaPicked = null
                        stopIfOnlyPicking()
                    }
                )
            }
            ACTION_CROP_TEMPLATE -> {
                handleCropTemplate()
            }
            ACTION_TRY_CONDITION -> {
                handleTryConditionAction()
            }
        }
        return START_NOT_STICKY
    }

    private fun handleOpenOverlay(scenarioId: String?, autoStart: Boolean) {
        if (!HTarget.N) {
            AutoClickLog.w("handleOpenOverlay unsupported Android version")
            mainHandler.post { HUI.showToast(R.string.autoclick_unsupported_android_version) }
            stopServiceFully("unsupported_android_version")
            return
        }
        val scenario = scenarioId?.let { AutoClickRepository.getById(it, this) }
            ?: AutoClickRepository.getAll(this).firstOrNull()
        if (scenario == null) {
            AutoClickLog.e("handleOpenOverlay scenario lookup NULL scenarioId=$scenarioId")
            mainHandler.post { HUI.showToast(R.string.autoclick_scenario_not_found) }
            stopServiceFully("scenario_not_found")
            return
        }
        val stepSummary = when (scenario) {
            is AutoClickScenario.RegularScenario -> "steps=${scenario.steps.size}"
            is AutoClickScenario.SmartScenario -> "events=${scenario.events.size}"
        }
        AutoClickLog.d(
            "handleOpenOverlay loaded scenarioId=${scenario.id} mode=${scenario.mode} " +
                "name=\"${scenario.name}\" $stepSummary"
        )
        currentScenario = scenario
        AutoClickRepository.setLastScenarioId(scenario.id, this)
        engine.prepareReady(scenario, captureManager.isStarted)
        val currentStatus = engine.statusFlow.value
        startForegroundSafe(useMediaProjection = captureManager.isStarted, status = currentStatus)

        val attached = overlay.showControls(scenario, currentStatus)
        if (!attached) {
            AutoClickLog.e("handleOpenOverlay showControls returned FALSE scenarioId=${scenario.id}")
            mainHandler.post { HUI.showToast(R.string.autoclick_overlay_attach_failed) }
            stopServiceFully("overlay_attach_failed")
            AutoClickPermissions.openOemFloatingWindowSettings(this)
            return
        }

        hasOverlayControls = true
        if (autoStart) {
            startScenarioWithCaptureIfNeeded(scenario)
        }
    }

    private fun handlePlayPauseToggle() {
        val status = engine.statusFlow.value
        when (status.state) {
            EngineRunState.RUNNING -> engine.pause()
            EngineRunState.PAUSED -> engine.resume()
            EngineRunState.READY, EngineRunState.IDLE -> {
                val sc = currentScenario
                    ?: status.scenarioId?.let { AutoClickRepository.getById(it, this) }
                if (sc != null) {
                    currentScenario = sc
                    startScenarioWithCaptureIfNeeded(sc)
                }
            }
        }
    }

    private fun startScenarioWithCaptureIfNeeded(scenario: AutoClickScenario) {
        if (!HTarget.N) {
            HUI.showToast(R.string.autoclick_unsupported_android_version)
            return
        }
        if (scenario is AutoClickScenario.SmartScenario) {
            val validation = SmartScenarioValidator.validate(this, scenario)
            if (!validation.isValid) {
                val msg = validation.combinedErrorMessage()
                AutoClickLog.w("SmartScenario start refused by validator: $msg")
                engine.reportWarning(msg)
                mainHandler.post { HUI.showToast(msg, isLengthLong = true) }
                return
            }
        }
        if (scenario.requiresScreenCapture() && !captureManager.isStarted) {
            if (AutoClickProjectionHolder.hasGrant()) {
                startForegroundSafe(useMediaProjection = true, status = engine.statusFlow.value)
                val ok = captureManager.start {
                    mainHandler.post {
                        engine.reportWarning(getString(R.string.autoclick_neural_warn_capture_stopped))
                        if (engine.statusFlow.value.state == EngineRunState.RUNNING ||
                            engine.statusFlow.value.state == EngineRunState.PAUSED
                        ) {
                            engine.pause()
                        }
                    }
                }
                if (!ok) {
                    val err = getString(R.string.autoclick_projection_denied)
                    engine.reportWarning(err)
                    HUI.showToast(err)
                    return
                }
                engine.start(scenario)
            } else {
                AutoClickProjectionActivity.requestProjection(this) { granted ->
                    if (granted) {
                        mainHandler.post {
                            startForegroundSafe(useMediaProjection = true, status = engine.statusFlow.value)
                            val ok = captureManager.start {
                                mainHandler.post {
                                    engine.reportWarning(getString(R.string.autoclick_neural_warn_capture_stopped))
                                    if (engine.statusFlow.value.state == EngineRunState.RUNNING ||
                                        engine.statusFlow.value.state == EngineRunState.PAUSED
                                    ) {
                                        engine.pause()
                                    }
                                }
                            }
                            if (ok) {
                                engine.start(scenario)
                            } else {
                                val err = getString(R.string.autoclick_projection_denied)
                                engine.reportWarning(err)
                                HUI.showToast(err)
                            }
                        }
                    } else {
                        mainHandler.post {
                            engine.reportWarning(getString(R.string.autoclick_projection_denied))
                        }
                    }
                }
            }
        } else {
            engine.start(scenario)
        }
    }

    private fun handleTryConditionAction() {
        val pending = AutoClickPickCallbacks.pendingTryCondition
        AutoClickPickCallbacks.pendingTryCondition = null
        val cb = AutoClickPickCallbacks.onConditionTried
        AutoClickPickCallbacks.onConditionTried = null
        if (pending == null) {
            stopIfOnlyPicking()
            return
        }
        startForegroundSafe(useMediaProjection = captureManager.isStarted, status = engine.statusFlow.value)
        tryImageCondition(pending.first, pending.second) { result ->
            val rect = result.matchedRect
            if (result.matched && rect != null && AutoClickPermissions.checkOverlayAttachable(this).attachable) {
                val badge = getString(
                    R.string.autoclick_try_highlight_badge,
                    pending.first.name.ifBlank { getString(R.string.autoclick_cond_image) },
                    result.bestConfidencePercent
                )
                overlay.showMatchHighlight(rect, badge) {
                    cb?.invoke(result)
                    stopIfOnlyPicking()
                }
            } else {
                cb?.invoke(result)
                stopIfOnlyPicking()
            }
        }
    }

    private fun tryImageCondition(
        condition: SmartCondition.ImageCondition,
        detectionQualityPx: Int,
        onResult: (ImageConditionTryResult) -> Unit
    ) {
        val tpl = BitmapTemplateMatcher.loadTemplateBitmap(condition.templatePath)
        if (tpl == null) {
            onResult(
                ImageConditionTryResult(
                    matched = false,
                    bestConfidencePercent = 0,
                    thresholdPercent = condition.thresholdPercent,
                    shouldBeDetected = condition.shouldBeDetected,
                    errorMessage = getString(R.string.autoclick_try_missing_template)
                )
            )
            return
        }

        val runCaptureAndMatch: () -> Unit = {
            mainHandler.post {
                if (!captureManager.isStarted) {
                    startForegroundSafe(useMediaProjection = true, status = engine.statusFlow.value)
                    val startedOk = captureManager.start {
                        mainHandler.post {
                            engine.reportWarning(getString(R.string.autoclick_neural_warn_capture_stopped))
                            if (engine.statusFlow.value.state == EngineRunState.RUNNING ||
                                engine.statusFlow.value.state == EngineRunState.PAUSED
                            ) {
                                engine.pause()
                            }
                        }
                    }
                    if (!startedOk) {
                        if (!tpl.isRecycled) tpl.recycle()
                        onResult(
                            ImageConditionTryResult(
                                matched = false,
                                bestConfidencePercent = 0,
                                thresholdPercent = condition.thresholdPercent,
                                shouldBeDetected = condition.shouldBeDetected,
                                errorMessage = getString(R.string.autoclick_capture_failed)
                            )
                        )
                        return@post
                    }
                }
                serviceScope.launch {
                    val outcome = withContext(Dispatchers.IO) {
                        val frame = captureManager.captureLatestBitmap(500L)
                        if (frame == null) {
                            if (!tpl.isRecycled) tpl.recycle()
                            ImageConditionTryResult(
                                matched = false,
                                bestConfidencePercent = 0,
                                thresholdPercent = condition.thresholdPercent,
                                shouldBeDetected = condition.shouldBeDetected,
                                errorMessage = getString(R.string.autoclick_capture_failed)
                            )
                        } else {
                            try {
                                val matchRes = withContext(Dispatchers.Default) {
                                    BitmapTemplateMatcher.match(
                                        screenBitmap = frame,
                                        condition = condition,
                                        templateBitmap = tpl,
                                        maxDetectWidthPx = detectionQualityPx
                                    )
                                }
                                val bestPct = (matchRes.confidence * 100.0).roundToInt().coerceIn(0, 100)
                                val threshold = condition.thresholdPercent.coerceIn(50, 99)
                                val suggestion = if (!matchRes.matched) {
                                    BitmapTemplateMatcher.suggestLowerThreshold(bestPct, threshold)
                                } else {
                                    null
                                }
                                ImageConditionTryResult(
                                    matched = matchRes.matched,
                                    bestConfidencePercent = bestPct,
                                    thresholdPercent = threshold,
                                    matchedRect = matchRes.matchedRect,
                                    suggestedThresholdPercent = suggestion,
                                    shouldBeDetected = condition.shouldBeDetected
                                )
                            } finally {
                                if (!frame.isRecycled) frame.recycle()
                                if (!tpl.isRecycled) tpl.recycle()
                            }
                        }
                    }
                    if (!hasOverlayControls) {
                        captureManager.stop()
                    }
                    onResult(outcome)
                }
            }
        }

        if (captureManager.isStarted || AutoClickProjectionHolder.hasGrant()) {
            runCaptureAndMatch()
        } else {
            AutoClickProjectionActivity.requestProjection(this) { granted ->
                if (granted) {
                    runCaptureAndMatch()
                } else {
                    if (!tpl.isRecycled) tpl.recycle()
                    mainHandler.post {
                        onResult(
                            ImageConditionTryResult(
                                matched = false,
                                bestConfidencePercent = 0,
                                thresholdPercent = condition.thresholdPercent,
                                shouldBeDetected = condition.shouldBeDetected,
                                errorMessage = getString(R.string.autoclick_projection_denied)
                            )
                        )
                    }
                }
            }
        }
    }

    private fun handleCropTemplate() {
        launchTemplateCapture(
            onCaptured = { result ->
                AutoClickPickCallbacks.onTemplateCaptured?.invoke(result)
                AutoClickPickCallbacks.onTemplateCaptured = null
                stopIfOnlyPicking()
            },
            onCancelled = {
                AutoClickPickCallbacks.onTemplateCaptured = null
                stopIfOnlyPicking()
            }
        )
    }

    private fun launchTemplateCapture(
        onCaptured: (TemplateCropResult) -> Unit,
        onCancelled: () -> Unit
    ) {
        val beginCrop: () -> Unit = {
            mainHandler.post {
                if (!captureManager.isStarted) {
                    startForegroundSafe(useMediaProjection = true, status = engine.statusFlow.value)
                    if (!captureManager.start()) {
                        HUI.showToast(R.string.autoclick_capture_failed)
                        onCancelled()
                        return@post
                    }
                }
                overlay.showCapturePicker(
                    onRequestCapture = { deliver ->
                        mainHandler.postDelayed({
                            serviceScope.launch {
                                val frame = withContext(Dispatchers.IO) {
                                    captureManager.captureLatestBitmap(500L)
                                }
                                if (frame == null) {
                                    HUI.showToast(R.string.autoclick_capture_failed)
                                }
                                deliver(frame)
                            }
                        }, 120L)
                    },
                    onTemplateCropped = { frame, cropRect ->
                        serviceScope.launch {
                            val result = withContext(Dispatchers.IO) {
                                saveCroppedTemplate(frame, cropRect)
                            }
                            if (!hasOverlayControls) {
                                captureManager.stop()
                            }
                            if (result != null) {
                                onCaptured(result)
                            } else {
                                HUI.showToast(R.string.autoclick_capture_failed)
                                onCancelled()
                            }
                        }
                    },
                    onCancelled = {
                        if (!hasOverlayControls) {
                            captureManager.stop()
                        }
                        onCancelled()
                    }
                )
            }
        }

        if (captureManager.isStarted || AutoClickProjectionHolder.hasGrant()) {
            beginCrop()
        } else {
            AutoClickProjectionActivity.requestProjection(this) { granted ->
                if (granted) {
                    beginCrop()
                } else {
                    mainHandler.post { onCancelled() }
                }
            }
        }
    }

    private fun saveCroppedTemplate(frame: Bitmap, cropRect: android.graphics.Rect): TemplateCropResult? {
        return try {
            val safeL = cropRect.left.coerceIn(0, (frame.width - 2).coerceAtLeast(0))
            val safeT = cropRect.top.coerceIn(0, (frame.height - 2).coerceAtLeast(0))
            val safeR = cropRect.right.coerceIn(safeL + 2, frame.width)
            val safeB = cropRect.bottom.coerceIn(safeT + 2, frame.height)
            val w = (safeR - safeL).coerceAtLeast(2)
            val h = (safeB - safeT).coerceAtLeast(2)
            val cropped = Bitmap.createBitmap(frame, safeL, safeT, w, h)
            try {
                val path = AutoClickRepository.saveTemplateBitmap(cropped, this)
                TemplateCropResult(
                    templatePath = path,
                    width = w,
                    height = h,
                    left = safeL,
                    top = safeT,
                    right = safeR,
                    bottom = safeB
                )
            } finally {
                cropped.recycle()
            }
        } catch (_: Throwable) {
            null
        } finally {
            if (!frame.isRecycled) frame.recycle()
        }
    }

    private fun stopIfOnlyPicking() {
        if (!hasOverlayControls) {
            stopServiceFully("picker_only_finished")
        }
    }

    private fun stopServiceFully(reason: String = "action_stop") {
        AutoClickLog.d("stopServiceFully reason=$reason")
        hasOverlayControls = false
        currentScenario = null
        overlay.hidePicker()
        overlay.hideControls()
        engine.stopAll()
        captureManager.stop()
        _sharedStatusFlow.value = AutoClickRuntimeStatus(state = EngineRunState.IDLE)
        requestTileUpdate()
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun refreshNotificationAndOverlay() {
        val st = engine.statusFlow.value
        if (hasOverlayControls) {
            overlay.updateStatus(st)
        }
        refreshNotification(st)
    }

    private fun ensureNotificationChannel() {
        val channel = NotificationChannelCompat.Builder(
            CHANNEL_ID,
            NotificationManagerCompat.IMPORTANCE_LOW
        )
            .setName(getString(R.string.autoclick_notification_channel))
            .setShowBadge(false)
            .build()
        NotificationManagerCompat.from(this).createNotificationChannel(channel)
    }

    private fun buildNotification(status: AutoClickRuntimeStatus) =
        NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_outline_touch_app)
            .setContentTitle(getString(R.string.title_auto_click))
            .setContentText(
                when (status.state) {
                    EngineRunState.RUNNING -> getString(
                        R.string.autoclick_notification_running,
                        status.scenarioName.ifBlank { getString(R.string.title_auto_click) },
                        status.cycleCount
                    )
                    EngineRunState.PAUSED -> getString(
                        R.string.autoclick_notification_paused,
                        status.scenarioName.ifBlank { getString(R.string.title_auto_click) }
                    )
                    else -> getString(
                        R.string.autoclick_notification_ready,
                        status.scenarioName.ifBlank { getString(R.string.title_auto_click) }
                    )
                }
            )
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(
                PendingIntent.getActivity(
                    this,
                    10,
                    Intent(this, MainActivity::class.java).apply {
                        flags = Intent.FLAG_ACTIVITY_SINGLE_TOP
                    },
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
                )
            )
            .apply {
                when (status.state) {
                    EngineRunState.RUNNING -> addAction(
                        R.drawable.ic_outline_pause,
                        getString(R.string.autoclick_notification_pause),
                        servicePendingIntent(ACTION_PAUSE, 11)
                    )
                    EngineRunState.PAUSED, EngineRunState.READY -> addAction(
                        R.drawable.ic_outline_play_arrow,
                        getString(R.string.autoclick_notification_resume),
                        servicePendingIntent(ACTION_RESUME, 12)
                    )
                    EngineRunState.IDLE -> Unit
                }
                addAction(
                    R.drawable.ic_outline_stop,
                    getString(R.string.autoclick_notification_stop),
                    servicePendingIntent(ACTION_STOP, 13)
                )
            }
            .build()

    private fun servicePendingIntent(action: String, reqCode: Int): PendingIntent =
        PendingIntent.getService(
            this,
            reqCode,
            Intent(this, AutoClickForegroundService::class.java).setAction(action),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

    private fun refreshNotification(status: AutoClickRuntimeStatus) {
        if (!isServiceActive) return
        NotificationManagerCompat.from(this).notify(NOTIFICATION_ID, buildNotification(status))
    }

    private fun startForegroundSafe(useMediaProjection: Boolean, status: AutoClickRuntimeStatus) {
        val notification = buildNotification(status)
        val fgsType = if (HTarget.U) {
            if (useMediaProjection && AutoClickProjectionHolder.hasGrant()) {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE or
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
            } else {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
            }
        } else {
            0
        }
        ServiceCompat.startForeground(this, NOTIFICATION_ID, notification, fgsType)
    }

    private fun requestTileUpdate() {
        if (HTarget.N) {
            runCatching {
                TileService.requestListeningState(
                    this,
                    ComponentName(this, AutoClickQSTileService::class.java)
                )
            }
        }
    }

    override fun onDestroy() {
        isServiceActive = false
        overlay.hidePicker()
        overlay.hideControls()
        engine.stopAll()
        captureManager.stop()
        serviceScope.cancel()
        _sharedStatusFlow.value = AutoClickRuntimeStatus(state = EngineRunState.IDLE)
        requestTileUpdate()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        private const val CHANNEL_ID = "autoclick_engine"
        private const val NOTIFICATION_ID = 4102

        const val ACTION_OPEN_OVERLAY = "com.sanctum.tower.autoclick.OPEN_OVERLAY"
        const val ACTION_PLAY_PAUSE = "com.sanctum.tower.autoclick.PLAY_PAUSE"
        const val ACTION_RESUME = "com.sanctum.tower.autoclick.RESUME"
        const val ACTION_PAUSE = "com.sanctum.tower.autoclick.PAUSE"
        const val ACTION_STOP = "com.sanctum.tower.autoclick.STOP"
        const val ACTION_PICK_POINT = "com.sanctum.tower.autoclick.PICK_POINT"
        const val ACTION_PICK_SWIPE = "com.sanctum.tower.autoclick.PICK_SWIPE"
        const val ACTION_PICK_AREA = "com.sanctum.tower.autoclick.PICK_AREA"
        const val ACTION_CROP_TEMPLATE = "com.sanctum.tower.autoclick.CROP_TEMPLATE"
        const val ACTION_TRY_CONDITION = "com.sanctum.tower.autoclick.TRY_CONDITION"

        const val EXTRA_SCENARIO_ID = "extra_scenario_id"
        const val EXTRA_AUTO_START = "extra_auto_start"
        const val EXTRA_X1 = "extra_x1"
        const val EXTRA_Y1 = "extra_y1"
        const val EXTRA_X2 = "extra_x2"
        const val EXTRA_Y2 = "extra_y2"

        @Volatile
        var isServiceActive: Boolean = false
            private set

        private val _sharedStatusFlow = MutableStateFlow(AutoClickRuntimeStatus())
        val sharedStatusFlow: StateFlow<AutoClickRuntimeStatus> = _sharedStatusFlow.asStateFlow()

        fun startOverlay(context: Context, scenarioId: String, autoStart: Boolean = false) {
            AutoClickLog.d("startOverlay dispatch scenarioId=$scenarioId autoStart=$autoStart")
            val intent = Intent(context, AutoClickForegroundService::class.java).apply {
                action = ACTION_OPEN_OVERLAY
                putExtra(EXTRA_SCENARIO_ID, scenarioId)
                putExtra(EXTRA_AUTO_START, autoStart)
            }
            ContextCompat.startForegroundService(context, intent)
        }

        fun pauseIfRunning(context: Context) {
            if (!isServiceActive) return
            if (sharedStatusFlow.value.state != EngineRunState.RUNNING) return
            val intent = Intent(context, AutoClickForegroundService::class.java).apply {
                action = ACTION_PAUSE
            }
            runCatching { context.startService(intent) }
        }

        fun stopOverlay(context: Context) {
            if (!isServiceActive) return
            val intent = Intent(context, AutoClickForegroundService::class.java).apply {
                action = ACTION_STOP
            }
            context.startService(intent)
        }

        fun pickPoint(
            context: Context,
            initX: Int? = null,
            initY: Int? = null,
            onPicked: (Int, Int) -> Unit
        ) {
            AutoClickPickCallbacks.onPointPicked = onPicked
            val intent = Intent(context, AutoClickForegroundService::class.java).apply {
                action = ACTION_PICK_POINT
                if (initX != null) putExtra(EXTRA_X1, initX)
                if (initY != null) putExtra(EXTRA_Y1, initY)
            }
            ContextCompat.startForegroundService(context, intent)
        }

        fun pickSwipe(
            context: Context,
            initFromX: Int? = null,
            initFromY: Int? = null,
            initToX: Int? = null,
            initToY: Int? = null,
            initDurationMs: Long = 350L,
            initWaypoints: List<GestureMotionPoint> = emptyList(),
            onPicked: (SwipeGesturePickerView.SwipePickResult) -> Unit
        ) {
            AutoClickPickCallbacks.onSwipePicked = onPicked
            AutoClickPickCallbacks.pendingSwipeInitial = SwipePickInitial(
                fromX = initFromX,
                fromY = initFromY,
                toX = initToX,
                toY = initToY,
                durationMs = initDurationMs,
                waypoints = initWaypoints
            )
            val intent = Intent(context, AutoClickForegroundService::class.java).apply {
                action = ACTION_PICK_SWIPE
                if (initFromX != null) putExtra(EXTRA_X1, initFromX)
                if (initFromY != null) putExtra(EXTRA_Y1, initFromY)
                if (initToX != null) putExtra(EXTRA_X2, initToX)
                if (initToY != null) putExtra(EXTRA_Y2, initToY)
            }
            ContextCompat.startForegroundService(context, intent)
        }

        fun pickArea(
            context: Context,
            left: Int = 0,
            top: Int = 0,
            right: Int = 0,
            bottom: Int = 0,
            onPicked: (Int, Int, Int, Int) -> Unit
        ) {
            AutoClickPickCallbacks.onAreaPicked = onPicked
            val intent = Intent(context, AutoClickForegroundService::class.java).apply {
                action = ACTION_PICK_AREA
                putExtra(EXTRA_X1, left)
                putExtra(EXTRA_Y1, top)
                putExtra(EXTRA_X2, right)
                putExtra(EXTRA_Y2, bottom)
            }
            ContextCompat.startForegroundService(context, intent)
        }

        fun captureTemplate(context: Context, onCaptured: (TemplateCropResult) -> Unit) {
            AutoClickPickCallbacks.onTemplateCaptured = onCaptured
            val intent = Intent(context, AutoClickForegroundService::class.java).apply {
                action = ACTION_CROP_TEMPLATE
            }
            ContextCompat.startForegroundService(context, intent)
        }

        fun tryCondition(
            context: Context,
            condition: SmartCondition.ImageCondition,
            detectionQualityPx: Int,
            onResult: (ImageConditionTryResult) -> Unit
        ) {
            AutoClickPickCallbacks.pendingTryCondition = condition to detectionQualityPx
            AutoClickPickCallbacks.onConditionTried = onResult
            val intent = Intent(context, AutoClickForegroundService::class.java).apply {
                action = ACTION_TRY_CONDITION
            }
            ContextCompat.startForegroundService(context, intent)
        }
    }
}
