package com.sanctum.tower.daemon

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.provider.Settings
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.RemoteInput
import androidx.core.app.ServiceCompat
import com.sanctum.tower.R
import com.sanctum.tower.ui.main.MainActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Foreground service that watches Wireless Debugging mDNS pairing endpoints (`_adb-tls-pairing._tcp`)
 * and posts a high-priority notification with a [RemoteInput] direct-reply field so users can
 * enter the 6-digit pairing code directly over Android Developer Options.
 */
class AdbPairingService : Service() {

    companion object {
        const val CHANNEL_ID = "adb_pairing_channel"
        private const val NOTIFICATION_ID = 9201
        private const val RESULT_NOTIFICATION_ID = 9202

        const val ACTION_START = "com.sanctum.tower.daemon.action.START_PAIRING_WATCH"
        const val ACTION_STOP = "com.sanctum.tower.daemon.action.STOP_PAIRING_WATCH"
        const val ACTION_SUBMIT_CODE = "com.sanctum.tower.daemon.action.SUBMIT_PAIRING_CODE"
        const val KEY_PAIRING_CODE = "pairing_code"

        private const val REQ_OPEN_APP = 101
        private const val REQ_DEV_OPTIONS = 102
        private const val REQ_REPLY = 103
        private const val REQ_STOP = 104
        private const val MDNS_OWNER = "pairing_service"

        fun start(context: Context) {
            val appCtx = context.applicationContext
            val intent = Intent(appCtx, AdbPairingService::class.java).apply {
                action = ACTION_START
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                appCtx.startForegroundService(intent)
            } else {
                appCtx.startService(intent)
            }
        }

        fun stop(context: Context) {
            val appCtx = context.applicationContext
            val intent = Intent(appCtx, AdbPairingService::class.java).apply {
                action = ACTION_STOP
            }
            runCatching { appCtx.startService(intent) }
        }
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var observerJob: Job? = null
    private var pairingJob: Job? = null

    @Volatile
    private var latestEndpoint: DiscoveredAdbEndpoint? = null

    @Volatile
    private var statusOverride: String? = null

    @Volatile
    private var isPairingInProgress: Boolean = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        ensureNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopWatchingAndExit()
                return START_NOT_STICKY
            }

            ACTION_SUBMIT_CODE -> {
                val replyText = RemoteInput.getResultsFromIntent(intent)
                    ?.getCharSequence(KEY_PAIRING_CODE)
                    ?.toString()
                    ?.trim()
                    .orEmpty()
                handleSubmittedCode(replyText)
                return START_NOT_STICKY
            }

            else -> {
                startWatching()
                return START_NOT_STICKY
            }
        }
    }

    override fun onDestroy() {
        observerJob?.cancel()
        pairingJob?.cancel()
        SanctumTowerManager.getMdnsDiscovery(this).release(MDNS_OWNER)
        scope.cancel()
        super.onDestroy()
    }

    private fun startWatching() {
        statusOverride = null
        isPairingInProgress = false
        val discovery = SanctumTowerManager.getMdnsDiscovery(this)
        latestEndpoint = discovery.pairingEndpoints.value.lastOrNull()
        discovery.acquire(MDNS_OWNER)

        promoteForeground(buildOngoingNotification(latestEndpoint, statusOverride, isPairingInProgress))

        if (observerJob?.isActive != true) {
            observerJob = scope.launch {
                combine(discovery.pairingEndpoints, discovery.lastError) { endpoints, error ->
                    endpoints.lastOrNull() to error
                }.collect { (endpoint, error) ->
                    latestEndpoint = endpoint
                    if (!isPairingInProgress) {
                        val effectiveStatus = statusOverride ?: error
                        updateOngoingNotification(endpoint, effectiveStatus, false)
                    }
                }
            }
        }
    }

    private fun handleSubmittedCode(rawCode: String) {
        val discovery = SanctumTowerManager.getMdnsDiscovery(this)
        val endpoint = latestEndpoint ?: discovery.pairingEndpoints.value.lastOrNull()
        val digits = rawCode.filter { it.isDigit() }

        if (endpoint == null) {
            val msg = getString(R.string.adb_pairing_notif_no_endpoint)
            statusOverride = msg
            SanctumTowerManager.setActionMessage(this, msg)
            updateOngoingNotification(null, msg, false)
            return
        }

        if (digits.length != 6) {
            val msg = getString(R.string.adb_pairing_notif_invalid_code)
            statusOverride = msg
            SanctumTowerManager.setActionMessage(this, msg)
            updateOngoingNotification(endpoint, msg, false)
            return
        }

        isPairingInProgress = true
        statusOverride = getString(R.string.adb_pairing_notif_in_progress, "${endpoint.host}:${endpoint.port}")
        updateOngoingNotification(endpoint, statusOverride, true)

        pairingJob?.cancel()
        pairingJob = scope.launch {
            val result = AdbPairingManager.pairWithCode(
                context = applicationContext,
                host = endpoint.host,
                port = endpoint.port,
                pairingCode = digits
            )
            when (result) {
                is AdbOperationResult.Success -> {
                    statusOverride = getString(R.string.adb_pairing_notif_connecting)
                    updateOngoingNotification(endpoint, statusOverride, true)

                    val connectEndpoint = awaitReachableConnectEndpoint(discovery)
                    val finalResult = if (connectEndpoint != null) {
                        AdbPairingManager.connectAndStartDaemon(
                            context = applicationContext,
                            host = connectEndpoint.host,
                            port = connectEndpoint.port
                        )
                    } else {
                        AdbOperationResult.Error(
                            getString(R.string.adb_pairing_notif_paired_connect_timeout)
                        )
                    }

                    isPairingInProgress = false
                    val finalMessage = when (finalResult) {
                        is AdbOperationResult.Success -> finalResult.message
                        is AdbOperationResult.Error -> finalResult.reason
                    }
                    SanctumTowerManager.setActionMessage(applicationContext, finalMessage)
                    SanctumTowerManager.refreshNow(applicationContext)

                    postCompletionNotification(
                        title = getString(
                            if (finalResult is AdbOperationResult.Success) {
                                R.string.adb_pairing_notif_daemon_started_title
                            } else {
                                R.string.adb_pairing_notif_success_title
                            }
                        ),
                        body = finalMessage
                    )
                    launchDaemonPanelToForeground()
                    stopWatchingAndExit()
                }

                is AdbOperationResult.Error -> {
                    isPairingInProgress = false
                    statusOverride = result.reason
                    SanctumTowerManager.setActionMessage(applicationContext, result.reason)
                    updateOngoingNotification(latestEndpoint ?: endpoint, result.reason, false)
                }
            }
        }
    }

    private suspend fun awaitReachableConnectEndpoint(
        discovery: AdbMdnsDiscovery
    ): DiscoveredAdbEndpoint? = withTimeoutOrNull(12_000L) {
        val findReachable: suspend (List<DiscoveredAdbEndpoint>) -> DiscoveredAdbEndpoint? = { list ->
            var match: DiscoveredAdbEndpoint? = null
            for (candidate in list.asReversed()) {
                if (AdbPairingManager.verifyPortReachable(candidate.host, candidate.port)) {
                    match = candidate
                    break
                }
            }
            match
        }

        // Fast path: check any already-discovered connect endpoints first
        findReachable(discovery.connectEndpoints.value)?.let { return@withTimeoutOrNull it }

        // Otherwise wait for _adb-tls-connect._tcp resolution & port readiness
        var resolved: DiscoveredAdbEndpoint? = null
        while (resolved == null) {
            val currentList = discovery.connectEndpoints.value
            if (currentList.isNotEmpty()) {
                resolved = findReachable(currentList)
            }
            if (resolved != null) break
            delay(300L)
        }
        resolved
    }

    private fun launchDaemonPanelToForeground() {
        runCatching {
            val intent = Intent(this, MainActivity::class.java).apply {
                addFlags(
                    Intent.FLAG_ACTIVITY_NEW_TASK or
                        Intent.FLAG_ACTIVITY_SINGLE_TOP or
                        Intent.FLAG_ACTIVITY_CLEAR_TOP or
                        Intent.FLAG_ACTIVITY_REORDER_TO_FRONT
                )
                putExtra(MainActivity.EXTRA_OPEN_DAEMON, true)
            }
            startActivity(intent)
        }
    }

    private fun stopWatchingAndExit() {
        observerJob?.cancel()
        observerJob = null
        pairingJob?.cancel()
        pairingJob = null
        SanctumTowerManager.getMdnsDiscovery(this).release(MDNS_OWNER)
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

    private fun updateOngoingNotification(
        endpoint: DiscoveredAdbEndpoint?,
        statusMessage: String?,
        busy: Boolean
    ) {
        runCatching {
            NotificationManagerCompat.from(this).notify(
                NOTIFICATION_ID,
                buildOngoingNotification(endpoint, statusMessage, busy)
            )
        }
    }

    private fun buildOngoingNotification(
        endpoint: DiscoveredAdbEndpoint?,
        statusMessage: String?,
        busy: Boolean
    ): Notification {
        val title = when {
            busy -> getString(R.string.adb_pairing_notif_title_pairing)
            endpoint != null -> getString(
                R.string.adb_pairing_notif_title_ready,
                "${endpoint.host}:${endpoint.port}"
            )
            else -> getString(R.string.adb_pairing_notif_title_searching)
        }

        val body = when {
            !statusMessage.isNullOrBlank() -> statusMessage
            endpoint != null -> getString(
                R.string.adb_pairing_notif_body_ready,
                "${endpoint.host}:${endpoint.port}"
            )
            else -> getString(R.string.adb_pairing_notif_body_searching)
        }

        val openAppIntent = PendingIntent.getActivity(
            this,
            REQ_OPEN_APP,
            Intent(this, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
                putExtra(MainActivity.EXTRA_OPEN_DAEMON, true)
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val devOptionsIntent = PendingIntent.getActivity(
            this,
            REQ_DEV_OPTIONS,
            Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val stopIntent = PendingIntent.getService(
            this,
            REQ_STOP,
            Intent(this, AdbPairingService::class.java).apply { action = ACTION_STOP },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val builder = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_tower)
            .setContentTitle(title)
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_STATUS)
            .setContentIntent(openAppIntent)

        if (!busy && endpoint != null) {
            val remoteInput = RemoteInput.Builder(KEY_PAIRING_CODE)
                .setLabel(getString(R.string.adb_pairing_notif_reply_hint))
                .build()

            val replyMutableFlag = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE
            } else {
                PendingIntent.FLAG_UPDATE_CURRENT
            }
            val replyPendingIntent = PendingIntent.getService(
                this,
                REQ_REPLY,
                Intent(this, AdbPairingService::class.java).apply {
                    action = ACTION_SUBMIT_CODE
                },
                replyMutableFlag
            )

            val replyAction = NotificationCompat.Action.Builder(
                R.drawable.ic_tower,
                getString(R.string.adb_pairing_notif_action_pair),
                replyPendingIntent
            )
                .addRemoteInput(remoteInput)
                .setAllowGeneratedReplies(false)
                .build()

            builder.addAction(replyAction)
        } else if (!busy) {
            builder.addAction(
                R.drawable.ic_baseline_settings,
                getString(R.string.sanctum_shizuku_open_dev_options),
                devOptionsIntent
            )
        }

        builder.addAction(
            R.drawable.ic_outline_close,
            getString(android.R.string.cancel),
            stopIntent
        )

        return builder.build()
    }

    private fun postCompletionNotification(title: String, body: String) {
        val openAppIntent = PendingIntent.getActivity(
            this,
            REQ_OPEN_APP,
            Intent(this, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
                putExtra(MainActivity.EXTRA_OPEN_DAEMON, true)
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val notification = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_tower)
            .setContentTitle(title)
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setAutoCancel(true)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setContentIntent(openAppIntent)
            .build()

        runCatching {
            NotificationManagerCompat.from(this).notify(RESULT_NOTIFICATION_ID, notification)
        }
    }

    private fun ensureNotificationChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val manager = getSystemService(NotificationManager::class.java) ?: return
        if (manager.getNotificationChannel(CHANNEL_ID) != null) return
        val channel = NotificationChannel(
            CHANNEL_ID,
            getString(R.string.adb_pairing_notif_channel_name),
            NotificationManager.IMPORTANCE_HIGH
        ).apply {
            description = getString(R.string.adb_pairing_notif_channel_desc)
        }
        manager.createNotificationChannel(channel)
    }
}
