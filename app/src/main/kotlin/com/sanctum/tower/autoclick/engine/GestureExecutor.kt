package com.sanctum.tower.autoclick.engine

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.os.Build
import androidx.annotation.RequiresApi
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Sequential slice gesture executor modeled on Smart-AutoClicker's GestureExecutor.
 * Dispatches each GestureDescription slice on Main thread and awaits completion with timeout safety.
 */
@RequiresApi(Build.VERSION_CODES.N)
class GestureExecutor {

    suspend fun execute(
        service: AccessibilityService,
        builtGesture: AndroidGestureBuilder.BuiltGesture
    ): Boolean {
        if (builtGesture.slices.isEmpty()) return false
        for (slice in builtGesture.slices) {
            val ok = dispatchSlice(service, slice.description, slice.expectedDurationMs)
            if (!ok) return false
        }
        return true
    }

    private suspend fun dispatchSlice(
        service: AccessibilityService,
        gesture: GestureDescription,
        expectedDurationMs: Long
    ): Boolean = withContext(Dispatchers.Main.immediate) {
        val result = CompletableDeferred<Boolean>()
        val dispatched = try {
            service.dispatchGesture(
                gesture,
                object : AccessibilityService.GestureResultCallback() {
                    override fun onCompleted(gestureDescription: GestureDescription?) {
                        result.complete(true)
                    }

                    override fun onCancelled(gestureDescription: GestureDescription?) {
                        result.complete(false)
                    }
                },
                null
            )
        } catch (_: RuntimeException) {
            false
        }

        if (!dispatched) return@withContext false

        val timeoutMs = expectedDurationMs.coerceAtLeast(1L) + GESTURE_CALLBACK_TIMEOUT_BUFFER_MS
        withTimeoutOrNull(timeoutMs) {
            result.await()
        } ?: false
    }

    private companion object {
        const val GESTURE_CALLBACK_TIMEOUT_BUFFER_MS = 5_000L
    }
}
