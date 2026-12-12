package com.sanctum.tower.vpn.engine

import android.content.Context
import android.util.Log
import com.sanctum.tower.vpn.model.MirageSettings
import com.sanctum.tower.vpn.model.SlowDnsPreviewConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.Locale
import java.util.concurrent.TimeUnit

class SlowDnsAdapter(context: Context) : TunnelAdapter {

    private val appContext = context.applicationContext
    private val lock = Any()
    private var childProcess: java.lang.Process? = null
    private var logThread: Thread? = null
    private var boundEndpoint: AdapterEndpoint? = null
    private val recentLogs = ArrayDeque<String>(64)

    companion object {
        private const val TAG = "SlowDnsAdapter"
        private const val LIB_NAME = "libdnstt.so"
        const val LOOPBACK_HOST = "127.0.0.1"
        private const val PREFERRED_LOCAL_PORT = 17053
        private const val READY_TIMEOUT_MS = 4_000L
        private const val READY_POLL_INTERVAL_MS = 50L
        private val PUBKEY_HEX_REGEX = Regex("^[0-9a-fA-F]{64}$")
        private val DOMAIN_REGEX = Regex("^[A-Za-z0-9._-]+$")
    }

    override val adapterId: String = "slowdns_dnstt"
    override val isAvailableInCurrentRelease: Boolean = true

    val isAlive: Boolean
        get() = synchronized(lock) { childProcess?.isAlive == true }

    val activeEndpoint: AdapterEndpoint?
        get() = synchronized(lock) { boundEndpoint }

    fun getRecentLogs(): List<String> = synchronized(recentLogs) { recentLogs.toList() }

    override suspend fun start(
        settings: MirageSettings,
        protectSocket: (Socket) -> Boolean
    ): Result<AdapterEndpoint> = startWithConfig(settings.slowDnsPreviewConfig, protectSocket)

    suspend fun startWithConfig(
        config: SlowDnsPreviewConfig,
        protectSocket: (Socket) -> Boolean
    ): Result<AdapterEndpoint> = withContext(Dispatchers.IO) {
        stop()

        val binary = File(appContext.applicationInfo.nativeLibraryDir, LIB_NAME)
        if (!binary.exists() || !binary.isFile) {
            return@withContext Result.failure(
                IllegalStateException("SlowDNS binary ($LIB_NAME) missing in ${appContext.applicationInfo.nativeLibraryDir}")
            )
        }
        runCatching { binary.setExecutable(true, true) }

        val argsResult = buildValidatedArgs(config)
        val args = argsResult.getOrElse { return@withContext Result.failure(it) }

        val localPort = allocateLoopbackPort()
        val listenAddr = "$LOOPBACK_HOST:$localPort"
        val cmd = ArrayList<String>(args.size + 2).apply {
            add(binary.absolutePath)
            addAll(args)
            add(listenAddr)
        }

        try {
            synchronized(recentLogs) { recentLogs.clear() }
            val pb = ProcessBuilder(cmd).apply {
                directory(appContext.filesDir)
                redirectErrorStream(true)
            }
            val proc = pb.start()
            val readerThread = Thread({
                runCatching {
                    BufferedReader(InputStreamReader(proc.inputStream)).use { br ->
                        while (true) {
                            val line = br.readLine() ?: break
                            synchronized(recentLogs) {
                                if (recentLogs.size >= 64) recentLogs.removeFirst()
                                recentLogs.addLast(line)
                            }
                        }
                    }
                }
            }, "SlowDnsLogReader").apply {
                isDaemon = true
                start()
            }

            val endpoint = AdapterEndpoint(host = LOOPBACK_HOST, port = localPort)
            synchronized(lock) {
                childProcess = proc
                logThread = readerThread
                boundEndpoint = endpoint
            }

            val ready = waitForPortReady(LOOPBACK_HOST, localPort, proc)
            if (!ready) {
                val exitNote = if (!proc.isAlive) {
                    "dnstt-client exited (code=${runCatching { proc.exitValue() }.getOrDefault(-1)}): ${getRecentLogs().lastOrNull().orEmpty()}"
                } else {
                    "dnstt-client did not open $listenAddr within ${READY_TIMEOUT_MS}ms"
                }
                stop()
                return@withContext Result.failure(IllegalStateException(exitNote))
            }

            Log.i(TAG, "SlowDNS DNSTT listening on $listenAddr for domain=${config.nameserverDomain.trim()}")
            Result.success(endpoint)
        } catch (t: Throwable) {
            stop()
            Result.failure(t)
        }
    }

    override fun stop() {
        val proc: java.lang.Process?
        val reader: Thread?
        synchronized(lock) {
            proc = childProcess
            childProcess = null
            reader = logThread
            logThread = null
            boundEndpoint = null
        }
        if (proc != null) {
            runCatching { proc.destroy() }
            val exited = runCatching { proc.waitFor(300L, TimeUnit.MILLISECONDS) }.getOrDefault(false)
            if (!exited && proc.isAlive) {
                runCatching { proc.destroyForcibly() }
            }
        }
        reader?.interrupt()
    }

    internal fun buildValidatedArgs(config: SlowDnsPreviewConfig): Result<List<String>> {
        val domain = config.nameserverDomain.trim().trimEnd('.')
        if (domain.isEmpty() || !DOMAIN_REGEX.matches(domain)) {
            return Result.failure(IllegalArgumentException("Enter a valid DNSTT nameserver domain"))
        }

        val pubKey = config.publicKeyHex.trim().lowercase(Locale.US)
        if (!PUBKEY_HEX_REGEX.matches(pubKey)) {
            return Result.failure(IllegalArgumentException("DNSTT Public Key must be 64 hexadecimal characters"))
        }

        val resolverRaw = config.resolverIp.trim().ifBlank { "1.1.1.1" }
        val transportFlags = when {
            resolverRaw.startsWith("https://", ignoreCase = true) ||
                resolverRaw.startsWith("http://", ignoreCase = true) -> listOf("-doh", resolverRaw)
            resolverRaw.startsWith("dot://", ignoreCase = true) -> {
                val addr = normalizeHostPort(resolverRaw.substring(6), defaultPort = 853)
                    ?: return Result.failure(IllegalArgumentException("Invalid DoT resolver address"))
                listOf("-dot", addr)
            }
            else -> {
                val addr = normalizeHostPort(resolverRaw, defaultPort = 53)
                    ?: return Result.failure(IllegalArgumentException("Invalid DNS resolver IP/host"))
                listOf("-udp", addr)
            }
        }

        return Result.success(
            buildList {
                addAll(transportFlags)
                add("-pubkey")
                add(pubKey)
                add(domain)
            }
        )
    }

    private fun normalizeHostPort(raw: String, defaultPort: Int): String? {
        val trimmed = raw.trim()
        if (trimmed.isEmpty() || trimmed.any { it.isWhitespace() }) return null
        return if (trimmed.startsWith("[")) {
            val endBracket = trimmed.indexOf(']')
            if (endBracket <= 1) return null
            val rest = trimmed.substring(endBracket + 1)
            when {
                rest.isEmpty() -> "$trimmed:$defaultPort"
                rest.startsWith(":") && rest.substring(1).toIntOrNull() in 1..65535 -> trimmed
                else -> null
            }
        } else {
            val colonCount = trimmed.count { it == ':' }
            when (colonCount) {
                0 -> "$trimmed:$defaultPort"
                1 -> {
                    val port = trimmed.substringAfterLast(':').toIntOrNull()
                    if (port in 1..65535) trimmed else null
                }
                else -> "[$trimmed]:$defaultPort" // bare IPv6 literal
            }
        }
    }

    private fun allocateLoopbackPort(): Int {
        runCatching {
            ServerSocket().use { s ->
                s.reuseAddress = true
                s.bind(InetSocketAddress(LOOPBACK_HOST, PREFERRED_LOCAL_PORT), 1)
                return PREFERRED_LOCAL_PORT
            }
        }
        return ServerSocket(0, 1, java.net.InetAddress.getByName(LOOPBACK_HOST)).use { s ->
            s.localPort
        }
    }

    private suspend fun waitForPortReady(
        host: String,
        port: Int,
        proc: java.lang.Process
    ): Boolean {
        val deadline = System.currentTimeMillis() + READY_TIMEOUT_MS
        while (System.currentTimeMillis() < deadline) {
            if (!proc.isAlive) return false
            val open = runCatching {
                Socket().use { socket ->
                    socket.connect(InetSocketAddress(host, port), 150)
                    true
                }
            }.getOrDefault(false)
            if (open) return true
            delay(READY_POLL_INTERVAL_MS)
        }
        return false
    }
}
