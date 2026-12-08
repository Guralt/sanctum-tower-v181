package com.sanctum.tower.ui.terminal

import android.content.ClipData
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Typeface
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.IBinder
import android.provider.Settings
import android.text.format.Formatter
import android.util.Log
import android.util.TypedValue
import android.view.HapticFeedbackConstants
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.view.inputmethod.InputMethodManager
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.edit
import androidx.core.content.res.ResourcesCompat
import androidx.core.util.TypedValueCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsAnimationCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.isVisible
import androidx.core.view.updatePadding
import androidx.core.widget.ImageViewCompat
import androidx.lifecycle.lifecycleScope
import androidx.preference.PreferenceManager
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.sanctum.tower.R
import com.sanctum.tower.autoclick.permissions.AutoClickPermissions
import com.sanctum.tower.app.HailData
import com.sanctum.tower.databinding.ActivityTerminalBinding
import com.sanctum.tower.databinding.BottomSheetTerminalSessionsBinding
import com.sanctum.tower.databinding.ItemTerminalSessionRowBinding
import com.sanctum.tower.terminal.SanctumBootstrapInstaller
import com.sanctum.tower.terminal.SanctumBootstrapInstaller.InstallProgress
import com.sanctum.tower.terminal.SanctumTermuxConstants
import com.sanctum.tower.terminal.VeritasTerminalService
import com.sanctum.tower.terminal.ssh.SshHandoffPayload
import com.sanctum.tower.terminal.ssh.SshSessionHandoff
import com.sanctum.tower.utils.HShizuku
import com.sanctum.tower.vpn.service.SanctumVpnService
import com.termux.terminal.TerminalSession
import com.termux.view.TerminalViewClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

class TerminalActivity : AppCompatActivity() {

    private lateinit var binding: ActivityTerminalBinding
    private var terminalService: VeritasTerminalService? = null
    private var serviceBound = false

    private var installJob: Job? = null
    private var secondStagePollJob: Job? = null

    private var fontSizePx: Int = 28
    private var minFontSizePx: Int = 16
    private var maxFontSizePx: Int = 64

    private var virtualCtrlActive = false
    private var virtualAltActive = false
    private var pendingKeyboardRetry: Runnable? = null
    private var pendingSplashPreEndRunnable: Runnable? = null
    private var pendingSplashWatchdogRunnable: Runnable? = null
    private var currentAttachedEntryId: Int? = null
    private var tempDisableLiftForSplash = false
    private var splashAutoRevealTriggered = false
    private var pendingOpenSessions = false
    private var pendingNewSession = false
    private var pendingOpenSsh = false
    private var pendingStorageSetupReturn = false
    private var lastAttachedWasSsh = false
    private var lastAttachedWasShizuku = false
    @Volatile
    private var lastShizukuDisconnectReason: String? = null
    private var pendingSshPayload: SshHandoffPayload? = null
    private var veritasProperties = com.sanctum.tower.terminal.VeritasProperties()

    private var sessionsSheetDialog: BottomSheetDialog? = null
    private var sessionsSheetBinding: BottomSheetTerminalSessionsBinding? = null

    private val sshConnectionsLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode != RESULT_OK) return@registerForActivityResult
        val token = result.data?.getStringExtra(SshConnectionsActivity.EXTRA_HANDOFF_TOKEN)
        val payload = SshSessionHandoff.take(token) ?: return@registerForActivityResult
        val service = terminalService
        if (service != null) {
            attachSshPayload(service, payload)
        } else {
            pendingSshPayload?.let { runCatching { it.transport.close() } }
            pendingSshPayload = payload
        }
    }

    private val serviceUiListener = object : VeritasTerminalService.SessionUiListener {
        override fun onActiveSessionChanged(entry: VeritasTerminalService.SessionEntry?) {
            if (isFinishing || isDestroyed) return
            if (entry != null) {
                attachEntryToTerminalView(entry, focusKeyboard = false)
            } else {
                syncSessionControls()
            }
        }

        override fun onSessionListChanged() {
            if (isFinishing || isDestroyed) return
            refreshSessionsSheetIfShowing()
            syncSessionControls()
        }

        override fun onSessionTextChanged(session: TerminalSession) {
            if (isFinishing || isDestroyed) return
            if (session === currentSession()) {
                binding.terminalView.onScreenUpdated()
            }
        }

        override fun onAllSessionsEnded(lastExitCode: Int) {
            if (isFinishing || isDestroyed) return
            cancelSplashTimers()
            val wasTempDisabled = tempDisableLiftForSplash
            tempDisableLiftForSplash = false
            splashAutoRevealTriggered = false
            if (wasTempDisabled) {
                applyEffectiveKeyboardLiftMode(autoShowSoftInput = false)
            }
            sessionsSheetDialog?.dismiss()
            secondStagePollJob?.cancel()
            secondStagePollJob = null
            binding.secondStageBanner.isVisible = false
            binding.sessionEndedBar.isVisible = true
            val shizukuReason = if (lastAttachedWasShizuku) {
                lastShizukuDisconnectReason ?: if (!HShizuku.isReady) {
                    HShizuku.getUnavailableReason(this@TerminalActivity)
                } else {
                    null
                }
            } else {
                null
            }
            binding.tvSessionEnded.text = if (!shizukuReason.isNullOrBlank()) {
                getString(R.string.termux_shizuku_session_ended, shizukuReason)
            } else {
                getString(R.string.termux_session_ended, lastExitCode)
            }
            binding.btnRestartShell.setText(
                when {
                    lastAttachedWasSsh -> R.string.termux_action_ssh
                    lastAttachedWasShizuku -> R.string.termux_action_shizuku_shell
                    else -> R.string.termux_action_restart_shell
                }
            )
            binding.terminalView.onScreenUpdated()
            syncSessionControls()
        }

        override fun onTerminalBell(session: TerminalSession) {
            if (isFinishing || isDestroyed) return
            if (session === currentSession() &&
                veritasProperties.bellBehavior != com.sanctum.tower.terminal.VeritasProperties.BellBehavior.IGNORE
            ) {
                binding.terminalView.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
            }
        }

        override fun onTerminalColorsChanged(session: TerminalSession) {
            if (isFinishing || isDestroyed) return
            if (session === currentSession()) {
                binding.terminalView.onScreenUpdated()
            }
        }

        override fun onTerminalCursorStateChanged(enabled: Boolean) {
            if (isFinishing || isDestroyed) return
            binding.terminalView.setTerminalCursorBlinkerState(enabled, false)
        }

        override fun onSplashStarted(session: TerminalSession) {
            if (isFinishing || isDestroyed || session !== currentSession()) return
            if (isShowKeyboardAtStartEnabled() || isDisableCmatrixEnabled()) return
            scheduleSplashTimers(session)
        }

        override fun onSplashEnded(session: TerminalSession) {
            if (isFinishing || isDestroyed || session !== currentSession()) return
            handleSplashFinished()
        }

        override fun onSplashSkipped(session: TerminalSession) {
            if (isFinishing || isDestroyed || session !== currentSession()) return
            handleSplashFinished()
        }

        override fun onCopyToClipboard(text: String) {
            val cm = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
            cm.setPrimaryClip(ClipData.newPlainText("Termux", text))
        }

        override fun onPasteFromClipboard() {
            pasteFromClipboard()
        }

        override fun onSessionsPurged() {
            cancelSplashTimers()
            tempDisableLiftForSplash = false
            splashAutoRevealTriggered = false
            sessionsSheetDialog?.dismiss()
            if (!isFinishing && !isDestroyed) {
                finish()
            }
        }
    }

    private val serviceConnection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, serviceBinder: IBinder?) {
            val service = (serviceBinder as? VeritasTerminalService.LocalBinder)?.getService() ?: return
            terminalService = service
            service.setUiListener(serviceUiListener)
            if (!isFinishing && !isDestroyed) {
                syncFromServiceOnAttach(service)
            }
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            terminalService = null
        }
    }

    private val terminalViewClient = object : TerminalViewClient {
        override fun onScale(scale: Float): Float {
            if (scale < 0.9f || scale > 1.1f) {
                val delta = if (scale > 1f) 2 else -2
                fontSizePx = (fontSizePx + delta).coerceIn(minFontSizePx, maxFontSizePx)
                binding.terminalView.setTextSize(fontSizePx)
                val persistedSp = TypedValueCompat.pxToSp(
                    fontSizePx.toFloat(),
                    resources.displayMetrics
                ).coerceIn(
                    SanctumTermuxConstants.MIN_TERMINAL_FONT_SIZE_SP,
                    SanctumTermuxConstants.MAX_TERMINAL_FONT_SIZE_SP
                )
                PreferenceManager.getDefaultSharedPreferences(this@TerminalActivity).edit {
                    putFloat(SanctumTermuxConstants.PREF_TERMINAL_FONT_SIZE_SP, persistedSp)
                }
                return 1.0f
            }
            return scale
        }

        override fun onSingleTapUp(e: MotionEvent) {
            val emulator = currentSession()?.emulator
            if (emulator != null && !emulator.isMouseTrackingActive &&
                !e.isFromSource(InputDevice.SOURCE_MOUSE)
            ) {
                val activeEntry = terminalService?.activeEntry()
                val splashActiveOrPending = activeEntry != null &&
                    !isShowKeyboardAtStartEnabled() &&
                    !isDisableCmatrixEnabled() &&
                    (activeEntry.splashState == VeritasTerminalService.SplashState.RUNNING ||
                        (activeEntry.splashState == VeritasTerminalService.SplashState.PENDING &&
                            isSplashExpectedForNewSession()))
                if (splashActiveOrPending) {
                    pendingSplashPreEndRunnable?.let { binding.terminalView.removeCallbacks(it) }
                    pendingSplashPreEndRunnable = null
                    splashAutoRevealTriggered = true
                    tempDisableLiftForSplash = true
                    applyEffectiveKeyboardLiftMode(autoShowSoftInput = true)
                }
                showSoftKeyboard()
            }
        }

        override fun shouldBackButtonBeMappedToEscape(): Boolean = veritasProperties.backKeyEscape

        override fun shouldEnforceCharBasedInput(): Boolean = veritasProperties.enforceCharBasedInput

        override fun shouldUseCtrlSpaceWorkaround(): Boolean = veritasProperties.ctrlSpaceWorkaround

        override fun isTerminalViewSelected(): Boolean = true

        override fun copyModeChanged(copyMode: Boolean) = Unit

        override fun onKeyDown(keyCode: Int, e: KeyEvent, currentSession: TerminalSession): Boolean {
            if (keyCode == KeyEvent.KEYCODE_ENTER && !currentSession.isRunning) {
                when {
                    lastAttachedWasSsh -> openSshConnections()
                    lastAttachedWasShizuku -> startShizukuShellSession()
                    else -> {
                        terminalService?.stopCurrentSessionForRestart()
                        startTerminalSession()
                    }
                }
                return true
            }
            return false
        }

        override fun onKeyUp(keyCode: Int, e: KeyEvent): Boolean = false

        override fun onLongPress(event: MotionEvent): Boolean = false

        override fun readControlKey(): Boolean {
            val active = virtualCtrlActive
            if (active) {
                binding.terminalView.post {
                    if (virtualCtrlActive) {
                        virtualCtrlActive = false
                        updateModifierButtons()
                    }
                }
            }
            return active
        }

        override fun readAltKey(): Boolean {
            val active = virtualAltActive
            if (active) {
                binding.terminalView.post {
                    if (virtualAltActive) {
                        virtualAltActive = false
                        updateModifierButtons()
                    }
                }
            }
            return active
        }

        override fun readShiftKey(): Boolean = false

        override fun readFnKey(): Boolean = false

        override fun onCodePoint(
            codePoint: Int,
            ctrlDown: Boolean,
            session: TerminalSession
        ): Boolean = false

        override fun onEmulatorSet() {
            val rate = veritasProperties.cursorBlinkRateMs
            binding.terminalView.setTerminalCursorBlinkerRate(rate)
            binding.terminalView.setTerminalCursorBlinkerState(rate > 0, true)
        }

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

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N) {
            Toast.makeText(this, R.string.termux_requires_android_n, Toast.LENGTH_SHORT).show()
            finish()
            return
        }

        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowCompat.getInsetsController(window, window.decorView).apply {
            isAppearanceLightStatusBars = false
            isAppearanceLightNavigationBars = false
        }

        binding = ActivityTerminalBinding.inflate(layoutInflater)
        setContentView(binding.root)

        pendingOpenSessions = intent?.getBooleanExtra(EXTRA_OPEN_SESSIONS, false) == true
        pendingNewSession = intent?.getBooleanExtra(EXTRA_NEW_SESSION, false) == true
        pendingOpenSsh = intent?.getBooleanExtra(EXTRA_OPEN_SSH, false) == true
        intent?.removeExtra(EXTRA_OPEN_SESSIONS)
        intent?.removeExtra(EXTRA_NEW_SESSION)
        intent?.removeExtra(EXTRA_OPEN_SSH)

        com.sanctum.tower.terminal.VeritasStorageMigration.migrateIfNeeded(applicationContext)
        veritasProperties = com.sanctum.tower.terminal.VeritasPropertiesLoader.load(applicationContext)

        initFontSizes()
        setupBackNavigation()
        setupWindowInsets()
        applyEffectiveKeyboardLiftMode(
            autoShowSoftInput = isShowKeyboardAtStartEnabled() || !isSplashExpectedForNewSession()
        )
        setupToolbar()
        setupTerminalView()
        setupExtraKeys()
        setupInstallerButtons()
        syncSessionControls()
        com.sanctum.tower.terminal.shizuku.ShizukuRishBridge.ensureStartedAndInstalled(applicationContext)

        bindToTerminalService()
    }

    private fun initFontSizes() {
        val dm = resources.displayMetrics
        val savedSp = PreferenceManager.getDefaultSharedPreferences(this)
            .getFloat(
                SanctumTermuxConstants.PREF_TERMINAL_FONT_SIZE_SP,
                SanctumTermuxConstants.DEFAULT_TERMINAL_FONT_SIZE_SP
            )
            .coerceIn(
                SanctumTermuxConstants.MIN_TERMINAL_FONT_SIZE_SP,
                SanctumTermuxConstants.MAX_TERMINAL_FONT_SIZE_SP
            )
        fontSizePx = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, savedSp, dm).roundToInt()
        minFontSizePx = TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_SP,
            SanctumTermuxConstants.MIN_TERMINAL_FONT_SIZE_SP,
            dm
        ).roundToInt()
        maxFontSizePx = TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_SP,
            SanctumTermuxConstants.MAX_TERMINAL_FONT_SIZE_SP,
            dm
        ).roundToInt()
    }

    private fun setupBackNavigation() {
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                leaveActivityKeepingSessionsAlive()
            }
        })
    }

    private fun leaveActivityKeepingSessionsAlive() {
        if (binding.installerContainer.isVisible && installJob?.isActive == true) {
            installJob?.cancel()
        }
        finish()
    }

    private fun bindToTerminalService() {
        val intent = Intent(this, VeritasTerminalService::class.java)
        serviceBound = bindService(intent, serviceConnection, Context.BIND_AUTO_CREATE)
    }

    private fun syncFromServiceOnAttach(service: VeritasTerminalService) {
        pendingSshPayload?.let { payload ->
            pendingSshPayload = null
            attachSshPayload(service, payload)
            return
        }

        if (pendingOpenSsh) {
            pendingOpenSsh = false
            val active = service.activeEntry()
            if (active != null && active.session.isRunning) {
                attachEntryToTerminalView(active, focusKeyboard = false)
            }
            openSshConnections()
            return
        }

        if (!SanctumBootstrapInstaller.isBootstrapInstalled(this)) {
            runBootstrapInstaller()
            return
        }

        if (pendingNewSession) {
            pendingNewSession = false
            startTerminalSession()
            return
        }

        val active = service.activeEntry()
        if (active != null && active.session.isRunning) {
            attachEntryToTerminalView(active, focusKeyboard = !pendingOpenSessions)
            watchSecondStageLock()
            if (pendingOpenSessions) {
                pendingOpenSessions = false
                binding.terminalView.post { showSessionsBottomSheet() }
            }
        } else {
            startTerminalSession()
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        val openSessions = intent.getBooleanExtra(EXTRA_OPEN_SESSIONS, false)
        val newSession = intent.getBooleanExtra(EXTRA_NEW_SESSION, false)
        val openSsh = intent.getBooleanExtra(EXTRA_OPEN_SSH, false)
        intent.removeExtra(EXTRA_OPEN_SESSIONS)
        intent.removeExtra(EXTRA_NEW_SESSION)
        intent.removeExtra(EXTRA_OPEN_SSH)

        val service = terminalService
        if (service == null) {
            if (openSessions) pendingOpenSessions = true
            if (newSession) pendingNewSession = true
            if (openSsh) pendingOpenSsh = true
            return
        }

        if (openSsh) {
            openSshConnections()
            return
        }

        if (!SanctumBootstrapInstaller.isBootstrapInstalled(this) || binding.installerContainer.isVisible) {
            if (openSessions) pendingOpenSessions = true
            if (newSession) pendingNewSession = true
            return
        }

        if (newSession) {
            startTerminalSession()
            return
        }

        val active = service.activeEntry()
        if (active != null && active.session.isRunning) {
            attachEntryToTerminalView(active, focusKeyboard = !openSessions)
            if (openSessions) {
                showSessionsBottomSheet()
            }
        } else {
            if (openSessions) pendingOpenSessions = true
            startTerminalSession()
        }
    }

    private fun setupWindowInsets() {
        ViewCompat.setOnApplyWindowInsetsListener(binding.terminalRoot) { view, insets ->
            val systemBars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            val ime = insets.getInsets(WindowInsetsCompat.Type.ime())
            val disableLift = isEffectiveDisableKeyboardLift()
            val bottom = if (disableLift) systemBars.bottom else max(systemBars.bottom, ime.bottom)
            val imeLiftPx = if (disableLift) {
                (ime.bottom - systemBars.bottom).coerceAtLeast(0).toFloat()
            } else {
                0f
            }
            binding.appBar.updatePadding(top = systemBars.top)
            view.updatePadding(
                left = systemBars.left,
                right = systemBars.right,
                bottom = bottom
            )
            binding.extraKeysScroll.translationY = -imeLiftPx
            binding.sessionEndedBar.translationY = -imeLiftPx
            insets
        }
        ViewCompat.setWindowInsetsAnimationCallback(
            binding.terminalRoot,
            object : WindowInsetsAnimationCompat.Callback(DISPATCH_MODE_CONTINUE_ON_SUBTREE) {
                override fun onProgress(
                    insets: WindowInsetsCompat,
                    runningAnimations: MutableList<WindowInsetsAnimationCompat>
                ): WindowInsetsCompat {
                    if (isEffectiveDisableKeyboardLift()) {
                        val systemBars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
                        val ime = insets.getInsets(WindowInsetsCompat.Type.ime())
                        val imeLiftPx = (ime.bottom - systemBars.bottom).coerceAtLeast(0).toFloat()
                        binding.extraKeysScroll.translationY = -imeLiftPx
                        binding.sessionEndedBar.translationY = -imeLiftPx
                    } else {
                        binding.extraKeysScroll.translationY = 0f
                        binding.sessionEndedBar.translationY = 0f
                    }
                    return insets
                }
            }
        )
    }

    private fun setupToolbar() {
        binding.toolbar.setNavigationOnClickListener { leaveActivityKeepingSessionsAlive() }
        binding.toolbar.inflateMenu(R.menu.menu_terminal)
        binding.toolbar.menu.findItem(R.id.action_halo_background)?.isChecked = isHaloBackgroundEnabled()
        binding.toolbar.menu.findItem(R.id.action_disable_keyboard_lift)?.isChecked =
            isUserDisableKeyboardLiftEnabled()
        binding.toolbar.menu.findItem(R.id.action_show_keyboard_at_start)?.isChecked =
            isShowKeyboardAtStartEnabled()
        binding.toolbar.menu.findItem(R.id.action_disable_cmatrix)?.isChecked =
            isDisableCmatrixEnabled()
        applyTitleFont()
        binding.toolbar.setOnMenuItemClickListener { item ->
            when (item.itemId) {
                R.id.action_sessions -> {
                    if (hasLiveSessions() && !binding.installerContainer.isVisible) {
                        showSessionsBottomSheet()
                    }
                    true
                }
                R.id.action_ssh -> {
                    openSshConnections()
                    true
                }
                R.id.action_shizuku_shell -> {
                    startShizukuShellSession()
                    true
                }
                R.id.action_sftp_files -> {
                    openSftpBrowserForActiveSession()
                    true
                }
                R.id.action_restart_shell -> {
                    if (SanctumBootstrapInstaller.isBootstrapInstalled(this)) {
                        terminalService?.stopCurrentSessionForRestart()
                        startTerminalSession()
                    }
                    true
                }
                R.id.action_disable_keyboard_lift -> {
                    val enabled = !item.isChecked
                    item.isChecked = enabled
                    PreferenceManager.getDefaultSharedPreferences(this).edit {
                        putBoolean(SanctumTermuxConstants.PREF_TERMINAL_DISABLE_KEYBOARD_LIFT, enabled)
                    }
                    applyEffectiveKeyboardLiftMode()
                    true
                }
                R.id.action_show_keyboard_at_start -> {
                    val enabled = !item.isChecked
                    item.isChecked = enabled
                    PreferenceManager.getDefaultSharedPreferences(this).edit {
                        putBoolean(SanctumTermuxConstants.PREF_TERMINAL_SHOW_KEYBOARD_AT_START, enabled)
                    }
                    true
                }
                R.id.action_disable_cmatrix -> {
                    val enabled = !item.isChecked
                    item.isChecked = enabled
                    PreferenceManager.getDefaultSharedPreferences(this).edit {
                        putBoolean(SanctumTermuxConstants.PREF_TERMINAL_DISABLE_CMATRIX, enabled)
                    }
                    true
                }
                R.id.action_halo_background -> {
                    val enabled = !item.isChecked
                    item.isChecked = enabled
                    PreferenceManager.getDefaultSharedPreferences(this).edit {
                        putBoolean(SanctumTermuxConstants.PREF_TERMINAL_HALO_BACKGROUND, enabled)
                    }
                    applyHaloBackgroundState(enabled)
                    true
                }
                R.id.action_setup_storage -> {
                    handleSetupStorage()
                    true
                }
                R.id.action_reinstall_env -> {
                    confirmReinstallEnvironment()
                    true
                }
                R.id.action_about_terminal -> {
                    showAboutDialog()
                    true
                }
                else -> false
            }
        }
    }

    private fun applyTitleFont() {
        val titleTypeface = runCatching {
            ResourcesCompat.getFont(this, R.font.pixelify_sans)
        }.getOrNull() ?: return
        val expectedTitle = binding.toolbar.title
        for (i in 0 until binding.toolbar.childCount) {
            val child = binding.toolbar.getChildAt(i)
            if (child is TextView && child.text == expectedTitle) {
                child.typeface = titleTypeface
                break
            }
        }
    }

    private fun isHaloBackgroundEnabled(): Boolean {
        return PreferenceManager.getDefaultSharedPreferences(this)
            .getBoolean(SanctumTermuxConstants.PREF_TERMINAL_HALO_BACKGROUND, true)
    }

    private fun isUserDisableKeyboardLiftEnabled(): Boolean {
        return PreferenceManager.getDefaultSharedPreferences(this)
            .getBoolean(SanctumTermuxConstants.PREF_TERMINAL_DISABLE_KEYBOARD_LIFT, false)
    }

    private fun isShowKeyboardAtStartEnabled(): Boolean {
        return PreferenceManager.getDefaultSharedPreferences(this)
            .getBoolean(SanctumTermuxConstants.PREF_TERMINAL_SHOW_KEYBOARD_AT_START, false)
    }

    private fun isDisableCmatrixEnabled(): Boolean {
        return veritasProperties.disableCmatrixSplash ?: PreferenceManager.getDefaultSharedPreferences(this)
            .getBoolean(SanctumTermuxConstants.PREF_TERMINAL_DISABLE_CMATRIX, false)
    }

    private fun isSplashExpectedForNewSession(): Boolean {
        if (isDisableCmatrixEnabled()) return false
        return SanctumTermuxConstants.hostBinDir(this).let { binDir ->
            File(binDir, "cmatrix").exists()
        }
    }

    private fun isEffectiveDisableKeyboardLift(): Boolean {
        return tempDisableLiftForSplash || isUserDisableKeyboardLiftEnabled()
    }

    private fun shouldAutoShowKeyboardForEntry(entry: VeritasTerminalService.SessionEntry?): Boolean {
        if (isShowKeyboardAtStartEnabled()) return true
        if (entry == null) return !isSplashExpectedForNewSession()
        if (entry.splashState == VeritasTerminalService.SplashState.FINISHED) return true
        return splashAutoRevealTriggered
    }

    private fun applyEffectiveKeyboardLiftMode(
        autoShowSoftInput: Boolean = shouldAutoShowKeyboardForEntry(terminalService?.activeEntry()) &&
            !pendingOpenSessions
    ) {
        val disableLift = isEffectiveDisableKeyboardLift()
        @Suppress("DEPRECATION")
        val adjustMode = if (disableLift) {
            WindowManager.LayoutParams.SOFT_INPUT_ADJUST_NOTHING
        } else {
            WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
        }
        val stateMode = if (autoShowSoftInput) {
            WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE
        } else {
            WindowManager.LayoutParams.SOFT_INPUT_STATE_HIDDEN
        }
        window.setSoftInputMode(adjustMode or stateMode)
        if (!disableLift) {
            binding.extraKeysScroll.translationY = 0f
            binding.sessionEndedBar.translationY = 0f
        }
        ViewCompat.requestApplyInsets(binding.terminalRoot)
    }

    private fun scheduleSplashTimers(session: TerminalSession) {
        cancelSplashTimers()
        val preEnd = Runnable {
            pendingSplashPreEndRunnable = null
            if (isFinishing || isDestroyed || currentSession() !== session) return@Runnable
            val active = terminalService?.activeEntry() ?: return@Runnable
            if (active.splashState != VeritasTerminalService.SplashState.RUNNING) return@Runnable
            splashAutoRevealTriggered = true
            tempDisableLiftForSplash = true
            applyEffectiveKeyboardLiftMode(autoShowSoftInput = true)
            showSoftKeyboard()
        }
        val watchdog = Runnable {
            pendingSplashWatchdogRunnable = null
            if (isFinishing || isDestroyed || currentSession() !== session) return@Runnable
            terminalService?.activeEntry()?.let { entry ->
                if (entry.session === session) {
                    entry.splashState = VeritasTerminalService.SplashState.FINISHED
                }
            }
            handleSplashFinished()
        }
        pendingSplashPreEndRunnable = preEnd
        pendingSplashWatchdogRunnable = watchdog
        binding.terminalView.postDelayed(preEnd, SPLASH_KEYBOARD_REVEAL_DELAY_MS)
        binding.terminalView.postDelayed(watchdog, SPLASH_END_WATCHDOG_MS)
    }

    private fun handleSplashFinished() {
        cancelSplashTimers()
        val alreadyRevealed = splashAutoRevealTriggered
        tempDisableLiftForSplash = false
        splashAutoRevealTriggered = false
        applyEffectiveKeyboardLiftMode(autoShowSoftInput = !pendingOpenSessions)
        if (!alreadyRevealed && !isShowKeyboardAtStartEnabled() && !pendingOpenSessions) {
            showSoftKeyboard()
        }
    }

    private fun cancelSplashTimers() {
        pendingSplashPreEndRunnable?.let { binding.terminalView.removeCallbacks(it) }
        pendingSplashPreEndRunnable = null
        pendingSplashWatchdogRunnable?.let { binding.terminalView.removeCallbacks(it) }
        pendingSplashWatchdogRunnable = null
    }

    private fun updateHaloBackdropSize() {
        val dm = resources.displayMetrics
        val haloSizePx = (min(dm.widthPixels, dm.heightPixels) * HALO_BACKDROP_SCALE).roundToInt()
        val lp = binding.terminalHaloBackdrop.layoutParams
        if (lp != null && (lp.width != haloSizePx || lp.height != haloSizePx)) {
            lp.width = haloSizePx
            lp.height = haloSizePx
            binding.terminalHaloBackdrop.layoutParams = lp
        }
    }

    private fun applyHaloBackgroundState(enabled: Boolean) {
        binding.terminalHaloBackdrop.isVisible = enabled
        binding.terminalView.setBackgroundColor(
            if (enabled) TERMINAL_TRANSLUCENT_NAVY_BG else TERMINAL_OPAQUE_BLACK_BG
        )
        binding.terminalView.invalidate()
    }

    private lateinit var terminalTypeface: Typeface

    private fun setupTerminalView() {
        updateHaloBackdropSize()
        applyHaloBackgroundState(isHaloBackgroundEnabled())
        terminalTypeface = runCatching {
            ResourcesCompat.getFont(this, R.font.vt323_regular)
        }.getOrNull() ?: Typeface.MONOSPACE
        binding.terminalView.setTextSize(fontSizePx)
        binding.terminalView.setTypeface(terminalTypeface)
        binding.terminalView.setTerminalViewClient(terminalViewClient)
        binding.terminalView.keepScreenOn = false
    }

    private fun setupExtraKeys() {
        for (i in 0 until binding.extraKeysRow.childCount) {
            (binding.extraKeysRow.getChildAt(i) as? TextView)?.typeface = terminalTypeface
        }
        binding.btnRestartShell.setOnClickListener {
            when {
                lastAttachedWasSsh && currentSession()?.isRunning != true -> openSshConnections()
                lastAttachedWasShizuku && currentSession()?.isRunning != true -> startShizukuShellSession()
                SanctumBootstrapInstaller.isBootstrapInstalled(this) -> {
                    terminalService?.stopCurrentSessionForRestart()
                    startTerminalSession()
                }
            }
        }
        binding.keyEsc.setOnClickListener { sendBytesToSession("\u001B") }
        binding.keyTab.setOnClickListener { sendBytesToSession("\t") }
        binding.keyCtrl.setOnClickListener {
            virtualCtrlActive = !virtualCtrlActive
            updateModifierButtons()
        }
        binding.keyAlt.setOnClickListener {
            virtualAltActive = !virtualAltActive
            updateModifierButtons()
        }
        binding.keyDash.setOnClickListener { sendBytesToSession("-") }
        binding.keySlash.setOnClickListener { sendBytesToSession("/") }
        binding.keyLeft.setOnClickListener { sendSpecialKey(KeyEvent.KEYCODE_DPAD_LEFT) }
        binding.keyDown.setOnClickListener { sendSpecialKey(KeyEvent.KEYCODE_DPAD_DOWN) }
        binding.keyUp.setOnClickListener { sendSpecialKey(KeyEvent.KEYCODE_DPAD_UP) }
        binding.keyRight.setOnClickListener { sendSpecialKey(KeyEvent.KEYCODE_DPAD_RIGHT) }
        binding.keyPaste.setOnClickListener { pasteFromClipboard() }
        updateModifierButtons()
    }

    private fun updateModifierButtons() {
        binding.keyCtrl.setTextColor(if (virtualCtrlActive) 0xFF5CC8FF.toInt() else 0xFFCBEFFF.toInt())
        binding.keyCtrl.setBackgroundColor(if (virtualCtrlActive) 0x335CC8FF else 0x00000000)
        binding.keyAlt.setTextColor(if (virtualAltActive) 0xFF5CC8FF.toInt() else 0xFFCBEFFF.toInt())
        binding.keyAlt.setBackgroundColor(if (virtualAltActive) 0x335CC8FF else 0x00000000)
    }

    private fun sendBytesToSession(text: String) {
        val activeSession = currentSession() ?: return
        if (!activeSession.isRunning) return
        activeSession.write(text)
        binding.terminalView.requestFocus()
    }

    private fun sendSpecialKey(keyCode: Int) {
        val activeSession = currentSession() ?: return
        if (!activeSession.isRunning) return
        binding.terminalView.onKeyDown(keyCode, KeyEvent(KeyEvent.ACTION_DOWN, keyCode))
    }

    private fun setupInstallerButtons() {
        binding.btnSetupRetry.setOnClickListener {
            runBootstrapInstaller()
        }
        binding.btnSetupCancel.setOnClickListener {
            installJob?.cancel()
            finish()
        }
    }

    private fun runBootstrapInstaller() {
        installJob?.cancel()
        terminalService?.stopAllSessionsAndReset()

        binding.installerContainer.isVisible = true
        binding.sessionEndedBar.isVisible = false
        binding.secondStageBanner.isVisible = false
        binding.layoutSetupActions.isVisible = false
        syncSessionControls()
        binding.progressDeterminate.isVisible = true
        binding.progressIndeterminate.isVisible = false
        binding.progressDeterminate.progress = 0
        binding.tvSetupTitle.setText(R.string.termux_setup_title)
        binding.tvSetupStatus.setText(R.string.termux_setup_downloading_unknown)
        binding.tvSetupDetail.text = ""

        installJob = lifecycleScope.launch {
            SanctumBootstrapInstaller.installBootstrap(applicationContext) { progress ->
                when (progress) {
                    is InstallProgress.Downloading -> {
                        binding.installerContainer.isVisible = true
                        binding.layoutSetupActions.isVisible = false
                        if (progress.totalBytes > 0L) {
                            binding.progressDeterminate.isVisible = true
                            binding.progressIndeterminate.isVisible = false
                            val permille = ((progress.bytesRead * 1000L) / progress.totalBytes)
                                .toInt()
                                .coerceIn(0, 1000)
                            binding.progressDeterminate.progress = permille
                            binding.tvSetupStatus.text = getString(
                                R.string.termux_setup_downloading_bytes,
                                Formatter.formatShortFileSize(this@TerminalActivity, progress.bytesRead),
                                Formatter.formatShortFileSize(this@TerminalActivity, progress.totalBytes)
                            )
                        } else {
                            binding.progressDeterminate.isVisible = false
                            binding.progressIndeterminate.isVisible = true
                            binding.tvSetupStatus.text = if (progress.bytesRead > 0L) {
                                getString(
                                    R.string.termux_setup_downloading_progress,
                                    Formatter.formatShortFileSize(this@TerminalActivity, progress.bytesRead)
                                )
                            } else {
                                getString(R.string.termux_setup_downloading_unknown)
                            }
                        }
                    }
                    is InstallProgress.Verifying -> {
                        binding.progressDeterminate.isVisible = false
                        binding.progressIndeterminate.isVisible = true
                        binding.tvSetupStatus.setText(R.string.termux_setup_verifying)
                        binding.tvSetupDetail.text = ""
                    }
                    is InstallProgress.Extracting -> {
                        binding.progressDeterminate.isVisible = false
                        binding.progressIndeterminate.isVisible = true
                        binding.tvSetupStatus.text = if (progress.entriesProcessed > 0) {
                            getString(R.string.termux_setup_extracting_count, progress.entriesProcessed)
                        } else {
                            getString(R.string.termux_setup_extracting)
                        }
                    }
                    is InstallProgress.FinishingSetup -> {
                        binding.progressDeterminate.isVisible = false
                        binding.progressIndeterminate.isVisible = true
                        binding.tvSetupStatus.setText(R.string.termux_setup_finishing)
                    }
                    is InstallProgress.Completed -> {
                        binding.installerContainer.isVisible = false
                        startTerminalSession()
                    }
                    is InstallProgress.Error -> {
                        binding.progressDeterminate.isVisible = false
                        binding.progressIndeterminate.isVisible = false
                        binding.tvSetupTitle.setText(R.string.termux_setup_failed)
                        binding.tvSetupStatus.text = progress.message
                        binding.tvSetupDetail.text = ""
                        binding.layoutSetupActions.isVisible = true
                    }
                }
            }
        }
    }

    private fun currentSession(): TerminalSession? = terminalService?.activeEntry()?.session

    private fun hasLiveSessions(): Boolean = terminalService?.hasLiveSessions() == true

    private fun startTerminalSession() {
        val service = terminalService
        if (service == null) {
            pendingNewSession = true
            return
        }

        binding.installerContainer.isVisible = false
        binding.sessionEndedBar.isVisible = false

        val result = service.createNewSession()
        result.onSuccess { entry ->
            attachEntryToTerminalView(entry, focusKeyboard = !pendingOpenSessions)
            watchSecondStageLock()
            if (pendingOpenSessions) {
                pendingOpenSessions = false
                binding.terminalView.post { showSessionsBottomSheet() }
            }
        }.onFailure { t ->
            Log.e(TAG, "Failed to launch Termux proot session", t)
            syncSessionControls()
            Toast.makeText(
                this,
                getString(R.string.termux_session_error, t.message ?: t.javaClass.simpleName),
                Toast.LENGTH_LONG
            ).show()
        }
    }

    private fun openSshConnections() {
        if (isFinishing || isDestroyed) return
        sessionsSheetDialog?.dismiss()
        sshConnectionsLauncher.launch(Intent(this, SshConnectionsActivity::class.java))
    }

    private fun openSftpBrowserForActiveSession() {
        if (isFinishing || isDestroyed) return
        sessionsSheetDialog?.dismiss()
        val active = terminalService?.activeEntry()
        val profileId = active?.profileId
        val profiles = HailData.getSshProfiles()
        val targetProfile = if (profileId != null) {
            profiles.firstOrNull { it.id == profileId }
        } else if (active?.isSsh == true) {
            profiles.firstOrNull { it.name == active.label }
        } else {
            null
        } ?: profiles.firstOrNull()

        if (targetProfile != null) {
            startActivity(SftpBrowserActivity.createIntent(this, targetProfile.id))
        } else {
            openSshConnections()
        }
    }

    private fun startShizukuShellSession() {
        if (isFinishing || isDestroyed) return
        val service = terminalService
        if (service == null) {
            Toast.makeText(this, getString(R.string.shizuku_error_generic, "Terminal service not bound"), Toast.LENGTH_SHORT).show()
            return
        }

        when (HShizuku.getStatus(this)) {
            HShizuku.ShizukuStatus.NOT_INSTALLED,
            HShizuku.ShizukuStatus.SERVER_NOT_RUNNING -> {
                MaterialAlertDialogBuilder(this)
                    .setTitle(R.string.shizuku_not_running_title)
                    .setMessage(R.string.shizuku_error_server_not_running)
                    .setPositiveButton(R.string.shizuku_open_manager) { _, _ ->
                        startActivity(
                            Intent(this, com.sanctum.tower.ui.main.MainActivity::class.java).apply {
                                putExtra(com.sanctum.tower.ui.main.MainActivity.EXTRA_OPEN_SHIZUKU, true)
                                addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                            }
                        )
                    }
                    .setNegativeButton(android.R.string.cancel, null)
                    .show()
                return
            }
            HShizuku.ShizukuStatus.PERMISSION_DENIED -> {
                runCatching {
                    rikka.shizuku.Shizuku.requestPermission(0)
                }
                MaterialAlertDialogBuilder(this)
                    .setTitle(R.string.shizuku_permission_dialog_title)
                    .setMessage(R.string.uninstall_reason_shizuku_permission_denied)
                    .setPositiveButton(R.string.shizuku_open_manager) { _, _ ->
                        startActivity(
                            Intent(this, com.sanctum.tower.ui.main.MainActivity::class.java).apply {
                                putExtra(com.sanctum.tower.ui.main.MainActivity.EXTRA_OPEN_SHIZUKU, true)
                                addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                            }
                        )
                    }
                    .setNegativeButton(android.R.string.cancel, null)
                    .show()
                return
            }
            HShizuku.ShizukuStatus.READY -> Unit
        }

        lastShizukuDisconnectReason = null
        binding.installerContainer.isVisible = false
        binding.sessionEndedBar.isVisible = false

        val appCtx = applicationContext
        lifecycleScope.launch {
            val result = com.sanctum.tower.terminal.shizuku.ShizukuSessionManager.launchElevatedShell(
                context = this@TerminalActivity,
                onServerDied = { reason ->
                    lastShizukuDisconnectReason = reason
                    runOnUiThread {
                        if (!isFinishing && !isDestroyed) {
                            Toast.makeText(appCtx, reason, Toast.LENGTH_LONG).show()
                        }
                    }
                }
            )

            when (result) {
                is com.sanctum.tower.terminal.shizuku.ShizukuLaunchResult.Success -> {
                    service.createShizukuSession(getString(R.string.termux_session_shizuku_label), result.transport).onSuccess { entry ->
                        attachEntryToTerminalView(entry, focusKeyboard = true)
                    }.onFailure { t ->
                        Toast.makeText(
                            this@TerminalActivity,
                            getString(R.string.shizuku_error_generic, t.message ?: t.javaClass.simpleName),
                            Toast.LENGTH_LONG
                        ).show()
                    }
                }
                is com.sanctum.tower.terminal.shizuku.ShizukuLaunchResult.Error -> {
                    Toast.makeText(
                        this@TerminalActivity,
                        result.message,
                        Toast.LENGTH_LONG
                    ).show()
                }
            }
        }
    }

    private fun attachSshPayload(
        service: VeritasTerminalService,
        payload: SshHandoffPayload
    ) {
        installJob?.cancel()
        binding.installerContainer.isVisible = false
        binding.sessionEndedBar.isVisible = false
        service.createSshSession(payload.label, payload.transport, payload.profileId).onSuccess { entry ->
            attachEntryToTerminalView(entry, focusKeyboard = true)
        }.onFailure { t ->
            Log.e(TAG, "Failed to attach SSH session", t)
            syncSessionControls()
            Toast.makeText(
                this,
                getString(R.string.ssh_error_generic, t.message ?: t.javaClass.simpleName),
                Toast.LENGTH_LONG
            ).show()
        }
    }

    private fun attachEntryToTerminalView(
        entry: VeritasTerminalService.SessionEntry,
        focusKeyboard: Boolean = true
    ) {
        if (currentAttachedEntryId != entry.id) {
            currentAttachedEntryId = entry.id
            cancelSplashTimers()
            tempDisableLiftForSplash = false
            splashAutoRevealTriggered = false
        }
        lastAttachedWasSsh = entry.isSsh
        lastAttachedWasShizuku = entry.isShizuku
        if (!entry.isShizuku) {
            lastShizukuDisconnectReason = null
        }
        binding.btnRestartShell.setText(R.string.termux_action_restart_shell)
        binding.installerContainer.isVisible = false
        binding.sessionEndedBar.isVisible = false
        binding.terminalView.setTextSize(fontSizePx)
        binding.terminalView.attachSession(entry.session)
        binding.terminalView.updateSize()
        val blinkRate = veritasProperties.cursorBlinkRateMs
        binding.terminalView.setTerminalCursorBlinkerRate(blinkRate)
        binding.terminalView.setTerminalCursorBlinkerState(blinkRate > 0, true)
        binding.terminalView.requestFocus()
        binding.terminalView.onScreenUpdated()
        refreshSessionsSheetIfShowing()
        syncSessionControls()

        val autoShowKeyboard = shouldAutoShowKeyboardForEntry(entry)
        applyEffectiveKeyboardLiftMode(autoShowSoftInput = autoShowKeyboard && !pendingOpenSessions)
        if (focusKeyboard && autoShowKeyboard) {
            binding.terminalView.postDelayed({ showSoftKeyboard() }, KEYBOARD_SWITCH_DELAY_MS)
        }
    }

    private fun showSessionsBottomSheet() {
        val service = terminalService ?: return
        if (!service.hasLiveSessions() || binding.installerContainer.isVisible || isFinishing || isDestroyed) return
        val existingDialog = sessionsSheetDialog
        val existingBinding = sessionsSheetBinding
        if (existingDialog?.isShowing == true && existingBinding != null) {
            populateSessionsSheetRows(existingBinding)
            return
        }

        val dialog = BottomSheetDialog(this)
        val sheetBinding = BottomSheetTerminalSessionsBinding.inflate(layoutInflater)
        dialog.setContentView(sheetBinding.root)
        dialog.setOnShowListener {
            dialog.findViewById<View>(com.google.android.material.R.id.design_bottom_sheet)
                ?.setBackgroundColor(Color.TRANSPARENT)
        }
        sheetBinding.btnDismissSessions.isVisible = false
        sheetBinding.btnNewSession.setOnClickListener {
            dialog.dismiss()
            startTerminalSession()
        }
        sheetBinding.btnSshSessions.setOnClickListener {
            dialog.dismiss()
            openSshConnections()
        }
        sheetBinding.root.findViewById<View>(R.id.btn_shizuku_sessions)?.setOnClickListener {
            dialog.dismiss()
            startShizukuShellSession()
        }
        sheetBinding.btnEnableOverlay.setOnClickListener {
            dialog.dismiss()
            if (AutoClickPermissions.isOemFloatingWindowDevice()) {
                AutoClickPermissions.openOemFloatingWindowSettings(this)
            } else {
                AutoClickPermissions.openOverlaySettings(this)
            }
        }
        dialog.setOnDismissListener {
            sessionsSheetDialog = null
            sessionsSheetBinding = null
            binding.terminalView.post { showSoftKeyboard() }
        }

        sessionsSheetDialog = dialog
        sessionsSheetBinding = sheetBinding
        populateSessionsSheetRows(sheetBinding)
        dialog.show()
    }

    private fun refreshSessionsSheetIfShowing() {
        val sheetBinding = sessionsSheetBinding ?: return
        if (sessionsSheetDialog?.isShowing == true) {
            populateSessionsSheetRows(sheetBinding)
        }
    }

    private fun populateSessionsSheetRows(sheetBinding: BottomSheetTerminalSessionsBinding) {
        val service = terminalService ?: return
        val sessions = service.getSessions()
        val activeId = service.activeEntry()?.id
        sheetBinding.layoutOverlayPermissionHint.isVisible =
            !AutoClickPermissions.checkOverlayAttachable(this).attachable
        sheetBinding.sessionsListContainer.removeAllViews()
        val canClose = sessions.size > 1
        for (entry in sessions) {
            val rowBinding = ItemTerminalSessionRowBinding.inflate(
                layoutInflater,
                sheetBinding.sessionsListContainer,
                false
            )
            val isActive = entry.id == activeId
            rowBinding.root.setBackgroundResource(
                if (isActive) R.drawable.bg_terminal_session_row_selected
                else R.drawable.bg_terminal_session_row
            )
            rowBinding.tvSessionLabel.text = entry.label
            rowBinding.tvSessionActive.isVisible = isActive
            ImageViewCompat.setImageTintList(
                rowBinding.ivSessionIcon,
                ColorStateList.valueOf(if (isActive) 0xFF5CC8FF.toInt() else 0xFF9CB4D4.toInt())
            )
            rowBinding.btnCloseSession.isVisible = canClose
            rowBinding.btnCloseSession.isEnabled = canClose
            rowBinding.root.setOnClickListener {
                sessionsSheetDialog?.dismiss()
                val selected = service.selectSession(entry.id)
                if (selected != null) {
                    attachEntryToTerminalView(selected, focusKeyboard = true)
                }
            }
            rowBinding.btnCloseSession.setOnClickListener {
                service.closeSession(entry.id)
            }
            sheetBinding.sessionsListContainer.addView(rowBinding.root)
        }
    }

    private fun syncSessionControls() {
        val sessionsAvailable = hasLiveSessions() && !binding.installerContainer.isVisible
        binding.toolbar.menu.findItem(R.id.action_sessions)?.let { item ->
            item.isVisible = sessionsAvailable
            item.isEnabled = sessionsAvailable
        }
        val isSshActive = terminalService?.activeEntry()?.isSsh == true
        binding.toolbar.menu.findItem(R.id.action_sftp_files)?.let { item ->
            item.isVisible = isSshActive || HailData.getSshProfiles().isNotEmpty()
        }
    }

    private fun watchSecondStageLock() {
        secondStagePollJob?.cancel()
        if (SanctumBootstrapInstaller.isSecondStageCompleted(this)) {
            binding.secondStageBanner.isVisible = false
            return
        }
        binding.secondStageBanner.isVisible = true
        secondStagePollJob = lifecycleScope.launch {
            val deadlineMs = System.currentTimeMillis() + 30_000L
            while (isActive && System.currentTimeMillis() < deadlineMs) {
                val completed = withContext(Dispatchers.IO) {
                    SanctumBootstrapInstaller.isSecondStageCompleted(this@TerminalActivity)
                }
                if (completed) {
                    break
                }
                delay(250L)
            }
            binding.secondStageBanner.isVisible = false
        }
    }

    private fun isAllFilesAccessGranted(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            Environment.isExternalStorageManager()
        } else {
            true
        }
    }

    private fun handleSetupStorage() {
        if (isAllFilesAccessGranted()) {
            showStorageReadyDialog()
        } else {
            pendingStorageSetupReturn = true
            Toast.makeText(this, R.string.termux_storage_grant_hint, Toast.LENGTH_LONG).show()
            openAllFilesAccessSettings()
        }
    }

    private fun openAllFilesAccessSettings() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val appIntent = Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION).apply {
                data = Uri.fromParts("package", packageName, null)
            }
            val launchedAppPage = runCatching {
                startActivity(appIntent)
                true
            }.getOrDefault(false)
            if (!launchedAppPage) {
                val allFilesIntent = Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION)
                runCatching { startActivity(allFilesIntent) }
            }
        } else {
            val detailsIntent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                data = Uri.fromParts("package", packageName, null)
            }
            runCatching { startActivity(detailsIntent) }
        }
    }

    private fun showStorageReadyDialog() {
        if (isFinishing || isDestroyed) return
        val canRestartCurrent =
            SanctumBootstrapInstaller.isBootstrapInstalled(this) && !binding.installerContainer.isVisible
        val builder = MaterialAlertDialogBuilder(this)
            .setTitle(R.string.termux_action_setup_storage)
            .setMessage(R.string.termux_storage_ready_message)
        if (canRestartCurrent) {
            builder
                .setPositiveButton(R.string.termux_storage_restart_session) { _, _ ->
                    terminalService?.stopCurrentSessionForRestart()
                    startTerminalSession()
                }
                .setNegativeButton(android.R.string.ok, null)
        } else {
            builder.setPositiveButton(android.R.string.ok, null)
        }
        builder.show()
    }

    private fun confirmReinstallEnvironment() {
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.termux_reinstall_confirm_title)
            .setMessage(R.string.termux_reinstall_confirm_message)
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(R.string.termux_action_reinstall_env) { _, _ ->
                terminalService?.stopAllSessionsAndReset()
                SanctumBootstrapInstaller.wipePrefixForReinstall(applicationContext)
                runBootstrapInstaller()
            }
            .show()
    }

    private fun showAboutDialog() {
        val sp = PreferenceManager.getDefaultSharedPreferences(this)
        val version = sp.getString(
            SanctumTermuxConstants.PREF_BOOTSTRAP_VERSION,
            SanctumTermuxConstants.BOOTSTRAP_VERSION
        ) ?: SanctumTermuxConstants.BOOTSTRAP_VERSION
        val arch = sp.getString(SanctumTermuxConstants.PREF_BOOTSTRAP_ARCH, null)
            ?: runCatching { SanctumBootstrapInstaller.resolveBootstrapTarget().arch }.getOrDefault("unknown")

        val prootExists = SanctumTermuxConstants.nativeLibFile(this, SanctumTermuxConstants.LIB_PROOT).exists()
        val loaderExists = SanctumTermuxConstants.nativeLibFile(this, SanctumTermuxConstants.LIB_PROOT_LOADER).exists()
        val tallocRuntime = File(
            SanctumTermuxConstants.hostProotLibDir(this),
            SanctumTermuxConstants.LIB_TALLOC_SONAME
        ).exists()
        val secondStageDone = SanctumBootstrapInstaller.isSecondStageCompleted(this)

        val msg = getString(
            R.string.termux_about_message,
            version,
            arch,
            SanctumTermuxConstants.hostPrefixDir(this).absolutePath,
            SanctumTermuxConstants.GUEST_PREFIX_DIR_PATH,
            SanctumTermuxConstants.hostHomeDir(this).absolutePath,
            SanctumTermuxConstants.GUEST_HOME_DIR_PATH,
            if (prootExists) "OK" else "Missing",
            if (loaderExists) "OK" else "Missing",
            if (tallocRuntime) "OK (proot-lib)" else "Pending",
            if (secondStageDone) "Completed" else "Pending"
        )

        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.termux_action_about)
            .setMessage(msg)
            .setPositiveButton(android.R.string.ok, null)
            .show()
    }

    private fun pasteFromClipboard() {
        val activeSession = currentSession() ?: return
        if (!activeSession.isRunning) return
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
        val clip = cm.primaryClip ?: return
        if (clip.itemCount == 0) return
        val text = clip.getItemAt(0)?.coerceToText(this)?.toString() ?: return
        activeSession.emulator?.paste(text)
    }

    private fun showSoftKeyboard(attempt: Int = 0) {
        pendingKeyboardRetry?.let { binding.terminalView.removeCallbacks(it) }
        pendingKeyboardRetry = null

        if (isFinishing || isDestroyed) return
        if (currentSession()?.isRunning != true || binding.installerContainer.isVisible) return

        val terminalView = binding.terminalView
        val focused = terminalView.requestFocus() || terminalView.hasFocus()
        if (!focused) {
            scheduleShowKeyboardRetry(attempt)
            return
        }

        val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager ?: return
        var shown = imm.showSoftInput(terminalView, InputMethodManager.SHOW_IMPLICIT)
        if (!shown) {
            @Suppress("DEPRECATION")
            shown = imm.showSoftInput(terminalView, InputMethodManager.SHOW_FORCED)
        }
        if (!shown) {
            scheduleShowKeyboardRetry(attempt)
        }
    }

    private fun scheduleShowKeyboardRetry(attempt: Int) {
        if (attempt >= MAX_KEYBOARD_RETRY_ATTEMPTS) return
        val retry = Runnable { showSoftKeyboard(attempt + 1) }
        pendingKeyboardRetry = retry
        binding.terminalView.postDelayed(retry, KEYBOARD_RETRY_DELAY_MS)
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus && currentSession()?.isRunning == true && !binding.installerContainer.isVisible) {
            if (shouldAutoShowKeyboardForEntry(terminalService?.activeEntry()) && !pendingOpenSessions) {
                showSoftKeyboard()
            }
        }
    }

    override fun onResume() {
        super.onResume()
        veritasProperties = com.sanctum.tower.terminal.VeritasPropertiesLoader.load(applicationContext)
        SanctumVpnService.restoreDesiredSessionIfInterrupted(this)
        com.sanctum.tower.terminal.shizuku.ShizukuRishBridge.ensureStartedAndInstalled(applicationContext)
        terminalService?.refreshNotificationAndTile()
        refreshSessionsSheetIfShowing()
        if (currentSession() != null && binding.terminalView.mEmulator != null) {
            val blinkRate = veritasProperties.cursorBlinkRateMs
            binding.terminalView.setTerminalCursorBlinkerRate(blinkRate)
            binding.terminalView.setTerminalCursorBlinkerState(blinkRate > 0, true)
        }
        if (pendingStorageSetupReturn) {
            pendingStorageSetupReturn = false
            if (isAllFilesAccessGranted()) {
                showStorageReadyDialog()
            }
        }
    }

    override fun onStop() {
        super.onStop()
        pendingKeyboardRetry?.let { binding.terminalView.removeCallbacks(it) }
        pendingKeyboardRetry = null
        cancelSplashTimers()
        if (tempDisableLiftForSplash) {
            tempDisableLiftForSplash = false
            applyEffectiveKeyboardLiftMode()
        }
        splashAutoRevealTriggered = false
        binding.terminalView.setTerminalCursorBlinkerState(false, true)
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        updateHaloBackdropSize()
        binding.terminalView.post {
            binding.terminalView.updateSize()
            binding.terminalView.onScreenUpdated()
        }
    }

    override fun onDestroy() {
        pendingKeyboardRetry?.let { binding.terminalView.removeCallbacks(it) }
        pendingKeyboardRetry = null
        cancelSplashTimers()
        tempDisableLiftForSplash = false
        splashAutoRevealTriggered = false
        installJob?.cancel()
        secondStagePollJob?.cancel()
        sessionsSheetDialog?.dismiss()
        pendingSshPayload?.let { runCatching { it.transport.close() } }
        pendingSshPayload = null
        terminalService?.setUiListener(null)
        terminalService = null
        if (serviceBound) {
            runCatching { unbindService(serviceConnection) }
            serviceBound = false
        }
        super.onDestroy()
    }

    companion object {
        private const val TAG = "TerminalActivity"
        private const val KEYBOARD_RETRY_DELAY_MS = 100L
        private const val KEYBOARD_SWITCH_DELAY_MS = 200L
        private const val SPLASH_KEYBOARD_REVEAL_DELAY_MS = 3990L
        private const val SPLASH_END_WATCHDOG_MS = 6000L
        private const val MAX_KEYBOARD_RETRY_ATTEMPTS = 3
        private const val HALO_BACKDROP_SCALE = 0.70f
        private const val TERMINAL_TRANSLUCENT_NAVY_BG = 0xCC0A1120.toInt()
        private const val TERMINAL_OPAQUE_BLACK_BG = 0xFF000000.toInt()
        const val EXTRA_OPEN_SESSIONS = "extra_open_sessions"
        const val EXTRA_NEW_SESSION = "extra_new_session"
        const val EXTRA_OPEN_SSH = "extra_open_ssh"
    }
}
