package com.sanctum.tower.autoclick.detection

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.util.DisplayMetrics
import android.view.WindowManager
import com.sanctum.tower.utils.HTarget

object AutoClickProjectionHolder {
    @Volatile
    private var resultCode: Int = Activity.RESULT_CANCELED

    @Volatile
    private var resultData: Intent? = null

    fun setGrant(code: Int, data: Intent?) {
        if (code == Activity.RESULT_OK && data != null) {
            resultCode = code
            resultData = data.clone() as Intent
        } else {
            clear()
        }
    }

    fun hasGrant(): Boolean = resultCode == Activity.RESULT_OK && resultData != null

    fun consumeGrant(): Pair<Int, Intent>? {
        val code = resultCode
        val data = resultData ?: return null
        if (code != Activity.RESULT_OK) return null
        return code to (data.clone() as Intent)
    }

    fun clear() {
        resultCode = Activity.RESULT_CANCELED
        resultData = null
    }
}

class ScreenCaptureManager(private val context: Context) {

    private var handlerThread: HandlerThread? = null
    private var handler: Handler? = null
    private var mediaProjection: MediaProjection? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var imageReader: ImageReader? = null

    @Volatile
    var isStarted: Boolean = false
        private set

    private var screenWidth: Int = 1080
    private var screenHeight: Int = 1920
    private var screenDensity: Int = 320

    private val projectionCallback = object : MediaProjection.Callback() {
        override fun onStop() {
            stop()
            AutoClickProjectionHolder.clear()
        }
    }

    fun start(onStopped: (() -> Unit)? = null): Boolean {
        if (isStarted) return true
        val grant = AutoClickProjectionHolder.consumeGrant() ?: return false
        val mgr = context.getSystemService(Context.MEDIA_PROJECTION_SERVICE) as? MediaProjectionManager
            ?: return false

        resolveDisplayMetrics()

        val ht = HandlerThread("SanctumCapture").apply { start() }
        val h = Handler(ht.looper)
        handlerThread = ht
        handler = h

        val projection = runCatching {
            mgr.getMediaProjection(grant.first, grant.second)
        }.getOrNull()
        if (projection == null) {
            stop()
            return false
        }

        projection.registerCallback(
            object : MediaProjection.Callback() {
                override fun onStop() {
                    projectionCallback.onStop()
                    onStopped?.invoke()
                }
            },
            h
        )

        val reader = ImageReader.newInstance(
            screenWidth,
            screenHeight,
            PixelFormat.RGBA_8888,
            2
        )

        val display = runCatching {
            projection.createVirtualDisplay(
                "SanctumAutoClickCapture",
                screenWidth,
                screenHeight,
                screenDensity,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                reader.surface,
                null,
                h
            )
        }.getOrNull()

        if (display == null) {
            reader.close()
            projection.stop()
            stop()
            return false
        }

        mediaProjection = projection
        imageReader = reader
        virtualDisplay = display
        isStarted = true
        return true
    }

    fun captureLatestBitmap(waitMs: Long = 350L): Bitmap? {
        val reader = imageReader ?: return null
        val deadline = SystemClock.uptimeMillis() + waitMs
        while (SystemClock.uptimeMillis() <= deadline) {
            val image = runCatching { reader.acquireLatestImage() }.getOrNull()
            if (image != null) {
                return try {
                    val planes = image.planes
                    if (planes.isEmpty()) return null
                    val buffer = planes[0].buffer
                    val pixelStride = planes[0].pixelStride
                    val rowStride = planes[0].rowStride
                    val rowPadding = rowStride - pixelStride * image.width
                    val rawWidth = image.width + rowPadding / pixelStride
                    val temp = Bitmap.createBitmap(rawWidth, image.height, Bitmap.Config.ARGB_8888)
                    temp.copyPixelsFromBuffer(buffer)
                    if (rawWidth == image.width) {
                        temp
                    } else {
                        val cropped = Bitmap.createBitmap(temp, 0, 0, image.width, image.height)
                        temp.recycle()
                        cropped
                    }
                } finally {
                    image.close()
                }
            }
            SystemClock.sleep(35L)
        }
        return null
    }

    fun stop() {
        isStarted = false
        runCatching { virtualDisplay?.release() }
        virtualDisplay = null
        runCatching { imageReader?.close() }
        imageReader = null
        runCatching { mediaProjection?.unregisterCallback(projectionCallback) }
        runCatching { mediaProjection?.stop() }
        mediaProjection = null
        handlerThread?.quitSafely()
        handlerThread = null
        handler = null
    }

    @Suppress("DEPRECATION")
    private fun resolveDisplayMetrics() {
        val wm = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
        if (HTarget.R) {
            val bounds = wm.maximumWindowMetrics.bounds
            screenWidth = bounds.width().coerceAtLeast(1)
            screenHeight = bounds.height().coerceAtLeast(1)
            screenDensity = context.resources.displayMetrics.densityDpi.coerceAtLeast(160)
        } else {
            val metrics = DisplayMetrics()
            wm.defaultDisplay.getRealMetrics(metrics)
            screenWidth = metrics.widthPixels.coerceAtLeast(1)
            screenHeight = metrics.heightPixels.coerceAtLeast(1)
            screenDensity = metrics.densityDpi.coerceAtLeast(160)
        }
    }
}
