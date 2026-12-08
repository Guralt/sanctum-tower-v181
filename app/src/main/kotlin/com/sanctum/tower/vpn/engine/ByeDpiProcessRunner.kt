package com.sanctum.tower.vpn.engine

import android.content.Context
import android.util.Log
import com.sanctum.tower.vpn.model.ByeDpiConfig
import com.sanctum.tower.vpn.model.ByeDpiPreset
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.TimeUnit

class ByeDpiProcessRunner(context: Context) {

    private val appContext = context.applicationContext
    private val lock = Any()
    private var childProcess: java.lang.Process? = null
    private var logThread: Thread? = null
    private val recentLogs = ArrayDeque<String>(64)

    companion object {
        private const val TAG = "ByeDpiProcessRunner"
        private const val LIB_NAME = "libbyedpi.so"
        const val DEFAULT_HOST = "127.0.0.1"
        const val DEFAULT_PORT = 1080
        private const val READY_TIMEOUT_MS = 3_000L
        private const val READY_POLL_INTERVAL_MS = 50L
    }

    val isAlive: Boolean
        get() = synchronized(lock) { childProcess?.isAlive == true }

    fun getRecentLogs(): List<String> = synchronized(recentLogs) { recentLogs.toList() }

    suspend fun start(config: ByeDpiConfig): Result<Unit> = withContext(Dispatchers.IO) {
        stop()

        val binary = File(appContext.applicationInfo.nativeLibraryDir, LIB_NAME)
        if (!binary.exists() || !binary.isFile) {
            return@withContext Result.failure(
                IllegalStateException("ByeDPI binary ($LIB_NAME) missing in ${appContext.applicationInfo.nativeLibraryDir}")
            )
        }
        runCatching { binary.setExecutable(true, true) }

        val args = buildCommandArgs(config)
        val cmd = ArrayList<String>(args.size + 1).apply {
            add(binary.absolutePath)
            addAll(args)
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
            }, "ByeDpiLogReader").apply {
                isDaemon = true
                start()
            }

            synchronized(lock) {
                childProcess = proc
                logThread = readerThread
            }

            val ready = waitForSocksReady(DEFAULT_HOST, DEFAULT_PORT, proc)
            if (!ready) {
                val exitNote = if (!proc.isAlive) {
                    "ByeDPI exited (code=${runCatching { proc.exitValue() }.getOrDefault(-1)}): ${getRecentLogs().lastOrNull().orEmpty()}"
                } else {
                    "ByeDPI did not open SOCKS5 $DEFAULT_HOST:$DEFAULT_PORT within ${READY_TIMEOUT_MS}ms"
                }
                stop()
                return@withContext Result.failure(IllegalStateException(exitNote))
            }

            Log.i(TAG, "ByeDPI running on $DEFAULT_HOST:$DEFAULT_PORT preset=${config.preset}")
            Result.success(Unit)
        } catch (t: Throwable) {
            stop()
            Result.failure(t)
        }
    }

    fun isSocksAccepting(): Boolean {
        if (!isAlive) return false
        return runCatching {
            Socket().use { socket ->
                socket.connect(InetSocketAddress(DEFAULT_HOST, DEFAULT_PORT), 400)
                true
            }
        }.getOrDefault(false)
    }

    fun stop() {
        val proc: java.lang.Process?
        val reader: Thread?
        synchronized(lock) {
            proc = childProcess
            childProcess = null
            reader = logThread
            logThread = null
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

    private suspend fun waitForSocksReady(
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

    internal fun buildCommandArgs(config: ByeDpiConfig): List<String> {
        val presetArgs = when (config.preset) {
            ByeDpiPreset.STANDARD_DESYNC -> listOf(
                "--ip", DEFAULT_HOST,
                "--port", DEFAULT_PORT.toString(),
                "--split", "1",
                "--disorder", "1+s",
                "--ttl", "5",
                "--tlsrec", "1+s"
            )
            ByeDpiPreset.DISORDER_FAKE -> listOf(
                "--ip", DEFAULT_HOST,
                "--port", DEFAULT_PORT.toString(),
                "--fake", "-1",
                "--ttl", "8",
                "--disorder", "1"
            )
            ByeDpiPreset.SPLIT_TLS -> listOf(
                "--ip", DEFAULT_HOST,
                "--port", DEFAULT_PORT.toString(),
                "--tlsrec", "1+s",
                "--split", "2",
                "--oob", "1"
            )
            ByeDpiPreset.CUSTOM -> {
                val parsed = tokenizeArgs(config.customArgs)
                val out = ArrayList<String>(parsed.size + 4)
                out.add("--ip")
                out.add(DEFAULT_HOST)
                out.add("--port")
                out.add(DEFAULT_PORT.toString())
                var skipNext = false
                for (token in parsed) {
                    if (skipNext) {
                        skipNext = false
                        continue
                    }
                    if (token == "--ip" || token == "-i" || token == "--port" || token == "-p") {
                        skipNext = true
                        continue
                    }
                    out.add(token)
                }
                out
            }
        }
        return presetArgs
    }

    private fun tokenizeArgs(raw: String): List<String> {
        val tokens = ArrayList<String>()
        val current = StringBuilder()
        var inQuotes = false
        var quoteChar = '"'
        for (ch in raw.trim()) {
            when {
                inQuotes -> {
                    if (ch == quoteChar) {
                        inQuotes = false
                    } else {
                        current.append(ch)
                    }
                }
                ch == '"' || ch == '\'' -> {
                    inQuotes = true
                    quoteChar = ch
                }
                ch.isWhitespace() -> {
                    if (current.isNotEmpty()) {
                        tokens.add(current.toString())
                        current.setLength(0)
                    }
                }
                else -> current.append(ch)
            }
        }
        if (current.isNotEmpty()) {
            tokens.add(current.toString())
        }
        return tokens
    }
}
