package com.sanctum.tower.vpn.model

enum class MirageAccessProtocol {
    BYEDPI,
    TUNNEL_CORE,
    WIREGUARD,
    SLOWDNS,
    XRAY
}

enum class XrayProtocol(val label: String, val wireValue: String) {
    VLESS("VLESS", "vless"),
    VMESS("VMess", "vmess"),
    TROJAN("Trojan", "trojan")
}

enum class XrayTransport(val label: String, val wireValue: String) {
    WS("WebSocket", "ws"),
    TCP("TCP", "tcp"),
    H2("HTTP/2", "h2"),
    GRPC("gRPC", "grpc")
}

enum class XraySecurity(val label: String, val wireValue: String) {
    TLS("TLS", "tls"),
    NONE("None", "none")
}

enum class XrayFingerprint(val label: String, val wireValue: String) {
    CHROME("chrome", "chrome"),
    FIREFOX("firefox", "firefox"),
    RANDOMIZED("randomized", "randomized"),
    NONE("none", "")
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
    val allowInsecure: Boolean = false,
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

enum class SlowDnsMode {
    SIMPLE,
    EXPERIMENTAL
}

data class SlowDnsPreviewConfig(
    val nameserverDomain: String = "",
    val resolverIp: String = "1.1.1.1",
    val publicKeyHex: String = ""
)

data class SlowDnsExperimentalConfig(
    val username: String = "",
    val password: String = "",
    val host: String = "",
    val hostSlowDns: String = "",
    val pubKey: String = "",
    val portsOpenSsh: String = "",
    val portsDns: String = "",
    val portSshUdp: String = "",
    val portsDropbear: String = "",
    val portsSshWs: String = "",
    val portsSshSslWs: String = "",
    val portSslTls: String = "",
    val portsBadVpnUdp: String = "",
    val payloadWss: String = "",
    val allowInsecure: Boolean = false,
    val lastWinningCandidateKey: String = "",
    val lastWinningFingerprint: String = ""
) {
    fun computeFingerprint(): String {
        val raw = listOf(
            username.trim(),
            host.trim(),
            hostSlowDns.trim(),
            pubKey.trim().lowercase(),
            portsOpenSsh.trim(),
            portsDns.trim(),
            portsDropbear.trim(),
            portsSshWs.trim(),
            portsSshSslWs.trim(),
            portSslTls.trim(),
            payloadWss.trim(),
            allowInsecure.toString()
        ).joinToString("|")
        return raw.hashCode().toString()
    }
}

data class XrayProfile(
    val id: String = java.util.UUID.randomUUID().toString(),
    val remark: String = "",
    val protocol: XrayProtocol = XrayProtocol.VLESS,
    val address: String = "",
    val port: Int = DEFAULT_PORT,
    val credential: String = "",
    val flow: String = "",
    val cipher: String = DEFAULT_VMESS_CIPHER,
    val transport: XrayTransport = XrayTransport.WS,
    val security: XraySecurity = XraySecurity.TLS,
    val sni: String = "",
    val hostHeader: String = "",
    val path: String = "/",
    val serviceName: String = "",
    val alpn: String = "",
    val fingerprint: XrayFingerprint = XrayFingerprint.CHROME,
    val allowInsecure: Boolean = false
) {
    fun displayName(): String = remark.trim().ifBlank {
        address.trim().ifBlank { "${protocol.label}:$port" }
    }

    companion object {
        const val DEFAULT_PORT = 443
        const val DEFAULT_VMESS_CIPHER = "auto"
        const val FLOW_VISION = "xtls-rprx-vision"
    }
}

data class MirageSettings(
    val accessProtocol: MirageAccessProtocol = MirageAccessProtocol.WIREGUARD,
    val byeDpiConfig: ByeDpiConfig = ByeDpiConfig(),
    val tunnelCoreConfig: TunnelCoreConfig = TunnelCoreConfig(),
    val slowDnsMode: SlowDnsMode = SlowDnsMode.SIMPLE,
    val slowDnsPreviewConfig: SlowDnsPreviewConfig = SlowDnsPreviewConfig(),
    val slowDnsExperimentalConfig: SlowDnsExperimentalConfig = SlowDnsExperimentalConfig(),
    val xrayProfiles: List<XrayProfile> = emptyList(),
    val selectedXrayProfileId: String? = null
) {
    fun activeXrayProfile(): XrayProfile? =
        selectedXrayProfileId?.let { id -> xrayProfiles.firstOrNull { it.id == id } }
            ?: xrayProfiles.firstOrNull()
}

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
    val statusNote: String? = null,
    val sweepInProgress: Boolean = false,
    val activeSweepCandidate: String? = null,
    val sweepLogs: List<String> = emptyList()
)
