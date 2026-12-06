package com.sanctum.tower.vpn.model

import android.os.SystemClock
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import java.net.Inet4Address
import java.net.InetAddress
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.ThreadFactory
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

enum class SplitTunnelTargetKind {
    IPV4,
    IPV6,
    CIDR_V4,
    CIDR_V6,
    DOMAIN
}

data class ParsedSplitTunnelTarget(
    val normalized: String,
    val kind: SplitTunnelTargetKind,
    val addressLiteral: String,
    val prefixLength: Int
)

sealed interface SplitTunnelParseBatchResult {
    data class Success(val entries: List<ParsedSplitTunnelTarget>) : SplitTunnelParseBatchResult
    data class Invalid(val badToken: String) : SplitTunnelParseBatchResult
}

object SplitTunnelRuleValidator {

    private val HOST_LABEL_REGEX = Regex("^[a-z0-9-]+$")
    private val HEX_GROUP_REGEX = Regex("^[0-9a-fA-F]{1,4}$")

    private const val DOMAIN_CACHE_TTL_MS = 5 * 60_000L
    private const val STALE_FALLBACK_MAX_AGE_MS = 24 * 60 * 60_000L
    private const val DEFAULT_RESOLVE_TIMEOUT_MS = 3_500L

    private data class CachedDomainResolution(
        val addresses: List<InetAddress>,
        val resolvedAtElapsedMs: Long
    )

    private val domainCache = ConcurrentHashMap<String, CachedDomainResolution>()
    private val resolverThreadCounter = AtomicInteger(1)
    private val resolverExecutor = Executors.newFixedThreadPool(
        4,
        ThreadFactory { r ->
            Thread(r, "split-tunnel-dns-${resolverThreadCounter.getAndIncrement()}").apply {
                isDaemon = true
            }
        }
    )

    fun parseSingle(raw: String): ParsedSplitTunnelTarget? {
        val token = raw.trim()
        if (token.isEmpty()) return null

        val slashCount = token.count { it == '/' }
        if (slashCount > 1) return null

        if (slashCount == 1) {
            val ipPart = token.substringBefore('/')
            val prefixPart = token.substringAfter('/')
            if (prefixPart.isEmpty() || !prefixPart.all { it.isDigit() }) return null
            val prefix = prefixPart.toIntOrNull() ?: return null
            if (isValidIpv4(ipPart) && prefix in 0..32) {
                return ParsedSplitTunnelTarget(
                    normalized = "$ipPart/$prefix",
                    kind = SplitTunnelTargetKind.CIDR_V4,
                    addressLiteral = ipPart,
                    prefixLength = prefix
                )
            }
            if (isValidIpv6(ipPart) && prefix in 0..128) {
                val normIp = ipPart.lowercase(Locale.ROOT)
                return ParsedSplitTunnelTarget(
                    normalized = "$normIp/$prefix",
                    kind = SplitTunnelTargetKind.CIDR_V6,
                    addressLiteral = normIp,
                    prefixLength = prefix
                )
            }
            return null
        }

        if (isValidIpv4(token)) {
            return ParsedSplitTunnelTarget(
                normalized = token,
                kind = SplitTunnelTargetKind.IPV4,
                addressLiteral = token,
                prefixLength = 32
            )
        }
        if (isValidIpv6(token)) {
            val normIp = token.lowercase(Locale.ROOT)
            return ParsedSplitTunnelTarget(
                normalized = normIp,
                kind = SplitTunnelTargetKind.IPV6,
                addressLiteral = normIp,
                prefixLength = 128
            )
        }
        val domain = normalizeValidDomainOrNull(token) ?: return null
        return ParsedSplitTunnelTarget(
            normalized = domain,
            kind = SplitTunnelTargetKind.DOMAIN,
            addressLiteral = domain,
            prefixLength = 0
        )
    }

    fun parseBatch(raw: String): SplitTunnelParseBatchResult {
        val tokens = raw.split('\n', '\r', ',', ';')
            .map { it.trim() }
            .filter { it.isNotEmpty() }
        val parsed = ArrayList<ParsedSplitTunnelTarget>(tokens.size)
        val seen = HashSet<String>()
        for (token in tokens) {
            val item = parseSingle(token) ?: return SplitTunnelParseBatchResult.Invalid(token)
            if (seen.add(item.normalized)) {
                parsed.add(item)
            }
        }
        return SplitTunnelParseBatchResult.Success(parsed)
    }

    /**
     * Resolves any DOMAIN entries asynchronously with a bounded timeout before entering
     * teardownLock. Reuses cached last-good addresses on transient failure, or fails closed
     * by throwing IllegalStateException so rules are never silently dropped.
     */
    suspend fun preResolveEntries(
        entries: List<String>,
        includeIpv6: Boolean,
        timeoutMs: Long = DEFAULT_RESOLVE_TIMEOUT_MS
    ) = withContext(Dispatchers.IO) {
        val domains = entries.asSequence()
            .mapNotNull { parseSingle(it) }
            .filter { it.kind == SplitTunnelTargetKind.DOMAIN }
            .map { it.normalized }
            .distinct()
            .toList()
        if (domains.isEmpty()) return@withContext

        coroutineScope {
            domains.map { domain ->
                async {
                    resolveSingleDomainWithCacheAndFailClosed(domain, includeIpv6, timeoutMs)
                }
            }.awaitAll()
        }
    }

    private fun resolveSingleDomainWithCacheAndFailClosed(
        domain: String,
        includeIpv6: Boolean,
        timeoutMs: Long
    ) {
        val nowElapsed = SystemClock.elapsedRealtime()
        val existing = domainCache[domain]
        if (existing != null && (nowElapsed - existing.resolvedAtElapsedMs) < DOMAIN_CACHE_TTL_MS) {
            if (existing.addresses.any { it is Inet4Address || includeIpv6 }) {
                return
            }
        }

        val resolved = runCatching {
            val future = resolverExecutor.submit<List<InetAddress>> {
                InetAddress.getAllByName(domain).toList()
            }
            try {
                future.get(timeoutMs, TimeUnit.MILLISECONDS)
            } catch (t: Throwable) {
                future.cancel(true)
                throw t
            }
        }.getOrNull()

        if (!resolved.isNullOrEmpty()) {
            domainCache[domain] = CachedDomainResolution(
                addresses = resolved,
                resolvedAtElapsedMs = SystemClock.elapsedRealtime()
            )
            if (resolved.any { it is Inet4Address || includeIpv6 }) {
                return
            }
        }

        // Reuse cached last-good resolution on transient failure/timeout
        if (existing != null &&
            (nowElapsed - existing.resolvedAtElapsedMs) < STALE_FALLBACK_MAX_AGE_MS &&
            existing.addresses.any { it is Inet4Address || includeIpv6 }
        ) {
            return
        }

        throw IllegalStateException("Failed to resolve split-tunnel domain: $domain")
    }

    fun resolveToPrefixes(
        entries: List<String>,
        includeIpv6: Boolean
    ): List<Pair<InetAddress, Int>> {
        if (entries.isEmpty()) return emptyList()
        val result = ArrayList<Pair<InetAddress, Int>>()
        val seen = HashSet<String>()

        fun addUnique(addr: InetAddress, prefix: Int) {
            if (addr !is Inet4Address && !includeIpv6) return
            val key = "${addr.hostAddress}/$prefix"
            if (seen.add(key)) {
                result.add(addr to prefix)
            }
        }

        for (raw in entries) {
            val parsed = parseSingle(raw) ?: continue
            when (parsed.kind) {
                SplitTunnelTargetKind.IPV4,
                SplitTunnelTargetKind.CIDR_V4 -> {
                    val addr = runCatching { InetAddress.getByName(parsed.addressLiteral) }.getOrNull()
                        ?: throw IllegalStateException("Invalid split-tunnel IPv4 target: ${parsed.normalized}")
                    addUnique(addr, parsed.prefixLength)
                }

                SplitTunnelTargetKind.IPV6,
                SplitTunnelTargetKind.CIDR_V6 -> {
                    if (includeIpv6) {
                        val addr = runCatching { InetAddress.getByName(parsed.addressLiteral) }.getOrNull()
                            ?: throw IllegalStateException("Invalid split-tunnel IPv6 target: ${parsed.normalized}")
                        addUnique(addr, parsed.prefixLength)
                    }
                }

                SplitTunnelTargetKind.DOMAIN -> {
                    val cached = domainCache[parsed.normalized]
                        ?: throw IllegalStateException("Split-tunnel domain not resolved: ${parsed.normalized}")
                    var added = 0
                    for (addr in cached.addresses) {
                        if (addr !is Inet4Address && !includeIpv6) continue
                        val prefix = if (addr is Inet4Address) 32 else 128
                        addUnique(addr, prefix)
                        added++
                    }
                    if (added == 0) {
                        throw IllegalStateException("No usable address for split-tunnel domain: ${parsed.normalized}")
                    }
                }
            }
        }
        return result
    }

    private fun isValidIpv4(ip: String): Boolean {
        val parts = ip.split('.')
        if (parts.size != 4) return false
        for (part in parts) {
            if (part.isEmpty() || part.length > 3) return false
            if (!part.all { it.isDigit() }) return false
            if (part.length > 1 && part[0] == '0') return false
            val value = part.toIntOrNull() ?: return false
            if (value !in 0..255) return false
        }
        return true
    }

    private fun isValidIpv6(ip: String): Boolean {
        if (!ip.contains(':') || ip.contains('%')) return false
        val doubleColonIdx = ip.indexOf("::")
        if (doubleColonIdx != -1) {
            // Only one "::" is allowed in IPv6
            if (ip.indexOf("::", doubleColonIdx + 2) != -1) return false
            val leftStr = ip.substring(0, doubleColonIdx)
            val rightStr = ip.substring(doubleColonIdx + 2)
            val leftGroups = if (leftStr.isEmpty()) emptyList() else leftStr.split(':')
            val rightGroups = if (rightStr.isEmpty()) emptyList() else rightStr.split(':')
            if (leftGroups.any { !HEX_GROUP_REGEX.matches(it) }) return false
            val rightCount = countRightIpv6Groups(rightGroups) ?: return false
            return leftGroups.size + rightCount <= 7
        } else {
            val groups = ip.split(':')
            val totalCount = countRightIpv6Groups(groups) ?: return false
            return totalCount == 8
        }
    }

    private fun countRightIpv6Groups(groups: List<String>): Int? {
        if (groups.isEmpty()) return 0
        var count = 0
        for (i in groups.indices) {
            val g = groups[i]
            if (i == groups.lastIndex && g.contains('.')) {
                if (!isValidIpv4(g)) return null
                count += 2
            } else {
                if (!HEX_GROUP_REGEX.matches(g)) return null
                count += 1
            }
        }
        return count
    }

    private fun normalizeValidDomainOrNull(raw: String): String? {
        if (raw.any { it.isWhitespace() || it == ':' || it == '/' || it == '@' || it == '*' || it == '?' || it == '#' }) {
            return null
        }
        val clean = raw.removeSuffix(".").lowercase(Locale.ROOT)
        if (clean.length !in 1..253 || !clean.contains('.')) return null
        val labels = clean.split('.')
        if (labels.size < 2) return null
        for (label in labels) {
            if (label.length !in 1..63) return null
            if (label.startsWith('-') || label.endsWith('-')) return null
            if (!HOST_LABEL_REGEX.matches(label)) return null
        }
        val tld = labels.last()
        if (tld.length < 2 || !tld.any { it in 'a'..'z' }) return null
        return clean
    }
}
