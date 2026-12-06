package com.sanctum.tower.shield

import android.content.Context
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import com.sanctum.tower.vpn.api.CertificatePinning
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import okhttp3.Dns
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.FileInputStream
import java.io.FileOutputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.Locale
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.ThreadFactory
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import javax.net.SocketFactory

class LocalDnsProxy(context: Context) {

    private val appContext = context.applicationContext
    private val vault = ShieldVault.get(appContext)
    private val blocklistManager = BlocklistManager.get(appContext)

    private val _runtimeState = MutableStateFlow(ShieldRuntimeState())
    val runtimeState: StateFlow<ShieldRuntimeState> = _runtimeState.asStateFlow()

    private val queriesSeen = AtomicLong(0L)
    private val queriesBlocked = AtomicLong(0L)
    private val queriesForwarded = AtomicLong(0L)
    @Volatile private var lastQueryDomain: String? = null
    @Volatile private var lastDecision: String? = null
    @Volatile private var lastQueryTimeMs: Long = 0L
    @Volatile private var currentTunState: String = "Inactive"
    @Volatile private var currentPrivateDnsMode: String? = null
    @Volatile private var currentPrivateDnsSpecifier: String? = null
    @Volatile private var currentBridgeDiagnostics: String? = null
    @Volatile private var currentActiveFilterType: String? = null
    @Volatile private var currentInTunnelDnsServer: String? = null
    @Volatile private var lastStateEmitElapsedMs: Long = 0L

    @Volatile private var currentIsStandalone: Boolean = false
    @Volatile private var currentUseDoh: Boolean = false
    @Volatile private var currentDohProviderResolver: () -> DohProvider = { vault.getDohProvider() }
    @Volatile private var dohClient: OkHttpClient? = null
    private val dohClientLock = Any()

    @Volatile
    private var udpSocket: DatagramSocket? = null

    @Volatile
    private var tcpServerSocket: ServerSocket? = null

    private var udpJob: Job? = null
    private var tcpJob: Job? = null
    private var tunLoopJob: Job? = null
    private val proxyLock = Any()

    private class ProtectSocketFailedException(message: String) : IllegalStateException(message)

    private class UpstreamSocketSlot {
        val lock = Any()
        var socket: DatagramSocket? = null
        val sendBuf = ByteArray(MAX_DNS_UDP_BYTES)
        val recvBuf = ByteArray(MAX_DNS_UDP_BYTES)
    }

    private val upstreamPool = Array(UPSTREAM_POOL_SIZE) { UpstreamSocketSlot() }
    private val poolRoundRobin = AtomicInteger(0)
    private val txIdGenerator = AtomicInteger((SystemClock.elapsedRealtime() and 0xFFFF).toInt())
    private val udpBufPool = ConcurrentLinkedQueue<ByteArray>()

    private val raceThreadCounter = AtomicInteger(1)
    private val dnsRaceExecutor = Executors.newCachedThreadPool(
        ThreadFactory { r ->
            Thread(r, "shield-dns-race-${raceThreadCounter.getAndIncrement()}").apply {
                isDaemon = true
            }
        }
    )

    private data class DnsCacheKey(
        val domain: String,
        val qType: Int,
        val qClass: Int,
        val upstreamsKey: String
    )

    private data class CachedDnsEntry(
        val wireResponse: ByteArray,
        val expiresAtElapsedMs: Long
    )

    private val cacheLock = Any()
    private val dnsResponseCache = object : LinkedHashMap<DnsCacheKey, CachedDnsEntry>(
        DNS_CACHE_MAX_ENTRIES,
        0.75f,
        true
    ) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<DnsCacheKey, CachedDnsEntry>?): Boolean =
            size > DNS_CACHE_MAX_ENTRIES
    }

    companion object {
        private const val DNS_PORT = 53
        private const val UPSTREAM_TIMEOUT_MS = 3500
        private const val UPSTREAM_POOL_SIZE = 4
        private const val STATE_EMIT_THROTTLE_MS = 1_000L
        private const val DNS_CACHE_MAX_TTL_SEC = 60L
        private const val DNS_CACHE_MAX_ENTRIES = 256
        private const val MAX_UDP_BUF_POOL = 16
        private const val MAX_DNS_UDP_BYTES = 4096
        private const val MAX_TUN_PACKET_BYTES = 32768
        private const val RCODE_SERVFAIL = 2
        private val DOH_MEDIA_TYPE = "application/dns-message".toMediaType()
        val TUN_DNS_BYTES: ByteArray = byteArrayOf(10, 111, 222.toByte(), 1)
        val TUN_DNS_IPV6_BYTES: ByteArray = byteArrayOf(
            0xFD.toByte(), 0x00, 0x01, 0x11, 0x02, 0x22, 0, 0,
            0, 0, 0, 0, 0, 0, 0, 1
        )
    }

    private fun updateState(
        isRunning: Boolean = _runtimeState.value.isRunning,
        isStandalone: Boolean = _runtimeState.value.isStandalone,
        endpointAddress: String? = _runtimeState.value.endpointAddress,
        usingLoopback: Boolean = _runtimeState.value.usingLoopback,
        errorMessage: String? = _runtimeState.value.errorMessage,
        tunState: String = currentTunState,
        bridgeDiagnostics: String? = currentBridgeDiagnostics,
        activeFilterType: String? = currentActiveFilterType,
        inTunnelDnsServer: String? = currentInTunnelDnsServer,
        force: Boolean = false
    ) {
        currentTunState = tunState
        currentBridgeDiagnostics = bridgeDiagnostics
        currentActiveFilterType = activeFilterType
        currentInTunnelDnsServer = inTunnelDnsServer
        val nowElapsed = SystemClock.elapsedRealtime()
        if (!force && (nowElapsed - lastStateEmitElapsedMs) < STATE_EMIT_THROTTLE_MS) {
            return
        }
        lastStateEmitElapsedMs = nowElapsed
        _runtimeState.value = ShieldRuntimeState(
            isRunning = isRunning,
            isStandalone = isStandalone,
            endpointAddress = endpointAddress,
            usingLoopback = usingLoopback,
            errorMessage = errorMessage,
            tunState = tunState,
            queriesSeen = queriesSeen.get(),
            queriesBlocked = queriesBlocked.get(),
            queriesForwarded = queriesForwarded.get(),
            lastQueryDomain = lastQueryDomain,
            lastDecision = lastDecision,
            lastQueryTimeMs = lastQueryTimeMs,
            privateDnsMode = currentPrivateDnsMode,
            privateDnsSpecifier = currentPrivateDnsSpecifier,
            bridgeDiagnostics = bridgeDiagnostics,
            activeFilterType = activeFilterType,
            inTunnelDnsServer = inTunnelDnsServer
        )
    }

    private fun reportProtectFailure(kind: String) {
        updateState(
            errorMessage = "Shield socket protection failed ($kind) — aborting upstream query to prevent VPN loop",
            force = true
        )
    }

    fun setPrivateDnsInfo(mode: String?, specifier: String?) {
        currentPrivateDnsMode = mode
        currentPrivateDnsSpecifier = specifier
        updateState(force = true)
    }

    fun invalidateDnsCache() {
        synchronized(cacheLock) {
            dnsResponseCache.clear()
        }
    }

    private fun getOrCreateDohClient(protectTcp: (Socket) -> Boolean): OkHttpClient {
        synchronized(dohClientLock) {
            val existing = dohClient
            if (existing != null) return existing
            val protectedFactory = object : SocketFactory() {
                private val delegate = getDefault()

                private fun protectBoundSocket(sock: Socket): Socket {
                    if (!sock.isBound) {
                        runCatching { sock.bind(null) }
                    }
                    if (!protectTcp(sock)) {
                        runCatching { sock.close() }
                        throw ProtectSocketFailedException("DoH")
                    }
                    return sock
                }

                override fun createSocket(): Socket = protectBoundSocket(delegate.createSocket())

                override fun createSocket(host: String, port: Int): Socket {
                    val s = protectBoundSocket(delegate.createSocket())
                    s.connect(InetSocketAddress(host, port))
                    return s
                }

                override fun createSocket(
                    host: String,
                    port: Int,
                    localHost: InetAddress,
                    localPort: Int
                ): Socket {
                    val s = delegate.createSocket()
                    s.bind(InetSocketAddress(localHost, localPort))
                    protectBoundSocket(s)
                    s.connect(InetSocketAddress(host, port))
                    return s
                }

                override fun createSocket(host: InetAddress, port: Int): Socket {
                    val s = protectBoundSocket(delegate.createSocket())
                    s.connect(InetSocketAddress(host, port))
                    return s
                }

                override fun createSocket(
                    address: InetAddress,
                    port: Int,
                    localAddress: InetAddress,
                    localPort: Int
                ): Socket {
                    val s = delegate.createSocket()
                    s.bind(InetSocketAddress(localAddress, localPort))
                    protectBoundSocket(s)
                    s.connect(InetSocketAddress(address, port))
                    return s
                }
            }

            val staticDns = object : Dns {
                override fun lookup(hostname: String): List<InetAddress> {
                    val ips = CertificatePinning.resolveDohBootstrapIps(hostname)
                    if (ips.isEmpty()) {
                        throw UnknownHostException("No pinned static bootstrap IP for DoH host: $hostname")
                    }
                    return ips
                }
            }

            return OkHttpClient.Builder()
                .socketFactory(protectedFactory)
                .dns(staticDns)
                .certificatePinner(CertificatePinning.createDohCertificatePinner())
                .connectTimeout(4, TimeUnit.SECONDS)
                .readTimeout(4, TimeUnit.SECONDS)
                .callTimeout(5, TimeUnit.SECONDS)
                .retryOnConnectionFailure(true)
                .build()
                .also { dohClient = it }
        }
    }

    /**
     * Probes binding 127.0.0.1:53 first. On unprivileged Android devices
     * where binding privileged port 53 throws EACCES, falls back cleanly to TUN-routed IP
     * 10.111.222.1.
     */
    fun prepareEndpoint(): DnsProxyEndpoint = synchronized(proxyLock) {
        stop()
        var tempUdp: DatagramSocket? = null
        val probeUdp = runCatching {
            DatagramSocket(null).also { tempUdp = it }.apply {
                reuseAddress = true
                bind(InetSocketAddress(InetAddress.getByName(DnsProxyEndpoint.LOOPBACK_IP), DNS_PORT))
            }
        }.getOrElse {
            runCatching { tempUdp?.close() }
            null
        }

        return@synchronized if (probeUdp != null) {
            udpSocket = probeUdp
            DnsProxyEndpoint(DnsProxyEndpoint.LOOPBACK_IP, isLoopback = true)
        } else {
            DnsProxyEndpoint(DnsProxyEndpoint.TUN_DNS_IP, isLoopback = false)
        }
    }

    fun startLoopbackProxy(
        scope: CoroutineScope,
        isStandalone: Boolean,
        upstreamResolver: () -> InetAddress,
        protectUdp: (DatagramSocket) -> Boolean,
        protectTcp: (Socket) -> Boolean,
        upstreamsResolver: (() -> List<InetAddress>)? = null,
        useDoh: Boolean = false,
        dohProvider: () -> DohProvider = { vault.getDohProvider() }
    ) {
        val sock = synchronized(proxyLock) { udpSocket } ?: return
        blocklistManager.ensureLoaded()
        currentIsStandalone = isStandalone
        currentUseDoh = isStandalone && useDoh
        currentDohProviderResolver = dohProvider
        val activeProvider = dohProvider()
        val filterDesc = if (currentUseDoh) {
            "Standalone DoH (${activeProvider.displayName}) + Local Filter"
        } else if (isStandalone) {
            "Standalone Custom DNS + Local Filter"
        } else {
            "WireGuard Loopback Proxy + Local Filter"
        }
        currentTunState = if (currentUseDoh) {
            "Established (Loopback + DoH: ${activeProvider.displayName})"
        } else {
            "Established (Loopback: 127.0.0.1:53)"
        }
        updateState(
            isRunning = true,
            isStandalone = isStandalone,
            endpointAddress = DnsProxyEndpoint.LOOPBACK_IP,
            usingLoopback = true,
            errorMessage = null,
            tunState = currentTunState,
            bridgeDiagnostics = null,
            activeFilterType = filterDesc,
            inTunnelDnsServer = if (currentUseDoh) activeProvider.endpointUrl else null,
            force = true
        )

        synchronized(proxyLock) {
            udpJob?.cancel()
            udpJob = scope.launch(Dispatchers.IO) {
                while (isActive && !sock.isClosed) {
                    val buf = udpBufPool.poll() ?: ByteArray(MAX_DNS_UDP_BYTES)
                    try {
                        val packet = DatagramPacket(buf, buf.size)
                        sock.receive(packet)
                        val packetLen = packet.length
                        val clientAddr = packet.address
                        val clientPort = packet.port

                        launch(Dispatchers.IO) {
                            try {
                                val resolvedUpstreams = if (currentUseDoh) {
                                    emptyList()
                                } else {
                                    upstreamsResolver?.invoke()
                                        ?.takeIf { it.isNotEmpty() }
                                        ?: listOf(upstreamResolver())
                                }
                                val reply = handleDnsPayload(
                                    payload = buf,
                                    offset = 0,
                                    length = packetLen,
                                    upstreams = resolvedUpstreams,
                                    protectUdp = protectUdp,
                                    protectTcp = protectTcp
                                )
                                if (reply != null && !sock.isClosed) {
                                    runCatching {
                                        sock.send(DatagramPacket(reply, reply.size, clientAddr, clientPort))
                                    }
                                }
                            } finally {
                                if (udpBufPool.size < MAX_UDP_BUF_POOL) {
                                    udpBufPool.offer(buf)
                                }
                            }
                        }
                    } catch (_: Exception) {
                        if (udpBufPool.size < MAX_UDP_BUF_POOL) {
                            udpBufPool.offer(buf)
                        }
                        if (sock.isClosed) break
                    }
                }
            }

            // Optional TCP passthrough on loopback if port 53 TCP is also permitted
            tcpJob?.cancel()
            tcpJob = scope.launch(Dispatchers.IO) {
                var tempServer: ServerSocket? = null
                val server = runCatching {
                    ServerSocket().also { tempServer = it }.apply {
                        reuseAddress = true
                        bind(InetSocketAddress(InetAddress.getByName(DnsProxyEndpoint.LOOPBACK_IP), DNS_PORT))
                    }
                }.getOrElse {
                    runCatching { tempServer?.close() }
                    null
                } ?: return@launch
                synchronized(proxyLock) {
                    if (udpSocket == null || sock.isClosed) {
                        runCatching { server.close() }
                        return@launch
                    }
                    tcpServerSocket = server
                }

                while (isActive && !server.isClosed) {
                    try {
                        val client = server.accept()
                        launch(Dispatchers.IO) {
                            val primaryUpstream = upstreamsResolver?.invoke()?.firstOrNull() ?: upstreamResolver()
                            relayTcpDns(client, primaryUpstream, protectTcp)
                        }
                    } catch (_: Exception) {
                        if (server.isClosed) break
                    }
                }
            }
        }
    }

    fun startStandaloneTunLoop(
        scope: CoroutineScope,
        tunFd: ParcelFileDescriptor,
        upstreamResolver: () -> InetAddress,
        protectUdp: (DatagramSocket) -> Boolean,
        protectTcp: (Socket) -> Boolean,
        upstreamsResolver: (() -> List<InetAddress>)? = null,
        useDoh: Boolean = false,
        dohProvider: () -> DohProvider = { vault.getDohProvider() }
    ) {
        blocklistManager.ensureLoaded()
        currentIsStandalone = true
        currentUseDoh = useDoh
        currentDohProviderResolver = dohProvider
        val activeProvider = dohProvider()
        val filterDesc = if (useDoh) {
            "Standalone DoH (${activeProvider.displayName}) + Local Filter"
        } else {
            "Standalone Custom DNS + Local Filter"
        }
        currentTunState = if (useDoh) {
            "Established (tun0 + DoH: ${activeProvider.displayName})"
        } else {
            "Established (tun0: 10.111.222.1:53)"
        }
        updateState(
            isRunning = true,
            isStandalone = true,
            endpointAddress = DnsProxyEndpoint.TUN_DNS_IP,
            usingLoopback = false,
            errorMessage = null,
            tunState = currentTunState,
            bridgeDiagnostics = null,
            activeFilterType = filterDesc,
            inTunnelDnsServer = if (useDoh) activeProvider.endpointUrl else null,
            force = true
        )

        tunLoopJob = scope.launch(Dispatchers.IO) {
            val input = FileInputStream(tunFd.fileDescriptor)
            val output = FileOutputStream(tunFd.fileDescriptor)
            val writeLock = Any()
            val readBuffer = ByteArray(MAX_TUN_PACKET_BYTES)

            fun writeToTun(bytes: ByteArray) {
                synchronized(writeLock) {
                    runCatching { output.write(bytes) }
                }
            }

            while (isActive) {
                val len = try {
                    input.read(readBuffer)
                } catch (_: Exception) {
                    break
                }
                if (len <= 0) continue

                // 1. Enforce DoT (port 853 TCP/UDP) and DoH IP (port 443 TCP/UDP) bypass prevention
                val bypassCheck = DnsPacketCodec.checkDoHTunBypass(readBuffer, len)
                if (bypassCheck != null) {
                    bypassCheck.second?.let { writeToTun(it) }
                    continue
                }

                // 2. Reply with TCP RST+ACK to TCP SYN on port 53 so clients fall back immediately to UDP 53
                val tcpRst = DnsPacketCodec.buildTcpRstForSyn(readBuffer, len, setOf(DNS_PORT))
                if (tcpRst != null) {
                    writeToTun(tcpRst)
                    continue
                }

                // 3. Intercept any IPv4 UDP packet destined for port 53
                val ipv4Udp = DnsPacketCodec.parseIpv4UdpPacket(readBuffer, len)
                if (ipv4Udp != null && ipv4Udp.dstPort == DNS_PORT) {
                    val dnsQuery = ByteArray(ipv4Udp.payloadLen)
                    System.arraycopy(readBuffer, ipv4Udp.payloadOffset, dnsQuery, 0, ipv4Udp.payloadLen)
                    launch(Dispatchers.IO) {
                        val resolvedUpstreams = if (useDoh) {
                            emptyList()
                        } else {
                            upstreamsResolver?.invoke()
                                ?.takeIf { it.isNotEmpty() }
                                ?: listOf(upstreamResolver())
                        }
                        val dnsReply = handleDnsPayload(
                            payload = dnsQuery,
                            offset = 0,
                            length = dnsQuery.size,
                            upstreams = resolvedUpstreams,
                            protectUdp = protectUdp,
                            protectTcp = protectTcp
                        )
                        if (dnsReply != null) {
                            val respPacket = DnsPacketCodec.buildIpv4UdpResponse(ipv4Udp, dnsReply)
                            writeToTun(respPacket)
                        }
                    }
                    continue
                }

                // 4. Intercept any IPv6 UDP packet destined for port 53 (handles Android dual-stack queries)
                val ipv6Udp = DnsPacketCodec.parseIpv6UdpPacket(readBuffer, len)
                if (ipv6Udp != null && ipv6Udp.dstPort == DNS_PORT) {
                    val dnsQuery = ByteArray(ipv6Udp.payloadLen)
                    System.arraycopy(readBuffer, ipv6Udp.payloadOffset, dnsQuery, 0, ipv6Udp.payloadLen)
                    launch(Dispatchers.IO) {
                        val resolvedUpstreams = if (useDoh) {
                            emptyList()
                        } else {
                            upstreamsResolver?.invoke()
                                ?.takeIf { it.isNotEmpty() }
                                ?: listOf(upstreamResolver())
                        }
                        val dnsReply = handleDnsPayload(
                            payload = dnsQuery,
                            offset = 0,
                            length = dnsQuery.size,
                            upstreams = resolvedUpstreams,
                            protectUdp = protectUdp,
                            protectTcp = protectTcp
                        )
                        if (dnsReply != null) {
                            val respPacket = DnsPacketCodec.buildIpv6UdpResponse(ipv6Udp, dnsReply)
                            writeToTun(respPacket)
                        }
                    }
                    continue
                }
            }
        }
    }

    fun markTunnelBridgeActive() {
        blocklistManager.ensureLoaded()
        currentIsStandalone = false
        currentUseDoh = false
        currentTunState = "Established (with WireGuard tunnel)"
        updateState(
            isRunning = true,
            isStandalone = false,
            endpointAddress = DnsProxyEndpoint.TUN_DNS_IP,
            usingLoopback = false,
            errorMessage = null,
            tunState = currentTunState,
            bridgeDiagnostics = null,
            activeFilterType = "WireGuard Tunnel Bridge + Local Filter",
            inTunnelDnsServer = null,
            force = true
        )
    }

    fun markInTunnelActive(activeDns: String, diagMessage: String?) {
        blocklistManager.ensureLoaded()
        currentIsStandalone = false
        currentUseDoh = false
        currentTunState = "Active (In-Tunnel WireGuard Filter)"
        updateState(
            isRunning = true,
            isStandalone = false,
            endpointAddress = activeDns,
            usingLoopback = false,
            errorMessage = null,
            tunState = currentTunState,
            bridgeDiagnostics = diagMessage,
            activeFilterType = "In-Tunnel Shield ($activeDns)",
            inTunnelDnsServer = activeDns,
            force = true
        )
    }

    fun markBypassNotice(message: String, diagnostics: String? = null) {
        currentIsStandalone = false
        currentUseDoh = false
        currentTunState = "Failed: $message"
        updateState(
            isRunning = false,
            isStandalone = false,
            endpointAddress = null,
            usingLoopback = false,
            errorMessage = message,
            tunState = currentTunState,
            bridgeDiagnostics = diagnostics ?: message,
            activeFilterType = null,
            inTunnelDnsServer = null,
            force = true
        )
    }

    /**
     * Evaluates a DNS wire payload against BlocklistManager. If blocked, returns an NXDOMAIN
     * response immediately and logs the block in ShieldVault. Otherwise checks the TTL-respecting
     * response cache or forwards upstream (via pinned DoH in Standalone mode, or via protected
     * UDP sockets otherwise), followed by CNAME-cloaking inspection before caching or replying.
     */
    fun handleDnsPayload(
        payload: ByteArray,
        length: Int,
        upstream: InetAddress,
        protectUdp: (DatagramSocket) -> Boolean
    ): ByteArray? = handleDnsPayload(
        payload = payload,
        offset = 0,
        length = length,
        upstreams = listOf(upstream),
        protectUdp = protectUdp,
        protectTcp = { false }
    )

    fun handleDnsPayload(
        payload: ByteArray,
        offset: Int,
        length: Int,
        upstreams: List<InetAddress>,
        protectUdp: (DatagramSocket) -> Boolean,
        protectTcp: (Socket) -> Boolean = { false }
    ): ByteArray? {
        queriesSeen.incrementAndGet()
        val question = DnsPacketCodec.parseDnsQuery(payload, offset, length)
        if (question != null) {
            lastQueryDomain = question.domain
            lastQueryTimeMs = System.currentTimeMillis()
            // Blocked decisions are ALWAYS computed per query and NEVER cached.
            val decision = evaluateAndRecordIfBlocked(question.domain)
            if (decision.blocked) {
                queriesBlocked.incrementAndGet()
                lastDecision = "Blocked (${decision.category?.name ?: "FILTER"})"
                updateState()
                return DnsPacketCodec.buildNxDomainResponse(payload, offset, length, question)
            } else {
                lastDecision = "Allowed"
            }
        }

        val usingDoh = currentIsStandalone && currentUseDoh
        val activeDohProvider = if (usingDoh) currentDohProviderResolver() else null
        val cacheEligible = question != null &&
            question.qClass == 1 &&
            (question.qType == 1 || question.qType == 28) &&
            question.questionEndOffset == length

        val upstreamsKey = if (cacheEligible) {
            if (activeDohProvider != null) {
                "doh:${activeDohProvider.id}"
            } else {
                upstreams.joinToString(",") { it.hostAddress ?: it.toString() }
            }
        } else ""

        if (cacheEligible && question != null) {
            val key = DnsCacheKey(
                domain = question.domain.lowercase(Locale.ROOT),
                qType = question.qType,
                qClass = question.qClass,
                upstreamsKey = upstreamsKey
            )
            val cached = synchronized(cacheLock) {
                val entry = dnsResponseCache[key]
                if (entry != null && SystemClock.elapsedRealtime() < entry.expiresAtElapsedMs) {
                    entry.wireResponse
                } else {
                    if (entry != null) dnsResponseCache.remove(key)
                    null
                }
            }
            if (cached != null && cached.size >= 12) {
                queriesForwarded.incrementAndGet()
                updateState()
                val reply = cached.copyOf()
                reply[0] = payload[offset]
                reply[1] = payload[offset + 1]
                return reply
            }
        }

        queriesForwarded.incrementAndGet()
        updateState()

        val response = if (activeDohProvider != null) {
            forwardDohUpstream(payload, offset, length, activeDohProvider, protectTcp, question)
        } else if (upstreams.size >= 2) {
            forwardUdpUpstreamRace(payload, offset, length, upstreams.take(2), protectUdp)
        } else {
            val target = upstreams.firstOrNull() ?: return null
            forwardUdpUpstream(payload, offset, length, target, protectUdp)
        }

        if (response != null) {
            val cnameNx = checkResponseCnamesBlocked(response)
            if (cnameNx != null) {
                return cnameNx
            }
            if (cacheEligible && question != null) {
                val minTtlSec = DnsPacketCodec.extractMinAnswerTtlSec(response, response.size)
                if (minTtlSec != null && minTtlSec > 0L) {
                    val effectiveTtlMs = minTtlSec.coerceAtMost(DNS_CACHE_MAX_TTL_SEC) * 1_000L
                    val expiresAt = SystemClock.elapsedRealtime() + effectiveTtlMs
                    val key = DnsCacheKey(
                        domain = question.domain.lowercase(Locale.ROOT),
                        qType = question.qType,
                        qClass = question.qClass,
                        upstreamsKey = upstreamsKey
                    )
                    synchronized(cacheLock) {
                        dnsResponseCache[key] = CachedDnsEntry(
                            wireResponse = response.copyOf(),
                            expiresAtElapsedMs = expiresAt
                        )
                    }
                }
            }
        }

        return response
    }

    private fun checkResponseCnamesBlocked(response: ByteArray): ByteArray? {
        val cnames = DnsPacketCodec.extractCnameTargets(response, 0, response.size)
        for (target in cnames) {
            val decision = evaluateAndRecordIfBlocked(target)
            if (decision.blocked) {
                queriesBlocked.incrementAndGet()
                lastQueryDomain = target
                lastDecision = "Blocked (CNAME -> ${decision.category?.name ?: "FILTER"})"
                lastQueryTimeMs = System.currentTimeMillis()
                updateState()
                return DnsPacketCodec.buildNxDomainFromResponse(response, 0, response.size)
            }
        }
        return null
    }

    private fun buildServFailResponse(
        queryPayload: ByteArray,
        offset: Int,
        length: Int,
        question: DnsPacketCodec.DnsQuestion?
    ): ByteArray? {
        if (offset < 0 || length < 12 || offset + length > queryPayload.size) return null
        val respLen = question?.questionEndOffset?.coerceIn(12, length) ?: 12
        val resp = ByteArray(respLen)
        System.arraycopy(queryPayload, offset, resp, 0, respLen)
        val queryFlags = ((queryPayload[offset + 2].toInt() and 0xFF) shl 8) or
            (queryPayload[offset + 3].toInt() and 0xFF)
        val respFlags = 0x8082 or (queryFlags and 0x7900)
        resp[2] = ((respFlags ushr 8) and 0xFF).toByte()
        resp[3] = (respFlags and 0xFF).toByte()
        resp[4] = 0
        resp[5] = if (respLen > 12) 1 else 0
        resp[6] = 0; resp[7] = 0
        resp[8] = 0; resp[9] = 0
        resp[10] = 0; resp[11] = 0
        return resp
    }

    private fun forwardDohUpstream(
        query: ByteArray,
        offset: Int,
        length: Int,
        provider: DohProvider,
        protectTcp: (Socket) -> Boolean,
        question: DnsPacketCodec.DnsQuestion?
    ): ByteArray? {
        if (offset < 0 || length < 12 || length > MAX_DNS_UDP_BYTES || offset + length > query.size) {
            return null
        }
        val clientTxId0 = query[offset]
        val clientTxId1 = query[offset + 1]
        val wireBody = ByteArray(length)
        System.arraycopy(query, offset, wireBody, 0, length)
        // RFC 8484 section 4.1 recommends ID 0 for HTTP requests
        wireBody[0] = 0
        wireBody[1] = 0

        return try {
            val client = getOrCreateDohClient(protectTcp)
            val request = Request.Builder()
                .url(provider.endpointUrl)
                .header("Accept", "application/dns-message")
                .post(wireBody.toRequestBody(DOH_MEDIA_TYPE))
                .build()

            client.newCall(request).execute().use { resp ->
                if (!resp.isSuccessful) {
                    updateState(
                        errorMessage = "DoH upstream error (${provider.displayName}: HTTP ${resp.code}) — plaintext fallback disabled",
                        force = true
                    )
                    return buildServFailResponse(query, offset, length, question)
                }
                val bytes = resp.body?.bytes()
                if (bytes == null || bytes.size < 12) {
                    updateState(
                        errorMessage = "DoH returned invalid DNS payload (${provider.displayName})",
                        force = true
                    )
                    return buildServFailResponse(query, offset, length, question)
                }
                bytes[0] = clientTxId0
                bytes[1] = clientTxId1
                if (_runtimeState.value.errorMessage != null) {
                    updateState(errorMessage = null, force = true)
                }
                bytes
            }
        } catch (_: ProtectSocketFailedException) {
            reportProtectFailure("DoH")
            buildServFailResponse(query, offset, length, question)
        } catch (e: Exception) {
            updateState(
                errorMessage = "DoH query failed (${provider.displayName}: ${e.javaClass.simpleName}) — plaintext fallback disabled",
                force = true
            )
            buildServFailResponse(query, offset, length, question)
        }
    }

    fun evaluateAndRecordIfBlocked(domain: String): BlockDecision {
        val mode = vault.getMode()
        val decision = blocklistManager.evaluate(domain, mode)
        if (decision.blocked && decision.category != null) {
            vault.recordBlockedQuery(domain, decision.category)
        }
        return decision
    }

    private fun forwardUdpUpstreamRace(
        query: ByteArray,
        offset: Int,
        length: Int,
        upstreams: List<InetAddress>,
        protectUdp: (DatagramSocket) -> Boolean
    ): ByteArray? {
        val winner = AtomicReference<ByteArray?>(null)
        val fallback = AtomicReference<ByteArray?>(null)
        val remaining = AtomicInteger(upstreams.size)
        val latch = CountDownLatch(1)

        for (upstream in upstreams) {
            dnsRaceExecutor.execute {
                val resp = forwardUdpUpstream(query, offset, length, upstream, protectUdp)
                if (resp != null && resp.size >= 12) {
                    val rcode = DnsPacketCodec.parseDnsResponseRcode(resp, resp.size)
                    if (rcode != RCODE_SERVFAIL) {
                        if (winner.compareAndSet(null, resp)) {
                            latch.countDown()
                        }
                    } else {
                        fallback.compareAndSet(null, resp)
                    }
                }
                if (remaining.decrementAndGet() == 0) {
                    latch.countDown()
                }
            }
        }

        runCatching { latch.await(UPSTREAM_TIMEOUT_MS + 150L, TimeUnit.MILLISECONDS) }
        return winner.get() ?: fallback.get()
    }

    private fun forwardUdpUpstream(
        query: ByteArray,
        offset: Int,
        length: Int,
        upstream: InetAddress,
        protectUdp: (DatagramSocket) -> Boolean
    ): ByteArray? {
        if (offset < 0 || length < 12 || length > MAX_DNS_UDP_BYTES || offset + length > query.size) {
            return null
        }
        val clientTxId0 = query[offset]
        val clientTxId1 = query[offset + 1]
        val upstreamTxId = txIdGenerator.incrementAndGet() and 0xFFFF
        val slot = upstreamPool[(poolRoundRobin.getAndIncrement() and 0x7FFFFFFF) % UPSTREAM_POOL_SIZE]

        synchronized(slot.lock) {
            val sock = slot.socket?.takeIf { !it.isClosed } ?: runCatching {
                DatagramSocket().also { created ->
                    if (!protectUdp(created)) {
                        runCatching { created.close() }
                        reportProtectFailure("UDP")
                        return@runCatching null
                    }
                    slot.socket = created
                }
            }.getOrNull() ?: return null

            return try {
                System.arraycopy(query, offset, slot.sendBuf, 0, length)
                slot.sendBuf[0] = ((upstreamTxId ushr 8) and 0xFF).toByte()
                slot.sendBuf[1] = (upstreamTxId and 0xFF).toByte()

                val outPacket = DatagramPacket(slot.sendBuf, length, upstream, DNS_PORT)
                sock.send(outPacket)

                val deadlineMs = SystemClock.elapsedRealtime() + UPSTREAM_TIMEOUT_MS
                val inPacket = DatagramPacket(slot.recvBuf, slot.recvBuf.size)
                while (true) {
                    val remainingMs = deadlineMs - SystemClock.elapsedRealtime()
                    if (remainingMs <= 0L) return null
                    sock.soTimeout = remainingMs.toInt().coerceAtLeast(1)
                    inPacket.setLength(slot.recvBuf.size)
                    sock.receive(inPacket)

                    if (inPacket.length < 12) continue
                    val respTxId = ((slot.recvBuf[0].toInt() and 0xFF) shl 8) or (slot.recvBuf[1].toInt() and 0xFF)
                    if (respTxId != upstreamTxId) continue
                    if (inPacket.port != DNS_PORT || inPacket.address != upstream) continue

                    val reply = ByteArray(inPacket.length)
                    System.arraycopy(slot.recvBuf, 0, reply, 0, inPacket.length)
                    reply[0] = clientTxId0
                    reply[1] = clientTxId1
                    return reply
                }
                @Suppress("UNREACHABLE_CODE")
                null
            } catch (_: SocketTimeoutException) {
                null
            } catch (_: Exception) {
                runCatching { sock.close() }
                if (slot.socket === sock) slot.socket = null
                null
            }
        }
    }

    private fun closeUpstreamPool() {
        for (slot in upstreamPool) {
            synchronized(slot.lock) {
                val s = slot.socket
                slot.socket = null
                if (s != null) {
                    runCatching { s.close() }
                }
            }
        }
    }

    private fun relayTcpDns(
        client: Socket,
        upstreamAddr: InetAddress,
        protectTcp: (Socket) -> Boolean
    ) {
        runCatching {
            client.use { c ->
                c.soTimeout = UPSTREAM_TIMEOUT_MS
                val cIn = c.getInputStream()
                val cOut = c.getOutputStream()

                val lenBuf = ByteArray(2)
                if (cIn.read(lenBuf) != 2) return
                val msgLen = ((lenBuf[0].toInt() and 0xFF) shl 8) or (lenBuf[1].toInt() and 0xFF)
                if (msgLen <= 0 || msgLen > 65535) return

                val queryBytes = ByteArray(msgLen)
                var readSoFar = 0
                while (readSoFar < msgLen) {
                    val r = cIn.read(queryBytes, readSoFar, msgLen - readSoFar)
                    if (r < 0) return
                    readSoFar += r
                }

                queriesSeen.incrementAndGet()
                val question = DnsPacketCodec.parseDnsQuery(queryBytes, 0, msgLen)
                if (question != null) {
                    lastQueryDomain = question.domain
                    lastQueryTimeMs = System.currentTimeMillis()
                    val decision = evaluateAndRecordIfBlocked(question.domain)
                    if (decision.blocked) {
                        queriesBlocked.incrementAndGet()
                        lastDecision = "Blocked (${decision.category?.name ?: "FILTER"})"
                        updateState()
                        val nx = DnsPacketCodec.buildNxDomainResponse(queryBytes, 0, msgLen, question)
                        cOut.write(byteArrayOf(((nx.size ushr 8) and 0xFF).toByte(), (nx.size and 0xFF).toByte()))
                        cOut.write(nx)
                        cOut.flush()
                        return
                    } else {
                        lastDecision = "Allowed"
                    }
                }
                queriesForwarded.incrementAndGet()
                updateState()

                if (currentIsStandalone && currentUseDoh) {
                    val provider = currentDohProviderResolver()
                    val dohResp = forwardDohUpstream(queryBytes, 0, msgLen, provider, protectTcp, question)
                        ?: return
                    val finalResp = checkResponseCnamesBlocked(dohResp) ?: dohResp
                    cOut.write(
                        byteArrayOf(
                            ((finalResp.size ushr 8) and 0xFF).toByte(),
                            (finalResp.size and 0xFF).toByte()
                        )
                    )
                    cOut.write(finalResp)
                    cOut.flush()
                    return
                }

                Socket().use { up ->
                    runCatching { up.bind(null) }
                    if (!protectTcp(up)) {
                        reportProtectFailure("TCP")
                        return
                    }
                    up.soTimeout = UPSTREAM_TIMEOUT_MS
                    up.connect(InetSocketAddress(upstreamAddr, DNS_PORT), UPSTREAM_TIMEOUT_MS)
                    val uOut = up.getOutputStream()
                    val uIn = up.getInputStream()
                    uOut.write(lenBuf)
                    uOut.write(queryBytes)
                    uOut.flush()

                    val respLenBuf = ByteArray(2)
                    if (uIn.read(respLenBuf) != 2) return
                    val respLen = ((respLenBuf[0].toInt() and 0xFF) shl 8) or (respLenBuf[1].toInt() and 0xFF)
                    if (respLen <= 0 || respLen > 65535) return

                    val respBytes = ByteArray(respLen)
                    var rTotal = 0
                    while (rTotal < respLen) {
                        val r = uIn.read(respBytes, rTotal, respLen - rTotal)
                        if (r < 0) return
                        rTotal += r
                    }
                    val cnameNx = checkResponseCnamesBlocked(respBytes)
                    if (cnameNx != null) {
                        cOut.write(
                            byteArrayOf(
                                ((cnameNx.size ushr 8) and 0xFF).toByte(),
                                (cnameNx.size and 0xFF).toByte()
                            )
                        )
                        cOut.write(cnameNx)
                    } else {
                        cOut.write(respLenBuf)
                        cOut.write(respBytes)
                    }
                    cOut.flush()
                }
            }
        }
    }

    fun stop() = synchronized(proxyLock) {
        udpJob?.cancel()
        udpJob = null
        tcpJob?.cancel()
        tcpJob = null
        tunLoopJob?.cancel()
        tunLoopJob = null
        currentIsStandalone = false
        currentUseDoh = false
        synchronized(dohClientLock) {
            dohClient?.dispatcher?.executorService?.shutdown()
            dohClient?.connectionPool?.evictAll()
            dohClient = null
        }
        val uSock = udpSocket
        udpSocket = null
        if (uSock != null) {
            runCatching { uSock.close() }
        }
        val tSock = tcpServerSocket
        tcpServerSocket = null
        if (tSock != null) {
            runCatching { tSock.close() }
        }
        closeUpstreamPool()
        invalidateDnsCache()
        udpBufPool.clear()
        vault.flushPendingStats()
        currentTunState = "Inactive"
        updateState(
            isRunning = false,
            isStandalone = false,
            endpointAddress = null,
            usingLoopback = false,
            errorMessage = null,
            tunState = currentTunState,
            bridgeDiagnostics = null,
            activeFilterType = null,
            inTunnelDnsServer = null,
            force = true
        )
    }
}
