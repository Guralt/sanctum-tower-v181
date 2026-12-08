package com.sanctum.tower.vpn.engine

import android.content.Context
import android.os.ParcelFileDescriptor
import android.util.Log
import java.io.File

data class TunStats(
    val txPackets: Long = 0L,
    val txBytes: Long = 0L,
    val rxPackets: Long = 0L,
    val rxBytes: Long = 0L
)

object Tun2SocksBridge {

    private const val TAG = "Tun2SocksBridge"
    private const val CONFIG_FILE_NAME = "mirage_tun2socks.yml"

    const val MAPDNS_ADDRESS = "198.18.0.2"
    const val MAPDNS_PORT = 53
    const val MAPDNS_NETWORK = "198.18.0.0"
    const val MAPDNS_NETMASK = "255.254.0.0"

    @Volatile
    private var librariesLoaded = false

    @Volatile
    private var loadError: String? = null

    @Synchronized
    fun ensureLoaded(): Boolean {
        if (librariesLoaded) return true
        return try {
            System.loadLibrary("hev-socks5-tunnel")
            System.loadLibrary("tun2socks")
            librariesLoaded = true
            loadError = null
            true
        } catch (t: UnsatisfiedLinkError) {
            loadError = t.message ?: "Unable to load tun2socks native libraries"
            Log.e(TAG, "Failed loading native tun2socks libraries: $loadError", t)
            false
        }
    }

    fun getLoadError(): String? = loadError

    fun start(
        context: Context,
        tunPfd: ParcelFileDescriptor,
        mtu: Int,
        socksHost: String = "127.0.0.1",
        socksPort: Int = 1080,
        enableUdp: Boolean = true,
        enableMapDns: Boolean = true
    ): Result<Unit> {
        if (!ensureLoaded()) {
            runCatching { tunPfd.close() }
            return Result.failure(IllegalStateException(loadError ?: "libtun2socks.so unavailable"))
        }

        val configFile = File(context.applicationContext.filesDir, CONFIG_FILE_NAME)
        val yaml = buildString {
            appendLine("tunnel:")
            appendLine("  mtu: $mtu")
            appendLine("socks5:")
            appendLine("  port: $socksPort")
            appendLine("  address: $socksHost")
            appendLine("  udp: '${if (enableUdp) "udp" else "tcp"}'")
            if (enableMapDns) {
                appendLine("mapdns:")
                appendLine("  address: $MAPDNS_ADDRESS")
                appendLine("  port: $MAPDNS_PORT")
                appendLine("  network: $MAPDNS_NETWORK")
                appendLine("  netmask: $MAPDNS_NETMASK")
                appendLine("  cache-size: 10000")
            }
            appendLine("misc:")
            appendLine("  task-stack-size: 81920")
            appendLine("  connect-timeout: 5000")
            appendLine("  read-write-timeout: 60000")
            appendLine("  log-level: warn")
        }

        return try {
            configFile.writeText(yaml, Charsets.UTF_8)
            // Transfer FD ownership cleanly to native worker (closed internally inside tun2socks_jni.c on failure/exit).
            val rawFd = tunPfd.detachFd()
            val rc = nativeStart(configFile.absolutePath, rawFd)
            if (rc != 0) {
                Result.failure(IllegalStateException("hev-socks5-tunnel native start failed (code=$rc)"))
            } else {
                Result.success(Unit)
            }
        } catch (t: Throwable) {
            runCatching { tunPfd.close() }
            Result.failure(t)
        }
    }

    fun stop() {
        if (!librariesLoaded) return
        runCatching { nativeStop() }
            .onFailure { Log.w(TAG, "tun2socks stop error: ${it.message}") }
    }

    fun isRunning(): Boolean {
        if (!librariesLoaded) return false
        return runCatching { nativeIsRunning() }.getOrDefault(false)
    }

    fun getStats(): TunStats {
        if (!librariesLoaded) return TunStats()
        val arr = runCatching { nativeGetStats() }.getOrNull() ?: return TunStats()
        if (arr.size < 4) return TunStats()
        return TunStats(
            txPackets = arr[0].coerceAtLeast(0L),
            txBytes = arr[1].coerceAtLeast(0L),
            rxPackets = arr[2].coerceAtLeast(0L),
            rxBytes = arr[3].coerceAtLeast(0L)
        )
    }

    private external fun nativeStart(configPath: String, tunFd: Int): Int
    private external fun nativeStop()
    private external fun nativeIsRunning(): Boolean
    private external fun nativeGetStats(): LongArray
}
