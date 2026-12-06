package com.sanctum.tower.autoclick

import android.util.Log

internal object AutoClickLog {
    const val TAG = "AutoClick"

    fun d(message: String) {
        Log.d(TAG, message)
    }

    fun w(message: String, tr: Throwable? = null) {
        if (tr != null) Log.w(TAG, message, tr) else Log.w(TAG, message)
    }

    fun e(message: String, tr: Throwable? = null) {
        if (tr != null) Log.e(TAG, message, tr) else Log.e(TAG, message)
    }
}
