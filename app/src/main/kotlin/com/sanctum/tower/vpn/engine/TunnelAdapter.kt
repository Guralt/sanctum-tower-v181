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
 * Transport adapter registry for SlowDNS / DNSTT (active in v1.89) and future VMess extensions.
 */
object TunnelAdapterRegistry {

    fun slowDns(context: android.content.Context): SlowDnsAdapter = SlowDnsAdapter(context)

    val vmessSlot: TunnelAdapter = object : TunnelAdapter {
        override val adapterId: String = "vmess"
        override val isAvailableInCurrentRelease: Boolean = false

        override suspend fun start(
            settings: MirageSettings,
            protectSocket: (java.net.Socket) -> Boolean
        ): Result<AdapterEndpoint> = Result.failure(
            UnsupportedOperationException("VMess adapter is not enabled in this release")
        )

        override fun stop() = Unit
    }
}
