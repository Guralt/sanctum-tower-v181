package com.sanctum.tower.autoclick.service

import android.accessibilityservice.AccessibilityService
import android.os.Build
import android.os.Bundle
import android.view.KeyEvent
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import androidx.annotation.RequiresApi
import com.sanctum.tower.autoclick.AutoClickLog
import com.sanctum.tower.autoclick.engine.AndroidGestureBuilder
import com.sanctum.tower.autoclick.engine.GestureExecutor
import com.sanctum.tower.autoclick.model.EngineRunState
import com.sanctum.tower.autoclick.model.GestureMotionPoint
import com.sanctum.tower.dimmer.DimmerPreferences
import com.sanctum.tower.dimmer.DimmerService
import java.util.concurrent.atomic.AtomicReference

enum class WriteTextOutcome {
    SUCCESS,
    NO_FOCUSED_INPUT,
    SET_TEXT_FAILED
}

class AutoClickAccessibilityService : AccessibilityService() {

    private val gestureExecutor: GestureExecutor? by lazy {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) GestureExecutor() else null
    }

    private var consumedVolumeDownPress = false

    override fun onServiceConnected() {
        super.onServiceConnected()
        consumedVolumeDownPress = false
        instanceRef.set(this)
        DimmerPreferences.clearAccessibilityOverlayError()
        DimmerService.onAccessibilityStateChanged(this)
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        // Window event stream is intentionally ignored. Focused input is queried on demand only.
    }

    override fun onKeyEvent(event: KeyEvent?): Boolean {
        if (event == null || event.keyCode != KeyEvent.KEYCODE_VOLUME_DOWN) {
            return super.onKeyEvent(event)
        }
        when (event.action) {
            KeyEvent.ACTION_DOWN -> {
                if (event.repeatCount == 0) {
                    val isRunning = AutoClickForegroundService.isServiceActive &&
                        AutoClickForegroundService.sharedStatusFlow.value.state == EngineRunState.RUNNING
                    if (isRunning) {
                        consumedVolumeDownPress = true
                        AutoClickLog.d("Volume Down pressed while RUNNING -> pausing scenario/sequence")
                        AutoClickForegroundService.pauseIfRunning(this)
                        return true
                    }
                    consumedVolumeDownPress = false
                } else if (consumedVolumeDownPress) {
                    return true
                }
            }

            KeyEvent.ACTION_UP -> {
                if (consumedVolumeDownPress) {
                    consumedVolumeDownPress = false
                    return true
                }
            }
        }
        return super.onKeyEvent(event)
    }

    override fun onInterrupt() {
        consumedVolumeDownPress = false
        // No continuous feedback state to interrupt.
    }

    override fun onDestroy() {
        consumedVolumeDownPress = false
        instanceRef.compareAndSet(this, null)
        DimmerService.onAccessibilityStateChanged(this)
        super.onDestroy()
    }

    @RequiresApi(Build.VERSION_CODES.N)
    suspend fun dispatchBuiltGesture(builtGesture: AndroidGestureBuilder.BuiltGesture): Boolean {
        val executor = gestureExecutor ?: return false
        return executor.execute(this, builtGesture)
    }

    @RequiresApi(Build.VERSION_CODES.N)
    suspend fun dispatchClick(
        x: Int,
        y: Int,
        durationMs: Long,
        randomize: Boolean = false
    ): Boolean {
        val built = AndroidGestureBuilder.buildClick(
            x = x,
            y = y,
            pressDurationMs = durationMs,
            randomize = randomize
        ) ?: return false
        return dispatchBuiltGesture(built)
    }

    @RequiresApi(Build.VERSION_CODES.N)
    suspend fun dispatchSwipe(
        fromX: Int,
        fromY: Int,
        toX: Int,
        toY: Int,
        durationMs: Long,
        waypoints: List<GestureMotionPoint> = emptyList(),
        randomize: Boolean = false
    ): Boolean {
        val built = AndroidGestureBuilder.buildSwipe(
            fromX = fromX,
            fromY = fromY,
            toX = toX,
            toY = toY,
            swipeDurationMs = durationMs,
            waypoints = waypoints,
            randomize = randomize
        ) ?: return false
        return dispatchBuiltGesture(built)
    }

    fun writeTextToFocusedInput(text: String, validateInput: Boolean): WriteTextOutcome {
        val root = rootInActiveWindow ?: return WriteTextOutcome.NO_FOCUSED_INPUT
        val focused = try {
            root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
        } finally {
            @Suppress("DEPRECATION")
            runCatching { root.recycle() }
        } ?: return WriteTextOutcome.NO_FOCUSED_INPUT

        return try {
            val args = Bundle().apply {
                putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
            }
            val setOk = focused.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
            if (!setOk) {
                return WriteTextOutcome.SET_TEXT_FAILED
            }
            if (validateInput && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                focused.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)
            }
            WriteTextOutcome.SUCCESS
        } finally {
            @Suppress("DEPRECATION")
            runCatching { focused.recycle() }
        }
    }

    fun performSystemGlobalAction(globalAction: Int): Boolean =
        runCatching { performGlobalAction(globalAction) }.getOrDefault(false)

    companion object {
        private val instanceRef = AtomicReference<AutoClickAccessibilityService?>(null)

        fun getInstance(): AutoClickAccessibilityService? = instanceRef.get()

        fun isRunning(): Boolean = instanceRef.get() != null
    }
}
