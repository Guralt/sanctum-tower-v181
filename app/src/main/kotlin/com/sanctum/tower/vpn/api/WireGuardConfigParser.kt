package com.sanctum.tower.vpn.api

import com.sanctum.tower.vpn.model.WireGuardProfile
import java.security.MessageDigest
import java.util.Locale

object WireGuardConfigParser {

    fun parse(content: String, originalFileName: String): WireGuardProfile {
        var currentSection = ""
        var privateKey: String? = null
        var address: String? = null
        var dns: String? = null
        var publicKey: String? = null
        var endpoint: String? = null
        var allowedIps: String? = null
        var inferredName: String? = null

        val lines = content.lines()
        for (line in lines) {
            val trimmed = line.trim()
            if (trimmed.isEmpty()) continue

            if (trimmed.startsWith("#")) {
                if (inferredName == null) {
                    val comment = trimmed.removePrefix("#").trim()
                    if (comment.isNotEmpty() && !comment.startsWith("VPN Accelerator", ignoreCase = true)) {
                        inferredName = comment
                    }
                }
                continue
            }

            if (trimmed.startsWith("[") && trimmed.endsWith("]")) {
                currentSection = trimmed.substring(1, trimmed.length - 1).trim().lowercase()
                continue
            }

            val eqIdx = trimmed.indexOf('=')
            if (eqIdx == -1) continue

            val key = trimmed.substring(0, eqIdx).trim().lowercase()
            val value = trimmed.substring(eqIdx + 1).trim()

            when (currentSection) {
                "interface" -> when (key) {
                    "privatekey" -> privateKey = value
                    "address" -> address = value
                    "dns" -> dns = value
                }
                "peer" -> when (key) {
                    "publickey" -> publicKey = value
                    "endpoint" -> endpoint = value
                    "allowedips" -> allowedIps = value
                }
            }
        }

        require(!privateKey.isNullOrBlank()) { "WireGuard configuration missing PrivateKey" }
        require(!address.isNullOrBlank()) { "WireGuard configuration missing Address" }
        require(!publicKey.isNullOrBlank()) { "WireGuard configuration missing Peer PublicKey" }
        require(!endpoint.isNullOrBlank()) { "WireGuard configuration missing Peer Endpoint" }

        val baseFileName = if (originalFileName.endsWith(".conf", ignoreCase = true)) {
            originalFileName.dropLast(5)
        } else {
            originalFileName
        }
        val profileName = inferredName?.takeIf { it.isNotBlank() } ?: baseFileName

        return WireGuardProfile(
            id = deriveProfileId(endpoint, publicKey),
            name = profileName,
            fileName = originalFileName,
            interfaceAddress = address,
            privateKey = privateKey,
            publicKey = publicKey,
            endpoint = endpoint,
            dns = dns,
            allowedIPs = allowedIps ?: "0.0.0.0/0, ::/0",
            importedAt = System.currentTimeMillis()
        )
    }

    private fun deriveProfileId(endpoint: String, publicKey: String): String {
        val canonical = "${endpoint.trim().lowercase(Locale.ROOT)}|${publicKey.trim()}"
        val digest = MessageDigest.getInstance("SHA-256").digest(canonical.toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(Locale.US, it) }
    }
}
