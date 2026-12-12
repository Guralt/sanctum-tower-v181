package com.sanctum.tower.vpn.engine

import android.content.Context
import android.util.Log
import com.jcraft.jsch.ChannelDirectTCPIP
import com.jcraft.jsch.HostKey
import com.jcraft.jsch.HostKeyRepository
import com.jcraft.jsch.JSch
import com.jcraft.jsch.Session
import com.jcraft.jsch.UserInfo
import com.sanctum.tower.terminal.ssh.SshKeyStore
import com.sanctum.tower.vpn.model.TunnelCoreConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.Socket

class MirageSshEngine(context: Context) {

    private val appContext = context.applicationContext
    private val sessionLock = Any()

    @Volatile
    private var activeSession: Session? = null

    companion object {
        private const val TAG = "MirageSshEngine"
        private const val CONNECT_TIMEOUT_MS = 15_000
        private const val SERVER_ALIVE_INTERVAL_MS = 15_000
        private const val SERVER_ALIVE_COUNT_MAX = 3
        private const val DIRECT_TCPIP_TIMEOUT_MS = 10_000
    }

    val isConnected: Boolean
        get() = activeSession?.isConnected == true

    suspend fun connect(
        config: TunnelCoreConfig,
        hostKeyAlias: String? = null,
        connectTimeoutMs: Int = CONNECT_TIMEOUT_MS,
        protectSocket: (Socket) -> Boolean
    ): Result<Session> = withContext(Dispatchers.IO) {
        disconnect()

        val host = config.sshHost.trim()
        val port = config.sshPort.coerceIn(1, 65535)
        val user = config.sshUsername.trim()
        if (host.isEmpty()) {
            return@withContext Result.failure(IllegalArgumentException("SSH Host is required"))
        }
        if (user.isEmpty()) {
            return@withContext Result.failure(IllegalArgumentException("SSH Username is required"))
        }

        val hasPrivateKey = config.sshPrivateKeyPem.isNotBlank()
        if (!hasPrivateKey && config.sshPassword.isEmpty()) {
            return@withContext Result.failure(IllegalArgumentException("Enter an SSH Password or Private Key"))
        }

        var session: Session? = null
        try {
            val jsch = JSch()
            val knownHostsFile = SshKeyStore.knownHostsFile(appContext)
            jsch.setKnownHosts(knownHostsFile.absolutePath)
            val baseRepo = jsch.hostKeyRepository

            // Reuses shared known_hosts storage; enforces CHANGED rejection while allowing first-seen TOFU for headless VPN start.
            val serviceRepo = object : HostKeyRepository {
                override fun check(hostKeyHost: String?, key: ByteArray?): Int {
                    if (hostKeyHost == null || key == null) return HostKeyRepository.NOT_INCLUDED
                    return when (baseRepo.check(hostKeyHost, key)) {
                        HostKeyRepository.OK -> HostKeyRepository.OK
                        HostKeyRepository.CHANGED -> {
                            Log.e(TAG, "SSH host key CHANGED for $hostKeyHost — rejecting")
                            HostKeyRepository.CHANGED
                        }
                        else -> {
                            runCatching { baseRepo.add(HostKey(hostKeyHost, key), null) }
                            HostKeyRepository.OK
                        }
                    }
                }

                override fun add(hostkey: HostKey?, ui: UserInfo?) = baseRepo.add(hostkey, ui)
                override fun remove(h: String?, type: String?) = baseRepo.remove(h, type)
                override fun remove(h: String?, type: String?, key: ByteArray?) = baseRepo.remove(h, type, key)
                override fun getKnownHostsRepositoryID(): String? = baseRepo.knownHostsRepositoryID
                override fun getHostKey(): Array<HostKey>? = baseRepo.hostKey
                override fun getHostKey(h: String?, type: String?): Array<HostKey>? = baseRepo.getHostKey(h, type)
            }
            jsch.hostKeyRepository = serviceRepo

            if (hasPrivateKey) {
                val passphraseBytes = if (config.sshKeyPassphrase.isNotEmpty()) {
                    config.sshKeyPassphrase.toByteArray(Charsets.UTF_8)
                } else {
                    null
                }
                jsch.addIdentity(
                    "mirage_inline_key",
                    config.sshPrivateKeyPem.trim().toByteArray(Charsets.UTF_8),
                    null,
                    passphraseBytes
                )
            }

            val created = jsch.getSession(user, host, port)
            session = created
            if (!hostKeyAlias.isNullOrBlank()) {
                created.setHostKeyAlias(hostKeyAlias)
            }
            created.hostKeyRepository = serviceRepo
            created.setSocketFactory(
                MiragePayloadTransport(
                    config = config,
                    protectSocket = protectSocket,
                    connectTimeoutMs = connectTimeoutMs,
                    handshakeReadTimeoutMs = connectTimeoutMs.coerceAtMost(10_000)
                )
            )
            created.setConfig("StrictHostKeyChecking", "yes")
            created.setConfig(
                "PreferredAuthentications",
                if (hasPrivateKey) "publickey,password,keyboard-interactive" else "password,keyboard-interactive"
            )
            created.setServerAliveInterval(SERVER_ALIVE_INTERVAL_MS)
            created.setServerAliveCountMax(SERVER_ALIVE_COUNT_MAX)
            if (config.sshPassword.isNotEmpty()) {
                created.setPassword(config.sshPassword)
            }
            created.userInfo = object : UserInfo {
                override fun getPassphrase(): String? = config.sshKeyPassphrase.ifEmpty { null }
                override fun getPassword(): String? = config.sshPassword.ifEmpty { null }
                override fun promptPassword(message: String?): Boolean = config.sshPassword.isNotEmpty()
                override fun promptPassphrase(message: String?): Boolean = config.sshKeyPassphrase.isNotEmpty()
                override fun promptYesNo(message: String?): Boolean = false
                override fun showMessage(message: String?) = Unit
            }

            created.connect(connectTimeoutMs)
            synchronized(sessionLock) {
                activeSession = created
            }
            Log.i(TAG, "SSH connected to $host:$port as $user")
            Result.success(created)
        } catch (t: Throwable) {
            runCatching { session?.disconnect() }
            Result.failure(t)
        }
    }

    fun openDirectTcpIp(targetHost: String, targetPort: Int): ChannelDirectTCPIP {
        val current = activeSession ?: throw IllegalStateException("SSH session is not connected")
        if (!current.isConnected) throw IllegalStateException("SSH session disconnected")
        val ch = current.openChannel("direct-tcpip") as ChannelDirectTCPIP
        ch.setHost(targetHost)
        ch.setPort(targetPort)
        ch.connect(DIRECT_TCPIP_TIMEOUT_MS)
        return ch
    }

    fun disconnect() {
        val existing: Session?
        synchronized(sessionLock) {
            existing = activeSession
            activeSession = null
        }
        runCatching { existing?.disconnect() }
    }
}
