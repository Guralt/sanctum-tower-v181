package com.sanctum.tower.vpn.engine

import android.util.Base64
import com.sanctum.tower.vpn.model.XrayFingerprint
import com.sanctum.tower.vpn.model.XrayProfile
import com.sanctum.tower.vpn.model.XrayProtocol
import com.sanctum.tower.vpn.model.XraySecurity
import com.sanctum.tower.vpn.model.XrayTransport
import org.json.JSONObject
import java.net.URLDecoder
import java.util.Locale

object XrayUriParser {

    fun parse(rawUri: String): Result<XrayProfile> {
        val trimmed = rawUri.trim()
        if (trimmed.isEmpty()) {
            return Result.failure(IllegalArgumentException("Enter or paste a VLESS, VMess, or Trojan URI"))
        }

        val schemeIdx = trimmed.indexOf("://")
        if (schemeIdx <= 0) {
            return Result.failure(IllegalArgumentException("Unsupported link format (expected vless://, vmess://, or trojan://)"))
        }

        val scheme = trimmed.substring(0, schemeIdx).lowercase(Locale.US)
        val body = trimmed.substring(schemeIdx + 3)

        return when (scheme) {
            "vless" -> parseStandardUri(body, XrayProtocol.VLESS)
            "trojan" -> parseStandardUri(body, XrayProtocol.TROJAN)
            "vmess" -> parseVmessUri(body)
            else -> Result.failure(
                IllegalArgumentException("Unsupported Xray scheme: $scheme:// (only vless://, vmess://, trojan:// supported)")
            )
        }
    }

    private fun parseStandardUri(body: String, protocol: XrayProtocol): Result<XrayProfile> {
        val hashIdx = body.indexOf('#')
        val withoutFragment = if (hashIdx >= 0) body.substring(0, hashIdx) else body
        val remark = if (hashIdx >= 0) decodeComponent(body.substring(hashIdx + 1)).trim() else ""

        val queryIdx = withoutFragment.indexOf('?')
        val authority = if (queryIdx >= 0) withoutFragment.substring(0, queryIdx) else withoutFragment
        val queryString = if (queryIdx >= 0) withoutFragment.substring(queryIdx + 1) else ""

        val atIdx = authority.lastIndexOf('@')
        if (atIdx <= 0 || atIdx >= authority.length - 1) {
            return Result.failure(IllegalArgumentException("Missing credentials or server host in ${protocol.label} URI"))
        }

        val credential = decodeComponent(authority.substring(0, atIdx)).trim()
        val hostPortRaw = authority.substring(atIdx + 1).trim().trimEnd('/')
        val (address, port) = parseHostPort(hostPortRaw)
            ?: return Result.failure(IllegalArgumentException("Invalid host or port in ${protocol.label} URI"))

        if (credential.isBlank() || address.isBlank()) {
            return Result.failure(IllegalArgumentException("${protocol.label} URI must specify both credential and server address"))
        }

        val params = parseQueryParams(queryString)
        val transport = mapTransport(params["type"] ?: params["net"])
        val security = mapSecurity(params["security"] ?: params["tls"])
        val flow = if (protocol == XrayProtocol.VLESS) params["flow"].orEmpty().trim() else ""
        val sni = (params["sni"] ?: params["peer"] ?: "").trim()
        val hostHeader = (params["host"] ?: "").trim()
        val rawPath = (params["path"] ?: "").trim()
        val rawServiceName = (params["serviceName"] ?: params["servicename"] ?: "").trim()
        val path = if (transport == XrayTransport.GRPC) "/" else rawPath.ifBlank { "/" }
        val serviceName = if (transport == XrayTransport.GRPC) {
            rawServiceName.ifBlank { rawPath.removePrefix("/") }
        } else {
            rawServiceName
        }
        val alpn = (params["alpn"] ?: "").trim()
        val fingerprint = mapFingerprint(params["fp"])
        val allowInsecure = isTruthy(params["allowInsecure"] ?: params["insecure"])

        return Result.success(
            XrayProfile(
                remark = remark.ifBlank { "$address:$port" },
                protocol = protocol,
                address = address,
                port = port,
                credential = credential,
                flow = flow,
                cipher = XrayProfile.DEFAULT_VMESS_CIPHER,
                transport = transport,
                security = security,
                sni = sni,
                hostHeader = hostHeader,
                path = path,
                serviceName = serviceName,
                alpn = alpn,
                fingerprint = fingerprint,
                allowInsecure = allowInsecure
            )
        )
    }

    private fun parseVmessUri(body: String): Result<XrayProfile> {
        val cleaned = body.substringBefore('#').trim().filterNot { it.isWhitespace() }
        if (cleaned.isEmpty()) {
            return Result.failure(IllegalArgumentException("Empty vmess:// payload"))
        }

        val normalized = cleaned
            .replace('-', '+')
            .replace('_', '/')
            .let { b64 ->
                val rem = b64.length % 4
                if (rem == 0) b64 else b64 + "=".repeat(4 - rem)
            }

        val jsonText = runCatching {
            val decoded = Base64.decode(normalized, Base64.DEFAULT)
            String(decoded, Charsets.UTF_8)
        }.getOrNull() ?: return Result.failure(IllegalArgumentException("Invalid Base64 in vmess:// URI"))

        val json = runCatching { JSONObject(jsonText) }.getOrNull()
            ?: return Result.failure(IllegalArgumentException("Invalid JSON inside vmess:// payload"))

        val address = json.optString("add", "").trim()
        val portRaw = json.opt("port")
        val port = when (portRaw) {
            is Number -> portRaw.toInt()
            is String -> portRaw.trim().toIntOrNull() ?: -1
            else -> -1
        }
        val uuid = json.optString("id", "").trim()
        if (address.isBlank() || port !in 1..65535 || uuid.isBlank()) {
            return Result.failure(IllegalArgumentException("vmess:// payload missing address, valid port, or id"))
        }

        val remark = json.optString("ps", "").trim()
        val cipher = normalizeVmessCipher(json.optString("scy", ""))
        val transport = mapTransport(json.optString("net", "tcp"))
        val tlsVal = json.optString("tls", "")
        val security = mapSecurity(tlsVal)
        val sni = json.optString("sni", "").trim()
        val hostHeader = json.optString("host", "").trim()
        val rawPath = json.optString("path", "").trim()
        val explicitServiceName = json.optString("serviceName", "").trim()
        val path = if (transport == XrayTransport.GRPC) "/" else rawPath.ifBlank { "/" }
        val serviceName = if (transport == XrayTransport.GRPC) {
            explicitServiceName.ifBlank { rawPath.removePrefix("/") }
        } else {
            explicitServiceName
        }
        val alpn = json.optString("alpn", "").trim()
        val fingerprint = mapFingerprint(json.optString("fp", ""))
        val allowInsecureVal = json.opt("allowInsecure")
        val allowInsecure = when (allowInsecureVal) {
            is Boolean -> allowInsecureVal
            is Number -> allowInsecureVal.toInt() == 1
            is String -> isTruthy(allowInsecureVal)
            else -> false
        }

        return Result.success(
            XrayProfile(
                remark = remark.ifBlank { "$address:$port" },
                protocol = XrayProtocol.VMESS,
                address = address,
                port = port,
                credential = uuid,
                flow = "",
                cipher = cipher,
                transport = transport,
                security = security,
                sni = sni,
                hostHeader = hostHeader,
                path = path,
                serviceName = serviceName,
                alpn = alpn,
                fingerprint = fingerprint,
                allowInsecure = allowInsecure
            )
        )
    }

    internal fun parseHostPort(hostPort: String): Pair<String, Int>? {
        val raw = hostPort.trim()
        if (raw.isEmpty()) return null
        if (raw.startsWith("[")) {
            val closeIdx = raw.indexOf(']')
            if (closeIdx <= 1) return null
            val host = raw.substring(1, closeIdx).trim()
            val rest = raw.substring(closeIdx + 1).trim()
            val port = when {
                rest.isEmpty() -> XrayProfile.DEFAULT_PORT
                rest.startsWith(":") -> rest.substring(1).toIntOrNull() ?: return null
                else -> return null
            }
            return if (host.isNotBlank() && port in 1..65535) host to port else null
        }

        val colonIdx = raw.lastIndexOf(':')
        return if (colonIdx < 0) {
            raw to XrayProfile.DEFAULT_PORT
        } else {
            val host = raw.substring(0, colonIdx).trim()
            val portStr = raw.substring(colonIdx + 1).trim()
            val port = portStr.toIntOrNull() ?: return null
            if (host.isNotBlank() && port in 1..65535) host to port else null
        }
    }

    private fun parseQueryParams(query: String): Map<String, String> {
        if (query.isBlank()) return emptyMap()
        val map = LinkedHashMap<String, String>()
        for (pair in query.split('&')) {
            if (pair.isBlank()) continue
            val eq = pair.indexOf('=')
            val key = if (eq >= 0) decodeComponent(pair.substring(0, eq)) else decodeComponent(pair)
            val value = if (eq >= 0) decodeComponent(pair.substring(eq + 1)) else ""
            if (key.isNotBlank()) {
                map[key] = value
            }
        }
        return map
    }

    private fun decodeComponent(raw: String): String = runCatching {
        URLDecoder.decode(raw, "UTF-8")
    }.getOrDefault(raw)

    private fun mapTransport(raw: String?): XrayTransport = when (raw?.trim()?.lowercase(Locale.US)) {
        "ws", "websocket" -> XrayTransport.WS
        "h2", "http", "http2" -> XrayTransport.H2
        "grpc" -> XrayTransport.GRPC
        else -> XrayTransport.TCP
    }

    private fun mapSecurity(raw: String?): XraySecurity = when (raw?.trim()?.lowercase(Locale.US)) {
        "tls", "xtls", "reality" -> XraySecurity.TLS
        else -> XraySecurity.NONE
    }

    private fun mapFingerprint(raw: String?): XrayFingerprint = when (raw?.trim()?.lowercase(Locale.US)) {
        "firefox" -> XrayFingerprint.FIREFOX
        "randomized", "random" -> XrayFingerprint.RANDOMIZED
        "none", "" -> if (raw.isNullOrBlank()) XrayFingerprint.CHROME else XrayFingerprint.NONE
        else -> XrayFingerprint.CHROME
    }

    private fun normalizeVmessCipher(raw: String?): String = when (raw?.trim()?.lowercase(Locale.US)) {
        "aes-128-gcm" -> "aes-128-gcm"
        "chacha20-poly1305" -> "chacha20-poly1305"
        else -> XrayProfile.DEFAULT_VMESS_CIPHER
    }

    private fun isTruthy(raw: String?): Boolean {
        val v = raw?.trim()?.lowercase(Locale.US) ?: return false
        return v == "1" || v == "true" || v == "yes"
    }
}
