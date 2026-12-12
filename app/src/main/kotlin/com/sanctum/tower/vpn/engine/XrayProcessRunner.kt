package com.sanctum.tower.vpn.engine

import android.content.Context
import android.util.Log
import com.sanctum.tower.vpn.model.XrayFingerprint
import com.sanctum.tower.vpn.model.XrayProfile
import com.sanctum.tower.vpn.model.XrayProtocol
import com.sanctum.tower.vpn.model.XraySecurity
import com.sanctum.tower.vpn.model.XrayTransport
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.TimeUnit

class XrayProcessRunner(context: Context) {

    private val appContext = context.applicationContext
    private val lock = Any()
    private var childProcess: java.lang.Process? = null
    private var logThread: Thread? = null
    private var activeConfigFile: File? = null
    private val recentLogs = ArrayDeque<String>(64)

    companion object {
        private const val TAG = "XrayProcessRunner"
        private const val LIB_NAME = "libxray.so"
        private const val CONFIG_PREFIX = "xray_session_"
        private const val CONFIG_SUFFIX = ".json"
        const val DEFAULT_HOST = "127.0.0.1"
        const val DEFAULT_PORT = 1080
        private const val READY_TIMEOUT_MS = 5_000L
        private const val READY_POLL_INTERVAL_MS = 50L
    }

    val isAlive: Boolean
        get() = synchronized(lock) { childProcess?.isAlive == true }

    fun getRecentLogs(): List<String> = synchronized(recentLogs) { recentLogs.toList() }

    suspend fun start(profile: XrayProfile): Result<Unit> = withContext(Dispatchers.IO) {
        stop()

        val address = profile.address.trim()
        val credential = profile.credential.trim()
        if (address.isEmpty()) {
            return@withContext Result.failure(IllegalArgumentException("Xray server address is required"))
        }
        if (profile.port !in 1..65535) {
            return@withContext Result.failure(IllegalArgumentException("Xray port must be between 1 and 65535"))
        }
        if (credential.isEmpty()) {
            val credName = if (profile.protocol == XrayProtocol.TROJAN) "password" else "UUID"
            return@withContext Result.failure(IllegalArgumentException("Xray $credName is required"))
        }

        val binary = File(appContext.applicationInfo.nativeLibraryDir, LIB_NAME)
        if (!binary.exists() || !binary.isFile) {
            return@withContext Result.failure(
                IllegalStateException(
                    "Xray binary ($LIB_NAME) missing in ${appContext.applicationInfo.nativeLibraryDir}. Bundle libxray.so for arm64-v8a to run Xray."
                )
            )
        }
        runCatching { binary.setExecutable(true, true) }

        cleanupStaleConfigs()
        val privateDir = appContext.noBackupFilesDir
        if (!privateDir.exists()) {
            privateDir.mkdirs()
        }
        val configFile = File(privateDir, "$CONFIG_PREFIX${System.currentTimeMillis()}$CONFIG_SUFFIX")

        try {
            val configJson = buildConfigJson(profile)
            configFile.writeText(configJson.toString(), Charsets.UTF_8)
            lockOwnerOnly(configFile)

            synchronized(recentLogs) { recentLogs.clear() }
            val pb = ProcessBuilder(
                binary.absolutePath,
                "run",
                "-config",
                configFile.absolutePath
            ).apply {
                directory(privateDir)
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
            }, "XrayLogReader").apply {
                isDaemon = true
                start()
            }

            synchronized(lock) {
                childProcess = proc
                logThread = readerThread
                activeConfigFile = configFile
            }

            val ready = waitForSocksReady(DEFAULT_HOST, DEFAULT_PORT, proc)
            if (!ready) {
                val exitNote = if (!proc.isAlive) {
                    val lastLine = getRecentLogs().lastOrNull().orEmpty()
                    val code = runCatching { proc.exitValue() }.getOrDefault(-1)
                    if (lastLine.isNotBlank()) {
                        "Xray exited (code=$code): $lastLine"
                    } else {
                        "Xray exited (code=$code)"
                    }
                } else {
                    "Xray did not open SOCKS5 $DEFAULT_HOST:$DEFAULT_PORT within ${READY_TIMEOUT_MS}ms"
                }
                stop()
                return@withContext Result.failure(IllegalStateException(exitNote))
            }

            Log.i(
                TAG,
                "Xray running on $DEFAULT_HOST:$DEFAULT_PORT (${profile.protocol.label}/${profile.transport.wireValue})"
            )
            Result.success(Unit)
        } catch (t: Throwable) {
            runCatching { configFile.delete() }
            stop()
            Result.failure(t)
        }
    }

    fun stop() {
        val proc: java.lang.Process?
        val reader: Thread?
        val cfgFile: File?
        synchronized(lock) {
            proc = childProcess
            childProcess = null
            reader = logThread
            logThread = null
            cfgFile = activeConfigFile
            activeConfigFile = null
        }
        try {
            if (proc != null) {
                runCatching { proc.destroy() }
                val exited = runCatching { proc.waitFor(400L, TimeUnit.MILLISECONDS) }.getOrDefault(false)
                if (!exited && proc.isAlive) {
                    runCatching { proc.destroyForcibly() }
                }
            }
            reader?.interrupt()
        } finally {
            runCatching { cfgFile?.delete() }
            cleanupStaleConfigs()
        }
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

    private fun lockOwnerOnly(file: File) {
        runCatching {
            file.setReadable(false, false)
            file.setReadable(true, true)
            file.setWritable(false, false)
            file.setWritable(true, true)
            file.setExecutable(false, false)
        }
    }

    private fun cleanupStaleConfigs() {
        runCatching {
            val dir = appContext.noBackupFilesDir ?: return
            dir.listFiles()?.forEach { file ->
                if (file.isFile &&
                    file.name.startsWith(CONFIG_PREFIX) &&
                    file.name.endsWith(CONFIG_SUFFIX)
                ) {
                    file.delete()
                }
            }
        }
    }

    internal fun buildConfigJson(profile: XrayProfile): JSONObject {
        val socksInbound = JSONObject().apply {
            put("tag", "socks-in")
            put("listen", DEFAULT_HOST)
            put("port", DEFAULT_PORT)
            put("protocol", "socks")
            put(
                "settings",
                JSONObject().apply {
                    put("auth", "noauth")
                    put("udp", true)
                }
            )
        }

        val proxyOutbound = buildProxyOutbound(profile)

        return JSONObject().apply {
            put("log", JSONObject().apply { put("loglevel", "warning") })
            put("inbounds", JSONArray().apply { put(socksInbound) })
            put("outbounds", JSONArray().apply { put(proxyOutbound) })
            put("routing", JSONObject().apply { put("domainStrategy", "AsIs") })
        }
    }

    private fun buildProxyOutbound(profile: XrayProfile): JSONObject {
        val address = profile.address.trim()
        val credential = profile.credential.trim()
        val settingsObj = when (profile.protocol) {
            XrayProtocol.VLESS -> JSONObject().apply {
                val userObj = JSONObject().apply {
                    put("id", credential)
                    put("encryption", "none")
                    val flow = profile.flow.trim()
                    if (flow.isNotEmpty()) {
                        put("flow", flow)
                    }
                }
                put(
                    "vnext",
                    JSONArray().apply {
                        put(
                            JSONObject().apply {
                                put("address", address)
                                put("port", profile.port)
                                put("users", JSONArray().apply { put(userObj) })
                            }
                        )
                    }
                )
            }

            XrayProtocol.VMESS -> JSONObject().apply {
                val userObj = JSONObject().apply {
                    put("id", credential)
                    put("alterId", 0)
                    put(
                        "security",
                        profile.cipher.trim().ifBlank { XrayProfile.DEFAULT_VMESS_CIPHER }
                    )
                }
                put(
                    "vnext",
                    JSONArray().apply {
                        put(
                            JSONObject().apply {
                                put("address", address)
                                put("port", profile.port)
                                put("users", JSONArray().apply { put(userObj) })
                            }
                        )
                    }
                )
            }

            XrayProtocol.TROJAN -> JSONObject().apply {
                put(
                    "servers",
                    JSONArray().apply {
                        put(
                            JSONObject().apply {
                                put("address", address)
                                put("port", profile.port)
                                put("password", credential)
                            }
                        )
                    }
                )
            }
        }

        val streamSettings = JSONObject().apply {
            put("network", profile.transport.wireValue)
            put("security", profile.security.wireValue)

            if (profile.security == XraySecurity.TLS) {
                val tlsObj = JSONObject().apply {
                    put("allowInsecure", profile.allowInsecure)
                    val sni = profile.sni.trim()
                    if (sni.isNotEmpty()) {
                        put("serverName", sni)
                    }
                    val alpnList = profile.alpn
                        .split(',')
                        .map { it.trim() }
                        .filter { it.isNotEmpty() }
                    if (alpnList.isNotEmpty()) {
                        put("alpn", JSONArray(alpnList))
                    }
                    if (profile.fingerprint != XrayFingerprint.NONE &&
                        profile.fingerprint.wireValue.isNotEmpty()
                    ) {
                        put("fingerprint", profile.fingerprint.wireValue)
                    }
                }
                put("tlsSettings", tlsObj)
            }

            val hostHeader = profile.hostHeader.trim()
            val effectivePath = profile.path.trim().ifBlank { "/" }
            when (profile.transport) {
                XrayTransport.WS -> {
                    put(
                        "wsSettings",
                        JSONObject().apply {
                            put("path", effectivePath)
                            if (hostHeader.isNotEmpty()) {
                                put("headers", JSONObject().apply { put("Host", hostHeader) })
                            }
                        }
                    )
                }
                XrayTransport.H2 -> {
                    put(
                        "httpSettings",
                        JSONObject().apply {
                            put("path", effectivePath)
                            if (hostHeader.isNotEmpty()) {
                                put("host", JSONArray().apply { put(hostHeader) })
                            }
                        }
                    )
                }
                XrayTransport.GRPC -> {
                    put(
                        "grpcSettings",
                        JSONObject().apply {
                            put("serviceName", profile.serviceName.trim())
                        }
                    )
                }
                XrayTransport.TCP -> {
                    put("tcpSettings", JSONObject())
                }
            }
        }

        return JSONObject().apply {
            put("tag", "proxy")
            put("protocol", profile.protocol.wireValue)
            put("settings", settingsObj)
            put("streamSettings", streamSettings)
        }
    }
}
