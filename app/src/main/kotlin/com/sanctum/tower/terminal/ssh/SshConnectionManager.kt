package com.sanctum.tower.terminal.ssh

import android.content.Context
import android.util.Base64
import com.jcraft.jsch.ChannelSftp
import com.jcraft.jsch.ChannelShell
import com.jcraft.jsch.HostKey
import com.jcraft.jsch.HostKeyRepository
import com.jcraft.jsch.JSch
import com.jcraft.jsch.JSchException
import com.jcraft.jsch.Session
import com.jcraft.jsch.UIKeyboardInteractive
import com.jcraft.jsch.UserInfo
import com.sanctum.tower.R
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.withContext
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

class SshConnectCancellation {
    private val cancelled = AtomicBoolean(false)
    private val activeSession = AtomicReference<Session?>(null)
    private val onCancelCallbacks = mutableListOf<() -> Unit>()
    private val lock = Any()

    val isCancelled: Boolean
        get() = cancelled.get()

    internal fun attachSession(session: Session) {
        activeSession.set(session)
        if (cancelled.get()) {
            Thread { runCatching { session.disconnect() } }.start()
        }
    }

    internal fun addCancelCallback(block: () -> Unit) {
        val runNow: Boolean
        synchronized(lock) {
            runNow = cancelled.get()
            if (!runNow) {
                onCancelCallbacks.add(block)
            }
        }
        if (runNow) block()
    }

    fun cancel() {
        if (!cancelled.compareAndSet(false, true)) return
        val callbacks: List<() -> Unit>
        synchronized(lock) {
            callbacks = onCancelCallbacks.toList()
            onCancelCallbacks.clear()
        }
        callbacks.forEach { runCatching { it() } }
        val session = activeSession.getAndSet(null)
        if (session != null) {
            Thread { runCatching { session.disconnect() } }.start()
        }
    }
}

object SshConnectionManager {

    private const val CONNECT_TIMEOUT_MS = 30_000
    private const val SERVER_ALIVE_INTERVAL_MS = 30_000
    private const val SERVER_ALIVE_COUNT_MAX = 3

    suspend fun openSession(
        context: Context,
        profile: SshProfile,
        cancellation: SshConnectCancellation,
        onVerifyHostKey: suspend (SshHostKeyPrompt) -> Boolean,
        onPromptSecret: suspend (SshTextPrompt) -> String?
    ): SshSessionResult = withContext(Dispatchers.IO) {
        val appContext = context.applicationContext
        val userCancelled = AtomicBoolean(false)
        val hostKeyChangedHost = AtomicReference<String?>(null)

        cancellation.addCancelCallback {
            userCancelled.set(true)
        }

        if (profile.authType == SshAuthType.KEY) {
            val keyFile = SshKeyStore.resolveKeyFile(appContext, profile.keyFileName)
            if (keyFile == null || !keyFile.exists()) {
                return@withContext SshSessionResult.Failed(
                    message = appContext.getString(R.string.ssh_error_missing_key)
                )
            }
        }

        var session: Session? = null

        try {
            val jsch = JSch()
            val knownHostsFile = SshKeyStore.knownHostsFile(appContext)
            jsch.setKnownHosts(knownHostsFile.absolutePath)
            val baseRepo = jsch.hostKeyRepository

            val strictRepo = object : HostKeyRepository {
                override fun check(host: String?, key: ByteArray?): Int {
                    if (host == null || key == null) return HostKeyRepository.NOT_INCLUDED
                    return when (val baseResult = baseRepo.check(host, key)) {
                        HostKeyRepository.OK -> HostKeyRepository.OK
                        HostKeyRepository.CHANGED -> {
                            hostKeyChangedHost.set(host)
                            HostKeyRepository.CHANGED
                        }
                        else -> {
                            if (cancellation.isCancelled) {
                                userCancelled.set(true)
                                return HostKeyRepository.NOT_INCLUDED
                            }
                            val keyType = runCatching { HostKey(host, key).type }.getOrDefault("unknown")
                            val fingerprint = computeSha256Fingerprint(key)
                            val displayHost = if (profile.port != SshProfile.DEFAULT_SSH_PORT) {
                                "${profile.host}:${profile.port}"
                            } else {
                                profile.host
                            }
                            val accepted = awaitBlocking(cancellation) {
                                onVerifyHostKey(
                                    SshHostKeyPrompt(
                                        host = displayHost,
                                        keyType = keyType,
                                        fingerprintSha256 = fingerprint
                                    )
                                )
                            } ?: false
                            if (!accepted) {
                                userCancelled.set(true)
                                HostKeyRepository.NOT_INCLUDED
                            } else {
                                val hk = HostKey(host, key)
                                baseRepo.add(hk, null)
                                HostKeyRepository.OK
                            }
                        }
                    }
                }

                override fun add(hostkey: HostKey?, ui: UserInfo?) {
                    baseRepo.add(hostkey, ui)
                }

                override fun remove(host: String?, type: String?) {
                    baseRepo.remove(host, type)
                }

                override fun remove(host: String?, type: String?, key: ByteArray?) {
                    baseRepo.remove(host, type, key)
                }

                override fun getKnownHostsRepositoryID(): String? = baseRepo.knownHostsRepositoryID

                override fun getHostKey(): Array<HostKey>? = baseRepo.hostKey

                override fun getHostKey(host: String?, type: String?): Array<HostKey>? =
                    baseRepo.getHostKey(host, type)
            }

            jsch.hostKeyRepository = strictRepo

            if (profile.authType == SshAuthType.KEY) {
                val keyFile = SshKeyStore.resolveKeyFile(appContext, profile.keyFileName)
                    ?: throw IllegalStateException(appContext.getString(R.string.ssh_error_missing_key))
                jsch.addIdentity(keyFile.absolutePath)
            }

            val createdSession = jsch.getSession(
                profile.username,
                profile.host,
                profile.port.coerceIn(1, 65535)
            )
            session = createdSession
            cancellation.attachSession(createdSession)

            createdSession.hostKeyRepository = strictRepo
            createdSession.setConfig("StrictHostKeyChecking", "yes")
            createdSession.setConfig(
                "PreferredAuthentications",
                if (profile.authType == SshAuthType.KEY) {
                    "publickey"
                } else {
                    "password,keyboard-interactive"
                }
            )
            createdSession.setServerAliveInterval(SERVER_ALIVE_INTERVAL_MS)
            createdSession.setServerAliveCountMax(SERVER_ALIVE_COUNT_MAX)

            if (profile.authType == SshAuthType.PASSWORD &&
                profile.savePassword &&
                !profile.password.isNullOrEmpty()
            ) {
                createdSession.setPassword(profile.password)
            }

            var currentPassword: String? =
                if (profile.authType == SshAuthType.PASSWORD && profile.savePassword) {
                    profile.password
                } else {
                    null
                }
            var currentPassphrase: String? = null
            var triedSavedKbInteractive = false

            val userInfo = object : UserInfo, UIKeyboardInteractive {
                override fun getPassword(): String? = currentPassword

                override fun getPassphrase(): String? = currentPassphrase

                override fun promptPassword(message: String?): Boolean {
                    if (cancellation.isCancelled) {
                        userCancelled.set(true)
                        return false
                    }
                    val input = awaitBlocking(cancellation) {
                        onPromptSecret(
                            SshTextPrompt(
                                title = appContext.getString(R.string.ssh_prompt_password_title),
                                message = appContext.getString(
                                    R.string.ssh_prompt_password_message,
                                    profile.displayEndpoint()
                                ),
                                isMasked = true
                            )
                        )
                    }
                    if (input == null) {
                        userCancelled.set(true)
                        return false
                    }
                    currentPassword = input
                    return true
                }

                override fun promptPassphrase(message: String?): Boolean {
                    if (cancellation.isCancelled) {
                        userCancelled.set(true)
                        return false
                    }
                    val input = awaitBlocking(cancellation) {
                        onPromptSecret(
                            SshTextPrompt(
                                title = appContext.getString(R.string.ssh_prompt_passphrase_title),
                                message = appContext.getString(
                                    R.string.ssh_prompt_passphrase_message,
                                    profile.keyFileName ?: profile.name
                                ),
                                isMasked = true
                            )
                        )
                    }
                    if (input == null) {
                        userCancelled.set(true)
                        return false
                    }
                    currentPassphrase = input
                    return true
                }

                override fun promptYesNo(message: String?): Boolean = false

                override fun showMessage(message: String?) = Unit

                override fun promptKeyboardInteractive(
                    destination: String?,
                    name: String?,
                    instruction: String?,
                    prompt: Array<out String>?,
                    echo: BooleanArray?
                ): Array<String>? {
                    if (prompt == null || echo == null || prompt.isEmpty()) return emptyArray()
                    if (cancellation.isCancelled) {
                        userCancelled.set(true)
                        return null
                    }
                    if (prompt.size == 1 &&
                        !echo[0] &&
                        profile.authType == SshAuthType.PASSWORD &&
                        profile.savePassword &&
                        !profile.password.isNullOrEmpty() &&
                        !triedSavedKbInteractive
                    ) {
                        triedSavedKbInteractive = true
                        return arrayOf(profile.password)
                    }
                    val responses = Array(prompt.size) { "" }
                    for (i in prompt.indices) {
                        val promptText = prompt[i].ifBlank {
                            appContext.getString(
                                R.string.ssh_prompt_password_message,
                                profile.displayEndpoint()
                            )
                        }
                        val answer = awaitBlocking(cancellation) {
                            onPromptSecret(
                                SshTextPrompt(
                                    title = name?.takeIf { it.isNotBlank() }
                                        ?: appContext.getString(R.string.ssh_prompt_password_title),
                                    message = promptText,
                                    isMasked = !echo[i]
                                )
                            )
                        }
                        if (answer == null) {
                            userCancelled.set(true)
                            return null
                        }
                        responses[i] = answer
                    }
                    return responses
                }
            }

            createdSession.userInfo = userInfo
            createdSession.connect(CONNECT_TIMEOUT_MS)

            if (cancellation.isCancelled) {
                userCancelled.set(true)
                runCatching { createdSession.disconnect() }
                return@withContext SshSessionResult.Cancelled
            }

            SshSessionResult.Connected(createdSession)
        } catch (t: Throwable) {
            runCatching { session?.disconnect() }

            if (userCancelled.get() || cancellation.isCancelled) {
                return@withContext SshSessionResult.Cancelled
            }

            val changedHost = hostKeyChangedHost.get()
            if (changedHost != null || isHostKeyChangedThrowable(t)) {
                return@withContext SshSessionResult.Failed(
                    message = appContext.getString(
                        R.string.ssh_error_host_key_changed,
                        profile.host
                    ),
                    isHostKeyChanged = true
                )
            }

            SshSessionResult.Failed(
                message = mapErrorMessage(appContext, profile, t),
                isHostKeyChanged = false
            )
        }
    }

    suspend fun connect(
        context: Context,
        profile: SshProfile,
        cancellation: SshConnectCancellation,
        onVerifyHostKey: suspend (SshHostKeyPrompt) -> Boolean,
        onPromptSecret: suspend (SshTextPrompt) -> String?
    ): SshConnectResult = withContext(Dispatchers.IO) {
        val sessionResult = openSession(
            context = context,
            profile = profile,
            cancellation = cancellation,
            onVerifyHostKey = onVerifyHostKey,
            onPromptSecret = onPromptSecret
        )
        val session = when (sessionResult) {
            is SshSessionResult.Connected -> sessionResult.session
            is SshSessionResult.Cancelled -> return@withContext SshConnectResult.Cancelled
            is SshSessionResult.Failed -> return@withContext SshConnectResult.Failed(
                message = sessionResult.message,
                isHostKeyChanged = sessionResult.isHostKeyChanged
            )
        }

        var channel: ChannelShell? = null
        try {
            val shellChannel = session.openChannel("shell") as ChannelShell
            channel = shellChannel
            shellChannel.setPty(true)
            shellChannel.setPtyType("xterm-256color")
            shellChannel.setPtySize(80, 24, 0, 0)
            shellChannel.connect(CONNECT_TIMEOUT_MS)

            if (cancellation.isCancelled) {
                runCatching { shellChannel.disconnect() }
                runCatching { session.disconnect() }
                return@withContext SshConnectResult.Cancelled
            }

            SshConnectResult.Connected(
                profile = profile,
                transport = SshTerminalTransport(session, shellChannel)
            )
        } catch (t: Throwable) {
            runCatching { channel?.disconnect() }
            runCatching { session.disconnect() }

            if (cancellation.isCancelled) {
                return@withContext SshConnectResult.Cancelled
            }

            SshConnectResult.Failed(
                message = mapErrorMessage(context.applicationContext, profile, t),
                isHostKeyChanged = false
            )
        }
    }

    suspend fun openSftp(
        context: Context,
        profile: SshProfile,
        cancellation: SshConnectCancellation,
        onVerifyHostKey: suspend (SshHostKeyPrompt) -> Boolean,
        onPromptSecret: suspend (SshTextPrompt) -> String?
    ): SftpConnectResult = withContext(Dispatchers.IO) {
        val sessionResult = openSession(
            context = context,
            profile = profile,
            cancellation = cancellation,
            onVerifyHostKey = onVerifyHostKey,
            onPromptSecret = onPromptSecret
        )
        val session = when (sessionResult) {
            is SshSessionResult.Connected -> sessionResult.session
            is SshSessionResult.Cancelled -> return@withContext SftpConnectResult.Cancelled
            is SshSessionResult.Failed -> return@withContext SftpConnectResult.Failed(
                message = sessionResult.message,
                isHostKeyChanged = sessionResult.isHostKeyChanged
            )
        }

        var sftpChannel: ChannelSftp? = null
        try {
            val channel = session.openChannel("sftp") as ChannelSftp
            sftpChannel = channel
            channel.connect(CONNECT_TIMEOUT_MS)

            if (cancellation.isCancelled) {
                runCatching { channel.disconnect() }
                runCatching { session.disconnect() }
                return@withContext SftpConnectResult.Cancelled
            }

            SftpConnectResult.Connected(
                profile = profile,
                session = session,
                channel = channel
            )
        } catch (t: Throwable) {
            runCatching { sftpChannel?.disconnect() }
            runCatching { session.disconnect() }

            if (cancellation.isCancelled) {
                return@withContext SftpConnectResult.Cancelled
            }

            SftpConnectResult.Failed(
                message = mapErrorMessage(context.applicationContext, profile, t),
                isHostKeyChanged = false
            )
        }
    }

    private fun <T> awaitBlocking(
        cancellation: SshConnectCancellation,
        block: suspend () -> T
    ): T? {
        val cancelSignal = CompletableDeferred<Unit>()
        cancellation.addCancelCallback {
            cancelSignal.complete(Unit)
        }
        if (cancellation.isCancelled) return null
        return runBlocking {
            val resultDeferred = async { runCatching { block() }.getOrNull() }
            select<T?> {
                resultDeferred.onAwait { it }
                cancelSignal.onAwait {
                    resultDeferred.cancel()
                    null
                }
            }
        }
    }

    private fun computeSha256Fingerprint(keyBytes: ByteArray): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(keyBytes)
        val encoded = Base64.encodeToString(digest, Base64.NO_PADDING or Base64.NO_WRAP)
        return "SHA256:$encoded"
    }

    private fun isHostKeyChangedThrowable(t: Throwable): Boolean {
        var cur: Throwable? = t
        while (cur != null) {
            val msg = cur.message.orEmpty()
            if (msg.contains("HostKey has been changed", ignoreCase = true) ||
                msg.contains("RemoteHostKey", ignoreCase = true) && msg.contains("changed", ignoreCase = true)
            ) {
                return true
            }
            cur = cur.cause
        }
        return false
    }

    private fun mapErrorMessage(
        context: Context,
        profile: SshProfile,
        t: Throwable
    ): String {
        val causes = generateSequence(t) { it.cause }.toList()
        if (causes.any { it is UnknownHostException }) {
            return context.getString(R.string.ssh_error_unknown_host, profile.host)
        }
        if (causes.any { it is SocketTimeoutException } ||
            causes.any { it.message?.contains("timed out", ignoreCase = true) == true ||
                it.message?.contains("timeout", ignoreCase = true) == true }
        ) {
            return context.getString(R.string.ssh_error_timeout, profile.host, profile.port)
        }
        if (causes.any { it is ConnectException || it is NoRouteToHostException }) {
            return context.getString(R.string.ssh_error_unreachable, profile.host, profile.port)
        }
        val jschCause = causes.filterIsInstance<JSchException>().firstOrNull()
        val msg = jschCause?.message ?: t.message.orEmpty()
        return when {
            msg.contains("Auth fail", ignoreCase = true) ||
                msg.contains("USERAUTH fail", ignoreCase = true) ||
                msg.contains("Auth cancel", ignoreCase = true) ->
                context.getString(R.string.ssh_error_auth_failed)
            msg.contains("invalid privatekey", ignoreCase = true) ->
                context.getString(R.string.ssh_error_invalid_key)
            msg.contains("UnknownHostKey", ignoreCase = true) ->
                context.getString(R.string.ssh_error_host_key_rejected, profile.host)
            msg.contains("ECONNREFUSED", ignoreCase = true) ||
                msg.contains("Connection refused", ignoreCase = true) ||
                msg.contains("EHOSTUNREACH", ignoreCase = true) ||
                msg.contains("ENETUNREACH", ignoreCase = true) ->
                context.getString(R.string.ssh_error_unreachable, profile.host, profile.port)
            msg.isNotBlank() ->
                context.getString(R.string.ssh_error_generic, msg)
            else ->
                context.getString(R.string.ssh_error_generic, t.javaClass.simpleName)
        }
    }
}
