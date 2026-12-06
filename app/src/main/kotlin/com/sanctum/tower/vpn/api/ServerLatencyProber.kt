package com.sanctum.tower.vpn.api

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.SystemClock
import com.sanctum.tower.vpn.service.SanctumVpnService
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket

data class LatencyProbeEntry(
    val host: String,
    val latencyMs: Long?,
    val probedAtMs: Long
)

object ServerLatencyProber {

    private const val PROBE_PORT = 443
    private const val PROBE_TIMEOUT_MS = 2_000
    private const val PROBE_ATTEMPTS = 3
    private const val CACHE_TTL_MS = 5 * 60_000L
    private const val MAX_CONCURRENT_PROBES = 16
    const val FORCED_PROBE_COOLDOWN_MS = 30_000L

    private val probeMutex = Mutex()
    private val inFlightLock = Any()
    private var activeProbeDeferred: Deferred<Unit>? = null
    private var activeProbingHosts: Set<String> = emptySet()
    private var lastForcedProbeRealtimeMs: Long = 0L

    private val _entries = MutableStateFlow<Map<String, LatencyProbeEntry>>(emptyMap())
    val entries: StateFlow<Map<String, LatencyProbeEntry>> = _entries.asStateFlow()

    private val _isProbing = MutableStateFlow(false)
    val isProbing: StateFlow<Boolean> = _isProbing.asStateFlow()

    private val _lastBatchAllFailed = MutableStateFlow(false)
    val lastBatchAllFailed: StateFlow<Boolean> = _lastBatchAllFailed.asStateFlow()

    fun extractHost(endpoint: String): String {
        val trimmed = endpoint.trim()
        if (trimmed.isEmpty()) return ""
        if (trimmed.startsWith("[")) {
            val closingIdx = trimmed.indexOf(']')
            if (closingIdx > 1) return trimmed.substring(1, closingIdx).trim()
        }
        val colonCount = trimmed.count { it == ':' }
        return if (colonCount == 1) {
            trimmed.substringBeforeLast(':').trim()
        } else {
            trimmed.removeSurrounding("[", "]").trim()
        }
    }

    fun getCachedLatency(host: String, nowMs: Long = System.currentTimeMillis()): Long? {
        val entry = _entries.value[host] ?: return null
        return if (nowMs - entry.probedAtMs < CACHE_TTL_MS) entry.latencyMs else null
    }

    fun canForceRefresh(nowRealtime: Long = SystemClock.elapsedRealtime()): Boolean = true

    suspend fun probeTargets(
        context: Context,
        hosts: List<String>,
        forceRefresh: Boolean = false,
        protectSocket: ((Socket) -> Boolean)? = null
    ): Map<String, Long?> = withContext(Dispatchers.IO) {
        val uniqueHosts = hosts.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        if (uniqueHosts.isEmpty()) {
            _lastBatchAllFailed.value = false
            return@withContext emptyMap()
        }

        val effectiveForceRefresh = forceRefresh

        if (effectiveForceRefresh) {
            val inFlight = synchronized(inFlightLock) {
                activeProbeDeferred?.takeIf { it.isActive }
            }
            if (inFlight != null) {
                runCatching { inFlight.await() }
            }
        }

        val nowMs = System.currentTimeMillis()
        val currentCache = _entries.value

        // Quick path: if not forced and all hosts have fresh cache, return immediately
        if (!effectiveForceRefresh) {
            val allFresh = uniqueHosts.all { host ->
                val entry = currentCache[host]
                entry != null && (nowMs - entry.probedAtMs) < CACHE_TTL_MS
            }
            if (allFresh) {
                val cachedResult = uniqueHosts.associateWith { currentCache[it]?.latencyMs }
                _lastBatchAllFailed.value = cachedResult.values.all { it == null }
                return@withContext cachedResult
            }
        }

        probeMutex.withLock {
            _isProbing.value = true
            try {
                val maxRounds = if (effectiveForceRefresh) 3 else 1
                var successFound = false

                for (round in 1..maxRounds) {
                    currentCoroutineContext().ensureActive()
                    val lockNowMs = System.currentTimeMillis()
                    val lockCache = _entries.value
                    val hostsToProbe = if (effectiveForceRefresh) {
                        uniqueHosts
                    } else {
                        uniqueHosts.filter { host ->
                            val existing = lockCache[host]
                            existing == null || (lockNowMs - existing.probedAtMs) >= CACHE_TTL_MS
                        }
                    }

                    if (hostsToProbe.isEmpty()) {
                        successFound = true
                        break
                    }

                    coroutineScope {
                        val deferred = async(Dispatchers.IO) {
                            val appCtx = context.applicationContext
                            val cm = appCtx.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
                            val nonVpnNet = findNonVpnInternetNetwork(cm)

                            val semaphore = Semaphore(MAX_CONCURRENT_PROBES)
                            val measured = coroutineScope {
                                hostsToProbe.map { host ->
                                    async {
                                        semaphore.withPermit {
                                            val medianMs = probeHostMedian(host, nonVpnNet, protectSocket)
                                            host to LatencyProbeEntry(
                                                host = host,
                                                latencyMs = medianMs,
                                                probedAtMs = System.currentTimeMillis()
                                            )
                                        }
                                    }
                                }.awaitAll()
                            }

                            val updatedMap = HashMap(_entries.value)
                            for ((host, entry) in measured) {
                                updatedMap[host] = entry
                            }
                            _entries.value = updatedMap
                        }

                        synchronized(inFlightLock) {
                            activeProbeDeferred = deferred
                            activeProbingHosts = hostsToProbe.toSet()
                        }

                        try {
                            deferred.await()
                        } finally {
                            synchronized(inFlightLock) {
                                if (activeProbeDeferred === deferred) {
                                    activeProbeDeferred = null
                                    activeProbingHosts = emptySet()
                                }
                            }
                        }
                    }

                    val postRoundMap = _entries.value
                    val roundResults = uniqueHosts.associateWith { postRoundMap[it]?.latencyMs }
                    val anyResponding = roundResults.values.any { it != null }
                    if (anyResponding || round == maxRounds) {
                        successFound = anyResponding
                        break
                    }
                    if (effectiveForceRefresh && round < maxRounds) {
                        kotlinx.coroutines.delay(500L)
                    }
                }

                val finalMap = _entries.value
                val finalResults = uniqueHosts.associateWith { finalMap[it]?.latencyMs }
                _lastBatchAllFailed.value = !successFound
                finalResults
            } finally {
                _isProbing.value = false
            }
        }
    }

    private suspend fun probeHostMedian(
        host: String,
        nonVpnNet: Network?,
        protectSocket: ((Socket) -> Boolean)?
    ): Long? {
        val addr = try {
            nonVpnNet?.getByName(host) ?: InetAddress.getByName(host)
        } catch (_: Exception) {
            return null
        }

        val samples = ArrayList<Long>(PROBE_ATTEMPTS)
        for (attempt in 0 until PROBE_ATTEMPTS) {
            currentCoroutineContext().ensureActive()
            val rtt = measureSingleTcpConnect(addr, nonVpnNet, protectSocket)
            if (rtt != null) {
                samples.add(rtt)
            }
        }
        if (samples.isEmpty()) return null
        samples.sort()
        return when (samples.size) {
            1 -> samples[0]
            2 -> (samples[0] + samples[1]) / 2L
            else -> samples[samples.size / 2]
        }
    }

    private fun measureSingleTcpConnect(
        addr: InetAddress,
        nonVpnNet: Network?,
        protectSocket: ((Socket) -> Boolean)?
    ): Long? {
        val socket = Socket()
        return try {
            // Bind first to materialize the underlying OS file descriptor before protect()/bindSocket().
            socket.bind(null)
            val protectedByCaller = protectSocket?.invoke(socket) ?: false
            if (!protectedByCaller) {
                SanctumVpnService.protectExternalSocket(socket)
            }
            nonVpnNet?.let { net ->
                runCatching { net.bindSocket(socket) }
            }
            val startNs = SystemClock.elapsedRealtimeNanos()
            socket.connect(InetSocketAddress(addr, PROBE_PORT), PROBE_TIMEOUT_MS)
            val elapsedMs = (SystemClock.elapsedRealtimeNanos() - startNs) / 1_000_000L
            elapsedMs.coerceAtLeast(1L)
        } catch (_: Exception) {
            null
        } finally {
            runCatching { socket.close() }
        }
    }

    private fun findNonVpnInternetNetwork(cm: ConnectivityManager?): Network? {
        if (cm == null) return null
        @Suppress("DEPRECATION")
        val networks = runCatching { cm.allNetworks }.getOrNull() ?: return null
        for (net in networks) {
            val caps = runCatching { cm.getNetworkCapabilities(net) }.getOrNull() ?: continue
            if (!caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN) &&
                caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            ) {
                return net
            }
        }
        return null
    }
}
