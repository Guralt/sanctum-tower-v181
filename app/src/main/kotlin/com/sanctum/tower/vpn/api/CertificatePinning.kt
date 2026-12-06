package com.sanctum.tower.vpn.api

import com.sanctum.tower.shield.DohProvider
import okhttp3.CertificatePinner
import java.net.InetAddress

/**
 * SPKI SHA-256 certificate pins extracted from live TLS handshakes and verified Root CAs,
 * plus static bootstrap IP addresses for pinned DoH endpoints (avoiding plaintext bootstrap DNS).
 */
object CertificatePinning {

    private val PROTON_PINS = arrayOf(
        "sha256/nWN7PSep5XDQdge5zK24CnCRXHr3KvzhKEGxsdqCX9E=", // Let's Encrypt YR2
        "sha256/fk6IOKit1ild5647BH06ujSIq5XbCgqlbYl6ANhhi88=", // ISRG Root YR
        "sha256/C5+lpZ7tcVwmwQIMcRtPbsQtWLABXhQzejna0wHFr8M=", // ISRG Root X1
        "sha256/diGVwiVYbubAI3RW4hB9xU8e/CH2GnkuvVFZE8zmgzI=", // ISRG Root X2
        "sha256/i7WTqTvh0OioIruIfFR4kMPnBqrS2rdiVPl/s2uC/CY=", // DigiCert Global Root G2
        "sha256/uUwZgwDOxcBXrQcntwu+kYFpkiVkOaezL0WYEZ3anJc="  // DigiCert Global Root G3
    )

    private val CLOUDFLARE_DOH_PINS = arrayOf(
        "sha256/zGgA4OU4DjJdvpRYUqbi5Vh2g9W5Oc/PgKihy9mkLsE=", // SSL.com Intermediate ECC R2
        "sha256/oyD01TTXvpfBro3QSZc1vIlcMjrdLTiL/M9mLCPX+Zo=", // SSL.com Root ECC
        "sha256/0cRTd+vc1hjNFlHcLgLCHXUeWqn80bNDH/bs9qMTSPo=", // SSL.com Root RSA
        "sha256/i7WTqTvh0OioIruIfFR4kMPnBqrS2rdiVPl/s2uC/CY=", // DigiCert Global Root G2
        "sha256/r/mIkG3eEpVdm+u/ko/cwxzOMo1bk4TyHIlByibiA5E=", // DigiCert Global Root CA
        "sha256/C5+lpZ7tcVwmwQIMcRtPbsQtWLABXhQzejna0wHFr8M="  // ISRG Root X1
    )

    private val QUAD9_DOH_PINS = arrayOf(
        "sha256/qBRjZmOmkSNJL0p70zek7odSIzqs/muR4Jk9xYyCP+E=", // DigiCert Global G3 TLS ECC SHA384 2020 CA1
        "sha256/uUwZgwDOxcBXrQcntwu+kYFpkiVkOaezL0WYEZ3anJc=", // DigiCert Global Root G3
        "sha256/i7WTqTvh0OioIruIfFR4kMPnBqrS2rdiVPl/s2uC/CY=", // DigiCert Global Root G2
        "sha256/r/mIkG3eEpVdm+u/ko/cwxzOMo1bk4TyHIlByibiA5E="  // DigiCert Global Root CA
    )

    private val ADGUARD_DOH_PINS = arrayOf(
        "sha256/xwyjb5aN7tSRWj02XSZa2cKGLxXLdKHUBfLT/7twjhQ=", // ZeroSSL ECC DV SSL CA 2
        "sha256/sLVjNUaFYfW7n6EtgBeEpjOlcnBdNPMrZDRF36iwBdE=", // Sectigo Public Server Auth Root E46
        "sha256/Douxi77vs4G+Ib/BogbTFymEYq0QSFXwSgVCaZcI09Q=", // Sectigo Public Server Auth Root R46
        "sha256/ICGRfpgmOUXIWcQ/HXPLQTkFPEFPoDyjvH7ohhQpjzs=", // USERTrust ECC
        "sha256/x4QzPSC810K5/cMjb05Qm4k3Bw5zBn4lTdO/nEW/Td4=", // USERTrust RSA
        "sha256/C5+lpZ7tcVwmwQIMcRtPbsQtWLABXhQzejna0wHFr8M="  // ISRG Root X1
    )

    private val GOOGLE_DOH_PINS = arrayOf(
        "sha256/vh78KSg1Ry4NaqGDV10w/cTb9VH3BQUZoCWNa93W/EY=", // Google Trust Services WE2
        "sha256/hxqRlPTu1bMS/0DITB1SSu0vd4u/8l8TjPgfaAp63Gc=", // GTS Root R1
        "sha256/Vfd95BwDeSQo+NUYxVEEIlvkOlWY2SalKK1lPhzOx78=", // GTS Root R2
        "sha256/QXnt2YHvdHR3tJYmQIr0Paosp6t/nggsEGD4QJZ3Q0g=", // GTS Root R3
        "sha256/mEflZT5enoR1FuXLgYYGqnVEoZvmf9c2bVBpiOjYQ0c=", // GTS Root R4
        "sha256/K87oWBWM9UZfyddvDfoxL+8lpNyoUB2ptGtn0fv6G2Q="  // GlobalSign Root CA
    )

    private val BLOCKLIST_CDN_PINS = arrayOf(
        "sha256/LoMHBotttiDko50Gi13uXW71eIy7LAttI+rYT8wXF4w=", // Let's Encrypt YR1
        "sha256/C5+lpZ7tcVwmwQIMcRtPbsQtWLABXhQzejna0wHFr8M=", // ISRG Root X1
        "sha256/diGVwiVYbubAI3RW4hB9xU8e/CH2GnkuvVFZE8zmgzI=", // ISRG Root X2
        "sha256/i7WTqTvh0OioIruIfFR4kMPnBqrS2rdiVPl/s2uC/CY=", // DigiCert Global Root G2
        "sha256/r/mIkG3eEpVdm+u/ko/cwxzOMo1bk4TyHIlByibiA5E="  // DigiCert Global Root CA
    )

    fun createApiCertificatePinner(): CertificatePinner = CertificatePinner.Builder()
        .add("api.protonvpn.ch", *PROTON_PINS)
        .add("*.protonvpn.ch", *PROTON_PINS)
        .add("*.proton.me", *PROTON_PINS)
        .add("*.protonmail.ch", *PROTON_PINS)
        .add("cloudflare-dns.com", *CLOUDFLARE_DOH_PINS)
        .add("dns.google", *GOOGLE_DOH_PINS)
        .build()

    fun createBlocklistCertificatePinner(): CertificatePinner = CertificatePinner.Builder()
        .add("raw.githubusercontent.com", *BLOCKLIST_CDN_PINS)
        .add("adguardteam.github.io", *BLOCKLIST_CDN_PINS)
        .build()

    fun createDohCertificatePinner(): CertificatePinner = CertificatePinner.Builder()
        .add("cloudflare-dns.com", *CLOUDFLARE_DOH_PINS)
        .add("dns.quad9.net", *QUAD9_DOH_PINS)
        .add("dns.adguard-dns.com", *ADGUARD_DOH_PINS)
        .build()

    fun resolveDohBootstrapIps(hostname: String): List<InetAddress> {
        val rawIps = when (hostname.lowercase()) {
            DohProvider.CLOUDFLARE.host -> listOf("1.1.1.1", "1.0.0.1", "2606:4700:4700::1111")
            DohProvider.QUAD9.host -> listOf("9.9.9.9", "149.112.112.112", "2620:fe::fe")
            DohProvider.ADGUARD.host -> listOf("94.140.14.14", "94.140.15.15", "2a10:50c0::ad1:ff")
            "dns.google" -> listOf("8.8.8.8", "8.8.4.4")
            else -> emptyList()
        }
        return rawIps.mapNotNull { runCatching { InetAddress.getByName(it) }.getOrNull() }
    }
}
