package com.sanctum.tower.shizuku

import android.app.ActivityManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import androidx.core.content.edit
import com.sanctum.tower.BuildConfig
import com.sanctum.tower.shizuku.server.ClientPermissionStore
import com.sanctum.tower.shizuku.starter.ShizukuStarterSpec
import com.sanctum.tower.utils.HShizuku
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

data class SanctumShizukuDiagnostics(
    val appLabel: String,
    val serverRunning: Boolean,
    val serverStatusText: String,
    val apiVersionText: String,
    val apiVersionAvailable: Boolean,
    val uidText: String,
    val uidAvailable: Boolean,
    val permissionText: String,
    val permissionGranted: Boolean,
    val ladbConnected: Boolean,
    val ladbStatusText: String,
    val startedWithText: String,
    val transportText: String,
    val processKillerText: String,
    val localNetworkText: String,
    val starterPackaged: Boolean,
    val externalShizukuInstalled: Boolean,
    val externalShizukuRunning: Boolean
)

data class SanctumShizukuUiState(
    val diagnostics: SanctumShizukuDiagnostics,
    val authorizedClients: List<ClientPermissionStore.ClientRecord> = emptyList(),
    val lastActionMessage: String? = null,
    val isBusy: Boolean = false
)

/**
 * Coordinates embedded Sanctum Shizuku server lifecycle, live LADB port state,
 * external Shizuku conflict detection (embedded-only enforcement), and live telemetry
 * for the [ DIAGNOSTICS ] panel.
 */
object SanctumShizukuManager {

    private const val PREF_NAME = "sanctum_shizuku_state"
    private const val KEY_STARTED_WITH = "started_with"
    private const val KEY_TRANSPORT = "transport"
    private const val KEY_ADB_HOST = "verified_adb_host"
    private const val KEY_ADB_PORT = "verified_adb_port"
    private const val KEY_PAIRED_FLAG = "adb_paired_once"

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @Volatile
    private var mdnsDiscovery: AdbMdnsDiscovery? = null

    private val _uiState = MutableStateFlow<SanctumShizukuUiState?>(null)
    val uiState: StateFlow<SanctumShizukuUiState?> = _uiState.asStateFlow()

    fun getMdnsDiscovery(context: Context): AdbMdnsDiscovery {
        val current = mdnsDiscovery
        if (current != null) return current
        return synchronized(this) {
            mdnsDiscovery ?: AdbMdnsDiscovery(context.applicationContext).also { mdnsDiscovery = it }
        }
    }

    fun recordServerStarted(
        startedWith: String,
        transport: String,
        host: String? = null,
        port: Int = -1,
        context: Context
    ) {
        context.applicationContext.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE).edit {
            putString(KEY_STARTED_WITH, startedWith)
            putString(KEY_TRANSPORT, transport)
            if (!host.isNullOrBlank()) putString(KEY_ADB_HOST, host)
            if (port > 0) putInt(KEY_ADB_PORT, port)
        }
        refreshNow(context)
    }

    fun recordServerStopped(context: Context) {
        context.applicationContext.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE).edit {
            remove(KEY_STARTED_WITH)
            remove(KEY_TRANSPORT)
        }
        refreshNow(context)
    }

    fun recordLadbConnected(context: Context, host: String, port: Int) {
        context.applicationContext.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE).edit {
            putString(KEY_ADB_HOST, host)
            putInt(KEY_ADB_PORT, port)
            putBoolean(KEY_PAIRED_FLAG, true)
        }
        refreshNow(context)
    }

    fun clearLadbConnection(context: Context) {
        context.applicationContext.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE).edit {
            remove(KEY_ADB_HOST)
            remove(KEY_ADB_PORT)
        }
        refreshNow(context)
    }

    fun refreshNow(context: Context) {
        val appCtx = context.applicationContext
        scope.launch {
            val diag = collectLiveDiagnostics(appCtx)
            val clients = ClientPermissionStore.getInstance(appCtx).listThirdPartyClients()
            val prev = _uiState.value
            _uiState.value = SanctumShizukuUiState(
                diagnostics = diag,
                authorizedClients = clients,
                lastActionMessage = prev?.lastActionMessage,
                isBusy = prev?.isBusy ?: false
            )
        }
    }

    fun stopEmbeddedServer(context: Context) {
        val appCtx = context.applicationContext
        scope.launch {
            runCatching { Shizuku.exit() }
            runCatching { ShizukuProvider.setServerBinder(appCtx, null) }
            recordServerStopped(appCtx)
            HShizuku.refreshReadiness()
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

    fun setActionMessage(context: Context, message: String?) {
        val current = _uiState.value
        if (current != null) {
            _uiState.value = current.copy(lastActionMessage = message)
        } else {
            refreshNow(context)
        }
    }

    fun isExternalShizukuInstalled(context: Context): Boolean {
        val pm = context.applicationContext.packageManager
        return runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.getPackageInfo(
                    ShizukuApiConstants.LEGACY_SHIZUKU_PACKAGE,
                    PackageManager.PackageInfoFlags.of(0L)
                )
            } else {
                @Suppress("DEPRECATION")
                pm.getPackageInfo(ShizukuApiConstants.LEGACY_SHIZUKU_PACKAGE, 0)
            }
        }.isSuccess
    }

    @Suppress("DEPRECATION")
    fun isExternalShizukuRunning(context: Context): Boolean {
        if (!isExternalShizukuInstalled(context)) return false
        val am = context.applicationContext.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
            ?: return false
        return runCatching {
            am.runningAppProcesses?.any {
                it.processName.startsWith(ShizukuApiConstants.LEGACY_SHIZUKU_PACKAGE)
            } == true
        }.getOrDefault(false)
    }

    /**
     * Evaluates ALL diagnostics strictly live at display time. Never uses hardcoded status strings.
     */
    suspend fun collectLiveDiagnostics(context: Context): SanctumShizukuDiagnostics {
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

        val savedHost = prefs.getString(KEY_ADB_HOST, null)?.takeIf { it.isNotBlank() }
        val savedPort = prefs.getInt(KEY_ADB_PORT, -1)
        val mdnsEndpoint = mdnsDiscovery?.connectEndpoints?.value?.firstOrNull()

        val probeHost = savedHost ?: mdnsEndpoint?.host
        val probePort = if (savedPort > 0) savedPort else (mdnsEndpoint?.port ?: -1)
        val ladbLive = if (!probeHost.isNullOrBlank() && probePort > 0) {
            AdbPairingManager.verifyPortReachable(probeHost, probePort)
        } else false

        if (savedPort > 0 && !ladbLive && !binderAlive) {
            // Clear stale recorded port so Android 11 / Vivo Y20 restarts do not show phantom LADB connection
            prefs.edit { remove(KEY_ADB_PORT) }
        }

        val serverStatusText = if (binderAlive) "Running" else "Off"
        val apiVersionText = when {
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
        val ladbStatusText = if (ladbLive && probeHost != null && probePort > 0) {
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
            else -> "Embedded server"
        }

        val recordedTransport = prefs.getString(KEY_TRANSPORT, null)
        val transportText = when {
            !binderAlive -> "unavailable"
            !recordedTransport.isNullOrBlank() -> recordedTransport
            ladbLive -> "Wireless ADB TLS"
            else -> "Binder IPC"
        }

        // Device fact (Vivo Y20 2021, Android 11 API 30): no phantom-process monitor on API < 31 -> "N/A".
        val processKillerText = if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) {
            "N/A"
        } else {
            val monitorEnabled = runCatching {
                Settings.Global.getInt(appCtx.contentResolver, "settings_enable_monitor_phantom_procs", 1)
            }.getOrDefault(1)
            if (monitorEnabled == 0) "disabled" else "active (Android ${Build.VERSION.SDK_INT})"
        }

        // Device fact (Android 11 / API 30): local network permission prompt does not apply (< API 35).
        val localNetworkText = if (Build.VERSION.SDK_INT < 35) {
            "not required"
        } else {
            "required"
        }

        return SanctumShizukuDiagnostics(
            appLabel = "Sanctum Tower v${BuildConfig.VERSION_NAME}",
            serverRunning = binderAlive,
            serverStatusText = serverStatusText,
            apiVersionText = apiVersionText,
            apiVersionAvailable = binderAlive && versionNum >= 0,
            uidText = uidText,
            uidAvailable = binderAlive && serverUid >= 0,
            permissionText = permissionText,
            permissionGranted = selfGranted,
            ladbConnected = ladbLive,
            ladbStatusText = ladbStatusText,
            startedWithText = startedWithText,
            transportText = transportText,
            processKillerText = processKillerText,
            localNetworkText = localNetworkText,
            starterPackaged = ShizukuStarterSpec.isStarterPackaged(appCtx),
            externalShizukuInstalled = isExternalShizukuInstalled(appCtx),
            externalShizukuRunning = isExternalShizukuRunning(appCtx)
        )
    }
}
