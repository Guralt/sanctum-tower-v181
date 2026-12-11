package com.sanctum.tower.transfer.network

import android.content.Context
import android.net.wifi.WifiManager
import android.os.SystemClock
import com.sanctum.tower.transfer.model.DiscoveredDevice
import com.sanctum.tower.transfer.model.RegisterDtoV2
import com.sanctum.tower.transfer.model.TransferProtocol
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.net.DatagramPacket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.MulticastSocket
import java.net.NetworkInterface
import java.nio.charset.StandardCharsets
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

class MulticastDiscoveryManager(
    context: Context,
    private val localInfoProvider: () -> RegisterDtoV2
) {
    private val appContext = context.applicationContext
    private val running = AtomicBoolean(false)
    private val peers = ConcurrentHashMap<String, DiscoveredDevice>()

    private val _devices = MutableStateFlow<List<DiscoveredDevice>>(emptyList())
    val devices: StateFlow<List<DiscoveredDevice>> = _devices.asStateFlow()

    private var scope: CoroutineScope? = null
    private var announceJob: Job? = null
    private var pruneJob: Job? = null
    private var listenThread: Thread? = null

    @Volatile
    private var listenSocket: MulticastSocket? = null

    @Volatile
    private var multicastLock: WifiManager.MulticastLock? = null

    fun start() {
        if (!running.compareAndSet(false, true)) return

        peers.clear()
        _devices.value = emptyList()

        val wifiManager = appContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
        multicastLock = runCatching {
            wifiManager?.createMulticastLock("SanctumTower:NeuralTransfer")?.apply {
                setReferenceCounted(false)
                acquire()
            }
        }.getOrNull()

        val newScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        scope = newScope

        listenThread = Thread(::runListenLoop, "NeuralTransferMulticastListen").apply {
            isDaemon = true
            start()
        }

        announceJob = newScope.launch {
            while (isActive && running.get()) {
                sendMulticastAnnouncement()
                delay(ANNOUNCE_INTERVAL_MS)
            }
        }

        pruneJob = newScope.launch {
            while (isActive && running.get()) {
                delay(PRUNE_INTERVAL_MS)
                val cutoff = SystemClock.elapsedRealtime() - PEER_STALE_MS
                var changed = false
                val iterator = peers.entries.iterator()
                while (iterator.hasNext()) {
                    val entry = iterator.next()
                    if (entry.value.lastSeenMs < cutoff) {
                        iterator.remove()
                        changed = true
                    }
                }
                if (changed) {
                    emitSortedPeers()
                }
            }
        }
    }

    fun refreshNow() {
        if (!running.get()) return
        scope?.launch {
            sendMulticastAnnouncement()
        }
    }

    fun upsertPeerFromHttp(dto: RegisterDtoV2, ip: String) {
        if (ip.isBlank()) return
        val ownFingerprint = localInfoProvider().fingerprint
        if (dto.fingerprint.equals(ownFingerprint, ignoreCase = true)) return
        if (!dto.protocol.equals(TransferProtocol.PROTOCOL_HTTPS, ignoreCase = true)) return

        val key = dto.fingerprint.lowercase()
        peers[key] = DiscoveredDevice(
            fingerprint = dto.fingerprint,
            alias = dto.alias,
            deviceModel = dto.deviceModel,
            deviceType = dto.deviceType,
            ip = ip,
            port = dto.port,
            lastSeenMs = SystemClock.elapsedRealtime(),
            isSanctum = dto.sanctum
        )
        emitSortedPeers()
    }

    fun stop() {
        if (!running.compareAndSet(true, false)) return

        announceJob?.cancel()
        announceJob = null
        pruneJob?.cancel()
        pruneJob = null
        scope?.cancel()
        scope = null

        runCatching { listenSocket?.close() }
        listenSocket = null
        listenThread = null

        runCatching {
            if (multicastLock?.isHeld == true) {
                multicastLock?.release()
            }
        }
        multicastLock = null

        peers.clear()
        _devices.value = emptyList()
    }

    private fun runListenLoop() {
        val groupAddress = runCatching {
            InetAddress.getByName(TransferProtocol.MULTICAST_IPV4_GROUP)
        }.getOrNull() ?: return

        val socket = try {
            MulticastSocket(null).apply {
                reuseAddress = true
                bind(InetSocketAddress(TransferProtocol.DEFAULT_PORT))
            }
        } catch (_: Throwable) {
            return
        }
        listenSocket = socket

        val groupSocketAddress = InetSocketAddress(groupAddress, TransferProtocol.DEFAULT_PORT)
        val joinedIfaces = activeIpv4MulticastInterfaces()
        var joinedAny = false
        for (iface in joinedIfaces) {
            val ok = runCatching {
                socket.joinGroup(groupSocketAddress, iface)
                true
            }.getOrDefault(false)
            if (ok) joinedAny = true
        }
        if (!joinedAny) {
            @Suppress("DEPRECATION")
            runCatching { socket.joinGroup(groupAddress) }
        }

        val buffer = ByteArray(64 * 1024)
        while (running.get() && !socket.isClosed) {
            try {
                val packet = DatagramPacket(buffer, buffer.size)
                socket.receive(packet)
                val payload = String(packet.data, packet.offset, packet.length, StandardCharsets.UTF_8)
                val json = runCatching { JSONObject(payload) }.getOrNull() ?: continue
                val dto = RegisterDtoV2.fromJson(json) ?: continue
                val own = localInfoProvider()
                if (dto.fingerprint.equals(own.fingerprint, ignoreCase = true)) continue
                if (!dto.protocol.equals(TransferProtocol.PROTOCOL_HTTPS, ignoreCase = true)) continue

                val senderIp = TransferHttpsServer.normalizeIp(packet.address)
                if (senderIp.isBlank()) continue

                val key = dto.fingerprint.lowercase()
                val isNew = !peers.containsKey(key)
                peers[key] = DiscoveredDevice(
                    fingerprint = dto.fingerprint,
                    alias = dto.alias,
                    deviceModel = dto.deviceModel,
                    deviceType = dto.deviceType,
                    ip = senderIp,
                    port = dto.port,
                    lastSeenMs = SystemClock.elapsedRealtime(),
                    isSanctum = dto.sanctum
                )
                emitSortedPeers()

                if (isNew) {
                    sendUnicastReply(packet.address, own)
                }
            } catch (_: Throwable) {
                if (!running.get()) break
            }
        }
    }

    private fun sendMulticastAnnouncement() {
        val group = runCatching {
            InetAddress.getByName(TransferProtocol.MULTICAST_IPV4_GROUP)
        }.getOrNull() ?: return
        val bytes = localInfoProvider()
            .toJson(includeAnnounce = false)
            .toString()
            .toByteArray(StandardCharsets.UTF_8)

        val interfaces = activeIpv4MulticastInterfaces()
        runCatching {
            MulticastSocket().use { socket ->
                socket.timeToLive = 4
                if (interfaces.isEmpty()) {
                    val packet = DatagramPacket(bytes, bytes.size, group, TransferProtocol.DEFAULT_PORT)
                    socket.send(packet)
                } else {
                    for (iface in interfaces) {
                        runCatching {
                            socket.networkInterface = iface
                            val packet = DatagramPacket(bytes, bytes.size, group, TransferProtocol.DEFAULT_PORT)
                            socket.send(packet)
                        }
                    }
                }
            }
        }
    }

    private fun sendUnicastReply(targetAddress: InetAddress, ownInfo: RegisterDtoV2) {
        val bytes = ownInfo
            .toJson(includeAnnounce = false)
            .toString()
            .toByteArray(StandardCharsets.UTF_8)
        runCatching {
            MulticastSocket().use { socket ->
                val packet = DatagramPacket(bytes, bytes.size, targetAddress, TransferProtocol.DEFAULT_PORT)
                socket.send(packet)
            }
        }
    }

    private fun activeIpv4MulticastInterfaces(): List<NetworkInterface> {
        val all = runCatching { Collections.list(NetworkInterface.getNetworkInterfaces()) }.getOrDefault(emptyList())
        return all.filter { iface ->
            runCatching {
                iface.isUp &&
                    !iface.isLoopback &&
                    iface.supportsMulticast() &&
                    Collections.list(iface.inetAddresses).any { it is Inet4Address && !it.isLoopbackAddress }
            }.getOrDefault(false)
        }.sortedByDescending { iface ->
            val name = iface.name.lowercase()
            when {
                name.startsWith("wlan") || name.startsWith("ap") -> 3
                name.startsWith("eth") -> 2
                else -> 1
            }
        }
    }

    private fun emitSortedPeers() {
        _devices.value = peers.values.sortedWith(
            compareBy<DiscoveredDevice> { it.alias.lowercase() }.thenBy { it.ip }
        )
    }

    companion object {
        private const val ANNOUNCE_INTERVAL_MS = 5_000L
        private const val PRUNE_INTERVAL_MS = 10_000L
        private const val PEER_STALE_MS = 90_000L
    }
}
