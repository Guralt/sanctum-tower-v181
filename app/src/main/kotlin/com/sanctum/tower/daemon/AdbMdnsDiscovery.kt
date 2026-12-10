package com.sanctum.tower.daemon

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Build
import android.util.Log
import androidx.annotation.RequiresApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.net.Inet4Address
import java.net.InetAddress
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

data class DiscoveredAdbEndpoint(
    val serviceName: String,
    val serviceType: String,
    val host: String,
    val port: Int
)

/**
 * Discovers Wireless Debugging pairing and ADB connect ports over mDNS via [NsdManager].
 *
 * Hardened for modern Android:
 * - Uses [NsdManager.ServiceInfoCallback] on API 34+ for live address updates.
 * - Serializes legacy `resolveService` calls on API 30-33 to prevent `FAILURE_ALREADY_ACTIVE`.
 * - Normalizes service type suffixes and prefers IPv4 / loopback addresses over link-local IPv6.
 */
class AdbMdnsDiscovery(context: Context) {

    companion object {
        private const val TAG = "AdbMdnsDiscovery"
        const val SERVICE_TYPE_PAIRING = "_adb-tls-pairing._tcp."
        const val SERVICE_TYPE_CONNECT = "_adb-tls-connect._tcp."

        internal fun normalizeServiceType(rawType: String): String {
            val trimmed = rawType.trim()
            return if (trimmed.endsWith(".")) trimmed else "$trimmed."
        }

        internal fun selectPreferredHost(addresses: List<InetAddress>): String? {
            val candidates = addresses.filter { address ->
                val raw = address.hostAddress?.substringBefore('%') ?: return@filter false
                raw.isNotBlank() && !raw.equals("0.0.0.0") && !raw.equals("::")
            }
            if (candidates.isEmpty()) return null

            val chosen = candidates.firstOrNull { it is Inet4Address && it.isLoopbackAddress }
                ?: candidates.firstOrNull { it is Inet4Address && !it.isLinkLocalAddress }
                ?: candidates.firstOrNull { it is Inet4Address }
                ?: candidates.firstOrNull { it.isLoopbackAddress }
                ?: candidates.firstOrNull { !it.isLinkLocalAddress }
                ?: candidates.first()

            return chosen.hostAddress?.substringBefore('%')?.takeIf { it.isNotBlank() }
        }
    }

    private data class PendingResolve(
        val serviceInfo: NsdServiceInfo,
        val expectedType: String,
        val targetFlow: MutableStateFlow<List<DiscoveredAdbEndpoint>>
    )

    private val nsdManager = context.applicationContext.getSystemService(Context.NSD_SERVICE) as? NsdManager
    private val started = AtomicBoolean(false)
    private val lock = Any()
    private val resolveExecutor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "SanctumAdbMdns").apply { isDaemon = true }
    }

    private val _pairingEndpoints = MutableStateFlow<List<DiscoveredAdbEndpoint>>(emptyList())
    val pairingEndpoints: StateFlow<List<DiscoveredAdbEndpoint>> = _pairingEndpoints.asStateFlow()

    private val _connectEndpoints = MutableStateFlow<List<DiscoveredAdbEndpoint>>(emptyList())
    val connectEndpoints: StateFlow<List<DiscoveredAdbEndpoint>> = _connectEndpoints.asStateFlow()

    private val _isDiscovering = MutableStateFlow(false)
    val isDiscovering: StateFlow<Boolean> = _isDiscovering.asStateFlow()

    private val _lastError = MutableStateFlow<String?>(null)
    val lastError: StateFlow<String?> = _lastError.asStateFlow()

    private var pairingListener: NsdManager.DiscoveryListener? = null
    private var connectListener: NsdManager.DiscoveryListener? = null

    private val pendingResolves = ArrayDeque<PendingResolve>()
    private var resolvingLegacy = false

    // Stored as Any to avoid referencing API 34 NsdManager.ServiceInfoCallback directly in field types on older runtimes
    private val activeCallbacks = mutableMapOf<String, Any>()
    private val activeOwners = mutableSetOf<String>()

    fun acquire(owner: String) {
        val shouldStart = synchronized(activeOwners) {
            activeOwners.add(owner)
            activeOwners.size == 1
        }
        if (shouldStart) {
            start()
        }
    }

    fun release(owner: String) {
        val shouldStop = synchronized(activeOwners) {
            activeOwners.remove(owner)
            activeOwners.isEmpty()
        }
        if (shouldStop) {
            stop()
        }
    }

    fun start() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            _lastError.value = "Wireless Debugging mDNS discovery requires Android 11 or higher."
            return
        }
        val manager = nsdManager
        if (manager == null) {
            _lastError.value = "Network Service Discovery (NsdManager) is unavailable on this device."
            return
        }
        if (!started.compareAndSet(false, true)) return

        _lastError.value = null
        _isDiscovering.value = true

        val pairingType = normalizeServiceType(SERVICE_TYPE_PAIRING)
        val connectType = normalizeServiceType(SERVICE_TYPE_CONNECT)

        val pairing = createDiscoveryListener(pairingType, _pairingEndpoints)
        val connect = createDiscoveryListener(connectType, _connectEndpoints)
        pairingListener = pairing
        connectListener = connect

        runCatching {
            manager.discoverServices(pairingType, NsdManager.PROTOCOL_DNS_SD, pairing)
        }.onFailure {
            Log.w(TAG, "Failed to start pairing mDNS discovery", it)
            _lastError.value = "Pairing mDNS start failed: ${it.message ?: it.javaClass.simpleName}"
        }
        runCatching {
            manager.discoverServices(connectType, NsdManager.PROTOCOL_DNS_SD, connect)
        }.onFailure {
            Log.w(TAG, "Failed to start connect mDNS discovery", it)
            if (_lastError.value == null) {
                _lastError.value = "Connect mDNS start failed: ${it.message ?: it.javaClass.simpleName}"
            }
        }
    }

    fun stop() {
        if (!started.compareAndSet(true, false)) return
        _isDiscovering.value = false

        pairingListener?.let { listener ->
            runCatching { nsdManager?.stopServiceDiscovery(listener) }
        }
        connectListener?.let { listener ->
            runCatching { nsdManager?.stopServiceDiscovery(listener) }
        }
        pairingListener = null
        connectListener = null

        synchronized(lock) {
            pendingResolves.clear()
            resolvingLegacy = false
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            unregisterAllServiceCallbacks()
        } else {
            synchronized(activeCallbacks) {
                activeCallbacks.clear()
            }
        }
    }

    fun restartDiscovery() {
        stop()
        _pairingEndpoints.value = emptyList()
        _connectEndpoints.value = emptyList()
        val hasOwners = synchronized(activeOwners) { activeOwners.isNotEmpty() }
        if (hasOwners) {
            start()
        }
    }

    private fun createDiscoveryListener(
        expectedType: String,
        targetFlow: MutableStateFlow<List<DiscoveredAdbEndpoint>>
    ): NsdManager.DiscoveryListener {
        return object : NsdManager.DiscoveryListener {
            override fun onStartDiscoveryFailed(serviceType: String?, errorCode: Int) {
                Log.w(TAG, "Start discovery failed ($serviceType): $errorCode")
                _lastError.value = "mDNS discovery start failed ($expectedType): code $errorCode"
            }

            override fun onStopDiscoveryFailed(serviceType: String?, errorCode: Int) {
                Log.w(TAG, "Stop discovery failed ($serviceType): $errorCode")
            }

            override fun onDiscoveryStarted(serviceType: String?) {
                Log.d(TAG, "mDNS discovery started: $serviceType")
            }

            override fun onDiscoveryStopped(serviceType: String?) {
                Log.d(TAG, "mDNS discovery stopped: $serviceType")
            }

            override fun onServiceFound(serviceInfo: NsdServiceInfo) {
                if (!started.get()) return
                val foundType = runCatching { normalizeServiceType(serviceInfo.serviceType) }
                    .getOrDefault(expectedType)
                if (foundType != expectedType) {
                    Log.d(TAG, "Ignoring mismatched service type $foundType (expected $expectedType)")
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                    registerServiceInfoCallbackApi34(serviceInfo, expectedType, targetFlow)
                } else {
                    enqueueLegacyResolve(PendingResolve(serviceInfo, expectedType, targetFlow))
                }
            }

            override fun onServiceLost(serviceInfo: NsdServiceInfo) {
                val lostName = serviceInfo.serviceName
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                    unregisterServiceCallbackApi34(callbackKey(expectedType, lostName))
                }
                removeEndpoint(targetFlow, lostName)
            }
        }
    }

    private fun callbackKey(serviceType: String, serviceName: String): String =
        "$serviceType|$serviceName"

    @RequiresApi(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
    private fun registerServiceInfoCallbackApi34(
        serviceInfo: NsdServiceInfo,
        expectedType: String,
        targetFlow: MutableStateFlow<List<DiscoveredAdbEndpoint>>
    ) {
        val manager = nsdManager ?: return
        val key = callbackKey(expectedType, serviceInfo.serviceName)

        synchronized(activeCallbacks) {
            if (activeCallbacks.containsKey(key)) return
            val callback = object : NsdManager.ServiceInfoCallback {
                override fun onServiceInfoCallbackRegistrationFailed(errorCode: Int) {
                    Log.w(TAG, "ServiceInfoCallback registration failed for ${serviceInfo.serviceName}: $errorCode")
                    synchronized(activeCallbacks) {
                        activeCallbacks.remove(key)
                    }
                    _lastError.value = "mDNS callback failed (${serviceInfo.serviceName}): code $errorCode"
                }

                override fun onServiceUpdated(updatedInfo: NsdServiceInfo) {
                    val host = selectPreferredHost(updatedInfo.hostAddresses) ?: return
                    val port = updatedInfo.port
                    if (port !in 1..65535) return
                    upsertEndpoint(
                        targetFlow,
                        DiscoveredAdbEndpoint(
                            serviceName = updatedInfo.serviceName,
                            serviceType = expectedType,
                            host = host,
                            port = port
                        )
                    )
                }

                override fun onServiceLost() {
                    removeEndpoint(targetFlow, serviceInfo.serviceName)
                }

                override fun onServiceInfoCallbackUnregistered() {
                    synchronized(activeCallbacks) {
                        activeCallbacks.remove(key)
                    }
                }
            }
            activeCallbacks[key] = callback
            runCatching {
                manager.registerServiceInfoCallback(serviceInfo, resolveExecutor, callback)
            }.onFailure {
                activeCallbacks.remove(key)
                Log.w(TAG, "Failed to register ServiceInfoCallback for ${serviceInfo.serviceName}", it)
            }
        }
    }

    @RequiresApi(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
    private fun unregisterServiceCallbackApi34(key: String) {
        val manager = nsdManager ?: return
        val callback = synchronized(activeCallbacks) {
            activeCallbacks.remove(key)
        } as? NsdManager.ServiceInfoCallback ?: return
        runCatching { manager.unregisterServiceInfoCallback(callback) }
    }

    @RequiresApi(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
    private fun unregisterAllServiceCallbacks() {
        val manager = nsdManager ?: return
        val entries = synchronized(activeCallbacks) {
            val copy = activeCallbacks.values.toList()
            activeCallbacks.clear()
            copy
        }
        entries.forEach { raw ->
            (raw as? NsdManager.ServiceInfoCallback)?.let { cb ->
                runCatching { manager.unregisterServiceInfoCallback(cb) }
            }
        }
    }

    private fun enqueueLegacyResolve(item: PendingResolve) {
        synchronized(lock) {
            if (!started.get()) return
            pendingResolves.removeAll {
                it.expectedType == item.expectedType &&
                    it.serviceInfo.serviceName == item.serviceInfo.serviceName
            }
            pendingResolves.addLast(item)
            if (resolvingLegacy) return
            resolvingLegacy = true
        }
        pumpLegacyResolveQueue()
    }

    @Suppress("DEPRECATION")
    private fun pumpLegacyResolveQueue() {
        val next = synchronized(lock) {
            if (!started.get()) {
                pendingResolves.clear()
                resolvingLegacy = false
                null
            } else {
                pendingResolves.removeFirstOrNull().also {
                    if (it == null) resolvingLegacy = false
                }
            }
        } ?: return

        val manager = nsdManager
        if (manager == null) {
            synchronized(lock) { resolvingLegacy = false }
            return
        }

        val finished = AtomicBoolean(false)
        val advanceQueue = {
            if (finished.compareAndSet(false, true)) {
                pumpLegacyResolveQueue()
            }
        }

        runCatching {
            manager.resolveService(next.serviceInfo, object : NsdManager.ResolveListener {
                override fun onResolveFailed(info: NsdServiceInfo, errorCode: Int) {
                    Log.d(TAG, "mDNS resolve failed for ${info.serviceName}: $errorCode")
                    advanceQueue()
                }

                override fun onServiceResolved(resolved: NsdServiceInfo) {
                    val addresses = extractAddressesCompat(resolved)
                    val host = selectPreferredHost(addresses)
                    val port = resolved.port
                    if (host != null && port in 1..65535) {
                        upsertEndpoint(
                            next.targetFlow,
                            DiscoveredAdbEndpoint(
                                serviceName = resolved.serviceName,
                                serviceType = next.expectedType,
                                host = host,
                                port = port
                            )
                        )
                    }
                    advanceQueue()
                }
            })
        }.onFailure {
            Log.w(TAG, "Legacy resolveService threw for ${next.serviceInfo.serviceName}", it)
            advanceQueue()
        }
    }

    @Suppress("DEPRECATION")
    private fun extractAddressesCompat(info: NsdServiceInfo): List<InetAddress> {
        val result = mutableListOf<InetAddress>()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            runCatching { result.addAll(info.hostAddresses) }
        }
        runCatching { info.host }?.getOrNull()?.let { legacyHost ->
            if (!result.contains(legacyHost)) result.add(legacyHost)
        }
        return result
    }

    private fun upsertEndpoint(
        targetFlow: MutableStateFlow<List<DiscoveredAdbEndpoint>>,
        entry: DiscoveredAdbEndpoint
    ) {
        val updated = targetFlow.value.filterNot { it.serviceName == entry.serviceName } + entry
        targetFlow.value = updated
        _lastError.value = null
    }

    private fun removeEndpoint(
        targetFlow: MutableStateFlow<List<DiscoveredAdbEndpoint>>,
        serviceName: String
    ) {
        targetFlow.value = targetFlow.value.filterNot { it.serviceName == serviceName }
    }
}
