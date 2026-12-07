package com.sanctum.tower.shizuku

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Build
import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.atomic.AtomicBoolean

data class DiscoveredAdbEndpoint(
    val serviceName: String,
    val serviceType: String,
    val host: String,
    val port: Int
)

/**
 * Discovers Wireless Debugging pairing and ADB connect ports over mDNS via {@link NsdManager}.
 */
class AdbMdnsDiscovery(context: Context) {

    companion object {
        private const val TAG = "AdbMdnsDiscovery"
        const val SERVICE_TYPE_PAIRING = "_adb-tls-pairing._tcp."
        const val SERVICE_TYPE_CONNECT = "_adb-tls-connect._tcp."
    }

    private val nsdManager = context.applicationContext.getSystemService(Context.NSD_SERVICE) as? NsdManager
    private val started = AtomicBoolean(false)

    private val _pairingEndpoints = MutableStateFlow<List<DiscoveredAdbEndpoint>>(emptyList())
    val pairingEndpoints: StateFlow<List<DiscoveredAdbEndpoint>> = _pairingEndpoints.asStateFlow()

    private val _connectEndpoints = MutableStateFlow<List<DiscoveredAdbEndpoint>>(emptyList())
    val connectEndpoints: StateFlow<List<DiscoveredAdbEndpoint>> = _connectEndpoints.asStateFlow()

    private var pairingListener: NsdManager.DiscoveryListener? = null
    private var connectListener: NsdManager.DiscoveryListener? = null

    fun start() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return
        val manager = nsdManager ?: return
        if (!started.compareAndSet(false, true)) return

        val pairing = createDiscoveryListener(SERVICE_TYPE_PAIRING, _pairingEndpoints)
        val connect = createDiscoveryListener(SERVICE_TYPE_CONNECT, _connectEndpoints)
        pairingListener = pairing
        connectListener = connect

        runCatching {
            manager.discoverServices(SERVICE_TYPE_PAIRING, NsdManager.PROTOCOL_DNS_SD, pairing)
        }.onFailure {
            Log.w(TAG, "Failed to start pairing mDNS discovery", it)
        }
        runCatching {
            manager.discoverServices(SERVICE_TYPE_CONNECT, NsdManager.PROTOCOL_DNS_SD, connect)
        }.onFailure {
            Log.w(TAG, "Failed to start connect mDNS discovery", it)
        }
    }

    fun stop() {
        if (!started.compareAndSet(true, false)) return
        pairingListener?.let { listener ->
            runCatching { nsdManager?.stopServiceDiscovery(listener) }
        }
        connectListener?.let { listener ->
            runCatching { nsdManager?.stopServiceDiscovery(listener) }
        }
        pairingListener = null
        connectListener = null
    }

    private fun createDiscoveryListener(
        expectedType: String,
        targetFlow: MutableStateFlow<List<DiscoveredAdbEndpoint>>
    ): NsdManager.DiscoveryListener {
        return object : NsdManager.DiscoveryListener {
            override fun onStartDiscoveryFailed(serviceType: String?, errorCode: Int) {
                Log.w(TAG, "Start discovery failed ($serviceType): $errorCode")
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
                resolveServiceCompat(serviceInfo, expectedType, targetFlow)
            }

            override fun onServiceLost(serviceInfo: NsdServiceInfo) {
                targetFlow.value = targetFlow.value.filterNot { it.serviceName == serviceInfo.serviceName }
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun resolveServiceCompat(
        serviceInfo: NsdServiceInfo,
        expectedType: String,
        targetFlow: MutableStateFlow<List<DiscoveredAdbEndpoint>>
    ) {
        val manager = nsdManager ?: return
        runCatching {
            manager.resolveService(serviceInfo, object : NsdManager.ResolveListener {
                override fun onResolveFailed(info: NsdServiceInfo, errorCode: Int) {
                    Log.d(TAG, "mDNS resolve failed for ${info.serviceName}: $errorCode")
                }

                override fun onServiceResolved(resolved: NsdServiceInfo) {
                    val host = resolved.host?.hostAddress ?: return
                    val port = resolved.port
                    if (port <= 0) return
                    val entry = DiscoveredAdbEndpoint(
                        serviceName = resolved.serviceName,
                        serviceType = expectedType,
                        host = host,
                        port = port
                    )
                    val updated = targetFlow.value
                        .filterNot { it.serviceName == entry.serviceName } + entry
                    targetFlow.value = updated
                }
            })
        }
    }
}
