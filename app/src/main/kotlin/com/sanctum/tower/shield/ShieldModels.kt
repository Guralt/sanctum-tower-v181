package com.sanctum.tower.shield

enum class ShieldMode(val code: Int) {
    OFF(0),
    MALWARE_ONLY(1),
    MALWARE_TRACKERS(2),
    FULL(3);

    val isEnabled: Boolean get() = this != OFF

    companion object {
        fun fromCode(code: Int): ShieldMode =
            entries.find { it.code == code } ?: OFF
    }
}

enum class DohProvider(
    val id: String,
    val displayName: String,
    val host: String,
    val endpointUrl: String
) {
    CLOUDFLARE(
        id = "cloudflare",
        displayName = "Cloudflare (1.1.1.1)",
        host = "cloudflare-dns.com",
        endpointUrl = "https://cloudflare-dns.com/dns-query"
    ),
    QUAD9(
        id = "quad9",
        displayName = "Quad9 (9.9.9.9)",
        host = "dns.quad9.net",
        endpointUrl = "https://dns.quad9.net/dns-query"
    ),
    ADGUARD(
        id = "adguard",
        displayName = "AdGuard DNS",
        host = "dns.adguard-dns.com",
        endpointUrl = "https://dns.adguard-dns.com/dns-query"
    );

    companion object {
        fun fromId(id: String?): DohProvider =
            entries.find { it.id.equals(id, ignoreCase = true) } ?: CLOUDFLARE
    }
}

enum class ShieldCategory {
    ADS,
    TRACKERS,
    MALWARE
}

enum class BlocklistFormat {
    DOMAINS,
    HOSTS,
    ADBLOCK
}

data class BlocklistSource(
    val id: String,
    val name: String,
    val url: String,
    val fileName: String,
    val category: ShieldCategory,
    val format: BlocklistFormat,
    val isLocal: Boolean = false,
    val minBytes: Long = 0L,
    val minEntries: Int = 0,
    val checksumUrl: String? = null
) {
    companion object {
        val HAGEZI_TIF_MEDIUM = BlocklistSource(
            id = "hagezi_tif_medium",
            name = "Hagezi TIF Medium",
            url = "https://raw.githubusercontent.com/hagezi/dns-blocklists/main/wildcard/tif.medium-onlydomains.txt",
            fileName = "malware_tif.txt",
            category = ShieldCategory.MALWARE,
            format = BlocklistFormat.DOMAINS,
            minBytes = 100_000L,
            minEntries = 5_000
        )

        val ADGUARD_DNS = BlocklistSource(
            id = "adguard_dns",
            name = "AdGuard DNS Filter",
            url = "https://adguardteam.github.io/AdGuardSDNSFilter/Filters/filter.txt",
            fileName = "trackers_adguard.txt",
            category = ShieldCategory.TRACKERS,
            format = BlocklistFormat.ADBLOCK,
            minBytes = 100_000L,
            minEntries = 5_000
        )

        val HAGEZI_ULTIMATE = BlocklistSource(
            id = "hagezi_ultimate",
            name = "Hagezi Ultimate",
            url = "https://raw.githubusercontent.com/hagezi/dns-blocklists/main/wildcard/ultimate-onlydomains.txt",
            fileName = "ads_hagezi_ultimate.txt",
            category = ShieldCategory.ADS,
            format = BlocklistFormat.DOMAINS,
            minBytes = 500_000L,
            minEntries = 20_000
        )

        val STEVENBLACK_HOSTS = BlocklistSource(
            id = "stevenblack_hosts",
            name = "StevenBlack Hosts",
            url = "https://raw.githubusercontent.com/StevenBlack/hosts/master/hosts",
            fileName = "ads_stevenblack.txt",
            category = ShieldCategory.ADS,
            format = BlocklistFormat.HOSTS,
            minBytes = 200_000L,
            minEntries = 10_000
        )

        val IN_APP_TRACKERS = BlocklistSource(
            id = "in_app_trackers",
            name = "In-app trackers",
            url = "",
            fileName = "trackers_in_app.txt",
            category = ShieldCategory.TRACKERS,
            format = BlocklistFormat.DOMAINS,
            isLocal = true
        )

        val REMOTE_SOURCES = listOf(
            HAGEZI_TIF_MEDIUM,
            ADGUARD_DNS,
            HAGEZI_ULTIMATE,
            STEVENBLACK_HOSTS
        )

        val ALL_SOURCES = REMOTE_SOURCES + IN_APP_TRACKERS
    }
}

data class InAppTrackerEntry(
    val id: String,
    val name: String,
    val coveredDomainsCount: Int
)

data class AppTrackerInventoryItem(
    val packageName: String,
    val appName: String,
    val trackers: List<InAppTrackerEntry>,
    val coveredDomainsCount: Int
)

data class InAppTrackerSummary(
    val domainsCount: Int = 0,
    val trackersCount: Int = 0,
    val appsCount: Int = 0,
    val lastScannedMs: Long = 0L,
    val isScanning: Boolean = false
)

data class BlockDecision(
    val blocked: Boolean,
    val category: ShieldCategory? = null,
    val matchedRule: String? = null
)

data class BlockedQueryEntry(
    val domain: String,
    val category: ShieldCategory,
    val timestampMs: Long
)

data class ShieldStats(
    val totalBlocked: Long = 0L,
    val todayBlocked: Long = 0L,
    val adsBlocked: Long = 0L,
    val trackersBlocked: Long = 0L,
    val malwareBlocked: Long = 0L,
    val todayEpochDay: Long = 0L
)

data class BlocklistMeta(
    val totalDomains: Int = 0,
    val adsCount: Int = 0,
    val trackersCount: Int = 0,
    val malwareCount: Int = 0,
    val lastUpdatedMs: Long = 0L,
    val usingFallbackAsset: Boolean = true,
    val lastError: String? = null,
    val inAppTrackersDomainsCount: Int = 0,
    val inAppTrackersCount: Int = 0,
    val inAppTrackersAppsCount: Int = 0
)

data class DnsProxyEndpoint(
    val address: String,
    val isLoopback: Boolean
) {
    companion object {
        const val LOOPBACK_IP = "127.0.0.1"
        const val TUN_DNS_IP = "10.111.222.1"
        const val TUN_CLIENT_IP = "10.111.222.2"
        const val TUN_DNS_IPV6 = "fd00:111:222::1"
        const val TUN_CLIENT_IPV6 = "fd00:111:222::2"
    }
}

data class ShieldRuntimeState(
    val isRunning: Boolean = false,
    val isStandalone: Boolean = false,
    val endpointAddress: String? = null,
    val usingLoopback: Boolean = false,
    val errorMessage: String? = null,
    val tunState: String = "Inactive",
    val queriesSeen: Long = 0L,
    val queriesBlocked: Long = 0L,
    val queriesForwarded: Long = 0L,
    val lastQueryDomain: String? = null,
    val lastDecision: String? = null,
    val lastQueryTimeMs: Long = 0L,
    val privateDnsMode: String? = null,
    val privateDnsSpecifier: String? = null,
    val bridgeDiagnostics: String? = null,
    val activeFilterType: String? = null,
    val inTunnelDnsServer: String? = null
)

data class DirectTestResult(
    val isBlocked: Boolean,
    val rcode: Int?,
    val summary: String,
    val error: String? = null,
    val reason: String? = null,
    val category: ShieldCategory? = null,
    val matchedRule: String? = null,
    val evaluationPath: String = "in-process"
)

data class SystemTestResult(
    val isBlocked: Boolean,
    val summary: String,
    val isSplitTunnelBypassed: Boolean = true
)

data class DnsLeakResolverEntry(
    val ip: String,
    val asn: String? = null,
    val organization: String? = null,
    val country: String? = null
)

data class DnsLeakTestResult(
    val isRunning: Boolean = false,
    val resolverIp: String? = null,
    val resolverHostname: String? = null,
    val resolverOrganization: String? = null,
    val resolverAsn: String? = null,
    val resolvers: List<DnsLeakResolverEntry> = emptyList(),
    val exitIp: String? = null,
    val exitAsn: String? = null,
    val configuredDns: String? = null,
    val isLeaking: Boolean = false,
    val isVpnConnected: Boolean = true,
    val ipv6Exposed: Boolean = false,
    val ipv6StatusSummary: String? = null,
    val webrtcWarning: String? = null,
    val statusSummary: String = "",
    val error: String? = null
)
