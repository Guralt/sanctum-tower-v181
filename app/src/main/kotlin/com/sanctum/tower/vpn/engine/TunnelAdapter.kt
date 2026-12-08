package com.sanctum.tower.vpn.engine

import com.sanctum.tower.vpn.model.MirageSettings

data class AdapterEndpoint(
    val host: String,
    val port: Int
)

interface TunnelAdapter {
    val adapterId: String
    val isAvailableInCurrentRelease: Boolean
    suspend fun start(settings: MirageSettings, protectSocket: (java.net.Socket) -> Boolean): Result<AdapterEndpoint>
    fun stop()
}

/**
 * Planned adapter registry for v1.89+ transports (SlowDNS / DNSTT and VMess).
 * In v1.88 these slots are intentionally non-executing stubs; activation occurs in Phase 3.4 (v1.89).
 */
object TunnelAdapterRegistry {

    val slowDnsSlot: TunnelAdapter = object : TunnelAdapter {
        override val adapterId: String = "slowdns_dnstt"
        override val isAvailableInCurrentRelease: Boolean = false

        override suspend fun start(
            settings: MirageSettings,
            protectSocket: (java.net.Socket) -> Boolean
        ): Result<AdapterEndpoint> = Result.failure(
            UnsupportedOperationException("SlowDNS (DNSTT) transport activates in v1.89 Phase 3.4")
        )

        override fun stop() = Unit
    }

    val vmessSlot: TunnelAdapter = object : TunnelAdapter {
        override val adapterId: String = "vmess"
        override val isAvailableInCurrentRelease: Boolean = false

        override suspend fun start(
            settings: MirageSettings,
            protectSocket: (java.net.Socket) -> Boolean
        ): Result<AdapterEndpoint> = Result.failure(
            UnsupportedOperationException("VMess adapter activates in v1.89")
        )

        override fun stop() = Unit
    }
}
