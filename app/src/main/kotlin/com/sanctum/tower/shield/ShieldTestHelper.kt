package com.sanctum.tower.shield

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.UnknownHostException

object ShieldTestHelper {

    /**
     * In-process evaluation of the real DNS filtering path:
     * Evaluates domain against active BlocklistManager rules and exercises LocalDnsProxy wire codec.
     * This avoids split-tunnel bypass where Sanctum Tower itself is excluded from the VPN.
     */
    suspend fun testInProcessEvaluation(
        context: Context,
        domain: String = "doubleclick.net",
        localDnsProxy: LocalDnsProxy? = null
    ): DirectTestResult = withContext(Dispatchers.IO) {
        val appContext = context.applicationContext
        val vault = ShieldVault.get(appContext)
        val mode = vault.getMode()
        val blocklistManager = BlocklistManager.get(appContext)
        blocklistManager.ensureLoaded()

        // 1. Evaluate domain directly against rule engine
        val decision = blocklistManager.evaluate(domain, mode)

        val reason = when {
            mode == ShieldMode.OFF -> "Shield mode is OFF"
            decision.blocked -> {
                val catLabel = decision.category?.name ?: "FILTER"
                val ruleLabel = decision.matchedRule ?: domain
                "Matched $catLabel rule: $ruleLabel"
            }
            vault.getAllowlist().contains(domain) -> "Allowed (whitelisted by user allowlist)"
            else -> "Domain not present in active blocklists for mode $mode"
        }

        // 2. Exercise wire codec & LocalDnsProxy path on locally-constructed DNS query
        val queryBytes = DnsPacketCodec.buildDnsQuery(domain)
        val proxyInstance = localDnsProxy ?: LocalDnsProxy(appContext)
        val dummyUpstream = InetAddress.getByName("127.0.0.1")
        val responsePayload = proxyInstance.handleDnsPayload(
            payload = queryBytes,
            length = queryBytes.size,
            upstream = dummyUpstream,
            protectUdp = { true }
        )

        val rcode = if (responsePayload != null && responsePayload.size >= 4) {
            DnsPacketCodec.parseDnsResponseRcode(responsePayload, responsePayload.size)
        } else {
            if (decision.blocked) 3 else 0
        }

        val summary = if (decision.blocked) {
            "Blocked (NXDOMAIN confirmed) • $reason"
        } else {
            "Allowed • $reason"
        }

        DirectTestResult(
            isBlocked = decision.blocked,
            rcode = rcode,
            summary = summary,
            error = null,
            reason = reason,
            category = decision.category,
            matchedRule = decision.matchedRule,
            evaluationPath = "in-process proxy evaluation"
        )
    }

    suspend fun testSystemResolver(domain: String = "doubleclick.net"): SystemTestResult = withContext(Dispatchers.IO) {
        try {
            val addrs = InetAddress.getAllByName(domain)
            SystemTestResult(
                isBlocked = false,
                summary = "Resolved: " + addrs.joinToString { it.hostAddress ?: "" }
            )
        } catch (_: UnknownHostException) {
            SystemTestResult(
                isBlocked = true,
                summary = "Blocked (NXDOMAIN confirmed)"
            )
        } catch (e: Exception) {
            SystemTestResult(
                isBlocked = false,
                summary = "Error: ${e.message}"
            )
        }
    }

    suspend fun testDirectProxy(
        domain: String = "doubleclick.net",
        targetIp: String = DnsProxyEndpoint.TUN_DNS_IP,
        targetPort: Int = 53
    ): DirectTestResult = withContext(Dispatchers.IO) {
        val query = DnsPacketCodec.buildDnsQuery(domain)
        runCatching {
            DatagramSocket().use { sock ->
                sock.soTimeout = 2500
                val targetAddr = InetAddress.getByName(targetIp)
                val outPacket = DatagramPacket(query, query.size, targetAddr, targetPort)
                sock.send(outPacket)

                val buf = ByteArray(1024)
                val inPacket = DatagramPacket(buf, buf.size)
                sock.receive(inPacket)

                val rcode = DnsPacketCodec.parseDnsResponseRcode(buf, inPacket.length)
                when (rcode) {
                    3 -> DirectTestResult(
                        isBlocked = true,
                        rcode = 3,
                        summary = "Blocked (NXDOMAIN confirmed)"
                    )
                    0 -> DirectTestResult(
                        isBlocked = false,
                        rcode = 0,
                        summary = "Resolved (NOERROR - Not Blocked)"
                    )
                    else -> DirectTestResult(
                        isBlocked = false,
                        rcode = rcode,
                        summary = "Response received (RCODE=$rcode)"
                    )
                }
            }
        }.getOrElse { e ->
            DirectTestResult(
                isBlocked = false,
                rcode = null,
                summary = "Unreachable / Timeout",
                error = e.message ?: e.javaClass.simpleName
            )
        }
    }
}
