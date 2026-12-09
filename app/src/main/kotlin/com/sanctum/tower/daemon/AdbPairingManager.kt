package com.sanctum.tower.daemon

import android.content.Context
import android.os.Build
import android.util.Log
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
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import rikka.shizuku.Shizuku
import java.net.InetSocketAddress
import java.net.Socket

sealed interface AdbOperationResult {
    data class Success(val message: String) : AdbOperationResult
    data class Error(val reason: String) : AdbOperationResult
}

/**
 * Manages Keystore-backed RSA ADB key persistence, live TCP/ADB handshake checks,
 * Wireless Debugging SPAKE2+ TLS-PSK pairing, and TLS starter execution for Sanctum Tower Daemon.
 */
object AdbPairingManager {

    private const val TAG = "AdbPairingManager"
    private const val KEY_PREF_NAME = "sanctum_adb_keystore"
    private const val KEY_USE_HYPHEN_IDENTITY = "adb_identity_use_hyphen"
    private const val ADB_KEY_IDENTITY_PREFERRED = "Sanctum Tower"
    private const val ADB_KEY_IDENTITY_FALLBACK = "Sanctum-Tower"
    private const val PROBE_TIMEOUT_MS = 1200
    private const val BINDER_WAIT_STEPS = 20
    private const val BINDER_POLL_DELAY_MS = 200L

    private fun getOrCreateAdbKey(
        context: Context,
        identityName: String? = null
    ): AdbKey {
        val appCtx = context.applicationContext
        val prefs = appCtx.getSharedPreferences(KEY_PREF_NAME, Context.MODE_PRIVATE)
        val effectiveName = identityName ?: if (prefs.getBoolean(KEY_USE_HYPHEN_IDENTITY, false)) {
            ADB_KEY_IDENTITY_FALLBACK
        } else {
            ADB_KEY_IDENTITY_PREFERRED
        }
        return AdbKey(appCtx, PreferenceAdbKeyStore(prefs), effectiveName)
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

        val prefs = appCtx.getSharedPreferences(KEY_PREF_NAME, Context.MODE_PRIVATE)
        val identities = listOf(ADB_KEY_IDENTITY_PREFERRED, ADB_KEY_IDENTITY_FALLBACK)
        var lastError: AdbOperationResult.Error? = null

        for ((index, identity) in identities.withIndex()) {
            val adbKey = try {
                getOrCreateAdbKey(appCtx, identity)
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
                    prefs.edit()
                        .putBoolean(KEY_USE_HYPHEN_IDENTITY, identity == ADB_KEY_IDENTITY_FALLBACK)
                        .apply()
                    return@withContext AdbOperationResult.Success(
                        "Wireless Debugging pairing succeeded ($cleanHost:$port)."
                    )
                } else {
                    lastError = AdbOperationResult.Error(
                        "SPAKE2+ pairing handshake did not complete. Verify the pairing port and code."
                    )
                }
            } catch (_: AdbInvalidPairingCodeException) {
                return@withContext AdbOperationResult.Error(
                    "Wrong 6-digit pairing code or expired pairing session."
                )
            } catch (e: AdbException) {
                Log.w(TAG, "ADB pairing failed for identity '$identity'", e)
                lastError = AdbOperationResult.Error(e.message ?: "Wireless Debugging pairing failed.")
                if (index == 0 && verifyPortReachable(cleanHost, port)) {
                    // Retry once with hyphenated fallback in case peer rejected space in device name
                    continue
                }
            } catch (t: Throwable) {
                Log.e(TAG, "Unexpected failure during Wireless Debugging pairing", t)
                lastError = AdbOperationResult.Error(t.message ?: t.javaClass.simpleName)
            }
            break
        }

        lastError ?: AdbOperationResult.Error("Wireless Debugging pairing failed.")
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
}
