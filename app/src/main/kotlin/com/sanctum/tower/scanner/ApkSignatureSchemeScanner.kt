package com.sanctum.tower.scanner

import java.io.ByteArrayInputStream
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.util.Locale
import java.util.zip.ZipFile

data class ApkSignatureSchemes(
    val hasV1: Boolean = false,
    val hasV2: Boolean = false,
    val hasV3: Boolean = false,
    val hasV31: Boolean = false,
    val hasSourceStamp: Boolean = false,
    val isSourceStampVerified: Boolean = false,
    val isGooglePlayStamp: Boolean = false,
    val sourceStampCertBytes: ByteArray? = null,
    val isReadable: Boolean = false
) {
    val detectedLabels: List<String>
        get() = buildList {
            if (hasV1) add("V1")
            if (hasV2) add("V2")
            if (hasV3) add("V3")
            if (hasV31) add("V3.1")
            if (hasSourceStamp) add("SourceStamp")
        }

    fun formatDisplay(unknownFallback: String): String =
        detectedLabels.takeIf { it.isNotEmpty() }?.joinToString(" + ") ?: unknownFallback

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is ApkSignatureSchemes) return false
        return hasV1 == other.hasV1 &&
            hasV2 == other.hasV2 &&
            hasV3 == other.hasV3 &&
            hasV31 == other.hasV31 &&
            hasSourceStamp == other.hasSourceStamp &&
            isSourceStampVerified == other.isSourceStampVerified &&
            isGooglePlayStamp == other.isGooglePlayStamp &&
            isReadable == other.isReadable &&
            sourceStampCertBytes.contentEquals(other.sourceStampCertBytes)
    }

    override fun hashCode(): Int {
        var result = hasV1.hashCode()
        result = 31 * result + hasV2.hashCode()
        result = 31 * result + hasV3.hashCode()
        result = 31 * result + hasV31.hashCode()
        result = 31 * result + hasSourceStamp.hashCode()
        result = 31 * result + isSourceStampVerified.hashCode()
        result = 31 * result + isGooglePlayStamp.hashCode()
        result = 31 * result + isReadable.hashCode()
        result = 31 * result + (sourceStampCertBytes?.contentHashCode() ?: 0)
        return result
    }
}

object ApkSignatureSchemeScanner {

    private const val APK_SIGNATURE_SCHEME_V2_BLOCK_ID = 0x7109871aL
    private const val APK_SIGNATURE_SCHEME_V3_BLOCK_ID = 0xf05368c0L
    private const val APK_SIGNATURE_SCHEME_V31_BLOCK_ID = 0x1b93ad61L
    private const val SOURCE_STAMP_V1_BLOCK_ID = 0x2b09189eL
    private const val SOURCE_STAMP_V2_BLOCK_ID = 0x6dff800dL
    private const val SOURCE_STAMP_ALT_BLOCK_ID = 0x6dff800fL

    private const val ZIP_EOCD_SIG = 0x06054b50L
    private const val EOCD_MIN_SIZE = 22
    private const val MAX_ZIP_COMMENT_LENGTH = 65_535
    private const val MAX_ZIP_ENTRIES = 60_000
    private const val MAX_SIGNING_BLOCK_BYTES = 64L * 1024L * 1024L
    private const val MAX_STAMP_BLOCK_BYTES = 1024L * 1024L

    private const val GOOGLE_PLAY_STAMP_SHA256 =
        "3257d599a49d2c961a471ca9843f59d341a405884583fc087df423223c181d94"
    private const val GOOGLE_PLAY_STAMP_ALT_SHA256 =
        "9ca5170f381919dfe0446fcdab18b19a143b3163338bb96fbb1833e8404e38e5"

    private val APK_SIG_BLOCK_MAGIC = "APK Sig Block 42".toByteArray(Charsets.US_ASCII)

    private data class SigningBlockResult(
        val hasV2: Boolean = false,
        val hasV3: Boolean = false,
        val hasV31: Boolean = false,
        val hasSourceStamp: Boolean = false,
        val sourceStampCertBytes: ByteArray? = null,
        val readable: Boolean = false
    )

    private data class JarScanResult(
        val hasV1: Boolean = false,
        val expectedStampSha256Hex: String? = null,
        val readable: Boolean = false
    )

    fun scan(apkPath: String?): ApkSignatureSchemes {
        if (apkPath.isNullOrBlank()) return ApkSignatureSchemes()
        val apkFile = File(apkPath)
        if (!apkFile.isFile || !apkFile.canRead()) return ApkSignatureSchemes()

        val blockResult = scanApkSigningBlock(apkFile)
        val jarResult = scanV1AndStampMetadata(apkFile)

        var verifiedStamp = false
        var googlePlayStamp = false
        val stampBytes = blockResult.sourceStampCertBytes
        if (stampBytes != null) {
            val cert = runCatching {
                CertificateFactory.getInstance("X.509")
                    .generateCertificate(ByteArrayInputStream(stampBytes)) as? X509Certificate
            }.getOrNull()
            if (cert != null) {
                val actualSha256Hex = sha256HexLower(cert.encoded)
                val expectedHex = jarResult.expectedStampSha256Hex
                val hashMatchesAsset = expectedHex != null && expectedHex == actualSha256Hex
                val isKnownPlayHash = actualSha256Hex == GOOGLE_PLAY_STAMP_SHA256 ||
                    actualSha256Hex == GOOGLE_PLAY_STAMP_ALT_SHA256
                val subject = cert.subjectDN?.name.orEmpty()
                val issuer = cert.issuerDN?.name.orEmpty()
                val looksGoogleStamp = subject.contains("O=Google", ignoreCase = true) ||
                    issuer.contains("O=Google", ignoreCase = true)

                if (hashMatchesAsset || isKnownPlayHash) {
                    verifiedStamp = true
                    googlePlayStamp = isKnownPlayHash || (hashMatchesAsset && looksGoogleStamp)
                }
            }
        }

        return ApkSignatureSchemes(
            hasV1 = jarResult.hasV1,
            hasV2 = blockResult.hasV2,
            hasV3 = blockResult.hasV3,
            hasV31 = blockResult.hasV31,
            hasSourceStamp = blockResult.hasSourceStamp || jarResult.expectedStampSha256Hex != null,
            isSourceStampVerified = verifiedStamp,
            isGooglePlayStamp = googlePlayStamp,
            sourceStampCertBytes = stampBytes,
            isReadable = blockResult.readable || jarResult.readable
        )
    }

    private fun scanApkSigningBlock(apkFile: File): SigningBlockResult {
        return runCatching {
            RandomAccessFile(apkFile, "r").use { raf ->
                val fileLength = raf.length()
                if (fileLength < EOCD_MIN_SIZE) return@use SigningBlockResult(readable = true)

                val maxTailSize = minOf(
                    fileLength,
                    (EOCD_MIN_SIZE + MAX_ZIP_COMMENT_LENGTH).toLong()
                ).toInt()
                val tailStart = fileLength - maxTailSize
                val tail = ByteArray(maxTailSize)
                raf.seek(tailStart)
                raf.readFully(tail)

                val tailBuf = ByteBuffer.wrap(tail).order(ByteOrder.LITTLE_ENDIAN)
                var centralDirOffset = -1L
                var eocdFileOffset = -1L

                for (i in (maxTailSize - EOCD_MIN_SIZE) downTo 0) {
                    val sig = tailBuf.getInt(i).toLong() and 0xFFFFFFFFL
                    if (sig != ZIP_EOCD_SIG) continue

                    val commentLen = tailBuf.getShort(i + 20).toInt() and 0xFFFF
                    val trailingBytes = maxTailSize - (i + EOCD_MIN_SIZE)
                    if (commentLen != trailingBytes) continue

                    val diskNumber = tailBuf.getShort(i + 4).toInt() and 0xFFFF
                    val cdStartDisk = tailBuf.getShort(i + 6).toInt() and 0xFFFF
                    if (diskNumber != 0 || cdStartDisk != 0) {
                        return@use SigningBlockResult(readable = true)
                    }

                    centralDirOffset = tailBuf.getInt(i + 16).toLong() and 0xFFFFFFFFL
                    eocdFileOffset = tailStart + i
                    break
                }

                if (centralDirOffset < 32L ||
                    centralDirOffset == 0xFFFFFFFFL ||
                    eocdFileOffset < 0L ||
                    centralDirOffset > eocdFileOffset
                ) {
                    return@use SigningBlockResult(readable = true)
                }

                val footerBytes = ByteArray(24)
                raf.seek(centralDirOffset - 24L)
                raf.readFully(footerBytes)

                for (idx in APK_SIG_BLOCK_MAGIC.indices) {
                    if (footerBytes[8 + idx] != APK_SIG_BLOCK_MAGIC[idx]) {
                        return@use SigningBlockResult(readable = true)
                    }
                }

                val footerSize = ByteBuffer.wrap(footerBytes, 0, 8)
                    .order(ByteOrder.LITTLE_ENDIAN)
                    .long
                if (footerSize < 24L ||
                    footerSize > MAX_SIGNING_BLOCK_BYTES ||
                    footerSize > centralDirOffset - 8L
                ) {
                    return@use SigningBlockResult(readable = true)
                }

                val blockStart = centralDirOffset - 8L - footerSize
                if (blockStart < 0L) return@use SigningBlockResult(readable = true)

                val headerBytes = ByteArray(8)
                raf.seek(blockStart)
                raf.readFully(headerBytes)
                val headerSize = ByteBuffer.wrap(headerBytes)
                    .order(ByteOrder.LITTLE_ENDIAN)
                    .long
                if (headerSize != footerSize) {
                    return@use SigningBlockResult(readable = true)
                }

                val pairsEnd = centralDirOffset - 24L
                var pos = blockStart + 8L
                val pairHeader = ByteArray(12)
                var hasV2 = false
                var hasV3 = false
                var hasV31 = false
                var hasSourceStamp = false
                var stampCertBytes: ByteArray? = null

                while (pos + 12L <= pairsEnd) {
                    raf.seek(pos)
                    raf.readFully(pairHeader)
                    val pairBuf = ByteBuffer.wrap(pairHeader).order(ByteOrder.LITTLE_ENDIAN)
                    val pairLen = pairBuf.long
                    val pairId = pairBuf.int.toLong() and 0xFFFFFFFFL

                    if (pairLen < 4L || pairLen > pairsEnd - pos - 8L) {
                        break
                    }

                    when (pairId) {
                        APK_SIGNATURE_SCHEME_V2_BLOCK_ID -> hasV2 = true
                        APK_SIGNATURE_SCHEME_V3_BLOCK_ID -> hasV3 = true
                        APK_SIGNATURE_SCHEME_V31_BLOCK_ID -> hasV31 = true
                        SOURCE_STAMP_V2_BLOCK_ID,
                        SOURCE_STAMP_ALT_BLOCK_ID,
                        SOURCE_STAMP_V1_BLOCK_ID -> {
                            hasSourceStamp = true
                            val payloadLen = pairLen - 4L
                            if (stampCertBytes == null && payloadLen in 8L..MAX_STAMP_BLOCK_BYTES) {
                                val payload = ByteArray(payloadLen.toInt())
                                raf.seek(pos + 12L)
                                raf.readFully(payload)
                                stampCertBytes = extractStampCertificateBytes(payload)
                            }
                        }
                    }

                    pos += 8L + pairLen
                }

                SigningBlockResult(
                    hasV2 = hasV2,
                    hasV3 = hasV3,
                    hasV31 = hasV31,
                    hasSourceStamp = hasSourceStamp,
                    sourceStampCertBytes = stampCertBytes,
                    readable = true
                )
            }
        }.getOrElse {
            SigningBlockResult(readable = false)
        }
    }

    private fun extractStampCertificateBytes(payload: ByteArray): ByteArray? {
        if (payload.size < 16) return null
        val buf = ByteBuffer.wrap(payload).order(ByteOrder.LITTLE_ENDIAN)
        val firstLen = buf.getInt(0)
        // Layout A (V2 SourceStamp block): [uint32 stampBlockLen][uint32 certLen][DER X509]...
        if (firstLen in 12..payload.size - 4 && payload.size >= 12) {
            val secondLen = buf.getInt(4)
            if (secondLen in 64..(payload.size - 8) && payload[8] == 0x30.toByte()) {
                val candidate = payload.copyOfRange(8, 8 + secondLen)
                if (isValidX509(candidate)) return candidate
            }
        }
        // Layout B (V1 SourceStamp block): [uint32 certLen][DER X509]...
        if (firstLen in 64..(payload.size - 4) && payload[4] == 0x30.toByte()) {
            val candidate = payload.copyOfRange(4, 4 + firstLen)
            if (isValidX509(candidate)) return candidate
        }
        // Layout C: scan initial offsets for length-prefixed ASN.1 SEQUENCE (0x30 0x82)
        for (offset in 0..minOf(16, payload.size - 12)) {
            val len = ByteBuffer.wrap(payload, offset, 4).order(ByteOrder.LITTLE_ENDIAN).int
            if (len in 64..(payload.size - offset - 4) && payload[offset + 4] == 0x30.toByte()) {
                val candidate = payload.copyOfRange(offset + 4, offset + 4 + len)
                if (isValidX509(candidate)) return candidate
            }
        }
        return null
    }

    private fun isValidX509(bytes: ByteArray): Boolean = runCatching {
        CertificateFactory.getInstance("X.509")
            .generateCertificate(ByteArrayInputStream(bytes)) is X509Certificate
    }.getOrDefault(false)

    private fun scanV1AndStampMetadata(apkFile: File): JarScanResult {
        return runCatching {
            ZipFile(apkFile).use { zip ->
                var expectedStampHex: String? = null
                zip.getEntry("stamp-cert-sha256")?.let { stampEntry ->
                    if (!stampEntry.isDirectory && stampEntry.size in 1..256) {
                        val raw = zip.getInputStream(stampEntry).use { it.readBytes() }
                        expectedStampHex = when {
                            raw.size == 32 -> raw.joinToString("") { "%02x".format(it) }
                            else -> {
                                val txt = String(raw, Charsets.US_ASCII).trim().lowercase(Locale.ROOT)
                                if (txt.length == 64 && txt.all { it in '0'..'9' || it in 'a'..'f' }) txt else null
                            }
                        }
                    }
                }

                val entries = zip.entries()
                var count = 0
                var hasSf = false
                var hasSigBlock = false

                while (entries.hasMoreElements() && count < MAX_ZIP_ENTRIES) {
                    count++
                    val entry = entries.nextElement()
                    if (entry.isDirectory) continue

                    val name = entry.name
                    if (!name.startsWith("META-INF/", ignoreCase = true)) continue
                    val firstSlash = name.indexOf('/')
                    val lastSlash = name.lastIndexOf('/')
                    if (firstSlash != 8 || lastSlash != 8) continue

                    val upper = name.uppercase(Locale.ROOT)
                    when {
                        upper.endsWith(".SF") -> hasSf = true
                        upper.endsWith(".RSA") || upper.endsWith(".DSA") || upper.endsWith(".EC") ->
                            hasSigBlock = true
                    }

                    if (hasSf && hasSigBlock) {
                        break
                    }
                }

                JarScanResult(
                    hasV1 = hasSf && hasSigBlock,
                    expectedStampSha256Hex = expectedStampHex,
                    readable = true
                )
            }
        }.getOrElse {
            JarScanResult(readable = false)
        }
    }

    private fun sha256HexLower(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
}
