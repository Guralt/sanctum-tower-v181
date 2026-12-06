package com.sanctum.tower.terminal.ssh

import com.termux.terminal.TerminalTransport
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

data class SshHandoffPayload(
    val label: String,
    val transport: TerminalTransport,
    val profileId: String? = null
)

object SshSessionHandoff {
    private val pending = ConcurrentHashMap<String, SshHandoffPayload>()

    fun put(label: String, transport: TerminalTransport, profileId: String? = null): String {
        val token = UUID.randomUUID().toString()
        pending[token] = SshHandoffPayload(label = label, transport = transport, profileId = profileId)
        return token
    }

    fun take(token: String?): SshHandoffPayload? {
        if (token.isNullOrBlank()) return null
        return pending.remove(token)
    }
}
