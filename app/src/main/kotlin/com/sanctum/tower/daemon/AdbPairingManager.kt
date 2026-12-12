package com.sanctum.tower.daemon

import android.content.Context
import android.os.Build
import android.provider.Settings
import android.util.Log
import com.sanctum.tower.R
import com.sanctum.tower.daemon.adb.AdbClient
import com.sanctum.tower.daemon.adb.AdbException
import com.sanctum.tower.daemon.adb.AdbInvalidPairingCodeException
import com.sanctum.tower.daemon.adb.AdbKey
import com.sanctum.tower.daemon.adb.AdbKeyException
import com.sanctum.tower.daemon.adb.AdbPairingClient
import com.sanctum.tower.daemon.adb.AdbPairingRequiredException
import com.sanctum.tower.daemon.adb.PreferenceAdbKeyStore
import com.sanctum.tower.shizuku.starter.ShizukuStarterSpec
import com.sanctum.tower.utils.HDaemon
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import rikka.shizuku.Shizuku
import java.net.InetSocketAddress
import java.net.Socket

enum class DaemonWaitPhase {
    CONNECTING,
    WAITING_TRUST,
    RECONNECTING
}

sealed interface AdbOperationResult {
    data class Success(val message: String) : AdbOperationResult
    data class Error(
        val reason: String,
        val needsDevOptionsLink: Boolean = false
    ) : AdbOperationResult
}

/**
 * Manages Keystore-backed RSA ADB key persistence, live TCP/ADB handshake checks,
 * Wireless Debugging SPAKE2+ TLS-PSK pairing, 90s trust-network waiting, and starter execution.
 */
object AdbPairingManager {

    private const val TAG = "AdbPairingManager"
    private const val KEY_PREF_NAME = "sanctum_adb_keystore"
    private const val ADB_KEY_IDENTITY = "Sanctum-Tower"
    private const val PROBE_TIMEOUT_MS = 1200
    private const val BINDER_WAIT_STEPS = 25
    private const val BINDER_POLL_DELAY_MS = 200L
    const val TRUST_WAIT_TIMEOUT_MS = 90_000L
    private const val AUTO_CONNECT_POLL_INTERVAL_MS = 250L
    private const val RESTART_DISCOVERY_INTERVAL_MS = 5_000L

    private fun getOrCreateAdbKey(context: Context): AdbKey {
        val appCtx = context.applicationContext
        val prefs = appCtx.getSharedPreferences(KEY_PREF_NAME, Context.MODE_PRIVATE)
        return AdbKey(appCtx, PreferenceAdbKeyStore(prefs), ADB_KEY_IDENTITY)
    }

    fun ensureKeyPair(context: Context): Boolean = runCatching {
        getOrCreateAdbKey(context)
        true
    }.onFailure {
        Log.e(TAG, "Failed to initialize ADB RSA keypair", it)
    }.getOrDefault(false)

    fun hasKeyPair(context: Context): Boolean {
        val prefs = context.applicationContext.getSharedPreferences(KEY_PREF_NAME, Context.MODE_PRIVATE)
        return prefs.contains("adbkey_v2")
    }

    /**
     * Verifies a Wireless Debugging port is actively accepting connections right now.
     */
    suspend fun verifyPortReachable(host: String, port: Int): Boolean = withContext(Dispatchers.IO) {
        if (host.isBlank() || port !in 1..65535) return@withContext false
        runCatching {
            Socket().use { socket ->
                socket.connect(InetSocketAddress(host, port), PROBE_TIMEOUT_MS)
                socket.isConnected
            }
        }.getOrDefault(false)
    }

    /**
     * Queries whether sanctum_shizuku_server is currently alive over a reachable Wireless ADB TLS endpoint
     * so Diagnostics can distinguish "server not running" from "server running, binder not yet delivered".
     */
    suspend fun probeServerProcessAlive(context: Context, host: String, port: Int): Boolean = withContext(Dispatchers.IO) {
        if (host.isBlank() || port !in 1..65535) return@withContext false
        val appCtx = context.applicationContext
        if (!hasKeyPair(appCtx)) return@withContext false
        runCatching {
            val adbKey = getOrCreateAdbKey(appCtx)
            val output = StringBuilder()
            AdbClient(host.trim(), port, adbKey).use { client ->
                client.connect()
                client.command("shell:pidof sanctum_shizuku_server") { chunk ->
                    if (output.length < 256) {
                        output.append(String(chunk, Charsets.UTF_8))
                    }
                }
            }
            output.toString().trim().split(Regex("\\s+")).any { token ->
                token.toIntOrNull()?.let { it > 0 } == true
            }
        }.getOrDefault(false)
    }

    suspend fun pairWithCode(
        context: Context,
        host: String,
        port: Int,
        pairingCode: String
    ): AdbOperationResult = withContext(Dispatchers.IO) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            return@withContext AdbOperationResult.Error(
                "Wireless Debugging pairing requires Android 11 (API 30) or higher."
            )
        }
        val appCtx = context.applicationContext
        val cleanHost = host.trim().ifEmpty { "127.0.0.1" }
        val trimmedCode = pairingCode.trim()
        if (port !in 1..65535) {
            return@withContext AdbOperationResult.Error("Invalid pairing port: $port")
        }
        if (trimmedCode.length != 6 || trimmedCode.any { !it.isDigit() }) {
            return@withContext AdbOperationResult.Error("Pairing code must be a 6-digit number.")
        }
        if (!verifyPortReachable(cleanHost, port)) {
            return@withContext AdbOperationResult.Error(
                "Pairing port $cleanHost:$port is unreachable. Re-check Wireless Debugging."
            )
        }

        val adbKey = try {
            getOrCreateAdbKey(appCtx)
        } catch (e: AdbKeyException) {
            return@withContext AdbOperationResult.Error(
                "Unlock device credential storage before pairing: ${e.message}"
            )
        } catch (t: Throwable) {
            Log.e(TAG, "Failed to load ADB key before pairing", t)
            return@withContext AdbOperationResult.Error("Failed to prepare ADB RSA keypair: ${t.message}")
        }

        try {
            val paired = AdbPairingClient(cleanHost, port, trimmedCode, adbKey).use { client ->
                client.start()
            }
            if (paired) {
                AdbOperationResult.Success(
                    "Wireless Debugging pairing succeeded ($cleanHost:$port)."
                )
            } else {
                AdbOperationResult.Error(
                    "SPAKE2+ pairing handshake did not complete. Verify the pairing port and code."
                )
            }
        } catch (_: AdbInvalidPairingCodeException) {
            AdbOperationResult.Error(
                "Wrong 6-digit pairing code or expired pairing session."
            )
        } catch (e: AdbException) {
            Log.w(TAG, "ADB pairing failed for identity '$ADB_KEY_IDENTITY'", e)
            AdbOperationResult.Error(e.message ?: "Wireless Debugging pairing failed.")
        } catch (t: Throwable) {
            Log.e(TAG, "Unexpected failure during Wireless Debugging pairing", t)
            AdbOperationResult.Error(t.message ?: t.javaClass.simpleName)
        }
    }

    suspend fun connectAndStartDaemon(
        context: Context,
        host: String,
        port: Int
    ): AdbOperationResult = withContext(Dispatchers.IO) {
        val appCtx = context.applicationContext
        val cleanHost = host.trim().ifEmpty { "127.0.0.1" }
        if (port !in 1..65535) {
            return@withContext AdbOperationResult.Error("Invalid ADB connect port: $port")
        }
        if (!verifyPortReachable(cleanHost, port)) {
            return@withContext AdbOperationResult.Error(
                "ADB port $cleanHost:$port is closed or stale. Toggle Wireless Debugging and retry."
            )
        }

        val adbKey = try {
            getOrCreateAdbKey(appCtx)
        } catch (e: AdbKeyException) {
            return@withContext AdbOperationResult.Error("Unlock device credential storage before connecting: ${e.message}")
        } catch (t: Throwable) {
            Log.e(TAG, "Failed to load ADB key before connect", t)
            return@withContext AdbOperationResult.Error("Failed to prepare ADB RSA keypair: ${t.message}")
        }

        val launchCmd = ShizukuStarterSpec.buildAdbStartCommand(appCtx)
        val outputBuffer = StringBuilder()
        try {
            AdbClient(cleanHost, port, adbKey).use { client ->
                client.connect()
                client.command("shell:$launchCmd") { chunk ->
                    if (outputBuffer.length < 4096) {
                        outputBuffer.append(String(chunk, Charsets.UTF_8))
                    }
                }
            }
        } catch (_: AdbPairingRequiredException) {
            return@withContext AdbOperationResult.Error(
                "Wireless Debugging TLS rejected this key. Pair the device first using Pair Wireless Debugging."
            )
        } catch (e: AdbException) {
            Log.w(TAG, "ADB client execution failed", e)
            return@withContext AdbOperationResult.Error(e.message ?: "Failed to connect over ADB.")
        } catch (t: Throwable) {
            Log.e(TAG, "Unexpected ADB connect failure", t)
            return@withContext AdbOperationResult.Error(t.message ?: t.javaClass.simpleName)
        }

        repeat(BINDER_WAIT_STEPS) {
            if (runCatching { Shizuku.pingBinder() }.getOrDefault(false)) {
                HDaemon.refreshReadiness()
                SanctumTowerManager.recordDaemonStarted(
                    startedWith = "Wireless Debugging",
                    transport = "Wireless ADB TLS",
                    host = cleanHost,
                    port = port,
                    context = appCtx
                )
                return@withContext AdbOperationResult.Success(
                    "Sanctum Tower daemon started via Wireless Debugging ($cleanHost:$port)."
                )
            }
            delay(BINDER_POLL_DELAY_MS)
        }

        val detail = outputBuffer.toString().trim().take(240)
        val reason = if (detail.isNotEmpty()) {
            "Starter ran on $cleanHost:$port, waiting for daemon timed out: $detail"
        } else {
            "Starter ran on $cleanHost:$port, but Sanctum Tower daemon did not attach within timeout."
        }
        AdbOperationResult.Error(reason)
    }

    suspend fun autoEnableAndConnectDaemon(
        context: Context,
        discovery: AdbMdnsDiscovery,
        allowSettingsToggle: Boolean = true,
        waitTimeoutMs: Long = TRUST_WAIT_TIMEOUT_MS,
        onProgress: ((DaemonWaitPhase, Int) -> Unit)? = null
    ): AdbOperationResult = withContext(Dispatchers.IO) {
        val appCtx = context.applicationContext
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            return@withContext AdbOperationResult.Error(
                "Wireless Debugging requires Android 11 (API 30) or higher."
            )
        }

        onProgress?.invoke(DaemonWaitPhase.CONNECTING, (waitTimeoutMs / 1000L).toInt())

        val immediateCandidates = buildList {
            discovery.connectEndpoints.value.forEach { add(it.host to it.port) }
            SanctumTowerManager.getSavedConnectEndpoint(appCtx)?.let { add(it) }
        }.distinct()

        for ((host, port) in immediateCandidates) {
            if (verifyPortReachable(host, port)) {
                return@withContext connectAndStartDaemon(appCtx, host, port)
            }
        }

        var adbWifiEnabled = isAdbWifiEnabled(appCtx)
        var toggleAttemptedWithoutRejection = false

        if (!adbWifiEnabled && allowSettingsToggle) {
            var appWriteAttempted = false
            var oemSecurityBlocked = false

            if (SanctumTowerManager.hasWriteSecureSettingsPermission(appCtx)) {
                appWriteAttempted = true
                try {
                    Settings.Global.putInt(appCtx.contentResolver, "adb_wifi_enabled", 1)
                    Settings.Global.putInt(appCtx.contentResolver, Settings.Global.ADB_ENABLED, 1)
                    Settings.Global.putLong(appCtx.contentResolver, "adb_allowed_connection_time", 0L)
                    toggleAttemptedWithoutRejection = true
                } catch (se: SecurityException) {
                    Log.w(TAG, "App Settings.Global write blocked by OEM/system policy", se)
                    oemSecurityBlocked = true
                } catch (t: Throwable) {
                    Log.w(TAG, "App Settings.Global write failed", t)
                }
                if (!oemSecurityBlocked) {
                    delay(250L)
                    adbWifiEnabled = isAdbWifiEnabled(appCtx)
                }
            }

            if (!adbWifiEnabled && runCatching { Shizuku.pingBinder() }.getOrDefault(false)) {
                val shellResult = HDaemon.execute(
                    "settings put global adb_wifi_enabled 1; settings put global adb_enabled 1; settings put global adb_allowed_connection_time 0",
                    root = HDaemon.isRoot
                )
                if (shellResult.first == 0) {
                    toggleAttemptedWithoutRejection = true
                    delay(250L)
                    adbWifiEnabled = isAdbWifiEnabled(appCtx)
                }
            }

            if (!adbWifiEnabled) {
                val rootToggled = runCatching {
                    val proc = ProcessBuilder(
                        "su",
                        "-c",
                        "settings put global adb_wifi_enabled 1 && settings put global adb_enabled 1 && settings put global adb_allowed_connection_time 0"
                    )
                        .redirectErrorStream(true)
                        .start()
                    proc.waitFor() == 0
                }.getOrDefault(false)
                if (rootToggled) {
                    toggleAttemptedWithoutRejection = true
                    delay(250L)
                    adbWifiEnabled = isAdbWifiEnabled(appCtx)
                }
            }

            if (!adbWifiEnabled && !toggleAttemptedWithoutRejection) {
                val reasonRes = if (oemSecurityBlocked || appWriteAttempted) {
                    R.string.sanctum_tap_start_oem_restricted_note
                } else {
                    R.string.sanctum_tap_start_cold_start_note
                }
                return@withContext AdbOperationResult.Error(
                    reason = appCtx.getString(reasonRes),
                    needsDevOptionsLink = true
                )
            }
        } else if (!adbWifiEnabled && !allowSettingsToggle) {
            return@withContext AdbOperationResult.Error(
                reason = appCtx.getString(R.string.sanctum_tap_start_cold_start_note),
                needsDevOptionsLink = true
            )
        }

        // Keep alive up to waitTimeoutMs (default 90s) while Android waits for the system
        // "Always allow Wireless debugging on this network?" dialog or publishes mDNS endpoint.
        val startMs = System.currentTimeMillis()
        val deadlineMs = startMs + waitTimeoutMs.coerceAtLeast(1_000L)
        var lastDiscoveryRestartMs = 0L
        var lastReportedRemainingSec = -1

        discovery.acquire("tap_start_auto")
        try {
            while (currentCoroutineContext().isActive) {
                val now = System.currentTimeMillis()
                if (now >= deadlineMs) break

                val remainingSec = (((deadlineMs - now) + 999L) / 1000L).toInt().coerceAtLeast(1)
                if (remainingSec != lastReportedRemainingSec) {
                    lastReportedRemainingSec = remainingSec
                    onProgress?.invoke(DaemonWaitPhase.WAITING_TRUST, remainingSec)
                }

                if (now - lastDiscoveryRestartMs >= RESTART_DISCOVERY_INTERVAL_MS) {
                    lastDiscoveryRestartMs = now
                    discovery.restartDiscovery()
                }

                adbWifiEnabled = isAdbWifiEnabled(appCtx)
                val candidates = buildList {
                    discovery.connectEndpoints.value.forEach { add(it.host to it.port) }
                    SanctumTowerManager.getSavedConnectEndpoint(appCtx)?.let { add(it) }
                }.distinct()

                for ((host, port) in candidates) {
                    if (!currentCoroutineContext().isActive) break
                    if (verifyPortReachable(host, port)) {
                        onProgress?.invoke(DaemonWaitPhase.CONNECTING, remainingSec)
                        return@withContext connectAndStartDaemon(appCtx, host, port)
                    }
                }

                delay(AUTO_CONNECT_POLL_INTERVAL_MS)
            }
        } finally {
            discovery.release("tap_start_auto")
        }

        AdbOperationResult.Error(
            reason = appCtx.getString(R.string.sanctum_tap_start_no_endpoint_note),
            needsDevOptionsLink = true
        )
    }

    fun isAdbWifiEnabled(context: Context): Boolean = runCatching {
        Settings.Global.getInt(context.applicationContext.contentResolver, "adb_wifi_enabled", 0) == 1
    }.getOrDefault(false)
}
