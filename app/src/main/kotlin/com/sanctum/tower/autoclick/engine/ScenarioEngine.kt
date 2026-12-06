package com.sanctum.tower.autoclick.engine

import android.Manifest
import android.accessibilityservice.AccessibilityService
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.os.Build
import android.os.SystemClock
import androidx.annotation.RequiresApi
import androidx.core.app.NotificationChannelCompat
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.sanctum.tower.R
import com.sanctum.tower.autoclick.AutoClickLog
import com.sanctum.tower.autoclick.detection.BitmapTemplateMatcher
import com.sanctum.tower.autoclick.detection.ScreenCaptureManager
import com.sanctum.tower.autoclick.model.AutoClickRuntimeStatus
import com.sanctum.tower.autoclick.model.AutoClickScenario
import com.sanctum.tower.autoclick.model.ConditionOperator
import com.sanctum.tower.autoclick.model.CounterComparison
import com.sanctum.tower.autoclick.model.CounterOpType
import com.sanctum.tower.autoclick.model.EngineRunState
import com.sanctum.tower.autoclick.model.EventToggleType
import com.sanctum.tower.autoclick.model.RegularAction
import com.sanctum.tower.autoclick.model.ScenarioMode
import com.sanctum.tower.autoclick.model.SmartAction
import com.sanctum.tower.autoclick.model.SmartCondition
import com.sanctum.tower.autoclick.model.SmartEvent
import com.sanctum.tower.autoclick.model.SmartNotificationImportance
import com.sanctum.tower.autoclick.model.SmartScenarioCounters
import com.sanctum.tower.autoclick.model.SystemActionType
import com.sanctum.tower.autoclick.service.AutoClickAccessibilityService
import com.sanctum.tower.autoclick.service.WriteTextOutcome
import com.sanctum.tower.utils.HTarget
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.roundToInt

class ScenarioEngine(
    private val context: Context,
    private val captureManager: ScreenCaptureManager,
    private val onRequestFinished: () -> Unit = {}
) {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var runJob: Job? = null

    @Volatile
    private var paused: Boolean = false

    private val _statusFlow = MutableStateFlow(AutoClickRuntimeStatus())
    val statusFlow: StateFlow<AutoClickRuntimeStatus> = _statusFlow.asStateFlow()

    private var broadcastReceiver: BroadcastReceiver? = null
    private val pendingBroadcasts = ConcurrentHashMap.newKeySet<String>()

    fun prepareReady(
        scenario: AutoClickScenario,
        projectionActive: Boolean,
        resetMetrics: Boolean = true
    ) {
        stopExecutionOnly()
        val prev = _statusFlow.value
        _statusFlow.value = if (resetMetrics) {
            AutoClickRuntimeStatus(
                state = EngineRunState.READY,
                scenarioId = scenario.id,
                scenarioName = scenario.name,
                scenarioMode = scenario.mode,
                cycleCount = 0,
                lastMatchLabel = "",
                lastMatchTimeMs = 0L,
                lastImageConfidencePercent = null,
                lastImageConditionName = "",
                runtimeWarning = "",
                projectionActive = projectionActive
            )
        } else {
            prev.copy(
                state = EngineRunState.READY,
                scenarioId = scenario.id,
                scenarioName = scenario.name,
                scenarioMode = scenario.mode,
                projectionActive = projectionActive
            )
        }
    }

    fun reportWarning(warning: String) {
        _statusFlow.value = _statusFlow.value.copy(
            runtimeWarning = warning,
            projectionActive = captureManager.isStarted
        )
    }

    fun start(scenario: AutoClickScenario) {
        if (!HTarget.N) return
        stopExecutionOnly()
        paused = false

        _statusFlow.value = AutoClickRuntimeStatus(
            state = EngineRunState.RUNNING,
            scenarioId = scenario.id,
            scenarioName = scenario.name,
            scenarioMode = scenario.mode,
            cycleCount = 0,
            lastMatchLabel = "",
            lastMatchTimeMs = 0L,
            lastImageConfidencePercent = null,
            lastImageConditionName = "",
            runtimeWarning = "",
            projectionActive = captureManager.isStarted
        )

        runJob = scope.launch {
            try {
                when (scenario) {
                    is AutoClickScenario.RegularScenario -> runRegular(scenario)
                    is AutoClickScenario.SmartScenario -> runSmart(scenario)
                }
            } catch (_: CancellationException) {
                // Clean cancellation
            } finally {
                unregisterBroadcasts()
                paused = false
                if (_statusFlow.value.state != EngineRunState.IDLE) {
                    _statusFlow.value = _statusFlow.value.copy(
                        state = EngineRunState.READY,
                        projectionActive = captureManager.isStarted
                    )
                }
                onRequestFinished()
            }
        }
    }

    fun pause() {
        if (_statusFlow.value.state == EngineRunState.RUNNING) {
            paused = true
            _statusFlow.value = _statusFlow.value.copy(state = EngineRunState.PAUSED)
        }
    }

    fun resume() {
        if (_statusFlow.value.state == EngineRunState.PAUSED) {
            paused = false
            _statusFlow.value = _statusFlow.value.copy(state = EngineRunState.RUNNING)
        }
    }

    fun stopAll() {
        stopExecutionOnly()
        _statusFlow.value = AutoClickRuntimeStatus(state = EngineRunState.IDLE)
    }

    fun testRegularAction(action: RegularAction, randomize: Boolean = false, onFinished: () -> Unit = {}) {
        if (!HTarget.N) {
            onFinished()
            return
        }
        // Try always executes a single repetition even if action.isInfinite or repeatCount > 1.
        scope.launch {
            try {
                val service = AutoClickAccessibilityService.getInstance()
                AutoClickLog.d(
                    "testRegularAction name=\"${action.name}\" id=${action.id} " +
                        "a11y=${service != null} (infinite=${action.isInfinite})"
                )
                if (service != null) {
                    val ok = dispatchRegularStepOnce(service, action, randomize, maxTryPauseMs = 5_000L)
                    AutoClickLog.d("testRegularAction finished id=${action.id} dispatched=$ok")
                }
            } finally {
                onFinished()
            }
        }
    }

    private fun stopExecutionOnly() {
        paused = false
        runJob?.cancel()
        runJob = null
        unregisterBroadcasts()
    }

    private suspend fun waitWhilePaused() {
        while (paused) {
            delay(80L)
        }
    }

    private suspend fun pauseCancellable(durationMs: Long) {
        var remaining = durationMs.coerceAtLeast(0L)
        while (remaining > 0L) {
            waitWhilePaused()
            val slice = remaining.coerceAtMost(80L)
            delay(slice)
            remaining -= slice
        }
    }

    @RequiresApi(Build.VERSION_CODES.N)
    private suspend fun dispatchRegularStepOnce(
        service: AutoClickAccessibilityService,
        step: RegularAction,
        randomize: Boolean,
        maxTryPauseMs: Long? = null
    ): Boolean = when (step) {
        is RegularAction.Click -> service.dispatchClick(
            x = step.x,
            y = step.y,
            durationMs = step.pressDurationMs,
            randomize = randomize
        )
        is RegularAction.Swipe -> service.dispatchSwipe(
            fromX = step.fromX,
            fromY = step.fromY,
            toX = step.toX,
            toY = step.toY,
            durationMs = step.swipeDurationMs,
            waypoints = step.waypoints,
            randomize = randomize
        )
        is RegularAction.Pause -> {
            val baseDur = maxTryPauseMs?.let { step.pauseDurationMs.coerceIn(0L, it) }
                ?: step.pauseDurationMs
            val dur = AndroidGestureBuilder.randomizeDuration(
                baseMs = baseDur,
                randomize = randomize,
                minMs = 0L
            )
            pauseCancellable(dur)
            true
        }
    }

    @RequiresApi(Build.VERSION_CODES.N)
    private suspend fun runRegular(scenario: AutoClickScenario.RegularScenario) {
        if (scenario.steps.isEmpty()) {
            AutoClickLog.w("runRegular aborted: scenario=\"${scenario.name}\" has 0 steps")
            return
        }
        val startTime = SystemClock.uptimeMillis()
        val maxDurationMs = if (!scenario.maxDurationUnlimited) {
            scenario.maxDurationMinutes.coerceAtLeast(1).toLong() * 60_000L
        } else {
            0L
        }
        AutoClickLog.d(
            "runRegular started id=${scenario.id} name=\"${scenario.name}\" " +
                "steps=${scenario.steps.size} repeatCount=${scenario.repeatCount} " +
                "repeatUnlimited=${scenario.repeatUnlimited} " +
                "maxDurationMinutes=${scenario.maxDurationMinutes} " +
                "maxDurationUnlimited=${scenario.maxDurationUnlimited} " +
                "intervalMs=${scenario.intervalMs}"
        )

        var cycle = 0
        while (scope.isActive) {
            if (!scenario.repeatUnlimited && cycle >= scenario.repeatCount.coerceAtLeast(1)) break
            if (maxDurationMs > 0L && (SystemClock.uptimeMillis() - startTime) >= maxDurationMs) break

            for ((stepIndex, step) in scenario.steps.withIndex()) {
                if (!scope.isActive) return
                waitWhilePaused()
                if (maxDurationMs > 0L && (SystemClock.uptimeMillis() - startTime) >= maxDurationMs) return

                val targetRepeats = if (step.isInfinite) Int.MAX_VALUE else step.repeatCount.coerceAtLeast(1)
                if (step.isInfinite && stepIndex < scenario.steps.lastIndex) {
                    AutoClickLog.w(
                        "runRegular step #${stepIndex + 1} \"${step.name}\" is infinite; " +
                            "later steps in cycle will be blocked until stopped"
                    )
                }

                var rep = 0
                while (scope.isActive && (step.isInfinite || rep < targetRepeats)) {
                    waitWhilePaused()
                    if (maxDurationMs > 0L && (SystemClock.uptimeMillis() - startTime) >= maxDurationMs) return

                    val service = AutoClickAccessibilityService.getInstance()
                    if (service == null) {
                        AutoClickLog.w("runRegular waiting: AccessibilityService null at step #${stepIndex + 1}")
                        delay(150L)
                        continue
                    }

                    val ok = dispatchRegularStepOnce(service, step, scenario.randomize)
                    AutoClickLog.d(
                        "runRegular cycle=${cycle + 1} step=${stepIndex + 1}/${scenario.steps.size} " +
                            "\"${step.name}\" rep=${rep + 1}/${if (step.isInfinite) "inf" else targetRepeats} " +
                            "dispatched=$ok"
                    )
                    rep++

                    if (step.isInfinite || rep < targetRepeats) {
                        val repDelay = AndroidGestureBuilder.randomizeDuration(
                            baseMs = step.repeatDelayMs,
                            randomize = scenario.randomize,
                            minMs = 0L
                        )
                        if (repDelay > 0L) {
                            pauseCancellable(repDelay)
                        } else if (step.isInfinite) {
                            // Yield briefly on zero-delay infinite loops to keep dispatch responsive
                            pauseCancellable(30L)
                        }
                    }
                }

                val interval = AndroidGestureBuilder.randomizeDuration(
                    baseMs = scenario.intervalMs,
                    randomize = scenario.randomize,
                    minMs = 0L
                )
                if (interval > 0L) pauseCancellable(interval)
            }
            cycle++
            _statusFlow.value = _statusFlow.value.copy(cycleCount = cycle)
        }
    }

    @RequiresApi(Build.VERSION_CODES.N)
    private suspend fun runSmart(scenario: AutoClickScenario.SmartScenario) {
        val sortedEvents = scenario.events.sortedBy { it.priority }
        if (sortedEvents.isEmpty()) {
            _statusFlow.value = _statusFlow.value.copy(
                runtimeWarning = context.getString(R.string.autoclick_neural_warn_no_events)
            )
            return
        }

        val enabledEvents = HashMap<String, Boolean>(sortedEvents.size).apply {
            sortedEvents.forEach { put(it.id, it.enabledOnStart) }
        }
        if (enabledEvents.values.none { it }) {
            _statusFlow.value = _statusFlow.value.copy(
                runtimeWarning = context.getString(R.string.autoclick_neural_warn_no_enabled_events)
            )
            return
        }

        val startTime = SystemClock.uptimeMillis()
        val maxDurationMs = if (!scenario.maxDurationUnlimited) {
            scenario.maxDurationMinutes.coerceIn(1, 1440).toLong() * 60_000L
        } else {
            0L
        }

        val counters = HashMap<String, Int>()
        val timerBaselines = HashMap<String, Long>()
        val lastFiredAt = HashMap<String, Long>()
        val now0 = SystemClock.uptimeMillis()
        sortedEvents.forEach { ev ->
            ev.conditions.filterIsInstance<SmartCondition.TimerCondition>().forEach { cond ->
                timerBaselines[cond.id] = now0
            }
        }

        val templateCache = HashMap<String, Bitmap>()
        try {
            sortedEvents.forEach { ev ->
                ev.conditions.filterIsInstance<SmartCondition.ImageCondition>().forEach { img ->
                    if (img.templatePath.isNotBlank() && !templateCache.containsKey(img.templatePath)) {
                        BitmapTemplateMatcher.loadTemplateBitmap(img.templatePath)?.let { bmp ->
                            templateCache[img.templatePath] = bmp
                        }
                    }
                }
            }

            val broadcastActions = sortedEvents
                .flatMap { it.conditions }
                .filterIsInstance<SmartCondition.BroadcastCondition>()
                .map { it.action.trim() }
                .filter { it.isNotEmpty() }
                .distinct()
            registerBroadcasts(broadcastActions)

            var cycle = 0
            var stopRequested = false

            while (scope.isActive && !stopRequested) {
                waitWhilePaused()

                if (maxDurationMs > 0L && (SystemClock.uptimeMillis() - startTime) >= maxDurationMs) {
                    _statusFlow.value = _statusFlow.value.copy(
                        runtimeWarning = context.getString(
                            R.string.autoclick_neural_warn_max_duration,
                            scenario.maxDurationMinutes.coerceIn(1, 1440)
                        )
                    )
                    break
                }

                val activeEvents = sortedEvents.filter { enabledEvents[it.id] == true }
                if (activeEvents.isEmpty()) {
                    _statusFlow.value = _statusFlow.value.copy(
                        runtimeWarning = context.getString(R.string.autoclick_neural_warn_no_enabled_events)
                    )
                    break
                }

                val needsFrame = activeEvents.any { ev ->
                    ev.conditions.any { it is SmartCondition.ImageCondition }
                }

                var cycleWarning = ""
                if (needsFrame && !captureManager.isStarted) {
                    cycleWarning = context.getString(R.string.autoclick_neural_warn_capture_not_started)
                } else {
                    outerMissing@ for (ev in activeEvents) {
                        for (img in ev.conditions.filterIsInstance<SmartCondition.ImageCondition>()) {
                            val tpl = templateCache[img.templatePath]
                            if (tpl == null || tpl.isRecycled) {
                                val condLabel = img.name.ifBlank {
                                    context.getString(R.string.autoclick_cond_image)
                                }
                                cycleWarning = context.getString(
                                    R.string.autoclick_neural_warn_template_missing,
                                    condLabel,
                                    ev.name
                                )
                                break@outerMissing
                            }
                        }
                    }
                }

                var frame: Bitmap? = null
                try {
                    if (needsFrame && captureManager.isStarted) {
                        frame = captureManager.captureLatestBitmap(250L)
                    }

                    val now = SystemClock.uptimeMillis()
                    var matchedAnyEvent = false
                    var latestImgPct: Int? = null
                    var latestImgName = ""

                    for (ev in activeEvents) {
                        val retriggerMs = ev.retriggerDelayMs.coerceIn(0L, 60_000L)
                        val prevFired = lastFiredAt[ev.id]
                        if (retriggerMs > 0L && prevFired != null && (now - prevFired) < retriggerMs) {
                            continue
                        }

                        val eval = evaluateEvent(
                            event = ev,
                            frame = frame,
                            templateCache = templateCache,
                            detectWidth = scenario.detectionQualityPx,
                            counters = counters,
                            timerBaselines = timerBaselines,
                            now = now
                        )
                        if (eval.lastImageConfidencePercent != null) {
                            latestImgPct = eval.lastImageConfidencePercent
                            latestImgName = eval.lastImageConditionName
                        }
                        if (eval.matched) {
                            matchedAnyEvent = true
                            // Consume matched broadcast & restart matched timers
                            ev.conditions.forEach { cond ->
                                when (cond) {
                                    is SmartCondition.TimerCondition -> {
                                        if (cond.restartWhenMatched) {
                                            timerBaselines[cond.id] = SystemClock.uptimeMillis()
                                        }
                                    }
                                    is SmartCondition.BroadcastCondition -> {
                                        val act = cond.action.trim()
                                        if (act.isNotEmpty()) pendingBroadcasts.remove(act)
                                    }
                                    else -> Unit
                                }
                            }

                            _statusFlow.value = _statusFlow.value.copy(
                                lastMatchLabel = ev.name,
                                lastMatchTimeMs = System.currentTimeMillis(),
                                lastImageConfidencePercent = latestImgPct
                                    ?: _statusFlow.value.lastImageConfidencePercent,
                                lastImageConditionName = latestImgName.ifBlank {
                                    _statusFlow.value.lastImageConditionName
                                },
                                runtimeWarning = cycleWarning,
                                projectionActive = captureManager.isStarted
                            )

                            stopRequested = executeEventActions(
                                event = ev,
                                detectedX = eval.detectedX,
                                detectedY = eval.detectedY,
                                randomize = scenario.randomize,
                                counters = counters,
                                enabledEvents = enabledEvents,
                                sortedEvents = sortedEvents,
                                timerBaselines = timerBaselines
                            )
                            lastFiredAt[ev.id] = SystemClock.uptimeMillis()

                            cycle++
                            _statusFlow.value = _statusFlow.value.copy(cycleCount = cycle)
                            break
                        }
                    }

                    if (!matchedAnyEvent && !stopRequested) {
                        _statusFlow.value = _statusFlow.value.copy(
                            lastImageConfidencePercent = latestImgPct
                                ?: _statusFlow.value.lastImageConfidencePercent,
                            lastImageConditionName = latestImgName.ifBlank {
                                _statusFlow.value.lastImageConditionName
                            },
                            runtimeWarning = cycleWarning,
                            projectionActive = captureManager.isStarted
                        )
                    }

                    delay(if (matchedAnyEvent) 120L else 100L)
                } finally {
                    frame?.recycle()
                }
            }
        } finally {
            templateCache.values.forEach { bmp ->
                if (!bmp.isRecycled) bmp.recycle()
            }
            templateCache.clear()
            unregisterBroadcasts()
        }
    }

    private data class EventEvalResult(
        val matched: Boolean,
        val detectedX: Int?,
        val detectedY: Int?,
        val lastImageConfidencePercent: Int? = null,
        val lastImageConditionName: String = ""
    )

    private fun evaluateEvent(
        event: SmartEvent,
        frame: Bitmap?,
        templateCache: Map<String, Bitmap>,
        detectWidth: Int,
        counters: Map<String, Int>,
        timerBaselines: Map<String, Long>,
        now: Long
    ): EventEvalResult {
        if (event.conditions.isEmpty()) {
            return EventEvalResult(matched = false, detectedX = null, detectedY = null)
        }

        var lastMatchedX: Int? = null
        var lastMatchedY: Int? = null
        var lastImgPct: Int? = null
        var lastImgName = ""
        val isAnd = event.conditionOperator == ConditionOperator.AND

        for (cond in event.conditions) {
            var condOk = false
            when (cond) {
                is SmartCondition.ImageCondition -> {
                    val tpl = templateCache[cond.templatePath]
                    if (frame != null && tpl != null && !tpl.isRecycled) {
                        val res = BitmapTemplateMatcher.match(
                            screenBitmap = frame,
                            condition = cond,
                            templateBitmap = tpl,
                            maxDetectWidthPx = detectWidth
                        )
                        lastImgPct = (res.confidence * 100.0).roundToInt().coerceIn(0, 100)
                        lastImgName = cond.name.ifBlank { context.getString(R.string.autoclick_cond_image) }
                        condOk = (res.matched == cond.shouldBeDetected)
                        if (res.matched && cond.shouldBeDetected) {
                            lastMatchedX = res.centerX
                            lastMatchedY = res.centerY
                        }
                    }
                }

                is SmartCondition.TimerCondition -> {
                    val base = timerBaselines[cond.id] ?: now
                    condOk = (now - base) >= cond.durationMs
                }

                is SmartCondition.CounterCondition -> {
                    val actual = counters[cond.counterName.trim()] ?: 0
                    condOk = when (cond.comparison) {
                        CounterComparison.EQUALS -> actual == cond.value
                        CounterComparison.LOWER -> actual < cond.value
                        CounterComparison.LOWER_OR_EQUALS -> actual <= cond.value
                        CounterComparison.GREATER -> actual > cond.value
                        CounterComparison.GREATER_OR_EQUALS -> actual >= cond.value
                    }
                }

                is SmartCondition.BroadcastCondition -> {
                    val act = cond.action.trim()
                    condOk = act.isNotEmpty() && pendingBroadcasts.contains(act)
                }
            }

            if (isAnd && !condOk) {
                return EventEvalResult(false, null, null, lastImgPct, lastImgName)
            }
            if (!isAnd && condOk) {
                return EventEvalResult(true, lastMatchedX, lastMatchedY, lastImgPct, lastImgName)
            }
        }

        return if (isAnd) {
            EventEvalResult(true, lastMatchedX, lastMatchedY, lastImgPct, lastImgName)
        } else {
            EventEvalResult(false, null, null, lastImgPct, lastImgName)
        }
    }

    @RequiresApi(Build.VERSION_CODES.N)
    private suspend fun executeEventActions(
        event: SmartEvent,
        detectedX: Int?,
        detectedY: Int?,
        randomize: Boolean,
        counters: MutableMap<String, Int>,
        enabledEvents: MutableMap<String, Boolean>,
        sortedEvents: List<SmartEvent>,
        timerBaselines: MutableMap<String, Long>
    ): Boolean {
        for (act in event.actions) {
            if (!scope.isActive) return true
            waitWhilePaused()

            val service = AutoClickAccessibilityService.getInstance()
            when (act) {
                is SmartAction.ClickAction -> {
                    if (service != null) {
                        val baseX = if (act.clickOnDetected && detectedX != null) detectedX else act.x
                        val baseY = if (act.clickOnDetected && detectedY != null) detectedY else act.y
                        service.dispatchClick(
                            x = baseX,
                            y = baseY,
                            durationMs = act.pressDurationMs,
                            randomize = randomize
                        )
                    }
                }

                is SmartAction.SwipeAction -> {
                    if (service != null) {
                        service.dispatchSwipe(
                            fromX = act.fromX,
                            fromY = act.fromY,
                            toX = act.toX,
                            toY = act.toY,
                            durationMs = act.swipeDurationMs,
                            waypoints = act.waypoints,
                            randomize = randomize
                        )
                    }
                }

                is SmartAction.PauseAction -> {
                    pauseCancellable(
                        AndroidGestureBuilder.randomizeDuration(
                            baseMs = act.pauseDurationMs,
                            randomize = randomize,
                            minMs = 0L
                        )
                    )
                }

                is SmartAction.CounterOperationAction -> {
                    val key = act.counterName.trim()
                    if (key.isNotEmpty()) {
                        val current = counters[key] ?: 0
                        val operand = if (!act.valueCounterName.isNullOrBlank()) {
                            counters[act.valueCounterName.trim()] ?: 0
                        } else {
                            act.value
                        }
                        counters[key] = when (act.operation) {
                            CounterOpType.ADD -> current + operand
                            CounterOpType.MINUS -> current - operand
                            CounterOpType.SET -> operand
                        }
                    }
                }

                is SmartAction.ToggleEventAction -> {
                    if (act.stopScenario) {
                        return true
                    }
                    val list = act.effectiveChanges()
                    for (change in list) {
                        if (change.targetEventId.isNotEmpty() && enabledEvents.containsKey(change.targetEventId)) {
                            val prev = enabledEvents[change.targetEventId] == true
                            val appliedType = if (act.toggleAll) act.toggleAllType else change.toggleType
                            val next = when (appliedType) {
                                EventToggleType.ENABLE -> true
                                EventToggleType.DISABLE -> false
                                EventToggleType.TOGGLE -> !prev
                            }
                            enabledEvents[change.targetEventId] = next
                            if (next && !prev) {
                                val now = SystemClock.uptimeMillis()
                                sortedEvents.firstOrNull { it.id == change.targetEventId }
                                    ?.conditions
                                    ?.filterIsInstance<SmartCondition.TimerCondition>()
                                    ?.forEach { timerBaselines[it.id] = now }
                            }
                        }
                    }
                }

                is SmartAction.IntentAction -> {
                    val actName = act.action.trim()
                    val pkg = act.packageName.trim()
                    val cls = act.className.trim()
                    if (actName.isNotEmpty() || pkg.isNotEmpty()) {
                        val intent = Intent().apply {
                            if (actName.isNotEmpty()) action = actName
                            if (pkg.isNotEmpty() && cls.isNotEmpty()) {
                                val resolvedCls = if (cls.startsWith(".")) pkg + cls else cls
                                component = ComponentName(pkg, resolvedCls)
                            } else if (pkg.isNotEmpty()) {
                                setPackage(pkg)
                            }
                            if (act.flags != 0) {
                                flags = act.flags
                            }
                            if (!act.isBroadcast) {
                                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                            }
                            act.extras.forEach { (k, v) ->
                                val key = k.trim()
                                if (key.isNotEmpty()) {
                                    putExtra(key, v)
                                }
                            }
                        }
                        runCatching {
                            if (act.isBroadcast) {
                                context.sendBroadcast(intent)
                            } else {
                                context.startActivity(intent)
                            }
                        }.onFailure { err ->
                            reportWarning(
                                context.getString(
                                    R.string.autoclick_neural_warn_intent_failed,
                                    err.message ?: err::class.java.simpleName
                                )
                            )
                        }
                    }
                }

                is SmartAction.WriteTextAction -> {
                    val resolvedText = SmartScenarioCounters.resolvePlaceholders(act.text, counters)
                    if (service == null) {
                        reportWarning(context.getString(R.string.autoclick_neural_warn_a11y_missing))
                    } else {
                        when (service.writeTextToFocusedInput(resolvedText, act.validateInput)) {
                            WriteTextOutcome.SUCCESS -> Unit
                            WriteTextOutcome.NO_FOCUSED_INPUT -> {
                                reportWarning(context.getString(R.string.autoclick_neural_warn_no_focused_input))
                            }
                            WriteTextOutcome.SET_TEXT_FAILED -> {
                                reportWarning(context.getString(R.string.autoclick_neural_warn_write_text_failed))
                            }
                        }
                    }
                }

                is SmartAction.SystemAction -> {
                    if (service == null) {
                        reportWarning(context.getString(R.string.autoclick_neural_warn_a11y_missing))
                    } else {
                        val globalId = when (act.type) {
                            SystemActionType.BACK -> AccessibilityService.GLOBAL_ACTION_BACK
                            SystemActionType.HOME -> AccessibilityService.GLOBAL_ACTION_HOME
                            SystemActionType.RECENT_APPS -> AccessibilityService.GLOBAL_ACTION_RECENTS
                        }
                        if (!service.performSystemGlobalAction(globalId)) {
                            reportWarning(context.getString(R.string.autoclick_neural_warn_system_action_failed))
                        }
                    }
                }

                is SmartAction.NotificationAction -> {
                    val resolvedMessage = SmartScenarioCounters.resolvePlaceholders(act.message, counters)
                    postActionNotification(act.name, resolvedMessage, act.importance)
                }
            }
        }
        return false
    }

    private fun postActionNotification(
        title: String,
        message: String,
        importance: SmartNotificationImportance
    ) {
        val nm = NotificationManagerCompat.from(context)
        val hasPerm = !HTarget.T || ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.POST_NOTIFICATIONS
        ) == PackageManager.PERMISSION_GRANTED
        if (!hasPerm || !nm.areNotificationsEnabled()) {
            reportWarning(context.getString(R.string.autoclick_neural_warn_notification_disabled))
            return
        }

        val (channelId, channelImportance, compatPriority, channelNameRes) = when (importance) {
            SmartNotificationImportance.LOW -> Quad(
                ACTION_CHANNEL_LOW,
                NotificationManagerCompat.IMPORTANCE_LOW,
                NotificationCompat.PRIORITY_LOW,
                R.string.autoclick_notif_imp_low
            )
            SmartNotificationImportance.DEFAULT -> Quad(
                ACTION_CHANNEL_DEFAULT,
                NotificationManagerCompat.IMPORTANCE_DEFAULT,
                NotificationCompat.PRIORITY_DEFAULT,
                R.string.autoclick_notif_imp_normal
            )
            SmartNotificationImportance.HIGH -> Quad(
                ACTION_CHANNEL_HIGH,
                NotificationManagerCompat.IMPORTANCE_HIGH,
                NotificationCompat.PRIORITY_HIGH,
                R.string.autoclick_notif_imp_high
            )
        }

        val channel = NotificationChannelCompat.Builder(channelId, channelImportance)
            .setName(context.getString(channelNameRes))
            .build()
        nm.createNotificationChannel(channel)

        val notif = NotificationCompat.Builder(context, channelId)
            .setSmallIcon(R.drawable.ic_outline_bolt)
            .setContentTitle(title.ifBlank { context.getString(R.string.autoclick_act_notification) })
            .setContentText(message)
            .setStyle(NotificationCompat.BigTextStyle().bigText(message))
            .setPriority(compatPriority)
            .setAutoCancel(true)
            .build()

        val id = ACTION_NOTIF_BASE_ID + (actionNotifSeq.incrementAndGet() and 0x1F)
        runCatching { nm.notify(id, notif) }
            .onFailure {
                reportWarning(context.getString(R.string.autoclick_neural_warn_notification_disabled))
            }
    }

    private data class Quad<A, B, C, D>(val first: A, val second: B, val third: C, val fourth: D)

    private companion object {
        const val ACTION_CHANNEL_LOW = "autoclick_action_low"
        const val ACTION_CHANNEL_DEFAULT = "autoclick_action_default"
        const val ACTION_CHANNEL_HIGH = "autoclick_action_high"
        const val ACTION_NOTIF_BASE_ID = 4200
        val actionNotifSeq = AtomicInteger(0)
    }

    private fun registerBroadcasts(actions: List<String>) {
        unregisterBroadcasts()
        if (actions.isEmpty()) return
        pendingBroadcasts.clear()
        val filter = IntentFilter().apply {
            actions.forEach { addAction(it) }
        }
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(ctx: Context?, intent: Intent?) {
                intent?.action?.let { pendingBroadcasts.add(it) }
            }
        }
        broadcastReceiver = receiver
        runCatching {
            ContextCompat.registerReceiver(
                context,
                receiver,
                filter,
                ContextCompat.RECEIVER_EXPORTED
            )
        }
    }

    private fun unregisterBroadcasts() {
        broadcastReceiver?.let { receiver ->
            runCatching { context.unregisterReceiver(receiver) }
        }
        broadcastReceiver = null
        pendingBroadcasts.clear()
    }
}
