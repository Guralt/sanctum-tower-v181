package com.sanctum.tower.vpn.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.database.ContentObserver
import android.net.ConnectivityManager
import android.net.IpPrefix
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.VpnService
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.provider.Settings
import android.system.Os
import android.system.OsConstants
import android.util.Log
import androidx.annotation.RequiresApi
import androidx.core.app.NotificationCompat
import com.proton.gopenpgp.wgAndroid.SocketProtector
import com.proton.gopenpgp.wgAndroid.WgAndroid
import com.sanctum.tower.BuildConfig
import com.sanctum.tower.R
import com.sanctum.tower.shield.BlocklistManager
import com.sanctum.tower.shield.DnsPacketCodec
import com.sanctum.tower.shield.DnsProxyEndpoint
import com.sanctum.tower.shield.DohProvider
import com.sanctum.tower.shield.LocalDnsProxy
import com.sanctum.tower.shield.PrivateDnsHelper
import com.sanctum.tower.shield.ShieldRuntimeState
import com.sanctum.tower.shield.ShieldUpdateWorker
import com.sanctum.tower.shield.ShieldVault
import com.sanctum.tower.ui.main.MainActivity
import com.sanctum.tower.vpn.api.ServerLatencyProber
import com.sanctum.tower.vpn.engine.BadVpnUdpgwClient
import com.sanctum.tower.vpn.engine.ByeDpiProcessRunner
import com.sanctum.tower.vpn.engine.FuntouchAntiKillController
import com.sanctum.tower.vpn.engine.LocalSocks5Server
import com.sanctum.tower.vpn.engine.MirageSshEngine
import com.sanctum.tower.vpn.engine.SlowDnsAdapter
import com.sanctum.tower.vpn.engine.SlowDnsExperimentalParser
import com.sanctum.tower.vpn.engine.Tun2SocksBridge
import com.sanctum.tower.vpn.engine.TunnelAdapterRegistry
import com.sanctum.tower.vpn.engine.XrayProcessRunner
import com.sanctum.tower.vpn.model.InjectionMode
import com.sanctum.tower.vpn.model.MirageAccessProtocol
import com.sanctum.tower.vpn.model.MirageComponentStatus
import com.sanctum.tower.vpn.model.MirageDiagnosticsState
import com.sanctum.tower.vpn.model.MirageSettings
import com.sanctum.tower.vpn.model.SlowDnsExperimentalConfig
import com.sanctum.tower.vpn.model.SlowDnsMode
import com.sanctum.tower.vpn.model.SlowDnsPreviewConfig
import com.sanctum.tower.vpn.model.SplitTunnelMode
import com.sanctum.tower.vpn.model.SplitTunnelRuleValidator
import com.sanctum.tower.vpn.model.TunnelCoreConfig
import com.sanctum.tower.vpn.model.VpnProtocol
import com.sanctum.tower.vpn.model.VpnRuntimeState
import com.sanctum.tower.vpn.model.VpnSettings
import com.sanctum.tower.vpn.model.VpnTunnelState
import com.sanctum.tower.vpn.model.WireGuardProfile
import com.sanctum.tower.vpn.storage.DesiredVpnSession
import com.sanctum.tower.vpn.storage.VpnVault
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.EOFException
import java.io.FileDescriptor
import java.io.FileInputStream
import java.io.FileOutputStream
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean

class SanctumVpnService : VpnService() {

    companion object {
        const val ACTION_CONNECT = "com.sanctum.tower.vpn.CONNECT"
        const val ACTION_DISCONNECT = "com.sanctum.tower.vpn.DISCONNECT"
        const val ACTION_START_SHIELD = "com.sanctum.tower.shield.START"
        const val ACTION_STOP_SHIELD = "com.sanctum.tower.shield.STOP"
        const val ACTION_REFRESH_SHIELD = "com.sanctum.tower.shield.REFRESH"
        const val ACTION_REAPPLY_SPLIT_TUNNEL = "com.sanctum.tower.vpn.REAPPLY_SPLIT_TUNNEL"
        const val ACTION_RELOAD_XRAY = "com.sanctum.tower.vpn.RELOAD_XRAY"
        const val ACTION_RETRY_BRIDGE = "com.sanctum.tower.shield.RETRY_BRIDGE"
        const val EXTRA_OPEN_MIRAGE = "extra_open_mirage"

        private const val TAG = "SanctumVpnService"
        private const val NOTIFICATION_ID = 202611
        private const val CHANNEL_ID = "mirage_protocol_status_channel"
        private const val LEGACY_CHANNEL_ID = "sanctum_vpn_status_channel"

        private const val DEFAULT_DNS = "10.2.0.1"
        private const val DEFAULT_FALLBACK_PUBLIC_DNS = "1.1.1.1"
        private const val DEFAULT_FALLBACK_SECONDARY_DNS = "1.0.0.1"
        private const val DEFAULT_CLIENT_IP = "10.2.0.2"
        private const val HANDSHAKE_TIMEOUT_MS = 15_000L
        private const val HANDSHAKE_POLL_INTERVAL_MS = 150L
        private const val HANDSHAKE_ERROR_DEBOUNCE_WINDOW_MS = 1_000L
        private const val HANDSHAKE_EARLY_FAIL_NO_RX_MS = 6_000L
        private const val STATS_POLL_INTERVAL_MS = 5_000L
        private const val UPSTREAM_DNS_CACHE_TTL_MS = 30_000L
        private const val DEFERRED_TRACKER_SCAN_DELAY_MS = 12_000L
        private const val DNS_PORT = 53
        private const val MAX_TUN_PACKET_BYTES = 32768
        private const val SLOWDNS_EXP_DNSTT_SSH_TIMEOUT_MS = 12_000
        private const val SLOWDNS_EXP_DIRECT_TIMEOUT_MS = 7_000
        private const val SLOWDNS_EXP_SWEEP_TOTAL_CAP_MS = 300_000L
        private const val SLOWDNS_EXP_MAX_LOG_LINES = 60

        private const val WG_STATE_CLOSED = -1L
        private const val WG_STATE_DISABLED = 0L
        private const val WG_STATE_CONNECTED = 2L
        private const val WG_STATE_ERROR = 3L
        private const val WG_STATE_WAITING_FOR_NETWORK = 4L

        private val _runtimeState = MutableStateFlow(VpnRuntimeState())
        val runtimeState: StateFlow<VpnRuntimeState> = _runtimeState.asStateFlow()

        private val _mirageDiagnostics = MutableStateFlow(MirageDiagnosticsState())
        val mirageDiagnostics: StateFlow<MirageDiagnosticsState> = _mirageDiagnostics.asStateFlow()

        private val _shieldRuntimeState = MutableStateFlow(ShieldRuntimeState())
        val shieldRuntimeState: StateFlow<ShieldRuntimeState> = _shieldRuntimeState.asStateFlow()

        @Volatile
        private var activeServiceRef: SanctumVpnService? = null

        fun protectExternalSocket(socket: Socket): Boolean =
            activeServiceRef?.let { svc ->
                runCatching { svc.protect(socket) }.getOrDefault(false)
            } ?: false

        fun isConnected(): Boolean = _runtimeState.value.state == VpnTunnelState.CONNECTED

        fun isAnySessionActive(): Boolean =
            _runtimeState.value.state == VpnTunnelState.CONNECTED ||
                _runtimeState.value.state == VpnTunnelState.CONNECTING ||
                _shieldRuntimeState.value.isRunning

        fun startService(context: Context) {
            val intent = Intent(context, SanctumVpnService::class.java).apply {
                action = ACTION_CONNECT
            }
            dispatchStart(context, intent)
        }

        fun stopService(context: Context) {
            val intent = Intent(context, SanctumVpnService::class.java).apply {
                action = ACTION_DISCONNECT
            }
            context.startService(intent)
        }

        fun startStandaloneShield(context: Context) {
            val intent = Intent(context, SanctumVpnService::class.java).apply {
                action = ACTION_START_SHIELD
            }
            dispatchStart(context, intent)
        }

        fun stopStandaloneShield(context: Context) {
            val intent = Intent(context, SanctumVpnService::class.java).apply {
                action = ACTION_STOP_SHIELD
            }
            context.startService(intent)
        }

        fun refreshShieldIfActive(context: Context) {
            if (!isAnySessionActive()) return
            val intent = Intent(context, SanctumVpnService::class.java).apply {
                action = ACTION_REFRESH_SHIELD
            }
            context.startService(intent)
        }

        fun reapplySplitTunnelIfActive(context: Context) {
            if (!isAnySessionActive()) return
            val intent = Intent(context, SanctumVpnService::class.java).apply {
                action = ACTION_REAPPLY_SPLIT_TUNNEL
            }
            context.startService(intent)
        }

        fun reloadXrayIfActive(context: Context) {
            val state = _runtimeState.value
            if ((state.state == VpnTunnelState.CONNECTED || state.state == VpnTunnelState.CONNECTING) &&
                state.accessProtocol == MirageAccessProtocol.XRAY
            ) {
                val intent = Intent(context, SanctumVpnService::class.java).apply {
                    action = ACTION_RELOAD_XRAY
                }
                context.startService(intent)
            }
        }

        fun retryBridge(context: Context) {
            val intent = Intent(context, SanctumVpnService::class.java).apply {
                action = ACTION_RETRY_BRIDGE
            }
            dispatchStart(context, intent)
        }

        private fun dispatchStart(context: Context, intent: Intent) {
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    context.startForegroundService(intent)
                } else {
                    context.startService(intent)
                }
            } catch (e: IllegalStateException) {
                Log.w(TAG, "Unable to dispatch foreground VPN start: ${e.message}")
            } catch (e: SecurityException) {
                Log.w(TAG, "Unable to dispatch foreground VPN start: ${e.message}")
            }
        }

        fun restoreDesiredSessionIfInterrupted(context: Context) {
            if (activeServiceRef != null || isAnySessionActive()) return
            if (_runtimeState.value.state != VpnTunnelState.DISCONNECTED) return
            val appCtx = context.applicationContext
            val vpnVault = VpnVault.get(appCtx)
            if (!vpnVault.isDesiredSessionFromCurrentBoot()) return
            if (VpnService.prepare(appCtx) != null) return
            when (vpnVault.getDesiredSessionMode()) {
                DesiredVpnSession.WIREGUARD,
                DesiredVpnSession.BYEDPI,
                DesiredVpnSession.TUNNEL_CORE,
                DesiredVpnSession.SLOWDNS,
                DesiredVpnSession.XRAY -> startService(appCtx)
                DesiredVpnSession.SHIELD_STANDALONE -> {
                    if (ShieldVault.get(appCtx).getMode().isEnabled) {
                        startStandaloneShield(appCtx)
                    }
                }
                DesiredVpnSession.NONE -> Unit
            }
        }

        fun isAnotherVpnActive(context: Context): Boolean {
            if (isAnySessionActive()) return false
            val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
                ?: return false
            val activeNet = cm.activeNetwork ?: return false
            val caps = cm.getNetworkCapabilities(activeNet) ?: return false
            return caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)
        }
    }

    private enum class ActiveTunMode {
        NONE,
        WIREGUARD,
        BYEDPI,
        TUNNEL_CORE,
        SLOWDNS_SSH,
        XRAY,
        SHIELD_STANDALONE
    }

    private fun desiredSessionForAccessProtocol(protocol: MirageAccessProtocol): DesiredVpnSession = when (protocol) {
        MirageAccessProtocol.BYEDPI -> DesiredVpnSession.BYEDPI
        MirageAccessProtocol.TUNNEL_CORE -> DesiredVpnSession.TUNNEL_CORE
        MirageAccessProtocol.SLOWDNS -> DesiredVpnSession.SLOWDNS
        MirageAccessProtocol.XRAY -> DesiredVpnSession.XRAY
        MirageAccessProtocol.WIREGUARD -> DesiredVpnSession.WIREGUARD
    }

    private fun isPrimaryTunMode(mode: ActiveTunMode = activeTunMode): Boolean =
        mode == ActiveTunMode.WIREGUARD ||
            mode == ActiveTunMode.BYEDPI ||
            mode == ActiveTunMode.TUNNEL_CORE ||
            mode == ActiveTunMode.SLOWDNS_SSH ||
            mode == ActiveTunMode.XRAY

    private data class TunnelConnectionIdentity(
        val profileId: String?,
        val profileEndpoint: String?,
        val profilePublicKey: String?,
        val profilePrivateKey: String?,
        val profileInterfaceAddress: String?,
        val profileAllowedIPs: String?,
        val profileDns: String?,
        val selectedCountry: String,
        val effectiveProtocol: VpnProtocol,
        val splitTunnelEnabled: Boolean,
        val splitTunnelMode: SplitTunnelMode,
        val splitTunnelPackages: Set<String>,
        val splitTunnelWhitelist: List<String>,
        val splitTunnelBlocklist: List<String>,
        val lanConnections: Boolean,
        val ipv6Support: Boolean,
        val customDnsEnabled: Boolean,
        val customDnsServers: List<String>,
        val mtu: Int,
        val shieldMode: com.sanctum.tower.shield.ShieldMode
    )

    private data class StandaloneShieldIdentity(
        val shieldMode: com.sanctum.tower.shield.ShieldMode,
        val dohProvider: DohProvider,
        val splitTunnelEnabled: Boolean,
        val splitTunnelMode: SplitTunnelMode,
        val splitTunnelPackages: Set<String>,
        val customDnsEnabled: Boolean,
        val customDnsServers: List<String>,
        val privateDnsMode: String,
        val privateDnsSpecifier: String?
    )

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val teardownLock = Any()
    private val upstreamDnsLock = Any()
    private var connectionJob: Job? = null
    private var handshakeJob: Job? = null
    private var statsJob: Job? = null
    private var bridgeOutJob: Job? = null
    private var bridgeInJob: Job? = null
    private var statsNotifJob: Job? = null
    private var shieldRefreshJob: Job? = null
    private var deferredTrackerScanJob: Job? = null
    private var mirageStatsWatchJob: Job? = null
    private var mirageAutoPingJob: Job? = null

    private var tunnelFd: ParcelFileDescriptor? = null
    private var bridgeProxyFd: ParcelFileDescriptor? = null
    @Volatile private var tunnelHandle: Int = -1
    @Volatile private var activeTunMode: ActiveTunMode = ActiveTunMode.NONE
    @Volatile private var wireGuardWithShieldProxy: Boolean = false
    @Volatile private var activeConnectionIdentity: TunnelConnectionIdentity? = null
    @Volatile private var activeMirageSettings: MirageSettings? = null
    @Volatile private var activeStandaloneIdentity: StandaloneShieldIdentity? = null
    @Volatile private var lastKnownHandshakeSec: Long = 0L
    @Volatile private var lastKnownHandshakeNsec: Long = 0L
    @Volatile private var lastKnownRxBytes: Long = 0L
    @Volatile private var connectionAttemptSeq: Long = 0L
    private var lastStatsNotifMs: Long = 0L
    private var lastNotifRunning: Boolean = false
    private var lastNotifError: String? = null
    private var connectStartTimeMs: Long = 0L
    private var consecutiveHandshakeMisses: Int = 0

    private var cachedUpstreamDnsList: List<InetAddress>? = null
    private var cachedUpstreamCustomKey: String? = null
    private var cachedUpstreamNetworkKey: String? = null
    private var cachedUpstreamAtElapsedMs: Long = 0L

    private var lastFastestImportedProfile: WireGuardProfile? = null
    private var lastFastestImportedProfileTimeMs: Long = 0L
    private var lastFastestImportedProfilePoolIds: Set<String> = emptySet()

    private lateinit var vault: VpnVault
    private lateinit var shieldVault: ShieldVault
    private lateinit var localDnsProxy: LocalDnsProxy
    private lateinit var antiKillController: FuntouchAntiKillController
    private lateinit var byeDpiRunner: ByeDpiProcessRunner
    private lateinit var slowDnsAdapter: SlowDnsAdapter
    private lateinit var xrayRunner: XrayProcessRunner
    private lateinit var mirageSshEngine: MirageSshEngine
    private val xrayReloadInFlight = java.util.concurrent.atomic.AtomicInteger(0)
    private var xrayReloadJob: Job? = null
    private val udpgwClient = BadVpnUdpgwClient()
    @Volatile private var localSocks5Server: LocalSocks5Server? = null
    private var privateDnsObserver: ContentObserver? = null
    private var networkCallback: ConnectivityManager.NetworkCallback? = null

    override fun onCreate() {
        super.onCreate()
        activeServiceRef = this
        vault = VpnVault.get(this)
        shieldVault = ShieldVault.get(this)
        localDnsProxy = LocalDnsProxy(this)
        antiKillController = FuntouchAntiKillController(this)
        byeDpiRunner = ByeDpiProcessRunner(this)
        slowDnsAdapter = TunnelAdapterRegistry.slowDns(this)
        xrayRunner = XrayProcessRunner(this)
        mirageSshEngine = MirageSshEngine(this)
        createNotificationChannel()
        registerPrivateDnsObserver()
        registerNetworkCallback()
        com.sanctum.tower.frulink.network.FruLinkManager.attachVpnService(this)
        serviceScope.launch(Dispatchers.IO) {
            BlocklistManager.get(applicationContext).ensureLoaded()
        }

        serviceScope.launch {
            localDnsProxy.runtimeState.collect { state ->
                _shieldRuntimeState.value = state
                if (activeTunMode == ActiveTunMode.SHIELD_STANDALONE &&
                    (state.isRunning != lastNotifRunning || state.errorMessage != lastNotifError)
                ) {
                    lastNotifRunning = state.isRunning
                    lastNotifError = state.errorMessage
                    if (state.isRunning) {
                        updateNotification()
                    }
                }
            }
        }

        serviceScope.launch {
            shieldVault.stats.collect {
                if (activeTunMode == ActiveTunMode.SHIELD_STANDALONE) {
                    val now = SystemClock.elapsedRealtime()
                    val elapsed = now - lastStatsNotifMs
                    if (elapsed >= STATS_POLL_INTERVAL_MS) {
                        statsNotifJob?.cancel()
                        lastStatsNotifMs = now
                        updateNotification()
                    } else {
                        statsNotifJob?.cancel()
                        statsNotifJob = serviceScope.launch {
                            delay((STATS_POLL_INTERVAL_MS - elapsed).coerceAtLeast(100L))
                            if (activeTunMode == ActiveTunMode.SHIELD_STANDALONE) {
                                lastStatsNotifMs = SystemClock.elapsedRealtime()
                                updateNotification()
                            }
                        }
                    }
                }
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_CONNECT -> {
                val mirageSettings = vault.getMirageSettings()
                val desiredMode = desiredSessionForAccessProtocol(mirageSettings.accessProtocol)
                vault.setDesiredSessionMode(desiredMode)
                if (!startForegroundNotification()) {
                    postReconnectNotification(desiredMode)
                    stopSelf()
                    return START_NOT_STICKY
                }
                if (!isPrimarySessionActiveOrConnecting(mirageSettings)) {
                    connectConfiguredTunnel(mirageSettings)
                } else {
                    updateNotification()
                }
                return START_STICKY
            }

            ACTION_DISCONNECT -> {
                disconnectPrimaryTunnelOnly()
                if (shieldVault.getMode().isEnabled && VpnService.prepare(this) == null) {
                    vault.setDesiredSessionMode(DesiredVpnSession.SHIELD_STANDALONE)
                    if (!startForegroundNotification()) {
                        postReconnectNotification(DesiredVpnSession.SHIELD_STANDALONE)
                        stopSelf()
                        return START_NOT_STICKY
                    }
                    startStandaloneShieldInternal()
                    return START_STICKY
                }
                vault.setDesiredSessionMode(DesiredVpnSession.NONE)
                stopSelf()
                return START_NOT_STICKY
            }

            ACTION_STOP_SHIELD -> {
                if (intent.getBooleanExtra("disable_mode", false)) {
                    shieldVault.setMode(com.sanctum.tower.shield.ShieldMode.OFF)
                    ShieldUpdateWorker.syncSchedule(this)
                }
                val stoppedStandalone = synchronized(teardownLock) {
                    if (activeTunMode == ActiveTunMode.SHIELD_STANDALONE) {
                        shieldRefreshJob?.cancel()
                        shieldRefreshJob = null
                        connectionAttemptSeq++
                        activeStandaloneIdentity = null
                        connectionJob?.cancel()
                        connectionJob = null
                        vault.setDesiredSessionMode(DesiredVpnSession.NONE)
                        teardownTunnelResources()
                        true
                    } else {
                        false
                    }
                }
                if (stoppedStandalone) {
                    _shieldRuntimeState.value = ShieldRuntimeState()
                    stopSelf()
                    return START_NOT_STICKY
                } else if (activeTunMode == ActiveTunMode.NONE) {
                    vault.setDesiredSessionMode(DesiredVpnSession.NONE)
                    _shieldRuntimeState.value = ShieldRuntimeState()
                    stopSelf()
                    return START_NOT_STICKY
                }
                return START_STICKY
            }

            ACTION_START_SHIELD -> {
                val isWireGuardConnecting =
                    connectionJob?.isActive == true && _runtimeState.value.state == VpnTunnelState.CONNECTING
                if (activeTunMode == ActiveTunMode.WIREGUARD || isWireGuardConnecting) {
                    vault.setDesiredSessionMode(DesiredVpnSession.WIREGUARD)
                    if (!startForegroundNotification()) {
                        postReconnectNotification(DesiredVpnSession.WIREGUARD)
                        stopSelf()
                        return START_NOT_STICKY
                    }
                    val desiredIdentity = buildDesiredConnectionIdentity()
                    if (isWireGuardSessionActiveOrConnecting(desiredIdentity)) {
                        refreshShieldForLiveWireGuard(desiredIdentity)
                    } else {
                        connectTunnel()
                    }
                    return START_STICKY
                }
                vault.setDesiredSessionMode(DesiredVpnSession.SHIELD_STANDALONE)
                if (!startForegroundNotification()) {
                    postReconnectNotification(DesiredVpnSession.SHIELD_STANDALONE)
                    stopSelf()
                    return START_NOT_STICKY
                }
                val desiredStandalone = buildDesiredStandaloneIdentity()
                if (isStandaloneShieldActiveOrStarting(desiredStandalone)) {
                    refreshLiveStandaloneShield(desiredStandalone)
                } else {
                    startStandaloneShieldInternal()
                }
                return START_STICKY
            }

            ACTION_REFRESH_SHIELD -> {
                val pDns = PrivateDnsHelper.getInfo(this)
                localDnsProxy.setPrivateDnsInfo(pDns.mode, pDns.specifier)
                val shieldOn = shieldVault.getMode().isEnabled
                val isWireGuardConnecting =
                    connectionJob?.isActive == true && _runtimeState.value.state == VpnTunnelState.CONNECTING
                when {
                    activeTunMode == ActiveTunMode.WIREGUARD || isWireGuardConnecting -> {
                        vault.setDesiredSessionMode(DesiredVpnSession.WIREGUARD)
                        if (!startForegroundNotification()) {
                            postReconnectNotification(DesiredVpnSession.WIREGUARD)
                            stopSelf()
                            return START_NOT_STICKY
                        }
                        val desiredIdentity = buildDesiredConnectionIdentity()
                        if (isWireGuardSessionActiveOrConnecting(desiredIdentity)) {
                            refreshShieldForLiveWireGuard(desiredIdentity)
                        } else {
                            connectTunnel()
                        }
                    }
                    activeTunMode == ActiveTunMode.SHIELD_STANDALONE -> {
                        if (!shieldOn) {
                            synchronized(teardownLock) {
                                shieldRefreshJob?.cancel()
                                shieldRefreshJob = null
                                connectionAttemptSeq++
                                activeStandaloneIdentity = null
                                connectionJob?.cancel()
                                connectionJob = null
                                vault.setDesiredSessionMode(DesiredVpnSession.NONE)
                                teardownTunnelResources()
                            }
                            _shieldRuntimeState.value = ShieldRuntimeState()
                            stopSelf()
                            return START_NOT_STICKY
                        }
                        vault.setDesiredSessionMode(DesiredVpnSession.SHIELD_STANDALONE)
                        if (!startForegroundNotification()) {
                            postReconnectNotification(DesiredVpnSession.SHIELD_STANDALONE)
                            stopSelf()
                            return START_NOT_STICKY
                        }
                        val desiredStandalone = buildDesiredStandaloneIdentity(pDns = pDns)
                        if (isStandaloneShieldActiveOrStarting(desiredStandalone)) {
                            refreshLiveStandaloneShield(desiredStandalone)
                        } else {
                            startStandaloneShieldInternal()
                        }
                    }
                    else -> {
                        if (shieldOn && VpnService.prepare(this) == null) {
                            vault.setDesiredSessionMode(DesiredVpnSession.SHIELD_STANDALONE)
                            if (!startForegroundNotification()) {
                                postReconnectNotification(DesiredVpnSession.SHIELD_STANDALONE)
                                stopSelf()
                                return START_NOT_STICKY
                            }
                            startStandaloneShieldInternal()
                        } else {
                            vault.setDesiredSessionMode(DesiredVpnSession.NONE)
                            stopSelf()
                            return START_NOT_STICKY
                        }
                    }
                }
                return START_STICKY
            }

            ACTION_REAPPLY_SPLIT_TUNNEL -> {
                val isPrimaryConnecting =
                    connectionJob?.isActive == true && _runtimeState.value.state == VpnTunnelState.CONNECTING
                when {
                    activeTunMode == ActiveTunMode.BYEDPI ||
                        activeTunMode == ActiveTunMode.TUNNEL_CORE ||
                        activeTunMode == ActiveTunMode.SLOWDNS_SSH ||
                        activeTunMode == ActiveTunMode.XRAY -> {
                        val mirageSettings = vault.getMirageSettings()
                        val desiredMode = desiredSessionForAccessProtocol(mirageSettings.accessProtocol)
                        vault.setDesiredSessionMode(desiredMode)
                        if (!startForegroundNotification()) {
                            postReconnectNotification(desiredMode)
                            stopSelf()
                            return START_NOT_STICKY
                        }
                        connectConfiguredTunnel(
                            mirageSettings = mirageSettings,
                            forceReconnect = true,
                            initialStatusNote = getString(R.string.vpn_applying_split_tunnel)
                        )
                    }
                    activeTunMode == ActiveTunMode.WIREGUARD || isPrimaryConnecting -> {
                        val mirageSettings = vault.getMirageSettings()
                        val desiredMode = desiredSessionForAccessProtocol(mirageSettings.accessProtocol)
                        vault.setDesiredSessionMode(desiredMode)
                        if (!startForegroundNotification()) {
                            postReconnectNotification(desiredMode)
                            stopSelf()
                            return START_NOT_STICKY
                        }
                        if (!isPrimarySessionActiveOrConnecting(mirageSettings)) {
                            connectConfiguredTunnel(
                                mirageSettings = mirageSettings,
                                initialStatusNote = getString(R.string.vpn_applying_split_tunnel)
                            )
                        }
                    }
                    activeTunMode == ActiveTunMode.SHIELD_STANDALONE -> {
                        if (shieldVault.getMode().isEnabled) {
                            vault.setDesiredSessionMode(DesiredVpnSession.SHIELD_STANDALONE)
                            if (!startForegroundNotification()) {
                                postReconnectNotification(DesiredVpnSession.SHIELD_STANDALONE)
                                stopSelf()
                                return START_NOT_STICKY
                            }
                            val desiredStandalone = buildDesiredStandaloneIdentity()
                            if (!isStandaloneShieldActiveOrStarting(desiredStandalone)) {
                                startStandaloneShieldInternal()
                            }
                        }
                    }
                    else -> {
                        if (vault.getDesiredSessionMode() == DesiredVpnSession.NONE) {
                            stopSelf()
                            return START_NOT_STICKY
                        }
                    }
                }
                return START_STICKY
            }

            ACTION_RELOAD_XRAY -> {
                val mirageSettings = vault.getMirageSettings()
                if (mirageSettings.accessProtocol != MirageAccessProtocol.XRAY) {
                    return START_STICKY
                }
                if (connectionJob?.isActive == true && _runtimeState.value.state == VpnTunnelState.CONNECTING) {
                    connectXrayTunnel(mirageSettings = mirageSettings, forceReconnect = true)
                    return START_STICKY
                }
                if (activeTunMode == ActiveTunMode.XRAY &&
                    _runtimeState.value.state == VpnTunnelState.CONNECTED &&
                    Tun2SocksBridge.isRunning()
                ) {
                    reloadXraySubprocessSilently(mirageSettings)
                }
                return START_STICKY
            }

            ACTION_RETRY_BRIDGE -> {
                vault.clearBridgeUnsupported()
                val isWireGuardConnecting =
                    connectionJob?.isActive == true && _runtimeState.value.state == VpnTunnelState.CONNECTING
                if (activeTunMode == ActiveTunMode.WIREGUARD || isWireGuardConnecting) {
                    vault.setDesiredSessionMode(DesiredVpnSession.WIREGUARD)
                    if (!startForegroundNotification()) {
                        postReconnectNotification(DesiredVpnSession.WIREGUARD)
                        stopSelf()
                        return START_NOT_STICKY
                    }
                    connectTunnel(forceReconnect = true)
                    return START_STICKY
                }
                if (activeTunMode == ActiveTunMode.NONE) {
                    stopSelf()
                    return START_NOT_STICKY
                }
                return START_STICKY
            }

            null, VpnService.SERVICE_INTERFACE -> {
                if (VpnService.prepare(this) != null) {
                    vault.setDesiredSessionMode(DesiredVpnSession.NONE)
                    stopSelf()
                    return START_NOT_STICKY
                }
                when (val desired = vault.getDesiredSessionMode()) {
                    DesiredVpnSession.WIREGUARD,
                    DesiredVpnSession.BYEDPI,
                    DesiredVpnSession.TUNNEL_CORE,
                    DesiredVpnSession.SLOWDNS,
                    DesiredVpnSession.XRAY -> {
                        val mirageSettings = vault.getMirageSettings()
                        if (!startForegroundNotification()) {
                            postReconnectNotification(desired)
                            stopSelf()
                            return START_NOT_STICKY
                        }
                        if (!isPrimarySessionActiveOrConnecting(mirageSettings)) {
                            connectConfiguredTunnel(mirageSettings)
                        } else {
                            updateNotification()
                        }
                        return START_STICKY
                    }
                    DesiredVpnSession.SHIELD_STANDALONE -> {
                        if (shieldVault.getMode().isEnabled) {
                            if (!startForegroundNotification()) {
                                postReconnectNotification(DesiredVpnSession.SHIELD_STANDALONE)
                                stopSelf()
                                return START_NOT_STICKY
                            }
                            val desiredStandalone = buildDesiredStandaloneIdentity()
                            val shieldJob = if (!isStandaloneShieldActiveOrStarting(desiredStandalone)) {
                                startStandaloneShieldInternal()
                                connectionJob
                            } else {
                                updateNotification()
                                null
                            }
                            val settings = vault.getSettings()
                            val hasProfile = !settings.selectedProfileId.isNullOrBlank() ||
                                vault.getProfiles().isNotEmpty()
                            if (intent?.action == VpnService.SERVICE_INTERFACE && hasProfile) {
                                vault.setDesiredSessionMode(DesiredVpnSession.WIREGUARD)
                                if (shieldJob != null) {
                                    serviceScope.launch {
                                        shieldJob.join()
                                        if (vault.getDesiredSessionMode() == DesiredVpnSession.WIREGUARD) {
                                            connectTunnel()
                                        }
                                    }
                                } else {
                                    connectTunnel()
                                }
                            }
                            return START_STICKY
                        }
                        vault.setDesiredSessionMode(DesiredVpnSession.NONE)
                        stopSelf()
                        return START_NOT_STICKY
                    }
                    DesiredVpnSession.NONE -> {
                        if (intent?.action == VpnService.SERVICE_INTERFACE) {
                            val mirageSettings = vault.getMirageSettings()
                            val mode = if (shieldVault.getMode().isEnabled &&
                                mirageSettings.accessProtocol == MirageAccessProtocol.WIREGUARD &&
                                vault.getSettings().selectedProfileId.isNullOrBlank()
                            ) {
                                DesiredVpnSession.SHIELD_STANDALONE
                            } else {
                                desiredSessionForAccessProtocol(mirageSettings.accessProtocol)
                            }
                            vault.setDesiredSessionMode(mode)
                            if (!startForegroundNotification()) {
                                postReconnectNotification(mode)
                                stopSelf()
                                return START_NOT_STICKY
                            }
                            if (mode == DesiredVpnSession.SHIELD_STANDALONE) {
                                startStandaloneShieldInternal()
                            } else {
                                connectConfiguredTunnel(mirageSettings)
                            }
                            return START_STICKY
                        }
                        stopSelf()
                        return START_NOT_STICKY
                    }
                }
            }

            else -> {
                val mirageSettings = vault.getMirageSettings()
                val desiredMode = desiredSessionForAccessProtocol(mirageSettings.accessProtocol)
                vault.setDesiredSessionMode(desiredMode)
                if (!startForegroundNotification()) {
                    postReconnectNotification(desiredMode)
                    stopSelf()
                    return START_NOT_STICKY
                }
                if (!isPrimarySessionActiveOrConnecting(mirageSettings)) {
                    connectConfiguredTunnel(mirageSettings)
                } else {
                    updateNotification()
                }
                return START_STICKY
            }
        }
    }

    private fun startForegroundNotification(): Boolean {
        val notif = buildNotification(_runtimeState.value)
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                startForeground(NOTIFICATION_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
            } else {
                startForeground(NOTIFICATION_ID, notif)
            }
            true
        } catch (e: IllegalStateException) {
            Log.w(TAG, "Unable to promote SanctumVpnService to foreground: ${e.message}")
            false
        } catch (e: SecurityException) {
            Log.w(TAG, "Unable to promote SanctumVpnService to foreground: ${e.message}")
            false
        }
    }

    private fun postReconnectNotification(desiredMode: DesiredVpnSession) {
        if (desiredMode == DesiredVpnSession.NONE) return
        val openIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
            putExtra(EXTRA_OPEN_MIRAGE, true)
        }
        val openPendingIntent = PendingIntent.getActivity(
            this,
            0,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val reconnectIntent = Intent(this, SanctumVpnService::class.java).apply {
            action = if (desiredMode == DesiredVpnSession.SHIELD_STANDALONE) {
                ACTION_START_SHIELD
            } else {
                ACTION_CONNECT
            }
        }
        val reconnectPendingIntent = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            PendingIntent.getForegroundService(
                this,
                3,
                reconnectIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
        } else {
            PendingIntent.getService(
                this,
                3,
                reconnectIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
        }
        val notif = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_tower)
            .setContentTitle(getString(R.string.vpn_notif_title_interrupted))
            .setContentText(getString(R.string.vpn_notif_body_interrupted))
            .setContentIntent(openPendingIntent)
            .setAutoCancel(true)
            .addAction(
                R.drawable.ic_outline_shield,
                getString(R.string.vpn_notif_reconnect),
                reconnectPendingIntent
            )
            .build()
        val nm = getSystemService(NotificationManager::class.java)
        runCatching { nm?.notify(NOTIFICATION_ID, notif) }
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(NotificationManager::class.java)
            nm?.deleteNotificationChannel(LEGACY_CHANNEL_ID)
            val channel = NotificationChannel(
                CHANNEL_ID,
                getString(R.string.vpn_notif_channel_name),
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = getString(R.string.vpn_notif_channel_desc)
                setShowBadge(false)
            }
            nm?.createNotificationChannel(channel)
        }
    }

    private fun buildNotification(state: VpnRuntimeState): Notification {
        val openIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP
            putExtra(EXTRA_OPEN_MIRAGE, true)
        }
        val openPendingIntent = PendingIntent.getActivity(
            this,
            0,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        if (activeTunMode == ActiveTunMode.SHIELD_STANDALONE ||
            (state.state == VpnTunnelState.DISCONNECTED && _shieldRuntimeState.value.isRunning)
        ) {
            val stats = shieldVault.getStats()
            val stopShieldIntent = Intent(this, SanctumVpnService::class.java).apply {
                action = ACTION_STOP_SHIELD
                putExtra("disable_mode", true)
            }
            val stopShieldPending = PendingIntent.getService(
                this,
                2,
                stopShieldIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            return NotificationCompat.Builder(this, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_outline_shield)
                .setContentTitle(getString(R.string.shield_notif_title_active))
                .setContentText(
                    getString(R.string.shield_notif_body_stats, stats.todayBlocked, stats.totalBlocked)
                )
                .setContentIntent(openPendingIntent)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .addAction(
                    R.drawable.ic_outline_shield,
                    getString(R.string.shield_notif_turn_off),
                    stopShieldPending
                )
                .build()
        }

        val disconnectIntent = Intent(this, SanctumVpnService::class.java).apply {
            action = ACTION_DISCONNECT
        }
        val disconnectPendingIntent = PendingIntent.getService(
            this,
            1,
            disconnectIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val title = when (state.state) {
            VpnTunnelState.CONNECTED -> getString(R.string.vpn_notif_title_connected)
            VpnTunnelState.CONNECTING -> getString(R.string.vpn_notif_title_connecting)
            else -> getString(R.string.title_vpn)
        }

        val serverDisplay = state.serverName ?: state.countryName ?: "Mirage"
        val body = getString(
            R.string.vpn_notif_body_stats,
            serverDisplay,
            formatBytes(state.bytesRx),
            formatBytes(state.bytesTx)
        )

        val builder = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_tower)
            .setContentTitle(title)
            .setContentText(body)
            .setContentIntent(openPendingIntent)
            .setOngoing(state.state == VpnTunnelState.CONNECTED || state.state == VpnTunnelState.CONNECTING)
            .setOnlyAlertOnce(true)

        if (state.state == VpnTunnelState.CONNECTED) {
            builder.addAction(
                R.drawable.ic_outline_shield,
                getString(R.string.vpn_notif_disconnect),
                disconnectPendingIntent
            )
        }

        return builder.build()
    }

    private fun resolveEffectiveProtocol(settings: VpnSettings): VpnProtocol =
        if (!settings.protonProtocolsBeta &&
            (settings.protocol == VpnProtocol.SMART || settings.protocol == VpnProtocol.STEALTH)
        ) {
            VpnProtocol.WIREGUARD_UDP
        } else {
            settings.protocol
        }

    private fun buildDesiredConnectionIdentity(
        settings: VpnSettings = vault.getSettings(),
        shieldMode: com.sanctum.tower.shield.ShieldMode = shieldVault.getMode()
    ): TunnelConnectionIdentity {
        val selectedProfileId = settings.selectedProfileId
        val profile = if (!selectedProfileId.isNullOrBlank()) {
            vault.getProfiles().find { it.id == selectedProfileId }
        } else null
        return TunnelConnectionIdentity(
            profileId = profile?.id,
            profileEndpoint = profile?.endpoint?.trim(),
            profilePublicKey = profile?.publicKey,
            profilePrivateKey = profile?.privateKey,
            profileInterfaceAddress = profile?.interfaceAddress,
            profileAllowedIPs = profile?.allowedIPs,
            profileDns = profile?.dns,
            selectedCountry = settings.selectedCountry,
            effectiveProtocol = resolveEffectiveProtocol(settings),
            splitTunnelEnabled = settings.splitTunnelEnabled,
            splitTunnelMode = settings.splitTunnelMode,
            splitTunnelPackages = settings.splitTunnelPackages,
            splitTunnelWhitelist = settings.splitTunnelWhitelist,
            splitTunnelBlocklist = settings.splitTunnelBlocklist,
            lanConnections = settings.lanConnections,
            ipv6Support = settings.ipv6Support,
            customDnsEnabled = settings.customDnsEnabled,
            customDnsServers = settings.customDnsServers,
            mtu = if (settings.mtu == VpnSettings.ALT_MTU) VpnSettings.ALT_MTU else VpnSettings.DEFAULT_MTU,
            shieldMode = shieldMode
        )
    }

    private fun buildDesiredStandaloneIdentity(
        settings: VpnSettings = vault.getSettings(),
        shieldMode: com.sanctum.tower.shield.ShieldMode = shieldVault.getMode(),
        pDns: com.sanctum.tower.shield.PrivateDnsInfo = PrivateDnsHelper.getInfo(this)
    ): StandaloneShieldIdentity = StandaloneShieldIdentity(
        shieldMode = shieldMode,
        dohProvider = shieldVault.getDohProvider(),
        splitTunnelEnabled = settings.splitTunnelEnabled,
        splitTunnelMode = settings.splitTunnelMode,
        splitTunnelPackages = settings.splitTunnelPackages,
        customDnsEnabled = settings.customDnsEnabled,
        customDnsServers = settings.customDnsServers,
        privateDnsMode = pDns.mode,
        privateDnsSpecifier = pDns.specifier
    )

    private fun isWireGuardSessionActiveOrConnecting(desiredIdentity: TunnelConnectionIdentity): Boolean {
        if (activeConnectionIdentity != desiredIdentity) return false
        val runtime = _runtimeState.value.state
        return when {
            connectionJob?.isActive == true && runtime == VpnTunnelState.CONNECTING -> true
            activeTunMode == ActiveTunMode.WIREGUARD &&
                tunnelHandle >= 0 &&
                runtime == VpnTunnelState.CONNECTED -> true
            else -> false
        }
    }

    private fun isPrimarySessionActiveOrConnecting(mirageSettings: MirageSettings): Boolean = when (mirageSettings.accessProtocol) {
        MirageAccessProtocol.WIREGUARD -> isWireGuardSessionActiveOrConnecting(buildDesiredConnectionIdentity())
        MirageAccessProtocol.BYEDPI -> {
            val runtime = _runtimeState.value.state
            activeMirageSettings == mirageSettings &&
                ((connectionJob?.isActive == true && runtime == VpnTunnelState.CONNECTING) ||
                    (activeTunMode == ActiveTunMode.BYEDPI && runtime == VpnTunnelState.CONNECTED && byeDpiRunner.isAlive))
        }
        MirageAccessProtocol.TUNNEL_CORE -> {
            val runtime = _runtimeState.value.state
            activeMirageSettings == mirageSettings &&
                ((connectionJob?.isActive == true && runtime == VpnTunnelState.CONNECTING) ||
                    (activeTunMode == ActiveTunMode.TUNNEL_CORE && runtime == VpnTunnelState.CONNECTED && mirageSshEngine.isConnected))
        }
        MirageAccessProtocol.SLOWDNS -> {
            val runtime = _runtimeState.value.state
            activeMirageSettings == mirageSettings &&
                ((connectionJob?.isActive == true && runtime == VpnTunnelState.CONNECTING) ||
                    (runtime == VpnTunnelState.CONNECTED &&
                        ((activeTunMode == ActiveTunMode.SLOWDNS_SSH &&
                            slowDnsAdapter.isAlive &&
                            mirageSshEngine.isConnected) ||
                            (activeTunMode == ActiveTunMode.TUNNEL_CORE &&
                                mirageSshEngine.isConnected))))
        }
        MirageAccessProtocol.XRAY -> {
            val runtime = _runtimeState.value.state
            activeMirageSettings == mirageSettings &&
                ((connectionJob?.isActive == true && runtime == VpnTunnelState.CONNECTING) ||
                    (activeTunMode == ActiveTunMode.XRAY &&
                        runtime == VpnTunnelState.CONNECTED &&
                        xrayRunner.isAlive))
        }
    }

    private fun isStandaloneShieldActiveOrStarting(desiredIdentity: StandaloneShieldIdentity): Boolean {
        if (activeStandaloneIdentity != desiredIdentity) return false
        return when {
            connectionJob?.isActive == true -> true
            activeTunMode == ActiveTunMode.SHIELD_STANDALONE &&
                tunnelFd != null &&
                _shieldRuntimeState.value.isRunning -> true
            else -> false
        }
    }

    private fun refreshShieldForLiveWireGuard(desiredIdentity: TunnelConnectionIdentity) {
        shieldRefreshJob?.cancel()
        shieldRefreshJob = serviceScope.launch(Dispatchers.IO) {
            val blocklistManager = BlocklistManager.get(applicationContext)
            blocklistManager.ensureLoaded()
            blocklistManager.reloadAllowlistOnly()

            // Guard: never call connectTunnel(forceReconnect = true) if a connection job is active (regardless of state)
            if (connectionJob?.isActive == true) {
                withContext(Dispatchers.Main) { updateNotification() }
                return@launch
            }

            val handle = tunnelHandle
            if (activeTunMode != ActiveTunMode.WIREGUARD || handle < 0) {
                withContext(Dispatchers.Main) {
                    if (connectionJob?.isActive != true &&
                        activeConnectionIdentity == desiredIdentity &&
                        vault.getDesiredSessionMode() == DesiredVpnSession.WIREGUARD
                    ) {
                        connectTunnel(forceReconnect = true)
                    }
                }
                return@launch
            }

            val rawConfig = runCatching { WgAndroid.wgGetConfig(handle) }.getOrNull()
            if (rawConfig.isNullOrBlank()) {
                withContext(Dispatchers.Main) {
                    if (connectionJob?.isActive != true &&
                        tunnelHandle == handle &&
                        vault.getDesiredSessionMode() == DesiredVpnSession.WIREGUARD
                    ) {
                        connectTunnel(forceReconnect = true)
                    }
                }
                return@launch
            }

            val stats = parseUapiStats(rawConfig)
            val wgState = runCatching { WgAndroid.wgGetState(handle) }.getOrDefault(WG_STATE_CLOSED)
            val rxAdvanced = stats.rxBytes > lastKnownRxBytes
            if (stats.hasHandshakeTimestamp || wgState == WG_STATE_CONNECTED || rxAdvanced) {
                consecutiveHandshakeMisses = 0
                lastKnownHandshakeSec = maxOf(lastKnownHandshakeSec, stats.lastHandshakeSec)
                lastKnownHandshakeNsec = maxOf(lastKnownHandshakeNsec, stats.lastHandshakeNsec)
                lastKnownRxBytes = maxOf(lastKnownRxBytes, stats.rxBytes)
            } else if (lastKnownHandshakeSec > 0L || lastKnownHandshakeNsec > 0L) {
                val elapsedSinceConnect = SystemClock.elapsedRealtime() - connectStartTimeMs
                if (elapsedSinceConnect < HANDSHAKE_TIMEOUT_MS) {
                    // Within 15-second grace period after connect starts, do not treat as handshake loss
                    return@launch
                }
                // Treat lastHandshakeSec == 0 as unknown on first miss and wait one more poll before reconnecting
                consecutiveHandshakeMisses++
                if (consecutiveHandshakeMisses >= 2) {
                    withContext(Dispatchers.Main) {
                        if (connectionJob?.isActive != true &&
                            tunnelHandle == handle &&
                            vault.getDesiredSessionMode() == DesiredVpnSession.WIREGUARD
                        ) {
                            consecutiveHandshakeMisses = 0
                            connectTunnel(forceReconnect = true)
                        }
                    }
                    return@launch
                }
            }

            val shieldMode = shieldVault.getMode()
            val proxyState = _shieldRuntimeState.value
            if (shieldMode.isEnabled &&
                wireGuardWithShieldProxy &&
                proxyState.usingLoopback &&
                !proxyState.isRunning
            ) {
                val endpoint = localDnsProxy.prepareEndpoint()
                if (endpoint.isLoopback) {
                    localDnsProxy.startLoopbackProxy(
                        scope = serviceScope,
                        isStandalone = false,
                        upstreamResolver = { resolveUpstreamDns(vault.getSettings()) },
                        protectUdp = { sock -> protect(sock) },
                        protectTcp = { sock -> protect(sock) },
                        upstreamsResolver = { resolveUpstreamDnsList(vault.getSettings()) }
                    )
                }
            }

            withContext(Dispatchers.Main) {
                updateNotification()
            }
        }
    }

    private fun refreshLiveStandaloneShield(desiredIdentity: StandaloneShieldIdentity) {
        shieldRefreshJob?.cancel()
        shieldRefreshJob = serviceScope.launch(Dispatchers.IO) {
            val blocklistManager = BlocklistManager.get(applicationContext)
            blocklistManager.ensureLoaded()
            blocklistManager.reloadAllowlistOnly()

            if (connectionJob?.isActive == true) {
                withContext(Dispatchers.Main) { updateNotification() }
                return@launch
            }

            val isDead = activeTunMode != ActiveTunMode.SHIELD_STANDALONE ||
                tunnelFd == null ||
                !_shieldRuntimeState.value.isRunning

            if (isDead) {
                withContext(Dispatchers.Main) {
                    if (activeStandaloneIdentity == desiredIdentity &&
                        vault.getDesiredSessionMode() == DesiredVpnSession.SHIELD_STANDALONE &&
                        shieldVault.getMode().isEnabled
                    ) {
                        startStandaloneShieldInternal(forceRestart = true)
                    }
                }
                return@launch
            }

            withContext(Dispatchers.Main) {
                updateNotification()
            }
        }
    }

    private fun triggerDeferredInAppTrackerScanIfNeeded() {
        if (!shieldVault.getMode().isEnabled) return
        deferredTrackerScanJob?.cancel()
        deferredTrackerScanJob = serviceScope.launch {
            delay(DEFERRED_TRACKER_SCAN_DELAY_MS)
            if (!isActive || !isAnySessionActive() || !shieldVault.getMode().isEnabled) return@launch
            val blocklistManager = BlocklistManager.get(applicationContext)
            val summary = blocklistManager.inAppSummary.value
            if (summary.lastScannedMs <= 0L && !summary.isScanning) {
                blocklistManager.refreshInAppTrackersAsync(serviceScope)
            }
        }
    }

    private fun startStandaloneShieldInternal(forceRestart: Boolean = false) {
        val desiredIdentity = buildDesiredStandaloneIdentity()
        if (!forceRestart && isStandaloneShieldActiveOrStarting(desiredIdentity)) {
            updateNotification()
            return
        }

        shieldRefreshJob?.cancel()
        shieldRefreshJob = null
        val previousConnectionJob = connectionJob
        previousConnectionJob?.cancel()
        val attemptToken = ++connectionAttemptSeq
        activeConnectionIdentity = null
        activeStandaloneIdentity = desiredIdentity

        connectionJob = serviceScope.launch {
            try {
                withContext(Dispatchers.IO) {
                    previousConnectionJob?.join()
                    val blocklistManager = BlocklistManager.get(applicationContext)
                    blocklistManager.ensureLoaded()

                    val settings = vault.getSettings()
                    val pDns = PrivateDnsHelper.getInfo(this@SanctumVpnService)

                    synchronized(teardownLock) {
                        if (connectionAttemptSeq != attemptToken) {
                            throw CancellationException("Standalone shield attempt superseded")
                        }
                        teardownTunnelResources()
                        val preparedEndpoint = localDnsProxy.prepareEndpoint()

                        val builder = Builder()
                        builder.setSession("Mirage Shield")

                        // 1. IPv4 interface and DNS routing (/24 ensures 10.111.222.1 is directly on-link)
                        builder.addAddress(InetAddress.getByName(DnsProxyEndpoint.TUN_CLIENT_IP), 24)
                        builder.addRoute(InetAddress.getByName(DnsProxyEndpoint.TUN_DNS_IP), 32)
                        builder.addDnsServer(InetAddress.getByName(DnsProxyEndpoint.TUN_DNS_IP))

                        // 2. Dual-stack IPv6 interface and DNS routing (prevents Android 11 netd dual-stack bypass)
                        runCatching {
                            builder.addAddress(InetAddress.getByName(DnsProxyEndpoint.TUN_CLIENT_IPV6), 120)
                            builder.addRoute(InetAddress.getByName(DnsProxyEndpoint.TUN_DNS_IPV6), 128)
                            builder.addDnsServer(InetAddress.getByName(DnsProxyEndpoint.TUN_DNS_IPV6))
                        }

                        // 3. Route underlying network DNS servers to capture direct DNS queries
                        val underlyingDns = resolveAllUnderlyingDns(this@SanctumVpnService)
                        for (dns in underlyingDns) {
                            runCatching {
                                if (dns is Inet4Address) {
                                    builder.addRoute(dns, 32)
                                } else {
                                    builder.addRoute(dns, 128)
                                }
                            }
                        }

                        // 4. Route common hardcoded public DNS servers (8.8.8.8, 1.1.1.1, etc.)
                        val hardcodedDns = listOf(
                            "8.8.8.8", "8.8.4.4", "1.1.1.1", "1.0.0.1", "9.9.9.9",
                            "149.112.112.112", "208.67.222.222", "208.67.220.220"
                        )
                        for (ip in hardcodedDns) {
                            runCatching { builder.addRoute(InetAddress.getByName(ip), 32) }
                        }

                        // 5. Underlying physical network binding
                        val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
                        val activeNet = cm?.activeNetwork
                        if (activeNet != null) {
                            runCatching { setUnderlyingNetworks(arrayOf(activeNet)) }
                        }

                        applySplitTunneling(builder, settings)
                        builder.setMtu(1500)

                        val fd = builder.establish() ?: run {
                            localDnsProxy.stop()
                            throw IllegalStateException("Failed to establish DNS filter interface")
                        }
                        tunnelFd = fd
                        activeTunMode = ActiveTunMode.SHIELD_STANDALONE
                        wireGuardWithShieldProxy = false

                        localDnsProxy.setPrivateDnsInfo(pDns.mode, pDns.specifier)
                        val upstreamResolver: () -> InetAddress = { resolveUpstreamDns(vault.getSettings()) }
                        val upstreamsResolver: () -> List<InetAddress> = { resolveUpstreamDnsList(vault.getSettings()) }
                        val useDoh = !settings.customDnsEnabled
                        val dohProviderResolver: () -> DohProvider = { shieldVault.getDohProvider() }
                        if (preparedEndpoint.isLoopback) {
                            localDnsProxy.startLoopbackProxy(
                                scope = serviceScope,
                                isStandalone = true,
                                upstreamResolver = upstreamResolver,
                                protectUdp = { sock -> protect(sock) },
                                protectTcp = { sock -> protect(sock) },
                                upstreamsResolver = upstreamsResolver,
                                useDoh = useDoh,
                                dohProvider = dohProviderResolver
                            )
                        } else {
                            localDnsProxy.startStandaloneTunLoop(
                                scope = serviceScope,
                                tunFd = fd,
                                upstreamResolver = upstreamResolver,
                                protectUdp = { sock -> protect(sock) },
                                protectTcp = { sock -> protect(sock) },
                                upstreamsResolver = upstreamsResolver,
                                useDoh = useDoh,
                                dohProvider = dohProviderResolver
                            )
                        }
                    }
                }
                triggerDeferredInAppTrackerScanIfNeeded()
                updateNotification()
            } catch (e: CancellationException) {
                if (connectionAttemptSeq == attemptToken) {
                    activeStandaloneIdentity = null
                }
                throw e
            } catch (e: Exception) {
                if (connectionAttemptSeq == attemptToken) {
                    activeStandaloneIdentity = null
                    withContext(Dispatchers.IO) {
                        teardownTunnelResources()
                    }
                    vault.setDesiredSessionMode(DesiredVpnSession.NONE)
                    localDnsProxy.markBypassNotice(e.message ?: "Mirage Shield failed to start")
                    stopSelf()
                }
            }
        }
    }

    private fun connectConfiguredTunnel(
        mirageSettings: MirageSettings = vault.getMirageSettings(),
        forceReconnect: Boolean = false,
        initialStatusNote: String? = null
    ) {
        when (mirageSettings.accessProtocol) {
            MirageAccessProtocol.WIREGUARD -> connectTunnel(
                forceReconnect = forceReconnect,
                initialStatusNote = initialStatusNote
            )
            MirageAccessProtocol.BYEDPI -> connectByeDpiTunnel(
                mirageSettings = mirageSettings,
                forceReconnect = forceReconnect,
                initialStatusNote = initialStatusNote
            )
            MirageAccessProtocol.TUNNEL_CORE -> connectMirageTunnelCore(
                mirageSettings = mirageSettings,
                forceReconnect = forceReconnect,
                initialStatusNote = initialStatusNote
            )
            MirageAccessProtocol.SLOWDNS -> connectSlowDnsTunnel(
                mirageSettings = mirageSettings,
                forceReconnect = forceReconnect,
                initialStatusNote = initialStatusNote
            )
            MirageAccessProtocol.XRAY -> connectXrayTunnel(
                mirageSettings = mirageSettings,
                forceReconnect = forceReconnect,
                initialStatusNote = initialStatusNote
            )
        }
    }

    private fun connectByeDpiTunnel(
        mirageSettings: MirageSettings,
        forceReconnect: Boolean = false,
        initialStatusNote: String? = null
    ) {
        if (!forceReconnect && isPrimarySessionActiveOrConnecting(mirageSettings)) {
            updateNotification()
            return
        }
        shieldRefreshJob?.cancel()
        shieldRefreshJob = null
        val previousConnectionJob = connectionJob
        previousConnectionJob?.cancel()
        val attemptToken = ++connectionAttemptSeq
        activeStandaloneIdentity = null
        activeConnectionIdentity = null
        activeMirageSettings = mirageSettings

        connectionJob = serviceScope.launch {
            val settings = vault.getSettings()
            val mtu = if (settings.mtu == VpnSettings.ALT_MTU) VpnSettings.ALT_MTU else VpnSettings.DEFAULT_MTU
            val label = "ByeDPI (${mirageSettings.byeDpiConfig.preset.name.replace('_', ' ')})"

            _runtimeState.value = VpnRuntimeState(
                state = VpnTunnelState.CONNECTING,
                accessProtocol = MirageAccessProtocol.BYEDPI,
                serverName = label,
                fallbackNote = initialStatusNote ?: "Starting ByeDPI SOCKS5 relay…",
                errorMessage = null
            )
            _mirageDiagnostics.value = MirageDiagnosticsState(
                accessProtocol = MirageAccessProtocol.BYEDPI,
                transportLabel = "ByeDPI (Child)",
                socks5Status = MirageComponentStatus.STARTING,
                mapDnsStatus = MirageComponentStatus.OFF,
                statusNote = "Starting libbyedpi.so on 127.0.0.1:1080"
            )
            updateNotification()

            try {
                withContext(Dispatchers.IO) {
                    previousConnectionJob?.join()
                    teardownTunnelResources()
                    antiKillController.acquireAll()

                    byeDpiRunner.start(mirageSettings.byeDpiConfig).getOrThrow()
                    _mirageDiagnostics.value = _mirageDiagnostics.value.copy(
                        socks5Status = MirageComponentStatus.READY,
                        statusNote = "ByeDPI ready; attaching TUN + MapDNS"
                    )

                    val tunPfd = establishMirageTunInterface("Mirage ByeDPI", settings, mtu)
                    synchronized(teardownLock) {
                        if (connectionAttemptSeq != attemptToken) {
                            closePfdSafely(tunPfd, "byedpi_superseded_tun")
                            throw CancellationException("ByeDPI attempt superseded")
                        }
                        tunnelFd = tunPfd
                        activeTunMode = ActiveTunMode.BYEDPI
                    }

                    // Tun2SocksBridge detaches tunPfd ownership into native worker pthread.
                    synchronized(teardownLock) {
                        tunnelFd = null
                    }
                    Tun2SocksBridge.start(
                        context = this@SanctumVpnService,
                        tunPfd = tunPfd,
                        mtu = mtu,
                        enableUdp = true,
                        enableMapDns = true
                    ).getOrThrow()
                }

                _mirageDiagnostics.value = _mirageDiagnostics.value.copy(
                    socks5Status = MirageComponentStatus.READY,
                    mapDnsStatus = MirageComponentStatus.ACTIVE,
                    activeUdpgwPort = null,
                    udpgwTcpOnlyFallback = false,
                    statusNote = "ByeDPI + MapDNS active"
                )
                _runtimeState.value = _runtimeState.value.copy(
                    state = VpnTunnelState.CONNECTED,
                    accessProtocol = MirageAccessProtocol.BYEDPI,
                    connectedAtMs = System.currentTimeMillis(),
                    fallbackNote = initialStatusNote,
                    errorMessage = null
                )
                startMirageWatchers(attemptToken = attemptToken, mode = ActiveTunMode.BYEDPI)
                updateNotification()
            } catch (e: CancellationException) {
                if (connectionAttemptSeq == attemptToken) {
                    activeMirageSettings = null
                }
                throw e
            } catch (e: Exception) {
                if (connectionAttemptSeq == attemptToken) {
                    activeMirageSettings = null
                    withContext(Dispatchers.IO) { teardownTunnelResources() }
                    _runtimeState.value = _runtimeState.value.copy(
                        state = VpnTunnelState.ERROR,
                        errorMessage = e.message ?: "ByeDPI failed to start"
                    )
                    _mirageDiagnostics.value = MirageDiagnosticsState(
                        accessProtocol = MirageAccessProtocol.BYEDPI,
                        transportLabel = "ByeDPI (Child)",
                        socks5Status = MirageComponentStatus.ERROR,
                        mapDnsStatus = MirageComponentStatus.ERROR,
                        statusNote = e.message ?: "ByeDPI failed"
                    )
                    updateNotification()
                }
            }
        }
    }

    private fun connectMirageTunnelCore(
        mirageSettings: MirageSettings,
        forceReconnect: Boolean = false,
        initialStatusNote: String? = null
    ) {
        if (!forceReconnect && isPrimarySessionActiveOrConnecting(mirageSettings)) {
            updateNotification()
            return
        }
        shieldRefreshJob?.cancel()
        shieldRefreshJob = null
        val previousConnectionJob = connectionJob
        previousConnectionJob?.cancel()
        val attemptToken = ++connectionAttemptSeq
        activeStandaloneIdentity = null
        activeConnectionIdentity = null
        activeMirageSettings = mirageSettings

        val tc = mirageSettings.tunnelCoreConfig
        val transportTag = when (tc.injectionMode) {
            com.sanctum.tower.vpn.model.InjectionMode.DIRECT -> "SSH Direct"
            com.sanctum.tower.vpn.model.InjectionMode.HTTP_UPGRADE -> "SSH + HTTP Upgrade"
            com.sanctum.tower.vpn.model.InjectionMode.WEBSOCKET -> "SSH + WebSocket"
        }

        connectionJob = serviceScope.launch {
            val settings = vault.getSettings()
            val mtu = if (settings.mtu == VpnSettings.ALT_MTU) VpnSettings.ALT_MTU else VpnSettings.DEFAULT_MTU
            val serverLabel = tc.sshHost.ifBlank { "Tunnel Core" }

            _runtimeState.value = VpnRuntimeState(
                state = VpnTunnelState.CONNECTING,
                accessProtocol = MirageAccessProtocol.TUNNEL_CORE,
                serverName = serverLabel,
                fallbackNote = initialStatusNote ?: "Establishing SSH transport…",
                errorMessage = null
            )
            _mirageDiagnostics.value = MirageDiagnosticsState(
                accessProtocol = MirageAccessProtocol.TUNNEL_CORE,
                transportLabel = transportTag,
                socks5Status = MirageComponentStatus.STARTING,
                mapDnsStatus = MirageComponentStatus.OFF,
                statusNote = "Connecting $transportTag to $serverLabel"
            )
            updateNotification()

            try {
                var activeUdpgwPort: Int? = null
                withContext(Dispatchers.IO) {
                    previousConnectionJob?.join()
                    teardownTunnelResources()
                    antiKillController.acquireAll()

                    val session = mirageSshEngine.connect(tc) { sock -> protect(sock) }.getOrThrow()

                    withContext(Dispatchers.Main) {
                        _runtimeState.value = _runtimeState.value.copy(
                            fallbackNote = "Probing BadVPN UDPGW (${tc.udpgwPrimaryPort} → ${tc.udpgwFallbackPort})…"
                        )
                        updateNotification()
                    }
                    activeUdpgwPort = udpgwClient.connectWithFallback(
                        session = session,
                        primary = tc.udpgwPrimaryPort,
                        fallback = tc.udpgwFallbackPort
                    )
                    val tcpOnlyFallback = activeUdpgwPort == null
                    _mirageDiagnostics.value = _mirageDiagnostics.value.copy(
                        activeUdpgwPort = activeUdpgwPort,
                        udpgwTcpOnlyFallback = tcpOnlyFallback,
                        statusNote = if (activeUdpgwPort != null) {
                            "UDPGW active on port $activeUdpgwPort; starting SOCKS5"
                        } else {
                            "UDPGW 7200/446 unreachable — TCP Only mode"
                        }
                    )

                    val socks5 = LocalSocks5Server(
                        bindHost = "127.0.0.1",
                        bindPort = 1080,
                        openDirectTcpIp = { targetHost, targetPort ->
                            mirageSshEngine.openDirectTcpIp(targetHost, targetPort)
                        },
                        udpgwClient = udpgwClient
                    )
                    socks5.start()
                    synchronized(teardownLock) {
                        if (connectionAttemptSeq != attemptToken) {
                            socks5.stop()
                            throw CancellationException("Tunnel Core attempt superseded")
                        }
                        localSocks5Server = socks5
                    }
                    _mirageDiagnostics.value = _mirageDiagnostics.value.copy(
                        socks5Status = MirageComponentStatus.READY
                    )

                    val tunPfd = establishMirageTunInterface("Mirage Tunnel Core", settings, mtu)
                    synchronized(teardownLock) {
                        if (connectionAttemptSeq != attemptToken) {
                            closePfdSafely(tunPfd, "tunnel_core_superseded_tun")
                            throw CancellationException("Tunnel Core attempt superseded")
                        }
                        activeTunMode = ActiveTunMode.TUNNEL_CORE
                    }
                    Tun2SocksBridge.start(
                        context = this@SanctumVpnService,
                        tunPfd = tunPfd,
                        mtu = mtu,
                        enableUdp = (activeUdpgwPort != null),
                        enableMapDns = true
                    ).getOrThrow()
                }

                val fallbackNote = if (activeUdpgwPort == tc.udpgwFallbackPort) {
                    "UDPGW primary ${tc.udpgwPrimaryPort} unavailable — switched to ${tc.udpgwFallbackPort}"
                } else if (activeUdpgwPort == null) {
                    "UDPGW ${tc.udpgwPrimaryPort}/${tc.udpgwFallbackPort} unreachable — running TCP Only"
                } else {
                    initialStatusNote
                }

                _mirageDiagnostics.value = _mirageDiagnostics.value.copy(
                    socks5Status = MirageComponentStatus.READY,
                    mapDnsStatus = MirageComponentStatus.ACTIVE,
                    activeUdpgwPort = activeUdpgwPort,
                    udpgwTcpOnlyFallback = activeUdpgwPort == null,
                    statusNote = fallbackNote ?: "Tunnel Core active"
                )
                _runtimeState.value = _runtimeState.value.copy(
                    state = VpnTunnelState.CONNECTED,
                    accessProtocol = MirageAccessProtocol.TUNNEL_CORE,
                    activeUdpgwPort = activeUdpgwPort,
                    connectedAtMs = System.currentTimeMillis(),
                    fallbackNote = fallbackNote,
                    errorMessage = null
                )
                startMirageWatchers(attemptToken = attemptToken, mode = ActiveTunMode.TUNNEL_CORE)
                updateNotification()
            } catch (e: CancellationException) {
                if (connectionAttemptSeq == attemptToken) {
                    activeMirageSettings = null
                }
                throw e
            } catch (e: Exception) {
                if (connectionAttemptSeq == attemptToken) {
                    activeMirageSettings = null
                    withContext(Dispatchers.IO) { teardownTunnelResources() }
                    _runtimeState.value = _runtimeState.value.copy(
                        state = VpnTunnelState.ERROR,
                        errorMessage = e.message ?: "Tunnel Core connection failed"
                    )
                    _mirageDiagnostics.value = MirageDiagnosticsState(
                        accessProtocol = MirageAccessProtocol.TUNNEL_CORE,
                        transportLabel = transportTag,
                        socks5Status = MirageComponentStatus.ERROR,
                        mapDnsStatus = MirageComponentStatus.ERROR,
                        statusNote = e.message ?: "Tunnel Core error"
                    )
                    updateNotification()
                }
            }
        }
    }

    private sealed class ExperimentalSweepCandidate {
        abstract val key: String
        abstract val method: String
        abstract val target: String

        data class Dnstt(
            override val key: String,
            override val method: String,
            override val target: String,
            val resolverSpec: String,
            val isDirectNsPort: Boolean = false,
            val dnsPort: Int = 53
        ) : ExperimentalSweepCandidate()

        data class SshDirect(
            override val key: String,
            override val method: String,
            override val target: String,
            val host: String,
            val port: Int,
            val injectionMode: InjectionMode,
            val useTlsWrap: Boolean,
            val allowInsecure: Boolean,
            val payloadTemplate: String
        ) : ExperimentalSweepCandidate()
    }

    private fun connectSlowDnsTunnel(
        mirageSettings: MirageSettings,
        forceReconnect: Boolean = false,
        initialStatusNote: String? = null
    ) {
        if (mirageSettings.slowDnsMode == SlowDnsMode.EXPERIMENTAL) {
            connectSlowDnsExperimentalSweep(
                mirageSettings = mirageSettings,
                forceReconnect = forceReconnect,
                initialStatusNote = initialStatusNote
            )
            return
        }
        if (!forceReconnect && isPrimarySessionActiveOrConnecting(mirageSettings)) {
            updateNotification()
            return
        }
        shieldRefreshJob?.cancel()
        shieldRefreshJob = null
        val previousConnectionJob = connectionJob
        previousConnectionJob?.cancel()
        val attemptToken = ++connectionAttemptSeq
        activeStandaloneIdentity = null
        activeConnectionIdentity = null
        activeMirageSettings = mirageSettings

        val tc = mirageSettings.tunnelCoreConfig
        val sd = mirageSettings.slowDnsPreviewConfig
        val domainLabel = sd.nameserverDomain.trim().ifBlank { "SlowDNS" }

        connectionJob = serviceScope.launch {
            val settings = vault.getSettings()
            val mtu = if (settings.mtu == VpnSettings.ALT_MTU) VpnSettings.ALT_MTU else VpnSettings.DEFAULT_MTU

            _runtimeState.value = VpnRuntimeState(
                state = VpnTunnelState.CONNECTING,
                accessProtocol = MirageAccessProtocol.SLOWDNS,
                serverName = domainLabel,
                fallbackNote = initialStatusNote ?: "Starting DNSTT client…",
                errorMessage = null
            )
            _mirageDiagnostics.value = MirageDiagnosticsState(
                accessProtocol = MirageAccessProtocol.SLOWDNS,
                transportLabel = "SlowDNS → SSH",
                socks5Status = MirageComponentStatus.STARTING,
                mapDnsStatus = MirageComponentStatus.OFF,
                statusNote = "Starting libdnstt.so for $domainLabel"
            )
            updateNotification()

            try {
                var activeUdpgwPort: Int? = null
                withContext(Dispatchers.IO) {
                    previousConnectionJob?.join()
                    teardownTunnelResources()
                    antiKillController.acquireAll()

                    val dnsttEndpoint = slowDnsAdapter.start(mirageSettings) { sock -> protect(sock) }.getOrThrow()
                    withContext(Dispatchers.Main) {
                        _runtimeState.value = _runtimeState.value.copy(
                            fallbackNote = "DNSTT listening on ${dnsttEndpoint.host}:${dnsttEndpoint.port}; connecting SSH…"
                        )
                        _mirageDiagnostics.value = _mirageDiagnostics.value.copy(
                            statusNote = "DNSTT active (${dnsttEndpoint.host}:${dnsttEndpoint.port}); connecting SSH"
                        )
                        updateNotification()
                    }

                    val chainedSshConfig = tc.copy(
                        injectionMode = InjectionMode.DIRECT,
                        sshHost = dnsttEndpoint.host,
                        sshPort = dnsttEndpoint.port,
                        proxyTcpHostPort = "",
                        bugHost = "",
                        useTlsWrap = false
                    )
                    val hostKeyAlias = "dnstt:${sd.nameserverDomain.trim().lowercase(Locale.US)}"
                    val session = mirageSshEngine.connect(
                        config = chainedSshConfig,
                        hostKeyAlias = hostKeyAlias
                    ) { sock -> protect(sock) }.getOrThrow()

                    withContext(Dispatchers.Main) {
                        _runtimeState.value = _runtimeState.value.copy(
                            fallbackNote = "Probing BadVPN UDPGW (${tc.udpgwPrimaryPort} → ${tc.udpgwFallbackPort})…"
                        )
                        updateNotification()
                    }
                    activeUdpgwPort = udpgwClient.connectWithFallback(
                        session = session,
                        primary = tc.udpgwPrimaryPort,
                        fallback = tc.udpgwFallbackPort
                    )
                    val tcpOnlyFallback = activeUdpgwPort == null
                    _mirageDiagnostics.value = _mirageDiagnostics.value.copy(
                        activeUdpgwPort = activeUdpgwPort,
                        udpgwTcpOnlyFallback = tcpOnlyFallback,
                        statusNote = if (activeUdpgwPort != null) {
                            "SlowDNS UDPGW active on port $activeUdpgwPort; starting SOCKS5"
                        } else {
                            "SlowDNS UDPGW ${tc.udpgwPrimaryPort}/${tc.udpgwFallbackPort} unreachable — TCP Only"
                        }
                    )

                    val socks5 = LocalSocks5Server(
                        bindHost = "127.0.0.1",
                        bindPort = 1080,
                        openDirectTcpIp = { targetHost, targetPort ->
                            mirageSshEngine.openDirectTcpIp(targetHost, targetPort)
                        },
                        udpgwClient = udpgwClient
                    )
                    socks5.start()
                    synchronized(teardownLock) {
                        if (connectionAttemptSeq != attemptToken) {
                            socks5.stop()
                            throw CancellationException("SlowDNS attempt superseded")
                        }
                        localSocks5Server = socks5
                    }
                    _mirageDiagnostics.value = _mirageDiagnostics.value.copy(
                        socks5Status = MirageComponentStatus.READY
                    )

                    val tunPfd = establishMirageTunInterface("Mirage SlowDNS", settings, mtu)
                    synchronized(teardownLock) {
                        if (connectionAttemptSeq != attemptToken) {
                            closePfdSafely(tunPfd, "slowdns_superseded_tun")
                            throw CancellationException("SlowDNS attempt superseded")
                        }
                        activeTunMode = ActiveTunMode.SLOWDNS_SSH
                    }
                    Tun2SocksBridge.start(
                        context = this@SanctumVpnService,
                        tunPfd = tunPfd,
                        mtu = mtu,
                        enableUdp = (activeUdpgwPort != null),
                        enableMapDns = true
                    ).getOrThrow()
                }

                val fallbackNote = if (activeUdpgwPort == tc.udpgwFallbackPort && tc.udpgwFallbackPort != tc.udpgwPrimaryPort) {
                    "UDPGW primary ${tc.udpgwPrimaryPort} unavailable — switched to ${tc.udpgwFallbackPort}"
                } else if (activeUdpgwPort == null) {
                    "UDPGW ${tc.udpgwPrimaryPort}/${tc.udpgwFallbackPort} unreachable — running TCP Only"
                } else {
                    initialStatusNote
                }

                _mirageDiagnostics.value = _mirageDiagnostics.value.copy(
                    socks5Status = MirageComponentStatus.READY,
                    mapDnsStatus = MirageComponentStatus.ACTIVE,
                    activeUdpgwPort = activeUdpgwPort,
                    udpgwTcpOnlyFallback = activeUdpgwPort == null,
                    statusNote = fallbackNote ?: "SlowDNS → SSH + MapDNS active"
                )
                _runtimeState.value = _runtimeState.value.copy(
                    state = VpnTunnelState.CONNECTED,
                    accessProtocol = MirageAccessProtocol.SLOWDNS,
                    activeUdpgwPort = activeUdpgwPort,
                    connectedAtMs = System.currentTimeMillis(),
                    fallbackNote = fallbackNote,
                    errorMessage = null
                )
                startMirageWatchers(attemptToken = attemptToken, mode = ActiveTunMode.SLOWDNS_SSH)
                updateNotification()
            } catch (e: CancellationException) {
                if (connectionAttemptSeq == attemptToken) {
                    activeMirageSettings = null
                }
                throw e
            } catch (e: Exception) {
                if (connectionAttemptSeq == attemptToken) {
                    activeMirageSettings = null
                    withContext(Dispatchers.IO) { teardownTunnelResources() }
                    _runtimeState.value = _runtimeState.value.copy(
                        state = VpnTunnelState.ERROR,
                        errorMessage = e.message ?: "SlowDNS tunnel failed"
                    )
                    _mirageDiagnostics.value = MirageDiagnosticsState(
                        accessProtocol = MirageAccessProtocol.SLOWDNS,
                        transportLabel = "SlowDNS → SSH",
                        socks5Status = MirageComponentStatus.ERROR,
                        mapDnsStatus = MirageComponentStatus.ERROR,
                        statusNote = e.message ?: "SlowDNS error"
                    )
                    updateNotification()
                }
            }
        }
    }

    private fun buildExperimentalSweepCandidates(exp: SlowDnsExperimentalConfig): List<ExperimentalSweepCandidate> {
        val candidates = ArrayList<ExperimentalSweepCandidate>()
        val nsDomain = exp.hostSlowDns.trim().trimEnd('.')
        val sshHost = exp.host.trim()
        val pubKeyOk = SlowDnsExperimentalParser.validatePubKey(exp.pubKey).isValid

        if (nsDomain.isNotEmpty() && pubKeyOk) {
            listOf("1.1.1.1", "8.8.8.8", "9.9.9.9").forEach { ip ->
                candidates += ExperimentalSweepCandidate.Dnstt(
                    key = "dnstt:udp:$ip:53",
                    method = "DNSTT UDP",
                    target = "$ip:53",
                    resolverSpec = "$ip:53"
                )
            }
            listOf(
                "https://dns.google/dns-query",
                "https://cloudflare-dns.com/dns-query"
            ).forEach { doh ->
                candidates += ExperimentalSweepCandidate.Dnstt(
                    key = "dnstt:doh:$doh",
                    method = "DNSTT DoH",
                    target = doh,
                    resolverSpec = doh
                )
            }
            listOf(
                "dot://1.1.1.1:853",
                "dot://8.8.8.8:853",
                "dot://dns.quad9.net:853"
            ).forEach { dot ->
                candidates += ExperimentalSweepCandidate.Dnstt(
                    key = "dnstt:dot:$dot",
                    method = "DNSTT DoT",
                    target = dot.removePrefix("dot://"),
                    resolverSpec = dot
                )
            }
            val dnsPorts = SlowDnsExperimentalParser.parsePorts(exp.portsDns).ifEmpty { listOf(53) }
            for (dnsPort in dnsPorts) {
                candidates += ExperimentalSweepCandidate.Dnstt(
                    key = "dnstt:direct:$dnsPort",
                    method = "DNSTT Direct",
                    target = "$nsDomain:$dnsPort",
                    resolverSpec = "$nsDomain:$dnsPort",
                    isDirectNsPort = true,
                    dnsPort = dnsPort
                )
            }
        }

        if (sshHost.isNotEmpty()) {
            val wssPayload = SlowDnsExperimentalParser.normalizePayloadWss(exp.payloadWss, sshHost)
            SlowDnsExperimentalParser.parsePorts(exp.portsSshWs).forEach { port ->
                candidates += ExperimentalSweepCandidate.SshDirect(
                    key = "ws:$port",
                    method = "SSH WebSocket",
                    target = "$sshHost:$port",
                    host = sshHost,
                    port = port,
                    injectionMode = InjectionMode.WEBSOCKET,
                    useTlsWrap = false,
                    allowInsecure = false,
                    payloadTemplate = wssPayload
                )
            }
            SlowDnsExperimentalParser.parsePorts(exp.portsSshSslWs).forEach { port ->
                candidates += ExperimentalSweepCandidate.SshDirect(
                    key = "ssl_ws:$port",
                    method = "SSH SSL WS",
                    target = "$sshHost:$port",
                    host = sshHost,
                    port = port,
                    injectionMode = InjectionMode.WEBSOCKET,
                    useTlsWrap = true,
                    allowInsecure = exp.allowInsecure,
                    payloadTemplate = wssPayload
                )
            }
            SlowDnsExperimentalParser.parsePorts(exp.portSslTls).forEach { port ->
                candidates += ExperimentalSweepCandidate.SshDirect(
                    key = "ssl_tls:$port",
                    method = "SSL/TLS",
                    target = "$sshHost:$port",
                    host = sshHost,
                    port = port,
                    injectionMode = InjectionMode.DIRECT,
                    useTlsWrap = true,
                    allowInsecure = exp.allowInsecure,
                    payloadTemplate = ""
                )
            }
            SlowDnsExperimentalParser.parsePorts(exp.portsDropbear).forEach { port ->
                candidates += ExperimentalSweepCandidate.SshDirect(
                    key = "dropbear:$port",
                    method = "Dropbear",
                    target = "$sshHost:$port",
                    host = sshHost,
                    port = port,
                    injectionMode = InjectionMode.DIRECT,
                    useTlsWrap = false,
                    allowInsecure = false,
                    payloadTemplate = ""
                )
            }
            SlowDnsExperimentalParser.parsePorts(exp.portsOpenSsh).forEach { port ->
                candidates += ExperimentalSweepCandidate.SshDirect(
                    key = "openssh:$port",
                    method = "OpenSSH",
                    target = "$sshHost:$port",
                    host = sshHost,
                    port = port,
                    injectionMode = InjectionMode.DIRECT,
                    useTlsWrap = false,
                    allowInsecure = false,
                    payloadTemplate = ""
                )
            }
        }

        val fp = exp.computeFingerprint()
        val savedWinnerKey = exp.lastWinningCandidateKey.trim()
        if (savedWinnerKey.isNotEmpty() && exp.lastWinningFingerprint == fp) {
            val winnerIdx = candidates.indexOfFirst { it.key == savedWinnerKey }
            if (winnerIdx > 0) {
                val winner = candidates.removeAt(winnerIdx)
                candidates.add(0, winner)
            }
        }

        return candidates
    }

    private fun connectSlowDnsExperimentalSweep(
        mirageSettings: MirageSettings,
        forceReconnect: Boolean = false,
        initialStatusNote: String? = null
    ) {
        if (!forceReconnect && isPrimarySessionActiveOrConnecting(mirageSettings)) {
            updateNotification()
            return
        }
        shieldRefreshJob?.cancel()
        shieldRefreshJob = null
        val previousConnectionJob = connectionJob
        previousConnectionJob?.cancel()
        val attemptToken = ++connectionAttemptSeq
        activeStandaloneIdentity = null
        activeConnectionIdentity = null
        activeMirageSettings = mirageSettings

        val exp = mirageSettings.slowDnsExperimentalConfig
        val hostLabel = exp.host.trim().ifBlank { exp.hostSlowDns.trim() }.ifBlank { "SlowDNS Experimental" }

        connectionJob = serviceScope.launch {
            val settings = vault.getSettings()
            val mtu = if (settings.mtu == VpnSettings.ALT_MTU) VpnSettings.ALT_MTU else VpnSettings.DEFAULT_MTU
            val sweepLogs = ArrayList<String>(SLOWDNS_EXP_MAX_LOG_LINES)

            fun appendLog(line: String, activeCandidate: String? = null, note: String? = null) {
                if (sweepLogs.size >= SLOWDNS_EXP_MAX_LOG_LINES) {
                    sweepLogs.removeAt(0)
                }
                sweepLogs.add(line)
                _mirageDiagnostics.value = _mirageDiagnostics.value.copy(
                    sweepInProgress = true,
                    activeSweepCandidate = activeCandidate ?: _mirageDiagnostics.value.activeSweepCandidate,
                    sweepLogs = sweepLogs.toList(),
                    statusNote = note ?: line
                )
            }

            _runtimeState.value = VpnRuntimeState(
                state = VpnTunnelState.CONNECTING,
                accessProtocol = MirageAccessProtocol.SLOWDNS,
                serverName = hostLabel,
                fallbackNote = initialStatusNote ?: "Preparing SlowDNS Experimental sweep…",
                errorMessage = null
            )
            _mirageDiagnostics.value = MirageDiagnosticsState(
                accessProtocol = MirageAccessProtocol.SLOWDNS,
                transportLabel = "SlowDNS Exp",
                socks5Status = MirageComponentStatus.STARTING,
                mapDnsStatus = MirageComponentStatus.OFF,
                statusNote = "Preparing SlowDNS Experimental sweep…",
                sweepInProgress = true,
                activeSweepCandidate = null,
                sweepLogs = emptyList()
            )
            updateNotification()

            try {
                val user = exp.username.trim()
                val pass = exp.password
                if (user.isEmpty() || pass.isEmpty()) {
                    throw IllegalArgumentException("Username and Password are required for SlowDNS Experimental")
                }

                val candidates = buildExperimentalSweepCandidates(exp)
                if (candidates.isEmpty()) {
                    throw IllegalArgumentException(
                        "Enter either valid DNSTT settings (Nameserver + 64-hex Pub Key) or Host with SSH/WS/SSL ports"
                    )
                }

                val badVpnPorts = SlowDnsExperimentalParser.parsePorts(exp.portsBadVpnUdp)
                    .ifEmpty { listOf(TunnelCoreConfig.DEFAULT_UDPGW_PRIMARY_PORT, TunnelCoreConfig.DEFAULT_UDPGW_FALLBACK_PORT) }

                var winnerCandidate: ExperimentalSweepCandidate? = null
                var winnerSession: com.jcraft.jsch.Session? = null
                var activeUdpgwPort: Int? = null

                withContext(Dispatchers.IO) {
                    previousConnectionJob?.join()
                    teardownTunnelResources()
                    antiKillController.acquireAll()

                    val sweepStartMs = SystemClock.elapsedRealtime()
                    var triedCount = 0
                    var timedOutBySweepCap = false

                    val resolvedNsIp: String? = run {
                        val nsHost = exp.hostSlowDns.trim().trimEnd('.')
                        val fallbackHost = exp.host.trim()
                        val directNs = runCatching {
                            if (nsHost.isNotEmpty()) InetAddress.getByName(nsHost).hostAddress else null
                        }.getOrNull()
                        directNs?.takeIf { it.isNotBlank() } ?: runCatching {
                            if (fallbackHost.isNotEmpty()) InetAddress.getByName(fallbackHost).hostAddress else null
                        }.getOrNull() ?: nsHost.ifEmpty { fallbackHost }.ifEmpty { null }
                    }

                    val fp = exp.computeFingerprint()
                    val replayingSavedWinner =
                        exp.lastWinningFingerprint == fp &&
                            exp.lastWinningCandidateKey.isNotBlank() &&
                            candidates.firstOrNull()?.key == exp.lastWinningCandidateKey
                    if (replayingSavedWinner) {
                        appendLog("Trying saved winner first: ${candidates.first().method} (${candidates.first().target})")
                    }

                    for ((index, rawCandidate) in candidates.withIndex()) {
                        if (!isActive || connectionAttemptSeq != attemptToken) {
                            throw CancellationException("SlowDNS Experimental sweep cancelled")
                        }
                        val elapsedSweepMs = SystemClock.elapsedRealtime() - sweepStartMs
                        if (elapsedSweepMs >= SLOWDNS_EXP_SWEEP_TOTAL_CAP_MS) {
                            timedOutBySweepCap = true
                            val capSummary = "Sweep time limit (5m) reached after $triedCount/${candidates.size} attempts — stopping sweep."
                            appendLog(capSummary, activeCandidate = null, note = capSummary)
                            break
                        }

                        val candidate = if (rawCandidate is ExperimentalSweepCandidate.Dnstt &&
                            rawCandidate.isDirectNsPort &&
                            !resolvedNsIp.isNullOrBlank()
                        ) {
                            rawCandidate.copy(
                                target = "$resolvedNsIp:${rawCandidate.dnsPort}",
                                resolverSpec = "$resolvedNsIp:${rawCandidate.dnsPort}"
                            )
                        } else {
                            rawCandidate
                        }

                        triedCount++
                        val stepLabel = "[${index + 1}/${candidates.size}] ${candidate.method} -> ${candidate.target}"
                        appendLog("Trying $stepLabel…", activeCandidate = "${candidate.method} (${candidate.target})", note = "Trying $stepLabel")
                        withContext(Dispatchers.Main) {
                            _runtimeState.value = _runtimeState.value.copy(fallbackNote = "Trying $stepLabel…")
                            updateNotification()
                        }

                        val attemptStartMs = SystemClock.elapsedRealtime()
                        val attemptResult: Result<com.jcraft.jsch.Session> = when (candidate) {
                            is ExperimentalSweepCandidate.Dnstt -> {
                                val dnsttCfg = SlowDnsPreviewConfig(
                                    nameserverDomain = exp.hostSlowDns.trim().trimEnd('.'),
                                    resolverIp = candidate.resolverSpec,
                                    publicKeyHex = exp.pubKey.trim()
                                )
                                val dnsttStart = slowDnsAdapter.startWithConfig(dnsttCfg) { sock -> protect(sock) }
                                if (dnsttStart.isFailure) {
                                    Result.failure(dnsttStart.exceptionOrNull() ?: IllegalStateException("DNSTT start failed"))
                                } else {
                                    val endpoint = dnsttStart.getOrThrow()
                                    val chainedCfg = TunnelCoreConfig(
                                        injectionMode = InjectionMode.DIRECT,
                                        sshHost = endpoint.host,
                                        sshPort = endpoint.port,
                                        sshUsername = user,
                                        sshPassword = pass,
                                        useTlsWrap = false
                                    )
                                    val hostKeyAlias = "dnstt:${exp.hostSlowDns.trim().lowercase(Locale.US)}"
                                    mirageSshEngine.connect(
                                        config = chainedCfg,
                                        hostKeyAlias = hostKeyAlias,
                                        connectTimeoutMs = SLOWDNS_EXP_DNSTT_SSH_TIMEOUT_MS
                                    ) { sock -> protect(sock) }
                                }
                            }
                            is ExperimentalSweepCandidate.SshDirect -> {
                                val sshCfg = TunnelCoreConfig(
                                    injectionMode = candidate.injectionMode,
                                    sshHost = candidate.host,
                                    sshPort = candidate.port,
                                    sshUsername = user,
                                    sshPassword = pass,
                                    bugHost = candidate.host,
                                    useTlsWrap = candidate.useTlsWrap,
                                    allowInsecure = candidate.allowInsecure,
                                    payload = candidate.payloadTemplate
                                )
                                mirageSshEngine.connect(
                                    config = sshCfg,
                                    connectTimeoutMs = SLOWDNS_EXP_DIRECT_TIMEOUT_MS
                                ) { sock -> protect(sock) }
                            }
                        }

                        val attemptElapsedMs = SystemClock.elapsedRealtime() - attemptStartMs
                        if (attemptResult.isSuccess) {
                            winnerCandidate = candidate
                            winnerSession = attemptResult.getOrNull()
                            appendLog(
                                "✓ ${candidate.method} -> ${candidate.target} connected (${attemptElapsedMs}ms)",
                                activeCandidate = "${candidate.method} (${candidate.target})",
                                note = "Connected via ${candidate.method} (${candidate.target})"
                            )
                            break
                        } else {
                            val errReason = attemptResult.exceptionOrNull()?.message?.lineSequence()?.firstOrNull()
                                ?.take(90)
                                ?.ifBlank { "failed" }
                                ?: "failed"
                            appendLog(
                                "✗ ${candidate.method} -> ${candidate.target}: $errReason (${attemptElapsedMs}ms)",
                                activeCandidate = null
                            )
                            runCatching { mirageSshEngine.disconnect() }
                            runCatching { slowDnsAdapter.stop() }
                        }
                    }

                    val winner = winnerCandidate
                    val session = winnerSession
                    if (winner == null || session == null) {
                        val failMsg = if (timedOutBySweepCap) {
                            "SlowDNS Experimental sweep stopped at 5m limit ($triedCount/${candidates.size} tried) — no working transport found."
                        } else {
                            "All $triedCount SlowDNS Experimental candidates failed."
                        }
                        throw IllegalStateException(failMsg)
                    }

                    val currentMirage = vault.getMirageSettings()
                    val updatedExp = currentMirage.slowDnsExperimentalConfig.copy(
                        lastWinningCandidateKey = winner.key,
                        lastWinningFingerprint = currentMirage.slowDnsExperimentalConfig.computeFingerprint()
                    )
                    val updatedMirage = currentMirage.copy(slowDnsExperimentalConfig = updatedExp)
                    vault.saveMirageSettings(updatedMirage)
                    activeMirageSettings = updatedMirage

                    withContext(Dispatchers.Main) {
                        _runtimeState.value = _runtimeState.value.copy(
                            fallbackNote = "Probing BadVPN UDPGW (${badVpnPorts.joinToString(",")})…"
                        )
                        updateNotification()
                    }
                    activeUdpgwPort = udpgwClient.connectWithPortList(session = session, ports = badVpnPorts)
                    val tcpOnlyFallback = activeUdpgwPort == null
                    appendLog(
                        if (activeUdpgwPort != null) "UDPGW active on port $activeUdpgwPort"
                        else "UDPGW (${badVpnPorts.joinToString(",")}) unreachable — TCP Only",
                        activeCandidate = "${winner.method} (${winner.target})"
                    )

                    val socks5 = LocalSocks5Server(
                        bindHost = "127.0.0.1",
                        bindPort = 1080,
                        openDirectTcpIp = { targetHost, targetPort ->
                            mirageSshEngine.openDirectTcpIp(targetHost, targetPort)
                        },
                        udpgwClient = udpgwClient
                    )
                    socks5.start()
                    synchronized(teardownLock) {
                        if (connectionAttemptSeq != attemptToken) {
                            socks5.stop()
                            throw CancellationException("SlowDNS Experimental attempt superseded")
                        }
                        localSocks5Server = socks5
                    }

                    val tunMode = if (winner is ExperimentalSweepCandidate.Dnstt) {
                        ActiveTunMode.SLOWDNS_SSH
                    } else {
                        ActiveTunMode.TUNNEL_CORE
                    }
                    val tunPfd = establishMirageTunInterface("Mirage SlowDNS Exp", settings, mtu)
                    synchronized(teardownLock) {
                        if (connectionAttemptSeq != attemptToken) {
                            closePfdSafely(tunPfd, "slowdns_exp_superseded_tun")
                            throw CancellationException("SlowDNS Experimental attempt superseded")
                        }
                        activeTunMode = tunMode
                    }
                    Tun2SocksBridge.start(
                        context = this@SanctumVpnService,
                        tunPfd = tunPfd,
                        mtu = mtu,
                        enableUdp = (activeUdpgwPort != null),
                        enableMapDns = true
                    ).getOrThrow()
                }

                val winner = winnerCandidate!!
                val tunMode = if (winner is ExperimentalSweepCandidate.Dnstt) {
                    ActiveTunMode.SLOWDNS_SSH
                } else {
                    ActiveTunMode.TUNNEL_CORE
                }
                val activeLabel = "${winner.method} (${winner.target})"
                val summaryNote = if (activeUdpgwPort != null) {
                    "$activeLabel • UDPGW $activeUdpgwPort"
                } else {
                    "$activeLabel • TCP Only"
                }

                _mirageDiagnostics.value = _mirageDiagnostics.value.copy(
                    transportLabel = winner.method,
                    socks5Status = MirageComponentStatus.READY,
                    mapDnsStatus = MirageComponentStatus.ACTIVE,
                    activeUdpgwPort = activeUdpgwPort,
                    udpgwTcpOnlyFallback = activeUdpgwPort == null,
                    statusNote = summaryNote,
                    sweepInProgress = false,
                    activeSweepCandidate = activeLabel,
                    sweepLogs = sweepLogs.toList()
                )
                _runtimeState.value = _runtimeState.value.copy(
                    state = VpnTunnelState.CONNECTED,
                    accessProtocol = MirageAccessProtocol.SLOWDNS,
                    serverName = "$hostLabel (${winner.method})",
                    activeUdpgwPort = activeUdpgwPort,
                    connectedAtMs = System.currentTimeMillis(),
                    fallbackNote = summaryNote,
                    errorMessage = null
                )
                startMirageWatchers(attemptToken = attemptToken, mode = tunMode)
                updateNotification()
            } catch (e: CancellationException) {
                if (connectionAttemptSeq == attemptToken) {
                    activeMirageSettings = null
                    withContext(Dispatchers.IO) { teardownTunnelResources() }
                    _mirageDiagnostics.value = _mirageDiagnostics.value.copy(
                        sweepInProgress = false,
                        activeSweepCandidate = null,
                        sweepLogs = sweepLogs.toList() + "Sweep cancelled by user"
                    )
                }
                throw e
            } catch (e: Exception) {
                if (connectionAttemptSeq == attemptToken) {
                    activeMirageSettings = null
                    withContext(Dispatchers.IO) { teardownTunnelResources() }
                    val msg = e.message ?: "SlowDNS Experimental sweep failed"
                    _runtimeState.value = _runtimeState.value.copy(
                        state = VpnTunnelState.ERROR,
                        errorMessage = msg
                    )
                    _mirageDiagnostics.value = _mirageDiagnostics.value.copy(
                        accessProtocol = MirageAccessProtocol.SLOWDNS,
                        transportLabel = "SlowDNS Exp",
                        socks5Status = MirageComponentStatus.ERROR,
                        mapDnsStatus = MirageComponentStatus.ERROR,
                        statusNote = msg,
                        sweepInProgress = false,
                        activeSweepCandidate = null,
                        sweepLogs = sweepLogs.toList()
                    )
                    updateNotification()
                }
            }
        }
    }

    private fun connectXrayTunnel(
        mirageSettings: MirageSettings,
        forceReconnect: Boolean = false,
        initialStatusNote: String? = null
    ) {
        if (!forceReconnect && isPrimarySessionActiveOrConnecting(mirageSettings)) {
            updateNotification()
            return
        }
        shieldRefreshJob?.cancel()
        shieldRefreshJob = null
        xrayReloadJob?.cancel()
        xrayReloadJob = null
        xrayReloadInFlight.set(0)
        val previousConnectionJob = connectionJob
        previousConnectionJob?.cancel()
        val attemptToken = ++connectionAttemptSeq
        activeStandaloneIdentity = null
        activeConnectionIdentity = null
        activeMirageSettings = mirageSettings

        val profile = mirageSettings.activeXrayProfile()
        val label = profile?.displayName() ?: "Xray"
        val transportTag = if (profile != null) {
            "Xray (${profile.protocol.label} • ${profile.transport.label})"
        } else {
            "Xray"
        }

        connectionJob = serviceScope.launch {
            val settings = vault.getSettings()
            val mtu = if (settings.mtu == VpnSettings.ALT_MTU) VpnSettings.ALT_MTU else VpnSettings.DEFAULT_MTU

            _runtimeState.value = VpnRuntimeState(
                state = VpnTunnelState.CONNECTING,
                accessProtocol = MirageAccessProtocol.XRAY,
                serverName = label,
                fallbackNote = initialStatusNote ?: "Starting Xray SOCKS5 relay…",
                errorMessage = null
            )
            _mirageDiagnostics.value = MirageDiagnosticsState(
                accessProtocol = MirageAccessProtocol.XRAY,
                transportLabel = transportTag,
                socks5Status = MirageComponentStatus.STARTING,
                mapDnsStatus = MirageComponentStatus.OFF,
                statusNote = "Starting libxray.so on 127.0.0.1:1080"
            )
            updateNotification()

            try {
                if (profile == null) {
                    throw IllegalStateException("Select or import an Xray profile first")
                }
                withContext(Dispatchers.IO) {
                    previousConnectionJob?.join()
                    teardownTunnelResources()
                    antiKillController.acquireAll()

                    xrayRunner.start(profile).getOrThrow()
                    _mirageDiagnostics.value = _mirageDiagnostics.value.copy(
                        socks5Status = MirageComponentStatus.READY,
                        statusNote = "Xray ready; attaching TUN + MapDNS"
                    )

                    val tunPfd = establishMirageTunInterface("Mirage Xray", settings, mtu)
                    synchronized(teardownLock) {
                        if (connectionAttemptSeq != attemptToken) {
                            closePfdSafely(tunPfd, "xray_superseded_tun")
                            throw CancellationException("Xray attempt superseded")
                        }
                        tunnelFd = tunPfd
                        activeTunMode = ActiveTunMode.XRAY
                    }

                    // Tun2SocksBridge detaches tunPfd ownership into native worker pthread.
                    synchronized(teardownLock) {
                        tunnelFd = null
                    }
                    Tun2SocksBridge.start(
                        context = this@SanctumVpnService,
                        tunPfd = tunPfd,
                        mtu = mtu,
                        enableUdp = true,
                        enableMapDns = true
                    ).getOrThrow()
                }

                _mirageDiagnostics.value = _mirageDiagnostics.value.copy(
                    socks5Status = MirageComponentStatus.READY,
                    mapDnsStatus = MirageComponentStatus.ACTIVE,
                    activeUdpgwPort = null,
                    udpgwTcpOnlyFallback = false,
                    statusNote = "Xray + MapDNS active"
                )
                _runtimeState.value = _runtimeState.value.copy(
                    state = VpnTunnelState.CONNECTED,
                    accessProtocol = MirageAccessProtocol.XRAY,
                    serverName = label,
                    connectedAtMs = System.currentTimeMillis(),
                    fallbackNote = initialStatusNote,
                    errorMessage = null
                )
                startMirageWatchers(attemptToken = attemptToken, mode = ActiveTunMode.XRAY)
                updateNotification()
            } catch (e: CancellationException) {
                if (connectionAttemptSeq == attemptToken) {
                    activeMirageSettings = null
                }
                throw e
            } catch (e: Exception) {
                if (connectionAttemptSeq == attemptToken) {
                    activeMirageSettings = null
                    withContext(Dispatchers.IO) { teardownTunnelResources() }
                    _runtimeState.value = _runtimeState.value.copy(
                        state = VpnTunnelState.ERROR,
                        errorMessage = e.message ?: "Xray failed to start"
                    )
                    _mirageDiagnostics.value = MirageDiagnosticsState(
                        accessProtocol = MirageAccessProtocol.XRAY,
                        transportLabel = transportTag,
                        socks5Status = MirageComponentStatus.ERROR,
                        mapDnsStatus = MirageComponentStatus.ERROR,
                        statusNote = e.message ?: "Xray failed"
                    )
                    updateNotification()
                }
            }
        }
    }

    private fun reloadXraySubprocessSilently(mirageSettings: MirageSettings) {
        val profile = mirageSettings.activeXrayProfile() ?: return
        val attemptToken = connectionAttemptSeq
        activeMirageSettings = mirageSettings
        xrayReloadJob?.cancel()
        xrayReloadInFlight.incrementAndGet()
        xrayReloadJob = serviceScope.launch {
            try {
                _mirageDiagnostics.value = _mirageDiagnostics.value.copy(
                    transportLabel = "Xray (${profile.protocol.label} • ${profile.transport.label})",
                    socks5Status = MirageComponentStatus.STARTING,
                    statusNote = "Reloading Xray profile ${profile.displayName()}…"
                )
                val result = withContext(Dispatchers.IO) {
                    xrayRunner.start(profile)
                }
                if (connectionAttemptSeq != attemptToken || activeTunMode != ActiveTunMode.XRAY) {
                    return@launch
                }
                if (result.isSuccess) {
                    _runtimeState.value = _runtimeState.value.copy(
                        serverName = profile.displayName(),
                        errorMessage = null
                    )
                    _mirageDiagnostics.value = _mirageDiagnostics.value.copy(
                        transportLabel = "Xray (${profile.protocol.label} • ${profile.transport.label})",
                        socks5Status = MirageComponentStatus.READY,
                        statusNote = "Xray + MapDNS active"
                    )
                    updateNotification()
                } else {
                    val err = result.exceptionOrNull()?.message ?: "Xray reload failed"
                    withContext(Dispatchers.IO) { teardownTunnelResources() }
                    _runtimeState.value = _runtimeState.value.copy(
                        state = VpnTunnelState.ERROR,
                        errorMessage = err
                    )
                    _mirageDiagnostics.value = _mirageDiagnostics.value.copy(
                        socks5Status = MirageComponentStatus.ERROR,
                        statusNote = err
                    )
                    updateNotification()
                }
            } finally {
                if (xrayReloadInFlight.decrementAndGet() < 0) {
                    xrayReloadInFlight.set(0)
                }
            }
        }
    }

    private fun establishMirageTunInterface(
        sessionName: String,
        settings: VpnSettings,
        mtu: Int
    ): ParcelFileDescriptor {
        val builder = Builder()
        builder.setSession(sessionName)
        builder.addAddress(InetAddress.getByName(DEFAULT_CLIENT_IP), 32)
        builder.addDnsServer(InetAddress.getByName(Tun2SocksBridge.MAPDNS_ADDRESS))
        applyRoutes(builder, settings, listOf(Tun2SocksBridge.MAPDNS_ADDRESS))
        // Ensure MapDNS virtual subnet 198.18.0.0/15 reaches TUN even under LAN bypass / split routes.
        runCatching { builder.addRoute(InetAddress.getByName(Tun2SocksBridge.MAPDNS_NETWORK), 15) }
        applySplitTunneling(builder, settings)
        builder.setMtu(mtu)
        return builder.establish()
            ?: throw IllegalStateException("Failed to establish TUN interface for $sessionName")
    }

    private fun startMirageWatchers(attemptToken: Long, mode: ActiveTunMode) {
        mirageStatsWatchJob?.cancel()
        mirageStatsWatchJob = serviceScope.launch {
            var childCrashRestartAttempted = false
            while (isActive &&
                connectionAttemptSeq == attemptToken &&
                activeTunMode == mode &&
                _runtimeState.value.state == VpnTunnelState.CONNECTED
            ) {
                delay(2_500L)
                if (connectionAttemptSeq != attemptToken || activeTunMode != mode) break

                val nativeRunning = Tun2SocksBridge.isRunning()
                if (!nativeRunning) {
                    withContext(Dispatchers.IO) { teardownTunnelResources() }
                    _runtimeState.value = _runtimeState.value.copy(
                        state = VpnTunnelState.ERROR,
                        errorMessage = "tun2socks native engine stopped unexpectedly"
                    )
                    _mirageDiagnostics.value = _mirageDiagnostics.value.copy(
                        mapDnsStatus = MirageComponentStatus.ERROR,
                        statusNote = "tun2socks stopped"
                    )
                    updateNotification()
                    break
                }

                if (mode == ActiveTunMode.BYEDPI && !byeDpiRunner.isAlive) {
                    if (!childCrashRestartAttempted) {
                        childCrashRestartAttempted = true
                        _mirageDiagnostics.value = _mirageDiagnostics.value.copy(
                            socks5Status = MirageComponentStatus.DOWN,
                            statusNote = "ByeDPI exited; attempting recovery…"
                        )
                        val restarted = activeMirageSettings?.let {
                            withContext(Dispatchers.IO) { byeDpiRunner.start(it.byeDpiConfig).isSuccess }
                        } ?: false
                        if (restarted) {
                            _mirageDiagnostics.value = _mirageDiagnostics.value.copy(
                                socks5Status = MirageComponentStatus.READY,
                                statusNote = "ByeDPI recovered"
                            )
                            continue
                        }
                    }
                    withContext(Dispatchers.IO) { teardownTunnelResources() }
                    _runtimeState.value = _runtimeState.value.copy(
                        state = VpnTunnelState.ERROR,
                        errorMessage = "ByeDPI process terminated unexpectedly"
                    )
                    _mirageDiagnostics.value = _mirageDiagnostics.value.copy(
                        socks5Status = MirageComponentStatus.DOWN,
                        mapDnsStatus = MirageComponentStatus.OFF,
                        statusNote = "ByeDPI terminated"
                    )
                    updateNotification()
                    break
                }

                if (mode == ActiveTunMode.XRAY && xrayReloadInFlight.get() == 0 && !xrayRunner.isAlive) {
                    if (!childCrashRestartAttempted) {
                        childCrashRestartAttempted = true
                        _mirageDiagnostics.value = _mirageDiagnostics.value.copy(
                            socks5Status = MirageComponentStatus.DOWN,
                            statusNote = "Xray exited; attempting recovery…"
                        )
                        val profile = activeMirageSettings?.activeXrayProfile()
                        val restarted = if (profile != null) {
                            withContext(Dispatchers.IO) { xrayRunner.start(profile).isSuccess }
                        } else false
                        if (restarted) {
                            _mirageDiagnostics.value = _mirageDiagnostics.value.copy(
                                socks5Status = MirageComponentStatus.READY,
                                statusNote = "Xray recovered"
                            )
                            continue
                        }
                    }
                    withContext(Dispatchers.IO) { teardownTunnelResources() }
                    _runtimeState.value = _runtimeState.value.copy(
                        state = VpnTunnelState.ERROR,
                        errorMessage = "Xray process terminated unexpectedly"
                    )
                    _mirageDiagnostics.value = _mirageDiagnostics.value.copy(
                        socks5Status = MirageComponentStatus.DOWN,
                        mapDnsStatus = MirageComponentStatus.OFF,
                        statusNote = "Xray terminated"
                    )
                    updateNotification()
                    break
                }

                if (mode == ActiveTunMode.SLOWDNS_SSH && !slowDnsAdapter.isAlive) {
                    withContext(Dispatchers.IO) { teardownTunnelResources() }
                    _runtimeState.value = _runtimeState.value.copy(
                        state = VpnTunnelState.ERROR,
                        errorMessage = "SlowDNS (DNSTT) process terminated unexpectedly"
                    )
                    _mirageDiagnostics.value = _mirageDiagnostics.value.copy(
                        socks5Status = MirageComponentStatus.DOWN,
                        mapDnsStatus = MirageComponentStatus.OFF,
                        activeUdpgwPort = null,
                        statusNote = "DNSTT terminated"
                    )
                    updateNotification()
                    break
                }

                if ((mode == ActiveTunMode.TUNNEL_CORE || mode == ActiveTunMode.SLOWDNS_SSH) &&
                    !mirageSshEngine.isConnected
                ) {
                    withContext(Dispatchers.IO) { teardownTunnelResources() }
                    _runtimeState.value = _runtimeState.value.copy(
                        state = VpnTunnelState.ERROR,
                        errorMessage = "SSH transport disconnected"
                    )
                    _mirageDiagnostics.value = _mirageDiagnostics.value.copy(
                        socks5Status = MirageComponentStatus.DOWN,
                        mapDnsStatus = MirageComponentStatus.OFF,
                        activeUdpgwPort = null,
                        statusNote = "SSH transport lost"
                    )
                    updateNotification()
                    break
                }

                val hasUdpgw = mode == ActiveTunMode.TUNNEL_CORE || mode == ActiveTunMode.SLOWDNS_SSH
                val tunStats = withContext(Dispatchers.IO) { Tun2SocksBridge.getStats() }
                val liveUdpgwPort = if (hasUdpgw) udpgwClient.activePort.value else null
                val cur = _runtimeState.value
                if (tunStats.rxBytes != cur.bytesRx ||
                    tunStats.txBytes != cur.bytesTx ||
                    liveUdpgwPort != cur.activeUdpgwPort
                ) {
                    _runtimeState.value = cur.copy(
                        bytesRx = tunStats.rxBytes,
                        bytesTx = tunStats.txBytes,
                        activeUdpgwPort = liveUdpgwPort
                    )
                    updateNotification()
                }
                if (hasUdpgw) {
                    _mirageDiagnostics.value = _mirageDiagnostics.value.copy(
                        activeUdpgwPort = liveUdpgwPort,
                        udpgwTcpOnlyFallback = udpgwClient.tcpOnlyFallback.value
                    )
                }
            }
        }

        mirageAutoPingJob?.cancel()
        mirageAutoPingJob = serviceScope.launch(Dispatchers.IO) {
            while (isActive &&
                connectionAttemptSeq == attemptToken &&
                activeTunMode == mode &&
                _runtimeState.value.state == VpnTunnelState.CONNECTED
            ) {
                val rttMs = probeAutoPingViaSocks5()
                _mirageDiagnostics.value = _mirageDiagnostics.value.copy(
                    autoPingMs = rttMs,
                    autoPingTimedOut = rttMs == null,
                    socks5Status = if (mode == ActiveTunMode.BYEDPI && !byeDpiRunner.isAlive) {
                        MirageComponentStatus.DOWN
                    } else if (mode == ActiveTunMode.XRAY && xrayReloadInFlight.get() == 0 && !xrayRunner.isAlive) {
                        MirageComponentStatus.DOWN
                    } else if ((mode == ActiveTunMode.TUNNEL_CORE || mode == ActiveTunMode.SLOWDNS_SSH) &&
                        localSocks5Server?.isListening != true
                    ) {
                        MirageComponentStatus.DOWN
                    } else {
                        MirageComponentStatus.READY
                    }
                )
                delay(10_000L)
            }
        }
    }

    private fun probeAutoPingViaSocks5(): Long? {
        return runCatching {
            val startNs = SystemClock.elapsedRealtimeNanos()
            Socket().use { socket ->
                socket.soTimeout = 3_000
                socket.connect(InetSocketAddress("127.0.0.1", 1080), 1_500)
                val out = socket.getOutputStream()
                val input = socket.getInputStream()

                // SOCKS5 greeting (NO AUTH)
                out.write(byteArrayOf(0x05, 0x01, 0x00))
                out.flush()
                val greet = ByteArray(2)
                if (input.read(greet) != 2 || greet[0] != 0x05.toByte() || greet[1] != 0x00.toByte()) {
                    return null
                }

                // SOCKS5 CONNECT 1.1.1.1:443
                out.write(byteArrayOf(0x05, 0x01, 0x00, 0x01, 1, 1, 1, 1, 0x01, 0xBB.toByte()))
                out.flush()
                val replyHead = ByteArray(4)
                var read = 0
                while (read < 4) {
                    val n = input.read(replyHead, read, 4 - read)
                    if (n < 0) return null
                    read += n
                }
                if (replyHead[1] != 0x00.toByte()) return null
                // Drain remaining address+port bytes per ATYP
                val remLen = when (replyHead[3].toInt() and 0xFF) {
                    0x01 -> 6
                    0x04 -> 18
                    0x03 -> (input.read().coerceAtLeast(0)) + 2
                    else -> throw EOFException("Unknown ATYP")
                }
                val rem = ByteArray(remLen)
                var remRead = 0
                while (remRead < remLen) {
                    val n = input.read(rem, remRead, remLen - remRead)
                    if (n < 0) break
                    remRead += n
                }
            }
            ((SystemClock.elapsedRealtimeNanos() - startNs) / 1_000_000L).coerceAtLeast(1L)
        }.getOrNull()
    }

    private fun connectTunnel(
        forceReconnect: Boolean = false,
        initialStatusNote: String? = null
    ) {
        val desiredIdentity = buildDesiredConnectionIdentity()
        if (!forceReconnect && isWireGuardSessionActiveOrConnecting(desiredIdentity)) {
            updateNotification()
            return
        }

        shieldRefreshJob?.cancel()
        shieldRefreshJob = null
        val previousConnectionJob = connectionJob
        previousConnectionJob?.cancel()
        val attemptToken = ++connectionAttemptSeq
        activeStandaloneIdentity = null
        activeConnectionIdentity = desiredIdentity
        lastKnownHandshakeSec = 0L
        lastKnownHandshakeNsec = 0L
        lastKnownRxBytes = 0L
        connectStartTimeMs = SystemClock.elapsedRealtime()
        consecutiveHandshakeMisses = 0

        connectionJob = serviceScope.launch {
            val settings = vault.getSettings()
            val selectedProfileId = settings.selectedProfileId
            val allProfiles = vault.getProfiles()
            val profile = if (!selectedProfileId.isNullOrBlank()) {
                allProfiles.find { it.id == selectedProfileId }
            } else null

            val initialServerLabel = when {
                profile != null -> profile.name
                settings.selectedCountry.equals(VpnSettings.FASTEST_SERVER_CODE, ignoreCase = true) ->
                    getString(R.string.vpn_country_fastest)
                else -> settings.selectedCountry
            }
            val initialFallback = initialStatusNote ?: if (profile == null) {
                getString(R.string.vpn_latency_probing)
            } else null

            _runtimeState.value = VpnRuntimeState(
                state = VpnTunnelState.CONNECTING,
                serverName = initialServerLabel,
                fallbackNote = initialFallback,
                errorMessage = null
            )
            updateNotification()

            try {
                withContext(Dispatchers.IO) {
                    previousConnectionJob?.join()
                    teardownTunnelResources()
                }

                if (profile != null) {
                    establishImportedProfileTunnel(
                        profile = profile,
                        settings = settings,
                        attemptToken = attemptToken,
                        initialStatusNote = initialStatusNote
                    )
                } else if (allProfiles.isNotEmpty()) {
                    val (fastestProfile, probeFallbackNote) = selectFastestImportedProfile(allProfiles)
                    establishImportedProfileTunnel(
                        profile = fastestProfile,
                        settings = settings,
                        attemptToken = attemptToken,
                        initialStatusNote = initialStatusNote,
                        initialFallbackNote = probeFallbackNote
                    )
                } else {
                    throw IllegalStateException(getString(R.string.vpn_no_profiles_error))
                }
            } catch (e: CancellationException) {
                if (connectionAttemptSeq == attemptToken) {
                    activeConnectionIdentity = null
                }
                throw e
            } catch (e: Exception) {
                if (connectionAttemptSeq == attemptToken) {
                    activeConnectionIdentity = null
                    withContext(Dispatchers.IO) {
                        teardownTunnelResources()
                    }
                    activeTunMode = ActiveTunMode.NONE
                    wireGuardWithShieldProxy = false
                    _runtimeState.value = _runtimeState.value.copy(
                        state = VpnTunnelState.ERROR,
                        errorMessage = e.message ?: "Tunnel connection error"
                    )
                    updateNotification()
                }
            }
        }
    }

    private fun buildProtocolsToAttempt(
        effectiveProtocol: VpnProtocol,
        lastGoodKey: String
    ): List<VpnProtocol> {
        if (effectiveProtocol != VpnProtocol.SMART) {
            return listOf(effectiveProtocol)
        }
        val defaultOrder = listOf(
            VpnProtocol.WIREGUARD_UDP,
            VpnProtocol.WIREGUARD_TCP,
            VpnProtocol.STEALTH
        )
        val lastGood = vault.getLastGoodProtocol(lastGoodKey)
        return if (lastGood != null && lastGood in defaultOrder) {
            listOf(lastGood) + defaultOrder.filter { it != lastGood }
        } else {
            defaultOrder
        }
    }

    private suspend fun establishImportedProfileTunnel(
        profile: WireGuardProfile,
        settings: VpnSettings,
        attemptToken: Long,
        initialStatusNote: String? = null,
        initialFallbackNote: String? = null
    ) = withContext(Dispatchers.IO) {
        if (settings.splitTunnelEnabled) {
            SplitTunnelRuleValidator.preResolveEntries(settings.splitTunnelWhitelist, settings.ipv6Support)
            SplitTunnelRuleValidator.preResolveEntries(settings.splitTunnelBlocklist, settings.ipv6Support)
        }

        val effectiveProtocol = resolveEffectiveProtocol(settings)
        val lastGoodKey = "profile:${profile.id}|${profile.endpoint.trim()}"
        val protocolsToAttempt = buildProtocolsToAttempt(effectiveProtocol, lastGoodKey)

        val upstreamDnsList = resolveTunnelDnsStrings(settings, profile.dns)
        val allowedSrc = profile.interfaceAddress
            .split(",")
            .map { it.trim().substringBefore("/") }
            .filter { it.isNotBlank() }
            .joinToString(",")

        val originalEndpoint = profile.endpoint.trim()
        val hasExplicitPort = originalEndpoint.contains(":") &&
            (!originalEndpoint.startsWith("[") || originalEndpoint.contains("]:"))
        val host = if (hasExplicitPort) originalEndpoint.substringBeforeLast(":") else originalEndpoint
        val originalPort = if (hasExplicitPort) {
            originalEndpoint.substringAfterLast(":").toIntOrNull() ?: 51820
        } else 51820

        var lastError = "Failed to establish tunnel"

        for (proto in protocolsToAttempt) {
            val port = if (proto == VpnProtocol.WIREGUARD_UDP) originalPort else 443
            val endpoint = "$host:$port"
            val socketType = proto.transmissionParam

            val wgConfig = buildString {
                append("private_key=").append(KeyConversion.toHex(profile.privateKey)).append("\n")
                append("public_key=").append(KeyConversion.toHex(profile.publicKey)).append("\n")
                append("endpoint=").append(endpoint).append("\n")
                append("persistent_keepalive_interval=25\n")
                append("replace_allowed_ips=true\n")
                val allowed = profile.allowedIPs.split(",")
                for (a in allowed) {
                    val at = a.trim()
                    if (at.isNotBlank()) append("allowed_ip=").append(at).append("\n")
                }
            }

            withContext(Dispatchers.Main) {
                _runtimeState.value = VpnRuntimeState(
                    state = VpnTunnelState.CONNECTING,
                    serverName = profile.name,
                    countryCode = null,
                    countryName = "Imported Profile",
                    exitIpV4 = host.removeSurrounding("[", "]"),
                    protocolInUse = proto,
                    fallbackNote = initialStatusNote ?: initialFallbackNote ?: getProtocolAttemptNote(proto)
                )
                updateNotification()
            }

            val handle = try {
                startWireGuardWithOptionalShield(
                    attemptToken = attemptToken,
                    sessionName = "Sanctum: ${profile.name}",
                    addresses = profile.interfaceAddress.split(","),
                    ipv6Address = null,
                    upstreamDnsList = upstreamDnsList,
                    settings = settings,
                    wgConfig = wgConfig,
                    socketType = socketType,
                    allowedSrc = allowedSrc
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                lastError = "${proto.readableName}: ${e.message ?: "Failed to start tunnel"}"
                teardownTunnelResources()
                continue
            }

            when (val result = awaitHandshake(handle, proto)) {
                is HandshakeResult.Success -> {
                    vault.saveLastGoodProtocol(lastGoodKey, proto)
                    lastKnownHandshakeSec = maxOf(lastKnownHandshakeSec, result.stats.lastHandshakeSec)
                    lastKnownHandshakeNsec = maxOf(lastKnownHandshakeNsec, result.stats.lastHandshakeNsec)
                    lastKnownRxBytes = maxOf(lastKnownRxBytes, result.stats.rxBytes)
                    withContext(Dispatchers.Main) {
                        _runtimeState.value = _runtimeState.value.copy(
                            state = VpnTunnelState.CONNECTED,
                            protocolInUse = proto,
                            bytesRx = result.stats.rxBytes,
                            bytesTx = result.stats.txBytes,
                            connectedAtMs = System.currentTimeMillis(),
                            fallbackNote = initialFallbackNote,
                            errorMessage = null
                        )
                        startStatsTracker(handle)
                        triggerDeferredInAppTrackerScanIfNeeded()
                        updateNotification()
                    }
                    return@withContext
                }
                is HandshakeResult.Failure -> {
                    lastError = result.errorMessage
                    teardownTunnelResources()
                }
            }
        }

        withContext(Dispatchers.Main) {
            if (connectionAttemptSeq == attemptToken) {
                activeConnectionIdentity = null
            }
            lastKnownHandshakeSec = 0L
            lastKnownHandshakeNsec = 0L
            lastKnownRxBytes = 0L
            activeTunMode = ActiveTunMode.NONE
            wireGuardWithShieldProxy = false
            _runtimeState.value = _runtimeState.value.copy(
                state = VpnTunnelState.ERROR,
                protocolInUse = null,
                fallbackNote = null,
                errorMessage = lastError
            )
            updateNotification()
        }
    }

    private fun closePfdSafely(pfd: ParcelFileDescriptor?, label: String) {
        if (pfd == null) return
        val isValid = runCatching { pfd.fileDescriptor.valid() }.getOrDefault(false)
        if (!isValid) {
            Log.w(TAG, "Skipping close for already-closed or detached PFD [$label]")
            return
        }
        runCatching { pfd.close() }.onFailure { err ->
            Log.w(TAG, "Failed closing PFD [$label]: ${err.message}")
        }
    }

    private fun turnOnWireGuardWithDetachedTun(
        tunPfd: ParcelFileDescriptor,
        wgConfig: String,
        socketType: String,
        protector: SocketProtector,
        allowedSrc: String
    ): Int {
        // detachFd() transfers sole ownership of the native fd into wireguard-go (`wgTurnOn` ->
        // `os.NewFile` -> `tun.CreateTUNFromFile`), which closes it on initialization failure or
        // on `wgTurnOff(handle)`. Calling `adoptFd().close()` afterward triggers fdsan double-close.
        val wgFdInt = tunPfd.detachFd()
        val handle = WgAndroid.wgTurnOn("SanctumWG", wgFdInt, wgConfig, socketType, protector, allowedSrc, 0)
        if (handle < 0) {
            throw IllegalStateException("WireGuard tunnel initialization failed ($handle)")
        }
        return handle
    }

    private fun startWireGuardWithOptionalShield(
        attemptToken: Long,
        sessionName: String,
        addresses: List<String>,
        ipv6Address: String?,
        upstreamDnsList: List<String>,
        settings: VpnSettings,
        wgConfig: String,
        socketType: String,
        allowedSrc: String
    ): Int {
        val protector = object : SocketProtector {
            override fun protectFromVpn(socketFd: Int): Boolean = protect(socketFd)
        }
        val shieldMode = shieldVault.getMode()
        val shieldEnabled = shieldMode.isEnabled

        if (shieldEnabled) {
            BlocklistManager.get(applicationContext).ensureLoaded()
        }

        return synchronized(teardownLock) {
            if (connectionAttemptSeq != attemptToken) {
                throw CancellationException("Tunnel connection attempt superseded")
            }
            teardownTunnelResources()

            if (shieldEnabled) {
                val endpoint = localDnsProxy.prepareEndpoint()

                if (endpoint.isLoopback) {
                    val builder = buildWireGuardVpnBuilder(
                        sessionName = sessionName,
                        addresses = addresses,
                        ipv6Address = ipv6Address,
                        dnsServers = listOf(DnsProxyEndpoint.LOOPBACK_IP),
                        extraFakeDnsRoute = false,
                        settings = settings
                    )
                    val fd = builder.establish() ?: run {
                        localDnsProxy.stop()
                        throw IllegalStateException("Failed to establish TUN interface")
                    }
                    val handle = try {
                        turnOnWireGuardWithDetachedTun(fd, wgConfig, socketType, protector, allowedSrc)
                    } catch (t: Throwable) {
                        localDnsProxy.stop()
                        throw t
                    }
                    tunnelFd = null
                    bridgeProxyFd = null
                    tunnelHandle = handle
                    activeTunMode = ActiveTunMode.WIREGUARD
                    wireGuardWithShieldProxy = true
                    WgAndroid.wgSetNetworkAvailable(handle, true)
                    localDnsProxy.startLoopbackProxy(
                        scope = serviceScope,
                        isStandalone = false,
                        upstreamResolver = { resolveUpstreamDns(vault.getSettings()) },
                        protectUdp = { sock -> protect(sock) },
                        protectTcp = { sock -> protect(sock) },
                        upstreamsResolver = { resolveUpstreamDnsList(vault.getSettings()) }
                    )
                    return@synchronized handle
                }

                val skipBridge = vault.isBridgeUnsupportedForCurrentEnv(applicationContext)
                val diagMessage = if (skipBridge) {
                    "Bridge skipped (unsupported on this kernel/device). Using In-Tunnel Shield DNS."
                } else {
                    // Step-level diagnostics for with-tunnel socketpair bridge
                    var failedStepName = "Step 1: Os.socketpair(AF_UNIX, SOCK_DGRAM)"
                    var proxySidePfd: ParcelFileDescriptor? = null
                    var wgSidePfd: ParcelFileDescriptor? = null
                    var realTunFd: ParcelFileDescriptor? = null
                    var bridgeRejectedByKernel = false
                    val bridgeResult = runCatching {
                        val fd1 = FileDescriptor()
                        val fd2 = FileDescriptor()
                        Os.socketpair(OsConstants.AF_UNIX, OsConstants.SOCK_DGRAM, 0, fd1, fd2)
                        try {
                            proxySidePfd = ParcelFileDescriptor.dup(fd1)
                            wgSidePfd = ParcelFileDescriptor.dup(fd2)
                        } finally {
                            runCatching { Os.close(fd1) }
                            runCatching { Os.close(fd2) }
                        }

                        failedStepName = "Step 2: VpnService.Builder.establish()"
                        val bridgeDnsList = if (settings.ipv6Support) {
                            listOf(DnsProxyEndpoint.TUN_DNS_IP, DnsProxyEndpoint.TUN_DNS_IPV6)
                        } else {
                            listOf(DnsProxyEndpoint.TUN_DNS_IP)
                        }
                        val builder = buildWireGuardVpnBuilder(
                            sessionName = sessionName,
                            addresses = addresses,
                            ipv6Address = ipv6Address,
                            dnsServers = bridgeDnsList,
                            extraFakeDnsRoute = true,
                            extraFakeIpv6DnsRoute = settings.ipv6Support,
                            settings = settings
                        )
                        realTunFd = builder.establish()
                            ?: throw IllegalStateException("Failed to establish TUN interface")

                        failedStepName = "Step 3: WgAndroid.wgTurnOn (ioctl TUNGETIFF on socketpair fd)"
                        val pfdToDetach = wgSidePfd!!
                        wgSidePfd = null
                        val wgFdInt = pfdToDetach.detachFd()
                        val handle = WgAndroid.wgTurnOn(
                            "SanctumWG",
                            wgFdInt,
                            wgConfig,
                            socketType,
                            protector,
                            allowedSrc,
                            0
                        )
                        if (handle < 0) {
                            bridgeRejectedByKernel = true
                            throw IllegalStateException("socketpair rejected ($handle): wireguard-go ioctl(TUNGETIFF) returned ENOTTY on AF_UNIX socket")
                        }

                        failedStepName = "Step 4: startTunBridgeLoop"
                        val establishedTun = realTunFd!!
                        val establishedProxy = proxySidePfd!!
                        realTunFd = null
                        proxySidePfd = null
                        tunnelFd = establishedTun
                        bridgeProxyFd = establishedProxy
                        tunnelHandle = handle
                        activeTunMode = ActiveTunMode.WIREGUARD
                        wireGuardWithShieldProxy = true
                        WgAndroid.wgSetNetworkAvailable(handle, true)

                        val ipv4Upstream = pickFirstIpv4DnsBytes(upstreamDnsList)
                        val ipv6Upstream = pickFirstIpv6DnsBytes(upstreamDnsList)
                        val clientIpv4Bytes = pickFirstClientIpv4Bytes(addresses)
                        startTunBridgeLoop(
                            realTunFd = establishedTun,
                            wgProxyFd = establishedProxy,
                            upstreamIpv4Bytes = ipv4Upstream,
                            upstreamIpv6Bytes = ipv6Upstream,
                            tunnelClientIpv4Bytes = clientIpv4Bytes
                        )
                        localDnsProxy.markTunnelBridgeActive()
                        handle
                    }

                    if (bridgeResult.isSuccess) {
                        return@synchronized bridgeResult.getOrThrow()
                    }

                    val leftoverWg = wgSidePfd
                    wgSidePfd = null
                    closePfdSafely(leftoverWg, "bridge_wgSidePfd")

                    val leftoverProxy = proxySidePfd
                    proxySidePfd = null
                    closePfdSafely(leftoverProxy, "bridge_proxySidePfd")

                    val leftoverRealTun = realTunFd
                    realTunFd = null
                    closePfdSafely(leftoverRealTun, "bridge_realTunFd")

                    if (tunnelHandle >= 0 || tunnelFd != null || bridgeProxyFd != null) {
                        teardownTunnelResources()
                    }

                    if (connectionAttemptSeq != attemptToken) {
                        throw CancellationException("Tunnel connection attempt superseded")
                    }

                    if (bridgeRejectedByKernel) {
                        vault.markBridgeUnsupported(applicationContext)
                    }

                    // Record exact step and cause for Shield Diagnostics display
                    val bridgeEx = bridgeResult.exceptionOrNull()
                    "Bridge failed at [$failedStepName]: ${bridgeEx?.message ?: "Unknown error"}. Switched to In-Tunnel Shield DNS."
                }

                // Best Available Alternative: In-Tunnel Shield DNS Filtering.
                // On Linux kernel 4.19 where wireguard-go requires sole ownership of a true Linux TUN device,
                // we configure the in-tunnel DNS servers to mode-specific filtering resolvers
                // (AdGuard DNS for ads/trackers/malware, Cloudflare Security for malware).
                // All traffic stays inside the encrypted WireGuard tunnel with zero leaks to the ISP.
                val shieldDnsList = resolveShieldTunnelDns(shieldMode, upstreamDnsList)
                val builder = buildWireGuardVpnBuilder(
                    sessionName = sessionName,
                    addresses = addresses,
                    ipv6Address = ipv6Address,
                    dnsServers = shieldDnsList,
                    extraFakeDnsRoute = false,
                    settings = settings
                )
                val fd = builder.establish() ?: throw IllegalStateException("Failed to establish TUN interface")
                val handle = turnOnWireGuardWithDetachedTun(fd, wgConfig, socketType, protector, allowedSrc)
                tunnelFd = null
                bridgeProxyFd = null
                tunnelHandle = handle
                activeTunMode = ActiveTunMode.WIREGUARD
                wireGuardWithShieldProxy = true
                WgAndroid.wgSetNetworkAvailable(handle, true)

                val primaryShieldDns = shieldDnsList.firstOrNull() ?: DEFAULT_DNS
                localDnsProxy.markInTunnelActive(primaryShieldDns, diagMessage)
                return@synchronized handle
            }

            // Standard direct WireGuard TUN (Mirage Shield OFF)
            val builder = buildWireGuardVpnBuilder(
                sessionName = sessionName,
                addresses = addresses,
                ipv6Address = ipv6Address,
                dnsServers = upstreamDnsList,
                extraFakeDnsRoute = false,
                settings = settings
            )
            val fd = builder.establish() ?: throw IllegalStateException("Failed to establish TUN interface")
            val handle = turnOnWireGuardWithDetachedTun(fd, wgConfig, socketType, protector, allowedSrc)
            tunnelFd = null
            bridgeProxyFd = null
            tunnelHandle = handle
            activeTunMode = ActiveTunMode.WIREGUARD
            wireGuardWithShieldProxy = false
            WgAndroid.wgSetNetworkAvailable(handle, true)
            handle
        }
    }

    private fun buildWireGuardVpnBuilder(
        sessionName: String,
        addresses: List<String>,
        ipv6Address: String?,
        dnsServers: List<String>,
        extraFakeDnsRoute: Boolean,
        settings: VpnSettings,
        extraFakeIpv6DnsRoute: Boolean = false
    ): Builder {
        val builder = Builder()
        builder.setSession(sessionName)

        for (addrStr in addresses) {
            val trimmed = addrStr.trim()
            if (trimmed.isEmpty()) continue
            val ipPart = trimmed.substringBefore("/")
            val mask = trimmed.substringAfter("/", "32").toIntOrNull() ?: 32
            runCatching { builder.addAddress(InetAddress.getByName(ipPart), mask) }
        }
        if (!ipv6Address.isNullOrBlank()) {
            runCatching { builder.addAddress(InetAddress.getByName(ipv6Address), 128) }
        } else if (extraFakeIpv6DnsRoute) {
            runCatching { builder.addAddress(InetAddress.getByName(DnsProxyEndpoint.TUN_CLIENT_IPV6), 120) }
        }

        for (dns in dnsServers) {
            val dTrim = dns.trim()
            if (dTrim.isNotEmpty()) {
                runCatching { builder.addDnsServer(InetAddress.getByName(dTrim)) }
            }
        }

        applyRoutes(builder, settings, dnsServers)
        if (extraFakeDnsRoute) {
            runCatching { builder.addRoute(InetAddress.getByName(DnsProxyEndpoint.TUN_DNS_IP), 32) }
        }
        if (extraFakeIpv6DnsRoute) {
            runCatching { builder.addRoute(InetAddress.getByName(DnsProxyEndpoint.TUN_DNS_IPV6), 128) }
        }
        applySplitTunneling(builder, settings)
        val mtu = if (settings.mtu == VpnSettings.ALT_MTU) VpnSettings.ALT_MTU else VpnSettings.DEFAULT_MTU
        builder.setMtu(mtu)
        return builder
    }

    private data class PendingV6DnsQuery(
        val origSrcIp: ByteArray,
        val origDstIp: ByteArray,
        val origSrcPort: Int
    )

    private fun startTunBridgeLoop(
        realTunFd: ParcelFileDescriptor,
        wgProxyFd: ParcelFileDescriptor,
        upstreamIpv4Bytes: ByteArray,
        upstreamIpv6Bytes: ByteArray?,
        tunnelClientIpv4Bytes: ByteArray
    ) {
        val tunWriteLock = Any()
        val wgWriteLock = Any()
        val bridgeStopped = AtomicBoolean(false)
        val tunIn = FileInputStream(realTunFd.fileDescriptor)
        val tunOut = FileOutputStream(realTunFd.fileDescriptor)
        val wgIn = FileInputStream(wgProxyFd.fileDescriptor)
        val wgOut = FileOutputStream(wgProxyFd.fileDescriptor)
        val v6ToV4Lock = Any()
        val pendingV6ToV4Queries = object : LinkedHashMap<Long, PendingV6DnsQuery>(64, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Long, PendingV6DnsQuery>?): Boolean =
                size > 128
        }

        fun writeTun(bytes: ByteArray, len: Int = bytes.size) {
            if (bridgeStopped.get()) return
            synchronized(tunWriteLock) {
                if (!bridgeStopped.get() && tunnelFd === realTunFd) {
                    runCatching { tunOut.write(bytes, 0, len) }
                }
            }
        }

        fun writeWg(bytes: ByteArray, len: Int = bytes.size) {
            if (bridgeStopped.get()) return
            synchronized(wgWriteLock) {
                if (!bridgeStopped.get() && bridgeProxyFd === wgProxyFd) {
                    runCatching { wgOut.write(bytes, 0, len) }
                }
            }
        }

        bridgeOutJob?.cancel()
        bridgeOutJob = serviceScope.launch(Dispatchers.IO) {
            try {
                val buf = ByteArray(MAX_TUN_PACKET_BYTES)
                while (isActive && !bridgeStopped.get()) {
                    val len = try {
                        tunIn.read(buf)
                    } catch (_: Exception) {
                        break
                    }
                    if (len <= 0) continue

                    // 1. DoT (port 853 TCP/UDP) and known DoH IP (port 443 TCP/UDP) bypass prevention
                    val bypassCheck = DnsPacketCodec.checkDoHTunBypass(buf, len)
                    if (bypassCheck != null) {
                        bypassCheck.second?.let { writeTun(it) }
                        continue
                    }

                    // 2. TCP SYN on port 53 across IPv4/IPv6 gets immediate RST+ACK -> fast UDP fallback
                    val tcpRst = DnsPacketCodec.buildTcpRstForSyn(buf, len, setOf(DNS_PORT))
                    if (tcpRst != null) {
                        writeTun(tcpRst)
                        continue
                    }

                    // 3. Intercept IPv4 UDP DNS targeting TUN_DNS_BYTES
                    val udp = DnsPacketCodec.parseIpv4UdpPacket(buf, len)
                    if (udp != null && udp.dstPort == DNS_PORT && udp.dstIp.contentEquals(LocalDnsProxy.TUN_DNS_BYTES)) {
                        val question = DnsPacketCodec.parseDnsQuery(buf, udp.payloadOffset, udp.payloadLen)
                        if (question != null) {
                            val decision = localDnsProxy.evaluateAndRecordIfBlocked(question.domain)
                            if (decision.blocked) {
                                val nx = DnsPacketCodec.buildNxDomainResponse(buf, udp.payloadOffset, udp.payloadLen, question)
                                val resp = DnsPacketCodec.buildIpv4UdpResponse(udp, nx)
                                writeTun(resp)
                                continue
                            }
                        }
                        val rewritten = DnsPacketCodec.rewriteIpv4UdpAddresses(
                            packet = buf,
                            length = len,
                            newSrcIp = null,
                            newDstIp = upstreamIpv4Bytes,
                            preParsed = udp
                        )
                        if (rewritten != null) {
                            writeWg(rewritten)
                        }
                        continue
                    }

                    // 4. Intercept IPv6 UDP DNS targeting TUN_DNS_IPV6_BYTES
                    val udp6 = DnsPacketCodec.parseIpv6UdpPacket(buf, len)
                    if (udp6 != null && udp6.dstPort == DNS_PORT && udp6.dstIp.contentEquals(LocalDnsProxy.TUN_DNS_IPV6_BYTES)) {
                        val question = DnsPacketCodec.parseDnsQuery(buf, udp6.payloadOffset, udp6.payloadLen)
                        if (question != null) {
                            val decision = localDnsProxy.evaluateAndRecordIfBlocked(question.domain)
                            if (decision.blocked) {
                                val nx = DnsPacketCodec.buildNxDomainResponse(buf, udp6.payloadOffset, udp6.payloadLen, question)
                                val resp = DnsPacketCodec.buildIpv6UdpResponse(udp6, nx)
                                writeTun(resp)
                                continue
                            }
                        }
                        if (upstreamIpv6Bytes != null) {
                            val rewritten = DnsPacketCodec.rewriteIpv6UdpAddresses(
                                packet = buf,
                                length = len,
                                newSrcIp = null,
                                newDstIp = upstreamIpv6Bytes,
                                preParsed = udp6
                            )
                            if (rewritten != null) {
                                writeWg(rewritten)
                            }
                        } else if (udp6.payloadLen >= 12) {
                            // 6-to-4 DNS translation over the WireGuard IPv4 DNS endpoint
                            val txId = ((buf[udp6.payloadOffset].toInt() and 0xFF) shl 8) or
                                (buf[udp6.payloadOffset + 1].toInt() and 0xFF)
                            val key = ((txId.toLong() and 0xFFFFL) shl 16) or (udp6.srcPort.toLong() and 0xFFFFL)
                            synchronized(v6ToV4Lock) {
                                pendingV6ToV4Queries[key] = PendingV6DnsQuery(
                                    origSrcIp = udp6.srcIp,
                                    origDstIp = udp6.dstIp,
                                    origSrcPort = udp6.srcPort
                                )
                            }
                            val v4Translated = DnsPacketCodec.buildIpv4UdpPacket(
                                srcIp = tunnelClientIpv4Bytes,
                                dstIp = upstreamIpv4Bytes,
                                srcPort = udp6.srcPort,
                                dstPort = DNS_PORT,
                                udpPayload = buf,
                                udpPayloadLen = udp6.payloadLen,
                                udpPayloadOffset = udp6.payloadOffset
                            )
                            writeWg(v4Translated)
                        }
                        continue
                    }

                    writeWg(buf, len)
                }
            } finally {
                bridgeStopped.set(true)
            }
        }

        bridgeInJob?.cancel()
        bridgeInJob = serviceScope.launch(Dispatchers.IO) {
            try {
                val buf = ByteArray(MAX_TUN_PACKET_BYTES)
                while (isActive && !bridgeStopped.get()) {
                    val len = try {
                        wgIn.read(buf)
                    } catch (_: Exception) {
                        break
                    }
                    if (len <= 0) continue

                    val udp = DnsPacketCodec.parseIpv4UdpPacket(buf, len)
                    if (udp != null && udp.srcPort == DNS_PORT && udp.srcIp.contentEquals(upstreamIpv4Bytes)) {
                        var blockedNx: ByteArray? = null
                        val cnames = DnsPacketCodec.extractCnameTargets(buf, udp.payloadOffset, udp.payloadLen)
                        for (cname in cnames) {
                            if (localDnsProxy.evaluateAndRecordIfBlocked(cname).blocked) {
                                blockedNx = DnsPacketCodec.buildNxDomainFromResponse(buf, udp.payloadOffset, udp.payloadLen)
                                break
                            }
                        }

                        val translatedEntry = if (udp.payloadLen >= 12) {
                            val txId = ((buf[udp.payloadOffset].toInt() and 0xFF) shl 8) or
                                (buf[udp.payloadOffset + 1].toInt() and 0xFF)
                            val key = ((txId.toLong() and 0xFFFFL) shl 16) or (udp.dstPort.toLong() and 0xFFFFL)
                            synchronized(v6ToV4Lock) {
                                pendingV6ToV4Queries.remove(key)
                            }
                        } else null

                        if (translatedEntry != null) {
                            val v6Resp = if (blockedNx != null) {
                                DnsPacketCodec.buildIpv6UdpPacket(
                                    srcIp = translatedEntry.origDstIp,
                                    dstIp = translatedEntry.origSrcIp,
                                    srcPort = DNS_PORT,
                                    dstPort = translatedEntry.origSrcPort,
                                    udpPayload = blockedNx
                                )
                            } else {
                                DnsPacketCodec.buildIpv6UdpPacket(
                                    srcIp = translatedEntry.origDstIp,
                                    dstIp = translatedEntry.origSrcIp,
                                    srcPort = DNS_PORT,
                                    dstPort = translatedEntry.origSrcPort,
                                    udpPayload = buf,
                                    udpPayloadLen = udp.payloadLen,
                                    udpPayloadOffset = udp.payloadOffset
                                )
                            }
                            writeTun(v6Resp)
                            continue
                        }

                        val replyPacket = if (blockedNx != null) {
                            DnsPacketCodec.buildIpv4UdpPacket(
                                srcIp = LocalDnsProxy.TUN_DNS_BYTES,
                                dstIp = udp.dstIp,
                                srcPort = DNS_PORT,
                                dstPort = udp.dstPort,
                                udpPayload = blockedNx
                            )
                        } else {
                            DnsPacketCodec.rewriteIpv4UdpAddresses(
                                packet = buf,
                                length = len,
                                newSrcIp = LocalDnsProxy.TUN_DNS_BYTES,
                                newDstIp = null,
                                preParsed = udp
                            )
                        }
                        if (replyPacket != null) {
                            writeTun(replyPacket)
                            continue
                        }
                    }

                    if (upstreamIpv6Bytes != null) {
                        val udp6 = DnsPacketCodec.parseIpv6UdpPacket(buf, len)
                        if (udp6 != null && udp6.srcPort == DNS_PORT && udp6.srcIp.contentEquals(upstreamIpv6Bytes)) {
                            var blockedNx: ByteArray? = null
                            val cnames = DnsPacketCodec.extractCnameTargets(buf, udp6.payloadOffset, udp6.payloadLen)
                            for (cname in cnames) {
                                if (localDnsProxy.evaluateAndRecordIfBlocked(cname).blocked) {
                                    blockedNx = DnsPacketCodec.buildNxDomainFromResponse(buf, udp6.payloadOffset, udp6.payloadLen)
                                    break
                                }
                            }
                            val replyPacket6 = if (blockedNx != null) {
                                DnsPacketCodec.buildIpv6UdpPacket(
                                    srcIp = LocalDnsProxy.TUN_DNS_IPV6_BYTES,
                                    dstIp = udp6.dstIp,
                                    srcPort = DNS_PORT,
                                    dstPort = udp6.dstPort,
                                    udpPayload = blockedNx
                                )
                            } else {
                                DnsPacketCodec.rewriteIpv6UdpAddresses(
                                    packet = buf,
                                    length = len,
                                    newSrcIp = LocalDnsProxy.TUN_DNS_IPV6_BYTES,
                                    newDstIp = null,
                                    preParsed = udp6
                                )
                            }
                            if (replyPacket6 != null) {
                                writeTun(replyPacket6)
                                continue
                            }
                        }
                    }

                    writeTun(buf, len)
                }
            } finally {
                bridgeStopped.set(true)
            }
        }
    }

    private fun resolveTunnelDnsStrings(settings: VpnSettings, defaultCsv: String?): List<String> {
        if (settings.customDnsEnabled && settings.customDnsServers.isNotEmpty()) {
            return settings.customDnsServers.map { it.trim() }.filter { it.isNotEmpty() }
        }
        val list = (defaultCsv ?: DEFAULT_DNS).split(",").map { it.trim() }.filter { it.isNotEmpty() }
        return list.ifEmpty { listOf(DEFAULT_DNS) }
    }

    private fun resolveShieldTunnelDns(mode: com.sanctum.tower.shield.ShieldMode, fallbackUpstream: List<String>): List<String> {
        return when (mode) {
            com.sanctum.tower.shield.ShieldMode.FULL -> listOf("94.140.14.14", "94.140.15.15") // AdGuard DNS (Malware + Ads + Trackers)
            com.sanctum.tower.shield.ShieldMode.MALWARE_TRACKERS -> listOf("9.9.9.9", "149.112.112.112") // Quad9 (Malware + Trackers)
            com.sanctum.tower.shield.ShieldMode.MALWARE_ONLY -> listOf("1.1.1.2", "1.0.0.2") // Cloudflare Security (Malware only)
            com.sanctum.tower.shield.ShieldMode.OFF -> fallbackUpstream.ifEmpty { listOf(DEFAULT_DNS) }
        }
    }

    private fun pickFirstIpv4DnsBytes(dnsList: List<String>): ByteArray {
        for (item in dnsList) {
            val addr = runCatching { InetAddress.getByName(item.trim()) }.getOrNull()
            if (addr is Inet4Address) return addr.address
        }
        return InetAddress.getByName(DEFAULT_FALLBACK_PUBLIC_DNS).address
    }

    private fun pickFirstIpv6DnsBytes(dnsList: List<String>): ByteArray? {
        for (item in dnsList) {
            val addr = runCatching { InetAddress.getByName(item.trim()) }.getOrNull()
            if (addr is Inet6Address) return addr.address
        }
        return null
    }

    private fun pickFirstClientIpv4Bytes(addresses: List<String>): ByteArray {
        for (raw in addresses) {
            val ip = raw.trim().substringBefore('/')
            if (ip.isEmpty()) continue
            val addr = runCatching { InetAddress.getByName(ip) }.getOrNull()
            if (addr is Inet4Address) return addr.address
        }
        return InetAddress.getByName(DEFAULT_CLIENT_IP).address
    }

    private fun invalidateUpstreamDnsCache() {
        synchronized(upstreamDnsLock) {
            cachedUpstreamDnsList = null
            cachedUpstreamAtElapsedMs = 0L
        }
    }

    private fun resolveUpstreamDns(settings: VpnSettings): InetAddress =
        resolveUpstreamDnsList(settings).first()

    /**
     * Resolves up to 2 upstream IPv4 DNS resolvers of the SAME filtering class for safe racing:
     * - Custom DNS: only user-configured servers (never mixed with unfiltered resolvers)
     * - Network DNS: up to 2 resolvers from the same physical network's LinkProperties
     * - Fallback: 1.1.1.1 + 1.0.0.1 (both unfiltered Cloudflare)
     * Cached up to 30s and invalidated immediately on connectivity/custom-DNS change.
     */
    private fun resolveUpstreamDnsList(settings: VpnSettings): List<InetAddress> {
        val customKey = if (settings.customDnsEnabled && settings.customDnsServers.isNotEmpty()) {
            "custom:" + settings.customDnsServers.joinToString(",") { it.trim() }
        } else {
            "auto"
        }
        val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
        val activeNetKey = runCatching { cm?.activeNetwork?.toString() }.getOrNull() ?: "none"
        val nowElapsed = SystemClock.elapsedRealtime()

        synchronized(upstreamDnsLock) {
            val cached = cachedUpstreamDnsList
            if (!cached.isNullOrEmpty() &&
                (nowElapsed - cachedUpstreamAtElapsedMs) < UPSTREAM_DNS_CACHE_TTL_MS &&
                cachedUpstreamCustomKey == customKey &&
                cachedUpstreamNetworkKey == activeNetKey
            ) {
                return cached
            }
        }

        val resolved = ArrayList<InetAddress>(2)
        if (settings.customDnsEnabled && settings.customDnsServers.isNotEmpty()) {
            for (raw in settings.customDnsServers) {
                val trimmed = raw.trim()
                if (trimmed.isEmpty()) continue
                val addr = runCatching { InetAddress.getByName(trimmed) }.getOrNull()
                if (addr is Inet4Address && resolved.none { it == addr }) {
                    resolved.add(addr)
                    if (resolved.size >= 2) break
                }
            }
        }

        if (resolved.isEmpty() && cm != null) {
            @Suppress("DEPRECATION")
            val candidateNets = buildList {
                cm.activeNetwork?.let { add(it) }
                for (n in cm.allNetworks) {
                    if (n !in this) add(n)
                }
            }
            for (net in candidateNets) {
                val caps = cm.getNetworkCapabilities(net) ?: continue
                if (caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) continue
                if (!caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)) continue
                val lp = cm.getLinkProperties(net) ?: continue
                for (dns in lp.dnsServers) {
                    if (dns is Inet4Address && resolved.none { it == dns }) {
                        resolved.add(dns)
                        if (resolved.size >= 2) break
                    }
                }
                if (resolved.isNotEmpty()) break
            }
        }

        if (resolved.isEmpty()) {
            resolved.add(InetAddress.getByName(DEFAULT_FALLBACK_PUBLIC_DNS))
            resolved.add(InetAddress.getByName(DEFAULT_FALLBACK_SECONDARY_DNS))
        }

        val result = resolved.toList()
        synchronized(upstreamDnsLock) {
            cachedUpstreamDnsList = result
            cachedUpstreamCustomKey = customKey
            cachedUpstreamNetworkKey = activeNetKey
            cachedUpstreamAtElapsedMs = SystemClock.elapsedRealtime()
        }
        return result
    }

    private suspend fun selectFastestImportedProfile(
        profiles: List<WireGuardProfile>
    ): Pair<WireGuardProfile, String?> {
        val currentPoolIds = profiles.map { it.id }.toSet()
        val nowMs = System.currentTimeMillis()

        val hostByProfileId = profiles.associate { it.id to ServerLatencyProber.extractHost(it.endpoint) }
        val hosts = hostByProfileId.values.filter { it.isNotBlank() }.distinct()
        val latencies = ServerLatencyProber.probeTargets(
            context = applicationContext,
            hosts = hosts,
            forceRefresh = true,
            protectSocket = { socket -> protect(socket) }
        )
        val bestProfile = profiles
            .mapNotNull { profile ->
                val host = hostByProfileId[profile.id] ?: return@mapNotNull null
                val ms = latencies[host] ?: return@mapNotNull null
                profile to ms
            }
            .minByOrNull { it.second }
            ?.first

        return if (bestProfile != null) {
            lastFastestImportedProfile = bestProfile
            lastFastestImportedProfileTimeMs = nowMs
            lastFastestImportedProfilePoolIds = currentPoolIds
            bestProfile to null
        } else {
            throw IllegalStateException(getString(R.string.vpn_fastest_no_server_responded))
        }
    }

    private fun applyRoutes(
        builder: Builder,
        settings: VpnSettings,
        dnsServers: List<String>
    ) {
        val whitelistPrefixes = if (settings.splitTunnelEnabled && settings.splitTunnelWhitelist.isNotEmpty()) {
            SplitTunnelRuleValidator.resolveToPrefixes(settings.splitTunnelWhitelist, settings.ipv6Support)
        } else emptyList()

        val blocklistPrefixes = if (settings.splitTunnelEnabled && settings.splitTunnelBlocklist.isNotEmpty()) {
            SplitTunnelRuleValidator.resolveToPrefixes(settings.splitTunnelBlocklist, settings.ipv6Support)
        } else emptyList()

        val routeScopedInclude = settings.splitTunnelEnabled &&
            settings.splitTunnelMode == SplitTunnelMode.INCLUDED &&
            settings.splitTunnelPackages.isEmpty() &&
            whitelistPrefixes.isNotEmpty()

        if (routeScopedInclude) {
            // Included destination-only mode: route only resolved Whitelist targets and tunnel DNS servers
            for ((addr, mask) in whitelistPrefixes) {
                runCatching { builder.addRoute(addr, mask) }
            }
            for (dns in dnsServers) {
                val trimmed = dns.trim()
                if (trimmed.isEmpty()) continue
                runCatching {
                    val addr = InetAddress.getByName(trimmed)
                    val mask = if (addr is Inet4Address) 32 else 128
                    builder.addRoute(addr, mask)
                }
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                for ((addr, mask) in blocklistPrefixes) {
                    excludeRouteApi33(builder, addr, mask)
                }
            }
            return
        }

        if (!settings.lanConnections) {
            // Default: LAN connections OFF -> route everything through tunnel
            builder.addRoute(InetAddress.getByName("0.0.0.0"), 0)
            if (settings.ipv6Support) {
                runCatching { builder.addRoute(InetAddress.getByName("::"), 0) }
            }
        } else {
            // LAN Connections ON -> exclude RFC1918 (10.0.0.0/8, 172.16.0.0/12, 192.168.0.0/16)
            val publicPrefixes = listOf(
                "1.0.0.0" to 8, "2.0.0.0" to 7, "4.0.0.0" to 6, "8.0.0.0" to 7,
                "11.0.0.0" to 8, "12.0.0.0" to 6, "16.0.0.0" to 4, "32.0.0.0" to 3,
                "64.0.0.0" to 2, "128.0.0.0" to 3, "160.0.0.0" to 5, "168.0.0.0" to 6,
                "172.0.0.0" to 12, "172.32.0.0" to 11, "172.64.0.0" to 10, "172.128.0.0" to 9,
                "173.0.0.0" to 8, "174.0.0.0" to 7, "176.0.0.0" to 4, "192.0.0.0" to 9,
                "192.128.0.0" to 11, "192.160.0.0" to 13, "192.169.0.0" to 16,
                "192.170.0.0" to 15, "192.172.0.0" to 14, "192.176.0.0" to 12,
                "192.192.0.0" to 10, "193.0.0.0" to 8, "194.0.0.0" to 7, "196.0.0.0" to 6,
                "200.0.0.0" to 5, "208.0.0.0" to 4
            )
            for ((prefix, mask) in publicPrefixes) {
                runCatching { builder.addRoute(InetAddress.getByName(prefix), mask) }
            }
            if (settings.ipv6Support) {
                // Route all global unicast IPv6 (2000::/3) through the tunnel while keeping
                // LAN ULA (fc00::/7), link-local (fe80::/10), loopback, and multicast on LAN.
                runCatching { builder.addRoute(InetAddress.getByName("2000::"), 3) }
                for (dns in dnsServers) {
                    val addr = runCatching { InetAddress.getByName(dns.trim()) }.getOrNull()
                    if (addr is Inet6Address) {
                        runCatching { builder.addRoute(addr, 128) }
                    }
                }
            }
        }

        // Explicitly add Whitelist IP/CIDR/domain targets into the tunnel (overrides LAN bypass if LAN IP specified)
        for ((addr, mask) in whitelistPrefixes) {
            runCatching { builder.addRoute(addr, mask) }
        }

        // API 33+ supports VpnService.Builder.excludeRoute(IpPrefix) to exclude Blocklist IPs/CIDRs/domains.
        // Older Android versions lack excludeRoute(), so Blocklist entries remain stored-only prior to API 33.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            for ((addr, mask) in blocklistPrefixes) {
                excludeRouteApi33(builder, addr, mask)
            }
        }
    }

    @RequiresApi(Build.VERSION_CODES.TIRAMISU)
    private fun excludeRouteApi33(builder: Builder, address: InetAddress, prefixLength: Int) {
        runCatching { builder.excludeRoute(IpPrefix(address, prefixLength)) }
    }

    private fun applySplitTunneling(builder: Builder, settings: VpnSettings) {
        // Always disallow Sanctum Tower itself to prevent API / control / DNS loops
        runCatching { builder.addDisallowedApplication(BuildConfig.APPLICATION_ID) }

        if (!settings.splitTunnelEnabled || settings.splitTunnelPackages.isEmpty()) {
            return
        }

        when (settings.splitTunnelMode) {
            SplitTunnelMode.EXCLUDED -> {
                for (pkg in settings.splitTunnelPackages) {
                    runCatching { builder.addDisallowedApplication(pkg) }
                }
            }
            SplitTunnelMode.INCLUDED -> {
                for (pkg in settings.splitTunnelPackages) {
                    runCatching { builder.addAllowedApplication(pkg) }
                }
            }
        }
    }

    private data class UapiStats(
        val rxBytes: Long = 0L,
        val txBytes: Long = 0L,
        val lastHandshakeSec: Long = 0L,
        val lastHandshakeNsec: Long = 0L
    ) {
        val hasHandshakeTimestamp: Boolean
            get() = lastHandshakeSec > 0L || lastHandshakeNsec > 0L
    }

    private fun parseUapiStats(config: String?): UapiStats {
        if (config.isNullOrBlank()) return UapiStats()
        var totalRx = 0L
        var totalTx = 0L
        var latestHandshakeSec = 0L
        var latestHandshakeNsec = 0L
        for (line in config.lineSequence()) {
            when {
                line.startsWith("rx_bytes=") -> {
                    totalRx += line.substring(9).trim().toLongOrNull() ?: 0L
                }
                line.startsWith("tx_bytes=") -> {
                    totalTx += line.substring(9).trim().toLongOrNull() ?: 0L
                }
                line.startsWith("last_handshake_time_sec=") -> {
                    val sec = line.substring(24).trim().toLongOrNull() ?: 0L
                    if (sec > latestHandshakeSec) {
                        latestHandshakeSec = sec
                        latestHandshakeNsec = 0L
                    }
                }
                line.startsWith("last_handshake_time_nsec=") -> {
                    val nsec = line.substring(25).trim().toLongOrNull() ?: 0L
                    if (nsec > 0L && (latestHandshakeSec == 0L || nsec > latestHandshakeNsec)) {
                        latestHandshakeNsec = nsec
                    }
                }
            }
        }
        return UapiStats(
            rxBytes = totalRx,
            txBytes = totalTx,
            lastHandshakeSec = latestHandshakeSec,
            lastHandshakeNsec = latestHandshakeNsec
        )
    }

    private sealed interface HandshakeResult {
        data class Success(val stats: UapiStats) : HandshakeResult
        data class Failure(val errorMessage: String) : HandshakeResult
    }

    private fun getProtocolAttemptNote(proto: VpnProtocol): String = when (proto) {
        VpnProtocol.WIREGUARD_UDP -> "Trying WireGuard UDP…"
        VpnProtocol.WIREGUARD_TCP -> "Trying WireGuard TCP…"
        VpnProtocol.STEALTH -> "Trying Stealth…"
        VpnProtocol.SMART -> "Trying WireGuard UDP…"
    }

    private suspend fun awaitHandshake(
        handle: Int,
        proto: VpnProtocol
    ): HandshakeResult = coroutineScope {
        val resultDeferred = CompletableDeferred<HandshakeResult>()
        val attemptLabel = getProtocolAttemptNote(proto).removeSuffix("…")

        val stateListenerJob = launch(Dispatchers.IO) {
            var handshakeFailures = 0
            var firstErrorAtElapsedMs = 0L
            while (isActive && tunnelHandle == handle && !resultDeferred.isCompleted) {
                val wgState = runCatching { WgAndroid.wgGetState(handle) }.getOrDefault(WG_STATE_CLOSED)
                when (wgState) {
                    WG_STATE_CONNECTED -> {
                        val stats = parseUapiStats(runCatching { WgAndroid.wgGetConfig(handle) }.getOrNull())
                        resultDeferred.complete(HandshakeResult.Success(stats))
                        break
                    }
                    WG_STATE_ERROR -> {
                        val nowElapsed = SystemClock.elapsedRealtime()
                        if (handshakeFailures == 0) {
                            firstErrorAtElapsedMs = nowElapsed
                        }
                        handshakeFailures++
                        val errorWindowElapsed = nowElapsed - firstErrorAtElapsedMs
                        if (handshakeFailures >= 3 && errorWindowElapsed >= HANDSHAKE_ERROR_DEBOUNCE_WINDOW_MS) {
                            val stats = parseUapiStats(runCatching { WgAndroid.wgGetConfig(handle) }.getOrNull())
                            val diag = if (stats.txBytes > 0L && stats.rxBytes == 0L) {
                                "${proto.readableName} handshake failed (sent ${formatBytes(stats.txBytes)}, 0 B received from peer)"
                            } else {
                                "${proto.readableName} handshake failed — verify endpoint or key"
                            }
                            resultDeferred.complete(HandshakeResult.Failure(diag))
                            break
                        } else {
                            withContext(Dispatchers.Main) {
                                if (tunnelHandle == handle && !resultDeferred.isCompleted) {
                                    _runtimeState.value = _runtimeState.value.copy(
                                        fallbackNote = "$attemptLabel — retrying (${handshakeFailures.coerceAtMost(3)}/3)…"
                                    )
                                }
                            }
                        }
                    }
                    WG_STATE_WAITING_FOR_NETWORK -> {
                        handshakeFailures = 0
                        firstErrorAtElapsedMs = 0L
                        withContext(Dispatchers.Main) {
                            if (tunnelHandle == handle && !resultDeferred.isCompleted) {
                                _runtimeState.value = _runtimeState.value.copy(
                                    fallbackNote = "$attemptLabel — waiting for network…"
                                )
                            }
                        }
                    }
                    WG_STATE_CLOSED, WG_STATE_DISABLED -> {
                        resultDeferred.complete(
                            HandshakeResult.Failure("${proto.readableName} tunnel closed unexpectedly")
                        )
                        break
                    }
                    else -> {
                        handshakeFailures = 0
                        firstErrorAtElapsedMs = 0L
                    }
                }
                if (!resultDeferred.isCompleted) {
                    delay(HANDSHAKE_POLL_INTERVAL_MS)
                }
            }
        }

        val timeoutJob = launch(Dispatchers.IO) {
            val deadlineMs = SystemClock.elapsedRealtime() + HANDSHAKE_TIMEOUT_MS
            var txZeroRxSinceElapsedMs = 0L
            while (isActive && tunnelHandle == handle && !resultDeferred.isCompleted && SystemClock.elapsedRealtime() < deadlineMs) {
                delay(1000L)
                if (resultDeferred.isCompleted || tunnelHandle != handle) break
                val stats = parseUapiStats(runCatching { WgAndroid.wgGetConfig(handle) }.getOrNull())
                val wgState = runCatching { WgAndroid.wgGetState(handle) }.getOrDefault(WG_STATE_CLOSED)
                if (stats.hasHandshakeTimestamp || wgState == WG_STATE_CONNECTED) {
                    resultDeferred.complete(HandshakeResult.Success(stats))
                    break
                }
                if (stats.txBytes > 0L && stats.rxBytes == 0L) {
                    val nowElapsed = SystemClock.elapsedRealtime()
                    if (txZeroRxSinceElapsedMs == 0L) {
                        txZeroRxSinceElapsedMs = nowElapsed
                    } else if (nowElapsed - txZeroRxSinceElapsedMs >= HANDSHAKE_EARLY_FAIL_NO_RX_MS) {
                        val diag = "${proto.readableName} handshake failed early (sent ${formatBytes(stats.txBytes)}, 0 B received from peer)"
                        resultDeferred.complete(HandshakeResult.Failure(diag))
                        break
                    }
                } else {
                    txZeroRxSinceElapsedMs = 0L
                }
            }
            if (isActive && !resultDeferred.isCompleted && tunnelHandle == handle) {
                val stats = parseUapiStats(runCatching { WgAndroid.wgGetConfig(handle) }.getOrNull())
                val wgState = runCatching { WgAndroid.wgGetState(handle) }.getOrDefault(WG_STATE_CLOSED)
                if (stats.hasHandshakeTimestamp || wgState == WG_STATE_CONNECTED) {
                    resultDeferred.complete(HandshakeResult.Success(stats))
                } else {
                    val diag = if (stats.txBytes > 0L && stats.rxBytes == 0L) {
                        "${proto.readableName} handshake timed out (sent ${formatBytes(stats.txBytes)}, 0 B received — peer unreachable or key rejected)"
                    } else {
                        "${proto.readableName} handshake timed out — no response from peer"
                    }
                    resultDeferred.complete(HandshakeResult.Failure(diag))
                }
            } else if (!resultDeferred.isCompleted) {
                resultDeferred.complete(HandshakeResult.Failure("Connection attempt canceled"))
            }
        }

        try {
            resultDeferred.await()
        } finally {
            stateListenerJob.cancel()
            timeoutJob.cancel()
        }
    }

    private fun startStatsTracker(handle: Int) {
        statsJob?.cancel()
        statsJob = serviceScope.launch {
            var lastNotifiedRx = _runtimeState.value.bytesRx
            var lastNotifiedTx = _runtimeState.value.bytesTx
            var lastNotifiedState = _runtimeState.value.state
            while (isActive && tunnelHandle == handle && _runtimeState.value.state == VpnTunnelState.CONNECTED) {
                delay(STATS_POLL_INTERVAL_MS)
                if (tunnelHandle != handle || _runtimeState.value.state != VpnTunnelState.CONNECTED) break
                val stats = withContext(Dispatchers.IO) {
                    parseUapiStats(runCatching { WgAndroid.wgGetConfig(handle) }.getOrNull())
                }
                if (stats.hasHandshakeTimestamp) {
                    lastKnownHandshakeSec = maxOf(lastKnownHandshakeSec, stats.lastHandshakeSec)
                    lastKnownHandshakeNsec = maxOf(lastKnownHandshakeNsec, stats.lastHandshakeNsec)
                }
                if (stats.rxBytes > lastKnownRxBytes) {
                    lastKnownRxBytes = stats.rxBytes
                }
                val currentRuntime = _runtimeState.value
                if (stats.rxBytes != lastNotifiedRx ||
                    stats.txBytes != lastNotifiedTx ||
                    currentRuntime.state != lastNotifiedState
                ) {
                    lastNotifiedRx = stats.rxBytes
                    lastNotifiedTx = stats.txBytes
                    lastNotifiedState = currentRuntime.state
                    _runtimeState.value = currentRuntime.copy(
                        bytesRx = stats.rxBytes,
                        bytesTx = stats.txBytes
                    )
                    updateNotification()
                }
            }
        }
    }

    private fun updateNotification() {
        val notif = buildNotification(_runtimeState.value)
        val nm = getSystemService(NotificationManager::class.java)
        nm?.notify(NOTIFICATION_ID, notif)
    }

    private fun teardownTunnelResources() = synchronized(teardownLock) {
        // Reverse-stack teardown: cancel workers -> stop tun2socks JNI -> close TUN/WG -> close SOCKS5 -> close UDPGW -> disconnect SSH/ByeDPI -> release locks
        mirageAutoPingJob?.cancel()
        mirageAutoPingJob = null
        mirageStatsWatchJob?.cancel()
        mirageStatsWatchJob = null
        deferredTrackerScanJob?.cancel()
        deferredTrackerScanJob = null
        statsJob?.cancel()
        statsJob = null
        bridgeOutJob?.cancel()
        bridgeOutJob = null
        bridgeInJob?.cancel()
        bridgeInJob = null
        handshakeJob?.cancel()
        handshakeJob = null
        wireGuardWithShieldProxy = false
        lastKnownHandshakeSec = 0L
        lastKnownHandshakeNsec = 0L
        lastKnownRxBytes = 0L
        consecutiveHandshakeMisses = 0

        runCatching { Tun2SocksBridge.stop() }
        runCatching { localDnsProxy.stop() }
        runCatching { shieldVault.flushPendingStats() }

        val handleToClose = tunnelHandle
        tunnelHandle = -1
        if (handleToClose >= 0) {
            runCatching { WgAndroid.wgTurnOff(handleToClose) }
        }

        val proxyFdToClose = bridgeProxyFd
        bridgeProxyFd = null
        closePfdSafely(proxyFdToClose, "bridgeProxyFd")

        val tunFdToClose = tunnelFd
        tunnelFd = null
        closePfdSafely(tunFdToClose, "tunnelFd")

        val socks5ToClose = localSocks5Server
        localSocks5Server = null
        runCatching { socks5ToClose?.stop() }

        xrayReloadJob?.cancel()
        xrayReloadJob = null
        xrayReloadInFlight.set(0)
        runCatching { udpgwClient.disconnect() }
        runCatching { mirageSshEngine.disconnect() }
        runCatching { byeDpiRunner.stop() }
        runCatching { slowDnsAdapter.stop() }
        runCatching { xrayRunner.stop() }
        runCatching { antiKillController.releaseAll() }

        activeTunMode = ActiveTunMode.NONE
    }

    private fun disconnectPrimaryTunnelOnly() {
        shieldRefreshJob?.cancel()
        shieldRefreshJob = null
        deferredTrackerScanJob?.cancel()
        deferredTrackerScanJob = null
        connectionAttemptSeq++
        activeConnectionIdentity = null
        activeMirageSettings = null
        lastKnownHandshakeSec = 0L
        lastKnownHandshakeNsec = 0L
        lastKnownRxBytes = 0L
        connectionJob?.cancel()
        connectionJob = null
        handshakeJob?.cancel()
        handshakeJob = null

        synchronized(teardownLock) {
            if (isPrimaryTunMode()) {
                teardownTunnelResources()
            }
        }

        _runtimeState.value = VpnRuntimeState(
            state = VpnTunnelState.DISCONNECTED,
            accessProtocol = vault.getMirageSettings().accessProtocol,
            fallbackNote = null,
            errorMessage = null
        )
        _mirageDiagnostics.value = MirageDiagnosticsState(
            accessProtocol = vault.getMirageSettings().accessProtocol,
            transportLabel = when (vault.getMirageSettings().accessProtocol) {
                MirageAccessProtocol.BYEDPI -> "ByeDPI (Child)"
                MirageAccessProtocol.TUNNEL_CORE -> "Tunnel Core"
                MirageAccessProtocol.WIREGUARD -> "WireGuard"
                MirageAccessProtocol.SLOWDNS -> "SlowDNS → SSH"
                MirageAccessProtocol.XRAY -> "Xray"
            }
        )
    }

    private fun disconnectAll(@Suppress("UNUSED_PARAMETER") reason: String) {
        shieldRefreshJob?.cancel()
        shieldRefreshJob = null
        deferredTrackerScanJob?.cancel()
        deferredTrackerScanJob = null
        connectionAttemptSeq++
        activeConnectionIdentity = null
        activeMirageSettings = null
        activeStandaloneIdentity = null
        lastKnownHandshakeSec = 0L
        lastKnownHandshakeNsec = 0L
        lastKnownRxBytes = 0L
        connectionJob?.cancel()
        connectionJob = null
        handshakeJob?.cancel()
        handshakeJob = null

        teardownTunnelResources()

        val configuredProtocol = vault.getMirageSettings().accessProtocol
        _runtimeState.value = VpnRuntimeState(
            state = VpnTunnelState.DISCONNECTED,
            accessProtocol = configuredProtocol,
            fallbackNote = null,
            errorMessage = null
        )
        _mirageDiagnostics.value = MirageDiagnosticsState(
            accessProtocol = configuredProtocol,
            transportLabel = when (configuredProtocol) {
                MirageAccessProtocol.BYEDPI -> "ByeDPI (Child)"
                MirageAccessProtocol.TUNNEL_CORE -> "Tunnel Core"
                MirageAccessProtocol.WIREGUARD -> "WireGuard"
                MirageAccessProtocol.SLOWDNS -> "SlowDNS → SSH"
                MirageAccessProtocol.XRAY -> "Xray"
            }
        )
        _shieldRuntimeState.value = ShieldRuntimeState()
    }

    private fun resolveAllUnderlyingDns(context: Context): List<InetAddress> {
        val list = mutableListOf<InetAddress>()
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return list
        @Suppress("DEPRECATION")
        val networks = cm.allNetworks
        for (net in networks) {
            val caps = cm.getNetworkCapabilities(net) ?: continue
            if (caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) continue
            if (!caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)) continue
            val lp = cm.getLinkProperties(net) ?: continue
            list.addAll(lp.dnsServers)
        }
        return list.distinct()
    }

    private fun registerNetworkCallback() {
        val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                invalidateUpstreamDnsCache()
                localDnsProxy.invalidateDnsCache()
            }

            override fun onLost(network: Network) {
                invalidateUpstreamDnsCache()
                localDnsProxy.invalidateDnsCache()
            }

            override fun onLinkPropertiesChanged(network: Network, linkProperties: LinkProperties) {
                invalidateUpstreamDnsCache()
                localDnsProxy.invalidateDnsCache()
            }
        }
        networkCallback = callback
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                cm.registerDefaultNetworkCallback(callback)
            } else {
                val request = NetworkRequest.Builder()
                    .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                    .build()
                cm.registerNetworkCallback(request, callback)
            }
        }.onFailure {
            networkCallback = null
        }
    }

    private fun unregisterNetworkCallback() {
        val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return
        val cb = networkCallback ?: return
        networkCallback = null
        runCatching { cm.unregisterNetworkCallback(cb) }
    }

    private fun registerPrivateDnsObserver() {
        val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean) {
                val pDns = PrivateDnsHelper.getInfo(this@SanctumVpnService)
                invalidateUpstreamDnsCache()
                localDnsProxy.invalidateDnsCache()
                localDnsProxy.setPrivateDnsInfo(pDns.mode, pDns.specifier)
                if (activeTunMode == ActiveTunMode.SHIELD_STANDALONE &&
                    shieldVault.getMode().isEnabled &&
                    VpnService.prepare(this@SanctumVpnService) == null
                ) {
                    if (startForegroundNotification()) {
                        val desired = buildDesiredStandaloneIdentity(pDns = pDns)
                        if (!isStandaloneShieldActiveOrStarting(desired)) {
                            startStandaloneShieldInternal()
                        }
                    }
                }
            }
        }
        privateDnsObserver = observer
        runCatching {
            contentResolver.registerContentObserver(
                Settings.Global.getUriFor("private_dns_mode"),
                false,
                observer
            )
            contentResolver.registerContentObserver(
                Settings.Global.getUriFor("private_dns_specifier"),
                false,
                observer
            )
        }
        val pDns = PrivateDnsHelper.getInfo(this)
        localDnsProxy.setPrivateDnsInfo(pDns.mode, pDns.specifier)
    }

    private fun unregisterPrivateDnsObserver() {
        runCatching {
            privateDnsObserver?.let { contentResolver.unregisterContentObserver(it) }
            privateDnsObserver = null
        }
    }

    override fun onRevoke() {
        vault.setDesiredSessionMode(DesiredVpnSession.NONE)
        disconnectAll("VPN revoked by system")
        stopSelf()
        super.onRevoke()
    }

    override fun onDestroy() {
        if (activeServiceRef === this) {
            activeServiceRef = null
        }
        statsNotifJob?.cancel()
        statsNotifJob = null
        deferredTrackerScanJob?.cancel()
        deferredTrackerScanJob = null
        unregisterNetworkCallback()
        unregisterPrivateDnsObserver()
        disconnectAll("Service destroyed")
        runCatching { shieldVault.flushPendingStats() }
        com.sanctum.tower.frulink.network.FruLinkManager.detachVpnService()
        serviceScope.cancel()
        super.onDestroy()
    }

    private fun formatBytes(bytes: Long): String = when {
        bytes < 1024L -> "$bytes B"
        bytes < 1024L * 1024L -> String.format(Locale.US, "%.1f KB", bytes / 1024.0)
        bytes < 1024L * 1024L * 1024L -> String.format(Locale.US, "%.1f MB", bytes / (1024.0 * 1024.0))
        else -> String.format(Locale.US, "%.2f GB", bytes / (1024.0 * 1024.0 * 1024.0))
    }
}

private object KeyConversion {
    fun toHex(base64Str: String): String {
        val bytes = android.util.Base64.decode(base64Str, android.util.Base64.NO_WRAP)
        val hexChars = "0123456789abcdef"
        val sb = StringBuilder(bytes.size * 2)
        for (b in bytes) {
            val i = b.toInt() and 0xFF
            sb.append(hexChars[i ushr 4])
            sb.append(hexChars[i and 0x0F])
        }
        return sb.toString()
    }
}
