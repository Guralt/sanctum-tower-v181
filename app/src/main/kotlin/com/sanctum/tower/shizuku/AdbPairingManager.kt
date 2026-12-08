package com.sanctum.tower.shizuku

import android.content.Context
import android.os.Build
import android.util.Log
import com.sanctum.tower.shizuku.adb.AdbClient
import com.sanctum.tower.shizuku.adb.AdbException
import com.sanctum.tower.shizuku.adb.AdbInvalidPairingCodeException
import com.sanctum.tower.shizuku.adb.AdbKey
import com.sanctum.tower.shizuku.adb.AdbKeyException
import com.sanctum.tower.shizuku.adb.AdbPairingClient
import com.sanctum.tower.shizuku.adb.AdbPairingRequiredException
import com.sanctum.tower.shizuku.adb.PreferenceAdbKeyStore
import com.sanctum.tower.shizuku.starter.ShizukuStarterSpec
import com.sanctum.tower.utils.HShizuku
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
 * Wireless Debugging SPAKE2+ TLS-PSK pairing, and TLS starter execution for Sanctum Shizuku.
 */
object AdbPairingManager {

    private const val TAG = "AdbPairingManager"
    private const val KEY_PREF_NAME = "sanctum_adb_keystore"
    private const val ADB_KEY_IDENTITY = "sanctum-tower"
    private const val PROBE_TIMEOUT_MS = 1200
    private const val BINDER_WAIT_STEPS = 20
    private const val BINDER_POLL_DELAY_MS = 200L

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
     * Prevents stale port false-positives (common on Android 11 / Vivo Y20 when Wi-Fi
     * or Wireless Debugging toggles).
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
            getOrCreateAdbKey(context)
        } catch (e: AdbKeyException) {
            return@withContext AdbOperationResult.Error("Unlock device credential storage before pairing: ${e.message}")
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
                    "Wireless Debugging pairing succeeded ($cleanHost:$port). Use Connect & Start to launch Sanctum Shizuku."
                )
            } else {
                AdbOperationResult.Error("SPAKE2+ pairing handshake did not complete. Verify the pairing port and code.")
            }
        } catch (_: AdbInvalidPairingCodeException) {
            AdbOperationResult.Error("Wrong 6-digit pairing code or expired pairing session.")
        } catch (e: AdbException) {
            Log.w(TAG, "ADB pairing failed", e)
            AdbOperationResult.Error(e.message ?: "Wireless Debugging pairing failed.")
        } catch (t: Throwable) {
            Log.e(TAG, "Unexpected failure during Wireless Debugging pairing", t)
            AdbOperationResult.Error(t.message ?: t.javaClass.simpleName)
        }
    }

    suspend fun connectAndStartServer(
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
                "Wireless Debugging TLS rejected this key. Pair the device first using Pair with Code."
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
                HShizuku.refreshReadiness()
                SanctumShizukuManager.recordServerStarted(
                    startedWith = "Wireless debugging (LADB)",
                    transport = "Wireless ADB TLS",
                    host = cleanHost,
                    port = port,
                    context = appCtx
                )
                return@withContext AdbOperationResult.Success(
                    "Sanctum Shizuku server started via Wireless Debugging ($cleanHost:$port)."
                )
            }
            delay(BINDER_POLL_DELAY_MS)
        }

        val detail = outputBuffer.toString().trim().take(240)
        val reason = if (detail.isNotEmpty()) {
            "Starter ran on $cleanHost:$port, waiting for binder timed out: $detail"
        } else {
            "Starter ran on $cleanHost:$port, but Sanctum Shizuku binder did not attach within timeout."
        }
        AdbOperationResult.Error(reason)
    }
}
