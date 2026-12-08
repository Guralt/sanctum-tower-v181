package com.sanctum.tower.vpn.model

enum class VpnProtocol {
    SMART,
    WIREGUARD_UDP,
    WIREGUARD_TCP,
    STEALTH;

    val transmissionParam: String
        get() = when (this) {
            SMART, WIREGUARD_UDP -> "udp"
            WIREGUARD_TCP -> "tcp"
            STEALTH -> "tls"
        }

    val defaultPort: Int
        get() = when (this) {
            SMART, WIREGUARD_UDP -> 51820
            WIREGUARD_TCP -> 443
            STEALTH -> 443
        }

    val apiName: String
        get() = when (this) {
            SMART -> "WireGuard"
            WIREGUARD_UDP -> "WireGuardUDP"
            WIREGUARD_TCP -> "WireGuardTCP"
            STEALTH -> "WireGuardTLS"
        }

    val readableName: String
        get() = when (this) {
            SMART -> "Smart"
            WIREGUARD_UDP -> "WireGuard (UDP)"
            WIREGUARD_TCP -> "WireGuard (TCP)"
            STEALTH -> "Stealth (TLS)"
        }
}

enum class SplitTunnelMode {
    EXCLUDED,
    INCLUDED
}

enum class VpnTunnelState {
    DISCONNECTED,
    CONNECTING,
    CONNECTED,
    RECONNECTING,
    DISCONNECTING,
    ERROR
}

data class VpnSettings(
    val protocol: VpnProtocol = VpnProtocol.SMART,
    val protonProtocolsBeta: Boolean = false,
    val splitTunnelEnabled: Boolean = false,
    val splitTunnelMode: SplitTunnelMode = SplitTunnelMode.EXCLUDED,
    val splitTunnelPackages: Set<String> = emptySet(),
    val splitTunnelWhitelist: List<String> = emptyList(),
    val splitTunnelBlocklist: List<String> = emptyList(),
    val lanConnections: Boolean = false,
    val customDnsEnabled: Boolean = false,
    val customDnsServers: List<String> = emptyList(),
    val ipv6Support: Boolean = true,
    val mtu: Int = DEFAULT_MTU,
    val selectedCountry: String = FASTEST_SERVER_CODE,
    val selectedProfileId: String? = null
) {
    companion object {
        const val FASTEST_SERVER_CODE = "FASTEST"
        const val DEFAULT_MTU = 1280
        const val ALT_MTU = 1420
    }
}

data class WireGuardProfile(
    val id: String,
    val name: String,
    val fileName: String,
    val interfaceAddress: String,
    val privateKey: String,
    val publicKey: String,
    val endpoint: String,
    val dns: String? = null,
    val allowedIPs: String = "0.0.0.0/0, ::/0",
    val importedAt: Long = System.currentTimeMillis()
)

data class VpnRuntimeState(
    val state: VpnTunnelState = VpnTunnelState.DISCONNECTED,
    val accessProtocol: MirageAccessProtocol = MirageAccessProtocol.WIREGUARD,
    val serverName: String? = null,
    val countryCode: String? = null,
    val countryName: String? = null,
    val exitIpV4: String? = null,
    val exitIpV6: String? = null,
    val protocolInUse: VpnProtocol? = null,
    val activeUdpgwPort: Int? = null,
    val bytesRx: Long = 0L,
    val bytesTx: Long = 0L,
    val connectedAtMs: Long = 0L,
    val fallbackNote: String? = null,
    val errorMessage: String? = null
) {
    val isProtected: Boolean
        get() = state == VpnTunnelState.CONNECTED
}
