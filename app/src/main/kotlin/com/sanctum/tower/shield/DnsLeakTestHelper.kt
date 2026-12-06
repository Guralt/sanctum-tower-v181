package com.sanctum.tower.shield

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import com.sanctum.tower.BuildConfig
import com.sanctum.tower.vpn.storage.VpnVault
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import okhttp3.Dns
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet6Address
import java.net.InetAddress
import java.security.SecureRandom
import java.util.Locale
import java.util.concurrent.TimeUnit

object DnsLeakTestHelper {

    private val KNOWN_FILTER_RESOLVER_IPS = setOf(
        "1.1.1.1", "1.0.0.1", "1.1.1.2", "1.0.0.2",
        "9.9.9.9", "149.112.112.112",
        "94.140.14.14", "94.140.15.15"
    )

    private const val WEBRTC_WARNING_TEXT =
        "Browser notice: WebRTC STUN/ICE in browsers or WebViews can still expose local or public IPs independently of DNS. Check WebRTC separately when browsing."

    /**
     * Executes a multi-query DNS leak + IPv6 exposure test across the active VPN tunnel.
     * Queries bash.ws with 4 random subdomains (fallback edns.ip-api.com + whoami.akamai.net),
     * inspects resolver ASN/ISP vs tunnel exit ASN, checks IPv6 exposure, and avoids false
     * "Protected" reports when external resolver verification fails.
     */
    suspend fun runLeakTest(context: Context): DnsLeakTestResult = withContext(Dispatchers.IO) {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            ?: return@withContext DnsLeakTestResult(
                error = "ConnectivityManager unavailable",
                statusSummary = "Unable to access system network service"
            )

        // 1. Locate the active VPN network
        val vpnNetwork = cm.allNetworks.firstOrNull { net ->
            val caps = cm.getNetworkCapabilities(net)
            caps != null && caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)
        }

        if (vpnNetwork == null) {
            return@withContext DnsLeakTestResult(
                isVpnConnected = false,
                statusSummary = "VPN is disconnected. Connect Mirage Protocol to test for DNS leaks.",
                isLeaking = false
            )
        }

        val vpnLinkProps = cm.getLinkProperties(vpnNetwork)
        val configuredDnsList = vpnLinkProps?.dnsServers?.mapNotNull { it.hostAddress } ?: emptyList()
        val configuredDnsStr = configuredDnsList.joinToString(", ").ifEmpty { "10.2.0.1" }
        val vpnSettings = VpnVault.get(context.applicationContext).getSettings()
        val shieldMode = ShieldVault.get(context.applicationContext).getMode()

        val vpnClient = OkHttpClient.Builder()
            .socketFactory(vpnNetwork.socketFactory)
            .dns(object : Dns {
                override fun lookup(hostname: String): List<InetAddress> =
                    vpnNetwork.getAllByName(hostname).toList()
            })
            .connectTimeout(4, TimeUnit.SECONDS)
            .readTimeout(4, TimeUnit.SECONDS)
            .callTimeout(5, TimeUnit.SECONDS)
            .build()

        var exitIp: String? = null
        var exitAsn: String? = null
        var testError: String? = null
        val resolvers = mutableListOf<DnsLeakResolverEntry>()

        // 2. Determine VPN exit IP & ASN via https://ipleak.net/json/ (fallback 1.1.1.1/cdn-cgi/trace)
        runCatching {
            val req = Request.Builder()
                .url("https://ipleak.net/json/")
                .header("User-Agent", "SanctumTower/${BuildConfig.VERSION_NAME}")
                .build()
            vpnClient.newCall(req).execute().use { resp ->
                if (resp.isSuccessful) {
                    val body = resp.body?.string()
                    if (!body.isNullOrBlank()) {
                        val json = JSONObject(body)
                        exitIp = json.optString("ip").takeIf { it.isNotBlank() }
                        val asNum = json.optString("as_number").takeIf { it.isNotBlank() }
                        val isp = json.optString("isp_name").takeIf { it.isNotBlank() }
                        exitAsn = listOfNotNull(asNum?.let { if (it.startsWith("AS", true)) it else "AS$it" }, isp)
                            .joinToString(" ")
                            .takeIf { it.isNotBlank() }
                    }
                }
            }
        }

        if (exitIp == null) {
            runCatching {
                val req = Request.Builder()
                    .url("https://1.1.1.1/cdn-cgi/trace")
                    .header("User-Agent", "SanctumTower/${BuildConfig.VERSION_NAME}")
                    .build()
                vpnClient.newCall(req).execute().use { resp ->
                    if (resp.isSuccessful) {
                        val body = resp.body?.string() ?: ""
                        for (line in body.lineSequence()) {
                            if (line.startsWith("ip=")) {
                                exitIp = line.substring(3).trim().takeIf { it.isNotBlank() }
                            }
                        }
                    }
                }
            }
        }

        // 3. Multi-query DNS leak probe via bash.ws
        val randomBytes = ByteArray(6)
        SecureRandom().nextBytes(randomBytes)
        val testId = randomBytes.joinToString("") { "%02x".format(it) }

        val targetDnsAddr = vpnLinkProps?.dnsServers?.firstOrNull()
        for (i in 0 until 4) {
            val probeHost = "$i.$testId.bash.ws"
            runCatching { vpnNetwork.getAllByName(probeHost) }
            if (targetDnsAddr != null) {
                runCatching {
                    val query = DnsPacketCodec.buildDnsQuery(probeHost, txId = 0x4100 + i)
                    DatagramSocket().use { sock ->
                        vpnNetwork.bindSocket(sock)
                        sock.soTimeout = 1500
                        sock.send(DatagramPacket(query, query.size, targetDnsAddr, 53))
                        val buf = ByteArray(512)
                        sock.receive(DatagramPacket(buf, buf.size))
                    }
                }
            }
        }
        delay(350L)

        runCatching {
            val req = Request.Builder()
                .url("https://bash.ws/dnsleak/test/$testId?json")
                .header("User-Agent", "SanctumTower/${BuildConfig.VERSION_NAME}")
                .build()
            vpnClient.newCall(req).execute().use { resp ->
                if (resp.isSuccessful) {
                    val body = resp.body?.string()?.trim()
                    if (!body.isNullOrBlank() && body.startsWith("[")) {
                        val arr = JSONArray(body)
                        val seenIps = HashSet<String>()
                        for (idx in 0 until arr.length()) {
                            val obj = arr.optJSONObject(idx) ?: continue
                            if (!obj.optString("type").equals("dns", ignoreCase = true)) continue
                            val ip = obj.optString("ip").trim()
                            if (ip.isBlank() || !seenIps.add(ip)) continue
                            val asn = obj.optString("asn").takeIf { it.isNotBlank() }
                            val org = obj.optString("org").takeIf { it.isNotBlank() }
                                ?: obj.optString("isp").takeIf { it.isNotBlank() }
                            val country = obj.optString("country_name").takeIf { it.isNotBlank() }
                            resolvers.add(
                                DnsLeakResolverEntry(
                                    ip = ip,
                                    asn = asn,
                                    organization = org,
                                    country = country
                                )
                            )
                        }
                    }
                }
            }
        }.onFailure { e ->
            testError = e.message
        }

        // 4. Fallback A: edns.ip-api.com + ipleak.net enrichment if bash.ws returned nothing
        if (resolvers.isEmpty()) {
            runCatching {
                val req = Request.Builder()
                    .url("https://edns.ip-api.com/json")
                    .header("User-Agent", "SanctumTower/${BuildConfig.VERSION_NAME}")
                    .build()
                vpnClient.newCall(req).execute().use { resp ->
                    if (resp.isSuccessful) {
                        val body = resp.body?.string()
                        if (!body.isNullOrBlank()) {
                            val json = JSONObject(body)
                            val dnsObj = json.optJSONObject("dns")
                            val ip = dnsObj?.optString("ip")?.takeIf { it.isNotBlank() }
                            val geo = dnsObj?.optString("geo")?.takeIf { it.isNotBlank() }
                            if (ip != null) {
                                val enriched = enrichIpInfo(vpnClient, ip)
                                resolvers.add(
                                    DnsLeakResolverEntry(
                                        ip = ip,
                                        asn = enriched?.first,
                                        organization = enriched?.second ?: geo,
                                        country = enriched?.third
                                    )
                                )
                            }
                        }
                    }
                }
            }.onFailure { e ->
                if (testError == null) testError = e.message
            }
        }

        // 5. Fallback B: whoami.akamai.net via direct UDP bound to vpnNetwork
        if (resolvers.isEmpty()) {
            runCatching {
                val query = DnsPacketCodec.buildDnsQuery("whoami.akamai.net")
                val targetDns = vpnLinkProps?.dnsServers?.firstOrNull() ?: InetAddress.getByName("10.2.0.1")
                DatagramSocket().use { sock ->
                    vpnNetwork.bindSocket(sock)
                    sock.soTimeout = 3000
                    sock.send(DatagramPacket(query, query.size, targetDns, 53))
                    val buf = ByteArray(1024)
                    val respPacket = DatagramPacket(buf, buf.size)
                    sock.receive(respPacket)
                    val aRecord = parseFirstARecord(buf, respPacket.length)
                    if (aRecord != null) {
                        val enriched = enrichIpInfo(vpnClient, aRecord)
                        resolvers.add(
                            DnsLeakResolverEntry(
                                ip = aRecord,
                                asn = enriched?.first,
                                organization = enriched?.second ?: "In-Tunnel Recursive Resolver",
                                country = enriched?.third
                            )
                        )
                    }
                }
            }.onFailure { e ->
                if (testError == null) testError = e.message
            }
        }

        // 6. Inspect physical network (ISP DNS + IPv6 bypass risk)
        val physicalNet = cm.allNetworks.firstOrNull { net ->
            val caps = cm.getNetworkCapabilities(net)
            caps != null && !caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN) &&
                (caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) || caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR))
        }
        val physicalLp = physicalNet?.let { cm.getLinkProperties(it) }
        val physicalDnsList = physicalLp?.dnsServers?.mapNotNull { it.hostAddress } ?: emptyList()

        val physicalHasGlobalIpv6 = physicalLp?.let { lp ->
            val hasGlobalAddr = lp.linkAddresses.any { la ->
                val addr = la.address
                addr is Inet6Address && !addr.isLinkLocalAddress && !addr.isSiteLocalAddress &&
                    !addr.isLoopbackAddress && ((addr.address[0].toInt() and 0xFE) != 0xFC)
            }
            val hasV6Dns = lp.dnsServers.any { d ->
                d is Inet6Address && !d.isLinkLocalAddress && ((d.address[0].toInt() and 0xFE) != 0xFC)
            }
            hasGlobalAddr || hasV6Dns
        } ?: false

        var v6TunnelVisible = false
        runCatching {
            val v6Req = Request.Builder()
                .url("https://v6.ident.me/")
                .header("User-Agent", "SanctumTower/${BuildConfig.VERSION_NAME}")
                .build()
            val v6Client = vpnClient.newBuilder()
                .connectTimeout(2500, TimeUnit.MILLISECONDS)
                .readTimeout(2500, TimeUnit.MILLISECONDS)
                .callTimeout(3000, TimeUnit.MILLISECONDS)
                .build()
            v6Client.newCall(v6Req).execute().use { resp ->
                if (resp.isSuccessful && !resp.body?.string().isNullOrBlank()) {
                    v6TunnelVisible = true
                }
            }
        }

        val vpnHasIpv6DefaultRoute = vpnLinkProps?.routes?.any { r ->
            r.isDefaultRoute && r.destination.address is Inet6Address
        } ?: false

        val ipv6Exposed = !vpnSettings.ipv6Support && physicalHasGlobalIpv6
        val ipv6Summary = when {
            ipv6Exposed ->
                "IPv6 bypass risk: physical network has global IPv6 while VPN IPv6 support is OFF."
            v6TunnelVisible || (vpnSettings.ipv6Support && vpnHasIpv6DefaultRoute) ->
                "IPv6 protected: IPv6 traffic is routed inside the VPN tunnel."
            physicalHasGlobalIpv6 ->
                "IPv6 detected on physical network without tunnel IPv6 route."
            else ->
                "No global IPv6 connectivity detected on physical network."
        }

        val primaryResolver = resolvers.firstOrNull()
        if (primaryResolver == null) {
            return@withContext DnsLeakTestResult(
                isRunning = false,
                resolverIp = null,
                resolverOrganization = null,
                resolverAsn = null,
                resolvers = emptyList(),
                exitIp = exitIp,
                exitAsn = exitAsn,
                configuredDns = configuredDnsStr,
                isLeaking = ipv6Exposed,
                isVpnConnected = true,
                ipv6Exposed = ipv6Exposed,
                ipv6StatusSummary = ipv6Summary,
                webrtcWarning = WEBRTC_WARNING_TEXT,
                statusSummary = if (ipv6Exposed) {
                    "IPv6 leak risk detected, and external DNS probe could not verify the answering resolver (configured: $configuredDnsStr)."
                } else {
                    "Test incomplete: external DNS probes could not verify an answering resolver (configured DNS: $configuredDnsStr)."
                },
                error = testError ?: "External DNS leak probe unreachable"
            )
        }

        // 7. Evaluate leak verdict
        val ispMatchedIps = resolvers.filter { physicalDnsList.contains(it.ip) }.map { it.ip }
        val exitAsnCode = normalizeAsnNumber(exitAsn)
        val usingThirdPartyShieldOrCustomDns = shieldMode.isEnabled ||
            vpnSettings.customDnsEnabled ||
            configuredDnsList.any { it in KNOWN_FILTER_RESOLVER_IPS }
        val distinctAsnMismatch = exitAsnCode != null && resolvers.any { r ->
            val rAsn = normalizeAsnNumber(r.asn)
            rAsn != null && rAsn != exitAsnCode
        }

        val isLeaking = ispMatchedIps.isNotEmpty() ||
            ipv6Exposed ||
            (distinctAsnMismatch && !usingThirdPartyShieldOrCustomDns)

        val primaryLabel = primaryResolver.ip +
            (primaryResolver.organization?.let { " ($it)" } ?: "") +
            (primaryResolver.asn?.let { " [$it]" } ?: "")

        val summary = when {
            ispMatchedIps.isNotEmpty() ->
                "LEAK DETECTED: DNS queries were answered by local ISP DNS (${ispMatchedIps.joinToString(", ")}) outside the tunnel!"
            ipv6Exposed ->
                "IPv6 LEAK RISK: Global IPv6 is active on the physical network while VPN IPv6 routing is OFF. Enable IPv6 support in Advanced Settings."
            distinctAsnMismatch && !usingThirdPartyShieldOrCustomDns ->
                "POTENTIAL DNS LEAK: Resolver ASN differs from tunnel exit ASN (${exitAsn ?: "unknown"}). Answering resolver: $primaryLabel."
            distinctAsnMismatch && usingThirdPartyShieldOrCustomDns ->
                "Protected (Configured In-Tunnel/Shield DNS): ${resolvers.size} resolver(s) detected via $primaryLabel (differs from exit ASN ${exitAsn ?: "unknown"} as configured)."
            else ->
                "Protected: All DNS queries answered inside the tunnel by $primaryLabel (${resolvers.size} resolver(s) checked)."
        }

        DnsLeakTestResult(
            isRunning = false,
            resolverIp = primaryResolver.ip,
            resolverOrganization = primaryResolver.organization,
            resolverAsn = primaryResolver.asn,
            resolvers = resolvers.toList(),
            exitIp = exitIp,
            exitAsn = exitAsn,
            configuredDns = configuredDnsStr,
            isLeaking = isLeaking,
            isVpnConnected = true,
            ipv6Exposed = ipv6Exposed,
            ipv6StatusSummary = ipv6Summary,
            webrtcWarning = WEBRTC_WARNING_TEXT,
            statusSummary = summary,
            error = null
        )
    }

    private fun enrichIpInfo(client: OkHttpClient, ip: String): Triple<String?, String?, String?>? {
        return runCatching {
            val req = Request.Builder()
                .url("https://ipleak.net/json/$ip")
                .header("User-Agent", "SanctumTower/${BuildConfig.VERSION_NAME}")
                .build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@runCatching null
                val body = resp.body?.string() ?: return@runCatching null
                val json = JSONObject(body)
                val asNum = json.optString("as_number").takeIf { it.isNotBlank() }
                    ?.let { if (it.startsWith("AS", true)) it else "AS$it" }
                val isp = json.optString("isp_name").takeIf { it.isNotBlank() }
                val country = json.optString("country_name").takeIf { it.isNotBlank() }
                Triple(asNum, isp, country)
            }
        }.getOrNull()
    }

    private fun normalizeAsnNumber(raw: String?): String? {
        if (raw.isNullOrBlank()) return null
        val match = Regex("(?:AS)?(\\d+)", RegexOption.IGNORE_CASE).find(raw.trim())
        return match?.groupValues?.getOrNull(1)?.lowercase(Locale.ROOT)
    }

    private fun parseFirstARecord(payload: ByteArray, length: Int): String? {
        if (length < 12) return null
        val qdCount = ((payload[4].toInt() and 0xFF) shl 8) or (payload[5].toInt() and 0xFF)
        val anCount = ((payload[6].toInt() and 0xFF) shl 8) or (payload[7].toInt() and 0xFF)
        if (anCount <= 0) return null

        var offset = 12
        for (i in 0 until qdCount) {
            while (offset < length) {
                val len = payload[offset].toInt() and 0xFF
                if (len == 0) { offset++; break }
                if ((len and 0xC0) == 0xC0) { offset += 2; break }
                offset += len + 1
            }
            offset += 4
        }

        for (i in 0 until anCount) {
            if (offset >= length) break
            val first = payload[offset].toInt() and 0xFF
            if ((first and 0xC0) == 0xC0) {
                offset += 2
            } else {
                while (offset < length && payload[offset] != 0.toByte()) offset++
                offset++
            }
            if (offset + 10 > length) break
            val type = ((payload[offset].toInt() and 0xFF) shl 8) or (payload[offset + 1].toInt() and 0xFF)
            val dataLen = ((payload[offset + 8].toInt() and 0xFF) shl 8) or (payload[offset + 9].toInt() and 0xFF)
            offset += 10
            if (type == 1 && dataLen == 4 && offset + 4 <= length) {
                return "${payload[offset].toInt() and 0xFF}.${payload[offset + 1].toInt() and 0xFF}.${payload[offset + 2].toInt() and 0xFF}.${payload[offset + 3].toInt() and 0xFF}"
            }
            offset += dataLen
        }
        return null
    }
}
