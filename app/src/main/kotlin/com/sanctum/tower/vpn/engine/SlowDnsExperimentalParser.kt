package com.sanctum.tower.vpn.engine

import com.sanctum.tower.vpn.model.SlowDnsExperimentalConfig
import com.sanctum.tower.vpn.model.TunnelCoreConfig
import java.util.Locale

data class PubKeyValidationResult(
    val hexCount: Int,
    val totalLength: Int,
    val hasInvalidChars: Boolean,
    val isValid: Boolean
)

object SlowDnsExperimentalParser {

    private val PUBKEY_HEX_REGEX = Regex("^[0-9a-fA-F]{64}$")
    private val HEX_CHAR_REGEX = Regex("[0-9a-fA-F]")
    private val BUG_COM_REGEX = Regex("\\bBUG\\.COM\\b", RegexOption.IGNORE_CASE)
    private val DECORATION_PREFIX_REGEX = Regex("^[\\s•\\-*>|└├│┌┐┘─═]+")
    private val DIVIDER_LINE_REGEX = Regex("^[\\s=\\-_~*─═+|.:/\\\\]{3,}$")

    fun validatePubKey(raw: String): PubKeyValidationResult {
        val trimmed = raw.trim()
        val hexCount = trimmed.count { HEX_CHAR_REGEX.matches(it.toString()) }
        val hasInvalid = trimmed.any { !it.isDigit() && it.lowercaseChar() !in 'a'..'f' }
        val isValid = PUBKEY_HEX_REGEX.matches(trimmed)
        return PubKeyValidationResult(
            hexCount = hexCount,
            totalLength = trimmed.length,
            hasInvalidChars = hasInvalid,
            isValid = isValid
        )
    }

    /**
     * Parses a comma/whitespace-separated port list. Also accepts simple "a-b" ranges (capped at 16 ports per range).
     */
    fun parsePorts(raw: String): List<Int> {
        if (raw.isBlank()) return emptyList()
        val out = LinkedHashSet<Int>()
        val tokens = raw.split(',', ';', ' ', '\t', '\n')
        for (token in tokens) {
            val clean = token.trim()
            if (clean.isEmpty()) continue
            val dashIdx = clean.indexOf('-')
            if (dashIdx > 0 && dashIdx < clean.lastIndex) {
                val start = clean.substring(0, dashIdx).trim().toIntOrNull()
                val end = clean.substring(dashIdx + 1).trim().toIntOrNull()
                if (start != null && end != null && start in 1..65535 && end in start..65535) {
                    val count = (end - start + 1).coerceAtMost(16)
                    for (offset in 0 until count) {
                        out.add(start + offset)
                    }
                }
            } else {
                val port = clean.toIntOrNull()
                if (port != null && port in 1..65535) {
                    out.add(port)
                }
            }
        }
        return out.toList()
    }

    /**
     * Replaces BUG.COM placeholders case-insensitively with [sshHost] while preserving [crlf]/[host] macros
     * for [MiragePayloadTransport.expandPayload].
     */
    fun normalizePayloadWss(rawPayload: String, sshHost: String): String {
        val trimmed = rawPayload.trim()
        if (trimmed.isEmpty()) return TunnelCoreConfig.DEFAULT_WEBSOCKET_PAYLOAD
        val targetHost = sshHost.trim()
        val withBugReplaced = if (targetHost.isNotEmpty()) {
            BUG_COM_REGEX.replace(trimmed, Regex.escapeReplacement(targetHost))
        } else {
            trimmed
        }
        return withBugReplaced
            .replace("\r\n", "[crlf]")
            .replace("\n", "[crlf]")
    }

    /**
     * Parses pasted community SSH / SlowDNS account blocks into [SlowDnsExperimentalConfig].
     * Tolerates varied spacing, colons/equals separators, bullets, and casing.
     */
    fun parseAccountText(
        rawText: String,
        existing: SlowDnsExperimentalConfig = SlowDnsExperimentalConfig()
    ): Pair<SlowDnsExperimentalConfig, Int> {
        if (rawText.isBlank()) return existing to 0

        var username = ""
        var password = ""
        var host = ""
        var hostSlowDns = ""
        var pubKey = ""
        var portsOpenSsh = ""
        var portsDns = ""
        var portSshUdp = ""
        var portsDropbear = ""
        var portsSshWs = ""
        var portsSshSslWs = ""
        var portSslTls = ""
        var portsBadVpnUdp = ""
        val payloadLines = mutableListOf<String>()
        var inPayloadBlock = false
        var matchedFields = 0

        val lines = rawText.replace("\r\n", "\n").replace('\r', '\n').lines()
        for (rawLine in lines) {
            val trimmedLine = rawLine.trim()
            if (trimmedLine.isEmpty()) {
                if (inPayloadBlock && payloadLines.isNotEmpty()) {
                    inPayloadBlock = false
                }
                continue
            }
            if (DIVIDER_LINE_REGEX.matches(trimmedLine)) {
                inPayloadBlock = false
                continue
            }

            val cleanLine = DECORATION_PREFIX_REGEX.replace(trimmedLine, "").trim()
            val kv = splitKeyValue(cleanLine)
            if (kv != null) {
                val (rawKey, rawVal) = kv
                val normKey = normalizeKey(rawKey)
                val valTrim = rawVal.trim()

                val handled = when (normKey) {
                    "username", "user", "sshusername" -> {
                        if (valTrim.isNotEmpty()) {
                            username = valTrim
                            matchedFields++
                        }
                        inPayloadBlock = false
                        true
                    }
                    "password", "pass", "pw", "sshpassword" -> {
                        if (valTrim.isNotEmpty()) {
                            password = valTrim
                            matchedFields++
                        }
                        inPayloadBlock = false
                        true
                    }
                    "host", "iphost", "server", "serverhost", "hostname", "sshhost" -> {
                        if (valTrim.isNotEmpty()) {
                            host = valTrim
                            matchedFields++
                        }
                        inPayloadBlock = false
                        true
                    }
                    "hostslowdns", "slowdnshost", "nameserver", "ns", "dnsttdomain", "domainns" -> {
                        if (valTrim.isNotEmpty()) {
                            hostSlowDns = valTrim.trimEnd('.')
                            matchedFields++
                        }
                        inPayloadBlock = false
                        true
                    }
                    "pubkey", "publickey", "dnsttpubkey", "keypub" -> {
                        if (valTrim.isNotEmpty()) {
                            pubKey = valTrim.replace(" ", "")
                            matchedFields++
                        }
                        inPayloadBlock = false
                        true
                    }
                    "portopenssh", "openssh", "opensshport", "portssh" -> {
                        if (valTrim.isNotEmpty()) {
                            portsOpenSsh = valTrim
                            matchedFields++
                        }
                        inPayloadBlock = false
                        true
                    }
                    "portdns", "dnsport", "slowdnsport", "portslowdns" -> {
                        if (valTrim.isNotEmpty()) {
                            portsDns = valTrim
                            matchedFields++
                        }
                        inPayloadBlock = false
                        true
                    }
                    "portsshudp", "sshudp", "udpcustom", "portudpcustom" -> {
                        if (valTrim.isNotEmpty()) {
                            portSshUdp = valTrim
                            matchedFields++
                        }
                        inPayloadBlock = false
                        true
                    }
                    "portdropbear", "dropbear", "dropbearport" -> {
                        if (valTrim.isNotEmpty()) {
                            portsDropbear = valTrim
                            matchedFields++
                        }
                        inPayloadBlock = false
                        true
                    }
                    "portsshws", "sshws", "portws", "wsport", "sshwebsocket" -> {
                        if (valTrim.isNotEmpty()) {
                            portsSshWs = valTrim
                            matchedFields++
                        }
                        inPayloadBlock = false
                        true
                    }
                    "portsshsslws", "sshsslws", "portsslws", "sshwstls", "portsshwsssl" -> {
                        if (valTrim.isNotEmpty()) {
                            portsSshSslWs = valTrim
                            matchedFields++
                        }
                        inPayloadBlock = false
                        true
                    }
                    "portssltls", "portssl", "porttls", "ssltls", "sslport" -> {
                        if (valTrim.isNotEmpty()) {
                            portSslTls = valTrim
                            matchedFields++
                        }
                        inPayloadBlock = false
                        true
                    }
                    "badvpnudp", "badvpn", "badvpnudpgw", "udpgw", "portbadvpn", "portudpgw" -> {
                        if (valTrim.isNotEmpty()) {
                            portsBadVpnUdp = valTrim
                            matchedFields++
                        }
                        inPayloadBlock = false
                        true
                    }
                    "payloadwss", "payloadws", "wsspayload", "payload" -> {
                        inPayloadBlock = true
                        if (valTrim.isNotEmpty()) {
                            payloadLines.add(valTrim)
                        }
                        matchedFields++
                        true
                    }
                    else -> false
                }
                if (handled) continue
            }

            if (inPayloadBlock) {
                payloadLines.add(trimmedLine)
            } else if (trimmedLine.contains("GET ", ignoreCase = true) &&
                trimmedLine.contains("HTTP/", ignoreCase = true)
            ) {
                // Fallback if Payload WSS starts inline without repeating label
                inPayloadBlock = true
                payloadLines.add(trimmedLine)
                matchedFields++
            }
        }

        val parsedPayload = payloadLines.joinToString("\n").trim()
        val updated = existing.copy(
            username = username.ifEmpty { existing.username },
            password = password.ifEmpty { existing.password },
            host = host.ifEmpty { existing.host },
            hostSlowDns = hostSlowDns.ifEmpty { existing.hostSlowDns },
            pubKey = pubKey.ifEmpty { existing.pubKey },
            portsOpenSsh = portsOpenSsh.ifEmpty { existing.portsOpenSsh },
            portsDns = portsDns.ifEmpty { existing.portsDns },
            portSshUdp = portSshUdp.ifEmpty { existing.portSshUdp },
            portsDropbear = portsDropbear.ifEmpty { existing.portsDropbear },
            portsSshWs = portsSshWs.ifEmpty { existing.portsSshWs },
            portsSshSslWs = portsSshSslWs.ifEmpty { existing.portsSshSslWs },
            portSslTls = portSslTls.ifEmpty { existing.portSslTls },
            portsBadVpnUdp = portsBadVpnUdp.ifEmpty { existing.portsBadVpnUdp },
            payloadWss = parsedPayload.ifEmpty { existing.payloadWss }
        )
        return updated to matchedFields
    }

    private fun splitKeyValue(line: String): Pair<String, String>? {
        val colonIdx = line.indexOf(':')
        val eqIdx = line.indexOf('=')
        val sepIdx = when {
            colonIdx > 0 && eqIdx > 0 -> minOf(colonIdx, eqIdx)
            colonIdx > 0 -> colonIdx
            eqIdx > 0 -> eqIdx
            else -> -1
        }
        if (sepIdx <= 0) return null
        val keyPart = line.substring(0, sepIdx).trim()
        // Ignore HTTP header lines like "Host: BUG.COM" or URLs like "https://..."
        if (keyPart.equals("http", ignoreCase = true) || keyPart.equals("https", ignoreCase = true)) {
            return null
        }
        val valPart = line.substring(sepIdx + 1).trim()
        return keyPart to valPart
    }

    private fun normalizeKey(rawKey: String): String =
        rawKey.lowercase(Locale.US).replace(Regex("[^a-z0-9]"), "")
}
