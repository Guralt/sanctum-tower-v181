package com.sanctum.tower.terminal

import android.Manifest
import android.app.Notification
import android.app.PendingIntent
import android.app.Service
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Binder
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.util.Log
import androidx.core.app.NotificationChannelCompat
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.preference.PreferenceManager
import com.sanctum.tower.R
import com.sanctum.tower.autoclick.permissions.AutoClickPermissions
import com.sanctum.tower.services.VeritasQSTileService
import com.sanctum.tower.ui.terminal.TerminalActivity
import com.sanctum.tower.utils.HTarget
import com.termux.terminal.TerminalEmulator
import com.termux.terminal.TerminalSession
import com.termux.terminal.TerminalSessionClient
import com.termux.terminal.TerminalTransport
import java.io.File
import kotlin.math.min

class VeritasTerminalService : Service() {

    enum class SplashState {
        PENDING,
        RUNNING,
        FINISHED
    }

    data class SessionEntry(
        val id: Int,
        val label: String,
        val session: TerminalSession,
        var splashState: SplashState = SplashState.PENDING,
        val isSsh: Boolean = false,
        val profileId: String? = null,
        val isShizuku: Boolean = false
    )

    interface SessionUiListener {
        fun onActiveSessionChanged(entry: SessionEntry?)
        fun onSessionListChanged()
        fun onSessionTextChanged(session: TerminalSession)
        fun onAllSessionsEnded(lastExitCode: Int)
        fun onTerminalBell(session: TerminalSession)
        fun onTerminalColorsChanged(session: TerminalSession)
        fun onTerminalCursorStateChanged(enabled: Boolean)
        fun onSplashStarted(session: TerminalSession)
        fun onSplashEnded(session: TerminalSession)
        fun onSplashSkipped(session: TerminalSession)
        fun onCopyToClipboard(text: String)
        fun onPasteFromClipboard()
        fun onSessionsPurged()
    }

    inner class LocalBinder : Binder() {
        fun getService(): VeritasTerminalService = this@VeritasTerminalService
    }

    private val binder = LocalBinder()
    private val sessions = mutableListOf<SessionEntry>()
    private var activeSessionId: Int? = null
    private var nextSessionNumber: Int = 1

    private var uiListener: SessionUiListener? = null
    private var partialWakeLock: PowerManager.WakeLock? = null
    private var isForegroundStarted = false
    private lateinit var overlayController: VeritasSessionsOverlayController

    private val sessionClientProxy = object : TerminalSessionClient {
        override fun onTextChanged(changedSession: TerminalSession) {
            if (changedSession === activeEntry()?.session) {
                uiListener?.onSessionTextChanged(changedSession)
            }
        }

        override fun onTitleChanged(changedSession: TerminalSession) {
            val title = changedSession.title ?: return
            val entry = sessions.firstOrNull { it.session === changedSession }
            when (title) {
                SanctumTermuxConstants.SPLASH_OSC_START -> {
                    entry?.splashState = SplashState.RUNNING
                    if (changedSession === activeEntry()?.session) {
                        uiListener?.onSplashStarted(changedSession)
                    }
                }
                SanctumTermuxConstants.SPLASH_OSC_END -> {
                    entry?.splashState = SplashState.FINISHED
                    if (changedSession === activeEntry()?.session) {
                        uiListener?.onSplashEnded(changedSession)
                    }
                }
                SanctumTermuxConstants.SPLASH_OSC_SKIPPED -> {
                    entry?.splashState = SplashState.FINISHED
                    if (changedSession === activeEntry()?.session) {
                        uiListener?.onSplashSkipped(changedSession)
                    }
                }
            }
        }

        override fun onSessionFinished(finishedSession: TerminalSession) {
            val index = sessions.indexOfFirst { it.session === finishedSession }
            if (index < 0) {
                if (finishedSession === activeEntry()?.session) {
                    uiListener?.onSessionTextChanged(finishedSession)
                }
                return
            }

            val wasActive = sessions[index].id == activeSessionId
            sessions.removeAt(index)

            if (sessions.isNotEmpty()) {
                if (wasActive) {
                    val nextEntry = sessions[min(index, sessions.lastIndex)]
                    activeSessionId = nextEntry.id
                    uiListener?.onActiveSessionChanged(nextEntry)
                } else {
                    uiListener?.onSessionListChanged()
                }
                refreshPlatformState()
            } else {
                activeSessionId = null
                overlayController.dismiss()
                syncWakeLock(false)
                stopForegroundNotification()
                VeritasQSTileService.requestTileUpdate(this@VeritasTerminalService)
                val listener = uiListener
                if (listener != null) {
                    listener.onAllSessionsEnded(finishedSession.exitStatus)
                } else {
                    stopSelf()
                }
            }
        }

        override fun onCopyTextToClipboard(session: TerminalSession, text: String?) {
            if (text.isNullOrEmpty()) return
            val listener = uiListener
            if (listener != null) {
                listener.onCopyToClipboard(text)
            } else {
                val cm = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
                cm.setPrimaryClip(ClipData.newPlainText("Termux", text))
            }
        }

        override fun onPasteTextFromClipboard(session: TerminalSession?) {
            uiListener?.onPasteFromClipboard()
        }

        override fun onBell(session: TerminalSession) {
            if (session === activeEntry()?.session) {
                uiListener?.onTerminalBell(session)
            }
        }

        override fun onColorsChanged(session: TerminalSession) {
            if (session === activeEntry()?.session) {
                uiListener?.onTerminalColorsChanged(session)
            }
        }

        override fun onTerminalCursorStateChange(state: Boolean) {
            uiListener?.onTerminalCursorStateChanged(state)
        }

        override fun setTerminalShellPid(session: TerminalSession, pid: Int) {
            Log.d(TAG, "Started Termux proot session pid=$pid")
        }

        override fun getTerminalCursorStyle(): Int = activeCursorStyle

        override fun logError(tag: String?, message: String?) {
            Log.e(tag ?: TAG, message.orEmpty())
        }

        override fun logWarn(tag: String?, message: String?) {
            Log.w(tag ?: TAG, message.orEmpty())
        }

        override fun logInfo(tag: String?, message: String?) {
            Log.i(tag ?: TAG, message.orEmpty())
        }

        override fun logDebug(tag: String?, message: String?) {
            Log.d(tag ?: TAG, message.orEmpty())
        }

        override fun logVerbose(tag: String?, message: String?) {
            Log.v(tag ?: TAG, message.orEmpty())
        }

        override fun logStackTraceWithMessage(tag: String?, message: String?, e: Exception?) {
            Log.e(tag ?: TAG, message.orEmpty(), e)
        }

        override fun logStackTrace(tag: String?, e: Exception?) {
            Log.e(tag ?: TAG, "Exception", e)
        }
    }

    private var activeCursorStyle: Int = TerminalEmulator.DEFAULT_TERMINAL_CURSOR_STYLE

    override fun onCreate() {
        super.onCreate()
        activeInstance = this
        VeritasStorageMigration.migrateIfNeeded(this)
        activeCursorStyle = VeritasPropertiesLoader.load(this).cursorStyle
        com.sanctum.tower.terminal.shizuku.ShizukuRishBridge.ensureStartedAndInstalled(this)
        createTerminalNotificationChannel()
        overlayController = VeritasSessionsOverlayController(
            context = this,
            onSelectSession = { sessionId ->
                selectSession(sessionId)
                launchTerminalActivity(openSessions = false, newSession = false)
            },
            onCloseSession = { sessionId ->
                closeSession(sessionId)
            },
            onCreateNewSession = {
                launchTerminalActivity(openSessions = false, newSession = true)
            },
            onOpenSsh = {
                launchTerminalActivity(openSessions = false, newSession = false, openSsh = true)
            }
        )
    }

    override fun onBind(intent: Intent?): IBinder = binder

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_PURGE_ALL -> {
                purgeAllSessions()
                return START_NOT_STICKY
            }
            ACTION_SHOW_SESSIONS_OVERLAY -> {
                val live = liveSessions()
                if (live.isEmpty()) {
                    stopForegroundNotification()
                    stopSelf()
                    return START_NOT_STICKY
                }
                startForegroundSafe()
                val shown = overlayController.show(live, activeSessionId)
                if (!shown) {
                    launchTerminalActivity(openSessions = true, newSession = false)
                }
                return START_NOT_STICKY
            }
            ACTION_ENSURE_FOREGROUND -> {
                if (liveSessions().isNotEmpty()) {
                    startForegroundSafe()
                } else {
                    stopForegroundNotification()
                    stopSelf()
                }
                return START_NOT_STICKY
            }
            else -> return START_NOT_STICKY
        }
    }

    override fun onDestroy() {
        overlayController.dismiss()
        val toStop = sessions.toList()
        sessions.clear()
        activeSessionId = null
        toStop.forEach { entry ->
            runCatching { entry.session.finishIfRunning() }
        }
        syncWakeLock(false)
        stopForegroundNotification()
        if (activeInstance === this) {
            activeInstance = null
        }
        VeritasQSTileService.requestTileUpdate(this)
        super.onDestroy()
    }

    fun setUiListener(listener: SessionUiListener?) {
        uiListener = listener
    }

    fun getSessions(): List<SessionEntry> = sessions.toList()

    fun liveSessions(): List<SessionEntry> = sessions.filter { it.session.isRunning }

    fun hasLiveSessions(): Boolean = liveSessions().isNotEmpty()

    fun activeEntry(): SessionEntry? =
        sessions.firstOrNull { it.id == activeSessionId } ?: liveSessions().firstOrNull()

    fun createNewSession(): Result<SessionEntry> {
        val missingNative = SanctumShellEnvironment.verifyNativeBinaries(this)
        if (missingNative != null) {
            refreshPlatformState()
            return Result.failure(IllegalStateException(missingNative))
        }

        val preloadError = SanctumShellEnvironment.verifyBootstrapPreloadLibs(this)
        if (preloadError != null) {
            Log.w(TAG, "Bootstrap preload preflight failed: $preloadError")
            refreshPlatformState()
            return Result.failure(
                IllegalStateException(getString(R.string.termux_bootstrap_incomplete))
            )
        }

        return runCatching {
            VeritasStorageMigration.migrateIfNeeded(this)
            val props = VeritasPropertiesLoader.load(this)
            activeCursorStyle = props.cursorStyle
            SanctumBootstrapInstaller.ensureSessionStartupFiles(this)
            com.sanctum.tower.terminal.shizuku.ShizukuRishBridge.ensureStartedAndInstalled(this)
            SanctumShellEnvironment.ensureProotRuntimeLibs(this)
            SanctumBootstrapInstaller.ensureGuestAptCacheDirsIfNeeded(this)
            val prootBinary =
                SanctumTermuxConstants.nativeLibFile(this, SanctumTermuxConstants.LIB_PROOT)
                    .absolutePath
            val hostCwd = (props.defaultWorkingDirectory
                ?: SanctumTermuxConstants.hostHomeDir(this).apply { mkdirs() }).absolutePath
            val guestCmd = TermuxShellUtils.detectGuestShellCommand(this)
            val prootArgs = SanctumShellEnvironment.buildProotArgv(this, guestCmd)
            val envArray = SanctumShellEnvironment.buildProotSessionEnvArray(this)

            if (sessions.isEmpty()) {
                nextSessionNumber = 1
            }
            val sessionNumber = nextSessionNumber++
            val label = getString(R.string.termux_session_name, sessionNumber)

            val newSession = TerminalSession(
                prootBinary,
                hostCwd,
                prootArgs,
                envArray,
                TerminalEmulator.DEFAULT_TERMINAL_TRANSCRIPT_ROWS,
                sessionClientProxy
            )
            newSession.mSessionName = label

            val disableCmatrix = PreferenceManager.getDefaultSharedPreferences(this)
                .getBoolean(SanctumTermuxConstants.PREF_TERMINAL_DISABLE_CMATRIX, false)
            val hasCmatrix = !disableCmatrix &&
                File(SanctumTermuxConstants.hostBinDir(this), "cmatrix").exists()
            val initialSplashState = if (hasCmatrix) SplashState.PENDING else SplashState.FINISHED

            val entry = SessionEntry(
                id = sessionNumber,
                label = label,
                session = newSession,
                splashState = initialSplashState
            )
            sessions.add(entry)
            activeSessionId = entry.id

            promoteForegroundService()
            syncWakeLock(true)
            refreshPlatformState()
            uiListener?.onActiveSessionChanged(entry)
            entry
        }.onFailure {
            refreshPlatformState()
        }
    }

    fun createSshSession(
        label: String,
        transport: TerminalTransport,
        profileId: String? = null
    ): Result<SessionEntry> {
        return runCatching {
            if (sessions.isEmpty()) {
                nextSessionNumber = 1
            }
            val sessionNumber = nextSessionNumber++
            val safeLabel = label.trim().ifEmpty { "SSH $sessionNumber" }

            val newSession = TerminalSession(
                transport,
                TerminalEmulator.DEFAULT_TERMINAL_TRANSCRIPT_ROWS,
                sessionClientProxy
            )
            newSession.mSessionName = safeLabel

            val entry = SessionEntry(
                id = sessionNumber,
                label = safeLabel,
                session = newSession,
                splashState = SplashState.FINISHED,
                isSsh = true,
                profileId = profileId
            )
            sessions.add(entry)
            activeSessionId = entry.id

            promoteForegroundService()
            syncWakeLock(true)
            refreshPlatformState()
            uiListener?.onActiveSessionChanged(entry)
            entry
        }.onFailure {
            runCatching { transport.close() }
            refreshPlatformState()
        }
    }

    fun createShizukuSession(
        label: String,
        transport: TerminalTransport
    ): Result<SessionEntry> {
        com.sanctum.tower.terminal.shizuku.ShizukuRishBridge.ensureStartedAndInstalled(this)
        return runCatching {
            if (sessions.isEmpty()) {
                nextSessionNumber = 1
            }
            val sessionNumber = nextSessionNumber++
            val safeLabel = label.trim().ifEmpty { "Shizuku shell $sessionNumber" }

            val newSession = TerminalSession(
                transport,
                TerminalEmulator.DEFAULT_TERMINAL_TRANSCRIPT_ROWS,
                sessionClientProxy
            )
            newSession.mSessionName = safeLabel

            val entry = SessionEntry(
                id = sessionNumber,
                label = safeLabel,
                session = newSession,
                splashState = SplashState.FINISHED,
                isSsh = false,
                isShizuku = true
            )
            sessions.add(entry)
            activeSessionId = entry.id

            promoteForegroundService()
            syncWakeLock(true)
            refreshPlatformState()
            uiListener?.onActiveSessionChanged(entry)
            entry
        }.onFailure {
            runCatching { transport.close() }
            refreshPlatformState()
        }
    }

    fun selectSession(sessionId: Int): SessionEntry? {
        val entry = sessions.firstOrNull { it.id == sessionId } ?: return null
        activeSessionId = entry.id
        refreshPlatformState()
        uiListener?.onActiveSessionChanged(entry)
        return entry
    }

    fun closeSession(sessionId: Int) {
        if (sessions.size <= 1) return
        val index = sessions.indexOfFirst { it.id == sessionId }
        if (index < 0) return

        val entry = sessions.removeAt(index)
        val wasActive = entry.id == activeSessionId
        runCatching { entry.session.finishIfRunning() }

        if (wasActive && sessions.isNotEmpty()) {
            val nextEntry = sessions[min(index, sessions.lastIndex)]
            activeSessionId = nextEntry.id
            uiListener?.onActiveSessionChanged(nextEntry)
        } else {
            uiListener?.onSessionListChanged()
        }
        refreshPlatformState()
    }

    fun stopCurrentSessionForRestart() {
        val current = activeEntry() ?: return
        val index = sessions.indexOfFirst { it.id == current.id }
        if (index >= 0) {
            sessions.removeAt(index)
        }
        activeSessionId = null
        runCatching { current.session.finishIfRunning() }
        refreshPlatformState()
    }

    fun stopAllSessionsAndReset() {
        overlayController.dismiss()
        val toStop = sessions.toList()
        sessions.clear()
        activeSessionId = null
        toStop.forEach { entry ->
            runCatching { entry.session.finishIfRunning() }
        }
        syncWakeLock(false)
        stopForegroundNotification()
        VeritasQSTileService.requestTileUpdate(this)
        uiListener?.onSessionListChanged()
    }

    fun purgeAllSessions() {
        overlayController.dismiss()
        val toStop = sessions.toList()
        sessions.clear()
        activeSessionId = null
        toStop.forEach { entry ->
            runCatching { entry.session.finishIfRunning() }
        }
        syncWakeLock(false)
        stopForegroundNotification()
        VeritasQSTileService.requestTileUpdate(this)
        uiListener?.onSessionsPurged()
        stopSelf()
    }

    fun refreshNotificationAndTile() {
        refreshPlatformState()
    }

    private fun refreshPlatformState() {
        val live = liveSessions()
        syncWakeLock(live.isNotEmpty())
        if (live.isEmpty()) {
            overlayController.dismiss()
            stopForegroundNotification()
        } else {
            overlayController.updateIfShowing(live, activeSessionId)
            syncNotification()
        }
        VeritasQSTileService.requestTileUpdate(this)
    }

    private fun promoteForegroundService() {
        val intent = Intent(this, VeritasTerminalService::class.java)
            .setAction(ACTION_ENSURE_FOREGROUND)
        runCatching { ContextCompat.startForegroundService(this, intent) }
        startForegroundSafe()
    }

    private fun startForegroundSafe() {
        val notification = buildNotification() ?: return
        val fgsType = if (HTarget.U) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
        } else {
            0
        }
        runCatching {
            ServiceCompat.startForeground(this, NOTIFICATION_ID, notification, fgsType)
            isForegroundStarted = true
        }.onFailure { t ->
            Log.e(TAG, "Failed to enter foreground state", t)
        }
    }

    private fun stopForegroundNotification() {
        if (isForegroundStarted) {
            runCatching {
                ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
            }
            isForegroundStarted = false
        }
        runCatching { NotificationManagerCompat.from(this).cancel(NOTIFICATION_ID) }
    }

    private fun syncNotification() {
        val live = liveSessions()
        if (live.isEmpty()) {
            stopForegroundNotification()
            return
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            return
        }
        val notification = buildNotification() ?: return
        if (!isForegroundStarted) {
            startForegroundSafe()
        } else {
            runCatching { NotificationManagerCompat.from(this).notify(NOTIFICATION_ID, notification) }
        }
    }

    private fun buildNotification(): Notification? {
        val live = liveSessions()
        if (live.isEmpty()) return null
        val current = activeEntry()?.takeIf { it.session.isRunning } ?: live.first()
        val contentText = resources.getQuantityString(
            R.plurals.termux_notif_session_status,
            live.size,
            current.label,
            live.size
        )

        val openIntent = Intent(this, TerminalActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val openPendingIntent = PendingIntent.getActivity(
            this,
            REQ_OPEN_TERMINAL,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val overlayGranted = AutoClickPermissions.checkOverlayAttachable(this).attachable
        val sessionsPendingIntent = if (overlayGranted) {
            PendingIntent.getService(
                this,
                REQ_SHOW_SESSIONS_OVERLAY,
                Intent(this, VeritasTerminalService::class.java)
                    .setAction(ACTION_SHOW_SESSIONS_OVERLAY),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
        } else {
            PendingIntent.getActivity(
                this,
                REQ_OPEN_SESSIONS,
                Intent(this, TerminalActivity::class.java).apply {
                    flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
                    putExtra(TerminalActivity.EXTRA_OPEN_SESSIONS, true)
                },
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
        }

        val purgePendingIntent = PendingIntent.getService(
            this,
            REQ_PURGE_ALL,
            Intent(this, VeritasTerminalService::class.java).setAction(ACTION_PURGE_ALL),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        return NotificationCompat.Builder(this, NOTIFICATION_CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_baseline_terminal)
            .setContentTitle(getString(R.string.termux_terminal_title))
            .setContentText(contentText)
            .setContentIntent(openPendingIntent)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .addAction(0, getString(R.string.termux_notif_action_sessions), sessionsPendingIntent)
            .addAction(0, getString(R.string.termux_notif_action_purge), purgePendingIntent)
            .build()
    }

    private fun launchTerminalActivity(
        openSessions: Boolean,
        newSession: Boolean,
        openSsh: Boolean = false
    ) {
        val intent = Intent(this, TerminalActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or
                Intent.FLAG_ACTIVITY_SINGLE_TOP or
                Intent.FLAG_ACTIVITY_CLEAR_TOP
            if (openSessions) putExtra(TerminalActivity.EXTRA_OPEN_SESSIONS, true)
            if (newSession) putExtra(TerminalActivity.EXTRA_NEW_SESSION, true)
            if (openSsh) putExtra(TerminalActivity.EXTRA_OPEN_SSH, true)
        }
        runCatching { startActivity(intent) }
            .onFailure { t -> Log.e(TAG, "Failed to launch TerminalActivity", t) }
    }

    private fun createTerminalNotificationChannel() {
        val channel = NotificationChannelCompat.Builder(
            NOTIFICATION_CHANNEL_ID,
            NotificationManagerCompat.IMPORTANCE_LOW
        )
            .setName(getString(R.string.termux_notif_channel_name))
            .setDescription(getString(R.string.termux_notif_channel_desc))
            .setShowBadge(false)
            .build()
        NotificationManagerCompat.from(this).createNotificationChannel(channel)
    }

    private fun ensureWakeLock(): PowerManager.WakeLock? {
        if (partialWakeLock == null) {
            val pm = getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return null
            partialWakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, WAKE_LOCK_TAG).apply {
                setReferenceCounted(false)
            }
        }
        return partialWakeLock
    }

    private fun syncWakeLock(shouldHold: Boolean) {
        if (shouldHold) {
            ensureWakeLock()?.let { wl ->
                if (!wl.isHeld) {
                    runCatching { wl.acquire() }
                }
            }
        } else {
            partialWakeLock?.let { wl ->
                if (wl.isHeld) {
                    runCatching { wl.release() }
                }
            }
        }
    }

    companion object {
        private const val TAG = "VeritasTerminalService"
        private const val NOTIFICATION_CHANNEL_ID = "veritas_terminal_sessions"
        private const val NOTIFICATION_ID = 6501
        private const val WAKE_LOCK_TAG = "SanctumTower:VeritasTerminal"

        private const val REQ_OPEN_TERMINAL = 100
        private const val REQ_OPEN_SESSIONS = 101
        private const val REQ_SHOW_SESSIONS_OVERLAY = 103
        private const val REQ_PURGE_ALL = 104

        const val ACTION_ENSURE_FOREGROUND = "com.sanctum.tower.action.VERITAS_ENSURE_FOREGROUND"
        const val ACTION_SHOW_SESSIONS_OVERLAY = "com.sanctum.tower.action.VERITAS_SHOW_SESSIONS_OVERLAY"
        const val ACTION_PURGE_ALL = "com.sanctum.tower.action.VERITAS_PURGE_ALL"

        @Volatile
        private var activeInstance: VeritasTerminalService? = null

        fun getInstance(): VeritasTerminalService? = activeInstance

        fun hasLiveSessions(): Boolean = activeInstance?.hasLiveSessions() == true

        fun liveSessionCount(): Int = activeInstance?.liveSessions()?.size ?: 0

        fun activeSessionSummary(): Pair<String, Int>? {
            val service = activeInstance ?: return null
            val live = service.liveSessions()
            if (live.isEmpty()) return null
            val current = service.activeEntry()?.takeIf { it.session.isRunning } ?: live.first()
            return current.label to live.size
        }
    }
}
