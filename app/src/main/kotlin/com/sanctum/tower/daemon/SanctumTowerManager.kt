package com.sanctum.tower.daemon

import android.Manifest
import android.app.ActivityManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import androidx.core.content.ContextCompat
import androidx.core.content.edit
import com.sanctum.tower.BuildConfig
import com.sanctum.tower.shizuku.server.ClientPermissionStore
import com.sanctum.tower.shizuku.starter.ShizukuStarterSpec
import com.sanctum.tower.utils.HDaemon
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import rikka.shizuku.Shizuku
import rikka.shizuku.ShizukuApiConstants
import rikka.shizuku.ShizukuProvider

data class SanctumTowerDiagnostics(
    val appLabel: String,
    val daemonRunning: Boolean,
    val daemonStatusText: String,
    val daemonVersionText: String,
    val daemonVersionAvailable: Boolean,
    val uidText: String,
    val uidAvailable: Boolean,
    val permissionText: String,
    val permissionGranted: Boolean,
    val wirelessAdbConnected: Boolean,
    val wirelessAdbStatusText: String,
    val startedWithText: String,
    val transportText: String,
    val processKillerText: String,
    val localNetworkText: String,
    val starterPackaged: Boolean,
    val externalDaemonInstalled: Boolean,
    val externalDaemonRunning: Boolean
)

data class SanctumTowerUiState(
    val diagnostics: SanctumTowerDiagnostics,
    val authorizedClients: List<ClientPermissionStore.ClientRecord> = emptyList(),
    val lastActionMessage: String? = null,
    val showDevOptionsLink: Boolean = false,
    val isBusy: Boolean = false
)

/**
 * Coordinates embedded Sanctum Tower daemon lifecycle, live Wireless Debugging port state,
 * external daemon conflict detection (embedded-only enforcement), and live telemetry
 * for the [ DIAGNOSTICS ] panel.
 */
object SanctumTowerManager {

    private const val PREF_NAME = "sanctum_shizuku_state"
    private const val KEY_STARTED_WITH = "started_with"
    private const val KEY_TRANSPORT = "transport"
    private const val KEY_ADB_HOST = "verified_adb_host"
    private const val KEY_ADB_PORT = "verified_adb_port"
    private const val KEY_ADB_BOOT_COUNT = "verified_adb_boot_count"
    private const val KEY_PAIRED_FLAG = "adb_paired_once"

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @Volatile
    private var mdnsDiscovery: AdbMdnsDiscovery? = null

    private val _uiState = MutableStateFlow<SanctumTowerUiState?>(null)
    val uiState: StateFlow<SanctumTowerUiState?> = _uiState.asStateFlow()

    @Volatile
    private var pendingActionMessage: String? = null

    @Volatile
    private var pendingShowDevOptionsLink: Boolean = false

    fun hasWriteSecureSettingsPermission(context: Context): Boolean =
        ContextCompat.checkSelfPermission(
            context.applicationContext,
            Manifest.permission.WRITE_SECURE_SETTINGS
        ) == PackageManager.PERMISSION_GRANTED

    private fun readBootCount(context: Context): Int =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            runCatching {
                Settings.Global.getInt(
                    context.applicationContext.contentResolver,
                    Settings.Global.BOOT_COUNT,
                    -1
                )
            }.getOrDefault(-1)
        } else {
            -1
        }

    fun getMdnsDiscovery(context: Context): AdbMdnsDiscovery {
        val current = mdnsDiscovery
        if (current != null) return current
        return synchronized(this) {
            mdnsDiscovery ?: AdbMdnsDiscovery(context.applicationContext).also { mdnsDiscovery = it }
        }
    }

    fun recordDaemonStarted(
        startedWith: String,
        transport: String,
        host: String? = null,
        port: Int = -1,
        context: Context
    ) {
        val appCtx = context.applicationContext
        val bootCount = readBootCount(appCtx)
        appCtx.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE).edit {
            putString(KEY_STARTED_WITH, startedWith)
            putString(KEY_TRANSPORT, transport)
            if (!host.isNullOrBlank()) putString(KEY_ADB_HOST, host)
            if (port > 0) {
                putInt(KEY_ADB_PORT, port)
                if (bootCount >= 0) putInt(KEY_ADB_BOOT_COUNT, bootCount)
            }
        }
        refreshNow(appCtx)
    }

    fun recordDaemonStopped(context: Context) {
        context.applicationContext.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE).edit {
            remove(KEY_STARTED_WITH)
            remove(KEY_TRANSPORT)
        }
        refreshNow(context)
    }

    fun recordWirelessAdbConnected(context: Context, host: String, port: Int) {
        val appCtx = context.applicationContext
        val bootCount = readBootCount(appCtx)
        appCtx.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE).edit {
            putString(KEY_ADB_HOST, host)
            putInt(KEY_ADB_PORT, port)
            if (bootCount >= 0) putInt(KEY_ADB_BOOT_COUNT, bootCount)
            putBoolean(KEY_PAIRED_FLAG, true)
        }
        refreshNow(appCtx)
    }

    fun clearWirelessAdbConnection(context: Context) {
        context.applicationContext.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE).edit {
            remove(KEY_ADB_HOST)
            remove(KEY_ADB_PORT)
            remove(KEY_ADB_BOOT_COUNT)
        }
        refreshNow(context)
    }

    fun getSavedConnectEndpoint(context: Context): Pair<String, Int>? {
        val appCtx = context.applicationContext
        val prefs = appCtx.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        val host = prefs.getString(KEY_ADB_HOST, null)?.takeIf { it.isNotBlank() } ?: return null
        val port = prefs.getInt(KEY_ADB_PORT, -1)
        if (port !in 1..65535) return null
        val currentBoot = readBootCount(appCtx)
        val savedBoot = prefs.getInt(KEY_ADB_BOOT_COUNT, -1)
        if (currentBoot >= 0 && savedBoot != currentBoot) {
            prefs.edit {
                remove(KEY_ADB_PORT)
                remove(KEY_ADB_BOOT_COUNT)
            }
            return null
        }
        return host to port
    }

    fun refreshNow(context: Context) {
        val appCtx = context.applicationContext
        scope.launch {
            val diag = collectLiveDiagnostics(appCtx)
            val clients = ClientPermissionStore.getInstance(appCtx).listThirdPartyClients()
            val prev = _uiState.value
            val hasPending = pendingActionMessage != null
            val actionMessage = pendingActionMessage ?: prev?.lastActionMessage
            val rawShowDevLink = if (hasPending) pendingShowDevOptionsLink else (prev?.showDevOptionsLink ?: false)
            pendingActionMessage = null
            pendingShowDevOptionsLink = false
            _uiState.value = SanctumTowerUiState(
                diagnostics = diag,
                authorizedClients = clients,
                lastActionMessage = actionMessage,
                showDevOptionsLink = !diag.daemonRunning && rawShowDevLink,
                isBusy = prev?.isBusy ?: false
            )
        }
    }

    fun stopEmbeddedDaemon(context: Context) {
        val appCtx = context.applicationContext
        scope.launch {
            runCatching { Shizuku.exit() }
            runCatching { ShizukuProvider.setServerBinder(appCtx, null) }
            recordDaemonStopped(appCtx)
            HDaemon.refreshReadiness()
            refreshNow(appCtx)
        }
    }

    fun setThirdPartyClientAllowed(context: Context, packageName: String, uid: Int, allowed: Boolean) {
        val appCtx = context.applicationContext
        val store = ClientPermissionStore.getInstance(appCtx)
        val state = if (allowed) ClientPermissionStore.STATE_ALLOWED else ClientPermissionStore.STATE_DENIED
        store.setPermissionState(packageName, uid, state)
        runCatching {
            val data = android.os.Bundle().apply {
                putBoolean(ShizukuApiConstants.REQUEST_PERMISSION_REPLY_ALLOWED, allowed)
            }
            if (Shizuku.pingBinder()) {
                val mask = ClientPermissionStore.FLAG_ALLOWED or ClientPermissionStore.FLAG_DENIED
                val flagValue = if (allowed) ClientPermissionStore.FLAG_ALLOWED else ClientPermissionStore.FLAG_DENIED
                Shizuku.updateFlagsForUid(uid, mask, flagValue)
                Shizuku.dispatchPermissionConfirmationResult(uid, 0, 0, data)
            }
        }
        refreshNow(appCtx)
    }

    fun setActionMessage(context: Context, message: String?, showDevOptionsLink: Boolean = false) {
        val current = _uiState.value
        if (current != null) {
            pendingActionMessage = null
            pendingShowDevOptionsLink = false
            _uiState.value = current.copy(
                lastActionMessage = message,
                showDevOptionsLink = showDevOptionsLink && !current.diagnostics.daemonRunning
            )
        } else {
            pendingActionMessage = message
            pendingShowDevOptionsLink = showDevOptionsLink
            refreshNow(context)
        }
    }

    fun isExternalDaemonInstalled(context: Context): Boolean = HDaemon.isExternalDaemonInstalled(context)

    @Suppress("DEPRECATION")
    fun isExternalDaemonRunning(context: Context): Boolean {
        if (!isExternalDaemonInstalled(context)) return false
        val appCtx = context.applicationContext
        val pkgInfo = runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                appCtx.packageManager.getApplicationInfo(
                    ShizukuApiConstants.LEGACY_SHIZUKU_PACKAGE,
                    PackageManager.ApplicationInfoFlags.of(0L)
                )
            } else {
                appCtx.packageManager.getApplicationInfo(ShizukuApiConstants.LEGACY_SHIZUKU_PACKAGE, 0)
            }
        }.getOrNull()
        val isFlagStopped = pkgInfo != null &&
            (pkgInfo.flags and android.content.pm.ApplicationInfo.FLAG_STOPPED) != 0

        if (HDaemon.isReady) {
            val elevatedRunning = runCatching {
                HDaemon.getRunningAppProcesses().any {
                    it.processName.startsWith(ShizukuApiConstants.LEGACY_SHIZUKU_PACKAGE)
                }
            }.getOrNull()
            if (elevatedRunning != null) {
                return elevatedRunning
            }
        }

        if (isFlagStopped) return false

        val am = appCtx.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager ?: return false
        return runCatching {
            am.runningAppProcesses?.any {
                it.processName.startsWith(ShizukuApiConstants.LEGACY_SHIZUKU_PACKAGE)
            } == true
        }.getOrDefault(false)
    }

    /**
     * Evaluates ALL diagnostics strictly live at display time. Never uses hardcoded status strings.
     */
    suspend fun collectLiveDiagnostics(context: Context): SanctumTowerDiagnostics {
        val appCtx = context.applicationContext
        val prefs = appCtx.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)

        val binderAlive = runCatching { Shizuku.pingBinder() }.getOrDefault(false)
        val serverUid = if (binderAlive) runCatching { Shizuku.getUid() }.getOrDefault(-1) else -1
        val versionNum = if (binderAlive) runCatching { Shizuku.getVersion() }.getOrDefault(-1) else -1
        val patchNum = if (binderAlive) runCatching { Shizuku.getServerPatchVersion() }.getOrDefault(-1) else -1
        val selfGranted = if (binderAlive) {
            runCatching { Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED }
                .getOrDefault(false)
        } else false

        val savedEndpoint = getSavedConnectEndpoint(appCtx)
        val savedHost = savedEndpoint?.first
        val savedPort = savedEndpoint?.second ?: -1
        val mdnsEndpoint = mdnsDiscovery?.connectEndpoints?.value?.firstOrNull()

        val probeHost = savedHost ?: mdnsEndpoint?.host
        val probePort = if (savedPort > 0) savedPort else (mdnsEndpoint?.port ?: -1)
        val wirelessAdbLive = if (!probeHost.isNullOrBlank() && probePort > 0) {
            AdbPairingManager.verifyPortReachable(probeHost, probePort)
        } else false

        if (savedPort > 0 && !wirelessAdbLive && !binderAlive) {
            prefs.edit {
                remove(KEY_ADB_PORT)
                remove(KEY_ADB_BOOT_COUNT)
            }
        }

        val daemonStatusText = if (binderAlive) "Running" else "Off"
        val daemonVersionText = when {
            !binderAlive || versionNum < 0 -> "unavailable"
            patchNum >= 0 -> "$versionNum.$patchNum"
            else -> "$versionNum"
        }
        val uidText = when {
            !binderAlive || serverUid < 0 -> "unavailable"
            serverUid == 0 -> "0 (root)"
            serverUid == 2000 -> "2000 (shell)"
            else -> serverUid.toString()
        }
        val permissionText = when {
            !binderAlive -> "unavailable"
            selfGranted -> "granted"
            else -> "denied"
        }
        val wirelessAdbStatusText = if (wirelessAdbLive && probeHost != null && probePort > 0) {
            "connected ($probeHost:$probePort)"
        } else {
            "disconnected"
        }

        val recordedStartedWith = prefs.getString(KEY_STARTED_WITH, null)
        val startedWithText = when {
            !binderAlive -> "none"
            !recordedStartedWith.isNullOrBlank() -> recordedStartedWith
            serverUid == 0 -> "Root / su"
            serverUid == 2000 -> "ADB / Wireless debugging"
            else -> "Embedded daemon"
        }

        val recordedTransport = prefs.getString(KEY_TRANSPORT, null)
        val transportText = when {
            !binderAlive -> "unavailable"
            !recordedTransport.isNullOrBlank() -> recordedTransport
            wirelessAdbLive -> "Wireless ADB TLS"
            else -> "Binder IPC"
        }

        val processKillerText = if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) {
            "N/A"
        } else {
            val monitorEnabled = runCatching {
                Settings.Global.getInt(appCtx.contentResolver, "settings_enable_monitor_phantom_procs", 1)
            }.getOrDefault(1)
            if (monitorEnabled == 0) "disabled" else "active (Android ${Build.VERSION.SDK_INT})"
        }

        val localNetworkText = if (Build.VERSION.SDK_INT < 35) {
            "not required"
        } else {
            "required"
        }

        return SanctumTowerDiagnostics(
            appLabel = "Sanctum Tower v${BuildConfig.VERSION_NAME}",
            daemonRunning = binderAlive,
            daemonStatusText = daemonStatusText,
            daemonVersionText = daemonVersionText,
            daemonVersionAvailable = binderAlive && versionNum >= 0,
            uidText = uidText,
            uidAvailable = binderAlive && serverUid >= 0,
            permissionText = permissionText,
            permissionGranted = selfGranted,
            wirelessAdbConnected = wirelessAdbLive,
            wirelessAdbStatusText = wirelessAdbStatusText,
            startedWithText = startedWithText,
            transportText = transportText,
            processKillerText = processKillerText,
            localNetworkText = localNetworkText,
            starterPackaged = ShizukuStarterSpec.isStarterPackaged(appCtx),
            externalDaemonInstalled = isExternalDaemonInstalled(appCtx),
            externalDaemonRunning = isExternalDaemonRunning(appCtx)
        )
    }
}
