package com.sanctum.tower.terminal.ssh

import com.jcraft.jsch.ChannelSftp
import com.jcraft.jsch.Session
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

enum class SshAuthType {
    PASSWORD,
    KEY
}

data class SshProfile(
    val id: String,
    val name: String,
    val host: String,
    val port: Int = DEFAULT_SSH_PORT,
    val username: String,
    val authType: SshAuthType = SshAuthType.PASSWORD,
    val savePassword: Boolean = false,
    val password: String? = null,
    val keyFileName: String? = null
) {
    fun displayEndpoint(): String =
        if (port == DEFAULT_SSH_PORT) "$username@$host" else "$username@$host:$port"

    companion object {
        const val DEFAULT_SSH_PORT = 22
    }
}

data class SshHostKeyPrompt(
    val host: String,
    val keyType: String,
    val fingerprintSha256: String
)

data class SshTextPrompt(
    val title: String,
    val message: String,
    val isMasked: Boolean
)

sealed interface SshSessionResult {
    data class Connected(
        val session: Session
    ) : SshSessionResult

    data object Cancelled : SshSessionResult

    data class Failed(
        val message: String,
        val isHostKeyChanged: Boolean = false
    ) : SshSessionResult
}

sealed interface SshConnectResult {
    data class Connected(
        val profile: SshProfile,
        val transport: SshTerminalTransport
    ) : SshConnectResult

    data object Cancelled : SshConnectResult

    data class Failed(
        val message: String,
        val isHostKeyChanged: Boolean = false
    ) : SshConnectResult
}

sealed interface SftpConnectResult {
    data class Connected(
        val profile: SshProfile,
        val session: Session,
        val channel: ChannelSftp
    ) : SftpConnectResult

    data object Cancelled : SftpConnectResult

    data class Failed(
        val message: String,
        val isHostKeyChanged: Boolean = false
    ) : SftpConnectResult
}

data class SftpFileItem(
    val name: String,
    val path: String,
    val isDirectory: Boolean,
    val isSymlink: Boolean = false,
    val size: Long = 0L,
    val permissions: String = "",
    val modifiedTimeEpochSec: Long = 0L
) {
    fun displaySize(): String {
        if (isDirectory) return ""
        if (size < 1024) return "$size B"
        val kb = size / 1024.0
        if (kb < 1024) return String.format(Locale.US, "%.1f KB", kb)
        val mb = kb / 1024.0
        if (mb < 1024) return String.format(Locale.US, "%.1f MB", mb)
        val gb = mb / 1024.0
        return String.format(Locale.US, "%.2f GB", gb)
    }

    fun displayModifiedTime(): String {
        if (modifiedTimeEpochSec <= 0) return ""
        val date = Date(modifiedTimeEpochSec * 1000)
        val format = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault())
        return format.format(date)
    }
}
