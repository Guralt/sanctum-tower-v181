package com.sanctum.tower.dimmer

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.PixelFormat
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.view.Gravity
import android.view.WindowManager
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.sanctum.tower.R
import com.sanctum.tower.autoclick.permissions.AutoClickPermissions
import com.sanctum.tower.autoclick.service.AutoClickAccessibilityService
import com.sanctum.tower.ui.main.MainActivity
import com.sanctum.tower.utils.HUI

class DimmerService : Service() {

    private val mainHandler = Handler(Looper.getMainLooper())
    private var attachedWindowManager: WindowManager? = null
    private var overlayView: DimmerOverlayView? = null
    private var activeMode: DimmerOverlayMode = DimmerOverlayMode.OFF

    companion object {
        const val ACTION_START = "com.sanctum.tower.dimmer.action.START"
        const val ACTION_STOP = "com.sanctum.tower.dimmer.action.STOP"
        const val ACTION_REFRESH = "com.sanctum.tower.dimmer.action.REFRESH"

        private const val CHANNEL_ID = "dimmer_overlay_channel"
        private const val NOTIFICATION_ID = 9301
        private const val REQ_SETTINGS = 301
        private const val REQ_STOP = 302

        @Volatile
        private var activeInstance: DimmerService? = null

        fun start(context: Context) {
            val appCtx = context.applicationContext
            val intent = Intent(appCtx, DimmerService::class.java).apply {
                action = ACTION_START
            }
            ContextCompat.startForegroundService(appCtx, intent)
        }

        fun stop(context: Context) {
            val appCtx = context.applicationContext
            val instance = activeInstance
            if (instance != null) {
                instance.mainHandler.post { instance.stopServiceSafely() }
                return
            }
            if (DimmerPreferences.runtimeFlow.value.isActive) {
                runCatching {
                    appCtx.startService(
                        Intent(appCtx, DimmerService::class.java).apply { action = ACTION_STOP }
                    )
                }.onFailure {
                    appCtx.stopService(Intent(appCtx, DimmerService::class.java))
                    DimmerPreferences.updateRuntimeState(false, DimmerOverlayMode.OFF)
                }
            } else {
                appCtx.stopService(Intent(appCtx, DimmerService::class.java))
                DimmerPreferences.updateRuntimeState(false, DimmerOverlayMode.OFF)
            }
        }

        fun onConfigUpdated(context: Context) {
            val instance = activeInstance
            if (instance != null) {
                instance.mainHandler.post { instance.applyCurrentConfig() }
            } else if (DimmerPreferences.runtimeFlow.value.isActive) {
                runCatching {
                    context.applicationContext.startService(
                        Intent(context.applicationContext, DimmerService::class.java).apply {
                            action = ACTION_REFRESH
                        }
                    )
                }
            }
        }

        fun onAccessibilityStateChanged(context: Context) {
            val instance = activeInstance ?: return
            instance.mainHandler.post { instance.applyCurrentConfig() }
        }

        fun canStartInCurrentMode(context: Context): Boolean =
            AutoClickAccessibilityService.isRunning() ||
                AutoClickPermissions.checkOverlayAttachable(context).attachable
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        activeInstance = this
        ensureNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopServiceSafely()
                return START_NOT_STICKY
            }
            ACTION_REFRESH -> {
                if (activeMode == DimmerOverlayMode.OFF && overlayView == null) {
                    promoteForeground(buildNotification(DimmerPreferences.getConfig(this), DimmerOverlayMode.OFF))
                }
                applyCurrentConfig()
            }
            else -> {
                val config = DimmerPreferences.getConfig(this)
                promoteForeground(buildNotification(config, activeMode))
                applyCurrentConfig()
            }
        }
        return START_STICKY
    }

    override fun onDestroy() {
        detachOverlay()
        DimmerPreferences.updateRuntimeState(false, DimmerOverlayMode.OFF)
        if (activeInstance === this) {
            activeInstance = null
        }
        super.onDestroy()
    }

    private fun applyCurrentConfig() {
        val config = DimmerPreferences.getConfig(this)
        val a11yService = AutoClickAccessibilityService.getInstance()
        val overlayPerm = AutoClickPermissions.checkOverlayAttachable(this).attachable

        val a11yWindowManager = a11yService?.getSystemService(Context.WINDOW_SERVICE) as? WindowManager
        if (a11yService != null && a11yWindowManager != null) {
            if (overlayView != null &&
                activeMode == DimmerOverlayMode.ACCESSIBILITY_SYSTEM &&
                attachedWindowManager === a11yWindowManager
            ) {
                overlayView?.updateConfig(config)
                DimmerPreferences.clearAccessibilityOverlayError()
                DimmerPreferences.updateRuntimeState(true, DimmerOverlayMode.ACCESSIBILITY_SYSTEM)
                updateNotification(config, DimmerOverlayMode.ACCESSIBILITY_SYSTEM)
                return
            }

            if (attachOverlay(config, DimmerOverlayMode.ACCESSIBILITY_SYSTEM, a11yWindowManager)) {
                DimmerPreferences.clearAccessibilityOverlayError()
                return
            }
            DimmerPreferences.reportAccessibilityOverlayError("Accessibility overlay attach failed")
        }

        if (overlayPerm) {
            val appWindowManager = applicationContext.getSystemService(Context.WINDOW_SERVICE) as? WindowManager
            if (appWindowManager == null) {
                stopServiceSafely()
                return
            }
            if (overlayView != null &&
                activeMode == DimmerOverlayMode.STANDARD_APP &&
                attachedWindowManager === appWindowManager
            ) {
                overlayView?.updateConfig(config)
                DimmerPreferences.updateRuntimeState(true, DimmerOverlayMode.STANDARD_APP)
                updateNotification(config, DimmerOverlayMode.STANDARD_APP)
                return
            }
            if (attachOverlay(config, DimmerOverlayMode.STANDARD_APP, appWindowManager)) {
                return
            }
        }

        mainHandler.post {
            HUI.showToast(R.string.dimmer_accessibility_or_overlay_missing, isLengthLong = true)
        }
        stopServiceSafely()
    }

    private fun attachOverlay(
        config: DimmerConfig,
        targetMode: DimmerOverlayMode,
        targetWindowManager: WindowManager
    ): Boolean {
        detachOverlay()

        val view = DimmerOverlayView(this).apply {
            updateConfig(config)
        }
        val windowType = when (targetMode) {
            DimmerOverlayMode.ACCESSIBILITY_SYSTEM -> WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY
            DimmerOverlayMode.STANDARD_APP -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
            } else {
                @Suppress("DEPRECATION")
                WindowManager.LayoutParams.TYPE_SYSTEM_ALERT
            }
            DimmerOverlayMode.OFF -> return false
        }

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            windowType,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = 0
            y = 0
            title = "SanctumDimmerOverlay"
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }

        val attached = runCatching {
            targetWindowManager.addView(view, params)
            true
        }.getOrElse { false }

        if (!attached) {
            return false
        }

        overlayView = view
        attachedWindowManager = targetWindowManager
        activeMode = targetMode
        DimmerPreferences.updateRuntimeState(true, targetMode)
        updateNotification(config, targetMode)
        return true
    }

    private fun detachOverlay() {
        val view = overlayView
        val wm = attachedWindowManager
        overlayView = null
        attachedWindowManager = null
        activeMode = DimmerOverlayMode.OFF
        if (view != null && wm != null) {
            runCatching { wm.removeViewImmediate(view) }
        }
    }

    private fun stopServiceSafely() {
        detachOverlay()
        DimmerPreferences.updateRuntimeState(false, DimmerOverlayMode.OFF)
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun promoteForeground(notification: Notification) {
        val fgsType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
        } else {
            0
        }
        ServiceCompat.startForeground(this, NOTIFICATION_ID, notification, fgsType)
    }

    private fun updateNotification(config: DimmerConfig, mode: DimmerOverlayMode) {
        runCatching {
            NotificationManagerCompat.from(this).notify(
                NOTIFICATION_ID,
                buildNotification(config, mode)
            )
        }
    }

    private fun buildNotification(config: DimmerConfig, mode: DimmerOverlayMode): Notification {
        val openSettingsIntent = PendingIntent.getActivity(
            this,
            REQ_SETTINGS,
            Intent(this, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
                putExtra(MainActivity.EXTRA_OPEN_DIMMER, true)
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val stopIntent = PendingIntent.getService(
            this,
            REQ_STOP,
            Intent(this, DimmerService::class.java).apply { action = ACTION_STOP },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val styleLabel = getString(
            if (config.style == DimmerStyle.EDGE_VIGNETTE) {
                R.string.dimmer_style_vignette
            } else {
                R.string.dimmer_style_full
            }
        )
        val modeLabel = getString(
            when (mode) {
                DimmerOverlayMode.ACCESSIBILITY_SYSTEM -> R.string.dimmer_mode_system_short
                DimmerOverlayMode.STANDARD_APP -> R.string.dimmer_mode_standard_short
                DimmerOverlayMode.OFF -> R.string.dimmer_mode_off
            }
        )
        val body = getString(
            R.string.dimmer_notif_body,
            styleLabel,
            config.intensityPercent,
            modeLabel
        )

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_outline_visibility)
            .setContentTitle(getString(R.string.dimmer_notif_title))
            .setContentText(body)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setContentIntent(openSettingsIntent)
            .addAction(
                R.drawable.ic_outline_stop,
                getString(R.string.dimmer_turn_off),
                stopIntent
            )
            .build()
    }

    private fun ensureNotificationChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val manager = getSystemService(NotificationManager::class.java) ?: return
        if (manager.getNotificationChannel(CHANNEL_ID) != null) return
        val channel = NotificationChannel(
            CHANNEL_ID,
            getString(R.string.dimmer_notif_channel_name),
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = getString(R.string.dimmer_notif_channel_desc)
            setShowBadge(false)
        }
        manager.createNotificationChannel(channel)
    }
}
