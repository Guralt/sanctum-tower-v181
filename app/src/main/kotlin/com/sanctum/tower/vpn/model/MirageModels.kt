package com.sanctum.tower.vpn.model

enum class MirageAccessProtocol {
    BYEDPI,
    TUNNEL_CORE,
    WIREGUARD,
    SLOWDNS
}

enum class ByeDpiPreset {
    STANDARD_DESYNC,
    DISORDER_FAKE,
    SPLIT_TLS,
    CUSTOM
}

enum class InjectionMode {
    DIRECT,
    HTTP_UPGRADE,
    WEBSOCKET
}

enum class MirageComponentStatus {
    OFF,
    STARTING,
    READY,
    ACTIVE,
    BYPASS,
    DOWN,
    ERROR
}

data class ByeDpiConfig(
    val preset: ByeDpiPreset = ByeDpiPreset.STANDARD_DESYNC,
    val customArgs: String = DEFAULT_CUSTOM_ARGS
) {
    companion object {
        const val DEFAULT_CUSTOM_ARGS = "--split 1 --disorder 1+s --ttl 5 --tlsrec 1+s"
    }
}

data class TunnelCoreConfig(
    val injectionMode: InjectionMode = InjectionMode.WEBSOCKET,
    val sshHost: String = "",
    val sshPort: Int = DEFAULT_SSH_PORT,
    val sshUsername: String = "",
    val sshPassword: String = "",
    val sshPrivateKeyPem: String = "",
    val sshKeyPassphrase: String = "",
    val proxyTcpHostPort: String = "",
    val bugHost: String = "",
    val useTlsWrap: Boolean = false,
    val payload: String = DEFAULT_WEBSOCKET_PAYLOAD,
    val udpgwPrimaryPort: Int = DEFAULT_UDPGW_PRIMARY_PORT,
    val udpgwFallbackPort: Int = DEFAULT_UDPGW_FALLBACK_PORT
) {
    companion object {
        const val DEFAULT_SSH_PORT = 22
        const val DEFAULT_UDPGW_PRIMARY_PORT = 7200
        const val DEFAULT_UDPGW_FALLBACK_PORT = 446
        const val DEFAULT_WEBSOCKET_PAYLOAD =
            "GET / HTTP/1.1[crlf]Host: [host][crlf]Upgrade: websocket[crlf]Connection: Upgrade[crlf][crlf]"
    }
}

data class SlowDnsPreviewConfig(
    val nameserverDomain: String = "",
    val resolverIp: String = "1.1.1.1",
    val publicKeyHex: String = ""
)

data class MirageSettings(
    val accessProtocol: MirageAccessProtocol = MirageAccessProtocol.WIREGUARD,
    val byeDpiConfig: ByeDpiConfig = ByeDpiConfig(),
    val tunnelCoreConfig: TunnelCoreConfig = TunnelCoreConfig(),
    val slowDnsPreviewConfig: SlowDnsPreviewConfig = SlowDnsPreviewConfig()
)

data class MirageDiagnosticsState(
    val accessProtocol: MirageAccessProtocol = MirageAccessProtocol.WIREGUARD,
    val transportLabel: String = "WireGuard",
    val socks5Status: MirageComponentStatus = MirageComponentStatus.OFF,
    val socks5Endpoint: String = "127.0.0.1:1080",
    val mapDnsStatus: MirageComponentStatus = MirageComponentStatus.OFF,
    val activeUdpgwPort: Int? = null,
    val udpgwTcpOnlyFallback: Boolean = false,
    val autoPingMs: Long? = null,
    val autoPingTimedOut: Boolean = false,
    val statusNote: String? = null
)
